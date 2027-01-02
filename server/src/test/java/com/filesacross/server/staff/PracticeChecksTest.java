package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.deleteIn;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.signin.Sessions;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** FR-1: whether a practice is genuine, and what happens when it changes afterwards. */
@ServerTest
class PracticeChecksTest {

  private static final String PHONE = remember("0255501234");
  private static final String OTHER_PHONE = remember("0255505678");
  private static final String INBOX = remember("replies@clinic.example");
  private static final String OTHER_INBOX = remember("front.desk@clinic.example");
  private static final String REGISTER_NAME = remember("Invented Register Name Pty Ltd");
  private static final String LISTING = "https://listing.example/invented";

  /** While another transaction holds it, every change of the practice waits. */
  private static final String LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Sessions sessions;
  @Inject Gate gate;
  @Inject EmailWorker worker;

  private Both both;
  private Practice practice;
  private String superAdmin;
  private String admin;

  @BeforeEach
  void aPracticeThatIsReady() {
    helper.startEmpty();
    superAdmin = helper.signedIn(helper.account());
    both = practices.add();
    practice = both.one();
    admin = practices.sessionOf(practice, "PRACTICE_ADMIN", null);
    helper.asAdministrator("TRUNCATE core.practice_identity, core.practice_check, core.email");
    helper.asAdministrator(
        "DELETE FROM core.reply_inbox WHERE practice_id = '%s'".formatted(practice.id()));
    saveDetails(Map.of()).then().statusCode(200);
    confirmInbox(INBOX);
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator("TRUNCATE core.email");
    forward();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** So that what comes next is newer. */
  private void forward() {
    clock.forward(Duration.ofMinutes(1));
  }

  private String path(String what) {
    return "/api/staff/practices/%s%s".formatted(practice.id(), what);
  }

  // What the Practice Admin does

  private JsonPath details() {
    var answer = getIn(admin, path("/details"));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** Everything that the page shows now, except for these. */
  private Response saveDetails(Map<String, Object> changed) {
    var form = new HashMap<String, Object>();
    form.put("version", details().getInt("version"));
    form.put("name", practice.name());
    form.put("phone", PHONE);
    form.put("software", "Invented Software");
    form.put("colour", "#5b3cc4");
    form.put("state", "NSW");
    form.put("timeZone", "Australia/Sydney");
    form.putAll(changed);
    return postIn(admin, path("/details"), form);
  }

  private void confirmInbox(String address) {
    var body = new HashMap<String, Object>();
    body.put("address", address);
    body.put("seen", details().getString("replyInbox.id"));
    var olderCodes = codesTo(address);
    var saved = postIn(admin, path("/reply-inbox"), body);
    saved.then().statusCode(200);
    worker.sendDue();
    var code =
        codesTo(address).stream()
            .filter(sent -> !olderCodes.contains(sent))
            .findFirst()
            .orElseThrow();
    postIn(
            admin,
            path("/reply-inbox/confirm"),
            Map.of("inbox", saved.jsonPath().getString("newReplyInbox.id"), "code", code))
        .then()
        .statusCode(200)
        .body("replyInbox.address", equalTo(address));
  }

  private static List<String> codesTo(String address) {
    return SentEmails.all().stream()
        .filter(email -> email.to().equals(address))
        .map(SentEmails::codeIn)
        .toList();
  }

  // What the Super Admin does

  private JsonPath page() {
    var answer = getIn(superAdmin, path("/checks"));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private JsonPath inList() {
    var answer = getIn(superAdmin, "/api/staff/practices");
    answer.then().statusCode(200);
    return answer.jsonPath().setRootPath("practices.find { it.id == '" + practice.id() + "' }");
  }

  /** A check with everything in order, as on a page that was opened just now. */
  private Map<String, Object> form(PracticeCheck kind) {
    var page = page();
    var form = new HashMap<String, Object>();
    form.put("version", page.getInt("version"));
    Integer recorded = page.get("checks.find { it.kind == '" + kind + "' }?.timesRecorded");
    form.put("timesRecorded", recorded == null ? 0 : recorded);
    switch (kind) {
      case ABN -> {
        form.put("registerName", REGISTER_NAME);
        form.put("confirmed", true);
      }
      case LISTING -> {
        form.put("address", LISTING);
        form.put("confirmed", true);
      }
      case CALL -> {
        form.put("numberCalled", page.getString("details.phone"));
        form.put("practiceAdmin", practice.practiceAdmin());
        form.put("practiceAdminConfirmed", true);
        form.put("replyInboxConfirmed", true);
      }
    }
    return form;
  }

  private Map<String, Object> formWith(PracticeCheck kind, String what, Object value) {
    var form = form(kind);
    form.put(what, value);
    return form;
  }

  private Response record(String session, PracticeCheck kind, Map<String, Object> form) {
    return postIn(session, path("/checks/" + nameInPath(kind)), form);
  }

  private Response record(PracticeCheck kind, Map<String, Object> form) {
    return record(superAdmin, kind, form);
  }

  private void check(PracticeCheck... kinds) {
    for (var kind : kinds) {
      record(kind, form(kind)).then().statusCode(200);
    }
  }

  private void checkEverything() {
    check(PracticeCheck.values());
    assertThat(sending()).isEqualTo(Decision.ALLOWED);
  }

  /** What the gate says now to somebody of the practice who wants to send a Request. */
  private Decision sending() {
    return gate.decide(personOfPractice(), Action.SEND_REQUEST);
  }

  private Caller.Person personOfPractice() {
    var staff = practices.sessionOf(practice, "STAFF", null);
    return (Caller.Person) sessions.find(staff).orElseThrow().caller();
  }

  /** What is stored of the checks and the checked details. */
  private List<String> stored() {
    var rows =
        new ArrayList<>(
            helper.asAdministrator("SELECT c::text FROM core.practice_check c ORDER BY 1"));
    rows.addAll(helper.asAdministrator("SELECT i::text FROM core.practice_identity i ORDER BY 1"));
    return rows;
  }

  private void assertRefused(
      PracticeCheck kind, Map<String, Object> form, int status, String code, String... wrong) {
    var before = stored();
    var history = helper.history();
    var answer = record(kind, form);
    answer.then().statusCode(status).body("code", equalTo(code));
    if (wrong.length > 0) {
      answer.then().body("wrong", contains(wrong));
    }
    assertThat(stored()).isEqualTo(before);
    assertThat(helper.history()).isEqualTo(history);
  }

  private String superAdminId() {
    return helper
        .asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'")
        .getFirst();
  }

  // READY

  @Test
  void aPracticeWithEverythingIsReadyToCheck() {
    assertThat(inList().getString("check")).isEqualTo("READY");
    assertThat(inList().getList("checks")).isEmpty();
    assertThat(inList().getBoolean("changedSinceCheck")).isFalse();

    getIn(superAdmin, path("/checks"))
        .then()
        .statusCode(200)
        .body("check", equalTo("READY"))
        .body("missing", empty())
        .body("checks", empty())
        .body("lastChecked", nullValue())
        .body("details.name", equalTo(practice.name()))
        .body("details.abn", equalTo(TwoPractices.ABN))
        .body("details.phone", equalTo(PHONE))
        .body("details.replyInbox", equalTo(INBOX))
        .body("practiceAdmins.id", contains(practice.practiceAdmin().toString()));
    assertThat(sending()).isEqualTo(Decision.PRACTICE_NOT_CHECKED);
  }

  /** The list asks the database and the page asks the checklist, so both are compared. */
  @ParameterizedTest
  @CsvSource({
    "phone, PHONE",
    "software, SOFTWARE",
    "colour, COLOUR",
    "state, STATE",
    // There is no state without a time zone.
    "'state, time_zone', STATE TIME_ZONE",
    "replyInbox, REPLY_INBOX"
  })
  void withSomethingMissingItIsNotReady(String field, String missing) {
    var forms = new HashMap<PracticeCheck, Map<String, Object>>();
    for (var kind : PracticeCheck.values()) {
      forms.put(kind, form(kind));
    }
    if (field.equals("replyInbox")) {
      helper.asAdministrator(
          "DELETE FROM core.reply_inbox WHERE practice_id = '%s'".formatted(practice.id()));
    } else {
      // Without the page, so that nothing else changes.
      helper.asAdministrator(
          "UPDATE core.practice SET (%s) = (SELECT %s) WHERE id = '%s'"
              .formatted(field, field.replaceAll("\\w+", "NULL"), practice.id()));
    }

    assertThat(inList().getString("check")).isEqualTo("NOT_CHECKED");
    assertThat(page().getString("check")).isEqualTo("NOT_CHECKED");
    assertThat(page().getList("missing", String.class)).containsExactly(missing.split(" "));
    // The phone number and the Reply Inbox belong to what is checked, so they get a new version.
    var changed = !page().get("version").equals(forms.get(PracticeCheck.ABN).get("version"));
    assertThat(changed).isEqualTo(missing.equals("PHONE") || missing.equals("REPLY_INBOX"));
    forms.forEach((kind, form) -> {
      if (changed) {
        assertRefused(kind, form, 409, "details-changed");
        form.put("version", page().getInt("version"));
      }
      assertRefused(kind, form, 409, "practice-not-ready");
    });
  }

  // PARTLY and CHECKED

  /** Each of the eight combinations, stored and then read by the gate. */
  @ParameterizedTest
  @CsvSource({
    "false, false, false",
    "true, false, false",
    "false, true, false",
    "false, false, true",
    "true, true, false",
    "true, false, true",
    "false, true, true",
    "true, true, true"
  })
  void onlyAllThreeChecksLetThePracticeSend(boolean abn, boolean listing, boolean call) {
    var recorded = new ArrayList<PracticeCheck>();
    if (call) {
      recorded.add(PracticeCheck.CALL);
    }
    if (listing) {
      recorded.add(PracticeCheck.LISTING);
    }
    if (abn) {
      recorded.add(PracticeCheck.ABN);
    }
    check(recorded.toArray(PracticeCheck[]::new));

    var isChecked = recorded.size() == 3;
    assertThat(sending()).isEqualTo(isChecked ? Decision.ALLOWED : Decision.PRACTICE_NOT_CHECKED);
    var state = personOfPractice().practice();
    assertThat(state.checks()).containsExactlyInAnyOrderElementsOf(recorded);
    assertThat(state.missingChecks()).hasSize(3 - recorded.size());
    assertThat(inList().getString("check")).isEqualTo(isChecked ? "CHECKED" : "READY");
    assertThat(inList().getList("checks.kind", String.class))
        .containsExactlyInAnyOrderElementsOf(recorded.stream().map(Enum::name).toList());
    assertThat(page().getString("check")).isEqualTo(isChecked ? "CHECKED" : "READY");
    // Nothing of it belongs to the other practice.
    assertThat(
            getIn(superAdmin, "/api/staff/practices")
                .jsonPath()
                .getList("practices.find { it.id == '" + both.other().id() + "' }.checks"))
        .isEmpty();
  }

  @Test
  void eachCheckSaysWhoDidItAndWhen() {
    helper.asAdministrator("UPDATE core.person SET name = 'Robin' WHERE role = 'SUPER_ADMIN'");
    var moments = new ArrayList<String>();
    for (var kind : PracticeCheck.values()) {
      forward();
      moments.add(clock.instant().toString());
      check(kind);
    }

    for (var where : List.of(inList(), page())) {
      assertThat(where.getList("checks.kind", String.class))
          .containsExactly("ABN", "LISTING", "CALL");
      assertThat(where.getList("checks.by", String.class)).containsOnly("Robin");
      assertThat(where.getList("checks.at", String.class)).containsExactlyElementsOf(moments);
    }
    var page = page();
    assertThat(page.getString("checks[0].registerName")).isEqualTo(REGISTER_NAME);
    assertThat(page.getString("checks[1].listing")).isEqualTo(LISTING);
    var confirmed = practices.person(practice, "PRACTICE_ADMIN");
    assertThat(page.getString("checks[2].practiceAdmin.id")).isEqualTo(confirmed.id().toString());
    assertThat(page.getString("checks[2].practiceAdmin.email")).isEqualTo(confirmed.email());
    assertThat(page.getString("checks[2].practiceAdmin.name"))
        .isEqualTo("Invented Person " + confirmed.id());
    getIn(admin, path(""))
        .then()
        .body("check.checked", equalTo(true))
        .body("check.stopped", equalTo(false));
  }

  @Test
  void whoHasNoNameIsShownByTheEmailAddress() {
    helper.asAdministrator("UPDATE core.person SET name = NULL WHERE role = 'SUPER_ADMIN'");
    checkEverything();

    for (var where : List.of(inList(), page())) {
      assertThat(where.getList("checks.by", String.class))
          .hasSize(3)
          .containsOnly(SignInHelper.EMAIL);
    }
  }

  /** The call keeps the name and address that were confirmed, whatever happens to the person. */
  @Test
  void whoWasConfirmedStaysAsThePracticeSaidIt() {
    var confirmed = practices.person(practice, "PRACTICE_ADMIN");
    check(PracticeCheck.CALL);
    helper.asAdministrator(
        "UPDATE core.person SET role = 'STAFF', name = '%s', email = '%s' WHERE id = '%s'"
            .formatted(
                remember("Renamed Person"), remember("renamed@clinic.example"), confirmed.id()));

    getIn(superAdmin, path("/checks"))
        .then()
        .body("practiceAdmins", empty())
        .body("checks[0].practiceAdmin.id", equalTo(confirmed.id().toString()))
        .body("checks[0].practiceAdmin.name", equalTo("Invented Person " + confirmed.id()))
        .body("checks[0].practiceAdmin.email", equalTo(confirmed.email()));
  }

  @ParameterizedTest
  @CsvSource({"Invented Clinic, false", "Invented Cl\u0456nic, true"})
  void thePageSaysWhenTheNameMixesAlphabets(String name, boolean mixed) {
    saveDetails(Map.of("name", remember(name))).then().statusCode(200);
    assertThat(page().getBoolean("nameMixesAlphabets")).isEqualTo(mixed);
  }

  /** The Super Admin did it, the practice is the subject, and each old and new value is there. */
  @Test
  void theHistoryHasEachCheck() {
    checkEverything();
    forward();
    record(PracticeCheck.ABN, formWith(PracticeCheck.ABN, "registerName", "Corrected \"Name\""))
        .then()
        .statusCode(200);

    assertThat(
            helper.asAdministrator(
                """
                SELECT DISTINCT concat_ws(' ', actor_kind, actor_id, subject_id, practice_id)
                FROM core.history\
                """))
        .containsExactly("PERSON %s %s %s".formatted(superAdminId(), practice.id(), practice.id()));
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', type, details) FROM core.history ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint"))
        .containsExactly(
            "PRACTICE_CHECK_RECORDED {\"CHECK\": \"ABN\", \"REGISTER_NAME\": {\"NEW\": \"%s\", \"OLD\": null}}"
                .formatted(REGISTER_NAME),
            "PRACTICE_CHECK_RECORDED {\"CHECK\": \"LISTING\", \"LISTING\": {\"NEW\": \"%s\", \"OLD\": null}}"
                .formatted(LISTING),
            "PRACTICE_CHECK_RECORDED {\"CHECK\": \"CALL\", \"PRACTICE_ADMIN\": {\"NEW\": \"%s\", \"OLD\": null}}"
                .formatted(practice.practiceAdmin()),
            "PRACTICE_CHECKED {}",
            "PRACTICE_CHECK_RECORDED {\"CHECK\": \"ABN\", \"REGISTER_NAME\": {\"NEW\": \"Corrected \\\"Name\\\"\", \"OLD\": \"%s\"}}"
                .formatted(REGISTER_NAME));
    assertThat(page().getInt("checks[0].timesRecorded")).isEqualTo(2);
    assertThat(sending()).isEqualTo(Decision.ALLOWED);
  }

  @Test
  void pastedTextIsCleaned() {
    record(
            PracticeCheck.ABN,
            formWith(
                PracticeCheck.ABN,
                "registerName",
                "\u200b Invented\u00a0Regi\u00adster  Name Pty Ltd\ufeff"))
        .then()
        .statusCode(200)
        .body("checks[0].registerName", equalTo(REGISTER_NAME));
    record(
            PracticeCheck.LISTING,
            formWith(PracticeCheck.LISTING, "address", "\u200bHTTPS://Listing.example/invented\n"))
        .then()
        .statusCode(200)
        .body("checks[1].listing", equalTo(LISTING));
  }

  // OTHER_NUMBER

  @ParameterizedTest
  @CsvSource({
    "+61 2 5550 1234",
    "(02) 5550-1234",
    "'\u202a\uff0b61\u00a02\u20115550\u20091234\u202c'",
    "0011 61 2 5550 1234"
  })
  void theSameNumberInAnotherSpellingIsAccepted(String number) {
    record(PracticeCheck.CALL, formWith(PracticeCheck.CALL, "numberCalled", number))
        .then()
        .statusCode(200)
        .body("checks.kind", contains("CALL"));
  }

  @ParameterizedTest
  @CsvSource({
    "02 5550 5678, NUMBER_DIFFERENT",
    "0455 501 234, NUMBER_DIFFERENT",
    "5550 1234, NUMBER_WRONG",
    "reception, NUMBER_WRONG",
    ", NUMBER_WRONG"
  })
  void anotherNumberIsRefusedWithTheReason(String number, String reason) {
    assertRefused(
        PracticeCheck.CALL,
        formWith(PracticeCheck.CALL, "numberCalled", number),
        422,
        "check-wrong",
        reason);
  }

  /** So that nobody corrects one field only to hear about the next. */
  @Test
  void everythingWrongIsNamedTogether() {
    var abn = formWith(PracticeCheck.ABN, "registerName", "\u200b ");
    abn.put("confirmed", false);
    assertRefused(
        PracticeCheck.ABN, abn, 422, "check-wrong", "REGISTER_NAME_MISSING", "ABN_NOT_CONFIRMED");
    assertRefused(
        PracticeCheck.ABN,
        formWith(PracticeCheck.ABN, "registerName", "a".repeat(201)),
        422,
        "check-wrong",
        "REGISTER_NAME_TOO_LONG");

    var listing = formWith(PracticeCheck.LISTING, "address", "http://listing.example");
    listing.put("confirmed", false);
    assertRefused(
        PracticeCheck.LISTING,
        listing,
        422,
        "check-wrong",
        "LISTING_WRONG",
        "LISTING_NOT_CONFIRMED");

    var call = form(PracticeCheck.CALL);
    call.put("numberCalled", OTHER_PHONE);
    call.put("practiceAdmin", null);
    call.put("practiceAdminConfirmed", false);
    call.put("replyInboxConfirmed", false);
    assertRefused(
        PracticeCheck.CALL,
        call,
        422,
        "check-wrong",
        "NUMBER_DIFFERENT",
        "PRACTICE_ADMIN_MISSING",
        "PRACTICE_ADMIN_NOT_CONFIRMED",
        "REPLY_INBOX_NOT_CONFIRMED");
  }

  /** The checks belong to the name, ABN, phone and Reply Inbox, and not to this person (FR-1). */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theCheckStaysWhenWhoWasConfirmedLeavesOrGetsAnotherRole(boolean leaves) {
    checkEverything();
    var confirmed = practices.person(practice, "PRACTICE_ADMIN");
    var other = practices.sessionOf(practices.person(practice, "STAFF"));
    helper.asAdministrator(
        "UPDATE core.person SET role = 'PRACTICE_ADMIN' WHERE practice_id = '%s'"
            .formatted(practice.id()));
    var person = path("/team/people/" + confirmed.id());
    var answer =
        leaves ? deleteIn(other, person) : postIn(other, person + "/role", Map.of("role", "STAFF"));
    answer.then().statusCode(204);

    getIn(superAdmin, path("/checks"))
        .then()
        .body("check", equalTo("CHECKED"))
        .body("practiceAdmins.id", not(hasItem(confirmed.id().toString())))
        .body(
            "checks.find { it.kind == 'CALL' }.practiceAdmin.name",
            equalTo("Invented Person " + confirmed.id()));
    assertThat(gate.decide(sessions.find(other).orElseThrow().caller(), Action.SEND_REQUEST))
        .isEqualTo(Decision.ALLOWED);
  }

  @Test
  void onlyAPracticeAdminOfThisPracticeCanBeConfirmed() {
    for (var person :
        List.of(
            practices.person(practice, "STAFF").id(),
            both.other().practiceAdmin(),
            UUID.fromString(superAdminId()),
            UUID.randomUUID())) {
      assertRefused(
          PracticeCheck.CALL,
          formWith(PracticeCheck.CALL, "practiceAdmin", person),
          422,
          "check-wrong",
          "PRACTICE_ADMIN_MISSING");
    }
  }

  @Test
  void whatNoPageSendsIsABadRequest() {
    for (var kind : PracticeCheck.values()) {
      assertRefused(kind, formWith(kind, "version", null), 400, "bad-request");
      assertRefused(kind, formWith(kind, "timesRecorded", null), 400, "bad-request");
    }
  }

  // CHANGED_MEANWHILE

  @ParameterizedTest
  @EnumSource(PracticeCheck.class)
  void detailsThatChangedWhileThePageWasOpenAreNotChecked(PracticeCheck kind) {
    var opened = form(kind);
    saveDetails(Map.of("phone", OTHER_PHONE)).then().statusCode(200);

    assertRefused(kind, opened, 409, "details-changed");
    assertThat(page().getString("details.phone")).isEqualTo(OTHER_PHONE);
    // Also when the old value is back: nobody looked at it since.
    saveDetails(Map.of()).then().statusCode(200);
    assertRefused(kind, opened, 409, "details-changed");
  }

  @Test
  void aChangeAtTheSameMomentAsTheLastCheckStopsSending() throws Exception {
    check(PracticeCheck.ABN, PracticeCheck.LISTING);
    var form = form(PracticeCheck.CALL);
    var details = details().getInt("version");
    var changed =
        Map.of(
            "version",
            details,
            "name",
            practice.name(),
            "phone",
            OTHER_PHONE,
            "software",
            "Invented Software",
            "colour",
            "#5b3cc4",
            "state",
            "NSW",
            "timeZone",
            "Australia/Sydney");

    var changeFirst =
        helper.whileLocked(
            LOCK,
            () -> postIn(admin, path("/details"), changed).statusCode(),
            () -> record(PracticeCheck.CALL, form).statusCode());

    assertThat(List.of(changeFirst.get(0).get(), changeFirst.get(1).get()))
        .containsExactly(200, 409);
    assertThat(sending()).isEqualTo(Decision.PRACTICE_NOT_CHECKED);

    // The other way round, the check counts for a moment, and everybody is told.
    saveDetails(Map.of()).then().statusCode(200);
    check(PracticeCheck.ABN, PracticeCheck.LISTING);
    var second = form(PracticeCheck.CALL);
    var later = new HashMap<String, Object>(changed);
    later.put("version", details().getInt("version"));
    var checkFirst =
        helper.whileLocked(
            LOCK,
            () -> record(PracticeCheck.CALL, second).statusCode(),
            () -> postIn(admin, path("/details"), later).statusCode());

    assertThat(List.of(checkFirst.get(0).get(), checkFirst.get(1).get())).containsExactly(200, 200);
    assertThat(sending()).isEqualTo(Decision.PRACTICE_NOT_CHECKED);
    assertThat(inList().getBoolean("changedSinceCheck")).isTrue();
    assertThat(waitingEmails()).isEqualTo(1);
  }

  /** After an answer that got lost, also when something was missing since. */
  @ParameterizedTest
  @EnumSource(PracticeCheck.class)
  void theSameAgainRecordsNothingMore(PracticeCheck kind) {
    var form = form(kind);
    var first = record(kind, form);
    first.then().statusCode(200);
    var before = stored();
    forward();

    record(kind, form).then().statusCode(200);
    helper.asAdministrator(
        "UPDATE core.practice SET software = NULL WHERE id = '%s'".formatted(practice.id()));
    record(kind, form).then().statusCode(200);

    assertThat(stored()).isEqualTo(before);
    assertThat(helper.history()).containsExactly("PRACTICE_CHECK_RECORDED PERSON");
  }

  @Test
  void theSamePressTwiceAtTheSameMomentIsOneCheck() throws Exception {
    check(PracticeCheck.ABN, PracticeCheck.LISTING);
    var form = form(PracticeCheck.CALL);
    var answers =
        helper.whileLocked(
            LOCK, () -> record(PracticeCheck.CALL, form), () -> record(PracticeCheck.CALL, form));

    for (var answer : answers) {
      answer.get().then().statusCode(200).body("check", equalTo("CHECKED"));
    }
    assertThat(helper.history()).filteredOn("PRACTICE_CHECKED PERSON"::equals).hasSize(1);
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.practice_check"))
        .containsExactly("3");
  }

  /** The first checks of the same details, in two windows. */
  @Test
  void twoChecksAtTheSameMomentBelongToTheSameDetails() throws Exception {
    var abn = form(PracticeCheck.ABN);
    var listing = form(PracticeCheck.LISTING);
    var answers =
        helper.whileLocked(
            LOCK,
            () -> record(PracticeCheck.ABN, abn).statusCode(),
            () -> record(PracticeCheck.LISTING, listing).statusCode());

    assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactly(200, 200);
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.practice_identity"))
        .containsExactly("1");
    assertThat(page().getList("checks")).hasSize(2);
  }

  /** Whoever saw the check and records the same again looked again, so that is what counts. */
  @ParameterizedTest
  @EnumSource(PracticeCheck.class)
  void theSameAgainByWhoeverSawItIsANewCheck(PracticeCheck kind) {
    check(kind);
    helper.asAdministrator("UPDATE core.practice_check SET checked_by = gen_random_uuid()");
    forward();

    check(kind);

    var moment = clock.instant().toString();
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', checked_by, times_recorded) FROM core.practice_check"))
        .containsExactly(superAdminId() + " 2");
    assertThat(page().getString("checks[0].at")).isEqualTo(moment);
    assertThat(helper.history())
        .containsExactly("PRACTICE_CHECK_RECORDED PERSON", "PRACTICE_CHECK_RECORDED PERSON");
  }

  private UUID anotherPracticeAdmin() {
    var id = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO core.person (id, name, email, role, created_at, practice_id)
        VALUES ('%s', '%s', '%s', 'PRACTICE_ADMIN', now(), '%s')\
        """
            .formatted(
                id, remember("Second Admin"), remember("second@clinic.example"), practice.id()));
    return id;
  }

  /** What a correction changes in the form of a check. */
  private Map<String, Object> corrected(PracticeCheck kind, UUID otherAdmin) {
    return switch (kind) {
      case ABN -> formWith(kind, "registerName", "Corrected Name");
      case LISTING -> formWith(kind, "address", "https://listing.example/corrected");
      case CALL -> formWith(kind, "practiceAdmin", otherAdmin);
    };
  }

  @ParameterizedTest
  @CsvSource({
    "ABN, REGISTER_NAME, registerName",
    "LISTING, LISTING, listing",
    "CALL, PRACTICE_ADMIN, practiceAdmin.id"
  })
  void aCorrectionTakesThePlaceOfTheCheck(PracticeCheck kind, String detail, String shown) {
    checkEverything();
    var where = "checks.find { it.kind == '%s' }.%s".formatted(kind, shown);
    var before = page().getString(where);
    var form = corrected(kind, anotherPracticeAdmin());
    helper.asAdministrator("TRUNCATE core.history");

    record(kind, form).then().statusCode(200).body("check", equalTo("CHECKED"));

    var after = page().getString(where);
    assertThat(after)
        .isNotEqualTo(before)
        .isIn(
            "Corrected Name", "https://listing.example/corrected", form.get("practiceAdmin") + "");
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_id, subject_id, details->>'CHECK',
                  details #>> '{%1$s,OLD}', details #>> '{%1$s,NEW}') FROM core.history\
                """
                    .formatted(detail)))
        .containsExactly(
            "PRACTICE_CHECK_RECORDED %s %s %s %s %s"
                .formatted(superAdminId(), practice.id(), kind, before, after));
    assertThat(sending()).isEqualTo(Decision.ALLOWED);
  }

  @ParameterizedTest
  @EnumSource(
      value = PracticeCheck.class,
      names = {"LISTING", "CALL"})
  void aCorrectionInTwoWindowsKeepsTheFirst(PracticeCheck kind) throws Exception {
    check(kind);
    var one = corrected(kind, anotherPracticeAdmin());
    var other = form(kind);
    var answers =
        helper.whileLocked(
            LOCK, () -> record(kind, one).statusCode(), () -> record(kind, other).statusCode());

    assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactly(200, 409);
    assertRefused(kind, other, 409, "check-changed");
    var now = page();
    assertThat(
            List.of(
                now.getString("checks[0].listing") + "",
                now.getString("checks[0].practiceAdmin?.id") + ""))
        .contains(one.get(kind == PracticeCheck.LISTING ? "address" : "practiceAdmin") + "");
  }

  /** What no check belongs to can go missing later. */
  @ParameterizedTest
  @EnumSource(PracticeCheck.class)
  void aCheckCanBeCorrectedWithoutTheOtherDetails(PracticeCheck kind) {
    checkEverything();
    saveDetails(Map.of("software", "", "colour", "", "timeZone", "")).then().statusCode(200);
    helper.asAdministrator(
        "UPDATE core.practice SET state = NULL, time_zone = NULL WHERE id = '%s'"
            .formatted(practice.id()));

    record(kind, corrected(kind, anotherPracticeAdmin()))
        .then()
        .statusCode(200)
        .body("check", equalTo("CHECKED"))
        .body("missing", contains("SOFTWARE", "STATE", "TIME_ZONE", "COLOUR"));
    assertThat(inList().getString("check")).isEqualTo("CHECKED");
    assertThat(sending()).isEqualTo(Decision.ALLOWED);
  }

  @Test
  void whoCorrectsSecondIsToldAndOverwritesNothing() throws Exception {
    check(PracticeCheck.ABN);
    var one = formWith(PracticeCheck.ABN, "registerName", "First Correction");
    var other = formWith(PracticeCheck.ABN, "registerName", "Second Correction");
    var answers =
        helper.whileLocked(
            LOCK,
            () -> record(PracticeCheck.ABN, one).statusCode(),
            () -> record(PracticeCheck.ABN, other).statusCode());

    assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactly(200, 409);
    assertRefused(PracticeCheck.ABN, other, 409, "check-changed");
    assertThat(page().getString("checks[0].registerName")).isEqualTo("First Correction");
  }

  // CHANGED_LATER

  /** Changes one of the four details, as far as the product can. */
  private void change(String part) {
    switch (part) {
      case "NAME" ->
          saveDetails(Map.of("name", remember("Renamed Practice"))).then().statusCode(200);
      case "PHONE" -> saveDetails(Map.of("phone", OTHER_PHONE)).then().statusCode(200);
      case "REPLY_INBOX" -> confirmInbox(OTHER_INBOX);
      default -> throw new IllegalArgumentException(part);
    }
  }

  private int waitingEmails() {
    return Integer.parseInt(
        helper
            .asAdministrator("SELECT count(*) FROM core.email WHERE template = 'PRACTICE_CHANGED'")
            .getFirst());
  }

  private List<Email> sentToSuperAdmin() {
    return SentEmails.all().stream()
        .filter(email -> email.to().equals(SignInHelper.EMAIL))
        .toList();
  }

  @ParameterizedTest
  @CsvSource({"NAME", "PHONE", "REPLY_INBOX"})
  void aChangedDetailStopsSendingAndEverybodyIsTold(String part) {
    checkEverything();
    var checked = stored();
    var checkedAt = clock.instant().toString();
    helper.asAdministrator("TRUNCATE core.history");
    forward();

    change(part);

    // The gate says no, and the list says why.
    assertThat(sending()).isEqualTo(Decision.PRACTICE_NOT_CHECKED);
    assertThat(personOfPractice().practice().missingChecks()).hasSize(3);
    assertThat(inList().getString("check")).isEqualTo("READY");
    assertThat(inList().getBoolean("changedSinceCheck")).isTrue();
    assertThat(inList().getList("checks")).isEmpty();
    // What was checked stays as it was, for Old Practices.
    assertThat(stored()).isEqualTo(checked);
    getIn(superAdmin, path("/checks"))
        .then()
        .body("lastChecked.changed", contains(part))
        .body("lastChecked.checkedAt", equalTo(checkedAt))
        .body("lastChecked.details.name", equalTo(practice.name()))
        .body("lastChecked.details.abn", equalTo(TwoPractices.ABN))
        .body("lastChecked.details.phone", equalTo(PHONE))
        .body("lastChecked.details.replyInbox", equalTo(INBOX));
    // The Practice Admin sees it on both pages.
    getIn(admin, path(""))
        .then()
        .body("check.stopped", equalTo(true))
        .body("check.checked", equalTo(false))
        .body("check.changed", contains(part));
    getIn(admin, path("/details"))
        .then()
        .body("check.stopped", equalTo(true))
        .body("check.changed", contains(part));
    // Recorded, with who did it.
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', actor_kind, actor_id, subject_id, practice_id)
                FROM core.history WHERE type = 'PRACTICE_CHECKS_ENDED'\
                """))
        .containsExactly(
            "PERSON %s %s %s".formatted(practice.practiceAdmin(), practice.id(), practice.id()));
    // The Super Admin gets one email, with the name that was checked.
    worker.sendDue();
    assertThat(sentToSuperAdmin())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).isEqualTo("A checked practice has other details now");
          assertThat(email.text())
              .contains("Somebody at " + practice.name() + " changed")
              .doesNotContain("Renamed", OTHER_PHONE, OTHER_INBOX, "{", "://");
        });
    assertThat(page().getString("lastChecked.emailState")).isEqualTo("SENT");
  }

  /** No page can change an ABN yet. When something does, the gate sees it by itself. */
  @Test
  void anotherAbnStopsSending() {
    checkEverything();
    helper.asAdministrator(
        "UPDATE core.practice SET abn = '%s' WHERE id = '%s'"
            .formatted(TwoPractices.OTHER_ABN, practice.id()));

    assertThat(sending()).isEqualTo(Decision.PRACTICE_NOT_CHECKED);
    assertThat(inList().getBoolean("changedSinceCheck")).isTrue();
    assertThat(page().getList("lastChecked.changed", String.class)).containsExactly("ABN");
    assertThat(page().getString("lastChecked.details.abn")).isEqualTo(TwoPractices.ABN);
    getIn(admin, path("")).then().body("check.changed", contains("ABN"));
  }

  /** The database counts, so also a change that no page makes ends the checks for good. */
  @ParameterizedTest
  @CsvSource({
    "practice, id, name, Invented",
    "practice, id, abn, 28999999902",
    "practice, id, phone, 0255505678",
    "reply_inbox, practice_id, address, other@clinic.example"
  })
  void anOldValueThatComesBackInAnyWayRevivesNoCheck(
      String table, String id, String column, String value) {
    checkEverything();
    var where = "WHERE %s = '%s'".formatted(id, practice.id());
    var before =
        helper
            .asAdministrator("SELECT %s FROM core.%s %s".formatted(column, table, where))
            .getFirst();
    for (var one : List.of(value, before)) {
      helper.asAdministrator(
          "UPDATE core.%s SET %s = '%s' %s".formatted(table, column, one, where));
      assertThat(sending()).as(one).isEqualTo(Decision.PRACTICE_NOT_CHECKED);
    }
    assertThat(page().getList("lastChecked.changed")).isEmpty();
    assertThat(page().getList("checks")).isEmpty();
    assertThat(inList().getBoolean("changedSinceCheck")).isTrue();
  }

  @Test
  void moreChangesSendNoMoreEmails() {
    checkEverything();
    change("NAME");
    change("PHONE");
    change("REPLY_INBOX");

    assertThat(waitingEmails()).isEqualTo(1);
    assertThat(helper.history()).filteredOn("PRACTICE_CHECKS_ENDED PERSON"::equals).hasSize(1);
    assertThat(page().getList("lastChecked.changed", String.class))
        .contains("PHONE", "REPLY_INBOX");
  }

  /** One or two checks end too, but nothing that worked has stopped. */
  @Test
  void aChangeAfterSomeOfTheChecksTellsNobody() {
    check(PracticeCheck.ABN, PracticeCheck.LISTING);
    change("PHONE");

    assertThat(page().getList("checks")).isEmpty();
    assertThat(inList().getBoolean("changedSinceCheck")).isFalse();
    assertThat(waitingEmails()).isZero();
    assertThat(helper.history()).contains("PRACTICE_CHECKS_ENDED PERSON");
    getIn(admin, path("")).then().body("check.stopped", equalTo(false));
  }

  /** The email holds no address, also while it waits, and nothing of it stays after sending. */
  @Test
  void theEmailToTheSuperAdminNamesNobodyAndIsClearedAfterSending() {
    checkEverything();
    change("NAME");
    var filled =
        """
        SELECT concat_ws(' ', state, recipient IS NULL, closed_link IS NULL, subject IS NULL,
          body IS NULL) FROM core.email WHERE template = 'PRACTICE_CHANGED'\
        """;
    assertThat(helper.asAdministrator(filled)).containsExactly("WAITING t t f f");
    assertThat(page().getString("lastChecked.emailState")).isEqualTo("NOT_SENT");

    worker.sendDue();
    assertThat(helper.asAdministrator(filled)).containsExactly("SENT t t t t");
    worker.sendDue();
    assertThat(sentToSuperAdmin()).hasSize(1);
  }

  /** A suspended practice doesn't stop what the platform tells its own Super Admin. */
  @Test
  void theEmailAlsoLeavesWhileThePracticeIsSuspended() {
    checkEverything();
    change("NAME");
    practices.suspend(practice);
    worker.sendDue();
    assertThat(sentToSuperAdmin()).hasSize(1);
  }

  /** Checked again before the email left: there is nothing to do any more. */
  @Test
  void afterCheckingAgainTheEmailIsNotSent() {
    checkEverything();
    change("PHONE");
    checkEverything();

    worker.sendDue();
    assertThat(sentToSuperAdmin()).isEmpty();
    assertThat(page().getString("check")).isEqualTo("CHECKED");
    assertThat(page().getString("lastChecked")).isNull();
    assertThat(inList().getBoolean("changedSinceCheck")).isFalse();
    getIn(admin, path("")).then().body("check.checked", equalTo(true));

    // And the next change is news again.
    change("NAME");
    worker.sendDue();
    assertThat(sentToSuperAdmin()).hasSize(1);
  }

  /** The list says so too, because nobody opens the page of a practice without a reason. */
  @Test
  void theListShowsTheStateOfTheEmail() {
    checkEverything();
    assertThat(inList().getString("emailState")).isNull();
    change("NAME");
    assertThat(inList().getString("emailState")).isEqualTo("NOT_SENT");
    for (var state : List.of("FAILED", "SENT")) {
      helper.asAdministrator(
          """
          UPDATE core.email SET state = '%s', subject = NULL, body = NULL,
            message_id = CASE '%1$s' WHEN 'SENT' THEN 'invented' END
          WHERE template = 'PRACTICE_CHANGED'\
          """
              .formatted(state));
      assertThat(inList().getString("emailState")).isEqualTo(state);
      assertThat(page().getString("lastChecked.emailState")).isEqualTo(state);
    }
  }

  /** The whole way: added by the Super Admin, and renamed by its own Practice Admin. */
  @Test
  void aNewPracticeKeepsItsGivenNameInEmailsAfterARename() {
    var created =
        postIn(
            superAdmin,
            "/api/staff/practices",
            Map.of(
                "form",
                UUID.randomUUID(),
                "name",
                remember("First Name"),
                "abn",
                "47999999901",
                "sharesAbnWith",
                List.of(practice.id())));
    created.then().statusCode(201);
    var id = created.jsonPath().getString("id");
    practice =
        new Practice(
            UUID.fromString(id),
            "First Name",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    anotherPracticeAdmin();
    admin = practices.sessionOf(practice, "PRACTICE_ADMIN", null);

    change("NAME");

    assertThat(page().getString("details.name")).isEqualTo("Renamed Practice");
    assertThat(nameInInvitation(id)).isEqualTo("First Name");
  }

  /** AD-9: never a name that somebody of the practice typed and nobody checked. */
  @Test
  void emailsUseTheLastCheckedName() {
    var created =
        postIn(
            superAdmin,
            "/api/staff/practices",
            Map.of(
                "form",
                UUID.randomUUID(),
                "name",
                remember("Given Name"),
                "abn",
                "47999999901",
                "sharesAbnWith",
                List.of(practice.id())));
    created.then().statusCode(201);
    assertThat(nameInInvitation(created.jsonPath().getString("id"))).isEqualTo("Given Name");

    // As if the Super Admin had given it this name.
    helper.asAdministrator(
        "UPDATE core.practice SET given_name = 'Given Name' WHERE id = '%s'"
            .formatted(practice.id()));
    change("NAME");
    assertThat(nameInInvitation(practice.id().toString())).isEqualTo("Given Name");

    check(PracticeCheck.values());
    assertThat(nameInInvitation(practice.id().toString())).isEqualTo("Renamed Practice");

    saveDetails(Map.of("name", remember("Another Name"))).then().statusCode(200);
    assertThat(nameInInvitation(practice.id().toString())).isEqualTo("Renamed Practice");
  }

  private String nameInInvitation(String id) {
    var guest = remember(UUID.randomUUID() + "@clinic.example");
    postIn(
            superAdmin,
            "/api/staff/practices/%s/invitations".formatted(id),
            Map.of("form", UUID.randomUUID(), "name", "Sam", "email", guest))
        .then()
        .statusCode(200);
    worker.sendDue();
    var text =
        SentEmails.all().stream()
            .filter(email -> email.to().equals(guest))
            .findFirst()
            .orElseThrow()
            .text();
    SentEmails.all().stream()
        .filter(email -> email.to().equals(guest))
        .forEach(SentEmails::tokenIn);
    var name = Pattern.compile("join FilesAcross as a Practice Admin of (.*)\\.\n").matcher(text);
    assertThat(name.find()).isTrue();
    return name.group(1);
  }

  /** Nobody could read it, and trying again would change nothing. */
  @Test
  void withoutASuperAdminTheEmailFails() {
    checkEverything();
    change("NAME");
    helper.asAdministrator("DELETE FROM core.person WHERE role = 'SUPER_ADMIN'");
    worker.sendDue();
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM core.email WHERE template = 'PRACTICE_CHANGED'"))
        .containsExactly("FAILED");
  }

  // CHANGED_BACK

  @Test
  void theOldValueAgainIsStillToBeChecked() {
    checkEverything();
    change("PHONE");
    saveDetails(Map.of()).then().statusCode(200).body("phone", equalTo(PHONE));

    assertThat(sending()).isEqualTo(Decision.PRACTICE_NOT_CHECKED);
    assertThat(inList().getString("check")).isEqualTo("READY");
    assertThat(inList().getBoolean("changedSinceCheck")).isTrue();
    assertThat(page().getList("lastChecked.changed")).isEmpty();
    getIn(admin, path(""))
        .then()
        .body("check.stopped", equalTo(true))
        .body("check.changed", empty());

    checkEverything();
  }

  @Test
  void theOldReplyInboxAgainIsStillToBeChecked() {
    checkEverything();
    change("REPLY_INBOX");
    confirmInbox(INBOX);

    assertThat(page().getString("details.replyInbox")).isEqualTo(INBOX);
    assertThat(sending()).isEqualTo(Decision.PRACTICE_NOT_CHECKED);
    assertThat(page().getList("lastChecked.changed")).isEmpty();
  }

  // SMALL_CHANGE

  @Test
  void otherDetailsDontNeedANewCheck() {
    checkEverything();
    saveDetails(
            Map.of(
                "software",
                "Other Software",
                "colour",
                "#112233",
                "state",
                "QLD",
                "timeZone",
                "Australia/Brisbane",
                "palette",
                "SEA"))
        .then()
        .statusCode(200)
        .body("software", equalTo("Other Software"))
        .body("palette", equalTo("SEA"));

    assertThat(sending()).isEqualTo(Decision.ALLOWED);
    assertThat(inList().getString("check")).isEqualTo("CHECKED");
    assertThat(waitingEmails()).isZero();
    assertThat(helper.history()).doesNotContain("PRACTICE_CHECKS_ENDED PERSON");
  }

  /** Until its code is entered, the Reply Inbox before stays in use. */
  @Test
  void aReplyInboxThatWaitsForItsCodeChangesNothingYet() {
    checkEverything();
    postIn(
            admin,
            path("/reply-inbox"),
            Map.of("address", OTHER_INBOX, "seen", details().getString("replyInbox.id")))
        .then()
        .statusCode(200)
        .body("check.checked", equalTo(true));
    assertThat(sending()).isEqualTo(Decision.ALLOWED);
  }

  // Who may do it

  @Test
  void nobodyElseSeesOrRecordsChecks() {
    var forms = new HashMap<PracticeCheck, Map<String, Object>>();
    for (var kind : PracticeCheck.values()) {
      forms.put(kind, form(kind));
    }
    var statuses = Map.of("", 401, admin, 403, practices.sessionOf(practice, "STAFF", null), 403);
    statuses.forEach((session, status) -> {
      getIn(session, path("/checks")).then().statusCode(status);
      forms.forEach((kind, form) -> record(session, kind, form).then().statusCode(status));
    });
    assertThat(stored()).isEmpty();
    assertThat(helper.history()).isEmpty();
  }

  @Test
  void aPracticeThatIsNotThereIsNotFound() {
    var nowhere = "/api/staff/practices/%s/checks".formatted(UUID.randomUUID());
    getIn(superAdmin, nowhere).then().statusCode(404);
    for (var kind : PracticeCheck.values()) {
      postIn(superAdmin, nowhere + "/" + nameInPath(kind), form(kind)).then().statusCode(404);
    }
    assertThat(stored()).isEmpty();
  }

  private static String nameInPath(PracticeCheck kind) {
    return kind.name().toLowerCase(Locale.ROOT);
  }
}
