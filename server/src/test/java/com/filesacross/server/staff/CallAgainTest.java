package com.filesacross.server.staff;

import static com.filesacross.server.testing.RemindedRequests.moment;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.email.EmailReports;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SeenTasks;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TaskWays;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.Status;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A call is put off until a day and comes back with any new reason, and a call to a Patient ends
 * when somebody says so (Story 5.6, FR-21, FR-24).
 */
@ServerTest
class CallAgainTest {

  private static final Duration SECOND = Duration.ofSeconds(1);

  /** While another transaction holds it, every change of the practice waits. */
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject TaskWays ways;
  @Inject SeenTasks seen;

  private Person staff;

  @BeforeEach
  void twoPractices() {
    ways.begin();
    staff = practices.person(all.one(), "STAFF");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String version(Sent which, String about) {
    return all.page(which)
        .getString("waiting.calls.find { it.about == '%s' }?.version".formatted(about));
  }

  private Response putOff(Sent which, String about, String day, String version) {
    return putOff(staff, which, about, day, version);
  }

  private Response putOff(Person who, Sent which, String about, String day, String version) {
    var body = new HashMap<String, Object>();
    body.put("pressedBy", who.email());
    body.put("about", about);
    body.put("day", day);
    body.put("version", version);
    return postIn(practices.sessionOf(who), RemindedRequests.path(which, "call-again"), body);
  }

  /** From a page that is right. */
  private void putOff(Sent which, String day) {
    var answer = putOff(which, "OLD_PRACTICE", day, version(which, "OLD_PRACTICE"));
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(204);
  }

  private List<String> reasonsOf(Sent which) {
    return seen.reasons(all.one(), "request-" + which.request());
  }

  private List<String> history(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_id, details) FROM core.history
        WHERE subject_id = '%s' AND type IN ('CALL_AGAIN_CHOSEN', 'PERSON_TOLD')
        ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(which.request()));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private Sent locked() {
    var which = all.sent();
    ways.lock(which);
    return which;
  }

  // LATER

  /** For everybody of the practice, until midnight there, and the list says until when. */
  @Test
  void aCallIsGoneUntilThatDay() {
    var which = locked();
    assertThat(all.listed(which, "callAgainOn")).isNull();
    // After the lock in the History.
    clock.forward(SECOND);
    putOff(which, "2026-12-28");
    for (var role : List.of("STAFF", "PRACTICE_ADMIN")) {
      var who = practices.person(all.one(), role);
      assertThat(seen.ids(all.one(), who)).isEmpty();
      seen.areTheSameEverywhere(all.one(), who);
    }
    assertThat(all.listed(which, "callAgainOn")).isEqualTo("2026-12-28");
    // The page still says why, so that whoever opens it can phone earlier.
    var page = all.page(which);
    assertThat(page.getList("waiting.reasons.reason")).containsExactly("LOCKED");
    assertThat(page.getBoolean("waiting.needsAction")).isFalse();
    assertThat(page.getString("waiting.calls[0].putOffUntil")).isEqualTo("2026-12-28");
    assertThat(history(which))
        .containsExactly(
            "CALL_AGAIN_CHOSEN %s {\"CHOICE\": \"OLD_PRACTICE\", \"DEADLINE\": {\"NEW\": \"2026-12-28\", \"OLD\": null}}"
                .formatted(staff.id()));
    assertThat(page.getString("history[0].event")).isEqualTo("CALL_AGAIN_CHOSEN");

    clock.stopAt(moment("2026-12-27T23:59:59"));
    assertThat(seen.ids(all.one())).isEmpty();
    clock.forward(SECOND);
    assertThat(reasonsOf(which)).containsExactly("LOCKED");
    assertThat(all.listed(which, "callAgainOn")).isNull();
  }

  /** The day begins in Perth, where the practice is, and not in Sydney. */
  @Test
  void theDayIsOneOfThePractice() {
    var which = locked();
    helper.asAdministrator(
        "UPDATE core.practice SET time_zone = 'Australia/Perth' WHERE id = '%s'"
            .formatted(all.one().id()));
    // Three hours later in Sydney, where it is the 25th already.
    clock.stopAt(moment("2026-12-25T01:00"));
    var page = all.page(which);
    assertThat(page.getString("waiting.firstDay")).isEqualTo("2026-12-25");
    assertThat(page.getString("waiting.lastDay")).isEqualTo("2027-01-07");
    putOff(which, "2026-12-25");
    clock.stopAt(moment("2026-12-25T02:59:59"));
    assertThat(seen.ids(all.one())).isEmpty();
    clock.forward(SECOND);
    assertThat(reasonsOf(which)).containsExactly("LOCKED");
  }

  // AGAIN, and CALL_AND_MORE

  @Test
  void anotherLockIsAnotherCall() {
    var which = locked();
    putOff(which, "2027-01-05");
    clock.forward(Duration.ofMinutes(5));
    ways.unlock(which);
    assertThat(all.listed(which, "callAgainOn")).isNull();
    clock.forward(Duration.ofMinutes(5));
    ways.lock(which);
    assertThat(reasonsOf(which)).containsExactly("LOCKED");
    seen.areTheSameEverywhere(all.one(), staff);
  }

  /** The pause was a choice after the day of the call, so the call is another one. */
  @Test
  void whatNobodyOpensIsBackAfterAPause() {
    var which = all.sent();
    clock.stopAt(moment("2026-12-30T12:01"));
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
    putOff(which, "2027-01-12");
    assertThat(reasonsOf(which)).isEmpty();
    all.pause(which, "2027-01-05");
    clock.stopAt(moment("2027-01-04T23:59:59"));
    assertThat(reasonsOf(which)).isEmpty();
    clock.forward(SECOND);
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
    assertThat(all.listed(which, "callAgainOn")).isNull();
    seen.areTheSameEverywhere(all.one(), staff);
  }

  /** Somebody phoned, and the second person didn't find the number. So somebody phones again. */
  @Test
  void aReturnedEmailIsBackAfterACallThatDidNotHelp() {
    var which = all.sent();
    ways.report(which, EmailReports.Kind.RETURNED);
    putOff(which, "2027-01-05");
    assertThat(seen.ids(all.one())).isEmpty();
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    ways.addedBy(all.one(), admin, which.entry());
    clock.forward(Duration.ofMinutes(1));
    var call = ways.call(all.one(), admin, which.entry(), which.address());
    assertThat(seen.ids(all.one())).containsExactly("call-" + call);
    clock.forward(SECOND);
    postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/directory/calls/%s/decide".formatted(all.one().id(), call),
            Map.of("listed", false, "pressedBy", staff.email()))
        .then()
        .statusCode(200);
    assertThat(reasonsOf(which)).containsExactly("EMAIL_RETURNED");
    assertThat(all.listed(which, "callAgainOn")).isNull();
    seen.areTheSameEverywhere(all.one(), staff);
  }

  /** That nobody opened it is no news when its email came back. */
  @Test
  void theThirdWeekdayIsNoNewReasonBesideAReturnedEmail() {
    var which = all.sent();
    ways.report(which, EmailReports.Kind.RETURNED);
    putOff(which, "2027-01-05");
    clock.stopAt(moment("2026-12-31T12:00"));
    assertThat(seen.ids(all.one())).isEmpty();
    assertThat(all.page(which).getList("waiting.reasons.reason")).containsExactly("EMAIL_RETURNED");
    clock.stopAt(moment("2027-01-05T00:00"));
    assertThat(reasonsOf(which)).containsExactly("EMAIL_RETURNED");
  }

  /** So the moment of the status stands for the answer, and a day that somebody chose stays. */
  @ParameterizedTest
  @CsvSource({
    "NEEDS_HELP, PHONE_FIRST",
    "NEEDS_HELP, NEEDS_HELP",
    "NEEDS_HELP, CANNOT_SEND",
    "PHONE_FIRST, NEEDS_HELP",
    "CANNOT_SEND, NOT_A_PATIENT",
    "CANNOT_SEND, NEEDS_HELP"
  })
  void nobodyAnswersTwiceInTheSameStatus(String first, String second) {
    var which = all.opened();
    ways.answer(which, first);
    putOff(which, "2027-01-05");
    clock.forward(Duration.ofMinutes(1));
    var again =
        which
            .link()
            .post(
                "/answer",
                Map.of("kind", second, "reason", "Another one", "press", UUID.randomUUID()));
    assertThat(again.statusCode()).as(again.asString()).isBetween(400, 499);
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM transfers.request_answer WHERE request_id = '%s'"
                    .formatted(which.request())))
        .containsExactly("1");
    assertThat(seen.ids(all.one())).isEmpty();
  }

  /** One more reason brings all of them back, and when it is over, the day counts again. */
  @Test
  void aNewReasonBringsTheRowBack() {
    var which = locked();
    putOff(which, "2027-01-05");
    var other = practices.person(all.two(), "STAFF");
    var change =
        ways.propose(all.two(), other, which.entry(), which.address(), "new@middle.example");
    assertThat(reasonsOf(which)).containsExactly("LOCKED", "CHANGE_PROPOSED");
    assertThat(all.listed(which, "callAgainOn")).isNull();
    postIn(
            practices.sessionOf(other),
            "/api/staff/practices/%s/directory/changes/%s/take-back"
                .formatted(all.two().id(), change),
            Map.of("pressedBy", other.email()))
        .then()
        .statusCode(200);
    assertThat(reasonsOf(which)).isEmpty();
    assertThat(all.listed(which, "callAgainOn")).isEqualTo("2027-01-05");
  }

  /** Otherwise a link could end behind the day of a call. */
  @Test
  void whatIsNoCallIsNeverPutOff() {
    var which = all.opened();
    clock.stopAt(moment("2027-02-16T12:00"));
    all.openAgain(which);
    ways.answer(which, "NEEDS_HELP");
    assertThat(reasonsOf(which)).containsExactly("CANNOT_UPLOAD", "LINK_ENDS");
    putOff(which, "2027-02-20");
    var rows = seen.of(all.one());
    assertThat(rows.getList("tasks.step")).containsExactly("EXTEND_LINK");
    assertThat(rows.getBoolean("tasks[0].call")).isFalse();
    assertThat(rows.getString("tasks[0].phone")).isNull();
    assertThat(all.listed(which, "callAgainOn")).isEqualTo("2027-02-20");
    seen.areTheSameEverywhere(all.one(), staff);
  }

  /** The calls of one side never hide those of the other one. */
  @Test
  void eachSideHasADayOfItsOwn() {
    var which = locked();
    ways.tell(which, PatientMessage.WITHDRAWN);
    putOff(which, "2027-01-05");
    assertThat(seen.ids(all.one())).containsExactly("patient-" + which.request());
    putOff(which, "PATIENT", "2026-12-27", version(which, "PATIENT")).then().statusCode(204);
    assertThat(seen.ids(all.one())).isEmpty();
    // The list names the day on which the first of them is back.
    assertThat(all.listed(which, "callAgainOn")).isEqualTo("2026-12-27");
    ways.tell(which, PatientMessage.ARRIVED);
    assertThat(seen.reasons(all.one(), "patient-" + which.request()))
        .containsExactly("TELL_PATIENT", "TELL_PATIENT");
  }

  /** It is the same call, so the day that somebody chose for it stays. */
  @Test
  void anotherProblemBringsBackNoCallThatWasPutOff() {
    helper.asAdministrator(
        "SET LOCAL session_replication_role = replica; UPDATE transfers.signing_pack SET patient_email = NULL, patient_phone = '0491570156' WHERE id = '%s'"
            .formatted(all.one().signingPack()));
    var which = all.opened();
    all.move(which, Status.REFUSED);
    clock.forward(SECOND);
    putOff(which, "PATIENT", "2026-12-28", version(which, "PATIENT")).then().statusCode(204);
    clock.forward(SECOND);
    all.close(which);
    assertThat(seen.ids(all.one())).isEmpty();
    clock.stopAt(moment("2026-12-28T00:00:00"));
    assertThat(seen.reasons(all.one(), "patient-" + which.request()))
        .containsExactly("TELL_PATIENT");
  }

  // LATER_WRONG

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "",
        "2026-12-24",
        "2026-12-23",
        "2027-01-08",
        "2027-02-30",
        "some day",
        "9999-01-01"
      })
  void aWrongDayIsRefusedWithTheFirstAndTheLast(String day) {
    var which = locked();
    putOff(which, "OLD_PRACTICE", day, version(which, "OLD_PRACTICE"))
        .then()
        .statusCode(422)
        .body("code", equalTo("day-wrong"))
        .body("first", equalTo("2026-12-25"))
        .body("last", equalTo("2027-01-07"));
    assertThat(reasonsOf(which)).containsExactly("LOCKED");
    assertThat(history(which)).isEmpty();
  }

  @Test
  void thePracticeSetsTheLastDay() {
    var which = locked();
    putOff(which, "2027-01-07");
    all.set(Setting.LATEST_CALL_AGAIN, 2);
    assertThat(all.page(which).getString("waiting.lastDay")).isEqualTo("2026-12-26");
    // What somebody chose before stays.
    assertThat(seen.ids(all.one())).isEmpty();
    putOff(which, "OLD_PRACTICE", "2026-12-27", version(which, "OLD_PRACTICE"))
        .then()
        .statusCode(422)
        .body("last", equalTo("2026-12-26"));
  }

  /** Ten a day for one Request, and the same day again is none. */
  @Test
  void theEleventhChangeWaits() {
    var which = locked();
    // Another date of the same Request, which has a limit of its own.
    all.pause(which, "2026-12-30");
    var first = clock.instant();
    for (var time = 0; time < 10; time++) {
      putOff(which, time % 2 == 0 ? "2026-12-28" : "2026-12-29");
      clock.forward(Duration.ofMinutes(1));
    }
    var version = version(which, "OLD_PRACTICE");
    putOff(which, "OLD_PRACTICE", "2026-12-29", version).then().statusCode(204);
    putOff(which, "OLD_PRACTICE", "2026-12-28", version)
        .then()
        .statusCode(429)
        .body("code", equalTo("date-limit"))
        .body("nextAt", equalTo(first.plus(Duration.ofDays(1)).toString()));
    assertThat(history(which)).hasSize(10);
    clock.stopAt(first.plus(Duration.ofDays(1)));
    putOff(which, "OLD_PRACTICE", "2026-12-28", version).then().statusCode(204);
  }

  // CHANGED

  @Test
  void nobodyPutsOffWhatTheyDidNotSee() {
    var which = locked();
    var version = version(which, "OLD_PRACTICE");
    assertRefused(putOff(which, "OLD_PRACTICE", "2026-12-28", "AAAA"), 409, "request-changed");
    assertRefused(putOff(which, "PATIENT", "2026-12-28", version), 409, "request-changed");
    ways.unlock(which);
    assertRefused(putOff(which, "OLD_PRACTICE", "2026-12-28", version), 409, "request-changed");
    clock.forward(Duration.ofMinutes(5));
    ways.lock(which);
    assertRefused(putOff(which, "OLD_PRACTICE", "2026-12-28", version), 409, "request-changed");
    assertThat(version(which, "OLD_PRACTICE")).isNotEqualTo(version);
    assertThat(history(which)).isEmpty();
    assertThat(reasonsOf(which)).containsExactly("LOCKED");
  }

  @Test
  void whatIsMissingOrSomebodyElsesIsRefused() {
    var which = locked();
    var version = version(which, "OLD_PRACTICE");
    assertRefused(putOff(which, null, "2026-12-28", version), 400, "bad-request");
    assertRefused(putOff(which, "OLD_PRACTICE", "2026-12-28", null), 400, "bad-request");
    assertRefused(putOff(which, "SOMEBODY", "2026-12-28", version), 400, "bad-request");
    var other = practices.person(all.two(), "STAFF");
    assertRefused(putOff(other, which, "OLD_PRACTICE", "2026-12-28", version), 404, "not-found");
    // The same path with their own practice doesn't find it either.
    var theirs = new Sent(all.two(), which.entry(), which.request(), which.address(), which.link());
    assertRefused(putOff(other, theirs, "OLD_PRACTICE", "2026-12-28", version), 404, "not-found");
    assertRefused(
        ways.told(theirs, other, List.of(UUID.randomUUID().toString())), 404, "not-found");
    assertThat(history(which)).isEmpty();
  }

  /** Two people choose at the same moment: both are in the History, and the later one counts. */
  @Test
  void twoDaysAtTheSameMoment() throws Exception {
    var which = locked();
    var version = version(which, "OLD_PRACTICE");
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    var answers =
        helper.whileLocked(
            HOLD,
            () -> putOff(staff, which, "OLD_PRACTICE", "2026-12-28", version).statusCode(),
            () -> putOff(admin, which, "OLD_PRACTICE", "2026-12-29", version).statusCode());
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(204);
    }
    assertThat(history(which)).hasSize(2);
    assertThat(history(which).getLast())
        .contains("\"NEW\": \"%s\"".formatted(all.listed(which, "callAgainOn")));
  }

  // TOLD, TOLD_TWICE, NO_NUMBER

  /** It stays, also once the Request is over, until somebody says that they phoned. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aCallToThePatientEndsOnlyWhenStaffSaySo(boolean isFinished) {
    var which = all.opened();
    ways.tell(which, PatientMessage.WITHDRAWN);
    // The same again is still one call.
    ways.tell(which, PatientMessage.WITHDRAWN);
    if (isFinished) {
      all.move(all.one(), which.request(), Status.CLOSED, ClosedReason.WITHDRAWN);
    }
    var rows = seen.of(all.one());
    assertThat(rows.getList("tasks.id")).containsExactly("patient-" + which.request());
    assertThat(rows.getList("tasks[0].reasons.message")).containsExactly("WITHDRAWN");
    assertThat(rows.getBoolean("tasks[0].call")).isTrue();

    var calls = ways.openCalls(which);
    assertThat(all.page(which).getList("waiting.calls[0].ids")).isEqualTo(calls);
    clock.forward(Duration.ofDays(1));
    ways.told(which, calls).then().statusCode(204);
    assertThat(seen.ids(all.one())).isEmpty();
    var entry = "PERSON_TOLD %s {\"CHOICE\": \"WITHDRAWN\"}".formatted(staff.id());
    assertThat(history(which)).containsExactly(entry);
    assertThat(all.page(which).getString("history[0].event")).isEqualTo("PERSON_TOLD");

    // TOLD_TWICE: the first one stays.
    clock.forward(Duration.ofMinutes(1));
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    ways.told(which, admin, calls).then().statusCode(204);
    assertThat(history(which)).containsExactly(entry);
    assertThat(all.ask("SELECT told_by FROM transfers.patient_call"))
        .isEqualTo(staff.id().toString());
  }

  @Test
  void twoWhoSayItAtOnceAreOneEntry() throws Exception {
    var which = all.opened();
    ways.tell(which, PatientMessage.SENT);
    var calls = ways.openCalls(which);
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    var answers =
        helper.whileLocked(
            HOLD,
            () -> ways.told(which, staff, calls).statusCode(),
            () -> ways.told(which, admin, calls).statusCode());
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(204);
    }
    assertThat(history(which)).hasSize(1);
  }

  /** Only what the page showed is ended, and nothing of it when one of them isn't of this one. */
  @Test
  void aCallThatCameMeanwhileStays() {
    var which = all.opened();
    ways.tell(which, PatientMessage.SENT);
    var calls = ways.openCalls(which);
    clock.forward(SECOND);
    ways.tell(which, PatientMessage.ARRIVED);
    assertRefused(
        ways.told(which, List.of(calls.getFirst(), UUID.randomUUID().toString())),
        404,
        "not-found");
    assertRefused(ways.told(which, List.of()), 400, "bad-request");
    assertThat(ways.openCalls(which)).hasSize(2);
    ways.told(which, calls).then().statusCode(204);
    assertThat(seen.of(all.one()).getList("tasks[0].reasons.message")).containsExactly("ARRIVED");
    // The same thing can have to be said again later.
    clock.forward(SECOND);
    ways.tell(which, PatientMessage.SENT);
    assertThat(seen.of(all.one()).getList("tasks[0].reasons.message"))
        .containsExactly("ARRIVED", "SENT");
  }

  /** Whoever signed is the one to phone, and without a number the row is there all the same. */
  @ParameterizedTest
  @CsvSource({"false, 0491570156", "true, 0491570156", "false,", "true,"})
  void whoeverSignedIsPhoned(boolean isSigner, String phone) {
    var which = all.opened();
    var pack = all.one().signingPack();
    var number = phone == null ? "NULL" : "'" + phone + "'";
    helper.asAdministrator(
        "SET LOCAL session_replication_role = replica; "
            + (isSigner
                ? """
                UPDATE transfers.signing_pack SET someone_else_signs = true WHERE id = '%1$s';
                INSERT INTO transfers.signer (pack_id, name, phone, email, authority, practice_id)
                VALUES ('%1$s', 'Signa Tory-Invented', %2$s, %3$s, 'PARENT', '%4$s')\
                """
                    .formatted(
                        pack, number, phone == null ? "'s@signer.example'" : "NULL", all.one().id())
                : "UPDATE transfers.signing_pack SET patient_phone = %s WHERE id = '%s'"
                    .formatted(number, pack)));
    ways.tell(which, PatientMessage.SENT);
    var rows = seen.of(all.one());
    assertThat(rows.getString("tasks[0].phone")).isEqualTo(phone);
    assertThat(rows.getObject("tasks[0].signer", Boolean.class)).isEqualTo(isSigner ? true : null);
    assertThat(rows.getString("tasks[0].callName"))
        .isEqualTo(isSigner ? "Signa Tory-Invented" : rows.getString("tasks[0].patient"));
    var page = all.page(which);
    assertThat(page.getString("waiting.calls[0].phone")).isEqualTo(phone);
    assertThat(page.getString("waiting.calls[0].name"))
        .isEqualTo(rows.getString("tasks[0].callName"));
    ways.told(which, ways.openCalls(which)).then().statusCode(204);
    assertThat(seen.ids(all.one())).isEmpty();
  }

  /** A signer is the one to phone as soon as there is one, whatever the form says about it. */
  @Test
  void aSignerIsPhonedWhateverTheFormSays() {
    var which = all.opened();
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.signing_pack SET someone_else_signs = false WHERE id = '%1$s';
        INSERT INTO transfers.signer (pack_id, name, phone, authority, practice_id)
        VALUES ('%1$s', 'Signa Tory-Invented', '0491570156', 'PARENT', '%2$s')\
        """
            .formatted(all.one().signingPack(), all.one().id()));
    ways.tell(which, PatientMessage.SENT);
    var rows = seen.of(all.one());
    assertThat(rows.getString("tasks[0].callName")).isEqualTo("Signa Tory-Invented");
    assertThat(rows.getString("tasks[0].phone")).isEqualTo("0491570156");
    assertThat(rows.getBoolean("tasks[0].signer")).isTrue();
  }

  /**
   * The Patient must not get what is meant for somebody else, and the row is there all the same.
   */
  @Test
  void whenNobodyKnowsWhoSignedNobodyIsNamed() {
    var which = all.opened();
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        DELETE FROM transfers.signer WHERE pack_id = '%1$s';
        UPDATE transfers.signing_pack SET someone_else_signs = true,
          signed_at = coalesce(signed_at, prepared_at),
          frozen_at = coalesce(frozen_at, prepared_at), patient_phone = '0491570157'
        WHERE id = '%1$s'\
        """
            .formatted(all.one().signingPack()));
    ways.tell(which, PatientMessage.SENT);
    var rows = seen.of(all.one());
    assertThat(rows.getList("tasks.id")).containsExactly("patient-" + which.request());
    assertThat(rows.getString("tasks[0].phone")).isNull();
    assertThat(rows.getString("tasks[0].callName")).isNull();
    assertThat(all.page(which).getString("waiting.calls[0].phone")).isNull();
    seen.areTheSameEverywhere(all.one(), staff);
    ways.told(which, ways.openCalls(which)).then().statusCode(204);
    assertThat(seen.ids(all.one())).isEmpty();
  }

  /** The database keeps the first who said it, whatever the program does. */
  @Test
  void aCallIsMadeOnce() {
    var which = all.opened();
    ways.tell(which, PatientMessage.SENT);
    ways.told(which, ways.openCalls(which)).then().statusCode(204);
    for (var sql :
        List.of(
            "UPDATE transfers.patient_call SET told_at = told_at + interval '1 hour'",
            "UPDATE transfers.patient_call SET told_at = NULL, told_by = NULL",
            """
            INSERT INTO transfers.patient_call (id, practice_id, request_id, about, made_at, told_at,
              told_by)
            SELECT gen_random_uuid(), practice_id, request_id, 'ARRIVED', made_at, told_at, told_by
            FROM transfers.patient_call\
            """)) {
      assertThatThrownBy(() -> helper.asAdministrator(sql))
          .as(sql)
          .hasStackTraceContaining("A call is made once, after it was needed");
    }
  }

  /** A practice that is suspended, or that may send nothing new, by what each can still do. */
  @Test
  void onlyASuspensionStopsIt() {
    var which = locked();
    var version = version(which, "OLD_PRACTICE");
    practices.switchOff(all.one());
    putOff(which, "OLD_PRACTICE", "2026-12-28", version).then().statusCode(204);
    practices.suspend(all.one());
    assertRefused(putOff(which, "OLD_PRACTICE", "2026-12-29", version), 403, "practice-suspended");
    assertRefused(
        ways.told(which, List.of(UUID.randomUUID().toString())), 403, "practice-suspended");
  }

  /** The Super Admin sees neither, also while helping. */
  @Test
  void theSuperAdminReachesNothingOfIt() {
    var which = locked();
    putOff(which, "2026-12-28");
    ways.tell(which, PatientMessage.SENT);
    var session = helper.signedIn(helper.account());
    var here = "/api/staff/practices/%s/".formatted(all.one().id());
    for (var what : List.of("needs-you", "needs-you/mark")) {
      assertThat(getIn(session, here + what).statusCode()).isEqualTo(404);
    }
    var entry = SignInHelper.startHelping(session, all.one().id());
    for (var what : List.of("needs-you", "needs-you/mark")) {
      assertThat(SignInHelper.callHelping(session, entry, "GET", here + what, null).statusCode())
          .isEqualTo(404);
    }
  }
}
