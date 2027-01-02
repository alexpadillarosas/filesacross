package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.MissingForSending;
import com.filesacross.transfers.requests.NotReadyToSendException;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import com.filesacross.transfers.requests.StatusTable;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Staff check who the Patient is, without which nothing is sent (Story 3.2, D-13, D-14, G-14). */
@ServerTest
class PatientChecksTest {

  private static final String NAME = remember("Mia Invented-Checked");
  private static final String OTHER_NAME = remember("Maya Invented-Checked");
  private static final String NUMBER = remember("PA7654321");
  private static final String LOCK = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;

  private Both both;
  private Person staff;
  private String session;
  private String pack;

  /** Both of one pack. */
  private UUID first;

  private UUID second;

  @BeforeEach
  void aPackOfTwoThatNobodyChecked() {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    practices.check(both.one(), remember("0255501199"));
    practices.confirmAddress(both.one(), both.one().directoryEntry());
    practices.confirmAddress(both.one(), both.other().directoryEntry());
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    pack = both.one().signingPack().toString();
    first = both.one().request();
    second =
        UUID.fromString(
            helper
                .asAdministrator(
                    """
                    INSERT INTO transfers.request (id, pack_id, entry_id, reference, status,
                      status_since, created_at, practice_id)
                    SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', status, status_since,
                      created_at, practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
                    """
                        .formatted(both.other().directoryEntry(), first))
                .getFirst());
    helper.asAdministrator(
        "UPDATE transfers.signing_pack SET patient_name = '%s' WHERE id = '%s'"
            .formatted(NAME, pack));
    helper.asAdministrator("DELETE FROM transfers.patient_check");
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  private String path(String what) {
    return "/api/staff/practices/%s/signing-packs/%s%s".formatted(both.one().id(), pack, what);
  }

  private static Map<String, Object> body(
      Person who, int packVersion, int version, String kind, Boolean knownBefore) {
    var body = new HashMap<String, Object>();
    body.put("recordedBy", who.email());
    body.put("packVersion", packVersion);
    body.put("version", version);
    body.put("kind", kind);
    body.put("knownBefore", knownBefore);
    return body;
  }

  private Response record(int packVersion, int version, String kind) {
    return postIn(
        session,
        path("/patient-check"),
        body(staff, packVersion, version, kind, kind.equals("MATCHED") ? true : null));
  }

  private Response withdraw(int version) {
    return postIn(
        session,
        path("/patient-check/withdraw"),
        Map.of("version", version, "withdrawnBy", staff.email()));
  }

  private Response openRequest(UUID request) {
    return postIn(
        session,
        "/api/staff/practices/%s/requests/%s/open".formatted(both.one().id(), request),
        Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
  }

  private Response openPack() {
    return postIn(
        session, path("/open"), Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
  }

  /** What the form says, with one thing changed. */
  private Response change(int version, String field, Object value) {
    return changing(version, field, value).get();
  }

  /** Opened already, so that only the change itself can wait for a lock. */
  private Supplier<Response> changing(int version, String field, Object value) {
    var now = openPack().jsonPath();
    var details = new HashMap<String, Object>();
    for (var name :
        List.of("name", "dateOfBirth", "previousName", "email", "phone", "someoneElseSigns")) {
      details.put(name, now.get(name));
    }
    details.put(field, value);
    var body =
        Map.of(
            "version",
            version,
            "typedBy",
            staff.email(),
            "page",
            UUID.randomUUID(),
            "details",
            details,
            "oldPractices",
            List.of(both.one().directoryEntry(), both.other().directoryEntry()),
            "shown",
            List.of());
    return () -> postIn(session, path(""), body);
  }

  private Response close(UUID request, String status, String choice) {
    return postIn(
        session,
        "/api/staff/practices/%s/requests/%s/close".formatted(both.one().id(), request),
        Map.of(
            "status",
            status,
            "since",
            helper.sinceOf(request),
            "telling",
            "NOBODY",
            "pressedBy",
            staff.email(),
            "choice",
            choice));
  }

  private Response checkSigner(int version, String seen) {
    return postIn(
        session,
        path("/signer-check"),
        Map.of("version", version, "typedBy", staff.email(), "seen", seen));
  }

  private UUID another() {
    return UUID.fromString(
        helper
            .asAdministrator(
                """
                WITH entry AS (INSERT INTO transfers.directory_entry (id, name, suburb, state, phone,
                    listing, needs_approval)
                  VALUES (gen_random_uuid(), 'Invented Third', 'Dubbo', 'NSW', '0255507799',
                    'https://listing.example/third', false) RETURNING id)
                INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
                  created_at, practice_id)
                SELECT gen_random_uuid(), pack_id, entry.id, 'QQQ-RRR', status, status_since,
                  created_at, practice_id FROM transfers.request r, entry WHERE r.id = '%s' RETURNING id\
                """
                    .formatted(first))
            .getFirst());
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private <T> T inPractice(Transactions.Work<T> work) {
    return transactions.run(PracticeScope.of(both.one().id()), work);
  }

  private void move(UUID who, UUID request, Status to, ClosedReason reason) {
    inPractice(connection -> {
      lifecycle.change(connection, Actor.person(who), request, to, reason);
      return null;
    });
  }

  private void sign() {
    move(staff.id(), first, Status.READY_TO_SEND, null);
    move(staff.id(), second, Status.READY_TO_SEND, null);
  }

  private void send(UUID request) {
    move(staff.id(), request, Status.SENT, null);
  }

  private void assertNotSent(UUID request, MissingForSending... missing) {
    var before = everything();
    assertThatThrownBy(() -> send(request))
        .isInstanceOfSatisfying(
            NotReadyToSendException.class,
            refused -> assertThat(refused.missing()).containsExactlyInAnyOrder(missing));
    assertThat(everything()).isEqualTo(before);
  }

  private String statusOf(UUID request) {
    return helper
        .asAdministrator("SELECT status FROM transfers.request WHERE id = '%s'".formatted(request))
        .getFirst();
  }

  private List<String> checks() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', version, state, kind, coalesce(known_before::text, '-'), checked_by)
        FROM transfers.patient_check\
        """);
  }

  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE type LIKE 'PRIVATE_PERSON%' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.signing_pack t
        UNION ALL SELECT t::text FROM transfers.patient_check t ORDER BY 1\
        """);
  }

  // PHOTO_ID and MATCHED

  /** Before the signature or after it, and for both Requests of the pack. */
  @ParameterizedTest
  @CsvSource({
    "PHOTO_ID_IN_PERSON, true",
    "PHOTO_ID_IN_PERSON, false",
    "PHOTO_ID_ON_VIDEO_CALL, true",
    "MATCHED, true",
    "MATCHED, false"
  })
  void aCheckSaysWhoWhenAndHowAndCountsForEveryRequest(String kind, boolean isBefore) {
    if (!isBefore) {
      sign();
    }
    clock.forward(Duration.ofMinutes(3));
    record(1, 0, kind)
        .then()
        .statusCode(200)
        .body("version", equalTo(1))
        .body("state", equalTo("RECORDED"))
        .body("kind", equalTo(kind))
        .body("by", equalTo("Invented Person " + staff.id()))
        .body("at", equalTo("2026-12-24T01:03:00Z"));
    if (isBefore) {
      sign();
    }
    assertThat(checks())
        .containsExactly(
            "1 RECORDED %s %s %s"
                .formatted(kind, kind.equals("MATCHED") ? "true" : "-", staff.id()));
    for (var request : List.of(first, second)) {
      openRequest(request)
          .then()
          .body("packVersion", equalTo(1))
          .body("patientCheck.state", equalTo("RECORDED"))
          .body("patientCheck.kind", equalTo(kind))
          .body("patientCheck.by", equalTo("Invented Person " + staff.id()))
          .body("canCheckPatient", equalTo(true))
          .body("missing", empty())
          .body("history.find { it.event == 'PRIVATE_PERSON_CHECKED' }.checkAfter", equalTo(kind))
          .body("history.find { it.event == 'PRIVATE_PERSON_CHECKED' }.checkBefore", nullValue());
    }
    openPack().then().body("patientCheck.kind", equalTo(kind)).body("missing", empty());
    assertThat(entries())
        .containsExactly(
            "PRIVATE_PERSON_CHECKED PERSON {\"PRIVATE_PERSON_CHECK\": {\"NEW\": \"%s\", \"OLD\": null}}"
                .formatted(kind));
    send(first);
    send(second);
    assertThat(List.of(statusOf(first), statusOf(second))).containsExactly("SENT", "SENT");
  }

  // MATCHED_NEW

  @ParameterizedTest
  @CsvSource({
    "MATCHED, false, NOT_KNOWN",
    "MATCHED, , KNOWN_MISSING",
    ", , KIND_MISSING",
    ", true, KIND_MISSING"
  })
  void withoutAnAnswerOrForAPatientWhoIsNewNothingIsRecorded(
      String kind, Boolean isKnown, String why) {
    sign();
    var before = everything();
    var refused = postIn(session, path("/patient-check"), body(staff, 1, 0, kind, isKnown));
    assertRefused(refused, 422, "patient-check-wrong");
    refused.then().body("why", equalTo(why));
    assertThat(everything()).isEqualTo(before);
    assertNotSent(first, MissingForSending.PATIENT_CHECK);
  }

  @ParameterizedTest
  @ValueSource(strings = {"PASSPORT", "MATCHED_BY_PHONE", ""})
  void thereIsNoThirdWay(String kind) {
    assertRefused(
        postIn(session, path("/patient-check"), body(staff, 1, 0, kind, true)), 400, "bad-request");
    assertThat(checks()).isEmpty();
  }

  /** There is no column that could hold a number, a copy or words. */
  @Test
  void aNumberHasNoPlace() {
    assertThat(
            helper.asAdministrator(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'transfers' AND table_name = 'patient_check' ORDER BY 1\
                """))
        .containsExactly(
            "checked_at",
            "checked_by",
            "kind",
            "known_before",
            "pack_id",
            "practice_id",
            "practice_key",
            "state",
            "version");
    var withNumber = body(staff, 1, 0, "PHOTO_ID_IN_PERSON", null);
    withNumber.put("number", NUMBER);
    withNumber.put("note", NUMBER);
    postIn(session, path("/patient-check"), withNumber).then().statusCode(200);
    assertThat(checks()).containsExactly("1 RECORDED PHOTO_ID_IN_PERSON - " + staff.id());
    assertThat(everything()).noneMatch(row -> row.contains(NUMBER));
  }

  // BEFORE_SIGNING

  /** The page reminds of it. Nothing stops the code or the signature. */
  @ParameterizedTest
  @ValueSource(strings = {"TABLET", "PHONE"})
  void theCodeIsShownWithoutACheck(String device) {
    openRequest(first)
        .then()
        .body("patientCheck", nullValue())
        .body("canCheckPatient", equalTo(true))
        .body("missing", contains("PATIENT_CHECK"));
    postIn(session, path("/form/code"), Map.of("typedBy", staff.email(), "device", device))
        .then()
        .statusCode(200);
    sign();
    openRequest(first)
        .then()
        .body("status", equalTo("READY_TO_SEND"))
        .body("canCheckPatient", equalTo(true))
        .body("missing", contains("PATIENT_CHECK"));
  }

  // Nothing is sent without it

  /** All four combinations, whoever tries it. The lifecycle is the only way to send. */
  @ParameterizedTest
  @CsvSource({
    "STAFF, false, false, false",
    "PRACTICE_ADMIN, false, false, false",
    "STAFF, false, true, false",
    "PRACTICE_ADMIN, false, true, false",
    "STAFF, true, false, false",
    "PRACTICE_ADMIN, true, false, false",
    "STAFF, true, true, false",
    "PRACTICE_ADMIN, true, true, false",
    "STAFF, true, false, true",
    "PRACTICE_ADMIN, true, false, true",
    "STAFF, true, true, true",
    "PRACTICE_ADMIN, true, true, true"
  })
  void whoeverSendsNeedsEveryCheck(
      String role, boolean hasSigner, boolean isPatientChecked, boolean isSignerChecked) {
    if (hasSigner) {
      signedBySomeoneElse();
    }
    sign();
    if (isPatientChecked) {
      record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    }
    if (isSignerChecked) {
      checkSigner(0, "An invented licence").then().statusCode(200);
    }
    var missing = EnumSet.noneOf(MissingForSending.class);
    if (!isPatientChecked) {
      missing.add(MissingForSending.PATIENT_CHECK);
    }
    if (hasSigner && !isSignerChecked) {
      missing.add(MissingForSending.SIGNER_CHECK);
    }
    openRequest(first).then().body("missing", equalTo(missing.stream().map(Enum::name).toList()));
    var person = practices.person(both.one(), role);
    if (missing.isEmpty()) {
      move(person.id(), first, Status.SENT, null);
      assertThat(statusOf(first)).isEqualTo("SENT");
      return;
    }
    for (var actor :
        List.of(Actor.person(person.id()), Actor.VISITOR, Actor.SERVER_COMMAND, Actor.JOB)) {
      assertThatThrownBy(() ->
              inPractice(connection -> {
                lifecycle.change(connection, actor, first, Status.SENT, null);
                return null;
              }))
          .isInstanceOfSatisfying(
              NotReadyToSendException.class,
              refused -> assertThat(refused.missing()).isEqualTo(missing));
    }
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
  }

  /** As the page of the visitor leaves it. How that works is in SigningForSomeoneElseTest. */
  private void signedBySomeoneElse() {
    helper.asAdministrator(
        "UPDATE transfers.signing_pack SET someone_else_signs = true WHERE id = '%s'"
            .formatted(pack));
    helper.asAdministrator(
        """
        INSERT INTO core.stored_file (id, purpose, subject_id, stored_name, hash, size, made_at,
          state, practice_id)
        VALUES ('%1$s', 'SIGNED_FORM', '%1$s', gen_random_uuid(), sha256('a'), 1, now(), 'STORED',
          '%2$s');
        INSERT INTO transfers.signed_form (pack_id, file_id, method, words, signed_at, practice_id)
        VALUES ('%1$s', '%1$s', 'TYPED', 1, now(), '%2$s');
        INSERT INTO transfers.signer (pack_id, name, email, authority, practice_id)
        VALUES ('%1$s', 'Invented Signer', 'invented@signer.example', 'PARENT', '%2$s')\
        """
            .formatted(pack, both.one().id()));
  }

  // DETAILS_CHANGE

  @ParameterizedTest
  @CsvSource({"name, Maya Invented-Checked", "dateOfBirth, 1961-04-24"})
  void anotherNameOrDateOfBirthEndsTheCheck(String field, String value) {
    record(1, 0, "MATCHED").then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    change(1, field, value)
        .then()
        .statusCode(200)
        .body("patientCheck.state", equalTo("DETAILS_CHANGED"))
        .body("missing", contains("PATIENT_CHECK"));

    assertThat(checks()).containsExactly("2 DETAILS_CHANGED MATCHED true " + staff.id());
    assertThat(entries().getLast())
        .isEqualTo(
            "PRIVATE_PERSON_CHECK_ENDED PERSON {\"PRIVATE_PERSON_CHECK\": {\"NEW\": null, \"OLD\": \"MATCHED\"}}");
    openRequest(second)
        .then()
        .body("patientCheck.state", equalTo("DETAILS_CHANGED"))
        .body("canCheckPatient", equalTo(true))
        .body(
            "history.find { it.event == 'PRIVATE_PERSON_CHECK_ENDED' }.checkBefore",
            equalTo("MATCHED"));
    // There is nothing to withdraw any more, and another change ends nothing again.
    assertRefused(withdraw(2), 409, "patient-check-changed");
    change(2, "name", "Mia Invented-Again").then().statusCode(200);
    assertThat(checks()).containsExactly("2 DETAILS_CHANGED MATCHED true " + staff.id());
    sign();
    assertNotSent(first, MissingForSending.PATIENT_CHECK);

    var packVersion = openPack().jsonPath().getInt("version");
    record(packVersion, 2, "PHOTO_ID_IN_PERSON")
        .then()
        .statusCode(200)
        .body("version", equalTo(3))
        .body("state", equalTo("RECORDED"));
    assertThat(entries().getLast()).startsWith("PRIVATE_PERSON_CHECKED PERSON");
    send(first);
  }

  @ParameterizedTest
  @CsvSource({
    "previousName, Mia Formerly",
    "email, mia.other@patient.example",
    "phone, 0491570156",
    "someoneElseSigns, true"
  })
  void otherChangesLeaveTheCheck(String field, String value) {
    record(1, 0, "MATCHED").then().statusCode(200);
    change(1, field, value.equals("true") ? true : value)
        .then()
        .statusCode(200)
        .body("patientCheck.state", equalTo("RECORDED"));
    postIn(
            session,
            path("/appointment"),
            Map.of("version", 2, "typedBy", staff.email(), "appointment", "4/1/2027"))
        .then()
        .statusCode(200)
        .body("patientCheck.state", equalTo("RECORDED"));
    assertThat(checks()).containsExactly("1 RECORDED MATCHED true " + staff.id());
  }

  // TWO_WINDOWS

  /** The other window still shows the name that was right before. */
  @Test
  void whatAnOldPageShowedIsNeverChecked() {
    change(1, "name", OTHER_NAME).then().statusCode(200);
    var before = everything();
    assertRefused(record(1, 0, "PHOTO_ID_IN_PERSON"), 409, "pack-changed");
    assertThat(everything()).isEqualTo(before);
    record(2, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    // The same person says the same on the old page. That isn't what they compared there.
    assertRefused(record(1, 0, "PHOTO_ID_IN_PERSON"), 409, "pack-changed");
  }

  /** Whichever is first, no check stands for details that nobody compared. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCheckAndAnotherNameAtTheSameMoment(boolean isCheckFirst) throws Exception {
    var change = changing(1, "name", OTHER_NAME);
    var answers =
        isCheckFirst
            ? helper.whileLocked(LOCK, () -> record(1, 0, "PHOTO_ID_IN_PERSON"), change::get)
            : helper.whileLocked(LOCK, change::get, () -> record(1, 0, "PHOTO_ID_IN_PERSON"));
    var check = answers.get(isCheckFirst ? 0 : 1).get();
    answers.get(isCheckFirst ? 1 : 0).get().then().statusCode(200);
    if (isCheckFirst) {
      check.then().statusCode(200);
      assertThat(checks()).containsExactly("2 DETAILS_CHANGED PHOTO_ID_IN_PERSON - " + staff.id());
    } else {
      assertRefused(check, 409, "pack-changed");
      assertThat(checks()).isEmpty();
    }
    openPack().then().body("missing", contains("PATIENT_CHECK"));
  }

  @Test
  void ofTwoChecksAtTheSameMomentOnlyOneIsRecorded() throws Exception {
    var answers =
        helper.whileLocked(
            LOCK, () -> record(1, 0, "PHOTO_ID_IN_PERSON"), () -> record(1, 0, "MATCHED"));
    answers.get(0).get().then().statusCode(200);
    assertRefused(answers.get(1).get(), 409, "patient-check-changed");
    assertThat(checks()).containsExactly("1 RECORDED PHOTO_ID_IN_PERSON - " + staff.id());
  }

  @Test
  void anotherWayTakesThePlaceOfTheFirst() {
    record(1, 0, "MATCHED").then().statusCode(200);
    // The answer was lost, so the same is sent again.
    record(1, 0, "MATCHED").then().statusCode(200).body("version", equalTo(1));
    assertThat(entries()).hasSize(1);
    // A colleague who says the same with an old page learns that somebody was there.
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    assertRefused(
        postIn(
            practices.sessionOf(admin), path("/patient-check"), body(admin, 1, 0, "MATCHED", true)),
        409,
        "patient-check-changed");
    clock.forward(Duration.ofMinutes(1));
    record(1, 1, "PHOTO_ID_ON_VIDEO_CALL").then().statusCode(200).body("version", equalTo(2));
    assertThat(checks()).containsExactly("2 RECORDED PHOTO_ID_ON_VIDEO_CALL - " + staff.id());
    assertThat(entries().getLast())
        .isEqualTo(
            "PRIVATE_PERSON_CHECK_CHANGED PERSON {\"PRIVATE_PERSON_CHECK\": {\"NEW\": \"PHOTO_ID_ON_VIDEO_CALL\","
                + " \"OLD\": \"MATCHED\"}}");
    openRequest(first)
        .then()
        .body("history[0].checkBefore", equalTo("MATCHED"))
        .body("history[0].checkAfter", equalTo("PHOTO_ID_ON_VIDEO_CALL"));
  }

  /** On purpose, and not because an answer was lost: the page knew the one that counts. */
  @Test
  void theSameWayAgainIsAnotherCheck() {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    clock.forward(Duration.ofMinutes(5));
    for (var isAgain : List.of(false, true)) {
      record(1, 1, "PHOTO_ID_IN_PERSON")
          .then()
          .statusCode(200)
          .body("version", equalTo(2))
          .body("at", equalTo("2026-12-24T01:05:00Z"));
      assertThat(entries())
          .as("The answer was lost: " + isAgain)
          .hasSize(2)
          .last()
          .isEqualTo(
              "PRIVATE_PERSON_CHECKED PERSON {\"PRIVATE_PERSON_CHECK\": {\"NEW\":"
                  + " \"PHOTO_ID_IN_PERSON\", \"OLD\": \"PHOTO_ID_IN_PERSON\"}}");
    }
    for (var version = 2; version < 20; version++) {
      record(1, version, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    }
    assertRefused(record(1, 20, "PHOTO_ID_IN_PERSON"), 429, "patient-check-limit");
  }

  // WITHDRAWN_CHECK

  @Test
  void aWithdrawnCheckDoesNotCount() {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    sign();
    clock.forward(Duration.ofMinutes(1));
    withdraw(1)
        .then()
        .statusCode(200)
        .body("version", equalTo(2))
        .body("state", equalTo("WITHDRAWN"));
    // The answer was lost.
    withdraw(1).then().statusCode(200).body("version", equalTo(2));
    assertThat(entries())
        .hasSize(2)
        .last()
        .isEqualTo(
            "PRIVATE_PERSON_CHECK_WITHDRAWN PERSON {\"PRIVATE_PERSON_CHECK\": {\"NEW\": null,"
                + " \"OLD\": \"PHOTO_ID_IN_PERSON\"}}");
    openRequest(first).then().body("missing", contains("PATIENT_CHECK"));
    assertNotSent(first, MissingForSending.PATIENT_CHECK);
    // The first page, which doesn't know that it was withdrawn.
    assertRefused(record(1, 0, "PHOTO_ID_IN_PERSON"), 409, "patient-check-changed");
    record(1, 2, "PHOTO_ID_IN_PERSON").then().statusCode(200).body("version", equalTo(3));
    assertRefused(withdraw(1), 409, "patient-check-changed");
    send(first);
  }

  @Test
  void whereNothingWasRecordedNothingIsWithdrawn() {
    assertRefused(withdraw(0), 409, "patient-check-changed");
    assertThat(checks()).isEmpty();
  }

  /** What was sent went out because of it, whatever became of that Request since then. */
  @Test
  void onceSomethingWasSentTheCheckStays() {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    sign();
    send(first);
    for (var isClosed : List.of(false, true)) {
      if (isClosed) {
        move(staff.id(), first, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
      }
      openRequest(second).then().body("canCheckPatient", equalTo(false));
      var before = everything();
      assertRefused(withdraw(1), 409, "pack-sent");
      assertRefused(record(1, 1, "MATCHED"), 409, "pack-sent");
      assertRefused(record(1, 1, "PHOTO_ID_IN_PERSON"), 409, "pack-sent");
      assertThat(everything()).isEqualTo(before);
    }
    send(second);
  }

  /** Whichever is first: either nothing is sent, or the check stays. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aWithdrawalAndTheSendingAtTheSameMoment(boolean isSentFirst) throws Exception {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    sign();
    var lock = "SELECT 1 FROM transfers.signing_pack FOR UPDATE";
    var answers =
        isSentFirst
            ? helper.whileLocked(lock, this::trySending, () -> withdraw(1).statusCode())
            : helper.whileLocked(lock, () -> withdraw(1).statusCode(), this::trySending);
    var sent = answers.get(isSentFirst ? 0 : 1).get();
    var withdrawn = answers.get(isSentFirst ? 1 : 0).get();
    assertThat(sent).isEqualTo(isSentFirst ? 200 : 409);
    assertThat(withdrawn).isEqualTo(isSentFirst ? 409 : 200);
    assertThat(statusOf(first)).isEqualTo(isSentFirst ? "SENT" : "READY_TO_SEND");
    assertThat(checks().getFirst()).contains(isSentFirst ? "RECORDED" : "WITHDRAWN");
  }

  private int trySending() {
    try {
      send(first);
      return 200;
    } catch (NotReadyToSendException _) {
      return 409;
    }
  }

  // CORRECTED

  /** The new form needs its own signature and check, and the old ones stay as they are. */
  @Test
  void aCorrectedFormStartsWithoutACheck() {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    sign();
    var old = List.of(statusOf(first), statusOf(second));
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
                Map.of(
                    "name",
                    OTHER_NAME,
                    "dateOfBirth",
                    "23/4/1961",
                    "email",
                    "mia@patient.example",
                    "someoneElseSigns",
                    false),
                "oldPractices",
                List.of(both.one().directoryEntry(), both.other().directoryEntry()),
                "shown",
                List.of()));
    answer
        .then()
        .statusCode(200)
        .body("state", equalTo("WAITING_FOR_SIGNATURE"))
        .body("patientCheck", nullValue())
        .body("missing", contains("PATIENT_CHECK"));
    assertThat(List.of(statusOf(first), statusOf(second))).isEqualTo(old);
    // Its own check isn't enough, because nobody has signed it.
    var corrected = answer.jsonPath().getString("id");
    postIn(
            session,
            "/api/staff/practices/%s/signing-packs/%s/patient-check"
                .formatted(both.one().id(), corrected),
            body(staff, 1, 0, "PHOTO_ID_IN_PERSON", null))
        .then()
        .statusCode(200);
    var unsigned = UUID.fromString(answer.jsonPath().getString("requests[0].id"));
    assertThatThrownBy(() -> send(unsigned)).isInstanceOf(StatusRefusedException.class);
    assertThat(statusOf(unsigned)).isEqualTo("WAITING_FOR_SIGNATURE");
    helper.asAdministrator(
        "DELETE FROM transfers.patient_check WHERE pack_id = '%s'".formatted(corrected));
    assertThat(checks()).containsExactly("1 RECORDED PHOTO_ID_IN_PERSON - " + staff.id());
    // Then Staff close one of the old ones. The other one stays.
    close(first, "READY_TO_SEND", "WRONG_DETAILS").then().statusCode(204);
    assertThat(List.of(statusOf(first), statusOf(second)))
        .containsExactly("CLOSED", "READY_TO_SEND");
  }

  // DISBELIEVED

  @Test
  void whoeverIsNotBelievedGetsNothingSent() {
    sign();
    clock.forward(Duration.ofMinutes(1));
    close(first, "READY_TO_SEND", "NOT_BELIEVED").then().statusCode(204);
    openRequest(first)
        .then()
        .body("closedReason", equalTo("CLOSED_BY_STAFF"))
        .body("closedChoice", equalTo("NOT_BELIEVED"))
        .body("closedNote", nullValue())
        // Beside it is that the Patient was told.
        .body("history.find { it.from == 'READY_TO_SEND' }.choice", equalTo("NOT_BELIEVED"));
    assertThat(statusOf(second)).isEqualTo("READY_TO_SEND");
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.history WHERE details::text LIKE '%SENT%'"))
        .containsExactly("0");
  }

  private static final String NOT_BELIEVED =
      "PRIVATE_PERSON_NOT_BELIEVED PERSON {\"PRIVATE_PERSON_CHECK\": {\"NEW\": null, \"OLD\": \"%s\"}}";

  /** Nothing that has the same signature can be sent, until somebody checks the Patient anew. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whoeverIsNotBelievedEndsTheCheckForAll(boolean isOneSent) {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    var third = another();
    practices.confirmAddress(
        both.one(),
        UUID.fromString(
            helper
                .asAdministrator(
                    "SELECT entry_id FROM transfers.request WHERE id = '%s'".formatted(third))
                .getFirst()));
    sign();
    move(staff.id(), third, Status.READY_TO_SEND, null);
    if (isOneSent) {
      send(third);
    }
    clock.forward(Duration.ofMinutes(1));
    close(first, "READY_TO_SEND", "NOT_BELIEVED").then().statusCode(204);
    assertThat(checks()).containsExactly("2 NOT_BELIEVED PHOTO_ID_IN_PERSON - " + staff.id());
    assertThat(entries()).hasSize(2).last().isEqualTo(NOT_BELIEVED.formatted("PHOTO_ID_IN_PERSON"));
    assertNotSent(second, MissingForSending.PATIENT_CHECK);
    if (isOneSent) {
      assertNotSent(third, MissingForSending.PATIENT_CHECK);
    }
    // The closed one is opened again, as a later story can do it.
    move(staff.id(), first, Status.READY_TO_SEND, null);
    assertNotSent(first, MissingForSending.PATIENT_CHECK);
    close(first, "READY_TO_SEND", "NOT_BELIEVED").then().statusCode(204);
    assertThat(entries()).hasSize(2);
    openRequest(second)
        .then()
        .body("status", equalTo("READY_TO_SEND"))
        .body("patientCheck.state", equalTo("NOT_BELIEVED"))
        .body("notBelieved", equalTo(true))
        .body("canCheckPatient", equalTo(true))
        .body("missing", contains("PATIENT_CHECK"));

    var version = openPack().jsonPath().getInt("version");
    assertRefused(withdraw(2), 409, "patient-check-changed");
    record(version, 2, "PHOTO_ID_IN_PERSON").then().statusCode(200).body("version", equalTo(3));
    // The closing whose answer was lost is sent again, and doesn't end the new one.
    var before = everything();
    close(first, "READY_TO_SEND", "NOT_BELIEVED").then().statusCode(204);
    assertThat(everything()).isEqualTo(before);
    send(second);
    if (isOneSent) {
      send(third);
    }
    assertRefused(withdraw(3), 409, "pack-sent");
    assertRefused(record(version, 3, "MATCHED"), 409, "pack-sent");
  }

  /** The check of whoever signed stays closed after something was sent. */
  @Test
  void whoeverIsNotBelievedOpensNotTheCheckOfTheSigner() {
    signedBySomeoneElse();
    sign();
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    checkSigner(0, "An invented licence").then().statusCode(200);
    send(second);
    close(first, "READY_TO_SEND", "NOT_BELIEVED").then().statusCode(204);
    openRequest(second)
        .then()
        .body("canCheckPatient", equalTo(true))
        .body("signedForm.canCheck", equalTo(false));
    assertRefused(checkSigner(1, "Another invented licence"), 409, "pack-sent");
  }

  @Test
  void withoutACheckThePackSaysThatSomebodyIsNotBelieved() {
    openPack().then().body("notBelieved", equalTo(false));
    sign();
    close(second, "READY_TO_SEND", "ENTERED_TWICE").then().statusCode(204);
    openPack().then().body("notBelieved", equalTo(false));
    move(staff.id(), second, Status.READY_TO_SEND, null);
    close(first, "READY_TO_SEND", "NOT_BELIEVED").then().statusCode(204);
    assertThat(checks()).isEmpty();
    assertThat(entries()).isEmpty();
    openPack().then().body("notBelieved", equalTo(true)).body("patientCheck", nullValue());
    openRequest(second)
        .then()
        .body("notBelieved", equalTo(true))
        .body("canCheckPatient", equalTo(true));
    assertNotSent(second, MissingForSending.PATIENT_CHECK);
    // A page that was loaded before doesn't say it.
    assertRefused(record(1, 0, "PHOTO_ID_IN_PERSON"), 409, "pack-changed");
    // It warns, and holds nothing up.
    record(openPack().jsonPath().getInt("version"), 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    send(second);
  }

  /** Whichever is first, no check counts afterwards. */
  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void aCheckAndTheDisbeliefAtTheSameMoment(boolean isCheckFirst, boolean hasCheck)
      throws Exception {
    var version = hasCheck ? 1 : 0;
    if (hasCheck) {
      record(1, 0, "MATCHED").then().statusCode(200);
    }
    sign();
    Callable<Response> check = () -> record(1, version, "PHOTO_ID_IN_PERSON");
    Callable<Response> disbelief = () -> close(first, "READY_TO_SEND", "NOT_BELIEVED");
    var answers =
        isCheckFirst
            ? helper.whileLocked(LOCK, check, disbelief)
            : helper.whileLocked(LOCK, disbelief, check);
    answers.get(isCheckFirst ? 1 : 0).get().then().statusCode(204);
    var checked = answers.get(isCheckFirst ? 0 : 1).get();
    if (isCheckFirst) {
      checked.then().statusCode(200);
      assertThat(checks().getFirst())
          .startsWith("%d NOT_BELIEVED PHOTO_ID_IN_PERSON".formatted(version + 2));
    } else {
      assertRefused(checked, 409, "pack-changed");
      assertThat(checks()).noneMatch(row -> row.contains("RECORDED"));
    }
    assertNotSent(second, MissingForSending.PATIENT_CHECK);
  }

  // The way to a later status, from which it can be sent again

  @ParameterizedTest
  @MethodSource("waysToSendAgain")
  void withoutACheckNothingIsSentAgain(List<Status> way) {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    sign();
    for (var status : way) {
      move(staff.id(), first, status, null);
    }
    close(second, "READY_TO_SEND", "NOT_BELIEVED").then().statusCode(204);
    assertNotSent(first, MissingForSending.PATIENT_CHECK);
  }

  /** The shortest way to each status from which the table allows it. */
  static List<List<Status>> waysToSendAgain() {
    var ways = new ArrayList<List<Status>>();
    ways.add(List.of(Status.SENT));
    for (var place = 0; place < ways.size(); place++) {
      var way = ways.get(place);
      for (var next : StatusTable.ALL) {
        if (next.from() == way.getLast()
            && next.to() != Status.CLOSED
            && ways.stream().noneMatch(other -> other.getLast() == next.to())) {
          ways.add(Stream.concat(way.stream(), Stream.of(next.to())).toList());
        }
      }
    }
    var from =
        StatusTable.ALL.stream()
            .filter(change -> change.to() == Status.SENT && change.from() != Status.READY_TO_SEND)
            .map(StatusTable.Change::from)
            .toList();
    ways.removeIf(way -> !from.contains(way.getLast()));
    assertThat(ways).extracting(List::getLast).containsExactlyInAnyOrderElementsOf(from);
    return ways;
  }

  // CLOSED

  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"CLOSED", "COMPLETE"})
  void whenEverythingEndedNothingIsRecordedOrWithdrawn(Status end) {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    sign();
    for (var request : List.of(first, second)) {
      move(staff.id(), request, end, end == Status.CLOSED ? ClosedReason.CLOSED_BY_STAFF : null);
    }
    var version = openPack().jsonPath().getInt("version");
    assertRefused(withdraw(1), 409, "pack-ended");
    assertRefused(record(version, 1, "MATCHED"), 409, "pack-ended");
    openRequest(first)
        .then()
        .body("canCheckPatient", equalTo(false))
        .body("patientCheck.state", equalTo("RECORDED"));
    assertThat(checks()).containsExactly("1 RECORDED PHOTO_ID_IN_PERSON - " + staff.id());
  }

  /** Nothing came of it, so nobody can ask for more files, and no check is needed for anything. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aMissingCheckStaysMissingWhenEverythingIsOnlyClosed(boolean wasThere) {
    if (wasThere) {
      record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    }
    sign();
    for (var request : List.of(first, second)) {
      if (wasThere) {
        close(request, "READY_TO_SEND", "NOT_BELIEVED").then().statusCode(204);
      } else {
        move(staff.id(), request, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
      }
    }
    var page = openRequest(first).jsonPath();
    assertThat(page.getBoolean("canCheckPatient")).isFalse();
    var before = checks();
    var version = openPack().jsonPath().getInt("version");
    for (var seen = 0; seen < 3; seen++) {
      assertRefused(record(version, seen, "MATCHED"), 409, "pack-ended");
    }
    assertThat(checks()).isEqualTo(before);
  }

  // Limits and permissions

  @Test
  void aCheckCanBeChangedOnlySoOften() {
    for (var version = 0; version < 20; version++) {
      record(1, version, version % 2 == 0 ? "MATCHED" : "PHOTO_ID_IN_PERSON")
          .then()
          .statusCode(200);
      clock.forward(Duration.ofMinutes(1));
    }
    var before = everything();
    var refused = record(1, 20, "MATCHED");
    assertRefused(refused, 429, "patient-check-limit");
    refused.then().body("nextAt", equalTo("2026-12-25T01:00:00Z"));
    assertThat(everything()).isEqualTo(before);
    // A mistake can always be withdrawn.
    withdraw(20).then().statusCode(200);
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(1)));
    session = practices.sessionOf(staff);
    record(1, 21, "MATCHED").then().statusCode(200);
  }

  @Test
  void nobodyElseReachesTheCheck() {
    record(1, 0, "PHOTO_ID_IN_PERSON").then().statusCode(200);
    var before = everything();
    var other = practices.person(both.other(), "STAFF");
    var theirs = practices.sessionOf(other);
    var theirPath =
        "/api/staff/practices/%s/signing-packs/%s/patient-check".formatted(both.other().id(), pack);
    var check = body(other, 1, 1, "MATCHED", true);
    var withdrawal = Map.of("version", 1, "withdrawnBy", other.email());
    assertRefused(postIn(theirs, path("/patient-check"), check), 404, "not-found");
    assertRefused(postIn(theirs, theirPath, check), 404, "not-found");
    assertRefused(postIn(theirs, path("/patient-check/withdraw"), withdrawal), 404, "not-found");
    assertRefused(postIn(theirs, theirPath + "/withdraw", withdrawal), 404, "not-found");
    // An old page of somebody who was signed in before.
    assertRefused(postIn(session, path("/patient-check"), check), 404, "not-found");
    assertRefused(postIn(session, path("/patient-check/withdraw"), withdrawal), 404, "not-found");
    assertThat(everything()).isEqualTo(before);
  }
}
