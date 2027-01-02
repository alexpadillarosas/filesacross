package com.filesacross.server.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.ScanStore.Content;
import com.filesacross.core.files.ScanStore.Sum;
import com.filesacross.core.files.Scans;
import com.filesacross.core.files.Scans.Cleared;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * How the server reads infra/server/bin/paper-one, and how many read at once. The program itself is
 * tried by infra/tests.
 */
class PaperHelperTest {

  private static final UUID NAME = UUID.fromString("0190c1a0-0000-4000-8000-000000000001");
  private static final UUID COPY = UUID.fromString("0190c1a0-0000-4000-8000-000000000002");
  private static final String HEX = "0f".repeat(32);
  private static final Sum SUM = new Sum(HexFormat.of().parseHex(HEX), 17);
  private static final Duration SHORT = Duration.ofMillis(100);
  private static final Duration LONG = Duration.ofSeconds(60);

  private final List<String> copies = new ArrayList<>();
  private final List<String> given = new ArrayList<>();

  private PaperHelper saying(String answer) {
    return new PaperHelper(
        question -> {
          copies.add(question);
          return answer;
        },
        (question, _, ended) -> {
          given.add(question);
          try {
            return GivenContent.read(
                new ByteArrayInputStream(answer.getBytes(StandardCharsets.US_ASCII)), ended);
          } catch (IOException e) {
            throw new TemporarilyUnavailableException("It broke off", e);
          }
        });
  }

  @Test
  void eachQuestionIsWrittenAsTheProgramReadsItAndGoesItsOwnWay() {
    saying("missing\n").sum(NAME, "abc-2");
    saying("ok\n").keep(NAME, "abc-2", COPY, SUM);
    saying("missing\n").arrived(NAME, "abc-2", 99, () -> {});
    saying("changed\n").kept(COPY, SUM, () -> {});
    assertThat(copies)
        .containsExactly(
            "sum " + NAME + " abc-2", "keep " + NAME + " abc-2 " + COPY + " 17 " + HEX);
    assertThat(given)
        .containsExactly(
            "give incoming " + NAME + " abc-2 99", "give evidence " + COPY + " " + HEX + " 17");
  }

  @Test
  void aGoodAnswerHasASizeAndASum() {
    var sum = saying("ok 17 " + HEX + "\n").sum(NAME, "abc").orElseThrow();
    assertThat(sum.size()).isEqualTo(17);
    assertThat(sum.hash()).isEqualTo(SUM.hash());
    assertThat(saying("missing\n").sum(NAME, "abc")).isEmpty();
  }

  @Test
  void whatIsGivenHasASizeAndThenItsBytes() throws IOException {
    var content = saying("ok 3\nab\n").arrived(NAME, "abc", 99, () -> {}).orElseThrow();
    assertThat(content.size()).isEqualTo(3);
    assertThat(content.stream().readAllBytes()).isEqualTo("ab\n".getBytes(StandardCharsets.UTF_8));
    assertThat(saying("missing\n").arrived(NAME, "abc", 99, () -> {})).isEmpty();
    assertThat(saying("changed\n").kept(COPY, SUM, () -> {})).isEmpty();
  }

  /** Nobody knows then, and the message holds nothing of the question. */
  @ParameterizedTest
  @ValueSource(
      strings = {"", "\n", "failed\n", "ok", "OK\n", "ok \n", "ok 0\n", "ok 017\n", "ok -1\n"})
  void whateverElseItSaysNobodyKnows(String answer) {
    List<Runnable> questions =
        List.of(
            () -> saying(answer).sum(NAME, "abc"),
            () -> saying(answer).keep(NAME, "abc", COPY, SUM),
            () -> saying(answer).arrived(NAME, "abc", 99, () -> {}),
            () -> saying(answer).kept(COPY, SUM, () -> {}));
    for (var question : questions) {
      assertThatThrownBy(question::run)
          .isInstanceOf(TemporarilyUnavailableException.class)
          .message()
          .doesNotContain(NAME.toString(), COPY.toString(), "abc", HEX);
    }
  }

  /** "changed" and "missing" say nothing good about a copy, and nothing else is a sum. */
  @ParameterizedTest
  @ValueSource(strings = {"missing\n", "changed\n", "ok 17\n", "ok\nmore\n"})
  void aCopyHasOnlyOneGoodAnswer(String answer) {
    assertThatThrownBy(() -> saying(answer).keep(NAME, "abc", COPY, SUM))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  // How many at once. The program is a socket here, and each connection waits for its answer.

  private static final PracticeScope ONE = PracticeScope.of(UUID.randomUUID());
  private static final PracticeScope TWO = PracticeScope.of(UUID.randomUUID());
  private static final PracticeScope THREE = PracticeScope.of(UUID.randomUUID());
  private static final Cleared SCAN = new Cleared(COPY, NAME, "abc", 3, FileKind.PDF);

  private final BlockingQueue<SocketChannel> connections = new LinkedBlockingQueue<>();
  private final List<Content> open = new ArrayList<>();
  private Path folder;
  private ServerSocketChannel program;
  private volatile String answer;

  @BeforeEach
  void aProgram() throws IOException {
    // A short path, because the name of a socket can't be long.
    folder = Files.createTempDirectory(Path.of("/tmp"), "fa");
    var socket = folder.resolve("s");
    program = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
    program.bind(UnixDomainSocketAddress.of(socket));
    answer = "ok 3\nabc";
    Thread.ofVirtual()
        .start(() -> {
          while (program.isOpen()) {
            try {
              var channel = program.accept();
              channel.read(ByteBuffer.allocate(1000));
              channel.write(ByteBuffer.wrap(answer.getBytes(StandardCharsets.US_ASCII)));
              if (!answer.startsWith("ok")) {
                channel.close();
              }
              connections.add(channel);
            } catch (IOException _) {
              return;
            }
          }
        });
  }

  @AfterEach
  void noProgram() throws IOException {
    open.forEach(Content::close);
    program.close();
    for (var channel : connections) {
      channel.close();
    }
    Files.deleteIfExists(folder.resolve("s"));
    Files.delete(folder);
  }

  private Scans scans(Duration longest) {
    return new Scans(new S3ScanStore(folder.resolve("s"), SHORT, SHORT, longest), null);
  }

  private Optional<Content> read(Scans scans, PracticeScope practice, UUID by) {
    var content = scans.open(practice, by, SCAN);
    content.ifPresent(open::add);
    return content;
  }

  private Content read(Scans scans, PracticeScope practice) {
    return read(scans, practice, UUID.randomUUID()).orElseThrow();
  }

  private void assertNoPlace(Scans scans, PracticeScope practice) {
    assertThatThrownBy(() -> read(scans, practice))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  /** The place is given back by another thread. */
  private static void eventually(Runnable work) throws InterruptedException {
    for (var time = 0; ; time++) {
      try {
        work.run();
        return;
      } catch (TemporarilyUnavailableException e) {
        if (time == 100) {
          throw e;
        }
        Thread.sleep(50);
      }
    }
  }

  /** Two of one practice, and four of all. So no practice alone can keep out the others. */
  @Test
  void onePracticeNeverTakesAllPlaces() throws Exception {
    var scans = scans(LONG);
    read(scans, ONE);
    read(scans, ONE);
    assertNoPlace(scans, ONE);
    read(scans, TWO);
    var last = read(scans, TWO);
    assertNoPlace(scans, TWO);
    assertNoPlace(scans, THREE);
    last.close();
    eventually(() -> read(scans, THREE));
    assertNoPlace(scans, TWO);
  }

  /** So a link, which is nobody else, has one place at most. */
  @Test
  void nobodyReadsTwoAtOnce() throws Exception {
    var scans = scans(LONG);
    var link = UUID.randomUUID();
    var first = read(scans, ONE, link).orElseThrow();
    assertThatThrownBy(() -> read(scans, ONE, link))
        .isInstanceOf(TemporarilyUnavailableException.class);
    first.close();
    eventually(() -> read(scans, ONE, link));
  }

  /** The browser broke off after it had read a part, and that happens four times and more. */
  @Test
  void aPlaceIsFreeAfterABrowserBrokeOff() throws Exception {
    var scans = scans(LONG);
    var by = UUID.randomUUID();
    for (var time = 0; time < 2 * S3ScanStore.AT_ONCE; time++) {
      eventually(() -> {
        var content = read(scans, ONE, by).orElseThrow();
        try {
          assertThat(content.stream().read()).isEqualTo('a');
        } catch (IOException e) {
          throw new IllegalStateException(e);
        }
        content.close();
        content.close();
      });
    }
    // And the connection is closed, so the program behind it ends.
    var channel = connections.poll(10, TimeUnit.SECONDS);
    assertThat(channel.read(ByteBuffer.allocate(1))).isEqualTo(-1);
  }

  /** The program says that there is none, or fails. */
  @ParameterizedTest
  @ValueSource(strings = {"missing\n", "failed\n", ""})
  void aPlaceIsFreeWithoutAnAnswer(String without) throws Exception {
    var scans = scans(LONG);
    var by = UUID.randomUUID();
    answer = without;
    for (var time = 0; time < 2 * S3ScanStore.AT_ONCE; time++) {
      if (without.equals("missing\n")) {
        eventually(() -> assertThat(read(scans, ONE, by)).isEmpty());
      } else {
        assertThatThrownBy(() -> read(scans, ONE, by))
            .isInstanceOf(TemporarilyUnavailableException.class);
      }
    }
    answer = "ok 3\nabc";
    eventually(() -> read(scans, ONE, by));
  }

  /** Whoever gets one and never begins to read it keeps its place only for a time. */
  @Test
  void aPlaceIsFreeWhenTheTimeIsOver() throws Exception {
    var scans = scans(SHORT);
    for (var time = 0; time < 2; time++) {
      read(scans, ONE);
    }
    eventually(() -> read(scans, ONE));
  }

  /** But whoever still reads is counted, also when the program has ended. */
  @Test
  void whoeverStillReadsKeepsThePlaceOfThePractice() throws Exception {
    var scans = scans(SHORT);
    for (var time = 0; time < 2; time++) {
      read(scans, ONE).stream();
    }
    Thread.sleep(5 * SHORT.toMillis());
    assertNoPlace(scans, ONE);
    read(scans, TWO);
  }

  /** The socket drops whoever is one too many, so the server never asks for so many. */
  @Test
  void theSocketTakesAllThatTheServerAsksForAtOnce() throws IOException {
    assertThat(Files.readString(Path.of("../infra/server/units/filesacross-papers.socket")))
        .contains("\nMaxConnections=" + (S3ScanStore.AT_ONCE + 2) + "\n");
  }

  /** Slow readers never hold up somebody who confirms. */
  @Test
  void aCopyHasAPlaceOfItsOwn() {
    var store = new S3ScanStore(folder.resolve("s"), SHORT, SHORT, SHORT.multipliedBy(20));
    for (var time = 0; time < S3ScanStore.AT_ONCE; time++) {
      open.add(store.arrived(NAME, "abc", 3, () -> {}).orElseThrow());
    }
    assertThatThrownBy(() -> store.arrived(NAME, "abc", 3, () -> {}))
        .isInstanceOf(TemporarilyUnavailableException.class);
    answer = "missing\n";
    assertThat(store.sum(NAME, "abc")).isEmpty();
  }
}
