package com.filesacross.server.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.UploadStore;
import com.filesacross.core.files.UploadStore.StoredFile;
import com.filesacross.core.files.UploadStore.StoredPart;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * How the server reads infra/server/bin/upload-one. The program itself is tried by
 * LocalUploadStoreTest and by infra/tests.
 */
class UploadHelperTest {

  private static final UUID NAME = UUID.fromString("0190c1a0-0000-4000-8000-000000000001");
  private static final String SUM = "ab".repeat(32);
  private static final byte[] CHECKSUM = HexFormat.of().parseHex(SUM);
  private static final List<StoredPart> PARTS =
      List.of(new StoredPart(1, 5, "t1", CHECKSUM), new StoredPart(12, 6, "t2", CHECKSUM));

  private final List<String> questions = new ArrayList<>();

  private UploadHelper saying(String answer) {
    return new UploadHelper(question -> {
      questions.add(question);
      return answer;
    });
  }

  @Test
  void eachQuestionIsWrittenAsTheProgramReadsIt() {
    assertThat(saying("ok a.B-c_~=+/\n").start(NAME)).isEqualTo("a.B-c_~=+/");
    assertThat(saying("ok https://s.example/a?b=c\n").sign(NAME, "up", 3, 17, CHECKSUM))
        .isEqualTo("https://s.example/a?b=c");
    var parts =
        saying("ok 2\n1 5 t1 %s\n12 6 t2 %s\n".formatted(SUM, SUM)).parts(NAME, "up").orElseThrow();
    assertThat(parts).usingRecursiveComparison().isEqualTo(PARTS);
    assertThat(saying("ok 0\n").parts(NAME, "up")).hasValue(List.of());
    assertThat(saying("missing\n").parts(NAME, "up")).isEmpty();
    assertThat(saying("ok\n").complete(NAME, "up", PARTS)).isTrue();
    assertThat(saying("missing\n").complete(NAME, "up", PARTS)).isFalse();
    assertThat(saying("ok 0 t\n").find(NAME)).contains(new StoredFile(0, "t"));
    assertThat(saying("missing\n").find(NAME)).isEmpty();
    saying("ok\n").cancel(NAME, null);
    saying("ok\n").cancel(NAME, "up");
    assertThat(questions)
        .containsExactly(
            "start " + NAME,
            "sign " + NAME + " up 3 17 " + SUM,
            "list " + NAME + " up",
            "list " + NAME + " up",
            "list " + NAME + " up",
            "complete %s up 2\n1 t1 %s\n12 t2 %s".formatted(NAME, SUM, SUM),
            "complete %s up 2\n1 t1 %s\n12 t2 %s".formatted(NAME, SUM, SUM),
            "find " + NAME,
            "find " + NAME,
            "cancel " + NAME,
            "cancel " + NAME + " up");
  }

  private static final List<Consumer<UploadStore>> ALL =
      List.of(
          store -> store.start(NAME),
          store -> store.sign(NAME, "up", 1, 5, CHECKSUM),
          store -> store.parts(NAME, "up"),
          store -> store.complete(NAME, "up", PARTS),
          store -> store.find(NAME),
          store -> store.cancel(NAME, "up"));

  static Stream<Arguments> unknown() {
    return Stream.concat(
        Stream.of("", "\n", "failed\n", "ok", "missing", "OK\n", "ok \n", "ok\nmore\n", " ok\n")
            .flatMap(answer -> ALL.stream().map(call -> Arguments.of(answer, call))),
        Stream.of(
            Arguments.of("missing\n", ALL.get(0)),
            Arguments.of("ok a b\n", ALL.get(0)),
            Arguments.of("missing\n", ALL.get(1)),
            Arguments.of("ok javascript:x\n", ALL.get(1)),
            Arguments.of("ok https://s.example/a b\n", ALL.get(1)),
            // Cut off, or with more than it says.
            Arguments.of("ok 2\n1 5 t1 " + SUM + "\n", ALL.get(2)),
            Arguments.of("ok 1\n1 5 t1 " + SUM + "\n2 5 t1 " + SUM + "\n", ALL.get(2)),
            Arguments.of("ok 1\n1 5 t1 " + SUM.substring(1) + "\n", ALL.get(2)),
            Arguments.of("ok 1 2 3\n", ALL.get(4)),
            Arguments.of("missing\n", ALL.get(5))));
  }

  /** Nobody knows then, and the message holds nothing of the question or the answer. */
  @ParameterizedTest
  @MethodSource("unknown")
  void whateverElseItSaysNobodyKnows(String answer, Consumer<UploadStore> call) {
    assertThatThrownBy(() -> call.accept(saying(answer)))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .message()
        .doesNotContain(NAME.toString(), "s.example", SUM);
  }

  /** The way of production: one connection for each question. */
  @Test
  void theSocketCarriesAQuestionWithSeveralLines() throws Exception {
    // Not @TempDir: the path of such a socket can have only about 100 characters.
    var folder = Files.createTempDirectory(Path.of("/tmp"), "fa-uploads");
    var socket = folder.resolve("s");
    try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      server.bind(UnixDomainSocketAddress.of(socket));
      var expected = "complete %s up 2\n1 t1 %s\n12 t2 %s\n".formatted(NAME, SUM, SUM);
      var helper =
          Thread.ofVirtual()
              .start(() -> {
                try (var connection = server.accept()) {
                  var in = ByteBuffer.allocate(expected.length());
                  while (in.hasRemaining() && connection.read(in) >= 0) {
                    // until all of it is there
                  }
                  questions.add(new String(in.array(), StandardCharsets.US_ASCII));
                  connection.write(ByteBuffer.wrap("ok\n".getBytes(StandardCharsets.US_ASCII)));
                } catch (IOException e) {
                  questions.add(e.toString());
                }
              });
      var store = new S3UploadStore(socket, Duration.ofSeconds(2), Duration.ofSeconds(5));
      assertThat(store.complete(NAME, "up", PARTS)).isTrue();
      helper.join();
      assertThat(questions).containsExactly(expected);
    } finally {
      Files.deleteIfExists(socket);
      Files.delete(folder);
    }
    var gone = new S3UploadStore(socket, Duration.ofSeconds(1), Duration.ofSeconds(1));
    assertThatThrownBy(() -> gone.find(NAME)).isInstanceOf(TemporarilyUnavailableException.class);
  }
}
