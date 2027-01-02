package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.RemindedRequests.moment;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.EmailedForm;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SeenTasks;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TaskWays;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.EndNotices;
import com.filesacross.transfers.requests.LinkExtensions;
import com.filesacross.transfers.requests.NeedsYou;
import com.filesacross.transfers.requests.OpenResult;
import com.filesacross.transfers.requests.OpenedRequest;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.PatientMessages;
import com.filesacross.transfers.requests.ReadingPlaces;
import com.filesacross.transfers.requests.ReminderPlans;
import com.filesacross.transfers.requests.RequestAnswers;
import com.filesacross.transfers.requests.Requests;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.Task;
import com.filesacross.transfers.requests.TaskReason;
import com.filesacross.transfers.requests.TasksNow;
import jakarta.inject.Inject;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Everything that waits for somebody is listed once, for whoever can do it, and goes by itself
 * (Story 5.6, FR-21). {@link TaskWays} has how each reason comes and goes.
 */
@ServerTest
class NeedsYouTest {

  private static final Logger LOG = Logger.getLogger(NeedsYouTest.class);
  private static final Duration SECOND = Duration.ofSeconds(1);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject EmailedForm emailed;
  @Inject TaskWays ways;
  @Inject SeenTasks seen;
  @Inject DataSource database;
  @Inject ReadingPlaces places;
  @Inject Gate gate;
  @Inject LinkKeys keys;
  @Inject RequestAnswers answers;
  @Inject EndNotices notices;
  @Inject PatientMessages messages;
  @Inject ReminderPlans reminders;
  @Inject LinkExtensions extensions;
  @Inject UploadSwitch uploads;

  private int references;

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private void sameEverywhere(Practice practice) {
    for (var role : List.of("STAFF", "PRACTICE_ADMIN")) {
      seen.areTheSameEverywhere(practice, practices.person(practice, role));
    }
  }

  private List<String> reasonsOf(Sent which) {
    return seen.reasons(which.practice(), "request-" + which.request());
  }

  private void change(String sql) {
    helper.asAdministrator("SET LOCAL session_replication_role = replica; " + sql);
  }

  // EACH_REASON

  /** Before its files are here, and after it was sent. Nothing else waits once it is Complete. */
  @ParameterizedTest
  @EnumSource(TaskReason.class)
  void whatArrivedAnotherWayNeedsNobody(TaskReason reason) {
    var waiting = ways.begin(reason);
    var canArrive =
        switch (reason) {
          case REFUSED,
              CANNOT_UPLOAD,
              LOCKED,
              CHANGE_PROPOSED,
              ADDRESS_REPLACED,
              CONFIRMED_AGAIN,
              EMAIL_RETURNED,
              RAN_OUT,
              NOT_OPENED,
              TELL_PATIENT,
              TO_SEND,
              FILE_OF_ANOTHER,
              FILE_OF_SEVERAL,
              LINK_ENDS ->
              true;
          case RECORD_ARRIVED,
              FILE_BLOCKED,
              RECORD_BLOCKED,
              NOT_COLLECTED,
              FORM_RETURNED,
              FORM_ADDRESS,
              FORM_LOCKED,
              FORM_UNSIGNED,
              FORM_OVER,
              SECOND_CALL,
              DECIDE_CHANGE ->
              false;
        };
    if (waiting.request() == null) {
      assertThat(canArrive).isFalse();
      return;
    }
    var staff = practices.person(waiting.practice(), "STAFF");
    var session = practices.sessionOf(staff);
    var path =
        "/api/staff/practices/%s/requests/%s/"
            .formatted(waiting.practice().id(), waiting.request());
    var page =
        postIn(session, path + "open", Map.of("page", UUID.randomUUID(), "openedBy", staff.email()))
            .jsonPath();
    assertThat(page.getMap("arriving") != null).isEqualTo(canArrive);
    if (!canArrive) {
      return;
    }
    postIn(
            session,
            path + "arrived",
            Map.of(
                "pressedBy",
                staff.email(),
                "route",
                "PAPER",
                "status",
                page.getString("status"),
                "since",
                page.getString("since"),
                "telling",
                page.getString("arriving.telling")))
        .then()
        .statusCode(204);
    // A call to the Patient stays, because that is about what they must still hear.
    assertThat(seen.ids(waiting.practice()))
        .isEqualTo(reason == TaskReason.TELL_PATIENT ? List.of(waiting.task()) : List.of());
    sameEverywhere(waiting.practice());
  }

  @ParameterizedTest
  @EnumSource(TaskReason.class)
  void eachReasonComesAndGoesByItself(TaskReason reason) {
    var waiting = ways.begin(reason);
    var practice = waiting.practice();

    var rows = seen.of(practice);
    assertThat(rows.getList("tasks.id")).containsExactly(waiting.task());
    // Files with a virus are never the only ones here, because then it is another reason.
    assertThat(rows.getList("tasks[0].reasons.reason"))
        .isEqualTo(
            reason == TaskReason.FILE_BLOCKED
                ? List.of("RECORD_ARRIVED", "FILE_BLOCKED")
                : List.of(reason.name()));
    assertThat(rows.getString("tasks[0].step")).isEqualTo(reason.step().name());
    assertThat(rows.getBoolean("tasks[0].call")).isEqualTo(reason.call() != null);
    assertThat(rows.getString("tasks[0].reasons[0].about"))
        .isEqualTo(reason.call() == null ? null : reason.call().name());
    assertThat(rows.getString("tasks[0].request")).isEqualTo(waiting.request());
    sameEverywhere(practice);

    waiting.isSolved();

    assertThat(seen.ids(practice)).isEmpty();
    sameEverywhere(practice);
  }

  /** Nothing is there before, so nothing but the reason itself brought its row. */
  @Test
  void nothingWaitsAtFirst() {
    ways.begin();
    all.sent();
    all.opened();
    for (var practice : List.of(all.one(), all.two())) {
      assertThat(seen.ids(practice)).isEmpty();
      sameEverywhere(practice);
    }
  }

  // SEVERAL, and what a row says

  @Test
  void severalReasonsAreOneRow() {
    ways.begin();
    var which = all.sent();
    ways.lock(which);
    clock.stopAt(moment("2027-02-16T12:00"));
    var other = practices.person(all.two(), "STAFF");
    ways.propose(all.two(), other, which.entry(), which.address(), "new@middle.example");

    var rows = seen.of(all.one());
    assertThat(rows.getList("tasks.id")).containsExactly("request-" + which.request());
    assertThat(reasonsOf(which)).containsExactly("LOCKED", "CHANGE_PROPOSED");
    assertThat(rows.getString("tasks[0].step")).isEqualTo("PHONE_OLD_PRACTICE");
    assertThat(rows.getString("tasks[0].phone")).startsWith("02555");
    // Neither who, nor since when, nor what.
    assertThat(seen.ask(all.one(), practices.person(all.one(), "STAFF"), "needs-you").asString())
        .doesNotContain("new@middle.example", all.two().name(), other.email(), "T01:", "T02:");
    sameEverywhere(all.one());
  }

  /** Only three fields can hold something about a Patient, so a page can leave them out. */
  @Test
  void whatIsAboutAPatientStandsApart() {
    ways.begin();
    var which = all.opened();
    change(
        "UPDATE transfers.signing_pack SET patient_name = '%s', patient_phone = '%s'"
            .formatted(remember("Mia Invented-Waiting"), remember("0491570157")));
    ways.tell(which, PatientMessage.PROBLEM);
    ways.answer(which, "CANNOT_SEND");
    List<Map<String, Object>> rows = seen.of(all.one()).getList("tasks");
    assertThat(rows)
        .extracting(row -> row.get("id"))
        .containsExactlyInAnyOrder("request-" + which.request(), "patient-" + which.request());
    for (var row : rows) {
      var isToPatient = row.get("id").equals("patient-" + which.request());
      assertThat(row).containsEntry("patient", "Mia Invented-Waiting");
      assertThat(row.get("callName")).isEqualTo(isToPatient ? "Mia Invented-Waiting" : null);
      assertThat(row.get("phone").equals("0491570157")).isEqualTo(isToPatient);
      row.keySet().removeAll(List.of("patient", "callName", "phone"));
      assertThat(withoutIds(row.toString()))
          .doesNotContain("Mia", "0491", "1970", "patient.example");
    }
  }

  // ORDER

  /** Urgent ones, then the nearest day that isn't over, then the oldest. */
  @Test
  void theyStandInTheOrderInWhichToDoThem() {
    ways.begin();
    var urgentLater = refused("2027-01-20", true, "2026-12-03T00:00:00Z");
    var urgentWithout = refused(null, true, "2026-12-01T00:00:00Z");
    var today = refused("2026-12-24", false, "2026-12-09T00:00:00Z");
    var tomorrow = refused("2026-12-25", false, "2026-12-08T00:00:00Z");
    var yesterday = refused("2026-12-23", false, "2026-12-02T00:00:00Z");
    var without = refused(null, false, "2026-12-04T00:00:00Z");
    // The same in everything, so their IDs say which is first.
    var equal =
        List.of(
                refused(null, false, "2026-12-05T00:00:00Z"),
                refused(null, false, "2026-12-05T00:00:00Z"),
                refused(null, false, "2026-12-05T00:00:00Z"))
            .stream()
            .sorted()
            .toList();
    var expected =
        List.of(
            urgentLater,
            urgentWithout,
            today,
            tomorrow,
            yesterday,
            without,
            equal.get(0),
            equal.get(1),
            equal.get(2));
    clock.stopAt(moment("2026-12-24T23:59:59"));
    for (var time = 0; time < 2; time++) {
      assertThat(seen.ids(all.one())).isEqualTo(expected);
    }
    // Midnight at the practice, and the day of one of them is over.
    clock.forward(SECOND);
    assertThat(seen.ids(all.one()))
        .containsExactly(
            urgentLater,
            urgentWithout,
            tomorrow,
            yesterday,
            without,
            equal.get(0),
            equal.get(1),
            equal.get(2),
            today);
  }

  /** Gives the ID of its row. Each has a form of its own. */
  private String refused(String appointment, boolean isUrgent, String created) {
    var request = UUID.randomUUID();
    change(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
          someone_else_signs, form_id, prepared_by, prepared_at, appointment_date, practice_id)
        VALUES ('%1$s', 'Mia Invented', '1970-02-03', 'mia@patient.example', false,
          gen_random_uuid(), '%2$s', '%3$s', %4$s, '%5$s');
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, sent_to, sent_mark, sent_urgent)
        VALUES ( '%1$s', '%1$s', '%6$s', '999-%8$s', 'REFUSED', '%3$s',
          '%3$s', '%5$s', 'a@old.example', gen_random_uuid(), %7$s)\
        """
            .formatted(
                request,
                all.one().practiceAdmin(),
                created,
                appointment == null ? "NULL" : "'" + appointment + "'",
                all.one().id(),
                all.entry("NSW"),
                isUrgent,
                Integer.toOctalString(64 + ++references)
                    .chars()
                    .map(digit -> digit + 2)
                    .mapToObj(Character::toString)
                    .collect(Collectors.joining())));
    return "request-" + request;
  }

  // WEEKDAYS

  /** WEEKDAYS: three whole weekdays, by the calendar of the practice that asks. */
  @Test
  void whatNobodyOpensIsACallAfterThreeWeekdays() {
    ways.begin();
    clock.stopAt(moment("2027-01-08T15:00")); // a Friday
    var which = all.sent();
    clock.stopAt(moment("2027-01-13T15:00:09"));
    assertThat(reasonsOf(which)).isEmpty();
    clock.forward(SECOND);
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
    // Another number of days counts at once.
    all.set(Setting.NOT_OPENED_CALL, 4);
    assertThat(reasonsOf(which)).isEmpty();
    all.set(Setting.NOT_OPENED_CALL, 1);
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
  }

  /** It is Friday evening in Perth, where the practice is, and Saturday at the Old Practice. */
  @Test
  void theWeekdaysAreThoseOfThePractice() {
    ways.begin();
    change(
        "UPDATE core.practice SET time_zone = 'Australia/Perth' WHERE id = '%s'"
            .formatted(all.one().id()));
    clock.stopAt(moment("2027-01-09T01:00"));
    var which = all.sent(); // ten seconds later
    clock.stopAt(moment("2027-01-14T01:00:09"));
    assertThat(reasonsOf(which)).isEmpty();
    clock.forward(SECOND);
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
    sameEverywhere(all.one());
  }

  /** While its reminders are paused, and while nobody could open it, nobody phones. */
  @Test
  void aPauseAndAHoldKeepItAway() {
    ways.begin();
    var which = all.sent();
    clock.stopAt(moment("2026-12-30T12:00:10"));
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
    all.pause(which, "2027-01-04");
    assertThat(reasonsOf(which)).isEmpty();
    clock.stopAt(moment("2027-01-04T12:00"));
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");

    ways.begin();
    var held = all.sent();
    all.held(held.entry(), "2026-12-25T12:00", "2026-12-27T12:00");
    clock.stopAt(moment("2026-12-29T12:00:11"));
    assertThat(reasonsOf(held)).isEmpty();
    clock.stopAt(moment("2026-12-31T12:00:11"));
    assertThat(reasonsOf(held)).containsExactly("NOT_OPENED");
  }

  /** Of a suspension from Saturday to Monday at ten, only the ten hours on Monday were lost. */
  @Test
  void aStopOnAWeekendTakesNoWeekdayAway() {
    ways.begin();
    var which = all.sent(); // on Thursday, shortly after noon
    all.suspended("2026-12-26T09:00", "2026-12-28T10:00");
    clock.stopAt(moment("2026-12-29T22:00"));
    assertThat(reasonsOf(which)).isEmpty();
    clock.stopAt(moment("2026-12-29T22:01"));
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
    sameEverywhere(all.one());
  }

  // What somebody can do

  /** Somebody said on which day it goes on, so nobody phones before. */
  @Test
  void aDayThatTheOldPracticeChoseComesFirst() {
    ways.begin();
    var which = all.opened();
    ways.ranOut(which);
    assertThat(reasonsOf(which)).containsExactly("RAN_OUT");
    all.openAgain(which);
    RemindedRequests.choose(which, ways.inDays(5)).then().statusCode(200);
    assertThat(seen.ids(all.one())).isEmpty();
    sameEverywhere(all.one());
  }

  /** The release before left such a moment there when a Request was sent again. */
  @Test
  void remindersThatRanOutBeforeItWasSentAgainAreNoTask() {
    ways.begin();
    var which = all.opened();
    for (var isAfter : List.of(false, true)) {
      change(
          """
          UPDATE transfers.request r SET reminders_ran_out_at = (
            SELECT max(s.sent_at) %s interval '1 second' FROM transfers.request_sending s
            WHERE s.request_id = r.id) WHERE r.id = '%s'\
          """
              .formatted(isAfter ? "+" : "-", which.request()));
      assertThat(reasonsOf(which)).isEqualTo(isAfter ? List.of("RAN_OUT") : List.of());
    }
  }

  @Test
  void aLinkAtItsLongestLifeIsNoTask() {
    ways.begin();
    var which = all.opened();
    clock.stopAt(moment("2027-02-16T12:00"));
    assertThat(reasonsOf(which)).containsExactly("LINK_ENDS");
    all.set(Setting.LONGEST_LINK, 60);
    assertThat(all.page(which).getString("linkTime.why")).isEqualTo("LONGEST");
    assertThat(seen.ids(all.one())).isEmpty();
    sameEverywhere(all.one());
  }

  /** It must be sent again, and that gives it another link. */
  @Test
  void aLinkToAnOldAddressIsNotExtended() {
    ways.begin();
    var which = all.opened();
    clock.stopAt(moment("2027-02-16T12:00"));
    practices.replaceAddress(all.two(), which.entry(), remember("new@middle.example"));
    assertThat(reasonsOf(which)).containsExactly("ADDRESS_REPLACED");
  }

  @Test
  void whatIsSignedTooLongAgoIsNotSent() {
    var waiting = ways.begin(TaskReason.TO_SEND);
    clock.stopAt(
        Instant.parse(
            all.ask(
                "SELECT to_char(send_by AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"')"
                    + " FROM transfers.request WHERE id = '%s'".formatted(waiting.request()))));
    assertThat(seen.ids(all.one())).isEmpty();
  }

  /** Nobody can confirm a blocked file, so its time is over one day, and that is another reason. */
  @Test
  void filesThatNobodyConfirmedAreANewCall() {
    ways.begin();
    var which = all.opened();
    ways.receive(which, "record.pdf");
    ways.block(which, 1);
    assertThat(reasonsOf(which)).containsExactly("RECORD_BLOCKED");
    ways.letFilesEnd(which);
    assertThat(reasonsOf(which)).containsExactly("NOT_COLLECTED");
    all.close(which);
    assertThat(reasonsOf(which)).isEmpty();
  }

  /**
   * Whoever asked for the blocked files again needn't phone for them, also once others are here.
   */
  @Test
  void blockedFilesThatWereAskedForAgainNeedNobody() {
    ways.begin();
    var which = all.opened();
    ways.receive(which, "record.pdf", "letter.pdf");
    ways.block(which, 1);
    assertThat(reasonsOf(which)).containsExactly("RECORD_ARRIVED", "FILE_BLOCKED");
    clock.forward(Duration.ofMinutes(1));
    ways.askForMore(which);
    assertThat(reasonsOf(which)).isEmpty();
    clock.forward(Duration.ofMinutes(1));
    ways.receive(ways.openedForMore(which), "again.pdf");
    assertThat(reasonsOf(which)).containsExactly("RECORD_ARRIVED");
    // Of the first time, but found only now, so nobody knew of it when they asked.
    clock.forward(Duration.ofMinutes(1));
    ways.block(which, 1);
    assertThat(reasonsOf(which)).containsExactly("RECORD_ARRIVED", "FILE_BLOCKED");
    sameEverywhere(which.practice());
  }

  /** The reminders and the days of waiting are about the new link from then on. */
  @Test
  void theTimeBeforeMoreFilesWereAskedForIsNoReasonToPhone() {
    ways.begin();
    var which = all.opened();
    ways.ranOut(which);
    assertThat(reasonsOf(which)).contains("RAN_OUT");
    all.openAgain(which);
    ways.receive(which, "record.pdf");
    ways.askForMore(which);
    assertThat(reasonsOf(which)).isEmpty();
    sameEverywhere(which.practice());
  }

  /**
   * Somebody phoned already, so the next step is the one of the second person. It is about what
   * went out before, so a practice that may send nothing new can do it too.
   */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aStoppedAddressWaitsForTheSecondPerson(boolean isSwitchedOff) {
    ways.begin();
    var which = all.sent();
    ways.report(which, EmailReports.Kind.RETURNED);
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    ways.addedBy(all.one(), admin, which.entry());
    assertThat(reasonsOf(which)).containsExactly("EMAIL_RETURNED");
    clock.forward(Duration.ofMinutes(1));
    var call = ways.call(all.one(), admin, which.entry(), which.address());
    if (isSwitchedOff) {
      practices.switchOff(all.one());
    }
    assertThat(seen.ids(all.one())).containsExactly("call-" + call);
    assertThat(seen.ids(all.one(), admin)).isEmpty();
    sameEverywhere(all.one());
    clock.forward(SECOND);
    ways.decideCall(all.one(), call);
    assertThat(reasonsOf(which)).containsExactly("CONFIRMED_AGAIN");
  }

  /** Somebody there didn't want our emails, so only the Super Admin decides (D-84). */
  @Test
  void aCallAfterAComplaintIsNoTaskHere() {
    ways.begin();
    var which = all.sent();
    ways.report(which, EmailReports.Kind.RETURNED);
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    ways.addedBy(all.one(), admin, which.entry());
    clock.forward(Duration.ofMinutes(1));
    ways.call(all.one(), admin, which.entry(), which.address());
    assertThat(seen.ids(all.one())).hasSize(1);
    change(
        "UPDATE transfers.directory_address SET problem = 'COMPLAINT' WHERE entry_id = '%s'"
            .formatted(which.entry()));
    assertThat(seen.ids(all.one())).isEmpty();
    sameEverywhere(all.one());
  }

  /** Everybody here may press it, and it would change nothing. */
  @ParameterizedTest
  @CsvSource({
    "SECOND_CALL, not checked",
    "SECOND_CALL, only the Super Admin",
    "DECIDE_CHANGE, not checked",
    "DECIDE_CHANGE, only the Super Admin"
  })
  void aDecisionThatWouldNotCountIsNoTask(TaskReason reason, String what) {
    var waiting = ways.begin(reason);
    assertThat(seen.ids(all.one())).containsExactly(waiting.task());
    if (what.equals("not checked")) {
      uncheck();
    } else {
      helper.asAdministrator("INSERT INTO core.setting VALUES ('shared-entry.who-may-confirm', 2)");
    }
    assertThat(seen.ids(all.one())).isEmpty();
    sameEverywhere(all.one());
  }

  private void uncheck() {
    change("UPDATE core.practice SET phone = NULL WHERE id = '%s'".formatted(all.one().id()));
    change("DELETE FROM core.practice_check WHERE practice_id = '%s'".formatted(all.one().id()));
  }

  /** What the server would answer with a refusal is no task, by the same rule. */
  @Test
  void aCallThatNobodyCanConfirmIsNoTask() {
    ways.begin(TaskReason.SECOND_CALL);
    assertThat(seen.ids(all.one())).hasSize(1);
    // Emails to this address came back, for another entry that has it.
    var other = all.entry("NSW");
    practices.confirmAddress(all.two(), other, "desk@second.example");
    change(
        "UPDATE transfers.directory_address SET problem = 'RETURNED' WHERE entry_id = '%s'"
            .formatted(other));
    assertThat(seen.ids(all.one())).isEmpty();
  }

  /** The oldest Request stands for a form, and another one of it is the urgent one. */
  @Test
  void aFormIsUrgentWhenAnyOfItsRequestsIs() {
    var waiting = ways.begin(TaskReason.FORM_RETURNED);
    var practice = waiting.practice();
    assertThat(seen.of(practice).getBoolean("tasks[0].urgent")).isFalse();
    change(
        "UPDATE transfers.request SET is_urgent = true WHERE pack_id = '%s' AND id <> '%s'"
            .formatted(emailed.pack(), waiting.request()));
    assertThat(seen.ids(practice)).containsExactly(waiting.task());
    assertThat(seen.of(practice).getBoolean("tasks[0].urgent")).isTrue();
  }

  /** Between two questions to the database, a Request closes, is opened again or is deleted. */
  @ParameterizedTest
  @CsvSource({"closes", "opens", "goes"})
  void whatMovesInBetweenIsThereOnce(String what) {
    ways.begin();
    var which = all.opened();
    // It is true whatever becomes of the Request.
    ways.tell(which, PatientMessage.ARRIVED);
    var close =
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN' WHERE id = '%s'";
    var open =
        "UPDATE transfers.request SET status = 'OPENED', closed_reason = NULL WHERE id = '%s'";
    if (what.equals("opens")) {
      change(close.formatted(which.request()));
    }
    var change =
        switch (what) {
          case "closes" -> close.formatted(which.request());
          case "opens" -> open.formatted(which.request());
          default ->
              "DELETE FROM transfers.signing_pack WHERE id = '%s'"
                  .formatted(all.one().signingPack());
        };
    var before = what.equals("goes") ? "LEFT JOIN transfers.signer s" : "DISTINCT";
    var staff = practices.person(all.one(), "STAFF");
    var hasChanged = new AtomicBoolean();
    var tasks =
        of(
            staff.id(),
            practices.sessionOf(staff),
            sql -> {
              if (sql.contains(before) && hasChanged.compareAndSet(false, true)) {
                change(change);
              }
            });
    assertThat(hasChanged).isTrue();
    assertThat(tasks.tasks())
        .extracting(Task::id)
        .isEqualTo(what.equals("goes") ? List.of() : List.of("patient-" + which.request()));
  }

  /** A second later with each question. */
  private static final class SlowClock extends Clock {
    private Instant next;

    private SlowClock(Instant next) {
      this.next = next;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Instant instant() {
      var now = next;
      next = now.plusSeconds(1);
      return now;
    }
  }

  /** The page of a Request never says two days, however long it takes around midnight. */
  @Test
  void aPageIsOfOneMoment() {
    ways.begin();
    var which = all.opened();
    clock.stopAt(moment("2026-12-24T23:50"));
    var staff = practices.person(all.one(), "STAFF");
    var session = practices.sessionOf(staff);
    var midnight = moment("2026-12-25T00:00");
    for (var before = 1; before <= 12; before++) {
      var later = new SlowClock(midnight.minusSeconds(before));
      var page =
          ((OpenResult.Opened<OpenedRequest>)
                  new Requests(
                          places,
                          new Transactions(database),
                          answers,
                          notices,
                          messages,
                          reminders,
                          extensions,
                          uploads,
                          keys,
                          gate,
                          later)
                      .open(
                          PracticeScope.of(all.one().id()),
                          SignedIn.with(staff.id(), session),
                          UUID.fromString(which.request()),
                          UUID.randomUUID()))
              .shown();
      assertThat(page.waiting().firstDay())
          .isEqualTo(LocalDate.parse("2026-12-25").plusDays(page.days()));
    }
  }

  // The places

  /**
   * Four calls of one practice run, of whatever kind. All others of it wait, and another practice
   * has the same as before.
   */
  @Test
  void onePracticeNeverTakesThePlacesOfOthers() {
    ways.begin();
    var scope = PracticeScope.of(all.one().id());
    for (var isOther : List.of(false, true)) {
      whileRunning(
          4,
          isOther,
          _ -> scope,
          () -> {
            for (var refused : statusesOf(all.one())) {
              assertThat(refused).isEqualTo(503);
            }
            for (var answered : statusesOf(all.two())) {
              assertThat(answered).isEqualTo(200);
            }
          });
    }
  }

  /** However many search and look at their tasks, two places stay for the list and the Map. */
  @Test
  void theListAndTheMapAlwaysHaveAPlace() {
    ways.begin();
    whileRunning(
        6,
        true,
        number -> PracticeScope.of(new UUID(0, 100 + number)),
        () -> assertThat(statusesOf(all.one())).containsExactly(200, 200, 503, 503));
  }

  private void whileRunning(
      int count, boolean isOther, IntFunction<PracticeScope> scope, Runnable then) {
    if (count == 0) {
      then.run();
      return;
    }
    Supplier<Boolean> next =
        () -> {
          whileRunning(count - 1, isOther, scope, then);
          return true;
        };
    assertThat(
            isOther
                ? places.runOther(scope.apply(count), next)
                : places.run(scope.apply(count), next))
        .isTrue();
  }

  /** Of the list, the Map, a search and the tasks. */
  private List<Integer> statusesOf(Practice practice) {
    var session = practices.sessionOf(practices.person(practice, "STAFF"));
    var here = "/api/staff/practices/%s/".formatted(practice.id());
    return List.of(
        postIn(session, here + "requests/list", Map.of("list", "OPEN")).statusCode(),
        getIn(session, here + "requests/open").statusCode(),
        postIn(session, here + "requests/search", Map.of("text", "Mia", "statuses", List.of()))
            .statusCode(),
        getIn(session, here + "needs-you").statusCode());
  }

  // ROLE, OWN_CALL

  /**
   * Whoever phoned or proposed can't be the second person, and neither can another role of them.
   */
  @ParameterizedTest
  @EnumSource(names = {"SECOND_CALL", "DECIDE_CHANGE"})
  void whoeverDidItDoesNotSeeIt(TaskReason reason) {
    var waiting = ways.begin(reason);
    var practice = waiting.practice();
    var admin = practices.person(practice, "PRACTICE_ADMIN");
    var staff = practices.person(practice, "STAFF");
    assertThat(seen.ids(practice, admin)).isEmpty();
    assertThat(seen.ids(practice, staff)).containsExactly(waiting.task());
    // Nobody else in the world has it either.
    assertThat(seen.ids(all.two())).isEmpty();
    assertThat(seen.of(practice, staff).getString("tasks[0].entry.id")).isNotNull();
    // Whoever checks it must find it out again.
    var secret = reason == TaskReason.SECOND_CALL ? "desk@second.example" : "other@second.example";
    assertThat(seen.ask(practice, staff, "needs-you").asString())
        .doesNotContain(admin.email(), admin.id().toString(), secret);
    change("UPDATE core.person SET role = 'STAFF' WHERE id = '%s'".formatted(admin.id()));
    change("UPDATE core.person SET role = 'PRACTICE_ADMIN' WHERE id = '%s'".formatted(staff.id()));
    assertThat(seen.ids(practice, admin)).isEmpty();
    assertThat(seen.ids(practice, staff)).containsExactly(waiting.task());
  }

  /** Somebody who left and came back has another account, and is still the one who phoned. */
  @ParameterizedTest
  @EnumSource(names = {"SECOND_CALL", "DECIDE_CHANGE"})
  void whoeverCameBackDoesNotSeeTheirOwn(TaskReason reason) {
    var waiting = ways.begin(reason);
    var before = practices.person(all.one(), "PRACTICE_ADMIN");
    change("DELETE FROM core.session WHERE person_id = '%s'".formatted(before.id()));
    change(
        "UPDATE core.person SET removed_at = '%s' WHERE id = '%s'"
            .formatted(clock.instant(), before.id()));
    var again = practices.addStaff(all.one());
    assertThat(seen.ids(all.one(), again)).containsExactly(waiting.task());
    change(
        "UPDATE core.person SET email = '%s' WHERE id = '%s'"
            .formatted(before.email(), again.id()));
    var back = new Person(again.id(), before.email(), null);
    assertThat(seen.ids(all.one(), back)).isEmpty();
    seen.areTheSameEverywhere(all.one(), back);
  }

  // STOPPED

  /** What the server would refuse isn't shown, and everything else stays. */
  @ParameterizedTest
  @CsvSource({"switched off", "not checked"})
  void onlyWhatCanBeDoneIsThere(String what) {
    ways.begin();
    var locked = all.sent();
    ways.lock(locked);
    var replaced = all.sent();
    practices.replaceAddress(all.two(), replaced.entry(), remember("new@middle.example"));
    var toSend = all.sent();
    all.close(toSend);
    all.reopen(toSend).then().statusCode(204);
    assertThat(seen.ids(all.one())).hasSize(3);
    if (what.equals("switched off")) {
      practices.switchOff(all.one());
    } else {
      uncheck();
    }
    // What was sent goes on when nothing new may be sent, and not without the checks.
    assertThat(seen.ids(all.one()))
        .containsExactlyInAnyOrderElementsOf(
            (what.equals("switched off") ? List.of(locked, replaced) : List.of(locked))
                .stream().map(one -> "request-" + one.request()).toList());
    sameEverywhere(all.one());
  }

  @Test
  void aSuspendedPracticeSeesNothing() {
    ways.begin(TaskReason.LOCKED);
    var staff = practices.person(all.one(), "STAFF");
    practices.suspend(all.one());
    for (var what : List.of("needs-you", "needs-you/mark")) {
      seen.ask(all.one(), staff, what)
          .then()
          .statusCode(403)
          .body("code", equalTo("practice-suspended"));
    }
  }

  /** The gate is asked again at the end, because the question itself takes time. */
  @Test
  void aPracticeThatIsSuspendedMeanwhileSeesNothing() {
    ways.begin(TaskReason.LOCKED);
    var staff = practices.person(all.one(), "STAFF");
    var session = practices.sessionOf(staff);
    var hasChanged = new AtomicBoolean();
    assertThatThrownBy(() ->
            of(
                staff.id(),
                session,
                sql -> {
                  if (sql.contains("DISTINCT") && hasChanged.compareAndSet(false, true)) {
                    practices.suspend(all.one());
                  }
                }))
        .isInstanceOfSatisfying(
            RefusedException.class,
            refused -> assertThat(refused.decision()).isEqualTo(Decision.PRACTICE_SUSPENDED));
    assertThat(hasChanged).isTrue();
  }

  // FORM_OF_THREE, WAITS_FOR_OTHERS, ABOUT_TO_LEAVE

  @Test
  void aFormForThreeOldPracticesIsOneRow() {
    var waiting = ways.begin(TaskReason.FORM_RETURNED);
    var practice = waiting.practice();
    change(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, sign_by, practice_id)
        SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQR', status, status_since,
          created_at + interval '1 hour', sign_by, practice_id FROM transfers.request WHERE id = '%s'\
        """
            .formatted(all.entry("NSW"), waiting.request()));
    assertThat(seen.ids(practice)).containsExactly(waiting.task());
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM transfers.request WHERE pack_id = '%s'"
                    .formatted(emailed.pack())))
        .containsExactly("3");
    sameEverywhere(practice);
  }

  /** Of those that were made at the same moment, it is always the same one that stands for all. */
  @Test
  void theSameRequestAlwaysStandsForAForm() {
    var waiting = ways.begin(TaskReason.FORM_RETURNED);
    change(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, sign_by, practice_id)
        SELECT '00000000-0000-4000-8000-000000000001', pack_id, '%s', 'QQQ-QQR', status, status_since,
          created_at, sign_by, practice_id FROM transfers.request WHERE id = '%s';
        UPDATE transfers.request SET created_at = '2026-12-20T01:00:00Z' WHERE pack_id = '%s'\
        """
            .formatted(all.entry("NSW"), waiting.request(), emailed.pack()));
    assertThat(seen.ids(waiting.practice()))
        .containsExactly("request-00000000-0000-4000-8000-000000000001");
    sameEverywhere(waiting.practice());
  }

  /** What is about an address or a finished Request stands between the others by its moment. */
  @Test
  void everyKindOfRowHasItsPlaceInTheOrder() {
    ways.begin();
    var which = all.opened();
    ways.tell(which, PatientMessage.WITHDRAWN);
    all.move(all.one(), which.request(), Status.CLOSED, ClosedReason.WITHDRAWN);
    change(
        "UPDATE transfers.request SET created_at = '2026-12-05T00:00:00Z' WHERE id = '%s'"
            .formatted(which.request()));
    var entry = all.entry("NSW");
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    ways.addedBy(all.one(), admin, entry);
    var call = ways.call(all.one(), admin, entry, "desk@second.example");
    change(
        "UPDATE transfers.directory_call SET called_at = '2026-12-07T00:00:00Z' WHERE id = '%s'"
            .formatted(call));
    var first = refused(null, false, "2026-12-04T00:00:00Z");
    var third = refused(null, false, "2026-12-06T00:00:00Z");
    // At the moment of the call, and so by the ID of the row, which is the same each time.
    var fifth = refused(null, false, "2026-12-07T00:00:00Z");
    var last = refused(null, false, "2026-12-08T00:00:00Z");
    assertThat(seen.ids(all.one()))
        .containsExactly(first, "patient-" + which.request(), third, "call-" + call, fifth, last);
  }

  /** Each of the other two decisions, and only when nothing else is missing. */
  @ParameterizedTest
  @CsvSource({"call", "possible duplicate"})
  void whatElseMustBeDecidedFirst(String what) {
    var waiting = ways.begin(TaskReason.TO_SEND);
    change(
        """
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
        SELECT r.pack_id, r.entry_id, r.practice_id FROM transfers.request r
        WHERE r.id = '%s' ON CONFLICT DO NOTHING\
        """
            .formatted(waiting.request()));
    var entry =
        UUID.fromString(
            all.ask(
                "SELECT entry_id FROM transfers.request WHERE id = '%s'"
                    .formatted(waiting.request())));
    assertThat(seen.ids(all.one())).containsExactly(waiting.task());
    var others = List.<String>of();
    if (what.equals("call")) {
      change("DELETE FROM transfers.directory_address WHERE entry_id = '%s'".formatted(entry));
      var admin = practices.person(all.one(), "PRACTICE_ADMIN");
      ways.addedBy(all.one(), admin, entry);
      others = List.of("call-" + ways.call(all.one(), admin, entry, "desk@second.example"));
    } else {
      change(
          "UPDATE transfers.directory_entry SET needs_approval = true WHERE id = '%s'"
              .formatted(entry));
    }
    assertThat(seen.ids(all.one())).isEqualTo(others);
    sameEverywhere(all.one());
    // Somebody can check the Patient meanwhile.
    change("DELETE FROM transfers.patient_check");
    assertThat(seen.ids(all.one())).hasSize(others.size() + 1).contains(waiting.task());
    sameEverywhere(all.one());
  }

  /** Nobody can send it before somebody else decided, so only that is a task. */
  @Test
  void whatWaitsForAnotherPersonIsNoTaskYet() {
    var waiting = ways.begin(TaskReason.TO_SEND);
    change(
        """
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
        SELECT r.pack_id, r.entry_id, r.practice_id FROM transfers.request r
        WHERE r.id = '%s' ON CONFLICT DO NOTHING\
        """
            .formatted(waiting.request()));
    var entry =
        UUID.fromString(
            all.ask(
                "SELECT entry_id FROM transfers.request WHERE id = '%s'"
                    .formatted(waiting.request())));
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    var proposed =
        ways.propose(all.one(), admin, entry, RemindedRequests.MAILBOX, "next@middle.example");
    assertThat(seen.ids(all.one())).containsExactly("change-" + proposed);
    assertThat(seen.ids(all.one(), admin)).isEmpty();
    sameEverywhere(all.one());
    ways.decideChange(all.one(), proposed);
    assertThat(seen.ids(all.one())).containsExactly(waiting.task());
    assertThat(seen.ids(all.one(), admin)).containsExactly(waiting.task());
    sameEverywhere(all.one());
  }

  @Test
  void whatIsAboutToLeaveNeedsNobody() {
    ways.begin();
    var which = all.opened();
    ways.answer(which, "CANNOT_SEND");
    assertThat(reasonsOf(which)).containsExactly("REFUSED");
    all.press(all.one(), which.request(), "send-again", which.address()).then().statusCode(204);
    assertThat(seen.ids(all.one())).isEmpty();
    sameEverywhere(all.one());
    var staff = practices.person(all.one(), "STAFF");
    postIn(
            practices.sessionOf(staff),
            RemindedRequests.path(which, "undo"),
            Map.of(
                "pressedBy",
                staff.email(),
                "version",
                Integer.valueOf(
                    all.ask(
                        "SELECT sending_version FROM transfers.request WHERE id = '%s'"
                            .formatted(which.request())))))
        .then()
        .statusCode(204);
    assertThat(reasonsOf(which)).containsExactly("REFUSED");
    sameEverywhere(all.one());
  }

  // The mark

  @Test
  void theMarkChangesWithWhatIsShownAndWithNothingElse() {
    ways.begin();
    var staff = practices.person(all.one(), "STAFF");
    var which = all.sent();
    var empty = seen.mark(all.one(), staff);
    assertThat(seen.mark(all.one(), staff)).isEqualTo(empty);
    // Something happens that isn't a task, and something in another practice.
    all.openAgain(which);
    var entry = all.entry("NSW");
    practices.confirmAddress(all.two(), entry, "desk@other.example");
    var other = all.send(all.two(), entry);
    ways.lock(other);
    assertThat(seen.ids(all.two())).hasSize(1);
    assertThat(seen.mark(all.one(), staff)).isEqualTo(empty);

    ways.lock(which);
    var locked = seen.mark(all.one(), staff);
    assertThat(locked).isNotEqualTo(empty);
    // "Tomorrow" is another day after midnight.
    clock.stopAt(moment("2026-12-25T00:00"));
    var next = seen.mark(all.one(), staff);
    assertThat(next).isNotEqualTo(locked);
    change(
        "UPDATE transfers.signing_pack SET patient_name = 'Mia Invented-Corrected' WHERE id = '%s'"
            .formatted(all.one().signingPack()));
    assertThat(seen.mark(all.one(), staff)).isNotEqualTo(next);
  }

  /** Each part of a row that can change alone. */
  @Test
  void theMarkChangesWithEachPartOfARow() {
    ways.begin();
    var staff = practices.person(all.one(), "STAFF");
    var which = all.opened();
    ways.tell(which, PatientMessage.PROBLEM);
    ways.answer(which, "CANNOT_SEND");
    var marks = new ArrayList<String>();
    marks.add(seen.mark(all.one(), staff));
    var pack = " WHERE id = '%s'".formatted(all.one().signingPack());
    for (var sql :
        List.of(
            "UPDATE transfers.directory_entry SET phone = '0255501099' WHERE id = '%s'"
                .formatted(which.entry()),
            "UPDATE transfers.signing_pack SET patient_phone = '0491570158'" + pack,
            "UPDATE transfers.signing_pack SET appointment_date = '2027-01-19'" + pack,
            "UPDATE transfers.request SET sent_urgent = true WHERE id = '%s'"
                .formatted(which.request()),
            """
            INSERT INTO transfers.signer (pack_id, name, phone, authority, practice_id)
            VALUES ('%s', 'Signa Tory-Invented', '0491570158', 'PARENT', '%s')\
            """
                .formatted(all.one().signingPack(), all.one().id()),
            "UPDATE transfers.signer SET name = 'Signa Invented-Married'")) {
      change(sql);
      var mark = seen.mark(all.one(), staff);
      assertThat(marks).as(sql).doesNotContain(mark);
      marks.add(mark);
      sameEverywhere(all.one());
    }
  }

  /** In the middle of an afternoon, with nothing that anybody did. */
  @Test
  void theMarkChangesWithTheThirdWeekday() {
    ways.begin();
    all.sent();
    var staff = practices.person(all.one(), "STAFF");
    clock.stopAt(moment("2026-12-29T00:00"));
    var morning = seen.mark(all.one(), staff);
    clock.stopAt(moment("2026-12-29T12:00:09"));
    assertThat(seen.mark(all.one(), staff)).isEqualTo(morning);
    clock.forward(SECOND);
    assertThat(seen.mark(all.one(), staff)).isNotEqualTo(morning);
  }

  /** Two people of one practice have other tasks, and so other marks. */
  @Test
  void theMarkIsThatOfOnePerson() {
    ways.begin(TaskReason.SECOND_CALL);
    assertThat(seen.mark(all.one(), practices.person(all.one(), "STAFF")))
        .isNotEqualTo(seen.mark(all.one(), practices.person(all.one(), "PRACTICE_ADMIN")));
  }

  /** The session ends when it would have ended without any question. */
  @Test
  void askingNeverKeepsSomebodySignedIn() {
    ways.begin(TaskReason.LOCKED);
    var staff = practices.person(all.one(), "STAFF");
    change("DELETE FROM core.session");
    var session = practices.sessionOf(staff);
    var ends = "SELECT expires_at FROM core.session";
    var before = helper.asAdministrator(ends);
    assertThat(before).hasSize(1);
    for (var hour = 0; hour < 7; hour++) {
      clock.forward(Duration.ofHours(1));
      getIn(session, here("needs-you")).then().statusCode(200);
      getIn(session, here("needs-you/mark")).then().statusCode(200);
    }
    assertThat(helper.asAdministrator(ends)).isEqualTo(before);
    clock.forward(Duration.ofHours(1));
    for (var what : List.of("needs-you", "needs-you/mark")) {
      getIn(session, here(what)).then().statusCode(401).body("code", equalTo("not-signed-in"));
    }
  }

  // MANY

  /** The tables that {@link #addMany} fills. A real database does this by itself. */
  private static final String ANALYZE =
      "ANALYZE transfers.request, transfers.signing_pack, transfers.patient_call,"
          + " transfers.request_sending, transfers.form_email, core.access_grant, core.email";

  /**
   * As in a big practice: 5,000 open here and 5,000 elsewhere. Of 300, each needs somebody for one
   * of five reasons. Half of the rest went out two weeks ago with their emails, and every second
   * one of those is paused. The other half are emailed forms, and every tenth link ends soon.
   */
  @Test
  void amongManyItIsFast() {
    helper.makeTablesNew();
    ways.begin();
    for (var practice : List.of(all.one(), all.two())) {
      var entry = all.entry("NSW");
      practices.confirmAddress(practice, entry, "records.%s@old.example".formatted(entry));
      addMany(practice, entry);
    }
    helper.asAdministrator(ANALYZE);
    var staff = practices.person(all.one(), "STAFF");
    var session = practices.sessionOf(staff);
    // A server that has just started is slower, and that is another question.
    assertThat(seen.ids(all.one(), staff)).hasSize(300 + 1175 + 235).doesNotHaveDuplicates();
    isFast(session, "needs-you", "needs-you/mark", "requests/list");

    // So many fit into the list that updates by itself, and into the Map.
    change(
        """
        DELETE FROM transfers.request WHERE practice_id = '%s' AND pack_id IN (
          SELECT id FROM transfers.signing_pack
          WHERE substring(patient_name FROM '[0-9]+$')::int %% 5 > 1
            OR substring(patient_name FROM '[0-9]+$')::int > 4980)\
        """
            .formatted(all.one().id()));
    helper.asAdministrator(ANALYZE);
    assertThat(getIn(session, here("requests/open")).jsonPath().getList("requests"))
        .hasSizeBetween(1990, 2000);
    isFast(
        session,
        "needs-you",
        "needs-you/mark",
        "requests/list",
        "requests/open",
        "requests/open/mark");

    // With a tenth of them, it asks the database as often.
    var statements = statements(staff.id(), session);
    change(
        """
        DELETE FROM transfers.request WHERE practice_id = '%s' AND pack_id IN (
          SELECT id FROM transfers.signing_pack
          WHERE substring(patient_name FROM '[0-9]+$')::int %% 50 > 1)\
        """
            .formatted(all.one().id()));
    assertThat(getIn(session, here("requests/open")).jsonPath().getList("requests"))
        .hasSizeBetween(190, 210);
    assertThat(statements(staff.id(), session)).isEqualTo(statements);
  }

  /** A call to somebody about each of 5,000, and every second one was signed on its own paper. */
  @Test
  void whoSignedEachOfManyIsOneQuestion() {
    helper.makeTablesNew();
    ways.begin();
    var practice = all.one();
    var entry = all.entry("NSW");
    practices.confirmAddress(practice, entry, "records.%s@old.example".formatted(entry));
    addMany(practice, entry);
    change(
        """
        INSERT INTO transfers.patient_call (id, practice_id, request_id, about, made_at)
          SELECT gen_random_uuid(), practice_id, id, 'ARRIVED', '2026-12-23T01:00:00Z'
          FROM transfers.request WHERE practice_id = '%1$s' AND id = pack_id;
        INSERT INTO transfers.paper_form (request_id, practice_id, print_id, file_id, kind, signed_on,
            signer_name, signer_phone, authority, confirmed_by, confirmed_at)
          SELECT r.id, r.practice_id, gen_random_uuid(), gen_random_uuid(), 'PDF', '2026-12-09',
            'Pia Invented-Many', '0491570157', 'PARENT', '%2$s', '2026-12-09T01:00:00Z'
          FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
          WHERE r.practice_id = '%1$s' AND r.id = p.id
            AND substring(p.patient_name FROM '[0-9]+$')::int %% 2 = 0;
        UPDATE transfers.signing_pack SET someone_else_signs = true
          WHERE id IN (SELECT request_id FROM transfers.paper_form)\
        """
            .formatted(practice.id(), practice.practiceAdmin()));
    helper.asAdministrator(ANALYZE + ", transfers.paper_form");
    var staff = practices.person(practice, "STAFF");
    var session = practices.sessionOf(staff);
    var tasks = seen.of(practice, staff);
    assertThat(tasks.getList("tasks.findAll { it.step == 'PHONE_PATIENT' }.phone"))
        .hasSize(5000)
        .filteredOn("0491570157"::equals)
        .hasSize(2500);
    isFast(session, "needs-you", "needs-you/mark");
  }

  /**
   * The same when files have arrived for nearly half of them, each with one that has a virus, and
   * somebody has asked for more once. So each row asks when that was. Each link is for missing
   * files now, and for half of them some were sent that are still being checked.
   */
  @Test
  void amongManyWithBlockedFilesItIsFast() {
    helper.makeTablesNew();
    ways.begin();
    var which = all.opened();
    ways.receive(which, "record.pdf", "letter.pdf");
    ways.block(which, 1);
    var practice = which.practice();
    addMany(practice, which.entry());
    change(
        """
        CREATE TEMP TABLE arrived AS
          SELECT id FROM transfers.request WHERE practice_id = '%1$s' AND status = 'SENT';
        UPDATE transfers.request SET status = 'RECEIVED', paused_until = NULL
          WHERE id IN (SELECT id FROM arrived);
        INSERT INTO transfers.delivery SELECT copy.* FROM arrived, transfers.delivery v
          CROSS JOIN LATERAL jsonb_populate_record(v, jsonb_build_object('id', arrived.id,
            'request_id', arrived.id)) copy
          WHERE v.request_id = '%2$s';
        INSERT INTO core.incoming_file SELECT copy.* FROM arrived, transfers.delivery v
          JOIN core.incoming_file f ON f.subject_id = v.id
          CROSS JOIN LATERAL jsonb_populate_record(f, jsonb_build_object('id', gen_random_uuid(),
            'stored_name', gen_random_uuid(), 'subject_id', arrived.id)) copy
          WHERE v.request_id = '%2$s';
        INSERT INTO transfers.files_asked (id, practice_id, request_id, after_round, message,
          asked_by, press, asked_at)
        SELECT gen_random_uuid(), '%1$s', id, 0, 'Invented', '%3$s', gen_random_uuid(), '%4$s'
        FROM arrived;
        UPDATE core.access_grant SET adding_from = '%4$s',
            adding_until = '%4$s'::timestamptz + interval '7 days'
          WHERE subject_id IN (SELECT id FROM arrived) AND purpose = 'UPLOAD';
        INSERT INTO transfers.delivery (id, practice_id, request_id, round, state, made_at, kind,
          sender_name, press, sent_at)
        SELECT gen_random_uuid(), '%1$s', a.id, 100, 'SENT', '%4$s', 'FULL', 'Invented',
          gen_random_uuid(), '%4$s' FROM arrived a JOIN transfers.signing_pack p ON p.id = a.id
        WHERE substring(p.patient_name FROM '[0-9]+$')::int %% 2 = 0;
        DROP TABLE arrived\
        """
            .formatted(
                practice.id(),
                which.request(),
                practice.practiceAdmin(),
                clock.instant().plusSeconds(60)));
    helper.asAdministrator(
        ANALYZE + ", transfers.delivery, transfers.files_asked, core.incoming_file");
    var session = practices.sessionOf(practices.person(practice, "STAFF"));
    var tasks = getIn(session, here(practice, "needs-you")).jsonPath();
    // Nobody asked for the blocked one of the Request that was there first.
    assertThat(
            tasks.getList("tasks.findAll { it.reasons.reason.contains('FILE_BLOCKED') }.request"))
        .isEqualTo(List.of(which.request()));
    assertThat(
            tasks.getList("tasks.findAll { it.reasons.reason.contains('RECORD_ARRIVED') }.request"))
        .hasSize(2351);
    isFast(practice, session, "needs-you", "needs-you/mark", "requests/list");

    // So many fit into the Map, which also says what is being added.
    change(
        """
        SET LOCAL session_replication_role = replica;
        DELETE FROM transfers.request r USING transfers.signing_pack p WHERE p.id = r.pack_id
          AND r.practice_id = '%s' AND (r.status <> 'RECEIVED'
            OR substring(p.patient_name FROM '[0-9]+$')::int %% 8 < 2)\
        """
            .formatted(practice.id()));
    helper.asAdministrator(ANALYZE);
    var open = getIn(session, here(practice, "requests/open")).jsonPath();
    assertThat(open.getList("requests")).hasSizeBetween(1700, 1800);
    assertThat(open.getList("requests.findAll { it.addedAt != null }")).hasSizeBetween(850, 900);
    isFast(practice, session, "requests/open", "requests/open/mark", "requests/list");
  }

  private String here(String what) {
    return here(all.one(), what);
  }

  private static String here(Practice practice, String what) {
    return "/api/staff/practices/%s/%s".formatted(practice.id(), what);
  }

  private void isFast(String session, String... pages) {
    isFast(all.one(), session, pages);
  }

  private static void isFast(Practice practice, String session, String... pages) {
    for (var what : pages) {
      var start = System.nanoTime();
      var answer =
          what.endsWith("list")
              ? postIn(session, here(practice, what), Map.of("list", "OPEN"))
              : getIn(session, here(practice, what));
      var time = Duration.ofNanos(System.nanoTime() - start);
      answer.then().statusCode(200);
      LOG.infof("%s took %d ms", what, time.toMillis());
      assertThat(time).as(what).isLessThan(Duration.ofSeconds(2));
    }
  }

  /** With References that no other Request has. */
  private void addMany(Practice practice, UUID entry) {
    change(
        """
        CREATE TEMP TABLE many AS SELECT gen_random_uuid() AS id, gen_random_uuid() AS link,
            (row_number() OVER (ORDER BY free.n))::int AS n, digits
          FROM (SELECT n, '%4$s' || string_agg(substr('23456789', ((n / (8 ^ digit)::int) %% 8) + 1, 1),
                '' ORDER BY digit) AS digits
              FROM generate_series(1, 5000 + (SELECT count(*) FROM transfers.request)::int) n,
                generate_series(0, 4) digit GROUP BY n) free
          WHERE NOT EXISTS (SELECT FROM transfers.request r
            WHERE r.reference = left(digits, 3) || '-' || right(digits, 3))
          ORDER BY free.n LIMIT 5000;
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
          patient_phone, someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
        SELECT id, 'Mia Invented-Many ' || n, '1970-02-03', 'mia@patient.example', '0491570006',
          false, gen_random_uuid(), '%1$s', '2026-12-09T01:00:00Z', '%2$s' FROM many;
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, sent_to, sent_mark, reminders_ran_out_at, paused_until, sign_by)
        SELECT id, id, '%3$s', left(digits, 3) || '-' || right(digits, 3),
          CASE WHEN n <= 60 THEN 'REFUSED' WHEN n <= 120 THEN 'CANNOT_UPLOAD'
            WHEN n <= 180 THEN 'READY_TO_SEND' WHEN n <= 300 THEN 'OPENED'
            WHEN n <= 2650 THEN 'SENT' ELSE 'WAITING_FOR_SIGNATURE' END,
          '2026-12-10T01:00:00Z', '2026-12-09T01:00:00Z'::timestamptz - n * interval '1 second',
          '%2$s', CASE WHEN n <= 2650 THEN a.address END, CASE WHEN n <= 2650 THEN a.mark END,
          CASE WHEN n BETWEEN 181 AND 240 THEN TIMESTAMPTZ '2026-12-23T01:00:00Z' END,
          CASE WHEN n BETWEEN 301 AND 2650 AND n %% 2 = 0 THEN DATE '2027-01-20' END,
          CASE WHEN n > 2650 THEN TIMESTAMPTZ '2027-01-10T01:00:00Z' END
        FROM many, transfers.directory_address a WHERE a.entry_id = '%3$s';
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
          made_at, expires_at, practice_id, basis)
        SELECT link, CASE WHEN n <= 2650 THEN 'UPLOAD' ELSE 'SIGN_BY_EMAIL' END, id,
          sha256(id::text::bytea), CASE WHEN n <= 2650 THEN 1 END, '%1$s', '2026-12-10T01:00:00Z',
          CASE WHEN n <= 2650 THEN TIMESTAMPTZ '2027-02-21T01:00:00Z'
            WHEN n %% 10 = 0 THEN '2026-12-26T01:00:00Z' ELSE '2027-01-05T01:00:00Z' END, '%2$s',
          CASE WHEN n <= 2650 THEN a.mark END
        FROM many, transfers.directory_address a WHERE a.entry_id = '%3$s';
        INSERT INTO transfers.request_sending (grant_id, practice_id, request_id, entry_id, address,
          mark, is_urgent, sent_at)
        SELECT link, '%2$s', id, '%3$s', a.address, a.mark, false, '2026-12-10T01:00:00Z'
        FROM many, transfers.directory_address a WHERE a.entry_id = '%3$s' AND n <= 2650;
        INSERT INTO core.email (id, practice_id, template, state, valid_until, due_at, message_id,
          report, about_id, grant_id)
        SELECT gen_random_uuid(), '%2$s', CASE WHEN n <= 2650 THEN 'REQUEST' ELSE 'FORM_TO_SIGN' END,
          'SENT', '2026-12-11T01:00:00Z', '2026-12-10T01:00:00Z', 'many-' || id, 'DELIVERED', id, link
        FROM many;
        INSERT INTO transfers.form_email (grant_id, practice_id, pack_id, address, sent_by, made_at,
          last_day)
        SELECT link, '%2$s', id, 'mia@patient.example', '%1$s', '2026-12-10T01:00:00Z', '2027-01-04'
        FROM many WHERE n > 2650;
        INSERT INTO transfers.patient_call (id, practice_id, request_id, about, made_at)
        SELECT gen_random_uuid(), '%2$s', id, 'SENT', '2026-12-23T01:00:00Z' FROM many
        WHERE n BETWEEN 241 AND 300;
        DROP TABLE many\
        """
            .formatted(
                practice.practiceAdmin(), practice.id(), entry, practice == all.one() ? "3" : "4"));
  }

  /** So many questions to the database does one question about the tasks need. */
  private int statements(UUID person, String session) {
    var count = new AtomicInteger();
    of(person, session, _ -> count.incrementAndGet());
    assertThat(count.get()).isPositive();
    return count.get();
  }

  /**
   * @param before is told each question, before the database is
   */
  private TasksNow of(UUID person, String session, Consumer<String> before) {
    var listening =
        (DataSource)
            Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (_, method, arguments) -> {
                  var connection = (Connection) method.invoke(database, arguments);
                  return Proxy.newProxyInstance(
                      Connection.class.getClassLoader(),
                      new Class<?>[] {Connection.class},
                      (_, called, with) -> {
                        if (called.getName().equals("prepareStatement")) {
                          before.accept((String) with[0]);
                        }
                        return called.invoke(connection, with);
                      });
                });
    return new NeedsYou(places, new Transactions(listening), gate, clock)
        .of(PracticeScope.of(all.one().id()), SignedIn.with(person, session));
  }

  /** Nobody else waits longer because two people look at it all day. */
  @Test
  void onePersonHasOnlyTwoAtOnce() throws Exception {
    ways.begin(TaskReason.LOCKED);
    var staff = practices.person(all.one(), "STAFF");
    var session = practices.sessionOf(staff);
    var path = "/api/staff/practices/%s/needs-you".formatted(all.one().id());
    Callable<Integer> ask = () -> getIn(session, path).statusCode();
    var answers =
        helper.whileAllWait(
            "LOCK TABLE transfers.signing_pack IN ACCESS EXCLUSIVE MODE",
            List.of(ask, ask),
            () ->
                getIn(session, path + "/mark")
                    .then()
                    .statusCode(503)
                    .body("code", equalTo("temporarily-unavailable")));
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
  }

  /** To look at it leaves no entry, because the numbers in it are for everybody's work. */
  @Test
  void toLookIsNotRecorded() {
    ways.begin(TaskReason.LOCKED);
    var before = helper.history();
    seen.ids(all.one());
    assertThat(helper.history()).isEqualTo(before);
  }
}
