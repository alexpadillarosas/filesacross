package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.FormProblem;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Staff show a code, and the practice's tablet opens the form with it (Story 2.4), or the Patient's
 * own phone (Story 2.6).
 */
@ServerTest
class SigningFormsTest {

  private static final String NAME = remember("Zoë Invented-Reader");
  private static final String PREVIOUS_NAME = remember("Zoë Formerly-Reader");
  private static final String EMAIL = remember("zoe.reader@patient.example");
  private static final String PHONE = remember("0491570156");
  private static final String BORN = "23 April 1961";
  private static final String RIGHT = "23/4/1961";
  private static final String WRONG = "24/4/1961";
  private static final String PRACTICE_PHONE = remember("0255501199");

  /** While another transaction holds it, every change of the practice waits. */
  private static final String PRACTICE_LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;

  private Both both;
  private Person staff;
  private String session;
  private String pack;

  /** What the tablet opened last. Another one each time, also for the same pack. */
  private String form;

  /** The Request to the second Old Practice. */
  private String second;

  @BeforeEach
  void aPackForTwoOldPractices() {
    helper.startEmpty();
    both = practices.add();
    practices.check(both.one(), PRACTICE_PHONE);
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    pack = both.one().signingPack().toString();
    form = null;
    second =
        helper
            .asAdministrator(
                """
                INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
                  created_at, practice_id)
                SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', status, status_since, created_at,
                  practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
                """
                    .formatted(both.other().directoryEntry(), both.one().request()))
            .getFirst();
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET patient_name = '%s', previous_name = '%s',
          patient_email = '%s', patient_phone = '%s', appointment_date = '2027-02-03',
          someone_else_signs = false
        WHERE id = '%s'\
        """
            .formatted(NAME, PREVIOUS_NAME, EMAIL, PHONE, pack));
    helper.asAdministrator("DELETE FROM core.access_grant");
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  // What Staff do.

  private String staffPath(String what) {
    return "/api/staff/practices/%s/signing-packs/%s%s".formatted(both.one().id(), pack, what);
  }

  private Response askForCode() {
    return askForCode("TABLET");
  }

  private Response askForCode(String device) {
    return postIn(
        session, staffPath("/form/code"), Map.of("typedBy", staff.email(), "device", device));
  }

  private static String codeIn(Response answer) {
    answer.then().statusCode(200);
    var address = answer.jsonPath().getString("address");
    assertThat(address).startsWith(VISITOR_ORIGIN + "/#form=");
    return remember(address.substring((VISITOR_ORIGIN + "/#form=").length()));
  }

  private String showCode() {
    return codeIn(askForCode());
  }

  private String showCodeForThePhone() {
    return codeIn(askForCode("PHONE"));
  }

  private Response progress() {
    var answer = getIn(session, staffPath("/form"));
    answer.then().statusCode(200);
    return answer;
  }

  private String stage() {
    return progress().jsonPath().getString("stage");
  }

  private String correction() {
    return progress().jsonPath().getString("correction");
  }

  private Map<String, Object> details() {
    return new HashMap<>(
        Map.of(
            "name",
            NAME,
            "previousName",
            PREVIOUS_NAME,
            "dateOfBirth",
            RIGHT,
            "email",
            EMAIL,
            "phone",
            PHONE,
            "someoneElseSigns",
            false,
            "appointment",
            "3/2/2027"));
  }

  private Response change(int version, String field, Object value) {
    var details = details();
    details.put(field, value);
    return change(version, details);
  }

  private Response change(int version, Map<String, Object> details) {
    return postIn(
        session,
        staffPath(""),
        Map.of(
            "typedBy",
            staff.email(),
            "version",
            version,
            "page",
            UUID.randomUUID(),
            "details",
            details,
            "oldPractices",
            List.of(both.one().directoryEntry(), both.other().directoryEntry()),
            "shown",
            List.of()));
  }

  private void changed(int version, String field, Object value) {
    change(version, field, value).then().statusCode(200);
  }

  /** Two parts, because what isn't sent again as it is now would be another change. */
  private void changed(int version, String one, Object is, String part, Object becomes) {
    var details = details();
    details.put(one, is);
    if (becomes != null) {
      details.put(part, becomes);
    }
    change(version, details).then().statusCode(200);
  }

  private void changeAppointment(int version) {
    postIn(
            session,
            staffPath("/appointment"),
            Map.of(
                "typedBy",
                staff.email(),
                "version",
                version,
                "page",
                UUID.randomUUID(),
                "appointment",
                "5/2/2027"))
        .then()
        .statusCode(200);
  }

  private void move(String request, Status to, ClosedReason reason) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection, Actor.person(staff.id()), UUID.fromString(request), to, reason);
          return null;
        });
  }

  // What the tablet does.

  private static Response visit(String visitor, String path, Object body) {
    var request = Sites.on(VISITOR_HOST).header("Origin", VISITOR_ORIGIN);
    if (visitor != null) {
      request.header("Cookie", SignInHelper.VISITOR + "=" + visitor);
    }
    if (body != null) {
      request.contentType("application/json").body(body);
    }
    return request.post("/api/visitor/forms/" + path);
  }

  private static Response scan(String visitor, String code) {
    return visit(visitor, "open", Map.of("code", code));
  }

  private String visitorIn(Response opened) {
    opened.then().statusCode(200);
    form = opened.jsonPath().getString("form");
    assertThat(form).isNotEqualTo(pack);
    return remember(opened.getCookie(SignInHelper.VISITOR));
  }

  /** The tablet scanned a new code, and asks for the date of birth. */
  private String open() {
    return visitorIn(scan(null, showCode()));
  }

  /** The Patient reads it. */
  private String read() {
    var visitor = open();
    giveDate(visitor, RIGHT).then().statusCode(200);
    return visitor;
  }

  /** The same on the phone. */
  private String readOnThePhone() {
    var visitor = visitorIn(scan(null, showCodeForThePhone()));
    giveDate(visitor, RIGHT).then().statusCode(200);
    return visitor;
  }

  private Response look(String visitor) {
    return look(visitor, form);
  }

  private static Response look(String visitor, String form) {
    return Sites.on(VISITOR_HOST)
        .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
        .get("/api/visitor/forms/" + form);
  }

  private Response stay(String visitor) {
    return visit(visitor, form + "/active", null);
  }

  private Response giveDate(String visitor, String typed) {
    return visit(visitor, form + "/date-of-birth", Map.of("dateOfBirth", typed));
  }

  private Response giveBack(String visitor, int version, Object problem) {
    return visit(visitor, form + "/return", Map.of("version", version, "problem", problem));
  }

  private static Response leave(String visitor, String form) {
    return visit(visitor, "leave", form == null ? Map.of() : Map.of("form", form));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertNothingPrivate(answer);
  }

  private static void assertNothingPrivate(Response answer) {
    assertThat(withoutIds(answer.asString()))
        .doesNotContain("Zo", EMAIL, PHONE, "1961", "Invented", "Shared", PRACTICE_PHONE);
  }

  /** NEXT_PERSON: whatever the browser still has, it shows nothing any more. */
  private void assertIsOver(String visitor) {
    assertRefused(look(visitor), 401, "not-signed-in");
    assertRefused(stay(visitor), 401, "not-signed-in");
    assertRefused(giveDate(visitor, RIGHT), 401, "not-signed-in");
    assertRefused(giveBack(visitor, 1, "NAME"), 401, "not-signed-in");
  }

  private List<String> grants() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', opened_at IS NOT NULL, tries, end_reason) FROM core.access_grant
        ORDER BY made_at, id\
        """);
  }

  private String sessions() {
    return helper.asAdministrator("SELECT count(*) FROM core.visitor_session").getFirst();
  }

  // SHOW_CODE

  @Test
  void aCodeForTheTabletWorksForTenMinutes() {
    progress().then().body("stage", equalTo("NOT_OPEN")).body("form", nullValue());
    var answer = askForCode();
    answer.then().body("secondsLeft", equalTo(600));
    var shown = answer.jsonPath().getString("form");
    assertThat(answer.getHeader("Cache-Control")).contains("no-store");
    var code = codeIn(answer);
    clock.forward(Duration.ofSeconds(1));
    progress()
        .then()
        .body("stage", equalTo("CODE_SHOWN"))
        .body("secondsLeft", equalTo(599))
        .body("form", equalTo(shown))
        .body("correction", nullValue());
    assertThat(progress().asString()).doesNotContain(code);
    assertThat(helper.history()).containsExactly("SIGNING_CODE_SHOWN PERSON");
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', actor_id, subject_id, details) FROM core.history"))
        .containsExactly("%s %s {\"DEVICE\": \"TABLET\"}".formatted(staff.id(), pack));
    // Only its hash is stored.
    assertThat(helper.asAdministrator("SELECT t::text FROM core.access_grant t"))
        .hasSize(1)
        .noneMatch(row -> row.contains(code));

    clock.forward(Duration.ofSeconds(598));
    visitorIn(scan(null, code));
    assertThat(form).isEqualTo(shown);
  }

  @Test
  void onlyWhoIsSignedInGetsTheCode() {
    // An old tab, in which somebody else signed in meanwhile.
    assertRefused(
        postIn(
            session,
            staffPath("/form/code"),
            Map.of("typedBy", "someone@clinic.example", "device", "PHONE")),
        404,
        "not-found");
    assertRefused(
        postIn(session, staffPath("/form/code"), Map.of("device", "PHONE")), 400, "bad-request");
    // No device is taken for granted.
    assertRefused(
        postIn(session, staffPath("/form/code"), Map.of("typedBy", staff.email())),
        400,
        "bad-request");
    assertRefused(askForCode("OTHER"), 400, "bad-request");
    assertThat(grants()).isEmpty();
    assertThat(helper.history()).isEmpty();
  }

  /** In the own practice, with what belongs to the other one. */
  @Test
  void thePackOfAnotherPracticeDoesNotExist() {
    var own = pack;
    for (var other : List.of(both.other().signingPack().toString(), UUID.randomUUID() + "")) {
      pack = other;
      assertRefused(askForCode(), 404, "not-found");
      assertRefused(getIn(session, staffPath("/form")), 404, "not-found");
    }
    pack = own;
    assertThat(grants()).isEmpty();
  }

  /** NOT_CHECKED: also when somebody checked only a part. */
  @Test
  void aPracticeThatNobodyCheckedShowsNoCode() {
    helper.asAdministrator("DELETE FROM core.practice_check WHERE kind = 'ABN'");
    assertRefused(askForCode(), 403, "practice-not-checked");
    assertThat(stage()).isEqualTo("NOT_OPEN");
    assertThat(grants()).isEmpty();
  }

  /** The form shows what was checked, not what somebody typed since then. */
  @Test
  void theFormNamesThePracticeAsItWasChecked() {
    helper.asAdministrator(
        "UPDATE core.practice SET name = 'Changed Since' WHERE id = '%s'"
            .formatted(both.one().id()));
    assertNamesThePractice(look(read()));
  }

  private void assertNamesThePractice(Response answer) {
    answer
        .then()
        .body("says.intro", startsWith(both.one().name() + " would like to have"))
        .body(
            "says.know[-1]", endsWith("Please phone " + both.one().name() + " on (02) 5550 1199."));
  }

  /** Also the number: a new one that nobody has called yet is never on a form. */
  @Test
  void theFormSaysTheNumberThatWasCheckedLast() {
    helper.asAdministrator(
        """
        INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox, practice_id)
        SELECT gen_random_uuid(), version + 1, 'Changed Since', abn, '0255501177', reply_inbox,
          practice_id FROM core.practice_identity WHERE phone = '%s'\
        """
            .formatted(PRACTICE_PHONE));
    assertNamesThePractice(look(read()));
  }

  @Test
  void whatIsSignedOrEndedNeedsNoCode() {
    move(both.one().request().toString(), Status.READY_TO_SEND, null);
    helper.asAdministrator("TRUNCATE core.history");
    assertRefused(askForCode(), 409, "pack-signed");
    move(both.one().request().toString(), Status.CLOSED, ClosedReason.WITHDRAWN);
    move(second, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertRefused(askForCode(), 409, "pack-ended");
    assertThat(grants()).isEmpty();
  }

  @Test
  void oneFormHasSoManyCodesADay() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('signing-code.per-day', 20)");
    for (var count = 0; count < 20; count++) {
      showCode();
      clock.forward(Duration.ofSeconds(1));
    }
    var answer = askForCode();
    assertRefused(answer, 429, "code-limit");
    assertThat(answer.jsonPath().getString("nextAt")).startsWith("2026-12-25T01:00:00");
    // The last one still works.
    assertThat(stage()).isEqualTo("CODE_SHOWN");
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(1)));
    session = practices.sessionOf(staff);
    showCode();
  }

  // NEW_CODE

  @Test
  void aNewCodeEndsTheLastOneAndItsForm() {
    var first = showCode();
    var other = showCode();
    assertRefused(scan(null, first), 403, "link-refused");
    var visitor = visitorIn(scan(null, other));
    giveDate(visitor, RIGHT).then().statusCode(200);

    var third = showCode();
    assertIsOver(visitor);
    assertThat(sessions()).isEqualTo("0");
    progress()
        .then()
        .body("stage", equalTo("CODE_SHOWN"))
        .body("secondsLeft", equalTo(600))
        .body("form", not(equalTo(form)));
    assertThat(helper.history())
        .containsExactly(
            "SIGNING_CODE_SHOWN PERSON",
            "SIGNING_CODE_SHOWN PERSON",
            "SIGNING_OPENED VISITOR",
            "SIGNING_ENDED PERSON REPLACED",
            "SIGNING_CODE_SHOWN PERSON");
    visitorIn(scan(null, third));
  }

  /** Whichever of the two comes first, only the new code opens the form afterwards. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aNewCodeWhileTheTabletOpensTheLastOne(boolean scansFirst) throws Exception {
    var code = showCode();
    Callable<Response> scans = () -> scan(null, code);
    Callable<Response> shows = this::askForCode;
    var answers =
        scansFirst
            ? helper.whileLocked(PRACTICE_LOCK, scans, shows)
            : helper.whileLocked(PRACTICE_LOCK, shows, scans).reversed();
    var opened = answers.getFirst().get();
    var newer = codeIn(answers.getLast().get());
    if (scansFirst) {
      assertIsOver(visitorIn(opened));
    } else {
      assertRefused(opened, 403, "link-refused");
    }
    assertThat(sessions()).isEqualTo("0");
    visitorIn(scan(null, newer));
  }

  @Test
  void twoNewCodesAtOnceLeaveOneThatWorks() throws Exception {
    showCode();
    var works = new ArrayList<Integer>();
    for (var answer :
        helper.whileLocked(PRACTICE_LOCK, this::askForCode, this::askForCode, this::askForCode)) {
      works.add(scan(null, codeIn(answer.get())).statusCode());
    }
    assertThat(works).containsExactlyInAnyOrder(200, 403, 403);
  }

  // OPEN

  @Test
  void theTabletAsksOnlyForTheDateOfBirth() {
    var answer = scan(null, showCode());
    var visitor = visitorIn(answer);
    answer.then().body("secondsLeft", equalTo(300)).body("secondsUntilWarning", equalTo(240));
    assertThat(answer.getHeader("Set-Cookie"))
        .startsWith("__Host-visitor=")
        .contains("; Secure", "; HttpOnly", "; SameSite=Strict", "; Path=/")
        .doesNotContain("Domain", "Max-Age", "Expires");
    assertThat(answer.getHeader("Cache-Control")).contains("no-store");
    assertThat(answer.asString()).doesNotContain(visitor);
    assertNothingPrivate(answer);

    var now = look(visitor);
    now.then().statusCode(200).body("says", nullValue());
    assertNothingPrivate(now);
    stay(visitor).then().statusCode(200).body("says", nullValue());
    assertThat(stage()).isEqualTo("OPENED");
    // Nothing can be answered that nobody has seen.
    assertRefused(giveBack(visitor, 1, "NAME"), 403, "not-allowed");
    // Nobody read anything yet.
    assertThat(helper.history()).containsExactly("SIGNING_CODE_SHOWN PERSON");
    assertThat(helper.asAdministrator("SELECT t::text FROM core.visitor_session t"))
        .hasSize(1)
        .noneMatch(row -> row.contains(visitor));
  }

  /** A photographed code: only one of the two has the form, and Staff see that it was opened. */
  @Test
  void twoDevicesThatScanAtTheSameMoment() throws Exception {
    var code = showCode();
    var answers = helper.whileLocked(PRACTICE_LOCK, () -> scan(null, code), () -> scan(null, code));
    assertThat(statuses(answers)).containsExactlyInAnyOrder(200, 403);
    assertThat(sessions()).isEqualTo("1");
    assertRefused(scan(null, code), 403, "link-refused");
    assertThat(stage()).isEqualTo("OPENED");
  }

  private static List<Integer> statuses(List<Future<Response>> answers) throws Exception {
    var statuses = new ArrayList<Integer>();
    for (var answer : answers) {
      statuses.add(answer.get().statusCode());
    }
    return statuses;
  }

  // CODE_BAD

  @Test
  void codesThatOpenNothingAreNotToldApart() {
    var bodies = new ArrayList<String>();
    var used = showCode();
    visitorIn(scan(null, used));
    bodies.add(scan(null, used).asString());
    var replaced = showCode();
    clock.forward(Duration.ofSeconds(1));
    var expired = showCode();
    bodies.add(scan(null, replaced).asString());
    clock.forward(Duration.ofMinutes(10));
    bodies.add(scan(null, expired).asString());
    assertThat(stage()).isEqualTo("CODE_TOO_OLD");

    var live = showCode();
    practices.suspend(both.one());
    bodies.add(scan(null, live).asString());
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    helper.asAdministrator(
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF'");
    bodies.add(scan(null, live).asString());
    for (var invented : List.of("invented", "", "x".repeat(5000), "é\u200b", replaced + "=")) {
      var answer = scan(null, invented);
      assertRefused(answer, 403, "link-refused");
      assertThat(answer.getHeader("Set-Cookie")).isNull();
      bodies.add(answer.asString());
    }
    assertThat(bodies.stream().distinct()).hasSize(1);
    assertRefused(visit(null, "open", Map.of()), 400, "bad-request");
  }

  /** A practice that is suspended for a moment doesn't lose the code. */
  @Test
  void aRefusalDoesNotUseTheCodeUp() {
    var code = showCode();
    practices.suspend(both.one());
    assertRefused(scan(null, code), 403, "link-refused");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    visitorIn(scan(null, code));
  }

  /** Whoever scans anything wants to be rid of the form before. */
  @Test
  void anotherCodeEndsTheFormThatWasOpen() {
    var visitor = read();
    assertRefused(scan(visitor, "invented"), 403, "link-refused");
    assertIsOver(visitor);
    assertThat(stage()).isEqualTo("CLOSED");
    assertThat(helper.history()).last().isEqualTo("SIGNING_ENDED VISITOR OTHER_CODE");

    // And the form of another practice, on the same tablet.
    var theirs = practices.openForm(both.other());
    visitorIn(scan(theirs, showCode()));
    assertThat(
            helper.asAdministrator(
                "SELECT end_reason FROM core.access_grant WHERE practice_id = '%s'"
                    .formatted(both.other().id())))
        .containsExactly("OTHER_CODE");
  }

  /** The same browser scans the same picture again. Somebody else can hold the tablet by now. */
  @Test
  void theSameCodeInTheSameBrowserAsksForTheDateAgain() {
    var code = showCode();
    var visitor = visitorIn(scan(null, code));
    var opened = form;
    for (var count = 0; count < 4; count++) {
      giveDate(visitor, WRONG).then().statusCode(422);
    }
    // That is no way to more tries.
    assertThat(visitorIn(scan(visitor, code))).isEqualTo(visitor);
    assertThat(grants()).containsExactly("t 4");
    giveDate(visitor, RIGHT).then().statusCode(200);

    clock.forward(Duration.ofMinutes(4));
    var again = scan(visitor, code);
    again.then().body("secondsLeft", equalTo(300));
    assertNothingPrivate(again);
    assertThat(visitorIn(again)).isEqualTo(visitor);
    assertThat(form).isEqualTo(opened);
    look(visitor).then().statusCode(200).body("says", nullValue());
    assertThat(stage()).isEqualTo("OPENED");
    // Whoever gives the right date has all of them again.
    giveDate(visitor, WRONG).then().statusCode(422);
    giveDate(visitor, RIGHT).then().statusCode(200);

    // It is still used up everywhere else.
    assertRefused(scan(null, code), 403, "link-refused");
    assertRefused(scan(practices.openForm(both.other()), code), 403, "link-refused");
    look(visitor).then().statusCode(200).body("says.name", equalTo(NAME));
    // And when it can't go on, that ends it.
    practices.suspend(both.one());
    assertRefused(scan(visitor, code), 403, "link-refused");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    assertIsOver(visitor);
  }

  // BIRTH_WRONG

  @Test
  void afterFiveWrongDatesTheFormIsLocked() {
    var visitor = open();
    for (var count = 0; count < 4; count++) {
      assertRefused(giveDate(visitor, WRONG), 422, "birth-date-wrong");
      look(visitor).then().body("says", nullValue());
    }
    assertRefused(giveDate(visitor, WRONG), 409, "form-locked");
    assertIsOver(visitor);
    assertThat(stage()).isEqualTo("LOCKED");
    assertThat(helper.history())
        .containsExactly("SIGNING_CODE_SHOWN PERSON", "SIGNING_ENDED VISITOR WRONG_ANSWERS");
    // Until Staff show a new code.
    read();
  }

  /** The tries belong to the code, and a new one is needed whatever the device was. */
  @Test
  void afterFiveWrongDatesThePhoneIsLockedToo() {
    var visitor = visitorIn(scan(null, showCodeForThePhone()));
    for (var count = 0; count < 4; count++) {
      assertRefused(giveDate(visitor, WRONG), 422, "birth-date-wrong");
    }
    assertRefused(giveDate(visitor, WRONG), 409, "form-locked");
    assertIsOver(visitor);
    progress().then().body("stage", equalTo("LOCKED")).body("device", equalTo("PHONE"));
    readOnThePhone();
  }

  /** Somebody guessed. How often is said, and never what. */
  @Test
  void theHistoryCountsTheWrongDates() {
    var visitor = open();
    clock.forward(Duration.ofSeconds(1));
    for (var count = 0; count < 3; count++) {
      giveDate(visitor, WRONG).then().statusCode(422);
    }
    giveDate(visitor, "no date").then().statusCode(422);
    giveDate(visitor, RIGHT).then().statusCode(200);
    clock.forward(Duration.ofMinutes(5));
    // The page asks how far the form got too, and that notices it.
    assertThat(stage()).isEqualTo("TIMED_OUT");
    var timedOut = openRequest();
    timedOut
        .then()
        .body("history[0].event", equalTo("SIGNING_ENDED"))
        .body("history[0].formEnded", equalTo("TIMED_OUT"))
        .body("history[0].wrongDates", equalTo(3))
        .body("history[0].problem", nullValue())
        .body("history[0].closedReason", nullValue())
        .body("history[1].event", equalTo("SIGNING_OPENED"))
        .body("history[1].wrongDates", nullValue());

    clock.forward(Duration.ofSeconds(1));
    var other = open();
    clock.forward(Duration.ofSeconds(1));
    for (var count = 0; count < 5; count++) {
      giveDate(other, WRONG);
    }
    openRequest()
        .then()
        .body("history[0].event", equalTo("SIGNING_ENDED"))
        .body("history[0].formEnded", equalTo("WRONG_ANSWERS"))
        .body("history[0].wrongDates", equalTo(5));
  }

  private Response openRequest() {
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/requests/%s/open".formatted(both.one().id(), second),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer;
  }

  @Test
  void theFifthTryCanBeTheRightOne() {
    var visitor = open();
    for (var count = 0; count < 4; count++) {
      giveDate(visitor, WRONG).then().statusCode(422);
    }
    giveDate(visitor, RIGHT).then().statusCode(200).body("says.name", equalTo(NAME));
    // Nobody asks any more, so nothing is counted either.
    giveDate(visitor, WRONG).then().statusCode(200).body("says.name", equalTo(NAME));
    assertThat(grants()).containsExactly("t 5");
  }

  /** Each is counted before any is compared. */
  @Test
  void manyWrongDatesAtTheSameMomentAreNotOne() throws Exception {
    var visitor = open();
    @SuppressWarnings("unchecked")
    Callable<Response>[] tries =
        Stream.generate(() -> (Callable<Response>) () -> giveDate(visitor, WRONG))
            .limit(9)
            .toArray(Callable[]::new);
    var answers = helper.whileLocked("SELECT 1 FROM core.access_grant FOR UPDATE", tries);
    assertThat(statuses(answers))
        .allMatch(status -> List.of(401, 409, 422).contains(status))
        .filteredOn(status -> status == 422)
        .hasSizeLessThan(5);
    assertThat(grants()).containsExactly("t 5 WRONG_ANSWERS");
    assertIsOver(visitor);
  }

  /** A mistake of the fingers, which says nothing about who holds the tablet. */
  @ParameterizedTest
  @ValueSource(strings = {"", "soon", "31/2/1961", "23/4", "23/4/1961x"})
  void whatIsNoDateIsNoTry(String typed) {
    var visitor = open();
    assertRefused(giveDate(visitor, typed), 422, "not-a-date");
    assertThat(grants()).containsExactly("t 0");
  }

  // BIRTH_OK

  @ParameterizedTest
  @ValueSource(
      strings = {
        "23/4/1961",
        "23/04/1961",
        "23-4-1961",
        "23.04.1961",
        "23 4 1961",
        " 23/04/1961 ",
        "1961-04-23"
      })
  void theRightDateOpensTheFormHoweverItIsTyped(String typed) {
    var visitor = open();
    clock.forward(Duration.ofMinutes(2));
    var answer = giveDate(visitor, typed);
    answer
        .then()
        .statusCode(200)
        .body("secondsLeft", equalTo(300))
        .body("says.version", equalTo(1))
        .body("says.name", equalTo(NAME))
        .body("says.born", equalTo(BORN))
        .body("says.who", nullValue())
        .body("signsFor", nullValue())
        .body(
            "says.details.label",
            contains("Name", "Previous name", "Date of birth", "Phone", "Email"))
        .body("says.details.value", contains(NAME, PREVIOUS_NAME, BORN, "0491 570 156", EMAIL));
    assertNamesThePractice(answer);
    // Each names only its own Old Practice.
    assertThat(answer.jsonPath().getList("says.oldPractices", String.class))
        .satisfiesExactlyInAnyOrder(
            one ->
                assertThat(one)
                    .contains("Shared Invention " + both.one().directoryEntry(), NAME, BORN)
                    .doesNotContain(both.other().directoryEntry().toString()),
            other ->
                assertThat(other)
                    .contains("Shared Invention " + both.other().directoryEntry(), NAME, BORN)
                    .doesNotContain(both.one().directoryEntry().toString()));
    // What only the practice knows.
    assertThat(withoutIds(answer.asString())).doesNotContain("2027");
    assertThat(answer.asString())
        .doesNotContainIgnoringCase("appointment")
        .doesNotContain("QQQ-QQQ", second, "Invented note", both.one().note().toString());
    look(visitor).then().body("says", equalTo(answer.jsonPath().getMap("says")));
    assertThat(stage()).isEqualTo("READING");
    assertThat(helper.history())
        .containsExactly("SIGNING_CODE_SHOWN PERSON", "SIGNING_OPENED VISITOR");
  }

  /**
   * OTHERS of Story 5.5: no step of the signer shows a note of the practice, or that there is one.
   */
  @Test
  void theSignerNeverLearnsOfANote() {
    var with = everyAnswerOfTheSigner(true);
    assertThat(with)
        .hasSize(11)
        .allSatisfy(answer -> assertThat(answer).doesNotContain("Invented note"));
    assertThat(everyAnswerOfTheSigner(false)).isEqualTo(with);
  }

  /** From an empty system each time. What is random in them is left out. */
  private List<String> everyAnswerOfTheSigner(boolean withNotes) {
    var note = startAgain(withNotes);
    var helped = Map.of("helper", "Hal Helper");
    var answers = new ArrayList<Response>();
    answers.add(scan(null, showCode()));
    var visitor = visitorIn(answers.getFirst());
    answers.add(look(visitor));
    answers.add(stay(visitor));
    answers.add(giveDate(visitor, WRONG));
    answers.add(giveDate(visitor, RIGHT));
    answers.add(look(visitor));
    answers.add(visit(visitor, form + "/who", helped));
    answers.add(giveBack(visitor, 1, "NAME"));

    // Another one signs. Nobody can after it was given back.
    var before = List.copyOf(answers);
    var other = startAgain(withNotes);
    visitor = read();
    answers.add(visit(visitor, form + "/who", helped));
    var fingerprint = answers.getLast().jsonPath().getString("says.fingerprint");
    answers.add(
        visit(
            visitor,
            form + "/sign",
            Map.of(
                "helper",
                "Hal Helper",
                "fingerprint",
                fingerprint,
                "confirmed",
                true,
                "method",
                "TYPED",
                "typedName",
                NAME,
                "ticked",
                true)));
    answers.getLast().then().statusCode(204);
    answers.add(look(visitor));
    assertThat(before).allSatisfy(answer -> assertThat(answer.asString()).doesNotContain(note));
    assertThat(answers).allSatisfy(answer -> assertThat(answer.asString()).doesNotContain(other));
    return answers.stream().map(SigningFormsTest::withoutWhatIsRandom).toList();
  }

  /** Gives the ID of the note, which is there or not. */
  private String startAgain(boolean withNotes) {
    aPackForTwoOldPractices();
    practices.nothingIsSigned();
    if (!withNotes) {
      helper.asAdministrator("TRUNCATE transfers.request_note, transfers.request_note_deletion");
    }
    assertThat(helper.asAdministrator("SELECT id FROM transfers.request_note"))
        .hasSize(withNotes ? 2 : 0);
    return both.one().note().toString();
  }

  private static String withoutWhatIsRandom(Response answer) {
    var headers =
        answer.getHeaders().asList().stream()
            .filter(one -> !one.getName().equalsIgnoreCase("date"))
            .map(Object::toString)
            .sorted()
            .toList();
    return (answer.statusCode() + "\n" + headers + "\n" + answer.asString())
        .replaceAll("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", "ID")
        .replaceAll("\"fingerprint\":\"[^\"]+\"", "FINGERPRINT")
        .replaceAll("\"basis\":\"[0-9a-f]{64}\"", "BASIS")
        .replaceAll(SignInHelper.VISITOR + "=[^;]+", "COOKIE");
  }

  /** The first answer was lost on its way, so the tablet asks again. */
  @Test
  void theRightDateTwiceIsRecordedOnce() throws Exception {
    var visitor = open();
    var answers =
        helper.whileLocked(
            PRACTICE_LOCK, () -> giveDate(visitor, RIGHT), () -> giveDate(visitor, RIGHT));
    assertThat(statuses(answers)).containsExactly(200, 200);
    assertThat(helper.history())
        .containsExactly("SIGNING_CODE_SHOWN PERSON", "SIGNING_OPENED VISITOR");
  }

  /** An Old Practice that isn't asked any more isn't named. */
  @Test
  void onlyWhoIsStillAskedIsNamed() {
    move(second, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    look(read())
        .then()
        .body(
            "says.oldPractices",
            contains(containsString("Shared Invention " + both.one().directoryEntry())));
  }

  @Test
  void neitherTheHistoryNorAGrantKnowsAnythingAboutThePatient() {
    var visitor = open();
    giveDate(visitor, WRONG);
    giveDate(visitor, RIGHT);
    giveBack(visitor, 1, "NAME").then().statusCode(204);
    var all =
        helper.asAdministrator(
            """
            SELECT t::text FROM core.history t UNION ALL SELECT t::text FROM core.access_grant t
            UNION ALL SELECT t::text FROM core.visitor_session t\
            """);
    assertThat(withoutIds(String.join("\n", all)))
        .contains("SIGNING_RETURNED")
        .doesNotContain("Zo", EMAIL, PHONE, "1961", "Shared");
    // "Viewed by" is about the people of the practice.
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM transfers.request_opening WHERE practice_id = '%s'"
                    .formatted(both.one().id())))
        .containsExactly("1");
  }

  // NEXT_PERSON

  @Test
  void aPageWithoutAFormEndsWhatTheBrowserHadOpen() {
    var visitor = read();
    leave(null, null).then().statusCode(204);
    leave("invented", null).then().statusCode(204);
    look(visitor).then().statusCode(200);

    leave(visitor, null).then().statusCode(204);
    assertIsOver(visitor);
    leave(visitor, null).then().statusCode(204);
    assertThat(stage()).isEqualTo("CLOSED");
    assertThat(helper.history())
        .containsExactly(
            "SIGNING_CODE_SHOWN PERSON", "SIGNING_OPENED VISITOR", "SIGNING_ENDED VISITOR LEFT");
  }

  /** Both hold the same things, in the same order. So one waits, and neither fails. */
  @Test
  void leavingWhileTheRightDateIsOnItsWay() throws Exception {
    var visitor = open();
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.visitor_session FOR UPDATE",
            () -> giveDate(visitor, RIGHT),
            () -> leave(visitor, form));
    assertThat(statuses(answers)).containsExactly(200, 204);
    assertIsOver(visitor);
    assertThat(helper.history())
        .containsExactly(
            "SIGNING_CODE_SHOWN PERSON", "SIGNING_OPENED VISITOR", "SIGNING_ENDED VISITOR LEFT");
  }

  // SOMETHING_WRONG

  @ParameterizedTest
  @EnumSource(FormProblem.class)
  void whatIsWrongIsSaidToStaffAndNothingIsSigned(FormProblem problem) {
    var visitor = read();
    clock.forward(Duration.ofSeconds(1));
    giveBack(visitor, 1, problem.name()).then().statusCode(204);
    assertIsOver(visitor);
    progress()
        .then()
        .body("stage", equalTo("NOT_OPEN"))
        .body("correction", equalTo(problem.name()));
    assertThat(helper.history())
        .containsExactly(
            "SIGNING_CODE_SHOWN PERSON",
            "SIGNING_OPENED VISITOR",
            "SIGNING_RETURNED VISITOR " + problem);
    assertThat(
            helper.asAdministrator(
                """
                SELECT DISTINCT concat_ws(' ', status, version, signed_at) FROM transfers.request
                JOIN transfers.signing_pack p ON p.id = pack_id WHERE pack_id = '%s'\
                """
                    .formatted(pack)))
        .containsExactly("WAITING_FOR_SIGNATURE 1");
    // What it says stands in the History of the Request too.
    openRequest()
        .then()
        .body("history[0].event", equalTo("SIGNING_RETURNED"))
        .body("history[0].problem", equalTo(problem.name()))
        .body("history[0].formEnded", nullValue());
  }

  @Test
  void whatIsWrongStaysUntilSomebodyCorrectsItOrShowsTheFormAgain() {
    giveBack(read(), 1, "NAME").then().statusCode(204);
    // That doesn't stand on the form.
    changeAppointment(1);
    assertThat(correction()).isEqualTo("NAME");
    changed(2, "name", remember("Zoë Corrected-Reader"));
    assertThat(correction()).isNull();

    giveBack(read(), 3, "SOMETHING_ELSE").then().statusCode(204);
    assertThat(correction()).isEqualTo("SOMETHING_ELSE");
    showCode();
    assertThat(correction()).isNull();
  }

  /** A change of something else leaves it as it is. */
  @ParameterizedTest
  @CsvSource({
    "NAME, phone, name",
    "NAME, dateOfBirth, previousName",
    "DATE_OF_BIRTH, name, dateOfBirth",
    "OLD_PRACTICE, name, oldPractices",
    "SOMETHING_ELSE, appointment, phone",
  })
  void whatIsWrongStaysUntilThatPartIsCorrected(String problem, String other, String part) {
    var values =
        Map.of(
            "name", remember("Zoë Corrected-Reader"),
            "previousName", remember("Zoë Correctedly-Reader"),
            "dateOfBirth", "25/4/1961",
            "phone", remember("0491570157"),
            "appointment", "4/2/2027");
    giveBack(read(), 1, problem).then().statusCode(204);
    changed(1, other, values.get(other));
    assertThat(correction()).isEqualTo(problem);
    var version = 2;
    if ("oldPractices".equals(part)) {
      // The one that was closed is chosen again.
      move(second, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
      version++;
    }
    changed(version, other, values.get(other), part, values.get(part));
    assertThat(correction()).isNull();
  }

  @Test
  void onlyWhatThePatientSawCanBeWrong() {
    var visitor = read();
    changed(1, "phone", remember("0491570157"));
    assertRefused(giveBack(visitor, 1, "SOMETHING_ELSE"), 409, "pack-changed");
    look(visitor).then().statusCode(200).body("says.version", equalTo(2));
    assertRefused(giveBack(visitor, 2, "NOTHING"), 400, "bad-request");
    assertThat(correction()).isNull();
    giveBack(visitor, 2, "SOMETHING_ELSE").then().statusCode(204);
  }

  /** The press was sent twice. */
  @Test
  void aFormIsGivenBackOnce() throws Exception {
    var visitor = read();
    var answers =
        helper.whileLocked(
            PRACTICE_LOCK, () -> giveBack(visitor, 1, "NAME"), () -> giveBack(visitor, 1, "NAME"));
    assertThat(statuses(answers)).containsExactlyInAnyOrder(204, 401);
    assertThat(helper.history().stream().filter("SIGNING_RETURNED VISITOR NAME"::equals))
        .hasSize(1);
  }

  // IDLE

  @Test
  void theFormClosesAfterFiveMinutesWithoutAnything() {
    var visitor = read();
    clock.forward(Duration.ofMinutes(4));
    // The page asks by itself, which is no sign of a person.
    look(visitor).then().body("secondsLeft", equalTo(60)).body("secondsUntilWarning", equalTo(0));
    stay(visitor)
        .then()
        .body("secondsLeft", equalTo(300))
        .body("secondsUntilWarning", equalTo(240))
        .body("says.name", equalTo(NAME));

    clock.forward(Duration.ofMinutes(5).minusMillis(1));
    look(visitor).then().statusCode(200).body("secondsLeft", equalTo(1));
    clock.forward(Duration.ofMillis(1));
    assertIsOver(visitor);
    assertThat(stage()).isEqualTo("TIMED_OUT");
    assertThat(helper.history())
        .containsExactly(
            "SIGNING_CODE_SHOWN PERSON",
            "SIGNING_OPENED VISITOR",
            "SIGNING_ENDED VISITOR TIMED_OUT");
  }

  /** The tablet slept, or its battery is empty. */
  @Test
  void theHistorySaysWhenTheTimeWasOverHoweverLateItIsNoticed() {
    var visitor = read();
    clock.forward(Duration.ofHours(1));
    assertThat(stage()).isEqualTo("TIMED_OUT");
    assertThat(
            helper.asAdministrator(
                "SELECT happened_at FROM core.history WHERE type = 'SIGNING_ENDED'"))
        .containsExactly("2026-12-24 01:05:00+00");
    assertIsOver(visitor);
    assertThat(sessions()).isEqualTo("0");
  }

  /** "I need more time" came in time, but had to wait. */
  @Test
  void whatCameInTimeCounts() throws Exception {
    var visitor = open();
    clock.forward(Duration.ofMinutes(5).minusSeconds(1));
    helper
        .whileOneWaits(
            "SELECT 1 FROM core.visitor_session FOR UPDATE",
            () -> stay(visitor),
            () -> clock.forward(Duration.ofSeconds(2)))
        .then()
        .statusCode(200);
    look(visitor).then().statusCode(200).body("secondsLeft", equalTo(298));
    clock.forward(Duration.ofSeconds(298));
    assertIsOver(visitor);
  }

  /** By the time that was there before, it is over. But more of it was just being saved. */
  @Test
  void moreTimeThatIsSavedMeanwhileCounts() throws Exception {
    var visitor = read();
    clock.forward(Duration.ofMinutes(5));
    helper
        .whileItChanges(
            """
            SELECT 1 FROM core.access_grant FOR UPDATE;
            UPDATE core.visitor_session SET ends_at = ends_at + interval '1 minute'\
            """,
            () -> look(visitor))
        .then()
        .statusCode(200)
        .body("secondsLeft", equalTo(60));
  }

  /** The end is noticed by somebody else, who holds the grant, while it is on its way. */
  @Test
  void whatComesTooLateDoesNotOpenItAgain() throws Exception {
    var visitor = open();
    clock.forward(Duration.ofMinutes(5).minusSeconds(1));
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM core.access_grant FOR UPDATE",
            () -> stay(visitor),
            () -> clock.forward(Duration.ofSeconds(2)));
    assertRefused(answer, 401, "not-signed-in");
    assertIsOver(visitor);
    assertThat(stage()).isEqualTo("TIMED_OUT");
  }

  /** Whoever always touches the screen still can't keep it open for longer. */
  @Test
  void noFormIsOpenForLongerThanAnHour() {
    var visitor = read();
    for (var count = 0; count < 14; count++) {
      clock.forward(Duration.ofMinutes(4));
      if (count < 13) {
        stay(visitor)
            .then()
            .body("secondsLeft", equalTo(300))
            .body("secondsUntilWarning", equalTo(240))
            .body("canStay", equalTo(true));
      }
    }
    stay(visitor)
        .then()
        .statusCode(200)
        .body("secondsLeft", equalTo(240))
        .body("secondsUntilWarning", equalTo(180))
        .body("canStay", equalTo(false));
    clock.forward(Duration.ofMinutes(4).minusSeconds(1));
    stay(visitor).then().statusCode(200).body("secondsLeft", equalTo(1));
    clock.forward(Duration.ofSeconds(1));
    assertIsOver(visitor);
    assertThat(stage()).isEqualTo("TIMED_OUT");
  }

  @Test
  void thePlatformCanShortenTheTimes() {
    helper.asAdministrator(
        """
        INSERT INTO core.setting VALUES ('signing.tablet-idle', 2), ('signing.warning', 5),
          ('signing.longest', 15), ('signing.wrong-answers', 3)\
        """);
    var answer = scan(null, showCode());
    var visitor = visitorIn(answer);
    // The warning never takes more than half of the time.
    answer.then().body("secondsLeft", equalTo(120)).body("secondsUntilWarning", equalTo(60));
    for (var count = 0; count < 14; count++) {
      clock.forward(Duration.ofMinutes(1));
      stay(visitor).then().statusCode(200);
    }
    look(visitor).then().body("secondsLeft", equalTo(60)).body("canStay", equalTo(false));

    var other = open();
    assertRefused(giveDate(other, WRONG), 422, "birth-date-wrong");
    assertRefused(giveDate(other, WRONG), 422, "birth-date-wrong");
    assertRefused(giveDate(other, WRONG), 409, "form-locked");
  }

  @Test
  void aPracticeCanChooseItsOwnTimes() {
    helper.asAdministrator(
        """
        DELETE FROM core.practice_setting;
        INSERT INTO core.setting VALUES ('signing-code.length', 20), ('signing.tablet-idle', 10);
        INSERT INTO core.practice_setting (practice_id, key, value)
        VALUES ('%s', 'signing-code.length', 3)\
        """
            .formatted(both.one().id()));
    var answer = askForCode();
    answer.then().body("secondsLeft", equalTo(180));
    scan(null, codeIn(answer)).then().body("secondsLeft", equalTo(600));

    helper.asAdministrator(
        """
        UPDATE core.practice_setting SET value = 1000;
        INSERT INTO core.practice_setting (practice_id, key, value)
        VALUES ('%s', 'signing.tablet-idle', 2), ('%s', 'signing.warning', 2)\
        """
            .formatted(both.one().id(), both.one().id()));
    // One out of range counts for nothing, and neither does one that isn't the practice's to set.
    answer = askForCode();
    answer.then().body("secondsLeft", equalTo(1200));
    scan(null, codeIn(answer))
        .then()
        .body("secondsLeft", equalTo(600))
        .body("secondsUntilWarning", equalTo(540));
  }

  // CHANGED

  @Test
  void aChangeIsShownAtOnce() {
    var visitor = read();
    changed(1, "name", remember("Zoë Changed-Reader"));
    look(visitor)
        .then()
        .body("says.version", equalTo(2))
        .body("says.name", equalTo("Zoë Changed-Reader"));
    var before = look(visitor).jsonPath().getMap("says");
    changeAppointment(2);
    var after = new HashMap<>(look(visitor).jsonPath().getMap("says"));
    assertThat(after.put("version", 2)).isEqualTo(3);
    assertThat(after).isEqualTo(before);
  }

  /** Whoever gave the old one hasn't shown yet that it is their form. */
  @Test
  void anotherDateOfBirthIsAskedForAgain() {
    var visitor = open();
    giveDate(visitor, WRONG).then().statusCode(422);
    giveDate(visitor, RIGHT).then().statusCode(200);
    changed(1, "dateOfBirth", "24/4/1961");
    var now = look(visitor);
    now.then().statusCode(200).body("says", nullValue());
    assertNothingPrivate(now);
    assertRefused(giveBack(visitor, 2, "NAME"), 403, "not-allowed");
    assertThat(stage()).isEqualTo("OPENED");
    assertRefused(giveDate(visitor, RIGHT), 422, "birth-date-wrong");
    giveDate(visitor, WRONG).then().statusCode(200).body("says.version", equalTo(2));
    // They began again with the new question.
    assertThat(grants()).containsExactly("t 2");
  }

  /** Staff corrected what they had typed, after the Patient had tried the right one so often. */
  @Test
  void aCorrectedDateOfBirthGivesNewTries() {
    var visitor = open();
    for (var count = 0; count < 4; count++) {
      assertRefused(giveDate(visitor, "25/4/1961"), 422, "birth-date-wrong");
    }
    giveDate(visitor, RIGHT).then().statusCode(200);
    changed(1, "dateOfBirth", "24/4/1961");
    giveDate(visitor, WRONG).then().statusCode(200).body("says.version", equalTo(2));

    // Also when nobody had given the right one yet.
    var other = open();
    for (var count = 0; count < 4; count++) {
      assertRefused(giveDate(other, "25/4/1961"), 422, "birth-date-wrong");
    }
    changed(2, "dateOfBirth", RIGHT);
    assertRefused(giveDate(other, WRONG), 422, "birth-date-wrong");
    giveDate(other, RIGHT).then().statusCode(200);
  }

  /** The old date was on its way when Staff corrected it. */
  @Test
  void theOldDateDoesNotOpenTheCorrectedForm() throws Exception {
    var visitor = open();
    var answer =
        helper.whileItChanges(
            """
            SELECT 1 FROM core.practice FOR UPDATE;
            UPDATE transfers.signing_pack SET date_of_birth = '1961-04-24', version = 2
            WHERE id = '%s'\
            """
                .formatted(pack),
            () -> giveDate(visitor, RIGHT));
    assertRefused(answer, 422, "birth-date-wrong");
    look(visitor).then().body("says", nullValue());
  }

  // CLOSED

  @Test
  void aClosedRequestClosesTheForm() {
    var visitor = read();
    move(second, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    look(visitor).then().statusCode(200).body("says.oldPractices.size()", equalTo(1));
    move(both.one().request().toString(), Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertIsOver(visitor);
    assertThat(stage()).isEqualTo("CLOSED");
  }

  /** Before the tablet asks, or when nobody scanned it. */
  @Test
  void staffSeeAtOnceThatAClosedRequestHasNoForm() {
    showCode();
    move(second, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertThat(stage()).isEqualTo("CODE_SHOWN");
    move(both.one().request().toString(), Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    progress().then().body("stage", equalTo("CLOSED")).body("secondsLeft", nullValue());
  }

  /** Whoever hasn't given the right date can be anybody, and doesn't learn why. */
  @Test
  void onlyWhoeverMayReadTheFormLearnsWhyItCannotGoOn() {
    var visitor = open();
    practices.suspend(both.one());
    assertRefused(look(visitor), 403, "not-possible-now");
    assertRefused(stay(visitor), 403, "not-possible-now");
    assertRefused(giveDate(visitor, RIGHT), 403, "not-possible-now");
    assertRefused(giveBack(visitor, 1, "NAME"), 403, "not-allowed");
  }

  @Test
  void aSuspendedPracticeShowsNothing() {
    var visitor = read();
    practices.suspend(both.one());
    assertRefused(look(visitor), 403, "practice-suspended");
    assertRefused(stay(visitor), 403, "practice-suspended");
    assertRefused(giveDate(visitor, RIGHT), 403, "practice-suspended");
    assertRefused(giveBack(visitor, 1, "NAME"), 403, "practice-suspended");
    // Leaving works in every condition.
    leave(visitor, null).then().statusCode(204);
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    assertIsOver(visitor);
  }

  /** The gate had let the request in, and then the practice was suspended. */
  @Test
  void aPracticeThatIsSuspendedWhileTheAnswerWaits() throws Exception {
    var visitor = open();
    var suspends =
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'".formatted(both.one().id());
    assertRefused(
        helper.whileItChanges(suspends, () -> giveDate(visitor, RIGHT)), 403, "not-possible-now");
    assertThat(helper.history()).containsExactly("SIGNING_CODE_SHOWN PERSON");

    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    var code = showCode();
    assertRefused(helper.whileItChanges(suspends, () -> scan(null, code)), 403, "link-refused");
    assertThat(sessions()).isEqualTo("0");
  }

  /** Signed or withdrawn while the visitor's answer was on its way. */
  @Test
  void aFormThatCannotGoOnTakesNoAnswer() throws Exception {
    var visitor = read();
    var answer =
        helper.whileItChanges(
            """
            SELECT 1 FROM core.practice FOR UPDATE;
            UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN'
            WHERE pack_id = '%s'\
            """
                .formatted(pack),
            () -> giveBack(visitor, 1, "NAME"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(correction()).isNull();
  }

  // OTHER_GRANT

  @Test
  void aFormThatThisBrowserDidNotOpenDoesNotExist() {
    var visitor = read();
    var own = form;
    practices.openForm(both.other());
    var theirs =
        helper
            .asAdministrator(
                "SELECT id FROM core.access_grant WHERE practice_id = '%s'"
                    .formatted(both.other().id()))
            .getFirst();
    for (var other : List.of(theirs, pack, UUID.randomUUID().toString())) {
      form = other;
      assertRefused(look(visitor), 404, "not-found");
      assertRefused(stay(visitor), 404, "not-found");
      assertRefused(giveDate(visitor, RIGHT), 404, "not-found");
      assertRefused(giveBack(visitor, 1, "NAME"), 404, "not-found");
    }
    form = own;
    look(visitor).then().statusCode(200);
  }

  /** An old tab keeps the ID that it had, and the cookie in the same browser is another one now. */
  @Test
  void anOldPageCanNeitherSeeNorCloseWhatWasOpenedLater() {
    var before = open();
    var old = form;
    var now = visitorIn(scan(before, showCode()));
    giveDate(now, RIGHT).then().statusCode(200);
    var newer = form;
    assertThat(newer).isNotEqualTo(old);
    form = old;
    assertRefused(look(now), 404, "not-found");
    assertRefused(stay(now), 404, "not-found");
    assertRefused(giveDate(now, RIGHT), 404, "not-found");
    assertRefused(giveBack(now, 1, "NAME"), 404, "not-found");
    leave(now, old).then().statusCode(204);
    form = newer;
    look(now).then().statusCode(200).body("says.name", equalTo(NAME));
    leave(now, newer).then().statusCode(204);
    assertIsOver(now);
  }

  /** Nothing else was saved, and the same works later. But the try stays counted. */
  @Test
  void whoWaitsTooLongIsAskedToTryAgain() throws SQLException {
    var visitor = open();
    helper.whileHeld(
        PRACTICE_LOCK,
        () -> {
          assertRefused(askForCode(), 503, "temporarily-unavailable");
          assertRefused(giveDate(visitor, RIGHT), 503, "temporarily-unavailable");
        });
    assertThat(grants()).containsExactly("t 1");
    giveDate(visitor, RIGHT).then().statusCode(200);
    assertThat(grants()).containsExactly("t 2");
  }

  /** Also the calls that only end something, or ask whose session it is. */
  @Test
  void noCallWaitsLongForWhatSomebodyHolds() throws SQLException {
    var visitor = read();
    helper.whileHeld(
        "SELECT 1 FROM core.access_grant FOR UPDATE",
        () -> {
          assertRefused(leave(visitor, form), 503, "temporarily-unavailable");
          assertRefused(scan(visitor, "invented"), 503, "temporarily-unavailable");
          assertRefused(stay(visitor), 503, "temporarily-unavailable");
        });
    look(visitor).then().statusCode(200);
  }

  // ACCESS_ENDED

  /** Whoever was thrown out can still hold a tablet with a form, or a photo of the code. */
  @ParameterizedTest
  @ValueSource(strings = {"removal", "reset", "role"})
  void whatSomebodyOpenedEndsWithTheirAccess(String how) {
    var admin = practices.sessionOf(practices.person(both.one(), "PRACTICE_ADMIN"));
    var visitor = read();
    var path = "/api/staff/practices/%s/team/people/%s".formatted(both.one().id(), staff.id());
    var answer =
        switch (how) {
          case "removal" -> SignInHelper.deleteIn(admin, path);
          case "reset" ->
              postIn(admin, path + "/reset", Map.of("timesSent", timesSent(), "open", false));
          default -> postIn(admin, path + "/role", Map.of("role", "PRACTICE_ADMIN"));
        };
    assertThat(answer.statusCode()).isIn(200, 204);
    assertIsOver(visitor);
    assertThat(sessions()).isEqualTo("0");
    session = admin;
    assertThat(stage()).isEqualTo("CLOSED");
    assertThat(helper.history()).contains("SIGNING_ENDED PERSON ACCESS_ENDED");
  }

  private int timesSent() {
    return Integer.parseInt(
        helper
            .asAdministrator(
                "SELECT reset_links FROM core.person WHERE id = '%s'".formatted(staff.id()))
            .getFirst());
  }

  /** And a code that nobody has scanned yet. What others showed goes on. */
  @Test
  void aCodeEndsWithTheAccessOfWhoeverShowedIt() {
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    var adminSession = practices.sessionOf(admin);
    var code = showCode();
    var path = "/api/staff/practices/%s/team/people/%s".formatted(both.one().id(), staff.id());
    assertThat(SignInHelper.deleteIn(adminSession, path).statusCode()).isIn(200, 204);
    assertRefused(scan(null, code), 403, "link-refused");
    session = adminSession;
    assertThat(stage()).isEqualTo("NOT_OPEN");
    assertThat(helper.history()).noneMatch(entry -> entry.contains("SIGNING_ENDED"));
  }

  @Test
  void whatOthersOpenedStays() {
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    var adminSession = practices.sessionOf(admin);
    var opened =
        postIn(
            adminSession,
            staffPath("/form/code"),
            Map.of("typedBy", admin.email(), "device", "PHONE"));
    var visitor = visitorIn(scan(null, codeIn(opened)));
    var path = "/api/staff/practices/%s/team/people/%s".formatted(both.one().id(), staff.id());
    assertThat(SignInHelper.deleteIn(adminSession, path).statusCode()).isIn(200, 204);
    giveDate(visitor, RIGHT).then().statusCode(200);
  }

  // The own phone (Story 2.6). What isn't here is the same code as above.

  /** PHONE_CODE. Everything that is recorded says the device. */
  @Test
  void aCodeForThePhoneOpensTheSameFormThere() {
    var answer = askForCode("PHONE");
    answer.then().body("secondsLeft", equalTo(600));
    progress().then().body("stage", equalTo("CODE_SHOWN")).body("device", equalTo("PHONE"));
    clock.forward(Duration.ofMinutes(10).minusSeconds(1));
    var opened = scan(null, codeIn(answer));
    opened
        .then()
        .body("device", equalTo("PHONE"))
        .body("secondsLeft", equalTo(1800))
        .body("secondsUntilWarning", equalTo(1740));
    assertNothingPrivate(opened);
    var visitor = visitorIn(opened);
    look(visitor).then().statusCode(200).body("says", nullValue());
    progress().then().body("stage", equalTo("OPENED")).body("device", equalTo("PHONE"));
    giveDate(visitor, RIGHT).then().statusCode(200).body("says.name", equalTo(NAME));
    progress().then().body("stage", equalTo("READING")).body("device", equalTo("PHONE"));
    giveBack(visitor, 1, "NAME").then().statusCode(204);
    assertThat(correction()).isEqualTo("NAME");
    assertThat(devices())
        .containsExactly(
            "SIGNING_CODE_SHOWN PHONE", "SIGNING_OPENED PHONE", "SIGNING_RETURNED PHONE");
    openRequest()
        .then()
        .body("history[0].device", equalTo("PHONE"))
        .body("history[1].device", equalTo("PHONE"))
        .body("history[2].device", equalTo("PHONE"));
  }

  private List<String> devices() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, details ->> 'DEVICE') FROM core.history
        WHERE type LIKE 'SIGNING%' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  /** From before there were phones. A later release can know more devices. */
  @Test
  void anOldEntryIsAboutTheTablet() {
    var visitor = open();
    clock.forward(Duration.ofSeconds(1));
    giveDate(visitor, RIGHT).then().statusCode(200);
    helper.asAdministrator("UPDATE core.history SET details = details - 'DEVICE'");
    openRequest()
        .then()
        .body("history[0].event", equalTo("SIGNING_OPENED"))
        .body("history[0].device", equalTo("TABLET"))
        .body("history[1].device", equalTo("TABLET"));
    helper.asAdministrator(
        "UPDATE core.history SET details = '{\"DEVICE\": \"LATER\"}' WHERE type = 'SIGNING_OPENED'");
    openRequest().then().body("history[0].device", nullValue());
    helper.asAdministrator("UPDATE core.history SET type = 'SIGNED_FORM_OPENED', details = '{}'");
    openRequest().then().body("history[0].device", nullValue());
  }

  /** CODE_BAD, with the same words as for a tablet. */
  @Test
  void codesForThePhoneThatOpenNothingAreNotToldApart() {
    var bodies = new ArrayList<String>();
    bodies.add(scan(null, "invented").asString());
    var used = showCodeForThePhone();
    visitorIn(scan(null, used));
    // The camera opened it in one browser, and somebody goes on in another one.
    bodies.add(scan(null, used).asString());
    var replaced = showCodeForThePhone();
    clock.forward(Duration.ofSeconds(1));
    var expired = showCodeForThePhone();
    bodies.add(scan(null, replaced).asString());
    clock.forward(Duration.ofMinutes(10));
    bodies.add(scan(null, expired).asString());
    assertThat(bodies.stream().distinct()).hasSize(1);
    assertThat(bodies.getFirst()).contains("link-refused");
    progress().then().body("stage", equalTo("CODE_TOO_OLD")).body("device", equalTo("PHONE"));
  }

  /** TABLET_THEN_PHONE, and the other way round. */
  @ParameterizedTest
  @CsvSource({"TABLET,PHONE", "PHONE,TABLET"})
  void aCodeForTheOtherDeviceEndsTheLastOneAndItsForm(String before, String after) {
    var unused = codeIn(askForCode(before));
    var used = codeIn(askForCode(after));
    assertRefused(scan(null, unused), 403, "link-refused");
    var visitor = visitorIn(scan(null, used));
    giveDate(visitor, RIGHT).then().statusCode(200);

    var last = codeIn(askForCode(before));
    assertIsOver(visitor);
    assertThat(sessions()).isEqualTo("0");
    assertRefused(scan(null, used), 403, "link-refused");
    progress().then().body("stage", equalTo("CODE_SHOWN")).body("device", equalTo(before));
    assertThat(devices())
        .containsExactly(
            "SIGNING_CODE_SHOWN " + before,
            "SIGNING_CODE_SHOWN " + after,
            "SIGNING_OPENED " + after,
            "SIGNING_ENDED " + after,
            "SIGNING_CODE_SHOWN " + before);
    scan(null, last).then().statusCode(200).body("device", equalTo(before));
  }

  @Test
  void codesForBothDevicesAtOnceLeaveOneThatWorks() throws Exception {
    var works = new ArrayList<Integer>();
    for (var answer :
        helper.whileLocked(PRACTICE_LOCK, () -> askForCode("PHONE"), () -> askForCode("TABLET"))) {
      works.add(scan(null, codeIn(answer.get())).statusCode());
    }
    assertThat(works).containsExactlyInAnyOrder(200, 403);
  }

  @Test
  void theCodesForBothDevicesCountTogether() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('signing-code.per-day', 20)");
    for (var count = 0; count < 10; count++) {
      showCode();
      showCodeForThePhone();
    }
    assertRefused(askForCode("PHONE"), 429, "code-limit");
    assertRefused(askForCode("TABLET"), 429, "code-limit");
  }

  /** REPLACES: the form of another practice, which this phone had open. */
  @Test
  void aCodeOnThePhoneEndsWhatItsBrowserHadOpen() {
    var theirs = practices.openForm(both.other());
    var visitor = visitorIn(scan(theirs, showCodeForThePhone()));
    assertRefused(look(theirs, both.other().openForm().toString()), 401, "not-signed-in");
    look(visitor).then().statusCode(200);
    assertThat(sessions()).isEqualTo("1");
  }

  /** The address is opened twice in the same browser, for example by its preview. */
  @Test
  void theSameCodeTwiceInOnePhoneAsksForTheDateAgain() {
    var code = showCodeForThePhone();
    var visitor = visitorIn(scan(null, code));
    giveDate(visitor, RIGHT).then().statusCode(200);
    var again = scan(visitor, code);
    again.then().statusCode(200).body("device", equalTo("PHONE"));
    assertThat(visitorIn(again)).isEqualTo(visitor);
    look(visitor).then().statusCode(200).body("says", nullValue());
    giveDate(visitor, RIGHT).then().statusCode(200).body("says.name", equalTo(NAME));
  }

  /** IDLE and SLEPT. */
  @Test
  void theFormOnThePhoneClosesAfterThirtyMinutesWithoutAnything() {
    var visitor = readOnThePhone();
    clock.forward(Duration.ofMinutes(10));
    look(visitor).then().statusCode(200).body("says.name", equalTo(NAME));
    clock.forward(Duration.ofMinutes(19));
    look(visitor).then().body("secondsLeft", equalTo(60)).body("secondsUntilWarning", equalTo(0));
    stay(visitor)
        .then()
        .body("secondsLeft", equalTo(1800))
        .body("secondsUntilWarning", equalTo(1740))
        .body("canStay", equalTo(true));
    clock.forward(Duration.ofMinutes(30).minusMillis(1));
    look(visitor).then().statusCode(200);
    clock.forward(Duration.ofMillis(1));
    assertIsOver(visitor);
    progress().then().body("stage", equalTo("TIMED_OUT")).body("device", equalTo("PHONE"));
    assertThat(helper.history()).last().isEqualTo("SIGNING_ENDED VISITOR TIMED_OUT");

    // It slept for longer than that, and nobody asked meanwhile.
    var slept = readOnThePhone();
    clock.forward(Duration.ofMinutes(40));
    assertIsOver(slept);
  }

  @Test
  void theFormOnThePhoneIsNotOpenForLongerThanAnHourEither() {
    var visitor = readOnThePhone();
    clock.forward(Duration.ofMinutes(29));
    stay(visitor).then().body("secondsLeft", equalTo(1800)).body("canStay", equalTo(true));
    clock.forward(Duration.ofMinutes(29));
    stay(visitor).then().body("secondsLeft", equalTo(120)).body("canStay", equalTo(false));
    clock.forward(Duration.ofMinutes(2));
    assertIsOver(visitor);
  }

  /** The longest time counts from the start, also when it is shorter than the one of the phone. */
  @Test
  void theLongestTimeAlsoLimitsThePhone() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('signing.longest', 15)");
    var opened = scan(null, showCodeForThePhone());
    opened.then().body("secondsLeft", equalTo(900)).body("canStay", equalTo(false));
    var visitor = visitorIn(opened);
    clock.forward(Duration.ofMinutes(14));
    stay(visitor).then().body("secondsLeft", equalTo(60)).body("canStay", equalTo(false));
    clock.forward(Duration.ofMinutes(1));
    assertIsOver(visitor);
  }

  /** The time without activity is the only one that the devices don't share. */
  @Test
  void thePlatformSetsTheTimeOfThePhoneAlone() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('signing.phone-idle', 10)");
    scan(null, showCodeForThePhone()).then().body("secondsLeft", equalTo(600));
    scan(null, showCode())
        .then()
        .body("secondsLeft", equalTo(300))
        .body("device", equalTo("TABLET"));
    // One out of range counts for nothing.
    helper.asAdministrator("UPDATE core.setting SET value = 61");
    scan(null, showCodeForThePhone()).then().body("secondsLeft", equalTo(1800));
  }
}
