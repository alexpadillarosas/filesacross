package com.filesacross.server.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * With a stand-in for infra/server/bin/kms-one. The real one is tried by
 * infra/tests/check-release.sh, with a stand-in for AWS.
 */
class KmsSecretBoxTest {

  private static final UUID OWNER = UUID.fromString("019b4d5e-0000-7000-8000-000000000001");

  private Path folder;
  private ServerSocketChannel server;
  private final CompletableFuture<String> question = new CompletableFuture<>();

  @BeforeEach
  void listen() throws IOException {
    // Not @TempDir: the path of such a socket can have only about 100 characters.
    folder = Files.createTempDirectory(Path.of("/tmp"), "fa-kms");
    server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
    server.bind(UnixDomainSocketAddress.of(folder.resolve("s")));
  }

  @AfterEach
  void stop() throws IOException {
    server.close();
    Files.deleteIfExists(folder.resolve("s"));
    Files.delete(folder);
  }

  private KmsSecretBox box() {
    return new KmsSecretBox(folder.resolve("s"), Duration.ofSeconds(2), Duration.ofSeconds(2));
  }

  private void answerWith(String answer) {
    Thread.ofVirtual()
        .start(() -> {
          try (var connection = server.accept()) {
            question.complete(lineFrom(connection));
            connection.write(ByteBuffer.wrap(answer.getBytes()));
          } catch (IOException e) {
            question.completeExceptionally(e);
          }
        });
  }

  /** Always read first, as the real one does: Linux resets a connection that is closed unread. */
  private static String lineFrom(SocketChannel connection) throws IOException {
    var line = new StringBuilder();
    var one = ByteBuffer.allocate(1);
    while (line.indexOf("\n") < 0 && connection.read(one) == 1) {
      line.append((char) one.flip().get());
      one.clear();
    }
    return line.toString();
  }

  @Test
  void asksInOneLineAndReadsTheAnswer() throws Exception {
    answerWith("ok Y2xvc2Vk\n");
    assertThat(box().close("secret".getBytes(), OWNER)).isEqualTo("closed".getBytes());
    assertThat(question.get()).isEqualTo("encrypt " + OWNER + " c2VjcmV0\n");
  }

  @Test
  void opensInTheSameWay() throws Exception {
    answerWith("ok c2VjcmV0\n");
    assertThat(box().open("closed".getBytes(), OWNER)).isEqualTo("secret".getBytes());
    assertThat(question.get()).isEqualTo("decrypt " + OWNER + " Y2xvc2Vk\n");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "failed\n", "ok \n", "ok c2VjcmV0", "ok not base64!\n"})
  void anyOtherAnswerIsAFailureThatRepeatsNothing(String answer) {
    answerWith(answer);
    assertThatThrownBy(() -> box().open("closed".getBytes(), OWNER))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .hasMessage("The encryption service could not decrypt");
  }

  @Test
  void aSilentServiceIsGivenUp() {
    var impatient =
        new KmsSecretBox(folder.resolve("s"), Duration.ofSeconds(2), Duration.ofMillis(200));
    assertThatThrownBy(() -> impatient.open("closed".getBytes(), OWNER))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void moreThanThreeAtOnceWaitForTheirTurn() throws Exception {
    var open = new AtomicInteger();
    var most = new AtomicInteger();
    var box = box();
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      var service =
          threads.submit(() -> {
            for (var number = 0; number < 12; number++) {
              var connection = server.accept();
              most.accumulateAndGet(open.incrementAndGet(), Math::max);
              threads.submit(() -> {
                lineFrom(connection);
                Thread.sleep(50);
                // Before the answer, because the next one can come right after it.
                open.decrementAndGet();
                connection.write(ByteBuffer.wrap("ok c2VjcmV0\n".getBytes()));
                connection.close();
                return null;
              });
            }
            return null;
          });
      var answers =
          Stream.generate(() -> threads.submit(() -> box.open("closed".getBytes(), OWNER)))
              .limit(12)
              .toList();
      for (var answer : answers) {
        assertThat(answer.get()).isEqualTo("secret".getBytes());
      }
      service.get();
    }
    assertThat(most).hasValue(3);
  }

  /** As many as come at once, with the real limits and an answer that takes a second. */
  @Test
  void whoeverGetsAPlaceGetsAnAnswerAndNoConnectionIsTooMany() throws Exception {
    var open = new AtomicInteger();
    var dropped = new AtomicInteger();
    var box = new KmsSecretBox(folder.resolve("s"));
    var answered = 0;
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      threads.submit(() -> {
        while (true) { // until the socket is closed below
          var connection = server.accept();
          var isTooMany = open.incrementAndGet() > 4; // MaxConnections of the socket
          threads.submit(() -> {
            lineFrom(connection);
            if (isTooMany) {
              dropped.incrementAndGet();
            } else {
              Thread.sleep(1000);
            }
            open.decrementAndGet();
            if (!isTooMany) {
              connection.write(ByteBuffer.wrap("ok c2VjcmV0\n".getBytes()));
            }
            connection.close();
            return null;
          });
        }
      });
      var callers =
          Stream.generate(() -> threads.submit(() -> box.open("closed".getBytes(), OWNER)))
              .limit(30)
              .toList();
      for (var caller : callers) {
        try {
          assertThat(caller.get()).isEqualTo("secret".getBytes());
          answered++;
        } catch (ExecutionException e) {
          assertThat(e.getCause()).hasMessage("Too many are waiting for the encryption service");
        }
      }
      server.close();
    }
    assertThat(dropped).hasValue(0);
    // Three at the start, and three more after each second of the longest wait.
    assertThat(answered).isBetween(9, 12);
  }

  @Test
  void aWaitForAPlaceTakesNothingFromTheTimeForTheAnswer() throws Exception {
    var box = new KmsSecretBox(folder.resolve("s"), Duration.ofSeconds(1), Duration.ofSeconds(1));
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var number = 0; number < 6; number++) {
        threads.submit(() -> {
          try (var connection = server.accept()) {
            lineFrom(connection);
            Thread.sleep(700);
            connection.write(ByteBuffer.wrap("ok c2VjcmV0\n".getBytes()));
          }
          return null;
        });
      }
      var answers =
          Stream.generate(() -> threads.submit(() -> box.open("closed".getBytes(), OWNER)))
              .limit(6)
              .toList();
      for (var answer : answers) {
        assertThat(answer.get()).isEqualTo("secret".getBytes());
      }
    }
  }

  @Test
  void waitingAndAskingEachHaveALimit() throws Exception {
    var impatient =
        new KmsSecretBox(folder.resolve("s"), Duration.ofMillis(300), Duration.ofMillis(500));
    try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
      var times =
          Stream.generate(() -> threads.submit(() -> timeOfFailure(impatient))).limit(6).toList();
      for (var time : times) {
        assertThat(time.get()).isLessThan(Duration.ofMillis(900));
      }
    }
  }

  private static Duration timeOfFailure(KmsSecretBox box) {
    var started = System.nanoTime();
    assertThatThrownBy(() -> box.open("closed".getBytes(), OWNER))
        .isInstanceOf(TemporarilyUnavailableException.class);
    return Duration.ofNanos(System.nanoTime() - started);
  }

  @Test
  void aMissingServiceIsTheSameFailure() {
    var nobody =
        new KmsSecretBox(folder.resolve("none"), Duration.ofSeconds(2), Duration.ofSeconds(2));
    assertThatThrownBy(() -> nobody.open("closed".getBytes(), OWNER))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void anInterruptionIsKept() {
    Thread.currentThread().interrupt();
    assertThatThrownBy(() -> box().open("closed".getBytes(), OWNER))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThat(Thread.interrupted()).isTrue();
  }
}
