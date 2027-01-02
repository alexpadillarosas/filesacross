package com.filesacross.server.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.RecordStore.Copied;
import com.filesacross.core.files.SavedAs;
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
  private static final SavedAs SAVED_AS = new SavedAs("7KQ-4TX-2.pdf");
  private static final Duration LONGEST = Duration.ofSeconds(7);

  private final List<String> copies = new ArrayList<>();
  private final List<String> locks = new ArrayList<>();
  private final List<String> removals = new ArrayList<>();
  private final List<String> links = new ArrayList<>();

  private RecordHelper saying(String answer) {
    return new RecordHelper(
        question -> {
          copies.add(question);
          return answer;
        },
        question -> {
          locks.add(question);
          return answer;
        },
        question -> {
          removals.add(question);
          return answer;
        },
        question -> {
          links.add(question);
          return answer;
        },
        LONGEST);
  }

  @Test
  void eachQuestionIsWrittenAsTheProgramReadsItAndGoesItsOwnWay() {
    saying("ok\n").copy(NAME, "abc-2", 17);
    saying("found 17\n").find(NAME);
    saying("ok\n").remove(NAME);
    saying("ok\n").lock(NAME);
    saying("missing\n").link(NAME, 17, SAVED_AS);
    assertThat(copies).containsExactly("copy " + NAME + " abc-2 17");
    assertThat(locks).containsExactly("lock " + NAME);
    assertThat(removals).containsExactly("find " + NAME, "remove " + NAME);
    assertThat(links).containsExactly("link " + NAME + " 17 7KQ-4TX-2.pdf");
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
    assertThatThrownBy(() -> saying(answer).lock(NAME))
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
  void aRemovalAndAMoveHaveOnlyOneGoodAnswer(String answer) {
    assertThatThrownBy(() -> saying(answer).lock(NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> saying(answer).remove(NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void anAddressIsGivenOutAsItIs() {
    var address = "https://invented.example/a/b?X-Amz-Date=1&one=attachment%3B%20x_~-.";
    var given = saying("ok " + address + "\n").link(NAME, 17, SAVED_AS).orElseThrow();
    assertThat(given.address()).isEqualTo(address);
    // It is a secret, so it never gets into a log by itself.
    assertThat(given.toString()).doesNotContain("invented");
    assertThat(saying("missing\n").link(NAME, 17, SAVED_AS)).isEmpty();
  }

  /** Nobody gets half an address, or one that is none. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "ok\n",
        "ok \n",
        "failed\n",
        "missing",
        "ok https://invented.example/a",
        "ok https://invented.example/a\nmore\n",
        "ok https://invented.example/a b\n",
        "ok javascript:alert(1)\n",
        "ok https://invented.example/\"><script>\n"
      })
  void anythingElseIsNoAddress(String answer) {
    assertThatThrownBy(() -> saying(answer).link(NAME, 17, SAVED_AS))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .message()
        .doesNotContain(NAME.toString(), "invented", "7KQ");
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
      var store =
          new S3RecordStore(
              socket,
              folder.resolve("none"),
              Duration.ofSeconds(2),
              Duration.ofSeconds(5),
              Duration.ofSeconds(5));
      assertThat(store.copy(NAME, "abc", 17)).isEqualTo(Copied.CHANGED);
      helper.join();
      assertThat(copies).containsExactly(expected);
      assertThat(store.longest()).isEqualTo(Duration.ofSeconds(7));
      // Downloads have a way of their own, so nobody who waits for a file waits for a copy.
      assertThatThrownBy(() -> store.link(NAME, 17, SAVED_AS))
          .isInstanceOf(TemporarilyUnavailableException.class);
      assertThat(copies).containsExactly(expected);
    } finally {
      Files.deleteIfExists(socket);
      Files.delete(folder);
    }
    var second = Duration.ofSeconds(1);
    var gone = new S3RecordStore(socket, socket, second, second, second);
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
    assertThat(new S3RecordStore(S3RecordStore.SOCKET, S3RecordStore.DOWNLOADS).longest())
        .isGreaterThan(Duration.ofSeconds(ends));
  }
}
