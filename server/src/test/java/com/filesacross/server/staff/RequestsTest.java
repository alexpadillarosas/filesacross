package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.Grants;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.server.testing.OwnFolder;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.DraftEnd;
import com.filesacross.transfers.requests.EndNotices;
import com.filesacross.transfers.requests.FileNotices;
import com.filesacross.transfers.requests.NewerRequestException;
import com.filesacross.transfers.requests.PaperScans;
import com.filesacross.transfers.requests.PatientMessages;
import com.filesacross.transfers.requests.References;
import com.filesacross.transfers.requests.ReminderPlans;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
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

/** Preparing what a Patient signs once, and changing it until then (Story 2.2). */
@ServerTest
class RequestsTest {

  private static final String STAFF = "STAFF";
  private static final String NAME = remember("Zoë Invented-Example");
  private static final String PREVIOUS_NAME = remember("Zoë Formerly-Invented");
  private static final String EMAIL = remember("zoe.invented@patient.example");
  private static final String PHONE = remember("0491570006");
  private static final String BORN = remember("1961-04-23");
  private static final String APPOINTMENT_TYPED = "3/2/2027";
  private static final String APPOINTMENT = remember("2027-02-03");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject History history;
  @Inject RequestLifecycle lifecycle;
  @Inject Grants grants;
  @Inject UploadLinks links;
  @Inject AccessCodes codes;
  @Inject Outbox outbox;
  @Inject EndNotices notices;
  @Inject FileNotices fileNotices;
  @Inject OutsideLog outside;
  @Inject DraftEnd drafts;
  @Inject PaperScans scans;
  @Inject ReminderPlans plans;
  @Inject PatientMessages messages;

  private Both both;
  private Person staff;
  private String session;

  /** The ID of the page on which everything happens. */
  private String page;

  private String harbour;
  private String hill;
  private String valley;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    staff = practices.person(both.one(), STAFF);
    session = practices.sessionOf(staff);
    page = UUID.randomUUID().toString();
    harbour = entry("Harbour Medical", "0255501234");
    hill = entry("Invented Hill Clinic", "0370109876");
    valley = entry("Valley Rooms", "0755502222");
    helper.asAdministrator(
        "TRUNCATE core.history, transfers.request_opening, transfers.request_answer,"
            + " transfers.delivery, transfers.receipt, transfers.file_confirmation,"
            + " transfers.request_note, transfers.request_note_deletion,"
            + " transfers.call_again, transfers.patient_call,"
            + " transfers.files_asked, transfers.files_blocked, transfers.blocked_file, transfers.request,"
            + " transfers.typed_recipient,"
            + " transfers.request_sending, transfers.request_reminder, transfers.signed_form,"
            + " transfers.signing_pack, transfers.signer, transfers.signer_check,"
            + " transfers.paper_signer_check, transfers.paper_form, transfers.paper_print,"
            + " transfers.form_email,"
            + " transfers.patient_check, transfers.signed_recipient");
    practices.confirmAddress(both.one(), UUID.fromString(harbour));
    practices.confirmAddress(both.one(), UUID.fromString(hill));
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String entry(String name, String phone) {
    return helper
        .asAdministrator(
            """
            INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
              needs_approval)
            VALUES (gen_random_uuid(), '%s', 'Nowra', 'NSW', '%s', 'https://listing.example/a', false)
            RETURNING id\
            """
                .formatted(name, phone))
        .getFirst();
  }

  private String path(String what) {
    return "/api/staff/practices/%s/signing-packs%s".formatted(both.one().id(), what);
  }

  /** Everything that must be there, and nothing else. */
  private static Map<String, Object> patient() {
    return new HashMap<>(
        Map.of(
            "name", NAME, "dateOfBirth", "23/4/1961", "email", EMAIL, "someoneElseSigns", false));
  }

  private static Map<String, Object> patientWith(String field, Object value) {
    var patient = patient();
    patient.put(field, value);
    return patient;
  }

  private Map<String, Object> form(Map<String, Object> details, String... oldPractices) {
    return new HashMap<>(
        Map.of(
            "form",
            UUID.randomUUID(),
            "typedBy",
            staff.email(),
            "details",
            details,
            "oldPractices",
            List.of(oldPractices),
            "shown",
            List.of()));
  }

  private Response prepare(Map<String, Object> form) {
    return postIn(session, path(""), form);
  }

  private Response prepared(Map<String, Object> details, String... oldPractices) {
    var answer = prepare(form(details, oldPractices));
    answer.then().statusCode(200);
    return answer;
  }

  private static String idOf(Response pack) {
    return pack.jsonPath().getString("id");
  }

  private Response find(String pack) {
    return find(pack, page);
  }

  private Response find(String pack, String page) {
    return postIn(
        session, path("/%s/open".formatted(pack)), Map.of("page", page, "openedBy", staff.email()));
  }

  /** The people who opened it, once for each Request of the pack. */
  private int openings() {
    return Integer.parseInt(
        helper.asAdministrator("SELECT count(*) FROM transfers.request_opening").getFirst());
  }

  private Response change(
      String pack, int version, Map<String, Object> details, String... oldPractices) {
    var form = form(details, oldPractices);
    form.remove("form");
    form.put("version", version);
    form.put("page", page);
    return postIn(session, path("/" + pack), form);
  }

  private Response changeAppointment(String pack, int version, String date) {
    var body =
        new HashMap<String, Object>(
            Map.of("version", version, "typedBy", staff.email(), "page", page));
    if (date != null) {
      body.put("appointment", date);
    }
    return postIn(session, path("/" + pack + "/appointment"), body);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private static void assertWrong(Response answer, String... wrong) {
    assertRefused(answer, 422, "request-wrong");
    assertThat(answer.jsonPath().getList("wrong", String.class)).containsExactly(wrong);
  }

  /** Both tables as text, with what every change leaves behind. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.signing_pack t UNION ALL SELECT t::text FROM transfers.request t
        UNION ALL SELECT t::text FROM core.history t ORDER BY 1\
        """);
  }

  private List<String> statuses(String pack) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', name, status, closed_reason)
        FROM transfers.request r JOIN transfers.directory_entry e ON e.id = entry_id
        WHERE pack_id = '%s' ORDER BY 1\
        """
            .formatted(pack));
  }

  private List<String> entries(String type) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', actor_id, subject_id, details) FROM core.history
        WHERE type = '%s' ORDER BY happened_at, ctid\
        """
            .formatted(type));
  }

  private void move(String pack, Status... to) {
    var scope = PracticeScope.of(both.one().id());
    for (var request :
        helper.asAdministrator(
            "SELECT id FROM transfers.request WHERE status <> 'CLOSED' AND pack_id = '%s'"
                .formatted(pack))) {
      for (var status : to) {
        transactions.run(
            scope,
            connection -> {
              lifecycle.change(
                  connection, Actor.person(staff.id()), UUID.fromString(request), status, null);
              return null;
            });
      }
    }
  }

  private static String requestOf(Response pack, int place) {
    return pack.jsonPath().getString("requests[%d].id".formatted(place));
  }

  private void moveOne(String request, Status to, ClosedReason reason) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection, Actor.person(staff.id()), UUID.fromString(request), to, reason);
          return null;
        });
  }

  private String signedAt(String pack) {
    return helper
        .asAdministrator(
            "SELECT coalesce(signed_at::text, 'never') FROM transfers.signing_pack WHERE id = '%s'"
                .formatted(pack))
        .getFirst();
  }

  /** PREPARE, PREVIOUS_NAME, APPOINTMENT */
  @Test
  void preparesOnePackWithOneRequestForEachOldPractice() {
    var details = patient();
    details.put("name", "  Zoë   Invented-Example ");
    details.put("previousName", PREVIOUS_NAME);
    details.put("phone", "+61 491 570 006");
    details.put("email", " Zoe.Invented@Patient.example ");
    details.put("someoneElseSigns", true);
    details.put("appointment", "3 2 2027");

    var answer = prepared(details, valley, harbour, hill);
    answer
        .then()
        .body("version", equalTo(1))
        .body("state", equalTo("WAITING_FOR_SIGNATURE"))
        .body("name", equalTo(NAME))
        .body("dateOfBirth", equalTo(BORN))
        .body("previousName", equalTo(PREVIOUS_NAME))
        .body("email", equalTo(EMAIL))
        .body("phone", equalTo(PHONE))
        .body("someoneElseSigns", equalTo(true))
        .body("appointment", equalTo(APPOINTMENT))
        .body("requests.oldPractice.id", contains(harbour, hill, valley))
        .body("requests.status", contains(waiting(), waiting(), waiting()));
    var references = answer.jsonPath().getList("requests.reference", String.class);
    assertThat(new HashSet<>(references)).hasSize(3);
    assertThat(references)
        .allMatch(one -> one.matches("[2-9CDFGHJKMNPQRTVWXY]{3}-[2-9CDFGHJKMNPQRTVWXY]{3}"));
    assertThat(find(idOf(answer)).asString()).isEqualTo(answer.asString());

    assertThat(helper.asAdministrator("SELECT practice_id FROM transfers.signing_pack"))
        .containsExactly(both.one().id().toString());
    assertThat(entries("SIGNING_PACK_PREPARED"))
        .containsExactly("%s %s {}".formatted(staff.id(), idOf(answer)));
    assertThat(entries("REQUEST_STATUS_CHANGED"))
        .hasSize(3)
        .allMatch(entry ->
            entry.contains("\"OLD\": null, \"NEW\": \"WAITING_FOR_SIGNATURE\"")
                || entry.contains("\"NEW\": \"WAITING_FOR_SIGNATURE\", \"OLD\": null"));
  }

  private static String waiting() {
    return Status.WAITING_FOR_SIGNATURE.name();
  }

  /** What isn't given is left out of the answer. */
  @ParameterizedTest
  @ValueSource(strings = {"email", "phone"})
  void oneWayToReachThePatientIsEnough(String way) {
    var details = patient();
    details.remove("email");
    details.put(way, way.equals("email") ? EMAIL : PHONE);
    // Only a sign says that there is none.
    details.put("previousName", "-");
    var pack = prepared(details, harbour).jsonPath();
    assertThat(pack.getString(way.equals("email") ? "phone" : "email")).isNull();
    assertThat(pack.getString("previousName")).isNull();
    assertThat(pack.getString("appointment")).isNull();
  }

  /** WRONG: everything together, in the order of the page. */
  @Test
  void everythingWrongIsSaidTogether() {
    assertWrong(
        prepare(form(Map.of("someoneElseSigns", false))),
        "NAME_MISSING",
        "DATE_OF_BIRTH_MISSING",
        "CONTACT_MISSING",
        "OLD_PRACTICE_MISSING");
    var details = patient();
    details.put("name", "x".repeat(201));
    details.put("dateOfBirth", "31/2/1961");
    details.put("previousName", "y".repeat(201));
    details.put("email", "not one");
    details.put("phone", "12");
    details.put("appointment", "soon");
    assertWrong(
        prepare(form(details, harbour, hill, harbour)),
        "NAME_TOO_LONG",
        "DATE_OF_BIRTH_WRONG",
        "PREVIOUS_NAME_TOO_LONG",
        "EMAIL_WRONG",
        "PHONE_WRONG",
        "OLD_PRACTICE_TWICE",
        "APPOINTMENT_WRONG");
    assertThat(everything()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "31/2/1961, DATE_OF_BIRTH_WRONG",
    "29/2/1961, DATE_OF_BIRTH_WRONG",
    "1961, DATE_OF_BIRTH_WRONG",
    "23/4/61, DATE_OF_BIRTH_WRONG",
    "4/23/1961, DATE_OF_BIRTH_WRONG",
    "1961-13-01, DATE_OF_BIRTH_WRONG",
    "1/1/1850, DATE_OF_BIRTH_WRONG",
    "' ', DATE_OF_BIRTH_MISSING",
    "25/12/2026, DATE_OF_BIRTH_IN_FUTURE",
    "1/1/3000, DATE_OF_BIRTH_IN_FUTURE"
  })
  void aDateOfBirthThatCannotBeIsWrong(String typed, String wrong) {
    assertWrong(prepare(form(patientWith("dateOfBirth", typed), harbour)), wrong);
    assertThat(everything()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "23.04.1961, 1961-04-23",
    "' 23-4-1961 ', 1961-04-23",
    "1961-04-23, 1961-04-23",
    "29/2/2024, 2024-02-29",
    "24/12/2026, 2026-12-24"
  })
  void aDateIsReadInTheUsualWays(String typed, String date) {
    prepared(patientWith("dateOfBirth", typed), harbour).then().body("dateOfBirth", equalTo(date));
  }

  /** A baby can be born today, which begins earlier in the east. */
  @Test
  void todayIsTheDayInThePractice() {
    clock.stopAt(Instant.parse("2026-12-24T13:30:00Z"));
    session = practices.sessionOf(staff);
    var today = form(patientWith("dateOfBirth", "25/12/2026"), harbour);
    setTimeZone("Australia/Perth");
    assertWrong(prepare(today), "DATE_OF_BIRTH_IN_FUTURE");
    setTimeZone("Australia/Sydney");
    prepare(today).then().statusCode(200);
  }

  /** Sydney is a day ahead of UTC then. */
  @Test
  void withoutATimeZoneTodayIsTheDayInSydney() {
    clock.stopAt(Instant.parse("2026-12-24T13:30:00Z"));
    session = practices.sessionOf(staff);
    helper.asAdministrator("UPDATE core.practice SET time_zone = NULL");
    assertWrong(
        prepare(form(patientWith("dateOfBirth", "26/12/2026"), harbour)),
        "DATE_OF_BIRTH_IN_FUTURE");
    prepared(patientWith("dateOfBirth", "25/12/2026"), harbour);
  }

  private void setTimeZone(String zone) {
    helper.asAdministrator("UPDATE core.practice SET time_zone = '%s'".formatted(zone));
  }

  /** The Super Admin can change how many. */
  @Test
  void aFormNamesOnlySoManyOldPractices() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('form.recipients', '2')");
    var answer = prepare(form(patient(), harbour, hill, valley));
    assertWrong(answer, "TOO_MANY_OLD_PRACTICES");
    answer.then().body("most", equalTo(2));
    var pack = idOf(prepared(patient(), harbour, hill));

    // A lower number later keeps nobody from correcting the rest.
    helper.asAdministrator("UPDATE core.setting SET value = '1'");
    change(pack, 1, patientWith("phone", PHONE), harbour, hill).then().statusCode(200);
    assertWrong(change(pack, 2, patient(), harbour, hill, valley), "TOO_MANY_OLD_PRACTICES");
  }

  @Test
  void withoutASettingItIsTen() {
    var many = new ArrayList<String>();
    for (var number = 0; number < 11; number++) {
      many.add(entry("Invented Rooms " + number, "02555090%02d".formatted(number)));
    }
    var answer = prepare(form(patient(), many.toArray(String[]::new)));
    assertWrong(answer, "TOO_MANY_OLD_PRACTICES");
    answer.then().body("most", equalTo(10));
    many.removeLast();
    prepared(patient(), many.toArray(String[]::new)).then().body("requests.size()", equalTo(10));
  }

  @Test
  void anOldPracticeThatIsNotInTheDirectoryIsRefused() {
    assertRefused(
        prepare(form(patient(), harbour, UUID.randomUUID().toString())), 400, "bad-request");
    assertThat(everything()).isEmpty();
  }

  /** A body that no page sends. */
  @ParameterizedTest
  @ValueSource(strings = {"form", "typedBy", "details", "oldPractices", "shown"})
  void aBodyWithoutAFieldIsRefused(String field) {
    var form = form(patient(), harbour);
    form.remove(field);
    assertRefused(prepare(form), 400, "bad-request");
    form = form(patient(), harbour);
    form.put("oldPractices", Collections.nCopies(101, harbour));
    assertRefused(prepare(form), 400, "bad-request");
    assertThat(everything()).isEmpty();
  }

  /** SENT_TWICE */
  @Test
  void theSameFormSentAgainPreparesNothingTwice() {
    var form = form(patient(), harbour, hill);
    var first = prepare(form);
    var before = everything();
    var again = prepare(form);
    again.then().statusCode(200);
    assertThat(again.asString()).isEqualTo(first.asString());
    assertThat(everything()).isEqualTo(before);

    form.put("details", patientWith("phone", PHONE));
    var used = prepare(form);
    assertRefused(used, 409, "form-used");
    used.then()
        .body("requests.pack", contains(idOf(first), idOf(first)))
        .body(
            "requests.reference",
            contains(first.jsonPath().getList("requests.reference").toArray()));
    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void theSameFormSentTwiceAtOncePreparesOnePack() throws Exception {
    var form = form(patient(), harbour);
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE", () -> prepare(form), () -> prepare(form));
    var first = answers.get(0).get();
    var second = answers.get(1).get();
    first.then().statusCode(200);
    assertThat(second.asString()).isEqualTo(first.asString());
    assertThat(entries("SIGNING_PACK_PREPARED")).hasSize(1);
  }

  /** The form ID of another practice says nothing about it. */
  @Test
  void aFormIdOfAnotherPracticeIsFree() {
    var other = practices.person(both.other(), STAFF);
    var form = form(patient(), harbour);
    prepare(form).then().statusCode(200);
    form.put("typedBy", other.email());
    postIn(
            practices.sessionOf(other),
            "/api/staff/practices/%s/signing-packs".formatted(both.other().id()),
            form)
        .then()
        .statusCode(200);
  }

  /** SAME_AGAIN: the name in any usual spelling. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "Zoë Invented-Example",
        "ZOE  INVENTED EXAMPLE",
        "zoe invented-example",
        "Zoe\u0308 Invented\u2011Example"
      })
  void anOpenRequestForTheSamePatientIsShownFirst(String name) {
    var first = prepared(patient(), harbour, hill);
    var before = everything();
    var form = form(patientWith("name", remember(name)), harbour, valley);
    var answer = prepare(form);
    assertRefused(answer, 409, "request-exists");
    answer
        .then()
        .body("requests.pack", contains(idOf(first)))
        .body("requests.reference", contains(first.jsonPath().getString("requests[0].reference")))
        .body("requests.oldPractice.id", contains(harbour))
        .body("requests.preparedAt", contains("2026-12-24T01:00:00Z"));
    assertThat(answer.asString())
        .doesNotContainIgnoringCase("invented-example")
        .doesNotContain(EMAIL, BORN);
    assertThat(everything()).isEqualTo(before);

    form.put("shown", answer.jsonPath().getList("requests.id"));
    prepare(form).then().statusCode(200).body("requests.size()", equalTo(2));
  }

  @Test
  void anotherPatientOldPracticeOrAnEndedRequestIsNotTheSame() {
    var first = idOf(prepared(patient(), harbour));
    prepared(patientWith("dateOfBirth", "24/4/1961"), harbour);
    prepared(patientWith("name", remember("Zara Invented-Example")), harbour);
    prepared(patient(), hill);
    move(first, Status.COMPLETE);
    prepared(patient(), harbour);
  }

  /** Neither the one of another practice, nor one that came since the person looked. */
  @Test
  void onlyWhatThePersonHasSeenIsLeftOut() {
    var other = practices.person(both.other(), STAFF);
    var theirs = form(patient(), harbour);
    theirs.put("typedBy", other.email());
    postIn(
            practices.sessionOf(other),
            "/api/staff/practices/%s/signing-packs".formatted(both.other().id()),
            theirs)
        .then()
        .statusCode(200);

    var first = prepared(patient(), harbour).jsonPath().getString("requests[0].id");
    var form = form(patient(), harbour);
    form.put("shown", List.of(first));
    var second = prepare(form).jsonPath().getString("requests[0].id");
    form = form(patient(), harbour);
    form.put("shown", List.of(first));
    var answer = prepare(form);
    assertRefused(answer, 409, "request-exists");
    answer.then().body("requests.size()", equalTo(2)).body("requests.id", hasItem(second));
  }

  /** CHANGE_WAITING */
  @Test
  void whileItWaitsEverythingCanChange() {
    var pack = prepared(patient(), harbour, hill);
    var id = idOf(pack);
    var kept = pack.jsonPath().getString("requests[0].reference");
    var details = patientWith("name", remember("Zoë Changed-Example"));
    details.put("dateOfBirth", "24/4/1961");
    details.put("previousName", PREVIOUS_NAME);
    details.put("phone", PHONE);
    details.put("someoneElseSigns", true);
    details.remove("email");

    var answer = change(id, 1, details, harbour, valley);
    answer
        .then()
        .statusCode(200)
        .body("version", equalTo(3))
        .body("name", equalTo("Zoë Changed-Example"))
        .body("requests[0].reference", equalTo(kept));
    assertThat(find(id).asString()).isEqualTo(answer.asString());
    assertThat(statuses(id))
        .containsExactly(
            "Harbour Medical WAITING_FOR_SIGNATURE",
            "Invented Hill Clinic CLOSED CLOSED_BY_STAFF",
            "Valley Rooms WAITING_FOR_SIGNATURE");
    assertThat(entries("SIGNING_PACK_CHANGED"))
        .containsExactly(
            staff.id()
                + " "
                + id
                + " {\"CHANGED\": [\"NAME\", \"DATE_OF_BIRTH\", \"PREVIOUS_NAME\", \"EMAIL\", \"PHONE\","
                + " \"SOMEONE_ELSE_SIGNS\", \"OLD_PRACTICES\"]}");
    assertThat(entries("REQUEST_STATUS_CHANGED")).hasSize(4);

    // It can be chosen again, and gets a new Request.
    change(id, 3, details, harbour, hill, valley).then().statusCode(200);
    assertThat(statuses(id)).hasSize(4);
  }

  /** A repeated save changes nothing, whatever version it knows. */
  @Test
  void savingTheSameAgainLeavesNoTrace() {
    var id = idOf(prepared(patient(), harbour));
    change(id, 1, patientWith("phone", PHONE), harbour, hill).then().statusCode(200);
    var before = everything();
    change(id, 1, patientWith("phone", PHONE), hill, harbour).then().statusCode(200);
    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void aChangeIsCheckedLikeANewOne() {
    var id = idOf(prepared(patient(), harbour));
    var before = everything();
    var details = patientWith("dateOfBirth", "31/2/1961");
    details.remove("email");
    // REMOVE_LAST: closing is another choice.
    assertWrong(
        change(id, 1, details), "DATE_OF_BIRTH_WRONG", "CONTACT_MISSING", "OLD_PRACTICE_MISSING");
    assertRefused(change(id, 1, patient(), UUID.randomUUID().toString()), 400, "bad-request");
    assertThat(everything()).isEqualTo(before);
  }

  /** The warning also comes when a change makes it the same as another one. */
  @Test
  void aChangeIsComparedWithTheOtherPacks() {
    prepared(patient(), harbour, hill);
    var other = patientWith("dateOfBirth", "24/4/1961");
    var id = idOf(prepared(other, harbour));

    var corrected = change(id, 1, patient(), harbour);
    assertRefused(corrected, 409, "request-exists");
    corrected.then().body("requests.size()", equalTo(1));
    var form = form(patient(), harbour);
    form.put("version", 1);
    form.put("shown", corrected.jsonPath().getList("requests.id"));
    postIn(session, path("/" + id), form).then().statusCode(200);

    // Whoever went on once isn't asked again for the same Old Practice, only for a new one.
    change(id, 2, patientWith("phone", PHONE), harbour).then().statusCode(200);
    assertRefused(change(id, 3, patient(), harbour, hill), 409, "request-exists");
  }

  /** TWO_EDITORS */
  @Test
  void theSecondOfTwoEditorsIsTold() throws Exception {
    var id = idOf(prepared(patient(), harbour));
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> change(id, 1, patientWith("phone", PHONE), harbour),
            () -> change(id, 1, patientWith("previousName", PREVIOUS_NAME), harbour));
    answers.get(0).get().then().statusCode(200);
    assertRefused(answers.get(1).get(), 409, "pack-changed");
    assertRefused(changeAppointment(id, 1, APPOINTMENT), 409, "pack-changed");
    find(id)
        .then()
        .body("version", equalTo(2))
        .body("phone", equalTo(PHONE))
        .body("previousName", equalTo(null));
  }

  /** SIGNED. The appointment stands on no form, so it can still change (APPOINTMENT). */
  @Test
  void whatWasSignedCannotChange() {
    var id = idOf(prepared(patient(), harbour, hill));
    move(id, Status.READY_TO_SEND);
    practices.checkPatient(both.one(), UUID.fromString(id));
    move(id, Status.SENT);
    find(id).then().body("state", equalTo("SIGNED"));
    var before = everything();
    assertRefused(change(id, 1, patientWith("phone", PHONE), harbour, hill), 409, "pack-signed");
    assertRefused(change(id, 1, patient(), harbour), 409, "pack-signed");
    assertRefused(change(id, 7, patient(), harbour, hill, valley), 409, "pack-signed");
    assertThat(everything()).isEqualTo(before);

    changeAppointment(id, 1, "3/2/2027")
        .then()
        .statusCode(200)
        .body("appointment", equalTo(APPOINTMENT))
        .body("version", equalTo(2));
    changeAppointment(id, 2, "2027-02-04").then().statusCode(200);
    changeAppointment(id, 3, null).then().statusCode(200).body("appointment", equalTo(null));
    // The same again leaves nothing.
    changeAppointment(id, 3, " ").then().statusCode(200).body("version", equalTo(4));
    assertThat(entries("SIGNING_PACK_CHANGED"))
        .hasSize(3)
        .allMatch(entry -> entry.endsWith("{\"CHANGED\": [\"APPOINTMENT\"]}"));
    assertWrong(changeAppointment(id, 4, "30/2/2027"), "APPOINTMENT_WRONG");
  }

  /** On paper, one can be signed before the others. */
  @Test
  void onceOneIsSignedNoneCanChange() {
    var pack = prepared(patient(), harbour, hill);
    moveOne(requestOf(pack, 0), Status.READY_TO_SEND, null);
    assertRefused(
        change(idOf(pack), 1, patientWith("phone", PHONE), harbour, hill), 409, "pack-signed");
  }

  @Test
  void whenEveryRequestEndedNothingCanChange() {
    var id = idOf(prepared(patient(), harbour));
    move(id, Status.COMPLETE);
    // A Request that ended while it waited is a change of what the form says.
    find(id).then().body("state", equalTo("ENDED")).body("version", equalTo(2));
    assertRefused(change(id, 2, patientWith("phone", PHONE), harbour), 409, "pack-ended");
    assertRefused(changeAppointment(id, 2, APPOINTMENT), 409, "pack-ended");
  }

  /** SWITCHED_OFF: nothing new, but what is there goes on. */
  @Test
  void withTransfersOffNothingNewIsPrepared() {
    var id = idOf(prepared(patient(), harbour, hill));
    helper.asAdministrator("UPDATE core.practice_product SET switched_on = false");
    assertRefused(prepare(form(patient(), valley)), 403, "product-off");
    find(id).then().statusCode(200);
    change(id, 1, patientWith("phone", PHONE), harbour).then().statusCode(200);
    assertRefused(change(id, 3, patientWith("phone", PHONE), harbour, valley), 403, "product-off");
  }

  @Test
  void aSuspendedPracticeSeesAndChangesNothing() {
    var id = idOf(prepared(patient(), harbour));
    helper.asAdministrator("UPDATE core.practice SET status = 'SUSPENDED'");
    assertRefused(prepare(form(patient(), hill)), 403, "practice-suspended");
    assertRefused(find(id), 403, "practice-suspended");
    assertRefused(change(id, 1, patient(), harbour, hill), 403, "practice-suspended");
    assertRefused(changeAppointment(id, 1, APPOINTMENT), 403, "practice-suspended");
  }

  /** OTHER_PRACTICE, also through the own practice. The answers are those for nothing at all. */
  @Test
  void aPackOfAnotherPracticeIsNotFound() {
    var id = idOf(prepared(patient(), harbour));
    var before = everything();
    var other = practices.person(both.other(), STAFF);
    var theirs = practices.sessionOf(other);
    for (var practice : List.of(both.one(), both.other())) {
      for (var pack : List.of(id, UUID.randomUUID().toString())) {
        var there = "/api/staff/practices/%s/signing-packs/%s".formatted(practice.id(), pack);
        var form = form(patient(), harbour, hill);
        form.put("version", 1);
        form.put("typedBy", other.email());
        assertRefused(
            postIn(
                theirs,
                there + "/open",
                Map.of("page", UUID.randomUUID(), "openedBy", other.email())),
            404,
            "not-found");
        assertRefused(postIn(theirs, there, form), 404, "not-found");
        assertRefused(
            postIn(
                theirs,
                there + "/appointment",
                Map.of("version", 1, "typedBy", other.email(), "appointment", APPOINTMENT)),
            404,
            "not-found");
      }
    }
    assertThat(everything()).isEqualTo(before);
  }

  /** An old tab, after somebody else signed in on the same computer. */
  @Test
  void whatSomebodyElseTypedIsNotSaved() {
    var id = idOf(prepared(patient(), harbour));
    var before = everything();
    staff = practices.person(both.one(), "PRACTICE_ADMIN");
    assertRefused(prepare(form(patient(), hill)), 404, "not-found");
    assertRefused(change(id, 1, patient(), harbour, hill), 404, "not-found");
    assertRefused(changeAppointment(id, 1, APPOINTMENT), 404, "not-found");
    assertThat(everything()).isEqualTo(before);
    session = practices.sessionOf(practices.person(both.one(), STAFF));
    assertRefused(find(id), 404, "not-found");
    assertThat(openings()).isZero();
  }

  /** FR-22: the form shows the same about the Patient as the page of a Request. */
  @Test
  void openingTheFormCountsForEachOfItsRequests() {
    var pack = prepared(patient(), harbour, hill);
    var id = idOf(pack);
    assertThat(openings()).isZero();
    find(id).then().statusCode(200);
    // A reload, and what the form sends without changing anything.
    find(id).then().statusCode(200);
    change(id, 1, patient(), harbour, hill).then().statusCode(200).body("version", equalTo(1));
    changeAppointment(id, 1, null).then().statusCode(200).body("version", equalTo(1));
    var requests = pack.jsonPath().getList("requests.id", String.class);
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    var ofAdmin = practices.sessionOf(admin);
    for (var request : requests) {
      getIn(ofAdmin, viewedBy(request))
          .then()
          .statusCode(200)
          .body("openings", hasSize(1))
          .body("openings[0].at", equalTo("2026-12-24T01:00:00Z"));
    }

    // Another opening, and a real change, which is in the History.
    find(id, UUID.randomUUID().toString()).then().statusCode(200);
    assertThat(openings()).isEqualTo(4);
    page = UUID.randomUUID().toString();
    change(id, 1, patientWith("phone", PHONE), harbour, hill).then().statusCode(200);
    assertThat(openings()).isEqualTo(4);
    // A page that never opened it sees everything in this answer.
    change(id, 2, patientWith("phone", PHONE), harbour, hill).then().statusCode(200);
    assertThat(openings()).isEqualTo(6);
    page = "";
    changeAppointment(id, 2, null).then().statusCode(200);
    assertThat(openings()).isEqualTo(8);
  }

  private String viewedBy(String request) {
    return "/api/staff/practices/%s/requests/%s/viewed-by".formatted(both.one().id(), request);
  }

  /** The page of a Request has an ID of its own, but the same one isn't recorded twice. */
  @Test
  void aPageThatWasRecordedForOneRequestIsRecordedForTheOthers() {
    var pack = prepared(patient(), harbour, hill);
    var first = pack.jsonPath().getString("requests[0].id");
    postIn(
            session,
            "/api/staff/practices/%s/requests/%s/open".formatted(both.one().id(), first),
            Map.of("page", page, "openedBy", staff.email()))
        .then()
        .statusCode(200);
    find(idOf(pack)).then().statusCode(200);
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM transfers.request_opening GROUP BY request_id"))
        .containsExactly("1", "1");
  }

  /** All of its Requests, or none. */
  @Test
  void aFormWithMoreRequestsThanTheLimitAllowsIsNotShown() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('request-opening.per-day', 200)");
    var id = idOf(prepared(patient(), harbour, hill));
    helper.asAdministrator(
        """
        INSERT INTO transfers.request_opening (id, request_id, opened_by, page_id, opened_at, practice_id)
        SELECT gen_random_uuid(), (SELECT min(id::text)::uuid FROM transfers.request), '%s',
          gen_random_uuid(), TIMESTAMPTZ '2026-12-23T02:00:00Z' + (n - 1) * interval '1 s', '%s'
        FROM generate_series(1, 199) n\
        """
            .formatted(staff.id(), both.one().id()));
    var refused = find(id);
    assertRefused(refused, 429, "opening-limit");
    refused.then().body("nextAt", equalTo("2026-12-24T02:00:00Z"));
    assertThat(refused.asString()).doesNotContain(NAME, EMAIL);
    assertRefused(change(id, 1, patient(), harbour, hill), 429, "opening-limit");
    assertRefused(changeAppointment(id, 1, null), 429, "opening-limit");
    assertThat(openings()).isEqualTo(199);
    // What changes something is no opening.
    changeAppointment(id, 1, APPOINTMENT).then().statusCode(200);
    clock.forward(Duration.ofHours(1));
    find(id).then().statusCode(200);
    assertThat(openings()).isEqualTo(201);
  }

  /** A practice can start only so many in 24 hours. Changing the rest is no new one. */
  @Test
  void tooManyRequestsInOneDayAreRefused() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('new-request.per-day', '100')");
    var id = idOf(prepared(patient(), harbour));
    clock.forward(Duration.ofHours(1));
    fillUpTo(99);
    assertRefused(prepare(form(patient(), hill, valley)), 429, "request-limit");
    prepared(patient(), hill);
    var refused = prepare(form(patient(), valley));
    assertRefused(refused, 429, "request-limit");
    refused.then().body("nextAt", equalTo("2026-12-25T01:00:00Z"));
    assertRefused(change(id, 1, patient(), harbour, valley), 429, "request-limit");
    change(id, 1, patientWith("phone", PHONE), harbour).then().statusCode(200);

    clock.forward(Duration.ofHours(23));
    session = practices.sessionOf(staff);
    prepared(patient(), valley);
  }

  /** So many Requests of the practice, all closed, and all an hour after the first one. */
  private void fillUpTo(int count) {
    helper.asAdministrator(
        """
        INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth,
          patient_phone, someone_else_signs, form_id, prepared_by, prepared_at)
        SELECT gen_random_uuid(), practice_id, 'Invented ' || number, '1970-01-01', '0491570006',
          false, gen_random_uuid(), prepared_by, prepared_at + interval '1 hour'
        FROM transfers.signing_pack, generate_series(2, %d) number\
        """
            .formatted(count));
    helper.asAdministrator(
        """
        INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,
          status_since, created_at)
        SELECT gen_random_uuid(), practice_id, id, '%s',
          translate('222-2' || lpad((row_number() OVER ())::text, 2, '0'), '01', 'CD'),
          'WAITING_FOR_SIGNATURE', prepared_at, prepared_at
        FROM transfers.signing_pack WHERE patient_name LIKE 'Invented %%'\
        """
            .formatted(harbour));
  }

  /** A Reference that another practice has, too, which this one can't see. */
  @Test
  void aReferenceInUseIsNotGivenAgain() {
    prepared(patient(), harbour);
    helper.asAdministrator("UPDATE transfers.request SET reference = '222-222'");
    var tries = new ArrayDeque<>(List.of("222-222", "222-222", "333-333"));
    var repeating =
        new RequestLifecycle(
            history,
            clock,
            new References() {
              @Override
              public String next() {
                return tries.removeFirst();
              }
            },
            grants,
            links,
            codes,
            outbox,
            notices,
            fileNotices,
            outside,
            drafts,
            scans,
            plans,
            messages);
    var other = both.other();
    var pack = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO transfers.signing_pack (id, practice_id, patient_name, date_of_birth,
          patient_phone, someone_else_signs, form_id, prepared_by, prepared_at)
        VALUES ('%s', '%s', 'Invented', '1970-01-01', '0491570006', false, gen_random_uuid(), '%s',
          now())\
        """
            .formatted(pack, other.id(), other.practiceAdmin()));
    transactions.run(
        PracticeScope.of(other.id()),
        connection -> {
          repeating.start(
              connection,
              Actor.person(other.practiceAdmin()),
              pack,
              List.of(UUID.fromString(harbour)),
              Status.WAITING_FOR_SIGNATURE);
          return null;
        });
    assertThat(helper.asAdministrator("SELECT reference FROM transfers.request ORDER BY 1"))
        .containsExactly("222-222", "333-333");
    assertThat(tries).isEmpty();
  }

  /** Nothing about the Patient, and no name of an Old Practice either. */
  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {APPOINTMENT_TYPED})
  void theHistoryKnowsNothingAboutThePatient(String appointment) {
    var details = patientWith("previousName", PREVIOUS_NAME);
    details.put("phone", PHONE);
    details.put("appointment", appointment);
    var id = idOf(prepared(details, harbour, hill));
    change(id, 1, patientWith("appointment", "5/2/2027"), harbour).then().statusCode(200);
    changeAppointment(id, 3, "6/2/2027").then().statusCode(200);
    move(id, Status.READY_TO_SEND);

    // A random id can contain the digits of a year by chance.
    var all =
        String.join("\n", helper.asAdministrator("SELECT t::text FROM core.history t"))
            .replaceAll("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", "id");
    assertThat(all)
        .contains("SIGNING_PACK_CHANGED", "REQUEST_STATUS_CHANGED")
        .doesNotContainIgnoringCase(
            "Zo", "example", PHONE, BORN, "1961", "2027-02", "Harbour", "Hill");
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.email WHERE body LIKE '%Zo%'"))
        .containsExactly("0");
  }

  /** APPOINTMENT: no answer outside the staff app has such a field. */
  @Test
  void visitorsNeverGetAnAppointment() throws IOException {
    assertThat(Files.readString(OwnFolder.openApi("visitor")))
        .doesNotContainIgnoringCase("appointment")
        .doesNotContain("SigningPack");
    assertThat(Files.readString(OwnFolder.openApi("staff"))).contains("appointment");
  }

  /** Nobody checked this practice yet (FR-1). */
  @Test
  void anUncheckedPracticeCanPrepare() {
    helper.asAdministrator("DELETE FROM core.practice_check");
    prepared(patient(), harbour).then().body("requests.status", contains(waiting()));
  }

  /** The signature is a fact, whatever happens to what was signed. */
  @ParameterizedTest
  @CsvSource({"COMPLETE, ", "CLOSED, WITHDRAWN", "CLOSED, CLOSED_BY_STAFF"})
  void whatWasSignedStaysSigned(Status end, ClosedReason reason) {
    var pack = prepared(patient(), harbour, hill);
    var id = idOf(pack);
    assertThat(signedAt(id)).isEqualTo("never");
    moveOne(requestOf(pack, 0), Status.READY_TO_SEND, null);
    var signed = signedAt(id);
    assertThat(signed).isEqualTo("2026-12-24 01:00:00+00");
    clock.forward(Duration.ofMinutes(5));
    moveOne(requestOf(pack, 0), end, reason);

    // The other one still waits, on the same paper.
    var version = find(id).jsonPath().getInt("version");
    find(id).then().body("state", equalTo("SIGNED"));
    var details = patientWith("phone", PHONE);
    assertRefused(change(id, version, details, harbour, hill), 409, "pack-signed");
    assertRefused(change(id, version, patient(), hill, valley), 409, "pack-signed");
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.of(both.one().id()),
                connection -> {
                  lifecycle.start(
                      connection,
                      Actor.person(staff.id()),
                      UUID.fromString(id),
                      List.of(UUID.fromString(valley)),
                      Status.WAITING_FOR_SIGNATURE);
                  return null;
                }))
        .isInstanceOf(StatusRefusedException.class);
    changeAppointment(id, version, APPOINTMENT).then().statusCode(200);

    moveOne(requestOf(pack, 1), Status.READY_TO_SEND, null);
    assertThat(signedAt(id)).isEqualTo(signed);
    moveOne(requestOf(pack, 1), Status.CLOSED, ClosedReason.WITHDRAWN);
    find(id).then().body("state", equalTo("ENDED"));
  }

  /** The Record arrived another way while the others wait: that one is no part of the form. */
  @Test
  void aRequestThatIsCompleteStaysAsItIs() {
    var pack = prepared(patient(), harbour, hill);
    var id = idOf(pack);
    moveOne(requestOf(pack, 0), Status.COMPLETE, null);
    find(id).then().body("state", equalTo("WAITING_FOR_SIGNATURE")).body("version", equalTo(2));

    change(id, 2, patientWith("phone", PHONE), hill).then().statusCode(200);
    change(id, 3, patient(), harbour, hill).then().statusCode(200).body("version", equalTo(4));
    // The same again, whether it is named or not.
    change(id, 4, patient(), hill).then().statusCode(200).body("version", equalTo(4));
    assertWrong(change(id, 4, patientWith("phone", PHONE), harbour), "OLD_PRACTICE_MISSING");
    change(id, 4, patient(), harbour, valley).then().statusCode(200);
    assertThat(statuses(id))
        .containsExactly(
            "Harbour Medical COMPLETE",
            "Invented Hill Clinic CLOSED CLOSED_BY_STAFF",
            "Valley Rooms WAITING_FOR_SIGNATURE");
    find(id).then().body("requests.closedReason", contains(null, "CLOSED_BY_STAFF", null));
  }

  /** Opened again, it is on the form again. */
  @Test
  void aReopenedRequestRaisesTheVersion() {
    var pack = prepared(patient(), harbour, hill);
    var id = idOf(pack);
    moveOne(requestOf(pack, 0), Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    find(id).then().body("version", equalTo(2));
    moveOne(requestOf(pack, 0), Status.WAITING_FOR_SIGNATURE, null);
    find(id).then().body("version", equalTo(3)).body("state", equalTo("WAITING_FOR_SIGNATURE"));
  }

  @Test
  void aRequestIsNotReopenedBesideANewerOneToTheSameOldPractice() {
    var pack = prepared(patient(), harbour, hill);
    var id = idOf(pack);
    change(id, 1, patient(), hill).then().statusCode(200);
    change(id, 3, patient(), harbour, hill).then().statusCode(200);
    var before = everything();
    assertThatThrownBy(() -> moveOne(requestOf(pack, 0), Status.WAITING_FOR_SIGNATURE, null))
        .isInstanceOf(NewerRequestException.class);
    assertThat(everything()).isEqualTo(before);
  }

  /** Nothing was saved, and the same works later. */
  @Test
  void whoWaitsTooLongIsAskedToTryAgain() throws SQLException {
    var id = idOf(prepared(patient(), harbour));
    var form = form(patient(), hill);
    var before = everything();
    var code = "temporarily-unavailable";
    helper.whileHeld(
        "SELECT 1 FROM core.practice FOR UPDATE", () -> assertRefused(prepare(form), 503, code));
    helper.whileHeld(
        "SELECT 1 FROM transfers.signing_pack FOR UPDATE",
        () -> {
          assertRefused(change(id, 1, patient(), harbour, hill), 503, code);
          assertRefused(changeAppointment(id, 1, APPOINTMENT), 503, code);
        });
    helper.whileHeld("LOCK TABLE transfers.signing_pack", () -> assertRefused(find(id), 503, code));
    assertThat(everything()).isEqualTo(before);
    prepare(form).then().statusCode(200);
    changeAppointment(id, 1, APPOINTMENT).then().statusCode(200);
  }

  /** One sign can stand for many words, as in the Directory. */
  @Test
  void aNameOfTooManyWordsIsRefused() {
    var name = remember("\uFDFA".repeat(12));
    var details = patientWith("name", name);
    details.put("previousName", name);
    assertWrong(prepare(form(details, harbour)), "NAME_TOO_LONG", "PREVIOUS_NAME_TOO_LONG");
  }

  /** SWITCHED_OFF: a pack that waits doesn't become one for somebody else. */
  @Test
  void withTransfersOffAPackStaysWithItsPatient() {
    var id = idOf(prepared(patient(), harbour));
    helper.asAdministrator("UPDATE core.practice_product SET switched_on = false");
    var other = patientWith("name", remember("Zara Elsewhere-Example"));
    other.put("dateOfBirth", "24/4/1961");
    var before = everything();
    assertRefused(change(id, 1, other, harbour), 403, "product-off");
    assertThat(everything()).isEqualTo(before);
    // A mistake can still be corrected.
    var corrected = patientWith("dateOfBirth", "24/4/1961");
    change(id, 1, corrected, harbour).then().statusCode(200);
    change(id, 2, other, harbour).then().statusCode(200);
  }

  @ParameterizedTest
  @CsvSource({
    "23/12/2025, false",
    "24/12/2025, true",
    "1/12/2026, true",
    "24/12/2031, true",
    "25/12/2031, false"
  })
  void anAppointmentIsNotTooFarAway(String date, boolean isFine) {
    var form = form(patientWith("appointment", date), harbour);
    var id = idOf(prepared(patient(), hill));
    if (isFine) {
      prepare(form).then().statusCode(200);
      changeAppointment(id, 1, date).then().statusCode(200);
    } else {
      assertWrong(prepare(form), "APPOINTMENT_TOO_FAR");
      assertWrong(changeAppointment(id, 1, date), "APPOINTMENT_TOO_FAR");
    }
  }

  /** What was saved in time keeps nobody from changing the rest later. */
  @Test
  void anOldAppointmentCanStay() {
    var details = patientWith("appointment", "24/12/2026");
    var id = idOf(prepared(details, harbour));
    clock.forward(Duration.ofDays(400));
    session = practices.sessionOf(staff);
    details.put("phone", PHONE);
    change(id, 1, details, harbour).then().statusCode(200);
    assertWrong(changeAppointment(id, 2, "23/12/2026"), "APPOINTMENT_TOO_FAR");
  }

  /** Correcting a field is no use when nothing can be saved. */
  @Test
  void whatStandsInTheWayIsSaidBeforeWrongFields() {
    var id = idOf(prepared(patient(), harbour));
    var wrong = patientWith("dateOfBirth", "soon");
    assertRefused(change(id, 7, wrong, harbour), 409, "pack-changed");
    assertRefused(changeAppointment(id, 7, "soon"), 409, "pack-changed");
    move(id, Status.READY_TO_SEND);
    assertRefused(change(id, 1, wrong, harbour), 409, "pack-signed");
    assertWrong(changeAppointment(id, 1, "soon"), "APPOINTMENT_WRONG");
    move(id, Status.COMPLETE);
    assertRefused(change(id, 1, wrong, harbour), 409, "pack-ended");
    assertRefused(changeAppointment(id, 1, "soon"), 409, "pack-ended");
  }

  /** SAME_AGAIN: each name of the one with each name of the other. */
  @ParameterizedTest
  @CsvSource({
    "Zoe Now, Zoe Before, ZOË BEFORE, , true",
    "Zoe Now, , Zoe Later, zoe-now, true",
    "Zoe Now, Zoe Before, Zoe Later, zoe before, true",
    "Zoe Now, Zoe Before, Zoe Later, Zoe Other, false",
    "Zoe Now, , Zoe Later, , false"
  })
  void aPreviousNameIsComparedToo(
      String name, String previous, String otherName, String otherPrevious, boolean isSame) {
    prepared(named(name, previous), harbour);
    var answer = prepare(form(named(otherName, otherPrevious), harbour));
    if (isSame) {
      assertRefused(answer, 409, "request-exists");
    } else {
      answer.then().statusCode(200);
      // A name that is added later is compared then.
      assertRefused(
          change(idOf(answer), 1, named(otherName, name), harbour), 409, "request-exists");
    }
  }

  private static Map<String, Object> named(String name, String previous) {
    var details = patientWith("name", remember(name));
    if (previous != null) {
      details.put("previousName", remember(previous));
    }
    return details;
  }

  /** The signature came first, while the change waited for the pack. */
  @Test
  void aChangeThatWaitsForTheSignatureIsRefused() throws Exception {
    var id = idOf(prepared(patient(), harbour));
    var before = find(id).jsonPath();
    var answer =
        helper.whileItChanges(
            """
            SELECT 1 FROM transfers.signing_pack WHERE id = '%s' FOR NO KEY UPDATE;
            UPDATE transfers.signing_pack SET signed_at = now() WHERE id = '%s';
            INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
              SELECT pack_id, entry_id, practice_id FROM transfers.request WHERE pack_id = '%s';
            UPDATE transfers.request SET status = 'READY_TO_SEND' WHERE pack_id = '%s'\
            """
                .formatted(id, id, id, id),
            () -> change(id, 1, patientWith("phone", PHONE), harbour, hill));
    assertRefused(answer, 409, "pack-signed");
    var now = find(id).jsonPath();
    assertThat(now.getString("phone")).isNull();
    assertThat(now.getInt("version")).isEqualTo(before.getInt("version"));
    assertThat(now.getList("requests")).hasSize(1);
  }

  /** AD-15: always the pack before its Requests. This change writes nothing in the pack. */
  @Test
  void aChangeOfAStatusWaitsForThePack() throws Exception {
    var pack = prepared(patient(), harbour);
    var id = idOf(pack);
    move(id, Status.READY_TO_SEND);
    practices.checkPatient(both.one(), UUID.fromString(id));
    helper.whileOneWaits(
        "SELECT 1 FROM transfers.signing_pack WHERE id = '%s' FOR NO KEY UPDATE".formatted(id),
        () -> {
          moveOne(requestOf(pack, 0), Status.SENT, null);
          return null;
        },
        () -> assertThat(statuses(id)).containsExactly("Harbour Medical READY_TO_SEND"));
    assertThat(statuses(id)).containsExactly("Harbour Medical SENT");
  }
}
