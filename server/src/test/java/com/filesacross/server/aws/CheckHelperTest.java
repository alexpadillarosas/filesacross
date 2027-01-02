package com.filesacross.server.aws;

import static com.filesacross.server.testing.TestPeople.ZEBEDEE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.FileCheck.Question;
import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.Wanted;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What the program that opens files says is never trusted. */
class CheckHelperTest {

  private static final Question QUESTION =
      new Question(
          UUID.fromString("0190c1a0-0000-4000-8000-0000000000f1"),
          "invented-1",
          123,
          FileKind.ZIP,
          EnumSet.of(FileKind.PDF, FileKind.XML),
          456,
          7,
          2,
          Duration.ofMinutes(5),
          300,
          6000,
          70_000,
          null);

  private static final Question COMPARING = comparing(ZEBEDEE);

  private static Question comparing(Wanted wanted) {
    return new Question(
        QUESTION.storedName(),
        QUESTION.tag(),
        QUESTION.size(),
        QUESTION.kind(),
        QUESTION.inside(),
        QUESTION.unpackedSize(),
        QUESTION.unpackedFiles(),
        QUESTION.unpackedLevels(),
        QUESTION.time(),
        QUESTION.searchedPages(),
        QUESTION.searchedLetters(),
        QUESTION.dots(),
        wanted);
  }

  private final List<String> asked = new ArrayList<>();

  private Answer look(String fetched, String said) {
    return look(QUESTION, fetched, said);
  }

  private Answer look(Question asking, String fetched, String said) {
    return new CheckHelper(
            question -> {
              asked.add(question);
              return fetched;
            },
            question -> {
              asked.add(question);
              return said;
            })
        .look(asking);
  }

  @Test
  void theFileIsFetchedAndThenLookedInto() {
    assertThat(look("ok\n", "STARTED\nPASSED\n")).isEqualTo(new Answer.Passed(null));
    assertThat(asked)
        .containsExactly(
            "fetch 0190c1a0-0000-4000-8000-0000000000f1 invented-1 123 456",
            "0190c1a0-0000-4000-8000-0000000000f1 ZIP PDF,XML 456 7 2 300 300 6000 70000 - - -");
  }

  @ParameterizedTest
  @ValueSource(strings = {"failed\n", "", "ok", "OK\n", "ok\nok\n"})
  void withoutTheFileNothingIsLookedInto(String fetched) {
    assertThat(look(fetched, "STARTED\nPASSED\n")).isEqualTo(new Answer.NotNow());
    assertThat(asked).hasSize(1);
  }

  /** A smaller one can still fit. */
  @Test
  void withoutRoomItOnlyWaits() {
    assertThat(look("no-room\n", "STARTED\nPASSED\n")).isEqualTo(new Answer.NoRoom());
    assertThat(asked).hasSize(1);
  }

  /** Waiting wouldn't bring it back, or make it right, or make it faster. */
  @ParameterizedTest
  @ValueSource(strings = {"missing\n", "wrong\n", "late\n"})
  void whatIsAboutTheFileIsATry(String fetched) {
    assertThat(look(fetched, "STARTED\nPASSED\n")).isEqualTo(new Answer.Nothing());
    assertThat(asked).hasSize(1);
  }

  @ParameterizedTest
  @EnumSource(RefusedWhy.class)
  void eachReasonIsKnownButNotWhatTheScannerOrAPersonSays(RefusedWhy why) {
    var isForeign = why == RefusedWhy.VIRUS || why == RefusedWhy.NOT_THEIRS;
    assertThat(look("ok\n", "STARTED\nREFUSED " + why + "\n"))
        .isEqualTo(
            isForeign || why.isAboutAnother()
                ? new Answer.Nothing()
                : new Answer.Refused(why, null));
    // About a person it can only say something when it was asked.
    assertThat(look(COMPARING, "ok\n", "STARTED\nREFUSED " + why + "\n"))
        .isEqualTo(isForeign ? new Answer.Nothing() : new Answer.Refused(why, null));
    // The name of an inner file would be the one of somebody else.
    assertThat(look(COMPARING, "ok\n", "STARTED\nREFUSED " + why + " eA==\n"))
        .isEqualTo(
            isForeign || why.isAboutAnother()
                ? new Answer.Nothing()
                : new Answer.Refused(why, "x"));
  }

  @ParameterizedTest
  @EnumSource(Compared.class)
  void eachResultIsKnownWhenItWasAsked(Compared compared) {
    var said = "STARTED\nPASSED " + compared + "\n";
    assertThat(look(COMPARING, "ok\n", said)).isEqualTo(new Answer.Passed(compared));
    assertThat(look("ok\n", said)).isEqualTo(new Answer.Nothing());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "PASSED\n",
        "PASSED \n",
        "PASSED matched\n",
        "PASSED MATCHED",
        "PASSED MATCHED MATCHED\n",
        "PASSED MATCHED\nPASSED MATCHED\n",
        "PASSED Zebedee\n"
      })
  void anythingElseThanAResultIsNoAnswer(String said) {
    assertThat(look(COMPARING, "ok\n", "STARTED\n" + said)).isEqualTo(new Answer.Nothing());
  }

  /** The socket carries only plain letters, and would turn others into question marks. */
  @Test
  void thePersonTravelsInTheQuestionAndNowhereElse() {
    var wanted = new Wanted("Zo\u00eb \u738b", "O'Brien -", LocalDate.of(1984, 3, 9));
    look(comparing(wanted), "ok\n", "STARTED\nPASSED MATCHED\n");
    assertThat(asked.get(0))
        .isEqualTo("fetch 0190c1a0-0000-4000-8000-0000000000f1 invented-1 123 456");
    var parts = asked.get(1).split(" ");
    assertThat(parts).hasSize(13);
    assertThat(asked.get(1)).matches("[!-~ ]+");
    assertThat(new String(Base64.getDecoder().decode(parts[10]), StandardCharsets.UTF_8))
        .isEqualTo(wanted.name());
    assertThat(new String(Base64.getDecoder().decode(parts[11]), StandardCharsets.UTF_8))
        .isEqualTo(wanted.previous());
    assertThat(parts[12]).isEqualTo("1984-03-09");
    look(COMPARING, "ok\n", "STARTED\nPASSED MATCHED\n");
    assertThat(asked.get(3)).endsWith(" - 1984-03-09");
  }

  private static String inner(byte[] name) {
    return "STARTED\nREFUSED DAMAGED " + Base64.getEncoder().encodeToString(name) + "\n";
  }

  @Test
  void theNameOfAnInnerFileComesWithIt() {
    var name = "Zoë/\uD83D\uDE00 x.pdf";
    assertThat(look("ok\n", inner(name.getBytes(StandardCharsets.UTF_8))))
        .isEqualTo(new Answer.Refused(RefusedWhy.DAMAGED, name));
    // Nothing that is private is in what a log would show.
    assertThat(new Answer.Refused(RefusedWhy.DAMAGED, name).toString()).doesNotContain("Zo");
    assertThat(look("ok\n", inner(new byte[] {(byte) 0xC3, 'a'}))).isEqualTo(new Answer.Nothing());
    assertThat(look("ok\n", inner(new byte[900]))).isEqualTo(new Answer.Nothing());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "PASSED",
        "PASSED\nPASSED\n",
        "passed\n",
        " PASSED\n",
        "PASSED ok\n",
        "REFUSED\n",
        "REFUSED DAMAGED",
        "REFUSED damaged\n",
        "REFUSED OTHER\n",
        "REFUSED DAMAGED \n",
        "REFUSED DAMAGED abc\n",
        "REFUSED DAMAGED a b\n",
        "REFUSED DAMAGED\nPASSED\n",
        "REFUSED DAMAGED <b>\n"
      })
  void whateverElseItSaysIsNoAnswer(String said) {
    assertThat(look("ok\n", "STARTED\n" + said)).isEqualTo(new Answer.Nothing());
  }

  /** The program couldn't begin, or something else answers. That is no fault of the file. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "PASSED\n",
        "REFUSED DAMAGED\n",
        "TIME_OVER\n",
        "STARTED",
        " STARTED\nPASSED\n"
      })
  void withoutItsFirstWordItNeverBegan(String said) {
    assertThat(look("ok\n", said)).isEqualTo(new Answer.NotNow());
  }

  @Test
  void itSaysWhenItsTimeWasOver() {
    assertThat(look("ok\n", "STARTED\nTIME_OVER\n")).isEqualTo(new Answer.TimeOver());
  }

  @Test
  void anEarlierCheckIsOverOnlyWhenTheProgramSaysSo() {
    for (var said : List.of("", "failed\n", "ok")) {
      assertThat(new CheckHelper(_ -> said, _ -> "").endAll()).as(said).isFalse();
    }
    assertThat(new CheckHelper(Path.of("/nowhere/a"), Path.of("/nowhere/a")).endAll()).isFalse();
    var questions = new ArrayList<String>();
    var helper =
        new CheckHelper(
            question -> {
              questions.add(question);
              return "ok\n";
            },
            _ -> "");
    assertThat(helper.endAll()).isTrue();
    assertThat(questions).containsExactly("empty");
  }

  /** As long as both programs may take, and each wait for a place. */
  @Test
  void theLongestTimeIsThatOfBothPrograms() {
    var helper = new CheckHelper(Path.of("/nowhere/one.sock"), Path.of("/nowhere/two.sock"));
    assertThat(helper.longest()).isEqualTo(Duration.ofSeconds(3 + 310 + 3 + 640));
  }

  /** The program can still be at work, and only the time says when it can't be any more. */
  @Test
  void whatWasCutOffIsNoAnswerEither() {
    var helper =
        new CheckHelper(
            _ -> "ok\n",
            _ -> {
              throw new TemporarilyUnavailableException("invented");
            });
    assertThatThrownBy(() -> helper.look(QUESTION))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void aProgramThatIsMissingSaysNothingAboutTheFile() {
    var nowhere = Path.of("/nowhere/invented.sock");
    assertThat(new CheckHelper(nowhere, nowhere).look(QUESTION)).isEqualTo(new Answer.NotNow());
    var questions = new ArrayList<String>();
    var helper =
        new CheckHelper(
            question -> {
              questions.add(question);
              return "ok\n";
            },
            _ -> {
              throw new HelperMissingException("invented", null);
            });
    assertThat(helper.look(QUESTION)).isEqualTo(new Answer.NotNow());
    // The file that was fetched doesn't stay.
    assertThat(questions).hasSize(2).last().isEqualTo("empty");
  }

  /** For example because a part of the release is missing. The connection then breaks off. */
  @Test
  void aProgramThatEndsBeforeItsQuestionNeverBegan() throws Exception {
    // Not @TempDir: the path of such a socket can have only about 100 characters.
    var folder = Files.createTempDirectory(Path.of("/tmp"), "fa-check");
    var socket = folder.resolve("s");
    try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      server.bind(UnixDomainSocketAddress.of(socket));
      var program =
          Thread.ofVirtual()
              .start(() -> {
                try (var connection = server.accept()) {
                  // The question is there, and nearly all of it stays unread.
                  connection.read(ByteBuffer.allocate(1));
                } catch (IOException _) {
                  // The answer of the helper says it.
                }
              });
      var way = new HelperSocket(socket, "check", 1, Duration.ofSeconds(2), Duration.ofSeconds(5));
      assertThat(new CheckHelper(_ -> "ok\n", way::ask).look(QUESTION))
          .isEqualTo(new Answer.NotNow());
      program.join();
    } finally {
      Files.deleteIfExists(socket);
      Files.delete(folder);
    }
  }

  @Test
  void theSocketsAreThoseOfTheUnits() throws Exception {
    var units = Path.of("../infra/server/units");
    assertThat(Files.readString(units.resolve("filesacross-fetch.socket")))
        .contains("\nListenStream=" + CheckHelper.FETCH_SOCKET + "\n");
    assertThat(Files.readString(units.resolve("filesacross-check.socket")))
        .contains("\nListenStream=" + CheckHelper.CHECK_SOCKET + "\n");
    assertThat(Files.readString(units.resolve("filesacross-scans.socket")))
        .contains("\nListenStream=" + ScanHelper.SOCKET + "\n");
  }
}
