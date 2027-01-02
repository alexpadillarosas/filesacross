package com.filesacross.server.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.RecordStore.Copied;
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
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * How the server reads infra/server/bin/record-one. The program itself is tried by
 * LocalUploadStoreTest and by infra/tests.
 */
class RecordHelperTest {

  private static final UUID NAME = UUID.fromString("0190c1a0-0000-4000-8000-000000000001");
  private static final Duration LONGEST = Duration.ofSeconds(7);

  private final List<String> copies = new ArrayList<>();
  private final List<String> removals = new ArrayList<>();

  private RecordHelper saying(String answer) {
    return new RecordHelper(
        question -> {
          copies.add(question);
          return answer;
        },
        question -> {
          removals.add(question);
          return answer;
        },
        LONGEST);
  }

  @Test
  void eachQuestionIsWrittenAsTheProgramReadsItAndGoesItsOwnWay() {
    saying("ok\n").copy(NAME, "abc-2", 17);
    saying("found 17\n").find(NAME);
    saying("ok\n").remove(NAME);
    assertThat(copies).containsExactly("copy " + NAME + " abc-2 17");
    assertThat(removals).containsExactly("find " + NAME, "remove " + NAME);
    assertThat(saying("").longest()).isEqualTo(LONGEST);
  }

  @ParameterizedTest
  @CsvSource({"ok, YES", "changed, CHANGED", "missing, GONE"})
  void threeAnswersSayWhatIsSo(String answer, Copied copied) {
    assertThat(saying(answer + "\n").copy(NAME, "abc", 17)).isEqualTo(copied);
  }

  /** Nobody knows then, and the message holds nothing of the question. */
  @ParameterizedTest
  @ValueSource(strings = {"", "\n", "failed\n", "ok", "OK\n", "ok \n", "ok\nmore\n", " ok\n"})
  void whateverElseItSaysNobodyKnows(String answer) {
    assertThatThrownBy(() -> saying(answer).copy(NAME, "abc", 17))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .message()
        .doesNotContain(NAME.toString(), "abc");
    assertThatThrownBy(() -> saying(answer).remove(NAME))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .message()
        .doesNotContain(NAME.toString());
  }

  @Test
  void aLookSaysHowLargeItIsOrThatThereIsNone() {
    assertThat(saying("found 17\n").find(NAME)).hasValue(17);
    assertThat(saying("found 0\n").find(NAME)).hasValue(0);
    assertThat(saying("missing\n").find(NAME)).isEmpty();
  }

  /** An original goes only after a good answer, so nothing else is one. */
  @ParameterizedTest
  @ValueSource(
      strings = {"", "ok\n", "failed\n", "found\n", "found 17", "found 017\n", "found -1\n"})
  void afterAnyOtherLookNobodyKnows(String answer) {
    assertThatThrownBy(() -> saying(answer).find(NAME))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .message()
        .doesNotContain(NAME.toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"missing\n", "changed\n"})
  void aRemovalHasOnlyOneGoodAnswer(String answer) {
    assertThatThrownBy(() -> saying(answer).remove(NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  /** The way of production: one connection for each question. */
  @Test
  void theSocketCarriesTheQuestion() throws Exception {
    // Not @TempDir: the path of such a socket can have only about 100 characters.
    var folder = Files.createTempDirectory(Path.of("/tmp"), "fa-records");
    var socket = folder.resolve("s");
    try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      server.bind(UnixDomainSocketAddress.of(socket));
      var expected = "copy %s abc 17\n".formatted(NAME);
      var helper =
          Thread.ofVirtual()
              .start(() -> {
                try (var connection = server.accept()) {
                  var in = ByteBuffer.allocate(expected.length());
                  while (in.hasRemaining() && connection.read(in) >= 0) {
                    // until all of it is there
                  }
                  copies.add(new String(in.array(), StandardCharsets.US_ASCII));
                  connection.write(
                      ByteBuffer.wrap("changed\n".getBytes(StandardCharsets.US_ASCII)));
                } catch (IOException e) {
                  copies.add(e.toString());
                }
              });
      var store = new S3RecordStore(socket, Duration.ofSeconds(2), Duration.ofSeconds(5));
      assertThat(store.copy(NAME, "abc", 17)).isEqualTo(Copied.CHANGED);
      helper.join();
      assertThat(copies).containsExactly(expected);
      assertThat(store.longest()).isEqualTo(Duration.ofSeconds(7));
    } finally {
      Files.deleteIfExists(socket);
      Files.delete(folder);
    }
    var gone = new S3RecordStore(socket, Duration.ofSeconds(1), Duration.ofSeconds(1));
    assertThatThrownBy(() -> gone.remove(NAME)).isInstanceOf(TemporarilyUnavailableException.class);
  }

  /** The server waits for longer than the unit lets the program run, and the unit for longer. */
  @Test
  void theServerNeverGivesUpBeforeTheProgramDoes() throws IOException {
    var unit =
        Pattern.compile("\nRuntimeMaxSec=(\\d+)\n")
            .matcher(
                Files.readString(Path.of("../infra/server/units/filesacross-records@.service")));
    var program =
        Pattern.compile("\nLONGEST = (\\d+)\n")
            .matcher(Files.readString(Path.of("../infra/server/bin/record-one")));
    assertThat(unit.find()).isTrue();
    assertThat(program.find()).isTrue();
    var ends = Integer.parseInt(unit.group(1));
    assertThat(Integer.parseInt(program.group(1))).isLessThan(ends);
    assertThat(new S3RecordStore(S3RecordStore.SOCKET).longest())
        .isGreaterThan(Duration.ofSeconds(ends));
  }
}
