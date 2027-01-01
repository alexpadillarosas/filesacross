package com.filesacross.server.files;

import static com.filesacross.server.testing.ArrivedFiles.TAG;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.server.testing.ArrivedFiles;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestScans;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What each result of the virus scanner does to a file (Story 4.3, AD-8, Q-14). */
@ServerTest
class ScanResultTest {

  /** Each kind of answer, and what it does to a file that waits for its scan. */
  private static final Map<List<String>, String> ANSWERS = new LinkedHashMap<>();

  static {
    ANSWERS.put(List.of("COMPLETED", "NO_THREATS_FOUND"), "CHECKING");
    ANSWERS.put(List.of("COMPLETED", "THREATS_FOUND"), "VIRUS");
    ANSWERS.put(List.of("INVENTED_LATER", "THREATS_FOUND"), "VIRUS");
    ANSWERS.put(List.of("SKIPPED", "UNSUPPORTED", "PASSWORD_PROTECTED"), "PASSWORD");
    ANSWERS.put(List.of("SKIPPED", "UNSUPPORTED", "EXTRACTED_LEVEL_LIMIT_EXCEEDED"), "TOO_MUCH");
    ANSWERS.put(List.of("SKIPPED", "UNSUPPORTED", "UNSUPPORTED_STORAGE_CLASS"), "NOT_SCANNABLE");
    ANSWERS.put(List.of("SKIPPED", "UNSUPPORTED"), "NOT_SCANNABLE");
    ANSWERS.put(List.of("SKIPPED", "ACCESS_DENIED", "UNAUTHORIZED_TO_GET_OBJECT"), "");
    ANSWERS.put(List.of("FAILED", "FAILED"), "");
    ANSWERS.put(List.of("FAILED", "NO_THREATS_FOUND"), "");
    ANSWERS.put(List.of("SKIPPED", "NO_THREATS_FOUND"), "");
    ANSWERS.put(List.of("COMPLETED", "NO_THREATS_FOUND", "INVENTED_LATER"), "");
    ANSWERS.put(List.of("COMPLETED", "UNSUPPORTED", "PASSWORD_PROTECTED"), "PASSWORD");
    ANSWERS.put(List.of("INVENTED_LATER", "UNSUPPORTED"), "NOT_SCANNABLE");
    ANSWERS.put(List.of("INVENTED_LATER", "INVENTED_LATER"), "");
  }

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject ArrivedFiles files;
  @Inject TestScans scanner;
  @Inject ScanWork scans;
  @Inject RemovalWork removals;
  @Inject EmailWorker emails;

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
    scanner.clear();
  }

  @AfterEach
  void end() {
    clock.runNormally();
    scanner.clear();
  }

  private void say(UUID file, String tag, List<String> answer) {
    scanner.say(
        file,
        tag,
        answer.get(0),
        answer.get(1),
        answer.subList(2, answer.size()).toArray(String[]::new));
  }

  /** Once, twice and late: the second time never changes anything. */
  @ParameterizedTest
  @ValueSource(
      strings = {"UPLOADING", "SCANNING", "CHECKING", "NEEDS_CONFIRMATION", "CLEARED", "REMOVING"})
  void eachResultInThisState(String state) {
    for (var answer : ANSWERS.entrySet()) {
      for (var tag : List.of(TAG, "another-object")) {
        var name = state + " " + answer.getKey() + " " + tag;
        var file = files.add(practice.id(), state);
        say(file, tag, answer.getKey());
        scans.runDue();

        var isLeft = state.equals("UPLOADING");
        assertThat(scanner.left()).as(name).isEqualTo(isLeft ? 1 : 0);
        var counts = tag.equals(TAG) && !isLeft && !state.equals("REMOVING");
        var isVirus = answer.getValue().equals("VIRUS");
        var does =
            counts && (isVirus || state.equals("SCANNING")) && !answer.getValue().isEmpty()
                ? answer.getValue()
                : "";
        var isRefused = !does.isEmpty() && !does.equals("CHECKING");
        var after = isRefused ? "REMOVING" : does.isEmpty() ? state : does;
        assertThat(files.stateOf(file)).as(name).isEqualTo(after);
        assertThat(files.whyOf(file)).as(name).isEqualTo(isRefused ? does : "");

        scanner.clear();
        if (!isVirus) {
          say(file, tag, answer.getKey());
          scans.runDue();
          assertThat(files.stateOf(file)).as(name).isEqualTo(after);
          assertThat(files.whyOf(file)).as(name).isEqualTo(isRefused ? does : "");
        }
        scanner.clear();
      }
    }
  }

  /** It was scanned before the page said that everything had arrived. */
  @Test
  void aResultThatIsTooEarlyCountsAtItsNextArrival() {
    var file = files.add(practice.id(), "UPLOADING");
    scanner.say(file, TAG, "COMPLETED", "NO_THREATS_FOUND");
    scans.runDue();
    helper.asAdministrator(
        """
        UPDATE core.incoming_file SET state = 'SCANNING', finished_at = '%s', etag = '%s'
        WHERE id = '%s'\
        """
            .formatted(clock.instant(), TAG, file));
    scans.runDue();
    assertThat(files.stateOf(file)).isEqualTo("SCANNING");
    scanner.comeAgain();
    scans.runDue();
    assertThat(files.stateOf(file)).isEqualTo("CHECKING");
    assertThat(scanner.left()).isZero();
  }

  @Test
  void aResultForANameThatNobodyKnowsIsRemoved() {
    scanner.say(UUID.randomUUID(), TAG, "COMPLETED", "THREATS_FOUND");
    scans.runDue();
    assertThat(scanner.left()).isZero();
  }

  /** The scanner learns new viruses each day, and nobody has got the file yet. */
  @ParameterizedTest
  @ValueSource(strings = {"CHECKING", "NEEDS_CONFIRMATION", "CLEARED"})
  void aVirusThatIsFoundLaterStillCounts(String state) {
    var file = files.add(practice.id(), state);
    clock.forward(Duration.ofDays(2));
    scanner.say(file, TAG, "COMPLETED", "THREATS_FOUND");
    scans.runDue();
    assertThat(files.stateOf(file)).isEqualTo("REMOVING");
    assertThat(files.whyOf(file)).isEqualTo("VIRUS");
    // Its name is only where the sender sees the reason.
    assertThat(files.of(file, "coalesce(name, 'none')")).isEqualTo("none");
  }

  /** If the message can't be removed, it comes again and finds everything done. */
  @Test
  void whileTheScannerIsAwayNothingChangesAndTheAlertStillGoes() {
    var file = files.add(practice.id(), "SCANNING");
    scanner.say(file, TAG, "COMPLETED", "NO_THREATS_FOUND");
    scanner.goDown();
    clock.forward(Duration.ofMinutes(30));
    scans.runDue();
    assertThat(files.stateOf(file)).isEqualTo("SCANNING");
    assertThat(alerts()).hasSize(1);
    scanner.comeBack();
    scans.runDue();
    assertThat(files.stateOf(file)).isEqualTo("CHECKING");
  }

  // LATE_SCAN

  private List<String> alerts() {
    return helper.asAdministrator(
        """
        SELECT body FROM core.email WHERE template = 'SCANS_LATE' AND practice_id IS NULL
          AND recipient IS NULL ORDER BY due_at, id\
        """);
  }

  @ParameterizedTest
  @CsvSource({"30, 5", "10, 1", "240, 10"})
  void aLateScanIsAskedForAgainButNeverWithoutAnEnd(int minutes, int most) {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('upload.scan-late', " + minutes + ")");
    helper.asAdministrator("INSERT INTO core.setting VALUES ('upload.scan-tries', " + most + ")");
    clock.stopAt(clock.instant());
    var file = files.add(practice.id(), "SCANNING");
    for (var time = 1; time <= most + 3; time++) {
      clock.forward(Duration.ofMinutes(minutes).minusSeconds(1));
      scans.runDue();
      assertThat(scanner.asked()).hasSize(Math.min(time - 1, most));
      clock.forward(Duration.ofSeconds(1));
      scans.runDue();
      scans.runDue();
      assertThat(scanner.asked()).hasSize(Math.min(time, most)).containsOnly(file);
    }
    assertThat(files.of(file, "state, scan_tries")).isEqualTo("SCANNING " + most);
    // A result that comes in the end still counts.
    scanner.say(file, TAG, "COMPLETED", "NO_THREATS_FOUND");
    scans.runDue();
    assertThat(files.stateOf(file)).isEqualTo("CHECKING");
  }

  /** The time and the try are written down first, so an answer that never came costs one. */
  @Test
  void aScanThatCannotBeAskedForCountsToo() {
    var file = files.add(practice.id(), "SCANNING");
    var second = files.add(other.id(), "SCANNING");
    clock.forward(Duration.ofMinutes(31));
    scanner.goDown();
    scans.runDue();
    // The others would only find out the same.
    assertThat(scanner.asked()).hasSize(1);
    scanner.comeBack();
    scans.runDue();
    assertThat(scanner.asked()).containsExactlyInAnyOrder(file, second);
  }

  @Test
  void anOutageGivesOneAlertEachDayAndNotOneForEachFile() {
    clock.stopAt(clock.instant());
    files.add(practice.id(), "SCANNING");
    files.add(other.id(), "SCANNING");
    scans.runDue();
    assertThat(alerts()).isEmpty();
    clock.forward(Duration.ofMinutes(30));
    scans.runDue();
    assertThat(alerts()).hasSize(1);
    assertThat(alerts().getFirst())
        .contains(
            "2 files that Old Practices uploaded wait for the virus scanner, which gives no result."
                + " Until they are checked, nobody can open them. FilesAcross asks again by itself,"
                + " but not without an end.")
        .doesNotContain("Invented record");
    files.add(practice.id(), "SCANNING");
    clock.forward(Duration.ofHours(24).minusSeconds(1));
    scans.runDue();
    assertThat(alerts()).hasSize(1);
    clock.forward(Duration.ofSeconds(1));
    scans.runDue();
    assertThat(alerts()).hasSize(2).last().asString().contains("3 files");
  }

  /** The whole way, up to the mailbox. Nobody else would learn of it. */
  @Test
  void theAlertReachesTheSuperAdmin() {
    helper.account();
    SentEmails.clear();
    files.add(practice.id(), "SCANNING");
    clock.forward(Duration.ofMinutes(30));
    scans.runDue();
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(SignInHelper.EMAIL);
          assertThat(email.subject()).isEqualTo("Files wait too long in FilesAcross");
          assertThat(email.text()).contains("1 file that an Old Practice uploaded waits");
        });
    assertThat(helper.asAdministrator("SELECT state FROM core.email WHERE template = 'SCANS_LATE'"))
        .containsExactly("SENT");
  }

  /** Each has its own limit, and says what is wrong. */
  @ParameterizedTest
  @CsvSource({
    "SCANNING, 30, 'waits for the virus scanner, which gives no result. Until it is checked, nobody can open it. FilesAcross asks again by itself, but not without an end.'",
    "CHECKING, 60, 'waits for our own check of its contents, which gives no answer. Until it is checked, nobody can open it. FilesAcross tries again by itself, but not without an end.'",
    "REMOVING, 1440, 'should have been deleted more than a day ago, and is still there. Nobody can open it. FilesAcross tries again by itself.'"
  })
  void eachWaitHasItsOwnWords(String state, int minutes, String words) {
    clock.stopAt(clock.instant());
    files.add(practice.id(), state);
    clock.forward(Duration.ofMinutes(minutes).minusSeconds(1));
    scans.runDue();
    assertThat(alerts()).isEmpty();
    clock.forward(Duration.ofSeconds(1));
    scans.runDue();
    assertThat(alerts())
        .hasSize(1)
        .first()
        .asString()
        .contains("1 file that an Old Practice uploaded " + words);
  }

  @Test
  void aPracticeThatIsSuspendedHasItsFilesCheckedToo() {
    var file = files.add(practice.id(), "SCANNING");
    practices.suspend(practice);
    scanner.say(file, TAG, "COMPLETED", "THREATS_FOUND");
    scans.runDue();
    assertThat(files.whyOf(file)).isEqualTo("VIRUS");
  }

  /** The same result in two threads at once: the row of the file lets one after the other in. */
  @Test
  void theSameResultTwiceAtOnceRefusesOnce() throws Exception {
    var file = files.add(practice.id(), "SCANNING");
    scanner.say(file, TAG, "COMPLETED", "THREATS_FOUND");
    // Without the lock, the second one would find a reason that is there already, and fail.
    var errors = new ArrayList<String>();
    var recorder =
        new Handler() {
          @Override
          public void publish(LogRecord line) {
            if (line.getLevel().intValue() >= Level.SEVERE.intValue()) {
              synchronized (errors) {
                errors.add(line.getMessage());
              }
            }
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    Logger.getLogger("").addHandler(recorder);
    var both =
        helper.<Object>whileLocked(
            "SELECT 1 FROM core.incoming_file WHERE id = '%s' FOR UPDATE".formatted(file),
            () -> {
              scans.runDue();
              return null;
            },
            () -> {
              scanner.comeAgain();
              scans.runDue();
              return null;
            });
    try {
      for (var one : both) {
        one.get();
      }
    } finally {
      Logger.getLogger("").removeHandler(recorder);
    }
    assertThat(errors).isEmpty();
    assertThat(files.whyOf(file)).isEqualTo("VIRUS");
    assertThat(scanner.left()).isZero();
  }
}
