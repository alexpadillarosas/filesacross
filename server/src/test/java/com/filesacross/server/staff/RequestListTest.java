package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.NoNulls.fieldsOf;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.deleteIn;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.RequestEvent;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The lists of Requests, the page of one with its History, and "Viewed by" (Story 2.3). */
@ServerTest
class RequestListTest {

  private static final String STAFF = "STAFF";
  private static final String ADMIN = "PRACTICE_ADMIN";
  private static final String PATIENT = remember("Mia Invented-Listed");
  private static final String EMAIL = remember("mia.invented@patient.example");

  /** As in the server: so many in one part of a list. */
  private static final int PART = 50;

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;

  private Both both;
  private Person staff;
  private Person admin;
  private String session;
  private String ofAdmin;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    staff = practices.person(both.one(), STAFF);
    admin = practices.person(both.one(), ADMIN);
    signInAgain();
    helper.asAdministrator(
        "TRUNCATE core.history, transfers.request_opening, transfers.request_answer,"
            + " transfers.delivery, transfers.receipt, transfers.file_confirmation,"
            + " transfers.request_note, transfers.request_note_deletion,"
            + " transfers.call_again, transfers.patient_call,"
            + " transfers.files_asked, transfers.files_blocked, transfers.blocked_file, transfers.request,"
            + " transfers.typed_recipient,"
            + " transfers.request_sending, transfers.request_reminder, transfers.signed_form,"
            + " transfers.signed_recipient, transfers.signing_pack, transfers.signer, transfers.signer_check,"
            + " transfers.paper_signer_check, transfers.paper_form, transfers.paper_print,"
            + " transfers.form_email,"
            + " transfers.patient_check");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** A session doesn't last for days. */
  private void signInAgain() {
    session = practices.sessionOf(staff);
    ofAdmin = practices.sessionOf(admin);
  }

  private void setTimeZone(String zone) {
    helper.asAdministrator(
        "UPDATE core.practice SET time_zone = '%s' WHERE id = '%s'"
            .formatted(zone, both.one().id()));
  }

  private String path(String what) {
    return "/api/staff/practices/%s/requests/%s".formatted(both.one().id(), what);
  }

  /**
   * Many at once, each with a pack of its own.
   *
   * @param appointment in SQL, where n is the number of each
   * @param created in SQL, as above
   */
  private void add(Practice practice, int count, String appointment, String created) {
    helper.asAdministrator(
        """
        WITH made AS (
          INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
            someone_else_signs, form_id, prepared_by, prepared_at, appointment_date, practice_id)
          SELECT gen_random_uuid(), '%s ' || n, '1970-02-03', '%s', false, gen_random_uuid(), '%s',
            %s, %s, '%s'
          FROM generate_series(1, %d) n RETURNING id, prepared_at, practice_id)
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        SELECT gen_random_uuid(), id, '%s',
          translate(to_char(100000 + (SELECT count(*) FROM transfers.request)
            + row_number() OVER (), 'FM000-000'), '01', 'CD'),
          'WAITING_FOR_SIGNATURE', prepared_at, prepared_at, practice_id
        FROM made\
        """
            .formatted(
                PATIENT,
                EMAIL,
                practice.practiceAdmin(),
                created,
                appointment,
                practice.id(),
                count,
                practice.directoryEntry()));
  }

  /** One, whose Patient is called like this. */
  private String addOne(String name, String appointment, String created) {
    add(
        both.one(),
        1,
        appointment == null ? "NULL" : "DATE '%s'".formatted(appointment),
        "TIMESTAMPTZ '%s'".formatted(created));
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET patient_name = '%s'
        WHERE patient_name = '%s 1' AND practice_id = '%s'\
        """
            .formatted(remember(name), PATIENT, both.one().id()));
    return idOf(name);
  }

  private String idOf(String name) {
    return helper
        .asAdministrator(
            """
            SELECT r.id FROM transfers.request r JOIN transfers.signing_pack p ON p.id = pack_id
            WHERE patient_name = '%s'\
            """
                .formatted(name))
        .getFirst();
  }

  private Response list(String which, Map<String, Object> after) {
    var question = new HashMap<String, Object>(Map.of("list", which));
    if (after != null) {
      question.put("after", after);
    }
    return postIn(session, path("list"), question);
  }

  private static JsonPath ok(Response answer) {
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private List<String> patients(String which) {
    return ok(list(which, null)).getList("requests.patient", String.class);
  }

  private static Map<String, Object> page(String page, Person person) {
    var question = new HashMap<String, Object>();
    question.put("page", page);
    question.put("openedBy", person.email());
    return question;
  }

  private static String newPage() {
    return UUID.randomUUID().toString();
  }

  private Response open(String request) {
    return open(request, newPage());
  }

  private Response open(String request, String page) {
    return postIn(session, path(request + "/open"), page(page, staff));
  }

  private Response viewedBy(String request) {
    return getIn(ofAdmin, path(request + "/viewed-by"));
  }

  private List<String> viewers(String request) {
    return ok(viewedBy(request)).getList("openings.name", String.class);
  }

  private int openings() {
    return Integer.parseInt(
        helper.asAdministrator("SELECT count(*) FROM transfers.request_opening").getFirst());
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain(PATIENT, EMAIL);
  }

  private void change(String request, Status to, ClosedReason reason) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection, Actor.person(staff.id()), UUID.fromString(request), to, reason);
          return null;
        });
  }

  /** What it's called, for whoever left too. */
  private String nameOf(Person person) {
    return helper
        .asAdministrator("SELECT name FROM core.person WHERE id = '%s'".formatted(person.id()))
        .getFirst();
  }

  /** ORDER. Today is 24 December 2026. */
  @Test
  void theNearestComingAppointmentIsFirstThenTheOldest() {
    addOne("Newest", null, "2026-12-23T01:00:00Z");
    addOne("Oldest", null, "2026-11-01T01:00:00Z");
    addOne("Last week", "2026-12-17", "2026-12-01T01:00:00Z");
    addOne("Yesterday", "2026-12-23", "2026-12-02T01:00:00Z");
    addOne("Next week, newer", "2026-12-31", "2026-12-05T01:00:00Z");
    addOne("Next week, older", "2026-12-31", "2026-12-04T01:00:00Z");
    addOne("Today", "2026-12-24", "2026-12-22T01:00:00Z");
    addOne("Tomorrow", "2026-12-25", "2026-12-21T01:00:00Z");

    assertThat(patients("OPEN"))
        .containsExactly(
            "Today",
            "Tomorrow",
            "Next week, older",
            "Next week, newer",
            "Oldest",
            "Last week",
            "Yesterday",
            "Newest");
  }

  /** ORDER: those of the same age don't change places. */
  @Test
  void ofTheSameAgeTheOrderStays() {
    add(both.one(), 20, "NULL", "TIMESTAMPTZ '2026-12-20T01:00:00Z'");
    var first = patients("OPEN");
    helper.asAdministrator("UPDATE transfers.signing_pack SET version = version + 1");
    assertThat(first).hasSize(20).doesNotHaveDuplicates().isEqualTo(patients("OPEN"));
  }

  @Test
  void aRowHasOnlyWhatTheListShows() {
    var id = addOne(PATIENT, "2027-01-05", "2026-12-20T01:00:00Z");
    var answer = list("OPEN", null);
    var row = ok(answer).getMap("requests[0]");
    assertThat(row)
        .containsOnlyKeys(
            "id",
            "reference",
            "patient",
            "oldPractice",
            "status",
            "since",
            "days",
            "appointment",
            "aboutToLeave",
            "locked",
            "onHold",
            "hasNotes",
            "toSendAgain",
            "needsAction")
        .containsEntry("needsAction", false)
        .containsEntry("toSendAgain", false)
        .containsEntry("hasNotes", false)
        .containsEntry("onHold", false)
        .containsEntry("locked", false)
        .containsEntry("aboutToLeave", false)
        .containsEntry("id", id)
        .containsEntry("patient", PATIENT)
        .containsEntry("status", "WAITING_FOR_SIGNATURE")
        .containsEntry("days", 4)
        .containsEntry("appointment", "2027-01-05");
    assertThat(answer.jsonPath().getMap("requests[0].oldPractice"))
        .containsOnlyKeys("name", "suburb", "state")
        .containsEntry("suburb", "Invented Town");
    assertThat(fieldsOf(RequestResource.ListedRequestAnswer.class))
        .containsExactlyInAnyOrder(
            "id",
            "reference",
            "patient",
            "oldPractice",
            "status",
            "closedReason",
            "since",
            "days",
            "appointment",
            "aboutToLeave",
            "emailState",
            "locked",
            "onHold",
            "hasNotes",
            "addressNews",
            "toSendAgain",
            "namedAs",
            "rejected",
            "twice",
            "pausedUntil",
            "askedOn",
            "linkEndsOn",
            "linkOver",
            "callAgainOn",
            "needsAction");
    assertThat(fieldsOf(RequestResource.ListedOldPracticeAnswer.class))
        .containsExactlyInAnyOrder("name", "suburb", "state");
    assertThat(withoutIds(answer.asString())).doesNotContain(EMAIL, "1970");
  }

  /**
   * DAYS, by dates and not by 24 hours. In Sydney, 4 October 2026 has 23 hours and 4 April 2027 has
   * 25.
   */
  @ParameterizedTest
  @CsvSource({
    // From 23:30 to 0:30, and from 0:30 to 23:30.
    "Australia/Sydney, 2026-12-23T12:30:00Z, 2026-12-23T13:30:00Z, 1",
    "Australia/Sydney, 2026-12-23T13:30:00Z, 2026-12-24T12:30:00Z, 0",
    // The same moments elsewhere.
    "Australia/Perth, 2026-12-23T12:30:00Z, 2026-12-23T13:30:00Z, 0",
    "Australia/Perth, 2026-12-23T15:30:00Z, 2026-12-23T16:30:00Z, 1",
    // 23:30 on the 3rd to 0:30 on the 5th are 24 hours, and all of the 4th of April 25.
    "Australia/Sydney, 2026-10-03T13:30:00Z, 2026-10-04T13:30:00Z, 2",
    "Australia/Sydney, 2027-04-03T13:30:00Z, 2027-04-04T13:30:00Z, 0",
    "Australia/Sydney, 2026-11-24T13:30:00Z, 2026-12-24T13:30:00Z, 30"
  })
  void theDaysAreThoseOfTheCalendarOfThePractice(String zone, String since, String now, int days) {
    setTimeZone(zone);
    clock.stopAt(Instant.parse(now));
    signInAgain();
    var id = addOne(PATIENT, null, since);
    assertThat(ok(list("OPEN", null)).getInt("requests[0].days")).isEqualTo(days);
    assertThat(ok(open(id)).getInt("days")).isEqualTo(days);
  }

  /** The page waits for the signature as long as there is no form, and a null would be one. */
  @Test
  void aRequestThatNobodySignedHasNoSignedForm() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    assertThat(ok(open(id)).getMap(""))
        .containsEntry("status", "WAITING_FOR_SIGNATURE")
        .doesNotContainKeys("signedForm", "confirmed");
  }

  @Test
  void theDaysCountFromThePresentStatus() {
    var id = addOne(PATIENT, null, "2026-12-01T01:00:00Z");
    assertThat(ok(open(id)).getInt("days")).isEqualTo(23);
    change(id, Status.READY_TO_SEND, null);
    assertThat(ok(open(id)).getInt("days")).isZero();
    clock.forward(Duration.ofDays(2));
    signInAgain();
    assertThat(ok(list("OPEN", null)).getInt("requests[0].days")).isEqualTo(2);
  }

  /** In Perth it is still the day before, so that appointment is coming there. */
  @Test
  void whetherAnAppointmentIsComingIsAskedInThePractice() {
    addOne("Older", null, "2026-12-01T01:00:00Z");
    addOne("Appointment", "2026-12-24", "2026-12-02T01:00:00Z");
    clock.stopAt(Instant.parse("2026-12-24T14:00:00Z"));
    signInAgain();
    setTimeZone("Australia/Perth");
    assertThat(patients("OPEN")).containsExactly("Appointment", "Older");
    setTimeZone("Australia/Sydney");
    assertThat(patients("OPEN")).containsExactly("Older", "Appointment");
  }

  /** FINISHED */
  @Test
  void whatIsFinishedStandsInItsOwnListAndCanBeOpened() {
    var open = addOne("Still open", null, "2026-12-03T01:00:00Z");
    var closed = addOne("Closed", null, "2026-12-02T01:00:00Z");
    var complete = addOne("Complete", "2026-12-30", "2026-12-01T01:00:00Z");
    change(closed, Status.CLOSED, ClosedReason.WITHDRAWN);
    clock.forward(Duration.ofMinutes(1));
    change(complete, Status.COMPLETE, null);

    assertThat(patients("OPEN")).containsExactly("Still open");
    list("FINISHED", null)
        .then()
        .statusCode(200)
        .body("requests.id", contains(complete, closed))
        .body("requests.status", contains("COMPLETE", "CLOSED"))
        .body("requests.closedReason", contains(nullValue(), equalTo("WITHDRAWN")))
        .body("next", nullValue());
    open(closed).then().statusCode(200).body("closedReason", equalTo("WITHDRAWN"));
    open(complete).then().statusCode(200).body("status", equalTo("COMPLETE"));
    open(open).then().statusCode(200);
  }

  /** EMPTY, also beside another practice that has some. */
  @Test
  void aPracticeWithoutRequestsHasEmptyLists() {
    add(both.other(), 3, "NULL", "now()");
    for (var which : List.of("OPEN", "FINISHED")) {
      list(which, null)
          .then()
          .statusCode(200)
          .body("requests", hasSize(0))
          .body("next", nullValue());
    }
  }

  /** Every part of a list, with something happening after each one. */
  private List<String> everyPart(String which, Runnable afterEach) {
    var ids = new ArrayList<String>();
    Map<String, Object> after = null;
    do {
      var answer = ok(list(which, after));
      var part = answer.getList("requests.id", String.class);
      after = answer.getMap("next");
      assertThat(part).hasSizeLessThanOrEqualTo(PART);
      if (after != null) {
        assertThat(part).hasSize(PART);
      }
      ids.addAll(part);
      afterEach.run();
    } while (after != null);
    return ids;
  }

  private List<String> ids(String where) {
    return helper.asAdministrator("SELECT id FROM transfers.request WHERE " + where);
  }

  /**
   * MANY: 2,000 with only a few different moments and appointments, so that the ID decides. While
   * somebody reads the list, others end, come, and move from one place to another.
   */
  @Test
  void of2000NobodyIsMissingOrTwice() {
    add(
        both.one(),
        2000,
        "CASE WHEN n % 3 = 0 THEN DATE '2026-12-20' + n % 10 END",
        "TIMESTAMPTZ '2026-12-20T01:00:00.123456Z' - n % 7 * interval '1 microsecond'");
    // A real database does this by itself within about a minute.
    helper.asAdministrator("ANALYZE transfers.signing_pack, transfers.request");
    var all = ids("true");
    assertThat(everyPart("OPEN", () -> {})).hasSize(2000).containsExactlyInAnyOrderElementsOf(all);

    var changed = new ArrayList<String>();
    var seen =
        everyPart(
            "OPEN",
            () -> {
              changed.addAll(
                  helper.asAdministrator(
                      """
                      UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN'
                      WHERE id IN (SELECT id FROM transfers.request WHERE status <> 'CLOSED'
                        ORDER BY md5(id::text) LIMIT 3) RETURNING id\
                      """));
              changed.addAll(
                  helper.asAdministrator(
                      """
                      WITH moved AS (UPDATE transfers.signing_pack SET appointment_date = '2026-12-25'
                        WHERE id IN (SELECT pack_id FROM transfers.request WHERE status <> 'CLOSED'
                          ORDER BY md5(id::text) DESC LIMIT 3) RETURNING id)
                      SELECT r.id FROM transfers.request r JOIN moved ON moved.id = pack_id\
                      """));
              add(both.one(), 1, "NULL", "TIMESTAMPTZ '2026-12-20T01:00:00Z'");
            });
    var others = new ArrayList<>(all);
    others.removeAll(changed);
    assertThat(others).hasSizeGreaterThan(1500);
    seen.retainAll(others);
    assertThat(seen).containsExactlyInAnyOrderElementsOf(others);
  }

  /** MANY */
  @Test
  void ofManyFinishedOnesNobodyIsMissingOrTwice() {
    add(both.one(), 230, "NULL", "TIMESTAMPTZ '2026-12-20T01:00:00Z'");
    helper.asAdministrator(
        """
        UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN',
          status_since = TIMESTAMPTZ '2026-12-21T01:00:00.654321Z'
            - (hashtext(id::text) & 3) * interval '1 microsecond'\
        """);
    var all = ids("true");
    add(both.one(), 20, "NULL", "TIMESTAMPTZ '2026-12-20T01:00:00Z'");
    var seen = everyPart("FINISHED", () -> change(newestOpen(), Status.COMPLETE, null));
    assertThat(seen).containsExactlyInAnyOrderElementsOf(all);
  }

  private String newestOpen() {
    return ids("status = 'WAITING_FOR_SIGNATURE' ORDER BY id LIMIT 1").getFirst();
  }

  /** Whose appointment was today is still where the list put them when it began. */
  @Test
  void aListThatBeganBeforeMidnightGoesOnInTheSameOrder() {
    add(both.one(), 60, "DATE '2026-12-24'", "TIMESTAMPTZ '2026-12-20T01:00:00Z'");
    add(both.one(), 60, "NULL", "TIMESTAMPTZ '2026-12-10T01:00:00Z'");
    clock.stopAt(Instant.parse("2026-12-24T12:59:59Z"));
    signInAgain();
    var seen = everyPart("OPEN", () -> clock.forward(Duration.ofSeconds(1)));
    assertThat(seen).containsExactlyInAnyOrderElementsOf(ids("true"));
    // One that begins now has another order.
    assertThat(everyPart("OPEN", () -> {})).isNotEqualTo(seen);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"list\": \"OTHER\"}",
        "{\"list\": \"OPEN\", \"after\": {}}",
        "{\"list\": \"OPEN\", \"after\": {\"day\": \"2026-12-24\", \"since\": \"2026-12-24T00:00:00Z\"}}",
        "{\"list\": \"OPEN\", \"after\": {\"day\": \"2026-12-24\","
            + " \"id\": \"0190c1a0-0000-7000-8000-00000000000a\"}}",
        "{\"list\": \"FINISHED\", \"after\": {\"day\": \"+999999-12-24\","
            + " \"since\": \"2026-12-24T00:00:00Z\", \"id\": \"0190c1a0-0000-7000-8000-00000000000a\"}}",
        "{\"list\": \"FINISHED\", \"after\": {\"day\": \"2026-12-24\","
            + " \"since\": \"+999999-12-24T00:00:00Z\", \"id\": \"0190c1a0-0000-7000-8000-00000000000a\"}}"
      })
  void aPlaceThatTheServerNeverGaveIsRefused(String question) {
    assertRefused(postIn(session, path("list"), question), 400, "bad-request");
  }

  private Response prepared(String... oldPractices) {
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/signing-packs".formatted(both.one().id()),
            Map.of(
                "form",
                UUID.randomUUID(),
                "typedBy",
                staff.email(),
                "details",
                details(EMAIL),
                "oldPractices",
                List.of(oldPractices),
                "shown",
                List.of()));
    answer.then().statusCode(200);
    return answer;
  }

  private static Map<String, Object> details(String email) {
    return Map.of(
        "name", PATIENT, "dateOfBirth", "3/2/1970", "email", email, "someoneElseSigns", false);
  }

  /**
   * OPEN_ONE: a change of the other Request of the same pack stands only in the History of that.
   */
  @Test
  void aRequestIsShownWithItsHistory() {
    var first = both.one().directoryEntry().toString();
    var second = both.other().directoryEntry().toString();
    var pack = prepared(first, second).jsonPath();
    var id = pack.getString("requests.find { it.oldPractice.id == '%s' }.id".formatted(first));
    var other = pack.getString("requests.find { it.oldPractice.id == '%s' }.id".formatted(second));
    clock.forward(Duration.ofMinutes(5));
    var changed =
        Map.of(
            "version",
            1,
            "typedBy",
            admin.email(),
            "details",
            details(remember("mia.other@patient.example")),
            "oldPractices",
            List.of(first, second),
            "shown",
            List.of());
    postIn(
            ofAdmin,
            "/api/staff/practices/%s/signing-packs/%s"
                .formatted(both.one().id(), pack.getString("id")),
            changed)
        .then()
        .statusCode(200);
    clock.forward(Duration.ofMinutes(5));
    change(other, Status.CLOSED, ClosedReason.WITHDRAWN);
    change(id, Status.READY_TO_SEND, null);

    var opened = open(id);
    opened
        .then()
        .statusCode(200)
        .body("id", equalTo(id))
        .body("pack", equalTo(pack.getString("id")))
        .body("status", equalTo("READY_TO_SEND"))
        .body("patient", equalTo(PATIENT))
        .body("dateOfBirth", equalTo("1970-02-03"))
        .body("email", equalTo("mia.other@patient.example"))
        .body("oldPractice.id", equalTo(first))
        .body("moreHistory", equalTo(false))
        .body("history", hasSize(4))
        .body("history[0].event", equalTo("REQUEST_STATUS_CHANGED"))
        .body("history[0].from", equalTo("WAITING_FOR_SIGNATURE"))
        .body("history[0].to", equalTo("READY_TO_SEND"))
        .body("history[0].at", equalTo("2026-12-24T01:10:00Z"))
        .body("history[0].name", equalTo(nameOf(staff)))
        .body("history[1].event", equalTo("SIGNING_PACK_CHANGED"))
        .body("history[1].changed", contains("EMAIL"))
        .body("history[1].at", equalTo("2026-12-24T01:05:00Z"))
        .body("history[1].name", equalTo(nameOf(admin)));
    assertThat(opened.jsonPath().getString("reference"))
        .isEqualTo(
            helper
                .asAdministrator(
                    "SELECT reference FROM transfers.request WHERE id = '%s'".formatted(id))
                .getFirst());
    // The two that began it have the same moment here.
    assertThat(opened.jsonPath().getList("history[2..3].event", String.class))
        .containsExactlyInAnyOrder("SIGNING_PACK_PREPARED", "REQUEST_STATUS_CHANGED");
    assertThat(opened.jsonPath().getList("history.closedReason")).containsOnlyNulls();

    assertThat(ok(open(other)).getList("history.closedReason", String.class))
        .containsExactly("WITHDRAWN", null, null, null);
    open(other).then().body("history[0].closedReason", equalTo("WITHDRAWN"));
    // Opening one is nothing that its History knows.
    open(id).then().body("history", hasSize(4));
  }

  /** What a later release wrote is never shown as a code, and neither is it an error. */
  @Test
  void whatThisReleaseDoesNotKnowIsLeftOut() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    for (var entry :
        List.of(
            "'INVENTED_EVENT', '2026-12-21', 'VISITOR', NULL, '{\"REASON\": \"INVENTED\"}'",
            "'REQUEST_STATUS_CHANGED', '2026-12-22', 'SERVER_COMMAND', NULL,"
                + " '{\"STATUS\": {\"OLD\": \"SENT\", \"NEW\": \"INVENTED\"}}'",
            // The Super Admin, whom a practice can't see.
            "'SIGNING_PACK_CHANGED', '2026-12-23', 'PERSON', gen_random_uuid(),"
                + " '{\"CHANGED\": [\"INVENTED\", \"PHONE\"]}'")) {
      helper.asAdministrator(
          """
          INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, details, subject_id,
            practice_id) VALUES (gen_random_uuid(), %s, '%s', '%s')\
          """
              .formatted(entry, id, both.one().id()));
    }
    var answer = open(id);
    answer
        .then()
        .statusCode(200)
        .body("history", hasSize(3))
        .body("history[0].name", nullValue())
        .body("history[0].actor", equalTo("PERSON_OUTSIDE"))
        .body("history[0].changed", contains("PHONE"))
        .body("history[1].from", equalTo("SENT"))
        .body("history[1].to", nullValue())
        .body("history[1].actor", equalTo("SERVER_COMMAND"))
        .body("history[2].event", nullValue())
        .body("history[2].actor", equalTo("VISITOR"));
    assertThat(answer.asString()).doesNotContain("INVENTED");
  }

  /** Whoever adds an event says here whether the page of a Request must know it. */
  @Test
  void everyEventIsAboutARequestOrNot() {
    var notAboutRequests =
        Stream.of(
            HistoryEvent.ACCOUNT_CREATED,
            HistoryEvent.EMAIL_CHANGED,
            HistoryEvent.SET_UP_LINK_MADE,
            HistoryEvent.SET_UP_FINISHED,
            HistoryEvent.SIGN_IN_RESET,
            HistoryEvent.RESET_LINK_SENT_AGAIN,
            HistoryEvent.RESET_CALL_RECORDED,
            HistoryEvent.PASSWORD_CHANGED,
            HistoryEvent.SIGNED_IN,
            HistoryEvent.SIGN_IN_REFUSED,
            HistoryEvent.SIGN_IN_LOCKED,
            HistoryEvent.ADDRESS_BLOCKED,
            HistoryEvent.SIGNED_OUT,
            HistoryEvent.SESSION_ENDED,
            HistoryEvent.RECOVERY_CODES_MADE,
            HistoryEvent.RECOVERY_CODES_SAVED,
            HistoryEvent.RECOVERY_CODE_USED,
            HistoryEvent.AUTHENTICATOR_CONNECTED,
            HistoryEvent.CONFIRMATION_REFUSED,
            HistoryEvent.COMPUTER_REMEMBERED,
            HistoryEvent.COMPUTER_FORGOTTEN,
            HistoryEvent.ALL_COMPUTERS_FORGOTTEN,
            // It stays when everything about the Request is gone, so no page can show it.
            HistoryEvent.REQUEST_DELETED,
            HistoryEvent.PASSKEY_ADDED,
            HistoryEvent.PASSKEY_FIRST_USED,
            HistoryEvent.PASSKEYS_COMPLETE,
            HistoryEvent.PASSKEY_REMOVED,
            HistoryEvent.PRACTICE_CREATED,
            HistoryEvent.PRACTICE_HELP_STARTED,
            HistoryEvent.PRACTICE_HELP_LEFT,
            HistoryEvent.PRACTICE_HELP_ENDED,
            HistoryEvent.PRACTICE_PAGE_SEEN,
            HistoryEvent.INVITATION_SENT,
            HistoryEvent.INVITATION_SENT_AGAIN,
            HistoryEvent.INVITATION_REFUSED,
            HistoryEvent.INVITATION_CANCELLED,
            HistoryEvent.INVITATION_ACCEPTED,
            HistoryEvent.ROLE_CHANGED,
            HistoryEvent.PERSON_REMOVED,
            HistoryEvent.PRACTICE_DETAILS_CHANGED,
            HistoryEvent.REPLY_INBOX_CHANGED,
            HistoryEvent.REPLY_INBOX_WITHDRAWN,
            HistoryEvent.CODE_SENT_AGAIN,
            HistoryEvent.CODE_REFUSED,
            HistoryEvent.REPLY_INBOX_CONFIRMED,
            HistoryEvent.PRACTICE_CHECK_RECORDED,
            HistoryEvent.PRACTICE_CHECKED,
            HistoryEvent.PRACTICE_CHECKS_ENDED,
            HistoryEvent.SETTING_CHANGED,
            HistoryEvent.SETTING_APPLIED,
            HistoryEvent.EMAIL_WORDS_CHANGED,
            HistoryEvent.SHARED_ENTRY_ADDED,
            HistoryEvent.SHARED_ENTRY_CALLED,
            HistoryEvent.SHARED_ENTRY_CONFIRMED,
            HistoryEvent.SHARED_ENTRY_NOT_LISTED,
            HistoryEvent.SHARED_ENTRY_CALL_OVERTAKEN,
            HistoryEvent.SHARED_ENTRY_CHANGE_PROPOSED,
            HistoryEvent.SHARED_ENTRY_CHANGE_SECONDED,
            HistoryEvent.SHARED_ENTRY_CHANGE_APPROVED,
            HistoryEvent.SHARED_ENTRY_CHANGE_REJECTED,
            HistoryEvent.SHARED_ENTRY_CHANGE_TAKEN_BACK,
            HistoryEvent.SHARED_ENTRY_CHANGE_TIMED_OUT,
            HistoryEvent.SHARED_ENTRY_CHANGE_CANCELLED,
            HistoryEvent.SHARED_ENTRY_CHANGE_REVERSED,
            HistoryEvent.SHARED_ENTRY_APPROVED,
            HistoryEvent.SHARED_ENTRY_MERGED,
            HistoryEvent.SHARED_ENTRY_REJECTED,
            HistoryEvent.PRACTICE_SUSPENDED,
            HistoryEvent.PRACTICE_SUSPENSION_ENDED,
            HistoryEvent.NEW_REQUESTS_STOPPED,
            HistoryEvent.NEW_REQUESTS_ALLOWED,
            HistoryEvent.PUBLIC_PAGE_SWITCHED_ON,
            HistoryEvent.PUBLIC_PAGE_SWITCHED_OFF,
            HistoryEvent.PUBLIC_PAGE_ADDRESS_ADDED,
            HistoryEvent.PUBLIC_PAGE_ADDRESS_REFUSED);
    assertThat(
            Stream.concat(
                notAboutRequests.map(Enum::name), Stream.of(RequestEvent.values()).map(Enum::name)))
        .as(
            "The events. One about a Request belongs in RequestEvent, with a sentence in en-AU.json")
        .containsExactlyInAnyOrderElementsOf(
            Stream.of(HistoryEvent.values()).map(Enum::name).toList());
  }

  @Test
  void aLongHistoryIsReadInParts() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, details, subject_id, practice_id)
        SELECT gen_random_uuid(), 'SIGNING_PACK_CHANGED', TIMESTAMPTZ '2026-12-21' + n / 9 * interval '1 s',
          'VISITOR', '{}', '%s', '%s' FROM generate_series(1, 120) n\
        """
            .formatted(id, both.one().id()));
    var page = newPage();
    var seen = new ArrayList<String>();
    var question = page(page, staff);
    JsonPath answer;
    do {
      var isFirst = seen.isEmpty();
      var part = postIn(session, path(id + (isFirst ? "/open" : "/history")), question);
      answer = ok(part);
      assertThat(part.asString().contains(PATIENT)).isEqualTo(isFirst);
      seen.addAll(answer.getList("history.id", String.class));
      question.put("before", seen.getLast());
    } while (answer.getBoolean("moreHistory"));
    assertThat(seen)
        .isEqualTo(
            helper.asAdministrator(
                "SELECT id FROM core.history WHERE subject_id = '%s' ORDER BY happened_at DESC, id DESC"
                    .formatted(id)));
    assertThat(openings()).isEqualTo(1);
  }

  /** OPEN_ONE and VIEWED_BY: once for each opening, and not at each refresh. */
  @Test
  void anOpeningIsRecordedOnce() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    var page = newPage();
    open(id, page).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    // A reload, or an answer that was lost.
    open(id, page).then().statusCode(200);
    assertThat(viewers(id)).containsExactly(nameOf(staff));

    // Another opening, another person with the same ID, and the same page with another Request.
    open(id).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    postIn(ofAdmin, path(id + "/open"), page(page, admin)).then().statusCode(200);
    viewedBy(id)
        .then()
        .body("openings.name", contains(nameOf(admin), nameOf(staff), nameOf(staff)))
        .body(
            "openings.at",
            contains("2026-12-24T01:02:00Z", "2026-12-24T01:01:00Z", "2026-12-24T01:00:00Z"))
        .body("more", equalTo(false));
    var other = addOne("Somebody else", null, "2026-12-20T01:00:00Z");
    open(other, page).then().statusCode(200);
    assertThat(viewers(other)).containsExactly(nameOf(staff));
    assertThat(openings()).isEqualTo(4);
  }

  /** Better twice than not at all. */
  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "not one", "1-1-1-1-1", "1-1-1-1-1-1"})
  void withoutAnIdThatCanBeUsedEachOneIsRecorded(String page) {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    open(id, page).then().statusCode(200);
    open(id, page).then().statusCode(200);
    assertThat(viewers(id)).hasSize(2);
  }

  @Test
  void theSamePageTwiceAtOnceIsRecordedOnce() throws Exception {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    var page = newPage();
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.person FOR UPDATE", () -> open(id, page), () -> open(id, page));
    for (var answer : answers) {
      answer.get().then().statusCode(200).body("patient", equalTo(PATIENT));
    }
    assertThat(openings()).isEqualTo(1);
  }

  /** Reading and recording are one transaction. */
  @Test
  void whenTheRecordFailsNothingIsShown() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    helper.asAdministrator(
        "ALTER TABLE transfers.request_opening ADD CONSTRAINT invented CHECK (false) NOT VALID");
    try {
      assertRefused(open(id), 500, "internal-error");
    } finally {
      helper.asAdministrator("ALTER TABLE transfers.request_opening DROP CONSTRAINT invented");
    }
    assertThat(openings()).isZero();
  }

  /** VIEWED_BY: the gate refuses Staff, and nothing that they get speaks of it. */
  @Test
  void onlyAPracticeAdminSeesWhoOpenedARequest() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    var ofStaff = open(id);
    // Only the name of the field that says whether it can be opened again has these letters.
    assertThat(ofStaff.asString().replace("\"reopening\":", ""))
        .doesNotContainIgnoringCase("view")
        .doesNotContain("opening");
    assertThat(ofStaff.jsonPath().getMap("").keySet())
        .isEqualTo(
            ok(postIn(ofAdmin, path(id + "/open"), page(newPage(), admin))).getMap("").keySet());
    assertRefused(getIn(session, path(id + "/viewed-by")), 403, "not-allowed");
    assertThat(viewers(id)).hasSize(2);
    // Looking at it is no opening.
    assertThat(viewers(id)).hasSize(2);
  }

  @Test
  void manyOpeningsAreReadInParts() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    fillOpenings(id, 120, "TIMESTAMPTZ '2026-12-21' + n / 9 * interval '1 s'");
    var seen = new ArrayList<String>();
    var before = "";
    JsonPath answer;
    do {
      answer = ok(getIn(ofAdmin, path(id + "/viewed-by" + before)));
      seen.addAll(answer.getList("openings.id", String.class));
      before = "?before=" + seen.getLast();
    } while (answer.getBoolean("more"));
    assertThat(seen)
        .isEqualTo(
            helper.asAdministrator(
                "SELECT id FROM transfers.request_opening ORDER BY opened_at DESC, id DESC"));
  }

  private void fillOpenings(String request, int count, String at) {
    helper.asAdministrator(
        """
        INSERT INTO transfers.request_opening (id, request_id, opened_by, page_id, opened_at, practice_id)
        SELECT gen_random_uuid(), '%s', '%s', gen_random_uuid(), %s, '%s'
        FROM generate_series(1, %d) n\
        """
            .formatted(request, staff.id(), at, both.one().id(), count));
  }

  /** REMOVED_PERSON: in the History and in "Viewed by". */
  @Test
  void whoLeftThePracticeIsStillNamed() {
    var id =
        prepared(both.one().directoryEntry().toString()).jsonPath().getString("requests[0].id");
    open(id).then().statusCode(200);
    var name = nameOf(staff);
    deleteIn(
            ofAdmin,
            "/api/staff/practices/%s/team/people/%s".formatted(both.one().id(), staff.id()))
        .then()
        .statusCode(204);
    ok(postIn(ofAdmin, path(id + "/open"), page(newPage(), admin)))
        .getList("history.name", String.class)
        .forEach(one -> assertThat(one).isEqualTo(name));
    assertThat(viewers(id)).containsExactlyInAnyOrder(nameOf(admin), name);
  }

  /** One person can't fill the table, and keeps nobody else from their work. */
  @Test
  void tooManyOpeningsInOneDayAreRefused() throws Exception {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('request-opening.per-day', 200)");
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    // The first of them was 23 hours ago.
    fillOpenings(id, 199, "TIMESTAMPTZ '2026-12-23T02:00:00Z' + (n - 1) * interval '1 s'");
    var page = newPage();
    var last =
        helper.whileLocked(
            "SELECT 1 FROM core.person FOR UPDATE", () -> open(id, page), () -> open(id));
    last.getFirst().get().then().statusCode(200);
    assertRefused(last.getLast().get(), 429, "opening-limit");
    open(id).then().body("nextAt", equalTo("2026-12-24T02:00:00Z"));
    assertThat(openings()).isEqualTo(200);

    // The page that is open already goes on, and so does everybody else.
    open(id, page).then().statusCode(200);
    postIn(ofAdmin, path(id + "/open"), page(newPage(), admin)).then().statusCode(200);
    clock.forward(Duration.ofHours(1));
    open(id).then().statusCode(200);
  }

  /** OTHER_PRACTICE, in the address of the own practice. */
  @Test
  void whatBelongsToAnotherPracticeIsNotFoundAndNotRecorded() {
    add(both.other(), 1, "NULL", "TIMESTAMPTZ '2026-12-20T01:00:00Z'");
    var theirs = ids("practice_id = '%s'".formatted(both.other().id())).getFirst();
    var missing = open(newPage());
    assertRefused(missing, 404, "not-found");
    assertThat(open(theirs).asString()).isEqualTo(missing.asString());
    assertRefused(viewedBy(theirs), 404, "not-found");
    assertThat(viewedBy(newPage()).asString()).isEqualTo(viewedBy(theirs).asString());
    assertThat(openings()).isZero();

    // Theirs as the place to go on from says nothing about it.
    var own = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    fillOpenings(own, 1, "now()");
    var otherSession = practices.sessionOf(both.other(), ADMIN, null);
    var otherAdmin = practices.person(both.other(), ADMIN);
    var otherPath = "/api/staff/practices/%s/requests/%s".formatted(both.other().id(), theirs);
    postIn(otherSession, otherPath + "/open", page(newPage(), otherAdmin)).then().statusCode(200);
    var theirOpening =
        ok(getIn(otherSession, otherPath + "/viewed-by")).getString("openings[0].id");
    var otherOne = addOne("Another one", null, "2026-12-20T01:00:00Z");
    fillOpenings(otherOne, 1, "now()");
    var ownOther =
        helper
            .asAdministrator(
                "SELECT id FROM transfers.request_opening WHERE request_id = '%s'"
                    .formatted(otherOne))
            .getFirst();
    assertTheSameRefusal(
        List.of(theirOpening, ownOther, newPage()),
        before -> getIn(ofAdmin, path(own + "/viewed-by?before=" + before)));

    // And the same for the History.
    var entries = new ArrayList<String>();
    for (var one : Map.of(theirs, both.other(), otherOne, both.one()).entrySet()) {
      entries.addAll(
          helper.asAdministrator(
              """
              INSERT INTO core.history (id, type, happened_at, actor_kind, details, subject_id,
                practice_id) VALUES (gen_random_uuid(), 'SIGNING_PACK_CHANGED', '2026-12-21',
                'VISITOR', '{}', '%s', '%s') RETURNING id\
              """
                  .formatted(one.getKey(), one.getValue().id())));
    }
    entries.add(newPage());
    var recorded = openings();
    assertTheSameRefusal(
        entries,
        before -> {
          var question = page(newPage(), staff);
          question.put("before", before);
          return postIn(session, path(own + "/history"), question);
        });
    assertThat(openings()).isEqualTo(recorded);
  }

  private static void assertTheSameRefusal(List<String> places, Function<String, Response> asks) {
    var answers = places.stream().map(asks).toList();
    for (var answer : answers) {
      assertRefused(answer, 400, "bad-request");
      assertThat(answer.asString()).isEqualTo(answers.getFirst().asString());
    }
  }

  /** The page is gone after the longest session at the latest. */
  @Test
  void aPageIdCountsOnlyAsLongAsTheLongestSession() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    var page = newPage();
    open(id, page).then().statusCode(200);
    clock.forward(Duration.ofHours(12).minusSeconds(1));
    signInAgain();
    open(id, page).then().statusCode(200);
    assertThat(openings()).isEqualTo(1);
    clock.forward(Duration.ofSeconds(1));
    open(id, page).then().statusCode(200);
    open(id, page).then().statusCode(200);
    assertThat(openings()).isEqualTo(2);
  }

  /** Nobody waits for somebody who changes the practice, nor for the own other tab without need. */
  @Test
  void anOpeningWaitsOnlyForTheSamePerson() throws Exception {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    var page = newPage();
    helper.whileHeld(
        "SELECT 1 FROM core.practice FOR NO KEY UPDATE",
        () -> open(id, page).then().statusCode(200));
    helper.whileHeld(
        "SELECT 1 FROM core.person FOR NO KEY UPDATE",
        () -> {
          open(id, page).then().statusCode(200);
          viewedBy(id).then().statusCode(200);
          list("OPEN", null).then().statusCode(200);
        });
    assertThat(openings()).isEqualTo(1);
  }

  /** LimitedTime: nothing is shown and nothing recorded, and the same works later. */
  @Test
  void whoWaitsTooLongIsAskedToTryAgain() throws Exception {
    var pack = prepared(both.one().directoryEntry().toString()).jsonPath();
    var id = pack.getString("requests[0].id");
    var code = "temporarily-unavailable";
    helper.whileHeld(
        "SELECT 1 FROM core.practice FOR UPDATE", () -> assertRefused(open(id), 503, code));
    helper.whileHeld(
        "SELECT 1 FROM core.person FOR UPDATE",
        () ->
            assertRefused(
                postIn(
                    session,
                    "/api/staff/practices/%s/signing-packs/%s/open"
                        .formatted(both.one().id(), pack.getString("id")),
                    page(newPage(), staff)),
                503,
                code));
    helper.whileHeld(
        "LOCK TABLE transfers.request", () -> assertRefused(list("OPEN", null), 503, code));
    helper.whileHeld(
        "LOCK TABLE transfers.request_opening", () -> assertRefused(viewedBy(id), 503, code));
    assertThat(openings()).isZero();
    open(id).then().statusCode(200);
    assertThat(openings()).isEqualTo(1);
  }

  /** The clean-up of a later story can remove it while somebody opens it. */
  @Test
  void whatIsRemovedWhileSomebodyWaitsIsNotFound() throws Exception {
    var pack = prepared(both.one().directoryEntry().toString()).jsonPath();
    var id = pack.getString("requests[0].id");
    var remove = "DELETE FROM transfers.request WHERE id = '%s'";
    assertRefused(helper.whileItChanges(remove.formatted(id), () -> open(id)), 404, "not-found");
    var second = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    var packOfSecond =
        helper
            .asAdministrator(
                "SELECT pack_id FROM transfers.request WHERE id = '%s'".formatted(second))
            .getFirst();
    assertRefused(
        helper.whileItChanges(
            remove.formatted(second),
            () ->
                postIn(
                    session,
                    "/api/staff/practices/%s/signing-packs/%s/open"
                        .formatted(both.one().id(), packOfSecond),
                    page(newPage(), staff))),
        404,
        "not-found");
    var third = addOne("The third", null, "2026-12-20T01:00:00Z");
    assertRefused(
        helper.whileItChanges(remove.formatted(third), () -> viewedBy(third)), 404, "not-found");
    assertThat(openings()).isZero();
  }

  /** "Oldest" is by when it was prepared, and the days are since the status. */
  @Test
  void theOldestIsWhatWasPreparedFirstWhateverItsStatusIs() {
    var old = addOne("Prepared long ago", null, "2026-11-01T01:00:00Z");
    addOne("Newer", null, "2026-12-01T01:00:00Z");
    change(old, Status.READY_TO_SEND, null);
    list("OPEN", null)
        .then()
        .body("requests.patient", contains("Prepared long ago", "Newer"))
        .body("requests.days", contains(0, 23));
  }

  /** What was done to the others before isn't about it. */
  @Test
  void theHistoryOfARequestThatWasAddedLaterBeginsWithItself() {
    var first = both.one().directoryEntry().toString();
    var second = both.other().directoryEntry().toString();
    var pack = prepared(first).jsonPath();
    var early = pack.getString("requests[0].id");
    clock.forward(Duration.ofMinutes(5));
    changed(pack, 1, remember("mia.second@patient.example"), first);
    clock.forward(Duration.ofMinutes(5));
    var added = changed(pack, 2, remember("mia.second@patient.example"), first, second);
    var late = added.getString("requests.find { it.oldPractice.id == '%s' }.id".formatted(second));
    clock.forward(Duration.ofMinutes(5));
    changed(pack, 3, remember("mia.third@patient.example"), first, second);

    var history = ok(open(late));
    assertThat(history.getList("history.at", String.class))
        .containsExactly("2026-12-24T01:15:00Z", "2026-12-24T01:10:00Z", "2026-12-24T01:10:00Z");
    assertThat(history.getList("history.changed.flatten()", String.class))
        .containsExactlyInAnyOrder("EMAIL", "OLD_PRACTICES");
    assertThat(ok(open(early)).getList("history.event")).hasSize(5);
    // And the entry before is no place in it either.
    var ofFirst = ok(open(early)).getList("history.id", String.class);
    var question = page(newPage(), staff);
    question.put("before", ofFirst.getLast());
    assertRefused(postIn(session, path(late + "/history"), question), 400, "bad-request");
  }

  private JsonPath changed(JsonPath pack, int version, String email, String... oldPractices) {
    return ok(
        postIn(
            session,
            "/api/staff/practices/%s/signing-packs/%s"
                .formatted(both.one().id(), pack.getString("id")),
            Map.of(
                "version",
                version,
                "typedBy",
                staff.email(),
                "page",
                newPage(),
                "details",
                details(email),
                "oldPractices",
                List.of(oldPractices),
                "shown",
                List.of())));
  }

  /** Somebody of the practice whose name is missing isn't somebody from outside. */
  @Test
  void aPersonWithoutANameStillBelongsToThePractice() {
    var id =
        prepared(both.one().directoryEntry().toString()).jsonPath().getString("requests[0].id");
    helper.asAdministrator(
        "UPDATE core.person SET name = NULL WHERE id = '%s'".formatted(staff.id()));
    var opened = ok(open(id));
    assertThat(opened.getList("history.actor", String.class)).containsOnly("PERSON");
    assertThat(opened.getList("history.name")).containsOnlyNulls();
    viewedBy(id).then().body("openings.name", contains(nullValue()));
  }

  /**
   * The release after this one runs beside it for a moment, with a status, reason or actor more.
   */
  @Test
  void aStatusAReasonAndAnActorOfALaterReleaseBreakNothing() {
    var pack = prepared(both.one().directoryEntry().toString()).jsonPath();
    var id = pack.getString("requests[0].id");
    var closed = addOne("Closed", null, "2026-12-20T01:00:00Z");
    var form = "/api/staff/practices/%s/signing-packs/%s/open";
    withoutChecks(
        List.of("transfers.request", "core.history"),
        () -> {
          helper.asAdministrator("ALTER TABLE transfers.request DISABLE TRIGGER USER");
          helper.asAdministrator(
              "UPDATE transfers.request SET status = 'INVENTED' WHERE id = '%s'".formatted(id));
          helper.asAdministrator(
              """
              UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'INVENTED'
              WHERE id = '%s'\
              """
                  .formatted(closed));
          helper.asAdministrator(
              "UPDATE core.history SET actor_kind = 'INVENTED', actor_id = NULL");
          list("OPEN", null).then().statusCode(200).body("requests.status", contains(nullValue()));
          list("FINISHED", null)
              .then()
              .statusCode(200)
              .body("requests.status", contains("CLOSED"))
              .body("requests.closedReason", contains(nullValue()));
          var opened = open(id);
          opened.then().statusCode(200).body("status", nullValue());
          assertThat(opened.jsonPath().getList("history.actor")).isNotEmpty().containsOnlyNulls();
          assertThat(opened.asString()).doesNotContain("INVENTED");
          open(closed).then().statusCode(200).body("closedReason", nullValue());
          postIn(
                  session,
                  form.formatted(both.one().id(), pack.getString("id")),
                  page(newPage(), staff))
              .then()
              .statusCode(200)
              .body("requests[0].status", nullValue());
        });
  }

  /** As the migration of a later release would do it. Afterwards everything is as before. */
  private void withoutChecks(List<String> tables, Runnable work) {
    var dropped = new ArrayList<String>();
    for (var table : tables) {
      for (var name :
          helper.asAdministrator(
              "SELECT conname FROM pg_constraint WHERE contype = 'c' AND conrelid = '%s'::regclass"
                  .formatted(table))) {
        dropped.add(
            "ALTER TABLE %s ADD CONSTRAINT %s %s"
                .formatted(
                    table,
                    name,
                    helper
                        .asAdministrator(
                            """
                            SELECT pg_get_constraintdef(oid) FROM pg_constraint
                            WHERE conname = '%s' AND conrelid = '%s'::regclass\
                            """
                                .formatted(name, table))
                        .getFirst()));
        helper.asAdministrator("ALTER TABLE %s DROP CONSTRAINT %s".formatted(table, name));
      }
    }
    try {
      work.run();
    } finally {
      helper.asAdministrator(
          "TRUNCATE core.history, transfers.request_opening, transfers.request_answer,"
              + " transfers.delivery, transfers.receipt, transfers.file_confirmation,"
              + " transfers.request_note, transfers.request_note_deletion,"
              + " transfers.call_again, transfers.patient_call,"
              + " transfers.files_asked, transfers.files_blocked, transfers.blocked_file,"
              + " transfers.paper_signer_check, transfers.paper_form, transfers.paper_print,"
              + " transfers.request_sending, transfers.request_reminder, transfers.request");
      helper.asAdministrator("ALTER TABLE transfers.request ENABLE TRIGGER USER");
      dropped.forEach(helper::asAdministrator);
    }
  }

  /** OTHER_PRACTICE: until there is a support view, the Super Admin learns nothing. */
  @Test
  void forTheSuperAdminThereAreNoRequests() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    var superAdmin = helper.signedIn(helper.account());
    assertRefused(postIn(superAdmin, path("list"), Map.of("list", "OPEN")), 404, "not-found");
    for (var request : List.of(id, newPage())) {
      assertRefused(
          postIn(
              superAdmin,
              path(request + "/open"),
              Map.of("page", newPage(), "openedBy", SignInHelper.EMAIL)),
          404,
          "not-found");
      assertRefused(getIn(superAdmin, path(request + "/viewed-by")), 404, "not-found");
    }
    assertThat(openings()).isZero();
  }

  /** An old page can belong to somebody who has gone, while a colleague signed in since. */
  @Test
  void nobodyIsRecordedForWhatSomebodyElseOpened() {
    var id = addOne(PATIENT, null, "2026-12-20T01:00:00Z");
    assertRefused(postIn(session, path(id + "/open"), page(newPage(), admin)), 404, "not-found");
    assertRefused(
        postIn(session, path(id + "/open"), Map.of("page", newPage())), 400, "bad-request");
    assertThat(openings()).isZero();
  }

  /** CHANGE_HISTORY (Q-17). That no SQL of the application can do it either is in RightsTest. */
  @Test
  void nobodyCanChangeAnEntryOfTheHistory() {
    var id =
        prepared(both.one().directoryEntry().toString()).jsonPath().getString("requests[0].id");
    var entry = ok(open(id)).getString("history[0].id");
    var before = helper.asAdministrator("SELECT t::text FROM core.history t ORDER BY id");
    var superAdmin = helper.signedIn(helper.account());
    helper.asAdministrator("DELETE FROM core.history WHERE practice_id IS NULL");
    for (var token : List.of(session, ofAdmin, superAdmin)) {
      for (var method : List.of("PUT", "PATCH", "DELETE", "POST")) {
        for (var place : List.of(id, id + "/history", id + "/history/" + entry)) {
          // The earlier part of the History is asked for with a POST, and this one says nothing.
          assertThat(
                  on(STAFF_HOST)
                      .header("Origin", "http://" + STAFF_HOST)
                      .header("Cookie", SignInHelper.COOKIE + "=" + token)
                      .contentType("application/json")
                      .body("{}")
                      .request(method, path(place))
                      .statusCode())
              .as("%s %s", method, place)
              .isIn(400, 404, 405);
        }
      }
    }
    assertThat(helper.asAdministrator("SELECT t::text FROM core.history t ORDER BY id"))
        .isEqualTo(before);
  }

  /** For the clean-up of Stories 2.8 and 6.16. The History has rules of its own. */
  @Test
  void theOpeningsGoWithTheirRequest() {
    var id =
        prepared(both.one().directoryEntry().toString()).jsonPath().getString("requests[0].id");
    var stays = addOne("Stays", null, "2026-12-20T01:00:00Z");
    open(id).then().statusCode(200);
    open(stays).then().statusCode(200);
    helper.asAdministrator("DELETE FROM transfers.request WHERE id = '%s'".formatted(id));
    assertThat(helper.asAdministrator("SELECT request_id FROM transfers.request_opening"))
        .isEqualTo(Collections.singletonList(stays));
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.history WHERE subject_id = '%s'".formatted(id)))
        .containsExactly("1");
  }
}
