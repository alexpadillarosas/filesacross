package com.filesacross.server.staff;

import static com.filesacross.server.testing.ReceivedFiles.INBOX;
import static com.filesacross.server.testing.ReceivedFiles.SYDNEY;
import static com.filesacross.server.testing.ReceivedFiles.moment;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Letter;
import com.filesacross.server.testing.ReceivedFiles;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestRecords;
import com.filesacross.transfers.requests.ReleaseWork;
import com.filesacross.transfers.requests.UnconfirmedRecords;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Received files that nobody confirms: two warnings, and then they are deleted (Story 4.8, FR-26).
 * The files come on 24 December 2026 at noon in Sydney, so their time is over on 23 January 2027.
 */
@ServerTest
class UnconfirmedRecordsTest {

  private static final String GONE = "UNCONFIRMED_FILES_DELETED";
  private static final String STATUS = "REQUEST_STATUS_CHANGED";
  private static final Instant START = moment("2026-12-24T12:00");
  private static final Instant END = moment("2027-01-23T12:00");
  private static final Duration SECOND = Duration.ofSeconds(1);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestRecords records;
  @Inject ReceivedFiles all;
  @Inject UnconfirmedRecords unconfirmed;
  @Inject EmailWorker emails;
  @Inject ReleaseWork releases;

  @BeforeEach
  void anOpenedRequest() {
    all.begin();
    clock.stopAt(START);
  }

  @AfterEach
  void nobodyAndNoFileIsNamed() {
    all.end();
  }

  /** What came, with the emails about it out of the way. */
  private List<String> received(int count) {
    // Each upload takes a millisecond of this clock, and the release is at the full hour.
    clock.stopAt(START.minusMillis(count));
    var files = all.receive(count);
    emails.sendDue();
    SentEmails.clear();
    return files;
  }

  private static Instant day(int number) {
    return START.atZone(SYDNEY).plusDays(number).toInstant();
  }

  private void choose(String setting, int value) {
    helper.asAdministrator(
        "INSERT INTO core.practice_setting (practice_id, key, value) VALUES ('%s', '%s', %d) ON CONFLICT (practice_id, key) DO UPDATE SET value = EXCLUDED.value"
            .formatted(all.practice().id(), setting, value));
  }

  /** The days that the warnings of this run name. */
  private static List<String> named(List<Email> sent) {
    assertThat(sent)
        .allSatisfy(email -> assertThat(email.subject()).startsWith("Files for 7KQ-4TX will be "));
    return sent.stream().map(email -> email.subject().replaceAll(".* on ", "")).toList();
  }

  private void assertKept(List<String> files) {
    assertThat(files).allSatisfy(file -> assertThat(all.stateOf(file)).isEqualTo("PASSED"));
    assertThat(all.history(GONE)).isEmpty();
    assertThat(all.outside()).isEmpty();
  }

  private void assertNotCollected(List<String> files) {
    assertNotCollected(files, 0);
  }

  private void assertNotCollected(List<String> files, int blocked) {
    assertThat(files)
        .allSatisfy(
            file -> assertThat(all.of(file, "state, name IS NULL")).isEqualTo("REMOVING t"));
    assertThat(all.status()).isEqualTo("NOT_COLLECTED");
    assertThat(all.history(GONE)).containsExactly(gone(files.size(), 1, blocked));
    assertThat(all.outside()).containsExactly("FILES_NOT_COLLECTED " + deliveryOf(files));
  }

  private static String gone(int files, int round, int blocked) {
    return GONE
        + " JOB {\"FILES\": %d, \"ROUND\": %d, \"NUMBER\": %d}".formatted(files, round, blocked);
  }

  private String deliveryOf(List<String> files) {
    return all.deliveryOf(files.getFirst());
  }

  // WARN, DAY_30

  @Test
  void twoWarningsAndThenTheyAreGone() {
    var files = received(2);
    assertThat(all.endOf(files.getFirst())).isEqualTo(END);
    for (var day : new int[] {1, 7, 22}) {
      assertThat(all.workAt(day(day))).isEmpty();
    }
    assertThat(all.workAt(day(23).minus(SECOND))).isEmpty();
    assertThat(all.workAt(day(23)))
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(INBOX);
          assertThat(email.subject())
              .isEqualTo("Files for 7KQ-4TX will be deleted on 23 January 2027");
          assertThat(email.text())
              .contains(
                  "The files for your request 7KQ-4TX are still in FilesAcross. We delete them for"
                      + " good on 23 January 2027. Sign in to FilesAcross to download and check"
                      + " them before then.");
        });
    for (var hour = 1; hour < 48; hour++) {
      assertThat(all.workAt(day(23).plus(Duration.ofHours(hour)))).isEmpty();
    }
    assertThat(all.workAt(day(28))).isEmpty();
    // Two hours earlier than a day before, so that a job that runs once an hour is never too late.
    var last = day(29).minus(Duration.ofHours(2));
    assertThat(all.workAt(last.minus(SECOND))).isEmpty();
    assertThat(named(all.workAt(last))).containsExactly("23 January 2027");
    assertThat(all.workAt(day(29))).isEmpty();
    assertThat(all.workAt(day(29).plus(Duration.ofHours(1)))).isEmpty();
    assertThat(all.workAt(END.minus(SECOND))).isEmpty();
    assertKept(files);
    all.signInAgain();
    all.download(files.getFirst()).then().statusCode(200);

    assertThat(all.workAt(END)).isEmpty();
    assertNotCollected(files);
    assertThat(all.history(STATUS).getLast()).contains("JOB", "NOT_COLLECTED");
    all.signInAgain();
    all.download(files.getFirst()).then().statusCode(404);
    all.remove();
    all.assertNoCopyIsLeft();
    // Nothing more comes of it.
    assertThat(all.workAt(day(60))).isEmpty();
    assertThat(all.history(GONE)).hasSize(1);
    all.signInAgain();
    var page = all.page();
    assertThat(page.getMap("signedForm")).isNotNull();
    assertThat(page.getList("history.event", String.class)).contains("FILES_RECEIVED", GONE);
    assertThat(all.count("transfers.receipt WHERE kind = 'DELIVERY'")).isEqualTo("0");
    // Nobody tells the Old Practice, whose visit ended weeks ago.
    var asked = all.opened().post("/released", null);
    asked.then().statusCode(200).body("released", equalTo(false)).body("files", hasSize(0));
  }

  /** Thirty days by the calendar, also when one of them has an hour more or less. */
  @ParameterizedTest
  @CsvSource({
    // Summer time ends on 4 April 2027, and begins on 3 October 2027.
    "2027-03-20T12:00, 2027-04-12T12:00, 2027-04-18T12:00, 2027-04-19T12:00",
    "2027-09-15T12:00, 2027-10-08T12:00, 2027-10-14T12:00, 2027-10-15T12:00",
    "2027-09-03T02:30, 2027-09-26T03:30, 2027-10-02T03:30, 2027-10-03T03:30"
  })
  void theCalendarOfThePracticeCounts(String start, String first, String last, String end) {
    var files = received(1);
    move(files.getFirst(), moment(start), moment(end));
    assertThat(all.workAt(moment(first).minus(Duration.ofHours(1)).minus(SECOND))).isEmpty();
    assertThat(all.workAt(moment(first))).hasSize(1);
    assertThat(all.workAt(moment(last).minus(Duration.ofHours(3)).minus(SECOND))).isEmpty();
    assertThat(all.workAt(moment(last))).hasSize(1);
    all.workAt(moment(end).minus(SECOND));
    assertKept(files);
    // Never less than 24 hours after the last one, also when the day has 23.
    all.workAt(moment(end).plus(Duration.ofHours(1)));
    assertNotCollected(files);
  }

  /**
   * The job runs once an hour, and not at a full one. Every email and the page say the same day.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "2027-01-23T23:30",
        // Summer time begins in this night, so this day has 23 hours.
        "2027-10-03T23:30",
        "2027-10-03T12:20",
        // And in this one it ends.
        "2027-04-04T23:30"
      })
  void theDayThatWasNamedNeverMoves(String at) {
    var files = received(1);
    var end = moment(at);
    move(files.getFirst(), end.atZone(SYDNEY).minusDays(30).toInstant(), end);
    var day = Letter.date(end.atZone(SYDNEY).toLocalDate());
    var warnings = new ArrayList<String>();
    var first = end.atZone(SYDNEY).minusDays(8).withMinute(15).toInstant();
    for (var run = first;
        run.isBefore(end.plus(Duration.ofHours(1)));
        run = run.plus(Duration.ofHours(1))) {
      warnings.addAll(named(all.workAt(run)));
      assertThat(all.stateOf(files.getFirst()))
          .as("%s", run)
          .isEqualTo(run.isBefore(end) ? "PASSED" : "REMOVING");
    }
    assertThat(warnings).containsExactly(day, day);
    assertNotCollected(files);
  }

  /** As if it had come at another time. */
  private void move(String file, Instant start, Instant end) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.delivery SET sent_at = '%1$s', released_at = '%1$s' WHERE id = '%3$s';
        UPDATE core.incoming_file SET passed_at = '%1$s', delete_at = '%2$s'
        WHERE subject_id = '%3$s'\
        """
            .formatted(start, end, all.deliveryOf(file)));
  }

  @Test
  void theEndIsGivenByTheCalendarAtTheRelease() {
    clock.stopAt(moment("2027-03-20T12:00").minusMillis(1));
    helper.asAdministrator(
        "SET LOCAL session_replication_role = replica; UPDATE core.access_grant SET expires_at = '2027-06-01'; UPDATE core.link_visit SET ends_at = '2027-06-01'");
    var later = all.receive(1);
    assertThat(all.endOf(later.getFirst())).isEqualTo(moment("2027-04-19T12:00"));
  }

  /** The settings, and the days of the first warning, of the last one and of the end. */
  @ParameterizedTest
  @CsvSource({
    "7, 7, 1, 1, 6, 7",
    "7, 1, 1, -1, 6, 7",
    "60, 14, 14, -1, 46, 60",
    "60, 14, 1, 46, 59, 60",
    // The last one is the longer one, so there is only this.
    "30, 3, 10, -1, 20, 30",
    // Both would be due before the files came. The first day has none.
    "7, 14, 14, -1, 1, 7"
  })
  void everySettingThatCanBeChosen(
      int kept, int first, int last, int firstDay, int lastDay, int endDay) {
    choose("record.unconfirmed-kept", kept);
    choose("record.unconfirmed-warning", first);
    choose("record.unconfirmed-last-warning", last);
    var files = received(1);
    for (var hour = 3; hour < endDay * 24; hour += 3) {
      var moment = START.plus(Duration.ofHours(hour));
      var isDue = moment.equals(day(firstDay)) || moment.equals(day(lastDay));
      assertThat(all.workAt(moment)).as("after %d hours", hour).hasSize(isDue ? 1 : 0);
    }
    assertKept(files);
    all.workAt(day(endDay));
    assertNotCollected(files);
  }

  /** What the practice was told when they came stays. */
  @Test
  void anotherSettingDoesNotMoveAnEnd() {
    var files = received(1);
    choose("record.unconfirmed-kept", 7);
    all.workAt(day(8));
    assertKept(files);
    assertThat(all.endOf(files.getFirst())).isEqualTo(END);
    // The warnings follow it at once.
    choose("record.unconfirmed-warning", 14);
    assertThat(all.workAt(day(16).minus(SECOND))).isEmpty();
    assertThat(named(all.workAt(day(16)))).containsExactly("23 January 2027");
  }

  /** They were warned about 14 days before. With 1 day now, they are warned about again then. */
  @Test
  void aShorterTimeForTheLastWarningWarnsAgain() {
    choose("record.unconfirmed-last-warning", 14);
    var files = received(1);
    assertThat(named(all.workAt(day(16)))).containsExactly("23 January 2027");
    choose("record.unconfirmed-last-warning", 1);
    var warned = new ArrayList<Integer>();
    for (var day = 17; day < 30; day++) {
      if (!all.workAt(day(day)).isEmpty()) {
        warned.add(day);
      }
    }
    assertThat(warned).containsExactly(23, 29);
    all.workAt(END);
    assertNotCollected(files);
  }

  // LATE_WARNING

  /** The job stood still. Whoever hears of it late still has a whole day. */
  @ParameterizedTest
  @ValueSource(ints = {29, 30, 45})
  void nothingGoesLessThanADayAfterTheLastWarning(int day) {
    var files = received(1);
    var late = day(day).plus(Duration.ofHours(5));
    assertThat(named(all.workAt(late)))
        .containsExactly(
            day == 29 ? "23 January 2027" : day == 30 ? "24 January 2027" : "8 February 2027");
    all.workAt(late.plus(Duration.ofDays(1)).minus(SECOND));
    assertKept(files);
    assertThat(all.workAt(late.plus(Duration.ofDays(1)))).isEmpty();
    assertNotCollected(files);
  }

  /** A last warning was written late, and then the practice lost its Reply Inbox. Its day stays. */
  @Test
  void theDayOfTheLastWarningStaysAlsoWithoutAReplyInbox() {
    var files = received(1);
    var late = END.plus(Duration.ofHours(5));
    assertThat(named(all.workAt(late))).containsExactly("24 January 2027");
    all.withoutInbox();
    all.workAt(late.plus(Duration.ofDays(1)).minus(SECOND));
    assertKept(files);
    all.workAt(late.plus(Duration.ofDays(1)));
    assertNotCollected(files);
  }

  /** No email leaves. Nothing is deleted before one did, and nobody gets one that is wrong. */
  @Test
  void aLastWarningThatHasNotLeftKeepsTheFiles() {
    var files = received(1);
    clock.stopAt(day(29));
    all.work();
    assertThat(all.waiting("FILES_DELETED_SOON")).hasSize(1);
    for (var hour = 0; hour < 5; hour++) {
      clock.stopAt(END.plus(Duration.ofHours(hour)));
      all.work();
      assertKept(files);
    }
    // The page doesn't name a day that is over.
    all.signInAgain();
    assertThat(all.page().getString("rounds[0].deletedOn")).isEqualTo("2027-01-23");
    // What waits names the wrong day by now. It is given up, and the next one is right.
    SentEmails.clear();
    emails.sendDue();
    assertThat(ReceivedFiles.sent()).isEmpty();
    var later = END.plus(Duration.ofHours(5));
    assertThat(named(all.workAt(later))).containsExactly("24 January 2027");
    assertThat(all.history(NOT_WARNED)).isEmpty();
    all.workAt(later.plus(Duration.ofDays(1)).minus(SECOND));
    assertKept(files);
    all.workAt(later.plus(Duration.ofDays(1)));
    assertNotCollected(files);
    assertThat(all.history(NOT_WARNED)).isEmpty();
  }

  /** The same for a week. Then they go all the same, and the log and the History say it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void withoutAnyEmailTheyAreKeptForAWeek(boolean isGivenUp) {
    var files = received(1);
    clock.stopAt(day(29));
    var logged = new Logged();
    Logger.getLogger("").addHandler(logged);
    try {
      for (var hour = -24; hour < 7 * 24; hour += 3) {
        clock.stopAt(END.plus(Duration.ofHours(hour)));
        all.work();
        if (isGivenUp) {
          helper.asAdministrator(
              "SET LOCAL session_replication_role = replica; DELETE FROM core.email WHERE template = 'FILES_DELETED_SOON'");
        }
        assertKept(files);
      }
      assertThat(logged.lines).noneMatch(line -> line.contains(WITHOUT));
      clock.stopAt(END.plus(Duration.ofDays(7)));
      all.work();
    } finally {
      Logger.getLogger("").removeHandler(logged);
    }
    assertNotCollected(files);
    assertThat(logged.lines).filteredOn(line -> line.contains(WITHOUT)).hasSize(1);
    assertThat(all.history(NOT_WARNED)).containsExactly(NOT_WARNED + " JOB {}");
    emails.sendDue();
    assertThat(ReceivedFiles.sent()).isEmpty();
  }

  private static final String NOT_WARNED = "DELETION_WARNING_NOT_DELIVERED";
  private static final String WITHOUT = "deleted without a last warning having left";

  /** What the server logs. */
  private static final class Logged extends Handler {
    private final List<String> lines = Collections.synchronizedList(new ArrayList<>());

    @Override
    public void publish(LogRecord one) {
      lines.add(one.getMessage());
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}
  }

  /** The Super Admin hears of it when the job itself is what fails. */
  @Test
  void filesThatAreNotDeletedOnTheirDayAreToldTheSuperAdmin() {
    var files = received(2);
    all.receive(all.other(), 1);
    all.workAt(day(29));
    emails.sendDue();
    all.fail("core.incoming_file", "UPDATE", "NEW.state = 'REMOVING'");
    all.workAt(END.plus(Duration.ofMinutes(1)));
    clock.stopAt(END.plus(Duration.ofHours(24)).minus(SECOND));
    releases.runDue();
    assertThat(alerts()).isEmpty();
    all.suspend();
    clock.stopAt(END.plus(Duration.ofHours(25)));
    releases.runDue();
    // Nothing is deleted of a practice that is suspended, so nothing is late.
    assertThat(alerts()).isEmpty();
    helper.asAdministrator(
        "SET LOCAL session_replication_role = replica; DELETE FROM core.practice_stop; UPDATE core.practice SET status = 'ACTIVE'");
    releases.runDue();
    assertThat(alerts())
        .singleElement()
        .asString()
        .contains(
            "3 files that New Practices received should have been deleted more than a day ago")
        .doesNotContain("7KQ-4TX", files.getFirst());
  }

  /** One that waits for its last warning isn't late before the week is over. */
  @Test
  void filesThatWaitForTheirWarningAreNotLate() {
    received(1);
    clock.stopAt(day(29));
    all.work();
    for (var day = 1; day <= 7; day++) {
      clock.stopAt(END.plus(Duration.ofDays(day)));
      releases.runDue();
      assertThat(alerts()).as("day %d", day).isEmpty();
    }
    clock.stopAt(END.plus(Duration.ofDays(8)).plus(SECOND));
    releases.runDue();
    assertThat(alerts()).hasSize(1);
  }

  private List<String> alerts() {
    return helper.asAdministrator("SELECT body FROM core.email WHERE template = 'SCANS_LATE'");
  }

  // The email that they came

  /** It names the day that is right when it leaves, and not when it was written. */
  @Test
  void theEmailThatTheyCameNamesTheDay() {
    all.receive(1);
    emails.sendDue();
    assertThat(ReceivedFiles.sent())
        .filteredOn(email -> email.to().equals(INBOX))
        .singleElement()
        .satisfies(email ->
            assertThat(email.text())
                .contains(
                    "We delete these files on 23 January 2027, or as soon as somebody has confirmed them."));
  }

  /** Words from before this release have no day. Nobody misses it: the standard ones are sent. */
  @Test
  void chosenWordsWithoutTheDayAreNotSent() {
    helper.asAdministrator(
        """
        INSERT INTO core.email_wording (template, version, subject, body, made_by, made_at)
        VALUES ('RECORD_ARRIVED', 1, 'Invented words for {REFERENCE}',
          'Invented words. Check every file before you add it to a record.', gen_random_uuid(), now())\
        """);
    all.receive(1);
    emails.sendDue();
    assertThat(ReceivedFiles.sent())
        .filteredOn(email -> email.to().equals(INBOX))
        .singleElement()
        .satisfies(email ->
            assertThat(email.subject() + email.text())
                .contains("We delete these files on 23 January 2027")
                .doesNotContain("Invented words"));
  }

  @Test
  void theEmailThatTheyCameNamesTheLaterDayAfterASuspension() {
    all.receive(1);
    all.suspend();
    clock.forward(Duration.ofDays(3));
    all.endSuspension();
    emails.sendDue();
    assertThat(ReceivedFiles.sent())
        .filteredOn(email -> email.to().equals(INBOX))
        .singleElement()
        .satisfies(email ->
            assertThat(email.text())
                .contains("We delete these files on 26 January 2027,")
                .doesNotContain("23 January"));
  }

  /** The last one takes the place of the first one, which never left. */
  @Test
  void onlyTheNewestWarningWaits() {
    received(1);
    clock.stopAt(day(23));
    all.work();
    clock.stopAt(day(29));
    all.work();
    assertThat(all.waiting("FILES_DELETED_SOON")).hasSize(1);
    emails.sendDue();
    assertThat(named(ReceivedFiles.sent())).containsExactly("23 January 2027");
  }

  // NO_INBOX

  @Test
  void withoutAReplyInboxTheTimeRunsAllTheSame() {
    var files = received(1);
    all.withoutInbox();
    for (var day : new int[] {23, 29}) {
      assertThat(all.workAt(day(day))).isEmpty();
    }
    all.workAt(END.minus(SECOND));
    assertKept(files);
    all.workAt(END);
    assertNotCollected(files);
    assertThat(all.count("core.email WHERE template = 'FILES_DELETED_SOON'")).isEqualTo("0");
  }

  // ROUNDS

  @Test
  void eachTimeHasItsOwnEndAndTheStatusWaitsForTheLast() {
    var first = received(2);
    clock.stopAt(day(10));
    var later = all.laterRound(first.getFirst(), 2, false);
    assertThat(named(all.workAt(day(23)))).containsExactly("23 January 2027");
    assertThat(named(all.workAt(day(29)))).containsExactly("23 January 2027");
    all.workAt(END);
    assertThat(first).allSatisfy(file -> assertThat(all.stateOf(file)).isEqualTo("REMOVING"));
    assertThat(all.stateOf(later)).isEqualTo("PASSED");
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(all.history(GONE)).containsExactly(gone(2, 1, 0));
    all.signInAgain();
    var page = all.page();
    assertThat(page.getList("rounds.round", Integer.class)).containsExactly(2);
    assertThat(page.getList("ended.round", Integer.class)).containsExactly(1);
    assertThat(Instant.parse(page.getString("ended[0].at"))).isEqualTo(END);

    assertThat(named(all.workAt(day(33)))).containsExactly("2 February 2027");
    assertThat(named(all.workAt(day(39)))).containsExactly("2 February 2027");
    all.workAt(day(40));
    assertThat(all.stateOf(later)).isEqualTo("REMOVING");
    assertThat(all.status()).isEqualTo("NOT_COLLECTED");
    assertThat(all.history(GONE)).containsExactly(gone(2, 1, 0), gone(1, 2, 0));
    // Enough for a restore to find each (RESTORED).
    assertThat(all.outside())
        .containsExactlyInAnyOrder(
            "FILES_NOT_COLLECTED " + deliveryOf(first),
            "FILES_NOT_COLLECTED " + all.deliveryOf(later));
  }

  /** What is left after the end of the first ones can still be confirmed. */
  @Test
  void theLaterOnesCanStillBeConfirmed() {
    var first = received(1);
    clock.stopAt(day(10));
    var later = all.laterRound(first.getFirst(), 2, true);
    all.workAt(day(29));
    all.workAt(END);
    all.signInAgain();
    all.confirm(List.of(later)).then().statusCode(204);
    assertThat(all.status()).isEqualTo("COMPLETE");
  }

  /** Somebody waits for something else then: for what was asked for again (4.9), or it is over. */
  @ParameterizedTest
  @ValueSource(strings = {"SENT", "OPENED", "BEING_CHECKED", "CLOSED", "COMPLETE"})
  void inAnotherStatusItStaysWhereItIs(String status) {
    var files = received(1);
    all.setStatus(status);
    all.workAt(day(29));
    all.workAt(END);
    assertThat(all.stateOf(files.getFirst())).isEqualTo("REMOVING");
    assertThat(all.status()).isEqualTo(status);
    assertThat(all.history(GONE)).hasSize(1);
    assertThat(all.history(STATUS)).noneMatch(line -> line.contains("NOT_COLLECTED"));
  }

  /** Not collected, closed, opened and sent again: what came the first time doesn't count. */
  @Test
  void whatComesAfterwardsHasItsOwnTime() {
    var first = received(1);
    all.workAt(day(29));
    all.workAt(END);
    assertNotCollected(first);
    clock.stopAt(day(33));
    all.setStatus("CLOSED");
    all.setStatus("SENT");
    clock.stopAt(day(35));
    var later = all.laterRound(first.getFirst(), 2, true);
    all.setStatus("RECEIVED");
    all.remove();
    assertThat(all.workAt(day(36))).isEmpty();
    all.signInAgain();
    assertThat(all.page().getList("rounds.round", Integer.class)).containsExactly(2);
    all.confirm(List.of(later)).then().statusCode(204);
    all.remove();
    all.assertNoCopyIsLeft();
  }

  /** Nobody could do anything about them, so nobody is warned, and they go on their day. */
  @Test
  void blockedFilesEndWithoutAWarning() {
    var files = received(2);
    files.forEach(all::findVirus);
    assertThat(all.workAt(day(23))).isEmpty();
    assertThat(all.workAt(day(29))).isEmpty();
    all.workAt(END.minus(SECOND));
    assertKept(files);
    all.workAt(END);
    assertNotCollected(files, 2);
    all.signInAgain();
    var page = all.page();
    assertThat(page.getInt("ended[0].files")).isEqualTo(2);
    assertThat(page.getInt("ended[0].blocked")).isEqualTo(2);
  }

  /** The other one can be downloaded, so somebody must hear of it. */
  @Test
  void oneBlockedFileDoesNotStopTheWarnings() {
    var files = received(2);
    all.findVirus(files.getFirst());
    assertThat(all.workAt(day(23))).hasSize(1);
    assertThat(all.workAt(day(29))).hasSize(1);
    all.workAt(END);
    assertNotCollected(files, 1);
  }

  /** All were blocked after the last warning, whose day stays. */
  @Test
  void theDayStaysWhenTheyAreBlockedAfterTheWarning() {
    var files = received(1);
    var late = END.plus(Duration.ofHours(5));
    assertThat(all.workAt(late)).hasSize(1);
    all.findVirus(files.getFirst());
    all.workAt(late.plus(Duration.ofDays(1)).minus(SECOND));
    assertKept(files);
    all.workAt(late.plus(Duration.ofDays(1)));
    assertNotCollected(files, 1);
  }

  // FROZEN

  private void suspended(int from, int until) {
    clock.stopAt(day(from));
    all.suspend();
    for (var day = from; day < until; day++) {
      assertThat(all.workAt(day(day).plus(Duration.ofHours(1)))).isEmpty();
    }
    clock.stopAt(day(until));
    all.endSuspension();
  }

  /** From when until when, and the days of the warnings afterwards and of the end. */
  @ParameterizedTest
  @CsvSource({
    // Before the first warning.
    "5, 8, 26, 32, 33",
    // Between the two. The first one named a day that isn't right any more.
    "25, 28, 28, 32, 33",
    // After the last one.
    "29, 31, 31, 31, 32",
    // Over the end.
    "28, 40, 40, 41, 42",
    // Longer than the whole time.
    "20, 60, 63, 69, 70"
  })
  void aSuspensionMovesTheEnd(int from, int until, int first, int last, int end) {
    var files = received(1);
    for (var day = 0; day <= from; day++) {
      all.workAt(day(day));
    }
    suspended(from, until);
    assertKept(files);
    var warned = new ArrayList<Integer>();
    for (var day = until; day < end; day++) {
      if (!all.workAt(day(day)).isEmpty()) {
        assertThat(named(ReceivedFiles.sent()))
            .containsExactly(Letter.date(LocalDate.of(2026, 12, 24).plusDays(end)));
        warned.add(day);
      }
    }
    assertThat(warned).containsExactlyElementsOf(new TreeSet<>(List.of(first, last)));
    all.workAt(day(end).minus(SECOND));
    assertKept(files);
    all.workAt(day(end));
    assertNotCollected(files);
  }

  @Test
  void twoSuspensionsCountTogether() {
    var files = received(1);
    suspended(2, 5);
    all.workAt(day(26));
    suspended(27, 31);
    assertThat(named(all.workAt(day(31)))).containsExactly("30 January 2027");
    assertThat(named(all.workAt(day(36)))).containsExactly("30 January 2027");
    all.workAt(day(37).minus(SECOND));
    assertKept(files);
    all.workAt(day(37));
    assertNotCollected(files);
  }

  /** The suspension came between the last warning and the end, and was over before it. */
  @Test
  void aWarningFromBeforeASuspensionIsNotEnough() {
    var files = received(1);
    all.workAt(day(29));
    clock.stopAt(day(29).plus(Duration.ofHours(2)));
    all.suspend();
    clock.forward(Duration.ofHours(1));
    all.endSuspension();
    var moment = day(29).plus(Duration.ofHours(4));
    assertThat(all.workAt(moment)).hasSize(1);
    all.workAt(moment.plus(Duration.ofDays(1)).minus(SECOND));
    assertKept(files);
    all.workAt(moment.plus(Duration.ofDays(1)));
    assertNotCollected(files);
  }

  /** The last warning was late, so the suspension began after the end and doesn't move it. */
  @Test
  void aSuspensionAfterTheEndNeedsANewWarningToo() {
    var files = received(1);
    assertThat(all.workAt(END.plus(Duration.ofHours(5)))).hasSize(1);
    clock.stopAt(END.plus(Duration.ofHours(6)));
    all.suspend();
    clock.stopAt(END.plus(Duration.ofHours(40)));
    all.endSuspension();
    assertThat(named(all.workAt(END.plus(Duration.ofHours(40)))))
        .containsExactly("26 January 2027");
    all.workAt(END.plus(Duration.ofHours(64)).minus(SECOND));
    assertKept(files);
    all.workAt(END.plus(Duration.ofHours(64)));
    assertNotCollected(files);
  }

  /** The practice was suspended before the warning left, so it names a day that isn't right. */
  @Test
  void anOldDayIsNotSentAfterASuspension() {
    received(1);
    clock.stopAt(day(23));
    all.work();
    all.suspend();
    clock.stopAt(day(26));
    all.endSuspension();
    emails.sendDue();
    assertThat(ReceivedFiles.sent()).isEmpty();
    assertThat(named(all.workAt(day(26).plus(SECOND)))).containsExactly("26 January 2027");
    assertThat(all.history("DELETION_WARNING_NOT_DELIVERED")).isEmpty();
  }

  @Test
  void thePageNamesTheDayAsTheEmails() {
    received(1);
    all.signInAgain();
    assertThat(all.page().getString("rounds[0].deletedOn")).isEqualTo("2027-01-23");
    suspended(2, 5);
    all.signInAgain();
    assertThat(all.page().getString("rounds[0].deletedOn")).isEqualTo("2027-01-26");
  }

  // At the same moment, and faults

  @Test
  void theJobTwiceAtOnceDoesEverythingOnce() throws Exception {
    var files = received(2);
    clock.stopAt(day(29));
    // Each email that is written, also one that the next one replaces.
    helper.asAdministrator(
        """
        CREATE SEQUENCE IF NOT EXISTS transfers.invented_count;
        ALTER SEQUENCE transfers.invented_count RESTART;
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          SECURITY DEFINER AS $$ BEGIN PERFORM nextval('transfers.invented_count'); RETURN NEW; END $$;
        CREATE TRIGGER invented_failure BEFORE INSERT ON core.email
          FOR EACH ROW WHEN (NEW.template = 'FILES_DELETED_SOON')
          EXECUTE FUNCTION transfers.invented_failure()\
        """);
    twice();
    assertThat(all.waiting("FILES_DELETED_SOON")).hasSize(1);
    assertThat(all.one("SELECT last_value || ' ' || is_called FROM transfers.invented_count"))
        .isEqualTo("1 true");
    helper.asAdministrator("DROP SEQUENCE transfers.invented_count");
    all.failNoMore();
    emails.sendDue();
    clock.stopAt(END);
    twice();
    assertNotCollected(files);
    assertThat(all.history(STATUS)).filteredOn(line -> line.contains("NOT_COLLECTED")).hasSize(1);
  }

  private void twice() throws Exception {
    Callable<Integer> run =
        () -> {
          unconfirmed.run(
              PracticeScope.of(all.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
          return 0;
        };
    for (var answer :
        helper.whileLocked(
            "SELECT id FROM core.practice WHERE id = '%s' FOR UPDATE"
                .formatted(all.practice().id()),
            run,
            run)) {
      answer.get();
    }
  }

  /** It is asked again under the lock: another end counts that somebody wrote meanwhile. */
  @Test
  void theEndIsAskedAgainUnderTheLock() throws Exception {
    var files = received(1);
    all.workAt(day(29));
    clock.stopAt(END);
    helper.whileItChanges(
        """
        SELECT id FROM core.practice WHERE id = '%s' FOR UPDATE;
        SET LOCAL session_replication_role = replica;
        UPDATE core.incoming_file SET delete_at = delete_at + interval '1 day'\
        """
            .formatted(all.practice().id()),
        () -> {
          unconfirmed.run(
              PracticeScope.of(all.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
          return 0;
        });
    assertKept(files);
  }

  /** The practice was suspended while the job waited for it. */
  @Test
  void aSuspensionAtTheEndKeepsThem() throws Exception {
    var files = received(1);
    all.workAt(day(29));
    clock.stopAt(END);
    helper.whileItChanges(
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
            .formatted(all.practice().id()),
        () -> {
          unconfirmed.run(
              PracticeScope.of(all.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
          return 0;
        });
    assertKept(files);
    assertThat(all.status()).isEqualTo("RECEIVED");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "core.incoming_file | UPDATE | NEW.state = 'REMOVING'",
        "core.outside_entry | INSERT | true",
        "core.history | INSERT | NEW.type = 'UNCONFIRMED_FILES_DELETED'",
        "transfers.request | UPDATE | NEW.status = 'NOT_COLLECTED'"
      })
  void aFaultAtTheEndUndoesAllOfIt(String table, String change, String when) {
    var files = received(2);
    all.workAt(day(29));
    all.fail(table, change, when);
    all.workAt(END);
    assertKept(files);
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(records.removed()).isEmpty();
    all.failNoMore();
    all.workAt(END.plus(Duration.ofHours(1)));
    assertNotCollected(files);
  }

  /** It was never written, so it doesn't count, and the next hour writes it. */
  @Test
  void aWarningThatFailsIsWrittenAgain() {
    var files = received(1);
    all.fail("core.email", "INSERT", "NEW.template = 'FILES_DELETED_SOON'");
    all.workAt(day(29));
    all.workAt(END);
    assertKept(files);
    all.failNoMore();
    assertThat(all.workAt(END.plus(Duration.ofHours(1)))).hasSize(1);
    all.workAt(END.plus(Duration.ofHours(24)));
    assertKept(files);
    all.workAt(END.plus(Duration.ofHours(25)));
    assertNotCollected(files);
  }

  /** One that fails doesn't hold up another one. */
  @Test
  void theOthersGoOn() {
    var files = received(1);
    var theirs = all.receive(all.other(), 1);
    all.workAt(day(29));
    all.fail(
        "core.incoming_file",
        "UPDATE",
        "NEW.state = 'REMOVING' AND NEW.id = '%s'".formatted(files.getFirst()));
    all.workAt(END.plus(Duration.ofMinutes(1)));
    assertKeptAlone(files);
    assertThat(all.stateOf(theirs.getFirst())).isEqualTo("REMOVING");
    assertThat(all.status(all.other())).isEqualTo("NOT_COLLECTED");
  }

  private void assertKeptAlone(List<String> files) {
    assertThat(files).allSatisfy(file -> assertThat(all.stateOf(file)).isEqualTo("PASSED"));
    assertThat(all.status()).isEqualTo("RECEIVED");
  }

  /** Somebody confirmed on the last day. */
  @Test
  void confirmedFilesAreNeverNotCollected() {
    all.downloaded(1);
    emails.sendDue();
    clock.stopAt(day(29));
    all.signInAgain();
    var files = helper.asAdministrator("SELECT id FROM core.incoming_file WHERE state = 'PASSED'");
    all.confirm(files).then().statusCode(204);
    emails.sendDue();
    assertThat(all.workAt(END)).isEmpty();
    assertThat(all.status()).isEqualTo("COMPLETE");
    assertThat(all.history(GONE)).isEmpty();
    assertThat(all.outside()).hasSize(1);
  }
}
