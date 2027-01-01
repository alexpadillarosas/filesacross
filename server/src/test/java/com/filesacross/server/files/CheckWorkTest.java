package com.filesacross.server.files;

import static com.filesacross.server.testing.ArrivedFiles.TAG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.CheckWork;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.FileCheck.Question;
import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.LateAlert;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.gate.Gate;
import com.filesacross.server.aws.CheckHelper;
import com.filesacross.server.testing.ArrivedFiles;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestChecks;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestPeople;
import com.filesacross.server.testing.TestScans;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What our own look into a file does, and what becomes of a file when it fails (Story 4.3). */
@ServerTest
class CheckWorkTest {

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject ArrivedFiles files;
  @Inject TestScans scanner;
  @Inject TestChecks checks;
  @Inject ScanWork scans;
  @Inject CheckWork work;
  @Inject Transactions transactions;
  @Inject IncomingFiles incoming;
  @Inject Gate gate;
  @Inject LateAlert alerts;

  private Practice practice;
  private Practice other;

  @BeforeEach
  void begin() {
    helper.startEmpty();
    var both = practices.add();
    practice = both.one();
    other = both.other();
    helper.asAdministrator(
        "TRUNCATE core.email, core.refused_file, core.incoming_file, core.incoming_part");
    clock.stopAt(clock.instant());
    helper.asAdministrator("DELETE FROM core.scan_alert");
    scanner.clear();
    checks.clear();
  }

  /** As after a start of the server. It remembers nothing of other tests. */
  private CheckWork anew() {
    return new CheckWork(transactions, incoming, checks, alerts, gate, clock);
  }

  @AfterEach
  void end() {
    clock.runNormally();
    checks.clear();
  }

  private UUID checking() {
    return files.add(practice.id(), "CHECKING");
  }

  private String stands(UUID file) {
    return files.of(file, "state, check_tries, taken_until IS NOT NULL");
  }

  /** The oldest first, over all practices, with the limits of the settings. */
  @Test
  void eachFileIsLookedIntoOnce() {
    helper.asAdministrator(
        """
        INSERT INTO core.setting VALUES ('upload.accept-zip', 2), ('upload.unpacked-size', 256),
          ('upload.unpacked-files', 100), ('upload.unpacked-levels', 1), ('upload.check-time', 2),
          ('upload.searched-pages', 300), ('upload.searched-letters', 6000)\
        """);
    var first = checking();
    clock.forward(Duration.ofSeconds(1));
    var second = files.add(other.id(), "CHECKING");
    var waiting = files.add(practice.id(), "SCANNING");
    work.runDue();
    work.runDue();
    assertThat(checks.asked()).extracting(one -> one.storedName()).containsExactly(first, second);
    var question = checks.asked().getFirst();
    assertThat(question.tag()).isEqualTo(TAG);
    assertThat(question.kind()).isEqualTo(FileKind.ZIP);
    assertThat(question.inside()).hasSize(5).doesNotContain(FileKind.ZIP);
    assertThat(question.unpackedSize()).isEqualTo(256L * 1024 * 1024);
    assertThat(question.unpackedFiles()).isEqualTo(100);
    assertThat(question.unpackedLevels()).isEqualTo(1);
    assertThat(question.time()).isEqualTo(Duration.ofMinutes(2));
    assertThat(question.searchedPages()).isEqualTo(300);
    assertThat(question.searchedLetters()).isEqualTo(6000);
    assertThat(question.wanted()).isEqualTo(TestPeople.ZEBEDEE);
    assertThat(stands(first)).isEqualTo("CLEARED 1 f");
    assertThat(stands(second)).isEqualTo("CLEARED 1 f");
    assertThat(files.stateOf(waiting)).isEqualTo("SCANNING");
  }

  @ParameterizedTest
  @EnumSource(value = RefusedWhy.class, mode = EnumSource.Mode.EXCLUDE, names = "VIRUS")
  void aRefusedOneGoesWithItsReason(RefusedWhy why) {
    var file = checking();
    checks.answer(new Answer.Refused(why, null));
    work.runDue();
    assertThat(stands(file)).isEqualTo("REMOVING 1 f");
    assertThat(files.whyOf(file)).isEqualTo(why.name());
  }

  /** It comes out of a file of a stranger. */
  @ParameterizedTest
  @CsvSource({
    "'a\u202Eb\u0000 \n c.exe', ab c.exe",
    "'<b>x</b>.pdf', <b>x</b>.pdf",
    "'\u200B', ''",
    "'', ''"
  })
  void theNameOfTheInnerFileIsCleaned(String inner, String kept) {
    var file = checking();
    checks.answer(new Answer.Refused(RefusedWhy.NOT_ACCEPTED, inner));
    work.runDue();
    assertThat(files.whyOf(file)).isEqualTo(("NOT_ACCEPTED " + kept).strip());
  }

  @Test
  void aNameThatIsTooLongIsLeftOut() {
    var file = checking();
    checks.answer(new Answer.Refused(RefusedWhy.NOT_ACCEPTED, "a".repeat(201)));
    work.runDue();
    assertThat(files.whyOf(file)).isEqualTo("NOT_ACCEPTED");
  }

  // What came of comparing it (Story 4.4)

  /** Only one result lets it go on, and none but a certain other person refuses it. */
  @ParameterizedTest
  @EnumSource(Compared.class)
  void onlyAMatchGoesOnByItself(Compared compared) {
    var file = checking();
    checks.answer(new Answer.Passed(compared));
    work.runDue();
    assertThat(files.of(file, "state, compared"))
        .isEqualTo((compared == Compared.MATCHED ? "CLEARED " : "NEEDS_CONFIRMATION ") + compared);
    assertThat(files.whyOf(file)).isEmpty();
    // It isn't looked into once more.
    clock.forward(Duration.ofDays(1));
    work.runDue();
    assertThat(checks.asked()).hasSize(1);
  }

  /** SEARCH_FAILS: a right file isn't refused because only the search can't bear it. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theLastTrySearchesNoPdf(boolean isTime) {
    var file = checking();
    checks.answer(question ->
        question.searchedPages() == 0
            ? new Answer.Passed(Compared.NOT_FOUND)
            : isTime ? new Answer.TimeOver() : new Answer.Nothing());
    for (var time = 1; time <= 3; time++) {
      work.runDue();
      clock.forward(Duration.ofMinutes(10));
    }
    assertThat(files.of(file, "state, compared, check_tries"))
        .isEqualTo("NEEDS_CONFIRMATION NOT_FOUND 3");
    var asked = checks.asked();
    assertThat(asked)
        .hasSize(isTime ? 2 : 3)
        .allMatch(question -> TestPeople.ZEBEDEE.equals(question.wanted()));
    assertThat(asked.subList(0, asked.size() - 1))
        .allMatch(question -> question.searchedPages() > 0);
  }

  /** Not even a program that always fails first lets a file about somebody else go on. */
  @ParameterizedTest
  @ValueSource(strings = {"late", "missing"})
  void whatAKnownFormSaysCountsInTheLastTryToo(String fetched) {
    var file = checking();
    var tries = new AtomicInteger();
    var said = new AtomicReference<String>();
    var helper =
        new CheckHelper(
            line ->
                line.equals("empty")
                    ? "ok\n"
                    : tries.incrementAndGet() < 3 ? fetched + "\n" : "ok\n",
            line -> {
              said.set(line);
              return "STARTED\nREFUSED OTHER_PERSON\n";
            });
    checks.answer(helper::look);
    for (var time = 1; time <= 3; time++) {
      assertThat(files.stateOf(file)).isEqualTo("CHECKING");
      work.runDue();
      clock.forward(Duration.ofMinutes(10));
    }
    assertThat(said.get().split(" ")).hasSize(12).endsWith("1984-03-09");
    assertThat(said.get().split(" ")[7]).isEqualTo("0");
    assertThat(files.whyOf(file)).isEqualTo("OTHER_PERSON");
  }

  /** V41: nobody is there that it must be about. No such file exists yet. */
  @Test
  void whatIsNoRecordGoesOnWithoutAQuestion() {
    var check = "incoming_file_purpose_check";
    var before =
        helper
            .asAdministrator(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = '%s'"
                    .formatted(check))
            .getFirst();
    helper.asAdministrator("ALTER TABLE core.incoming_file DROP CONSTRAINT " + check);
    try {
      var file = files.add(practice.id(), "SCANNING");
      helper.asAdministrator(
          "UPDATE core.incoming_file SET purpose = 'INVENTED' WHERE id = '" + file + "'");
      helper.asAdministrator(
          "UPDATE core.incoming_file SET state = 'CHECKING', checking_since = '%1$s', next_check = '%1$s' WHERE id = '%2$s'"
              .formatted(clock.instant(), file));
      work.runDue();
      assertThat(checks.asked()).singleElement().matches(question -> question.wanted() == null);
      assertThat(files.of(file, "state, compared IS NULL")).isEqualTo("CLEARED t");
      // And nobody can be asked about it afterwards, as about one that somebody confirmed.
      assertThatThrownBy(() ->
              helper.asAdministrator(
                  "UPDATE core.incoming_file SET state = 'NEEDS_CONFIRMATION', asked_at = now()"
                      + " WHERE id = '"
                      + file
                      + "'"))
          .hasMessageContaining("A file goes from one check to the next");
    } finally {
      helper.asAdministrator("TRUNCATE core.incoming_file, core.incoming_part");
      helper.asAdministrator(
          "ALTER TABLE core.incoming_file ADD CONSTRAINT " + check + " " + before);
    }
  }

  /** A program that should compare and says nothing about it clears nothing. */
  @Test
  void withoutAResultAPersonIsAsked() {
    var file = checking();
    checks.answer(new Answer.Passed(null));
    work.runDue();
    assertThat(files.of(file, "state, compared")).isEqualTo("NEEDS_CONFIRMATION NOT_FOUND");
  }

  @Test
  void aQuestionSaysNothingAboutThePersonInALog() {
    checking();
    work.runDue();
    assertThat(checks.asked().getFirst().toString() + TestPeople.ZEBEDEE)
        .doesNotContain("Zebedee")
        .doesNotContain("1984");
  }

  /** The database lets nothing pass without the right result, whoever writes it. */
  @ParameterizedTest
  @CsvSource({
    "CHECKING, CLEARED, NULL",
    "CHECKING, CLEARED, 'DIFFERENT'",
    "CHECKING, CLEARED, 'NOT_FOUND'",
    "CHECKING, CLEARED, 'NOT_READABLE'",
    "CHECKING, NEEDS_CONFIRMATION, NULL",
    "CHECKING, NEEDS_CONFIRMATION, 'MATCHED'",
    "CHECKING, CHECKING, 'MATCHED'",
    "NEEDS_CONFIRMATION, CLEARED, 'MATCHED'",
    "NEEDS_CONFIRMATION, CLEARED, NULL",
    "CLEARED, CLEARED, 'DIFFERENT'",
    "CHECKING, NEEDS_CONFIRMATION, 'OTHER'"
  })
  void aResultAndAStateBelongTogether(String from, String to, String compared) {
    var file = files.add(practice.id(), from);
    var value = compared.equals("NULL") ? "NULL" : "'" + compared + "'";
    assertThatThrownBy(() ->
            helper.asAdministrator(
                "UPDATE core.incoming_file SET state = '%s', compared = %s WHERE id = '%s'"
                    .formatted(to, value, file)))
        .hasMessageContaining("incoming_file");
    assertThat(files.stateOf(file)).isEqualTo(from);
  }

  // CHECK_DIES

  /** Three tries, 10 minutes apart. Then what can't be decided is refused. */
  @Test
  void withoutAnAnswerItIsTriedThreeTimes() {
    var file = checking();
    checks.answer(new Answer.Nothing());
    for (var time = 1; time <= 2; time++) {
      work.runDue();
      assertThat(stands(file)).isEqualTo("CHECKING " + time + " f");
      clock.forward(Duration.ofMinutes(10).minusSeconds(1));
      work.runDue();
      assertThat(checks.asked()).hasSize(time);
      clock.forward(Duration.ofSeconds(1));
    }
    work.runDue();
    assertThat(stands(file)).isEqualTo("REMOVING 3 f");
    assertThat(files.whyOf(file)).isEqualTo("NOT_SCANNABLE");
    assertThat(checks.asked()).hasSize(3);
  }

  /**
   * No room, or a program that is missing. It says nothing about the file, however long it lasts.
   */
  @Test
  void whatIsNotTheFaultOfTheFileIsNoTry() {
    var work = anew();
    var file = checking();
    var second = checking();
    checks.answer(new Answer.NotNow());
    for (var time = 1; time <= 5; time++) {
      work.runDue();
      // The next one would find the same, so it isn't even tried in this run.
      assertThat(checks.asked()).hasSize(time);
      clock.forward(Duration.ofMinutes(5));
    }
    assertThat(stands(file)).isEqualTo("CHECKING 0 f");
    assertThat(stands(second)).isEqualTo("CHECKING 0 f");
    checks.answer(TestChecks::passed);
    work.runDue();
    assertThat(files.stateOf(file)).isEqualTo("CLEARED");
    assertThat(files.stateOf(second)).isEqualTo("CLEARED");
  }

  /** It can still be at work, so no other file is written beside it. */
  @Test
  void whenNobodyKnowsWhetherItRunsAllOthersWait() {
    var file = checking();
    checks.answer(_ -> {
      throw new TemporarilyUnavailableException("invented");
    });
    work.runDue();
    assertThat(stands(file)).isEqualTo("CHECKING 1 t");
    var second = files.add(other.id(), "CHECKING");
    checks.answer(TestChecks::passed);
    clock.forward(TestChecks.LONGEST.minusSeconds(1));
    work.runDue();
    assertThat(files.stateOf(second)).isEqualTo("CHECKING");
    clock.forward(Duration.ofSeconds(1));
    work.runDue();
    assertThat(files.stateOf(second)).isEqualTo("CLEARED");
    assertThat(files.stateOf(file)).isEqualTo("CLEARED");
  }

  /** The server died, three times, always with this file. */
  @Test
  void aFileThatEndsTheServerIsNotTriedForEver() {
    var file = checking();
    helper.asAdministrator(
        "UPDATE core.incoming_file SET check_tries = 3, taken_until = '%s'"
            .formatted(clock.instant().plusSeconds(60)));
    work.runDue();
    assertThat(files.stateOf(file)).isEqualTo("CHECKING");
    clock.forward(Duration.ofSeconds(61));
    work.runDue();
    assertThat(checks.asked()).isEmpty();
    assertThat(files.whyOf(file)).isEqualTo("NOT_SCANNABLE");
  }

  /** An ordered stop cuts it off. Its thread is interrupted, and still writes that down. */
  @Test
  void anOrderedStopCostsNoTry() {
    var file = checking();
    var own = anew();
    checks.answer(_ -> {
      own.stop();
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("invented");
    });
    own.runDue();
    assertThat(Thread.interrupted()).isFalse();
    assertThat(stands(file)).isEqualTo("CHECKING 0 t");
    assertThat(
            helper.asAdministrator(
                "SELECT next_check <= '%s' FROM core.incoming_file".formatted(clock.instant())))
        .as("nothing speaks against the start")
        .containsExactly("t");
    var second = checking();
    own.runDue();
    assertThat(checks.asked()).hasSize(1);
    assertThat(files.stateOf(second)).isEqualTo("CHECKING");
  }

  /** The time that a program may take is far longer than most need, so one more try is enough. */
  @Test
  void aFileThatNeedsTooMuchTimeHasTwoTries() {
    var file = checking();
    checks.answer(new Answer.TimeOver());
    work.runDue();
    assertThat(stands(file)).isEqualTo("CHECKING 2 f");
    clock.forward(Duration.ofMinutes(10));
    work.runDue();
    assertThat(stands(file)).isEqualTo("REMOVING 3 f");
    assertThat(files.whyOf(file)).isEqualTo("TOO_MUCH");
    assertThat(checks.asked()).hasSize(2);
  }

  @Test
  void withoutRoomForOneTheOthersGoOn() {
    var file = checking();
    var second = checking();
    checks.answer(question ->
        question.storedName().equals(file) ? new Answer.NoRoom() : TestChecks.passed(question));
    work.runDue();
    assertThat(stands(file)).isEqualTo("CHECKING 0 f");
    assertThat(files.stateOf(second)).isEqualTo("CLEARED");
  }

  // Nobody holds up the others

  /** Also when it is due for longer, and another one was looked into last. */
  @Test
  void aFileWithATryLetsTheOthersGoFirst() {
    var work = anew();
    var slow = checking();
    checks.answer(new Answer.Nothing());
    work.runDue();
    checks.answer(TestChecks::passed);
    checking();
    work.runDue();
    clock.forward(Duration.ofMinutes(11));
    var another = checking();
    work.runDue();
    assertThat(checks.asked()).extracting(Question::storedName).endsWith(another, slow);
  }

  /** Whoever sends many files has them looked into between those of others. */
  @Test
  void theFilesOfOneRequestDoNotGoBeforeThoseOfAll() {
    var first = UUID.randomUUID();
    var second = UUID.randomUUID();
    var expected = new ArrayList<UUID>();
    var many = new ArrayList<UUID>();
    for (var time = 0; time < 4; time++) {
      many.add(files.add(practice.id(), first, "CHECKING", "a.pdf"));
      clock.forward(Duration.ofSeconds(1));
    }
    var few = new ArrayList<UUID>();
    for (var time = 0; time < 2; time++) {
      few.add(files.add(other.id(), second, "CHECKING", "b.pdf"));
      clock.forward(Duration.ofSeconds(1));
    }
    expected.addAll(List.of(many.get(0), few.get(0), many.get(1), few.get(1)));
    expected.addAll(List.of(many.get(2), many.get(3)));
    anew().runDue();
    assertThat(checks.asked())
        .extracting(one -> one.storedName())
        .containsExactlyElementsOf(expected);
  }

  /** One that had its try waits behind all new ones. */
  @Test
  void aFileThatWasTriedComesAfterNewOnes() {
    var slow = checking();
    checks.answer(new Answer.TimeOver());
    work.runDue();
    clock.forward(Duration.ofMinutes(10));
    var fresh = files.add(practice.id(), "CHECKING");
    checks.answer(TestChecks::passed);
    work.runDue();
    assertThat(checks.asked())
        .extracting(one -> one.storedName())
        .containsExactly(slow, fresh, slow);
  }

  /** Something about its row is wrong, in this test by a rule of the database. */
  @ParameterizedTest
  @ValueSource(strings = {"check_tries", "state"})
  void aFileThatCannotBeWrittenDownDoesNotStopTheOthers(String column) {
    var broken = checking();
    clock.forward(Duration.ofSeconds(1));
    var good = files.add(other.id(), "CHECKING");
    var work = anew();
    helper.asAdministrator(
        """
        CREATE FUNCTION core.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS 'BEGIN RAISE EXCEPTION ''invented''; END';
        CREATE TRIGGER invented_failure BEFORE UPDATE OF %s ON core.incoming_file
          FOR EACH ROW WHEN (OLD.id = '%s') EXECUTE FUNCTION core.invented_failure()\
        """
            .formatted(column, broken));
    try {
      work.runDue();
      assertThat(files.stateOf(good)).isEqualTo("CLEARED");
      assertThat(files.of(broken, "state, taken_until IS NOT NULL")).isEqualTo("CHECKING f");
      var tries = checks.asked().size();
      clock.forward(Duration.ofMinutes(10).minusSeconds(1));
      work.runDue();
      assertThat(checks.asked()).hasSize(tries);
    } finally {
      helper.asAdministrator("DROP FUNCTION core.invented_failure CASCADE");
    }
    clock.forward(Duration.ofSeconds(1));
    work.runDue();
    assertThat(files.stateOf(broken)).isEqualTo("CLEARED");
  }

  // After a start of the server

  /** What was at work is ended then, so nobody waits 16 minutes for it. */
  @Test
  void afterAStartNobodyWaitsForACheckThatIsOver() {
    var taken = checking();
    var next = files.add(other.id(), "CHECKING");
    helper.asAdministrator(
        "UPDATE core.incoming_file SET check_tries = 1, taken_until = '%s' WHERE id = '%s'"
            .formatted(clock.instant().plusSeconds(900), taken));
    var work = anew();
    checks.canEnd(false);
    work.runDue();
    work.runDue();
    // Nobody can say that it is over, so its time counts, and the question comes again.
    assertThat(checks.asked()).isEmpty();
    assertThat(checks.ended()).isEqualTo(2);
    checks.canEnd(true);
    work.runDue();
    assertThat(checks.ended()).isEqualTo(3);
    assertThat(stands(next)).isEqualTo("CLEARED 1 f");
    assertThat(stands(taken)).isEqualTo("CLEARED 2 f");
    // Only at the start: later, one that is taken really is at work.
    checking();
    work.runDue();
    assertThat(checks.ended()).isEqualTo(3);
  }

  // The alert

  private List<String> alerted() {
    return helper.asAdministrator("SELECT body FROM core.email WHERE template = 'SCANS_LATE'");
  }

  /** Three different files in a row, so it isn't about any of them. */
  @Test
  void aCheckThatDoesNotWorkIsToldAtOnce() {
    var work = anew();
    for (var time = 1; time <= 3; time++) {
      files.add(practice.id(), "CHECKING");
    }
    checks.answer(new Answer.NotNow());
    work.runDue();
    clock.forward(Duration.ofMinutes(5));
    work.runDue();
    assertThat(alerted()).isEmpty();
    clock.forward(Duration.ofMinutes(5));
    work.runDue();
    assertThat(alerted())
        .singleElement()
        .asString()
        .contains(
            "3 files that Old Practices uploaded wait for our own check of their contents, which"
                + " gives no answer.")
        .doesNotContain("Invented record");
  }

  @Test
  void oneFileAloneOrAnAnswerBetweenIsNoAlert() {
    var work = anew();
    checking();
    checks.answer(new Answer.Nothing());
    for (var time = 1; time <= 3; time++) {
      work.runDue();
      clock.forward(Duration.ofMinutes(10));
    }
    checking();
    work.runDue();
    checks.answer(new Answer.Refused(RefusedWhy.DAMAGED, null));
    checking();
    work.runDue();
    checks.answer(new Answer.Nothing());
    checking();
    work.runDue();
    assertThat(alerted()).isEmpty();
  }

  /** The files that are there go on by what they are, and nobody can add another one. */
  @Test
  void withAllKindsSwitchedOffTheOthersAreStillLookedInto() {
    helper.asAdministrator(
        """
        INSERT INTO core.setting VALUES ('upload.accept-pdf', 2), ('upload.accept-png', 2),
          ('upload.accept-jpg', 2), ('upload.accept-tiff', 2), ('upload.accept-xml', 2),
          ('upload.accept-zip', 2)\
        """);
    var file = checking();
    work.runDue();
    assertThat(checks.asked().getFirst().inside()).containsExactly(FileKind.values());
    assertThat(stands(file)).isEqualTo("CLEARED 1 f");
  }

  // ENDS_MEANWHILE

  @Test
  void aVirusThatIsFoundDuringTheCheckWins() {
    var file = checking();
    checks.answer(question -> {
      scanner.say(file, TAG, "COMPLETED", "THREATS_FOUND");
      scans.runDue();
      return TestChecks.passed(question);
    });
    work.runDue();
    assertThat(stands(file)).isEqualTo("REMOVING 1 f");
    assertThat(files.whyOf(file)).isEqualTo("VIRUS");
  }

  /** Removed, or its Request ended. No reason is left behind, and the others needn't wait. */
  @Test
  void aFileThatIsGivenUpDuringTheCheckStaysSo() {
    var file = checking();
    checks.answer(_ -> {
      helper.asAdministrator(
          """
          UPDATE core.incoming_file SET state = 'REMOVING', name = NULL, removing_since = '%1$s',
            next_try = '%1$s'\
          """
              .formatted(clock.instant()));
      return new Answer.Refused(RefusedWhy.DAMAGED, null);
    });
    work.runDue();
    assertThat(stands(file)).isEqualTo("REMOVING 1 f");
    assertThat(files.whyOf(file)).isEmpty();
  }

  /** The row is gone altogether. */
  @Test
  void aFileThatIsGoneDuringTheCheckIsNoProblem() {
    checking();
    checks.answer(question -> {
      helper.asAdministrator(
          """
          SET session_replication_role = replica;
          DELETE FROM core.incoming_file;
          SET session_replication_role = DEFAULT\
          """);
      return TestChecks.passed(question);
    });
    work.runDue();
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.refused_file"))
        .containsExactly("0");
  }

  /** Not even the first one, whoever writes it. */
  @ParameterizedTest
  @ValueSource(strings = {"SCANNING", "CHECKING", "NEEDS_CONFIRMATION", "CLEARED", "REMOVING"})
  void aFileCanOnlyBeginWithItsUpload(String state) {
    assertThatThrownBy(() ->
            helper.asAdministrator(
                """
                INSERT INTO core.incoming_file (id, practice_id, purpose, subject_id, stored_name, name,
                  size, modified, part_size, started_at, delete_at, state, finished_at, etag,
                  removing_since, next_try, checking_since, next_check)
                SELECT gen_random_uuid(), '%1$s', 'RECORD', gen_random_uuid(), gen_random_uuid(),
                  CASE '%2$s' WHEN 'REMOVING' THEN NULL ELSE 'a.pdf' END, 1, 1, 16777216, now(), now(),
                  '%2$s', now(), 'x', CASE '%2$s' WHEN 'REMOVING' THEN now() END,
                  CASE '%2$s' WHEN 'REMOVING' THEN now() END, now(), now()\
                """
                    .formatted(practice.id(), state)))
        .hasMessageContaining("begins with its upload");
  }

  /** What was scanned stays the same object, and what was looked into, too. */
  @ParameterizedTest
  @ValueSource(strings = {"SCANNING", "CHECKING", "NEEDS_CONFIRMATION", "CLEARED"})
  void anotherObjectNeverTakesItsPlace(String state) {
    var file = files.add(practice.id(), state);
    assertThatThrownBy(() ->
            helper.asAdministrator(
                "UPDATE core.incoming_file SET etag = 'another' WHERE id = '%s'".formatted(file)))
        .hasMessageContaining("stays the one that it is");
  }

  /** Even without that rule of the database, an answer counts only for what was looked into. */
  @Test
  void anAnswerAboutAnotherObjectSaysNothing() {
    checking();
    var isFirst = new AtomicBoolean(true);
    checks.answer(question -> {
      if (isFirst.getAndSet(false)) {
        helper.asAdministrator(
            """
            SET session_replication_role = replica;
            UPDATE core.incoming_file SET etag = 'another';
            SET session_replication_role = DEFAULT\
            """);
      }
      return TestChecks.passed(question);
    });
    work.runDue();
    assertThat(checks.asked()).extracting(Question::tag).containsExactly(TAG, "another");
  }

  /** The database itself lets no step be left out, whatever the program asks for. */
  @ParameterizedTest
  @CsvSource({
    "UPLOADING, CHECKING",
    "UPLOADING, CLEARED",
    "SCANNING, CLEARED",
    "SCANNING, NEEDS_CONFIRMATION",
    "CLEARED, SCANNING",
    "CLEARED, CHECKING"
  })
  void noStepCanBeLeftOut(String from, String to) {
    var file = files.add(practice.id(), from);
    assertThatThrownBy(() ->
            helper.asAdministrator(
                """
                UPDATE core.incoming_file SET state = '%s', name = 'a.pdf', checking_since = now(),
                  next_check = CASE '%s' WHEN 'CHECKING' THEN now() END, finished_at = now(),
                  etag = coalesce(etag, 'x'), removing_since = NULL, next_try = NULL
                WHERE id = '%s'\
                """
                    .formatted(to, to, file)))
        .hasMessageContaining("one check to the next");
  }
}
