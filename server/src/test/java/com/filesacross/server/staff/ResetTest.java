package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.WRONG_PASSWORD;
import static com.filesacross.server.testing.SignInHelper.deleteIn;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.post;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.encryption.LocalSecretBox;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import io.quarkus.test.junit.QuarkusMock;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Resetting Staff and Practice Admins, with the call that comes before (Story 1.10). */
@ServerTest
class ResetTest {

  private static final String NAME = remember("Lee Invented-Member");
  private static final String GUEST = remember("lee.member@clinic.example");
  private static final String PHONE = "0255501234";
  private static final String ADMIN = "PRACTICE_ADMIN";
  private static final String STAFF = "STAFF";

  /** While another transaction holds it, every change of the practice waits. */
  private static final String LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailWorker worker;
  @Inject Transactions transactions;

  private Both both;
  private Person admin;
  private Person staff;
  private String session;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    admin = practices.person(both.one(), ADMIN);
    staff = practices.person(both.one(), STAFF);
    session = practices.sessionOf(admin);
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String own(String what) {
    return "/api/staff/practices/%s%s".formatted(both.one().id(), what);
  }

  private Response reset(String by, Object person, int timesSent, boolean open) {
    return postIn(by, own("/team/people/%s/reset".formatted(person)), seen(timesSent, open));
  }

  private static Map<String, Object> seen(int timesSent, boolean open) {
    return Map.of("timesSent", timesSent, "open", open);
  }

  private Response resetAdmin(String by, Object person, int timesSent, boolean open) {
    return postIn(by, own("/people/%s/reset".formatted(person)), seen(timesSent, open));
  }

  private Response overview(String by, Object person) {
    return getIn(by, own("/people/%s/reset".formatted(person)));
  }

  private Response recordCall(String by, Object person, String number, boolean confirmed) {
    return postIn(
        by,
        own("/people/%s/reset/call".formatted(person)),
        Map.of("numberCalled", number, "confirmed", confirmed));
  }

  private String superAdmin() {
    var signedIn = helper.signedIn(helper.account());
    helper.asAdministrator("TRUNCATE core.history");
    return signedIn;
  }

  private String inList(Object id, String what) {
    var answer = getIn(session, own("/team"));
    answer.then().statusCode(200);
    return answer.jsonPath().getString("people.find { it.id == '" + id + "' }?." + what);
  }

  /** Everything that is sent now. */
  private List<Email> sent() {
    var before = SentEmails.all();
    worker.sendDue();
    return SentEmails.all().stream().filter(email -> !before.contains(email)).toList();
  }

  /** The token in the one email with a link that is sent now. */
  private String sentToken() {
    var links = sent().stream().filter(email -> email.text().contains("#")).toList();
    assertThat(links).hasSize(1);
    return SentEmails.tokenIn(links.getFirst());
  }

  private List<String> entries(String like) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_id, subject_id, details) FROM core.history
        WHERE type LIKE '%s' AND practice_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(like, both.one().id()));
  }

  private String everything() {
    return helper
        .asAdministrator(
            """
            SELECT concat(
              (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.person t),
              (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.practice t),
              (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.invitation t),
              (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.set_up_link t),
              (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.email t),
              (SELECT string_agg(t::text, ' ' ORDER BY person_id) FROM core.reset_call t),
              (SELECT string_agg(t::text, ' ' ORDER BY identity_id, kind)
                 FROM core.practice_check t),
              (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.session t),
              (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.directory_call t),
              (SELECT string_agg(t::text, ' ' ORDER BY entry_id) FROM transfers.directory_address t),
              (SELECT count(*) FROM core.history))\
            """)
        .getFirst();
  }

  /** The first practice called an Old Practice and waits for a second person. */
  private Response confirmEntryCall(String superAdmin) {
    return postIn(
        superAdmin,
        "/api/staff/directory/calls/%s/%s/decide"
            .formatted(both.one().id(), both.one().directoryCall()),
        Map.of("listed", true, "pressedBy", SignInHelper.EMAIL));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private static void assertLinkRefused(String token) {
    assertRefused(post("/api/staff/set-up/open", Map.of("token", token)), 403, "link-refused");
  }

  private record Joined(String id, AuthenticatorApp app, List<String> recoveryCodes) {}

  /** Somebody with a password, an app and saved recovery codes, who is signed out. */
  private Joined joined(String role) {
    var form = new HashMap<String, Object>();
    form.put("form", UUID.randomUUID());
    form.put("name", NAME);
    form.put("email", GUEST);
    form.put("role", role);
    var answer = postIn(session, own("/team/invitations"), form);
    answer.then().statusCode(200);
    var account = helper.accountWithCodes(sentToken());
    helper.asAdministrator("TRUNCATE core.history");
    return new Joined(answer.jsonPath().getString("id"), account.app(), account.recoveryCodes());
  }

  private String signIn(Joined person) {
    clock.forward(Duration.ofSeconds(30));
    return sessionIn(helper.signIn(GUEST, PASSWORD, person.app().codeAt(clock.instant())));
  }

  private Response recoverAs(String recoveryCode) {
    return helper.signInWith(
        helper.otherAddress(),
        null,
        Map.of("email", GUEST, "password", PASSWORD, "recoveryCode", recoveryCode));
  }

  private Response changeRole(String by, Object person, String role) {
    return postIn(by, own("/team/people/%s/role".formatted(person)), Map.of("role", role));
  }

  /** Whatever somebody could sign in with, or finish. */
  private void assertNothingLeft(Object person) {
    for (var table : List.of("session", "remembered_computer", "recovery_code")) {
      assertThat(
              helper.asAdministrator(
                  "SELECT 1 FROM core.%s WHERE person_id = '%s'".formatted(table, person)))
          .as(table)
          .isEmpty();
    }
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat(password_hash, authenticator_secret, authenticator_last_step, set_up_at)
                FROM core.person WHERE id = '%s'\
                """
                    .formatted(person)))
        .containsExactly("");
  }

  /** RESET_STAFF: signed in on two computers, of which one is remembered, and locked. */
  @Test
  void whatStaffSignInWithEndsAndOnlyTheyGetALink() {
    var person = joined(STAFF);
    var computer = helper.rememberComputer(GUEST, person.app());
    var one = signIn(person);
    for (var time = 0; time < 5; time++) {
      helper.signIn(GUEST, WRONG_PASSWORD, "000000").then().statusCode(403);
    }

    reset(session, person.id(), 0, false)
        .then()
        .statusCode(200)
        .body("state", equalTo("RESET"))
        .body("emailState", equalTo("NOT_SENT"))
        .body("timesSent", equalTo(1))
        .body("role", equalTo(STAFF));

    assertThat(helper.stateOf(one)).isEqualTo("ENDED");
    assertThat(helper.isRemembered(computer)).isFalse();
    assertNothingLeft(person.id());
    clock.forward(Duration.ofSeconds(30));
    var code = person.app().codeAt(clock.instant());
    assertRefused(helper.signIn(GUEST, PASSWORD, code), 403, "sign-in-refused");
    assertRefused(helper.signInOn(computer, GUEST, PASSWORD), 403, "sign-in-refused");
    assertRefused(recoverAs(person.recoveryCodes().getFirst()), 403, "sign-in-refused");
    assertThat(entries("SIGN_IN_RESET"))
        .containsExactly(
            "SIGN_IN_RESET %s %s {\"SESSIONS\": 2, \"COMPUTERS\": 1}"
                .formatted(admin.id(), person.id()));

    var emails = sent();
    assertThat(emails).extracting(Email::to).containsExactlyInAnyOrder(GUEST, admin.email());
    assertThat(emails)
        .allSatisfy(email -> assertThat(email.text()).doesNotContain(NAME))
        .filteredOn(email -> email.text().contains("/reset#"))
        .extracting(Email::to)
        .containsExactly(GUEST);
    assertThat(emails)
        .filteredOn(email -> email.to().equals(admin.email()))
        .allSatisfy(email ->
            assertThat(email.text())
                .contains("was reset by a Practice Admin of the practice.")
                .doesNotContain("://", "#", GUEST));
    assertThat(inList(person.id(), "emailState")).isEqualTo("SENT");

    var token =
        SentEmails.tokenIn(
            emails.stream().filter(email -> email.to().equals(GUEST)).findFirst().orElseThrow());
    var account = helper.accountWithCodes(token);
    assertThat(inList(person.id(), "state")).isEqualTo("JOINED");
    assertThat(inList(person.id(), "emailState")).isNull();
    assertThat(account.recoveryCodes()).doesNotContainAnyElementsOf(person.recoveryCodes());
    // The lock ended too, and the role and the practice are the same.
    var again = sessionIn(helper.signIn(GUEST, PASSWORD, account.app().codeAt(clock.instant())));
    helper
        .session(again)
        .then()
        .body("role", equalTo(STAFF))
        .body("practice", equalTo(both.one().id().toString()));
    assertThat(helper.isRemembered(computer)).isFalse();
    assertLinkRefused(token);
  }

  /** The one with a new app that isn't connected yet, after a recovery code. */
  @Test
  void aHalfConnectedAppEndsToo() {
    var person = joined(STAFF);
    var half = sessionIn(recoverAs(person.recoveryCodes().getFirst()));
    var app = helper.openNewApp(half);
    reset(session, person.id(), 0, false).then().statusCode(200);
    assertNothingLeft(person.id());
    assertRefused(helper.finishNewApp(half, app.codeAt(clock.instant())), 401, "not-signed-in");
  }

  /** DEAD_LINK: used, replaced, too old or invented. */
  @Test
  void everyDeadLinkGetsTheSameAnswer() {
    reset(session, staff.id(), 0, false).then().statusCode(200);
    var replaced = sentToken();
    helper.open(replaced);
    reset(session, staff.id(), 1, true).then().statusCode(200);
    var used = sentToken();
    helper.finishSetUp(used);
    reset(session, staff.id(), 2, false).then().statusCode(200);
    var old = sentToken();
    clock.forward(Duration.ofHours(24).minusSeconds(1));
    var app = helper.open(old);
    clock.forward(Duration.ofSeconds(1));

    var expected =
        post("/api/staff/set-up/open", Map.of("token", remember("invented-" + UUID.randomUUID())));
    assertRefused(expected, 403, "link-refused");
    for (var token : List.of(replaced, used, old)) {
      assertThat(post("/api/staff/set-up/open", Map.of("token", token)).asString())
          .isEqualTo(expected.asString());
      assertThat(helper.finish(token, PASSWORD, app.codeAt(clock.instant())).asString())
          .isEqualTo(expected.asString());
    }
    session = practices.sessionOf(admin);
    assertThat(inList(staff.id(), "state")).isEqualTo("RESET_EXPIRED");
    reset(session, staff.id(), 3, true).then().statusCode(200).body("state", equalTo("RESET"));
  }

  /** RESET_TWICE: a lost answer, and two people at the same moment. */
  @Test
  void twoAtOnceLeaveOneWorkingLink() throws Exception {
    var second = practices.sessionOf(admin);
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    var answers =
        helper.whileLocked(
            LOCK,
            () -> resetAdmin(superAdmin, admin.id(), 0, false),
            () -> resetAdmin(superAdmin, admin.id(), 0, false));
    for (var answer : answers) {
      answer.get().then().statusCode(200).body("timesSent", equalTo(1));
    }
    assertThat(helper.stateOf(second)).isEqualTo("ENDED");
    assertThat(entries("SIGN_IN_RESET")).hasSize(1);
    var first = sentToken();

    resetAdmin(superAdmin, admin.id(), 1, true)
        .then()
        .statusCode(200)
        .body("timesSent", equalTo(2));
    var last = sentToken();
    assertLinkRefused(first);
    helper.finishSetUp(last);
    assertThat(entries("RESET_LINK_SENT_AGAIN"))
        .hasSize(1)
        .allSatisfy(entry -> assertThat(entry).endsWith(admin.id() + " {}"));
  }

  @Test
  void aLostAnswerSendsNothingMore() {
    var first = reset(session, staff.id(), 0, false);
    first.then().statusCode(200);
    var before = everything();
    assertThat(reset(session, staff.id(), 0, false).asString()).isEqualTo(first.asString());
    assertThat(everything()).isEqualTo(before);
  }

  /** The page still showed the open reset, and meanwhile the person has finished. */
  @Test
  void whoHasSetUpAgainIsNotResetByMistake() {
    reset(session, staff.id(), 0, false).then().statusCode(200);
    helper.finishSetUp(sentToken());
    var before = everything();
    reset(session, staff.id(), 1, true).then().statusCode(200).body("state", equalTo("JOINED"));
    assertThat(everything()).isEqualTo(before);
    // Whoever sees them as joined can reset them again, and that is a new reset.
    reset(session, staff.id(), 1, false).then().statusCode(200).body("state", equalTo("RESET"));
    assertThat(entries("SIGN_IN_RESET")).hasSize(2);
  }

  /** RESET_WHILE_SIGNING_IN: whichever comes first, nobody stays signed in. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void signingInMeetsTheReset(boolean signsInFirst) throws Exception {
    var person = joined(STAFF);
    var code = person.app().codeAt(clock.instant());
    Callable<Response> signIn = () -> helper.signIn(GUEST, PASSWORD, code);
    Callable<Response> reset = () -> reset(session, person.id(), 0, false);
    var lock = "SELECT 1 FROM core.person WHERE id = '%s' FOR UPDATE".formatted(person.id());
    var answers =
        signsInFirst
            ? helper.whileLocked(lock, signIn, reset)
            : helper.whileLocked(lock, reset, signIn);
    answers.get(signsInFirst ? 1 : 0).get().then().statusCode(200);
    var signedIn = answers.get(signsInFirst ? 0 : 1).get();
    if (signsInFirst) {
      assertThat(helper.stateOf(sessionIn(signedIn))).isEqualTo("ENDED");
    } else {
      assertRefused(signedIn, 403, "sign-in-refused");
    }
    assertNothingLeft(person.id());
  }

  /** The person finishes with a link at the moment when it is replaced. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void settingUpAgainMeetsTheNextLink(boolean setsUpFirst) throws Exception {
    reset(session, staff.id(), 0, false).then().statusCode(200);
    var token = sentToken();
    var code = helper.open(token).codeAt(clock.instant());
    Callable<Response> finish = () -> helper.finish(token, PASSWORD, code);
    Callable<Response> next = () -> reset(session, staff.id(), 1, true);
    var lock =
        "SELECT 1 FROM core.set_up_link WHERE person_id = '%s' FOR UPDATE".formatted(staff.id());
    var answers =
        setsUpFirst
            ? helper.whileLocked(lock, finish, next)
            : helper.whileLocked(lock, next, finish);
    var finished = answers.get(setsUpFirst ? 0 : 1).get();
    var replaced = answers.get(setsUpFirst ? 1 : 0).get();
    replaced.then().statusCode(200).body("state", equalTo(setsUpFirst ? "JOINED" : "RESET"));
    if (setsUpFirst) {
      assertThat(helper.stateOf(sessionIn(finished))).isNotEqualTo("ENDED");
      assertThat(sent()).isEmpty();
    } else {
      assertRefused(finished, 403, "link-refused");
      helper.finishSetUp(sentToken());
    }
  }

  /** NUMBER_NOT_CHECKED. */
  @Test
  void withoutACheckedNumberNoPracticeAdminIsReset() {
    var superAdmin = superAdmin();
    var before = everything();
    overview(superAdmin, admin.id())
        .then()
        .statusCode(200)
        .body("practiceName", equalTo(both.one().name()))
        .body("person.id", equalTo(admin.id().toString()))
        .body("checkedPhone", nullValue())
        .body("phoneChanged", equalTo(false))
        .body("callCountsUntil", nullValue());
    assertRefused(resetAdmin(superAdmin, admin.id(), 0, false), 409, "number-not-checked");
    assertRefused(
        recordCall(superAdmin, admin.id(), "0255509999", true), 409, "number-not-checked");
    assertThat(everything()).isEqualTo(before);
  }

  /** RESET_ADMIN_NO_CALL, and what is wrong with a call. */
  @Test
  void withoutACallToTheCheckedNumberNothingIsReset() {
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    // The practice typed another one since, which nobody has checked.
    postIn(
            session,
            own("/details"),
            Map.of("version", 1, "name", "Invented", "phone", "0255505678"))
        .then()
        .statusCode(200);
    var before = everything();

    assertRefused(resetAdmin(superAdmin, admin.id(), 0, false), 409, "call-needed");
    overview(superAdmin, admin.id())
        .then()
        .body("checkedPhone", equalTo(PHONE))
        .body("phoneChanged", equalTo(true));
    helper.asAdministrator(
        "UPDATE core.practice SET phone = '%s' WHERE id = '%s'".formatted(PHONE, both.one().id()));
    overview(superAdmin, admin.id()).then().body("phoneChanged", equalTo(false));
    before = everything();
    recordCall(superAdmin, admin.id(), "1234", false)
        .then()
        .statusCode(422)
        .body("code", equalTo("call-wrong"))
        .body("wrong", equalTo(List.of("NUMBER_WRONG", "NOT_CONFIRMED")));
    recordCall(superAdmin, admin.id(), "02 5550 5678", true)
        .then()
        .statusCode(422)
        .body("wrong", equalTo(List.of("NUMBER_DIFFERENT")));
    assertThat(everything()).isEqualTo(before);
  }

  /** RESET_ADMIN_CALL: the others are told, and none of them gets the link. */
  @Test
  void afterTheCallAPracticeAdminIsResetOnce() {
    helper.asAdministrator(
        "UPDATE core.person SET role = 'PRACTICE_ADMIN' WHERE id = '%s'".formatted(staff.id()));
    var superAdmin = superAdmin();
    var superAdminId =
        helper.asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'").getFirst();
    practices.check(both.one(), PHONE);
    var start = clock.instant().truncatedTo(ChronoUnit.MICROS);

    var recorded = recordCall(superAdmin, admin.id(), "(02) 5550 1234", true);
    recorded.then().statusCode(200);
    assertThat(Instant.parse(recorded.jsonPath().getString("callCountsUntil")))
        .isEqualTo(start.plus(Duration.ofHours(1)));
    clock.forward(Duration.ofMinutes(1));
    // The same again records nothing, and the time doesn't begin again.
    assertThat(recordCall(superAdmin, admin.id(), PHONE, true).asString())
        .isEqualTo(recorded.asString());
    assertThat(entries("%"))
        .containsExactly(
            "RESET_CALL_RECORDED %s %s {\"NUMBER_CALLED\": {\"NEW\": \"%s\", \"OLD\": null}}"
                .formatted(superAdminId, admin.id(), PHONE));
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', phone, called_by, called_at = '%s') FROM core.reset_call WHERE person_id = '%s'"
                    .formatted(start, admin.id())))
        .containsExactly(PHONE + " " + superAdminId + " t");
    // It is about this person only.
    assertRefused(resetAdmin(superAdmin, staff.id(), 0, false), 409, "call-needed");

    resetAdmin(superAdmin, admin.id(), 0, false)
        .then()
        .statusCode(200)
        .body("state", equalTo("RESET"))
        .body("role", equalTo(ADMIN));
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
    var emails = sent();
    assertThat(emails)
        .extracting(Email::to)
        .containsExactlyInAnyOrder(admin.email(), staff.email());
    assertThat(emails)
        .filteredOn(email -> email.text().contains("#"))
        .extracting(Email::to)
        .containsExactly(admin.email());
    assertThat(emails)
        .filteredOn(email -> email.to().equals(staff.email()))
        .allSatisfy(email ->
            assertThat(email.text())
                .contains("was reset by FilesAcross, after a call to the practice."));

    // It didn't arrive: the same call serves the same reset once more.
    resetAdmin(superAdmin, admin.id(), 1, true).then().statusCode(200);
    helper.finishSetUp(sentToken());
    // But no second reset.
    assertRefused(resetAdmin(superAdmin, admin.id(), 2, false), 409, "call-needed");
    recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    resetAdmin(superAdmin, admin.id(), 2, false).then().statusCode(200);
    assertThat(entries("RESET_CALL_RECORDED")).hasSize(2);
  }

  @Test
  void aCallCountsOnlyForAShortTimeAndForTheNumberThatWasCalled() {
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    clock.forward(Duration.ofHours(1));
    overview(superAdmin, admin.id()).then().body("callCountsUntil", nullValue());
    assertRefused(resetAdmin(superAdmin, admin.id(), 0, false), 409, "call-needed");

    recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    practices.check(both.one(), "0255505678");
    assertRefused(resetAdmin(superAdmin, admin.id(), 0, false), 409, "call-needed");
    assertThat(entries("SIGN_IN_RESET")).isEmpty();

    // Also for the next link of an open reset.
    recordCall(superAdmin, admin.id(), "0255505678", true).then().statusCode(200);
    resetAdmin(superAdmin, admin.id(), 0, false).then().statusCode(200);
    clock.forward(Duration.ofHours(1));
    assertRefused(resetAdmin(superAdmin, admin.id(), 1, true), 409, "call-needed");
    recordCall(superAdmin, admin.id(), "0255505678", true).then().statusCode(200);
    resetAdmin(superAdmin, admin.id(), 1, true).then().statusCode(200);
  }

  /** ADMIN_RESETS_ADMIN, also themselves. Staff reset nobody, and the Super Admin no Staff. */
  @Test
  void theGateRefusesEverybodyElse() {
    helper.asAdministrator(
        "UPDATE core.person SET role = 'PRACTICE_ADMIN' WHERE id = '%s'".formatted(staff.id()));
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    recordCall(superAdmin, staff.id(), PHONE, true).then().statusCode(200);
    var before = everything();
    assertRefused(reset(session, staff.id(), 0, false), 403, "not-allowed");
    assertRefused(reset(session, admin.id(), 0, false), 403, "not-allowed");
    assertRefused(resetAdmin(session, staff.id(), 0, false), 403, "not-allowed");
    assertRefused(recordCall(session, staff.id(), PHONE, true), 403, "not-allowed");
    assertThat(everything()).isEqualTo(before);

    helper.asAdministrator(
        "UPDATE core.person SET role = 'STAFF' WHERE id = '%s'".formatted(staff.id()));
    before = everything();
    assertRefused(reset(practices.sessionOf(staff), staff.id(), 0, false), 403, "not-allowed");
    helper.asAdministrator(
        "DELETE FROM core.session WHERE started_at = '%s' AND person_id = '%s'"
            .formatted(clock.instant(), staff.id()));
    assertRefused(resetAdmin(superAdmin, staff.id(), 0, false), 403, "not-allowed");
    assertRefused(recordCall(superAdmin, staff.id(), PHONE, true), 403, "not-allowed");
    assertRefused(overview(superAdmin, staff.id()), 403, "not-allowed");
    assertThat(entries("SIGN_IN_RESET")).isEmpty();
  }

  /** OTHER_PRACTICE. */
  @Test
  void whoBelongsToAnotherPracticeIsNotFound() {
    var superAdmin = superAdmin();
    var other = practices.person(both.other(), STAFF).id();
    var otherAdmin = both.other().practiceAdmin();
    var nobody = UUID.randomUUID();
    var before = everything();
    for (var person : List.of(other, otherAdmin, nobody)) {
      assertThat(reset(session, person, 0, false).asString())
          .isEqualTo(reset(session, nobody, 0, false).asString());
      assertRefused(reset(session, person, 0, false), 404, "not-found");
      assertRefused(resetAdmin(superAdmin, person, 0, false), 404, "not-found");
      assertRefused(recordCall(superAdmin, person, PHONE, true), 404, "not-found");
      assertRefused(overview(superAdmin, person), 404, "not-found");
    }
    assertRefused(
        postIn(
            session,
            "/api/staff/practices/%s/team/people/%s/reset".formatted(both.other().id(), other),
            seen(0, false)),
        404,
        "not-found");
    assertRefused(
        getIn(
            superAdmin,
            "/api/staff/practices/%s/people/%s/reset".formatted(UUID.randomUUID(), admin.id())),
        404,
        "not-found");
    assertThat(everything()).isEqualTo(before);
    // Somebody who only is invited has nothing to reset.
    assertRefused(reset(session, both.one().invitation(), 1, false), 404, "not-found");
    assertRefused(
        postIn(session, own("/team/people/%s/reset".formatted(staff.id())), "{}"),
        400,
        "bad-request");
  }

  /** Whoever resets sees it, and can send another one. */
  @Test
  void anEmailThatDidNotArriveIsSentAgain() {
    reset(session, staff.id(), 0, false).then().statusCode(200);
    var dead = sentToken();
    helper.asAdministrator(
        "UPDATE core.email SET report = 'RETURNED' WHERE template = 'SIGN_IN_RESET'");
    assertThat(inList(staff.id(), "emailState")).isEqualTo("RETURNED");
    reset(session, staff.id(), 1, true)
        .then()
        .statusCode(200)
        .body("emailState", equalTo("NOT_SENT"));
    // Nobody else hears of the same reset again.
    var emails = sent();
    assertThat(emails).extracting(Email::to).containsExactly(staff.email());
    assertLinkRefused(dead);
    helper.finishSetUp(SentEmails.tokenIn(emails.getFirst()));
  }

  private void limit(String key, int number) {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('reset-link.%s', %d)".formatted(key, number));
  }

  private static void assertLimit(Response answer, Instant nextAt) {
    assertRefused(answer, 429, "reset-limit");
    assertThat(Instant.parse(answer.jsonPath().getString("nextAt"))).isEqualTo(nextAt);
  }

  /** So that nobody can fill a mailbox, whoever sends. */
  @Test
  void onePersonGetsOnlySoManyLinksWithinADay() {
    limit("per-person-per-day", 2);
    var start = clock.instant();
    reset(session, staff.id(), 0, false).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    reset(session, staff.id(), 1, true).then().statusCode(200);
    var before = everything();
    var encryptions = countEncryptions();
    assertLimit(reset(session, staff.id(), 2, true), start.plus(Duration.ofDays(1)));
    assertThat(encryptions).hasValue(0);
    assertThat(everything()).isEqualTo(before);
    // The repeat of the last one has worked.
    reset(session, staff.id(), 1, true).then().statusCode(200);

    clock.stopAt(start.plus(Duration.ofDays(1)));
    session = practices.sessionOf(admin);
    reset(session, staff.id(), 2, true).then().statusCode(200);
  }

  /** So that one practice can't fill the queue that all of them share. */
  @Test
  void onePracticeSendsOnlySoManyLinksWithinADay() {
    limit("per-practice-per-day", 10);
    var start = clock.instant();
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        SELECT gen_random_uuid(), 'SIGN_IN_RESET', '%s', 'PERSON', '%s', gen_random_uuid(), '{}', '%s'
        FROM generate_series(1, 9)\
        """
            .formatted(start, admin.id(), both.one().id()));
    reset(session, staff.id(), 0, false).then().statusCode(200);
    assertLimit(reset(session, staff.id(), 1, true), start.plus(Duration.ofDays(1)));
    // The Super Admin and another practice aren't held up.
    recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    resetAdmin(superAdmin, admin.id(), 0, false).then().statusCode(200);
    var other = practices.person(both.other(), STAFF).id();
    postIn(
            practices.sessionOf(both.other(), ADMIN, null),
            "/api/staff/practices/%s/team/people/%s/reset".formatted(both.other().id(), other),
            seen(0, false))
        .then()
        .statusCode(200);
  }

  private static AtomicInteger countEncryptions() {
    var encryptions = new AtomicInteger();
    var real = new LocalSecretBox("dev-only-authenticator-key");
    QuarkusMock.installMockForType(
        new SecretBox() {
          @Override
          public byte[] close(byte[] secret, UUID owner) {
            encryptions.incrementAndGet();
            return real.close(secret, owner);
          }

          @Override
          public byte[] open(byte[] closed, UUID owner) {
            return real.open(closed, owner);
          }
        },
        SecretBox.class);
    return encryptions;
  }

  /** Nobody is locked out without a link that was prepared. */
  @Test
  void whenEncryptionFailsNothingEnds() {
    QuarkusMock.installMockForType(
        new SecretBox() {
          @Override
          public byte[] close(byte[] secret, UUID owner) {
            throw new TemporarilyUnavailableException("invented");
          }

          @Override
          public byte[] open(byte[] closed, UUID owner) {
            throw new TemporarilyUnavailableException("invented");
          }
        },
        SecretBox.class);
    var before = everything();
    assertRefused(reset(session, staff.id(), 0, false), 503, "temporarily-unavailable");
    assertThat(everything()).isEqualTo(before);
  }

  /** A Practice Admin whose reset is open can't manage the practice, so they don't count. */
  @Test
  void whoseResetIsOpenIsNotTheOneWhoStays() {
    helper.asAdministrator(
        "UPDATE core.person SET role = 'PRACTICE_ADMIN' WHERE id = '%s'".formatted(staff.id()));
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    recordCall(superAdmin, staff.id(), PHONE, true).then().statusCode(200);
    resetAdmin(superAdmin, staff.id(), 0, false).then().statusCode(200);

    assertThat(inList(staff.id(), "state")).isEqualTo("RESET");
    assertRefused(deleteIn(session, own("/team/people/" + admin.id())), 409, "last-practice-admin");
    assertRefused(
        postIn(session, own("/team/people/%s/role".formatted(admin.id())), Map.of("role", STAFF)),
        409,
        "last-practice-admin");

    // But they can be removed, and then the link is dead.
    var token = sentToken();
    deleteIn(session, own("/team/people/" + staff.id())).then().statusCode(204);
    assertLinkRefused(token);
    assertThat(inList(staff.id(), "state")).isNull();
    assertThat(
            helper.asAdministrator(
                "SELECT 1 FROM core.email WHERE person_id = '%s' AND template = 'SIGN_IN_RESET'"
                    .formatted(staff.id())))
        .isEmpty();
  }

  /** Whoever left hears nothing more of the others, also when an email waited. */
  @Test
  void whoIsRemovedGetsNoNewsOfTheOthers() {
    var third = joined(ADMIN);
    reset(session, staff.id(), 0, false).then().statusCode(200);
    deleteIn(session, own("/team/people/" + third.id())).then().statusCode(204);
    assertThat(sent())
        .extracting(Email::to)
        .containsExactlyInAnyOrder(staff.email(), admin.email());
  }

  @Test
  void whileThePracticeIsSuspendedOnlyTheSuperAdminResets() {
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    practices.suspend(both.one());
    assertRefused(reset(session, staff.id(), 0, false), 403, "practice-suspended");
    recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    resetAdmin(superAdmin, admin.id(), 0, false).then().statusCode(200);
    assertThat(sentToken()).isNotEmpty();
  }

  /** What the Super Admin does that waits for somebody else. */
  enum Waiting {
    CREATE_PRACTICE,
    INVITE,
    SEND_AGAIN,
    CANCEL,
    RECORD_CHECK,
    RECORD_CALL,
    RESET,
    DECIDE_ENTRY_CALL
  }

  /** The private command reset the Super Admin after the gate had let the request in. */
  @ParameterizedTest
  @EnumSource(Waiting.class)
  void aSuperAdminWhoIsResetWhileWaitingChangesNothing(Waiting what) throws Exception {
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    if (what == Waiting.RESET) {
      recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    }
    var form = UUID.randomUUID();
    var before = new String[1];
    var answer =
        helper.whileOneWaits(
            what == Waiting.CREATE_PRACTICE
                ? "SELECT pg_advisory_xact_lock(hashtext('filesacross new practice'))"
                : LOCK,
            () ->
                switch (what) {
                  case CREATE_PRACTICE ->
                      postIn(
                          superAdmin,
                          "/api/staff/practices",
                          Map.of(
                              "form",
                              form,
                              "name",
                              "Invented Third",
                              "abn",
                              remember("98999999903"),
                              "sharesAbnWith",
                              List.of()));
                  case INVITE ->
                      postIn(
                          superAdmin,
                          own("/invitations"),
                          Map.of("form", form, "name", NAME, "email", GUEST));
                  case SEND_AGAIN ->
                      postIn(
                          superAdmin,
                          "/api/staff/invitations/%s/send-again".formatted(both.one().invitation()),
                          Map.of("email", GUEST, "timesSent", 1));
                  case CANCEL ->
                      deleteIn(superAdmin, "/api/staff/invitations/" + both.one().invitation());
                  case RECORD_CHECK ->
                      postIn(
                          superAdmin,
                          own("/checks/abn"),
                          Map.of(
                              "version",
                              1,
                              "timesRecorded",
                              0,
                              "registerName",
                              "Invented",
                              "confirmed",
                              true));
                  case RECORD_CALL -> recordCall(superAdmin, admin.id(), PHONE, true);
                  case RESET -> resetAdmin(superAdmin, admin.id(), 0, false);
                  case DECIDE_ENTRY_CALL -> confirmEntryCall(superAdmin);
                },
            () -> {
              helper.reset();
              before[0] = everything();
            });
    assertRefused(answer, 401, "not-signed-in");
    assertThat(everything()).isEqualTo(before[0]);
  }

  /** The private command ends the same things, and only says so by email. */
  @Test
  void thePrivateCommandTellsTheSuperAdminWithoutALink() {
    var account = helper.accountWithCodes();
    var computer = helper.rememberComputer(account.app());
    clock.forward(Duration.ofSeconds(30));
    var signedIn = helper.signedIn(account.app());
    for (var time = 0; time < 5; time++) {
      helper.signIn(SignInHelper.EMAIL, WRONG_PASSWORD, "000000").then().statusCode(403);
    }
    var token = helper.reset();

    assertThat(helper.stateOf(signedIn)).isEqualTo("ENDED");
    assertThat(helper.isRemembered(computer)).isFalse();
    assertNothingLeft(
        helper.asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'").getFirst());
    var emails = sent();
    assertThat(emails).extracting(Email::to).containsExactly(SignInHelper.EMAIL);
    assertThat(emails.getFirst().text())
        .contains("private command")
        .doesNotContain("://", "#", token);
    // Set-up starts again, and the lock doesn't wait there.
    var next = helper.accountWithCodes(token);
    helper.signedIn(next.app());
    // Nobody of a practice noticed.
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
  }

  private void toTheNextSession() {
    session = practices.sessionOf(admin);
  }

  private String checkedAndSuperAdmin() {
    var superAdmin = superAdmin();
    practices.check(both.one(), PHONE);
    return superAdmin;
  }

  /** Everything ends for a Practice Admin too, signed in on two computers and locked. */
  @Test
  void whatAPracticeAdminSignsInWithEndsToo() {
    var person = joined(ADMIN);
    var computer = helper.rememberComputer(GUEST, person.app());
    var signedIn = signIn(person);
    for (var time = 0; time < 5; time++) {
      helper.signIn(GUEST, WRONG_PASSWORD, "000000").then().statusCode(403);
    }
    var superAdmin = checkedAndSuperAdmin();
    recordCall(superAdmin, person.id(), PHONE, true).then().statusCode(200);
    resetAdmin(superAdmin, person.id(), 0, false).then().statusCode(200);

    assertThat(helper.stateOf(signedIn)).isEqualTo("ENDED");
    assertThat(helper.isRemembered(computer)).isFalse();
    assertNothingLeft(person.id());
    clock.forward(Duration.ofSeconds(30));
    var code = person.app().codeAt(clock.instant());
    assertRefused(helper.signIn(GUEST, PASSWORD, code), 403, "sign-in-refused");
    assertRefused(helper.signInOn(computer, GUEST, PASSWORD), 403, "sign-in-refused");
    assertRefused(recoverAs(person.recoveryCodes().getFirst()), 403, "sign-in-refused");
    var account = helper.accountWithCodes(sentToken());
    // The lock ended too.
    var again = sessionIn(helper.signIn(GUEST, PASSWORD, account.app().codeAt(clock.instant())));
    helper.session(again).then().body("role", equalTo(ADMIN));
  }

  /** The detour around the call: Staff, a reset, and a Practice Admin again. */
  @Test
  void whoeverWasMadeStaffIsStillResetOnlyAfterACall() {
    var person = joined(ADMIN);
    assertThat(inList(person.id(), "resetNeedsCall")).isEqualTo("true");
    assertThat(inList(staff.id(), "resetNeedsCall")).isEqualTo("false");
    changeRole(session, person.id(), STAFF).then().statusCode(204);
    assertThat(inList(person.id(), "resetNeedsCall")).isEqualTo("true");
    var before = everything();
    assertRefused(reset(session, person.id(), 0, false), 403, "not-allowed");
    assertThat(everything()).isEqualTo(before);

    var superAdmin = checkedAndSuperAdmin();
    // The History was emptied with the sign-in of the Super Admin.
    changeRole(session, person.id(), ADMIN).then().statusCode(204);
    changeRole(session, person.id(), STAFF).then().statusCode(204);
    assertRefused(resetAdmin(superAdmin, person.id(), 0, false), 409, "call-needed");
    recordCall(superAdmin, person.id(), PHONE, true).then().statusCode(200);
    resetAdmin(superAdmin, person.id(), 0, false)
        .then()
        .statusCode(200)
        .body("role", equalTo(STAFF));
    assertRefused(reset(session, person.id(), 1, true), 403, "not-allowed");
  }

  /** The last step of the detour, also for somebody who never was a Practice Admin. */
  @Test
  void nobodyBecomesAPracticeAdminWhileTheResetIsOpen() {
    reset(session, staff.id(), 0, false).then().statusCode(200);
    var token = sentToken();
    var before = everything();
    assertRefused(changeRole(session, staff.id(), ADMIN), 409, "reset-open");
    // What they are already is no change.
    changeRole(session, staff.id(), STAFF).then().statusCode(204);
    assertThat(everything()).isEqualTo(before);
    helper.finishSetUp(token);
    changeRole(session, staff.id(), ADMIN).then().statusCode(204);
  }

  @Test
  void afterSevenDaysSomebodyWhoWasMadeStaffCountsAsStaff() {
    var person = joined(ADMIN);
    var changed = clock.instant();
    changeRole(session, person.id(), STAFF).then().statusCode(204);

    clock.stopAt(changed.plus(Duration.ofDays(7)).minusSeconds(1));
    toTheNextSession();
    assertThat(inList(person.id(), "resetNeedsCall")).isEqualTo("true");
    assertRefused(reset(session, person.id(), 0, false), 403, "not-allowed");

    clock.stopAt(changed.plus(Duration.ofDays(7)));
    assertThat(inList(person.id(), "resetNeedsCall")).isEqualTo("false");
    reset(session, person.id(), 0, false).then().statusCode(200);
  }

  /** At the same moment as the change to Staff, in both orders. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void becomingStaffAtThatMomentAllowsNoReset(boolean roleFirst) throws Exception {
    var person = joined(ADMIN);
    Callable<Response> role = () -> changeRole(session, person.id(), STAFF);
    Callable<Response> reset = () -> reset(session, person.id(), 0, false);
    var answers =
        roleFirst ? helper.whileLocked(LOCK, role, reset) : helper.whileLocked(LOCK, reset, role);
    answers.get(roleFirst ? 0 : 1).get().then().statusCode(204);
    assertRefused(answers.get(roleFirst ? 1 : 0).get(), 403, "not-allowed");
    assertThat(entries("SIGN_IN_RESET")).isEmpty();
  }

  /** At the same moment as the change to a Practice Admin: only one of the two can happen. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void becomingAPracticeAdminMeetsTheReset(boolean roleFirst) throws Exception {
    Callable<Response> role = () -> changeRole(session, staff.id(), ADMIN);
    Callable<Response> reset = () -> reset(session, staff.id(), 0, false);
    var answers =
        roleFirst ? helper.whileLocked(LOCK, role, reset) : helper.whileLocked(LOCK, reset, role);
    var changed = answers.get(roleFirst ? 0 : 1).get();
    var ended = answers.get(roleFirst ? 1 : 0).get();
    // The reset prepares its link in between, so the other one can still come before it.
    if (changed.statusCode() == 204) {
      assertRefused(ended, 403, "not-allowed");
      assertThat(entries("SIGN_IN_RESET")).isEmpty();
    } else {
      assertThat(roleFirst).isFalse();
      assertRefused(changed, 409, "reset-open");
      ended.then().statusCode(200);
      assertThat(entries("ROLE_CHANGED")).isEmpty();
    }
  }

  /** Whoever had the sign-in could have invited somebody. */
  @Test
  void theOpenInvitationsOfWhoeverIsResetEnd() {
    var person = joined(ADMIN);
    var theirs = signIn(person);
    var form =
        Map.of(
            "form",
            UUID.randomUUID(),
            "name",
            NAME,
            "email",
            remember("lee.guest@clinic.example"),
            "role",
            ADMIN);
    var invited = postIn(theirs, own("/team/invitations"), form);
    invited.then().statusCode(200);
    var token = sentToken();
    var superAdmin = checkedAndSuperAdmin();
    var superAdminId =
        helper.asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'").getFirst();
    recordCall(superAdmin, person.id(), PHONE, true).then().statusCode(200);
    resetAdmin(superAdmin, person.id(), 0, false).then().statusCode(200);

    assertLinkRefused(token);
    var id = invited.jsonPath().getString("id");
    assertThat(inList(id, "state")).isNull();
    assertThat(entries("INVITATION_CANCELLED"))
        .containsExactly("INVITATION_CANCELLED %s %s {}".formatted(superAdminId, id));
    // Those of anybody else stay.
    assertThat(inList(both.one().invitation(), "state")).isEqualTo("WAITING");
  }

  private void linksSentBefore(Object actor, Object person, int number) {
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        SELECT gen_random_uuid(), 'RESET_LINK_SENT_AGAIN', '%s', 'PERSON', '%s', '%s', '{}', '%s'
        FROM generate_series(1, %d)\
        """
            .formatted(clock.instant(), actor, person, both.one().id(), number));
  }

  /** So that a Practice Admin can't keep the Super Admin from helping, or the other way round. */
  @Test
  void theLinksOfTheSuperAdminAreCountedApart() {
    limit("per-person-per-day", 2);
    var superAdmin = checkedAndSuperAdmin();
    var superAdminId =
        helper.asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'").getFirst();
    var start = clock.instant();
    linksSentBefore(staff.id(), admin.id(), 2);
    linksSentBefore(superAdminId, staff.id(), 2);

    reset(session, staff.id(), 0, false).then().statusCode(200);
    recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    resetAdmin(superAdmin, admin.id(), 0, false).then().statusCode(200);
    resetAdmin(superAdmin, admin.id(), 1, true).then().statusCode(200);
    assertLimit(resetAdmin(superAdmin, admin.id(), 2, true), start.plus(Duration.ofDays(1)));
  }

  /** Whoever isn't a Practice Admin any more hears nothing that is meant for one. */
  @Test
  void whoeverIsMadeStaffGetsNoNewsThatStillWaits() {
    var person = joined(ADMIN);
    reset(session, staff.id(), 0, false).then().statusCode(200);
    changeRole(session, person.id(), STAFF).then().statusCode(204);
    assertThat(sent())
        .extracting(Email::to)
        .containsExactlyInAnyOrder(staff.email(), admin.email());
  }

  /** Another email to that address makes no sense, whoever sends it. */
  @ParameterizedTest
  @ValueSource(strings = {"NO_MAILBOX", "COMPLAINT"})
  void noOtherLinkGoesToAHopelessAddress(String report) {
    var superAdmin = checkedAndSuperAdmin();
    recordCall(superAdmin, admin.id(), PHONE, true).then().statusCode(200);
    var second = joined(ADMIN);
    var theirs = signIn(second);
    reset(theirs, staff.id(), 0, false).then().statusCode(200);
    resetAdmin(superAdmin, admin.id(), 0, false).then().statusCode(200);
    var token =
        sent().stream()
            .filter(email -> email.to().equals(staff.email()))
            .filter(email -> email.text().contains("#"))
            .map(SentEmails::tokenIn)
            .findFirst()
            .orElseThrow();
    helper.asAdministrator(
        "UPDATE core.email SET report = '%s' WHERE template = 'SIGN_IN_RESET'".formatted(report));

    var before = everything();
    var encryptions = countEncryptions();
    assertRefused(reset(theirs, staff.id(), 1, true), 409, "address-hopeless");
    assertRefused(resetAdmin(superAdmin, admin.id(), 1, true), 409, "address-hopeless");
    assertThat(encryptions).hasValue(0);
    assertThat(everything()).isEqualTo(before);

    // Whoever could still set it up can be reset again.
    helper.finishSetUp(token);
    reset(theirs, staff.id(), 1, false).then().statusCode(200);
  }

  /** The time of the session ends while the request waits, for each kind of person. */
  @ParameterizedTest
  @ValueSource(strings = {"SUPER_ADMIN", "SUPER_ADMIN_ABOUT_A_CALL", "PRACTICE_ADMIN"})
  void whoseSessionEndsWhileWaitingChangesNothing(String who) throws Exception {
    var superAdmin = superAdmin();
    var before = new String[1];
    var answer =
        helper.whileOneWaits(
            LOCK,
            () ->
                switch (who) {
                  case "SUPER_ADMIN" ->
                      deleteIn(superAdmin, "/api/staff/invitations/" + both.one().invitation());
                  case "SUPER_ADMIN_ABOUT_A_CALL" -> confirmEntryCall(superAdmin);
                  default -> changeRole(session, staff.id(), ADMIN);
                },
            () -> {
              before[0] = everything();
              clock.forward(Duration.ofHours(8));
            });
    assertRefused(answer, 401, "not-signed-in");
    assertThat(everything()).isEqualTo(before[0]);
  }

  /** Within a practice, where nobody sees the Super Admin, a lookup asks everything again. */
  @Test
  void aSuperAdminNeedsTheirOwnCompleteSession() {
    var superAdmin = superAdmin();
    var id =
        UUID.fromString(
            helper
                .asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'")
                .getFirst());
    assertThat(callerInPractice(id, superAdmin)).isInstanceOf(Caller.Person.class);
    assertThat(callerInPractice(admin.id(), superAdmin)).isInstanceOf(Caller.Visitor.class);
    assertThat(callerInPractice(id, session)).isInstanceOf(Caller.Visitor.class);
    helper.asAdministrator(
        "UPDATE core.session SET step = 'SAVE_CODES' WHERE person_id = '%s'".formatted(id));
    assertThat(callerInPractice(id, superAdmin)).isInstanceOf(Caller.Visitor.class);
    helper.asAdministrator(
        "UPDATE core.session SET step = NULL WHERE person_id = '%s'".formatted(id));
    clock.forward(Duration.ofHours(8));
    assertThat(callerInPractice(id, superAdmin)).isInstanceOf(Caller.Visitor.class);
  }

  private Caller callerInPractice(UUID person, String token) {
    return transactions.run(
        PracticeScope.of(both.one().id()),
        connection ->
            Sessions.callerNow(connection, SignedIn.with(person, token), clock.instant()));
  }

  /** A second link before the worker has run: the news of the first one is still sent. */
  @Test
  void theNewsStillGoesOutWhenAnotherLinkFollowsAtOnce() {
    reset(session, staff.id(), 0, false).then().statusCode(200);
    reset(session, staff.id(), 1, true).then().statusCode(200);
    var emails = sent();
    assertThat(emails)
        .extracting(Email::to)
        .containsExactlyInAnyOrder(staff.email(), admin.email());
    assertThat(emails)
        .filteredOn(email -> email.to().equals(admin.email()))
        .allSatisfy(email -> assertThat(email.text()).contains("The sign-in of another person"));
  }

  /** The person must hear that the password was changed, also when a reset follows at once. */
  @Test
  void theNewsOfAChangedPasswordStillGoesOutAfterAReset() {
    var person = joined(STAFF);
    var theirs = signIn(person);
    clock.forward(Duration.ofSeconds(30));
    postIn(
            theirs,
            "/api/staff/password",
            Map.of(
                "password",
                PASSWORD,
                "code",
                person.app().codeAt(clock.instant()),
                "newPassword",
                remember("another invented password")))
        .then()
        .statusCode(204);
    reset(session, person.id(), 0, false).then().statusCode(200);
    assertThat(sent())
        .filteredOn(email -> email.to().equals(GUEST))
        .hasSize(2)
        .anySatisfy(email ->
            assertThat(email.text())
                .contains("Your password was changed", "Ask a Practice Admin of your practice"));
  }

  @Test
  void theOtherPracticeAdminHearsOfAResetToo() {
    joined(ADMIN);
    reset(session, staff.id(), 0, false).then().statusCode(200);
    var emails = sent();
    assertThat(emails)
        .extracting(Email::to)
        .containsExactlyInAnyOrder(staff.email(), admin.email(), GUEST);
    assertThat(emails)
        .filteredOn(email -> email.to().equals(GUEST))
        .allSatisfy(email -> assertThat(email.text()).doesNotContain("://", "#"));
  }

  /** The second one is told to try again, and that sends nothing more. */
  @Test
  void twoPracticeAdminsAtOnceLeaveOneWorkingLink() throws Exception {
    var theirs = signIn(joined(ADMIN));
    var first =
        helper.whileOneWaits(
            LOCK,
            () -> reset(session, staff.id(), 0, false),
            () ->
                assertRefused(reset(theirs, staff.id(), 0, false), 503, "temporarily-unavailable"));
    first.then().statusCode(200);
    reset(theirs, staff.id(), 0, false)
        .then()
        .statusCode(200)
        .body("state", equalTo("RESET"))
        .body("timesSent", equalTo(1));
    assertThat(entries("SIGN_IN_RESET")).hasSize(1);
    helper.finishSetUp(sentToken());
  }

  /** The places for encryption are for everybody. */
  @Test
  void onePracticeHasOneResetRunningAtATime() throws Exception {
    var other = practices.person(both.other(), STAFF).id();
    var otherSession = practices.sessionOf(both.other(), ADMIN, null);
    var first =
        helper.whileOneWaits(
            LOCK,
            () -> reset(session, staff.id(), 0, false),
            () -> {
              assertRefused(reset(session, staff.id(), 0, false), 503, "temporarily-unavailable");
              postIn(
                      otherSession,
                      "/api/staff/practices/%s/team/people/%s/reset"
                          .formatted(both.other().id(), other),
                      seen(0, false))
                  .then()
                  .statusCode(200);
            });
    first.then().statusCode(200);
  }
}
