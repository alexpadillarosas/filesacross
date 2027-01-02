package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.COMPUTER;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.deleteIn;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.post;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.server.encryption.LocalSecretBox;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestRecords;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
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

/** What a Practice Admin does with the people of the own practice (Story 1.9). */
@ServerTest
class TeamTest {

  private static final String NAME = remember("Lee Invented-Member");
  private static final String GUEST = remember("lee.member@clinic.example");
  private static final String OTHER_GUEST = remember("lee.other@clinic.example");
  private static final String ADMIN = "PRACTICE_ADMIN";
  private static final String STAFF = "STAFF";

  /** While another transaction holds it, every change of the practice waits. */
  private static final String LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestRecords records;
  @Inject TwoPractices practices;
  @Inject EmailWorker worker;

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
    practices.check(both.one(), "0255501199");
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String path(String what) {
    return "/api/staff/practices/%s/team%s".formatted(both.one().id(), what);
  }

  private static Map<String, Object> form(String name, String email, String role) {
    var form = new HashMap<String, Object>();
    form.put("form", UUID.randomUUID());
    form.put("name", name);
    form.put("email", email);
    form.put("role", role);
    return form;
  }

  private Response invite(String by, Map<String, Object> form) {
    return postIn(by, path("/invitations"), form);
  }

  private String invited(String by, String email, String role) {
    var answer = invite(by, form(NAME, email, role));
    answer.then().statusCode(200);
    return answer.jsonPath().getString("id");
  }

  private Response sendAgain(String by, Object invitation, String email, int timesSent) {
    return postIn(
        by,
        path("/invitations/%s/send-again".formatted(invitation)),
        Map.of("email", email, "timesSent", timesSent));
  }

  private Response cancel(String by, Object invitation) {
    return deleteIn(by, path("/invitations/" + invitation));
  }

  private Response changeRole(String by, Object person, String role) {
    return postIn(by, path("/people/%s/role".formatted(person)), Map.of("role", role));
  }

  private Response remove(String by, Object person) {
    return deleteIn(by, path("/people/" + person));
  }

  /** What the list says beside this ID, or null. */
  private String seen(Object id, String what) {
    var answer = getIn(session, path(""));
    answer.then().statusCode(200).body("you", equalTo(admin.id().toString()));
    return answer.jsonPath().getString("people.find { it.id == '" + id + "' }?." + what);
  }

  /** The token in the one email that is sent now. */
  private String sentToken() {
    var before = SentEmails.all();
    worker.sendDue();
    var sent = SentEmails.all().stream().filter(email -> !before.contains(email)).toList();
    assertThat(sent).hasSize(1);
    return SentEmails.tokenIn(sent.getFirst());
  }

  /** The columns of a person that a test looks at. */
  private String stored(Object person, String columns) {
    return helper
        .asAdministrator(
            "SELECT concat_ws(' ', %s) FROM core.person WHERE id = '%s'".formatted(columns, person))
        .getFirst();
  }

  private int practiceAdmins() {
    return helper
        .asAdministrator(
            """
            SELECT id FROM core.person
            WHERE practice_id = '%s' AND role = 'PRACTICE_ADMIN' AND removed_at IS NULL\
            """
                .formatted(both.one().id()))
        .size();
  }

  /** Type, who did it and about whom. */
  private List<String> entries(String like) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_id, subject_id, details) FROM core.history
        WHERE type LIKE '%s' AND practice_id = '%s' ORDER BY happened_at, ctid\
        """
            .formatted(like, both.one().id()));
  }

  private String everything() {
    return rows() + helper.asAdministrator("SELECT count(*) FROM core.history");
  }

  /** Without the History. */
  private String rows() {
    return helper
        .asAdministrator(
            """
            SELECT (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.person t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.invitation t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.set_up_link t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.email t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.remembered_computer t)
              || (SELECT string_agg(t::text, ' ' ORDER BY person_id, code_hash)
                  FROM core.recovery_code t)\
            """)
        .getFirst();
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private void secondPracticeAdmin() {
    changeRole(session, staff.id(), ADMIN).then().statusCode(204);
  }

  /** INVITE_STAFF, with each role that a practice has. */
  @ParameterizedTest
  @ValueSource(strings = {ADMIN, STAFF})
  void somebodyIsInvitedAndJoinsWithThatRole(String role) {
    var answer =
        invite(session, form("  Lee  Invented-Member ", " Lee.Member@clinic.example", role));
    answer
        .then()
        .statusCode(200)
        .body("name", equalTo(NAME))
        .body("email", equalTo(GUEST))
        .body("role", equalTo(role))
        .body("state", equalTo("WAITING"))
        .body("emailState", equalTo("NOT_SENT"));
    var id = answer.jsonPath().getString("id");
    assertThat(SentEmails.all()).isEmpty();
    assertThat(entries("%"))
        .containsExactly(
            // With the address, so that the practice sees where its link went.
            "INVITATION_SENT %s %s {\"ROLE\": \"%s\", \"EMAIL\": {\"NEW\": \"%s\", \"OLD\": null}}"
                .formatted(admin.id(), id, role, GUEST));

    var account = helper.accountWithCodes(sentToken());
    assertThat(SentEmails.all().getFirst().text())
        .contains(
            "as %s of %s."
                .formatted(role.equals(ADMIN) ? "a Practice Admin" : "Staff", both.one().name()))
        .doesNotContain(NAME);

    assertThat(seen(id, "state")).isEqualTo("JOINED");
    assertThat(seen(id, "role")).isEqualTo(role);
    var theirs = sessionIn(helper.signIn(GUEST, PASSWORD, account.app().codeAt(clock.instant())));
    helper
        .session(theirs)
        .then()
        .body("role", equalTo(role))
        .body("practice", equalTo(both.one().id().toString()));
    getIn(theirs, path("")).then().statusCode(role.equals(ADMIN) ? 200 : 403);
  }

  @Test
  void everythingWrongIsNamedTogether() {
    var before = everything();
    invite(session, form(" \u200b", "not an address", null))
        .then()
        .statusCode(422)
        .body("code", equalTo("invitation-wrong"))
        .body("wrong", equalTo(List.of("NAME_MISSING", "EMAIL_WRONG", "ROLE_MISSING")));
    assertRefused(invite(session, form(NAME, GUEST, "SUPER_ADMIN")), 400, "bad-request");
    assertRefused(changeRole(session, staff.id(), "SUPER_ADMIN"), 400, "bad-request");
    var withoutForm = form(NAME, GUEST, STAFF);
    withoutForm.remove("form");
    assertRefused(invite(session, withoutForm), 400, "bad-request");
    assertThat(everything()).isEqualTo(before);
  }

  /** A lost answer: the same press again, also at the same moment. */
  @Test
  void theSameFormInvitesOnce() throws Exception {
    var form = form(NAME, GUEST, STAFF);
    var other = practices.sessionOf(both.other(), ADMIN, null);
    var theirs = "/api/staff/practices/%s/team/invitations".formatted(both.other().id());
    var first =
        helper.whileOneWaits(
            LOCK,
            () -> invite(session, form),
            () -> {
              assertRefused(invite(session, form), 503, "temporarily-unavailable");
              // Another practice isn't held up.
              postIn(other, theirs, form(NAME, OTHER_GUEST, STAFF)).then().statusCode(200);
            });
    first.then().statusCode(200);
    assertThat(invite(session, form).asString()).isEqualTo(first.asString());
    assertThat(entries("%")).hasSize(1);

    // Another role is another invitation, and this form was used.
    var changed = new HashMap<>(form);
    changed.put("role", ADMIN);
    assertRefused(invite(session, changed), 409, "form-used");
  }

  /** EMAIL_ELSEWHERE: whoever has the address, the answer is the same to the letter. */
  @Test
  void aTakenAddressSaysNothingAboutWhoHasIt() {
    helper.account();
    helper.asAdministrator("TRUNCATE core.history");
    var before = rows();
    var expected = invite(session, form(NAME, staff.email(), STAFF));
    assertRefused(expected, 409, "email-taken");
    for (var taken :
        List.of(
            SignInHelper.EMAIL,
            both.one().invitation() + "@clinic.example",
            practices.person(both.other(), ADMIN).email(),
            practices.person(both.other(), STAFF).email(),
            both.other().invitation() + "@clinic.example")) {
      var answer = invite(session, form(NAME, taken, STAFF));
      assertThat(answer.statusCode()).isEqualTo(409);
      assertThat(answer.asString()).isEqualTo(expected.asString());
    }
    // Also for the correction of an open one.
    var correction =
        sendAgain(
            session, both.one().invitation(), both.other().invitation() + "@clinic.example", 1);
    assertThat(correction.asString()).isEqualTo(expected.asString());
    assertThat(rows()).isEqualTo(before);
    // The entries don't say either who has it. A new invitation has no ID yet.
    var refusal = "INVITATION_REFUSED %s {}".formatted(admin.id());
    assertThat(entries("%"))
        .hasSize(7)
        .startsWith(refusal, refusal, refusal, refusal, refusal, refusal)
        .endsWith("INVITATION_REFUSED %s %s {}".formatted(admin.id(), both.one().invitation()));
  }

  private void limit(int emails) {
    helper.asAdministrator("DELETE FROM core.setting WHERE key = 'invitation.emails-per-day'");
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('invitation.emails-per-day', %d)".formatted(emails));
  }

  private static void assertLimit(Response answer, Instant nextAt) {
    assertRefused(answer, 429, "invitation-limit");
    assertThat(Instant.parse(answer.jsonPath().getString("nextAt"))).isEqualTo(nextAt);
  }

  /** Whoever sends in the practice, and however. Only the time makes room again. */
  @Test
  void aPracticeSendsOnlySoManyInvitationsWithinADay() {
    limit(10);
    secondPracticeAdmin();
    var second = practices.sessionOf(staff);
    var superAdmin = helper.signedIn(helper.account());
    var bySuperAdmin = "/api/staff/practices/%s/invitations".formatted(both.one().id());
    var start = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    clock.stopAt(start);

    var form = form(NAME, GUEST, STAFF);
    var first = invite(session, form);
    first.then().statusCode(200);
    var invitation = first.jsonPath().getString("id");
    clock.forward(Duration.ofMinutes(1));
    for (var time = 1; time <= 3; time++) {
      sendAgain(session, invitation, GUEST, time).then().statusCode(200);
    }
    for (var time = 0; time < 2; time++) {
      assertRefused(invite(session, form(NAME, admin.email(), STAFF)), 409, "email-taken");
      assertRefused(sendAgain(second, invitation, admin.email(), 4), 409, "email-taken");
    }
    var ofSecond = invited(second, OTHER_GUEST, STAFF);
    // Nine now. What the Super Admin sends, or tries to, isn't counted.
    var otherForm = form(NAME, "lee.platform@clinic.example", null);
    otherForm.remove("role");
    postIn(superAdmin, bySuperAdmin, otherForm).then().statusCode(200);
    otherForm.put("form", UUID.randomUUID());
    assertRefused(postIn(superAdmin, bySuperAdmin, otherForm), 409, "email-taken");
    // Neither cancelling nor the end of whoever sent it frees a place.
    cancel(session, ofSecond).then().statusCode(204);
    invited(second, OTHER_GUEST, STAFF);
    remove(session, staff.id()).then().statusCode(204);

    var before = everything();
    var encryptions = countEncryptions();
    var next = start.plus(Duration.ofDays(1));
    assertLimit(invite(session, form("Lee", "lee.eleven@clinic.example", STAFF)), next);
    // A taken address is not even looked for.
    assertLimit(invite(session, form(NAME, admin.email(), STAFF)), next);
    assertLimit(sendAgain(session, invitation, GUEST, 4), next);
    // The same press as before, whose answer was lost, has worked.
    sendAgain(session, invitation, GUEST, 3).then().statusCode(200).body("timesSent", equalTo(4));
    invite(session, form).then().statusCode(200).body("id", equalTo(invitation));
    assertThat(everything()).isEqualTo(before);
    assertThat(encryptions).hasValue(0);

    // Neither another practice nor the Super Admin is held up.
    var other = practices.sessionOf(both.other(), ADMIN, null);
    var theirs = "/api/staff/practices/%s/team/invitations".formatted(both.other().id());
    postIn(other, theirs, form(NAME, "lee.elsewhere@clinic.example", STAFF)).then().statusCode(200);
    otherForm.put("email", "lee.late@clinic.example");
    postIn(superAdmin, bySuperAdmin, otherForm).then().statusCode(200);

    clock.stopAt(next.minusSeconds(1));
    session = practices.sessionOf(admin);
    assertLimit(sendAgain(session, invitation, GUEST, 4), next);
    clock.stopAt(next);
    sendAgain(session, invitation, GUEST, 4).then().statusCode(200);
    assertLimit(sendAgain(session, invitation, GUEST, 5), next.plus(Duration.ofMinutes(1)));
    // The setting counts at once.
    limit(11);
    sendAgain(session, invitation, GUEST, 5).then().statusCode(200);
  }

  @Test
  void eachEntryHasTheTimeOfItsAction() {
    var start = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    clock.stopAt(start);
    var step = Duration.ofMinutes(1);
    var invitation = invited(session, GUEST, STAFF);
    clock.forward(step);
    assertRefused(invite(session, form(NAME, GUEST, STAFF)), 409, "email-taken");
    clock.forward(step);
    sendAgain(session, invitation, GUEST, 1).then().statusCode(200);
    clock.forward(step);
    cancel(session, invitation).then().statusCode(204);
    clock.forward(step);
    changeRole(session, staff.id(), ADMIN).then().statusCode(204);
    clock.forward(step);
    remove(session, staff.id()).then().statusCode(204);

    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, extract(epoch FROM happened_at)::bigint)
                FROM core.history WHERE practice_id = '%s' ORDER BY happened_at\
                """
                    .formatted(both.one().id())))
        .containsExactly(
            "INVITATION_SENT " + start.getEpochSecond(),
            "INVITATION_REFUSED " + start.plus(step).getEpochSecond(),
            "INVITATION_SENT_AGAIN " + start.plus(step.multipliedBy(2)).getEpochSecond(),
            "INVITATION_CANCELLED " + start.plus(step.multipliedBy(3)).getEpochSecond(),
            "ROLE_CHANGED " + start.plus(step.multipliedBy(4)).getEpochSecond(),
            "PERSON_REMOVED " + start.plus(step.multipliedBy(5)).getEpochSecond());
  }

  /** An address that can't be used costs no encryption, which another service may do. */
  @Test
  void whatSendsNothingEncryptsNothing() {
    var encryptions = countEncryptions();
    assertRefused(invite(session, form(NAME, staff.email(), STAFF)), 409, "email-taken");
    assertRefused(sendAgain(session, UUID.randomUUID(), GUEST, 1), 404, "not-found");
    sendAgain(session, both.one().invitation(), GUEST, 7).then().statusCode(409);
    assertThat(encryptions).hasValue(0);
    invited(session, GUEST, STAFF);
    assertThat(encryptions).hasValue(1);
  }

  /** From now on. */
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

  /** TEMPORARILY_UNAVAILABLE promises that this press sent nothing. */
  @Test
  void whenEncryptionFailsNothingIsSent() {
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
    assertRefused(invite(session, form(NAME, GUEST, STAFF)), 503, "temporarily-unavailable");
    assertRefused(
        sendAgain(session, both.one().invitation(), GUEST, 1), 503, "temporarily-unavailable");
    assertThat(everything()).isEqualTo(before);
  }

  /** ROLE_CHANGED, while that person is signed in. */
  @Test
  void aNewRoleCountsFromTheNextRequest() {
    secondPracticeAdmin();
    var theirs = practices.sessionOf(staff);
    getIn(theirs, path("")).then().statusCode(200);

    changeRole(session, staff.id(), STAFF).then().statusCode(204);

    assertRefused(getIn(theirs, path("")), 403, "not-allowed");
    helper.session(theirs).then().statusCode(200).body("role", equalTo(STAFF));
    assertThat(seen(staff.id(), "role")).isEqualTo(STAFF);
    // The same again changes nothing, and records nothing.
    changeRole(session, staff.id(), STAFF).then().statusCode(204);
    assertThat(entries("%"))
        .containsExactly(
            "ROLE_CHANGED %s %s {\"ROLE\": {\"NEW\": \"PRACTICE_ADMIN\", \"OLD\": \"STAFF\"}}"
                .formatted(admin.id(), staff.id()),
            "ROLE_CHANGED %s %s {\"ROLE\": {\"NEW\": \"STAFF\", \"OLD\": \"PRACTICE_ADMIN\"}}"
                .formatted(admin.id(), staff.id()));
  }

  private record Joined(String id, AuthenticatorApp app, List<String> recoveryCodes) {}

  /** Somebody with a password, an app and saved recovery codes, who is signed out. */
  private Joined joined(String email, String role) {
    var id = invited(session, email, role);
    var account = helper.accountWithCodes(sentToken());
    return new Joined(id, account.app(), account.recoveryCodes());
  }

  /** REMOVED: signed in on two computers, of which one is remembered. */
  @Test
  void aRemovedPersonIsSignedOutEverywhereAndCannotComeBack() {
    var person = joined(GUEST, STAFF);
    var computer = helper.rememberComputer(GUEST, person.app());
    clock.forward(Duration.ofSeconds(30));
    var one = sessionIn(helper.signIn(GUEST, PASSWORD, person.app().codeAt(clock.instant())));
    clock.forward(Duration.ofSeconds(30));
    var two = sessionIn(helper.signIn(GUEST, PASSWORD, person.app().codeAt(clock.instant())));
    clock.forward(Duration.ofSeconds(30));
    getIn(one, "/api/staff/practices/" + both.one().id()).then().statusCode(200);

    remove(session, person.id()).then().statusCode(204);

    for (var ended : List.of(one, two)) {
      assertRefused(getIn(ended, "/api/staff/practices/" + both.one().id()), 401, "not-signed-in");
      assertThat(helper.stateOf(ended)).isEqualTo("ENDED");
    }
    assertThat(helper.isRemembered(computer)).isFalse();
    var code = person.app().codeAt(clock.instant());
    assertRefused(helper.signIn(GUEST, PASSWORD, code), 403, "sign-in-refused");
    assertRefused(helper.signInOn(computer, GUEST, PASSWORD), 403, "sign-in-refused");
    assertRefused(
        helper.signInWith(
            helper.otherAddress(),
            null,
            Map.of(
                "email",
                GUEST,
                "password",
                PASSWORD,
                "recoveryCode",
                person.recoveryCodes().getFirst())),
        403,
        "sign-in-refused");
    for (var table : List.of("session", "remembered_computer", "recovery_code", "set_up_link")) {
      assertThat(
              helper.asAdministrator(
                  "SELECT 1 FROM core.%s WHERE person_id = '%s'".formatted(table, person.id())))
          .as(table)
          .isEmpty();
    }
    assertThat(
            helper.asAdministrator(
                """
                SELECT 1 FROM core.set_up_link WHERE invitation_id = '%1$s'
                UNION ALL SELECT 1 FROM core.email WHERE invitation_id = '%1$s'\
                """
                    .formatted(person.id())))
        .isEmpty();
    // The History has only the ID, and here is the name that belongs to it.
    assertThat(stored(person.id(), "name, password_hash, authenticator_secret, set_up_at"))
        .isEqualTo(NAME);
    assertThat(entries("SIGNED_IN"))
        .contains(
            "SIGNED_IN %1$s %1$s {\"METHOD\": \"AUTHENTICATOR_CODE\"}".formatted(person.id()));
    assertThat(seen(person.id(), "state")).isNull();

    // The answer was lost, so the same page sends it again.
    remove(session, person.id()).then().statusCode(204);
    assertThat(entries("PERSON_REMOVED"))
        .containsExactly(
            "PERSON_REMOVED %s %s {\"ROLE\": \"STAFF\", \"SESSIONS\": 3, \"COMPUTERS\": 1}"
                .formatted(admin.id(), person.id()));
    assertRefused(changeRole(session, person.id(), ADMIN), 404, "not-found");
    assertRefused(cancel(session, person.id()), 409, "invitation-ended");
  }

  /** REMOVED_WAITING. */
  @Test
  void aWaitingInvitationIsTakenBackWithItsEmail() {
    var waiting = invited(session, GUEST, STAFF);
    cancel(session, waiting).then().statusCode(204);
    cancel(session, waiting).then().statusCode(204);
    worker.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(seen(waiting, "state")).isNull();

    var sent = invited(session, GUEST, STAFF);
    var token = sentToken();
    cancel(session, sent).then().statusCode(204);
    assertRefused(post("/api/staff/set-up/open", Map.of("token", token)), 403, "link-refused");
    assertThat(entries("INVITATION_CANCELLED"))
        .containsExactly(
            "INVITATION_CANCELLED %s %s {}".formatted(admin.id(), waiting),
            "INVITATION_CANCELLED %s %s {}".formatted(admin.id(), sent));
  }

  @Test
  void anInvitationIsSentAgainWithTheSameRole() {
    var invitation = invited(session, GUEST, STAFF);
    var before = sentToken();
    var answer = sendAgain(session, invitation, OTHER_GUEST, 1);
    answer.then().statusCode(200).body("role", equalTo(STAFF)).body("email", equalTo(OTHER_GUEST));
    // The answer was lost.
    assertThat(sendAgain(session, invitation, OTHER_GUEST, 1).asString())
        .isEqualTo(answer.asString());
    assertRefused(post("/api/staff/set-up/open", Map.of("token", before)), 403, "link-refused");
    helper.accountWithCodes(sentToken());
    assertThat(seen(invitation, "role")).isEqualTo(STAFF);
    assertRefused(sendAgain(session, invitation, GUEST, 2), 409, "invitation-ended");
    assertThat(entries("INVITATION_SENT_AGAIN")).hasSize(1);
  }

  /** LAST_ADMIN: also by themselves. Somebody who is only invited doesn't count. */
  @Test
  void theOnlyPracticeAdminStays() {
    invited(session, GUEST, ADMIN);
    var before = everything();

    assertRefused(remove(session, admin.id()), 409, "last-practice-admin");
    assertRefused(changeRole(session, admin.id(), STAFF), 409, "last-practice-admin");

    assertThat(everything()).isEqualTo(before);
    getIn(session, path("")).then().statusCode(200);

    // With another one it works, and then that one stays.
    secondPracticeAdmin();
    var second = practices.sessionOf(staff);
    remove(session, admin.id()).then().statusCode(204);
    assertRefused(remove(session, admin.id()), 401, "not-signed-in");
    assertRefused(remove(second, staff.id()), 409, "last-practice-admin");
    assertRefused(changeRole(second, staff.id(), STAFF), 409, "last-practice-admin");
    assertThat(practiceAdmins()).isEqualTo(1);
  }

  /** TWO_ADMINS_AT_ONCE: each removes the other, or takes the role away. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whenTwoRemoveEachOtherOneStays(boolean removes) throws Exception {
    secondPracticeAdmin();
    var second = practices.sessionOf(staff);
    var answers =
        helper.whileLocked(
            LOCK,
            () -> removes ? remove(session, staff.id()) : changeRole(session, staff.id(), STAFF),
            () -> removes ? remove(second, admin.id()) : changeRole(second, admin.id(), STAFF));

    answers.getFirst().get().then().statusCode(204);
    assertRefused(
        answers.getLast().get(), removes ? 401 : 403, removes ? "not-signed-in" : "not-allowed");
    assertThat(practiceAdmins()).isEqualTo(1);
    getIn(session, path("")).then().statusCode(200);
    assertThat(entries(removes ? "PERSON_REMOVED" : "ROLE_CHANGED"))
        .hasSize(removes ? 1 : 2); // with the one that made the second Practice Admin
  }

  @Test
  void whenBothLeaveAtOnceOneStays() throws Exception {
    secondPracticeAdmin();
    var second = practices.sessionOf(staff);
    var answers =
        helper.whileLocked(
            LOCK, () -> remove(session, admin.id()), () -> changeRole(second, staff.id(), STAFF));
    answers.getFirst().get().then().statusCode(204);
    assertRefused(answers.getLast().get(), 409, "last-practice-admin");
    assertThat(practiceAdmins()).isEqualTo(1);
  }

  /** INVITED_AGAIN: a new person, and the earlier one stays for the History. */
  @Test
  void whoWasRemovedComesBackAsSomebodyNew() {
    var earlier = joined(GUEST, ADMIN);
    var entriesOfEarlier = "SELECT count(*) FROM core.history WHERE subject_id = '%s'";
    remove(session, earlier.id()).then().statusCode(204);
    var count = helper.asAdministrator(entriesOfEarlier.formatted(earlier.id()));

    var form = form(remember("Lee New-Name"), GUEST, STAFF);
    var answer = invite(session, form);
    answer.then().statusCode(200);
    var id = answer.jsonPath().getString("id");
    assertThat(id).isNotEqualTo(earlier.id());
    // While the invitation waits, nothing from before works.
    assertRefused(
        helper.signIn(GUEST, PASSWORD, earlier.app().codeAt(clock.instant())),
        403,
        "sign-in-refused");

    var account = helper.accountWithCodes(sentToken());
    assertRefused(
        helper.signIn(GUEST, PASSWORD, earlier.app().codeAt(clock.instant())),
        403,
        "sign-in-refused");
    var theirs = sessionIn(helper.signIn(GUEST, PASSWORD, account.app().codeAt(clock.instant())));
    assertRefused(getIn(theirs, path("")), 403, "not-allowed");
    assertThat(stored(earlier.id(), "name, role, removed_at IS NOT NULL"))
        .isEqualTo(NAME + " PRACTICE_ADMIN t");
    assertThat(stored(id, "name, role, removed_at IS NOT NULL")).isEqualTo("Lee New-Name STAFF f");
    assertThat(helper.asAdministrator(entriesOfEarlier.formatted(earlier.id()))).isEqualTo(count);
    // One address still belongs to one person at a time.
    assertRefused(invite(session, form(NAME, GUEST, STAFF)), 409, "email-taken");
  }

  @Test
  void whoWasRemovedCanJoinAnotherPractice() {
    var earlier = joined(GUEST, STAFF);
    remove(session, earlier.id()).then().statusCode(204);
    var other = practices.sessionOf(both.other(), ADMIN, null);
    postIn(
            other,
            "/api/staff/practices/%s/team/invitations".formatted(both.other().id()),
            form(NAME, GUEST, STAFF))
        .then()
        .statusCode(200);
    var account = helper.accountWithCodes(sentToken());
    var theirs = sessionIn(helper.signIn(GUEST, PASSWORD, account.app().codeAt(clock.instant())));
    helper.session(theirs).then().body("practice", equalTo(both.other().id().toString()));
  }

  /** STAFF_TRIES, also with themselves. */
  @Test
  void staffChangeNobody() {
    var theirs = practices.sessionOf(staff);
    var before = everything();
    var answers =
        List.of(
            getIn(theirs, path("")),
            invite(theirs, form(NAME, GUEST, STAFF)),
            sendAgain(theirs, both.one().invitation(), GUEST, 1),
            cancel(theirs, both.one().invitation()),
            changeRole(theirs, admin.id(), STAFF),
            changeRole(theirs, staff.id(), ADMIN),
            remove(theirs, admin.id()),
            remove(theirs, staff.id()));
    for (var answer : answers) {
      assertRefused(answer, 403, "not-allowed");
    }
    assertThat(everything()).isEqualTo(before);
  }

  /** OTHER_PRACTICE: in the own practice, an ID from elsewhere is as good as an invented one. */
  @Test
  void whatBelongsToAnotherPracticeIsNotFound() {
    var before = everything();
    var theirs = practices.person(both.other(), STAFF).id();
    var invitation = both.other().invitation();
    var nothing = UUID.randomUUID();
    assertSameNotFound(remove(session, theirs), remove(session, nothing));
    assertSameNotFound(remove(session, both.other().practiceAdmin()), remove(session, nothing));
    assertSameNotFound(changeRole(session, theirs, ADMIN), changeRole(session, nothing, ADMIN));
    assertSameNotFound(cancel(session, invitation), cancel(session, nothing));
    assertSameNotFound(
        sendAgain(session, invitation, GUEST, 1), sendAgain(session, nothing, GUEST, 1));
    assertThat(everything()).isEqualTo(before);
  }

  private static void assertSameNotFound(Response theirs, Response invented) {
    assertRefused(theirs, 404, "not-found");
    assertThat(theirs.asString()).isEqualTo(invented.asString());
  }

  @Test
  void theListHasOnlyTheOwnPeopleAndWaitingInvitations() {
    var expired = invited(session, GUEST, STAFF);
    clock.forward(Duration.ofDays(7));
    session = practices.sessionOf(admin);
    var answer = getIn(session, path(""));
    answer.then().statusCode(200).body("you", equalTo(admin.id().toString()));
    assertThat(answer.jsonPath().getList("people.id", String.class))
        .containsExactlyInAnyOrder(
            admin.id().toString(),
            staff.id().toString(),
            both.one().invitation().toString(),
            expired);
    assertThat(seen(expired, "state")).isEqualTo("EXPIRED");
  }

  /** What a Practice Admin can do that waits for the practice. */
  enum Waiting {
    INVITE,
    SEND_AGAIN,
    CANCEL,
    CHANGE_ROLE,
    REMOVE,
    RESET,
    SAVE_DETAILS,
    CHANGE_SETTING,
    SAVE_REPLY_INBOX,
    WITHDRAW_REPLY_INBOX,
    CONFIRM_REPLY_INBOX,
    SEND_ANOTHER_CODE,
    // Staff may do these too.
    ADD_OLD_PRACTICE,
    RECORD_OLD_PRACTICE_CALL,
    DECIDE_OLD_PRACTICE_CALL,
    PROPOSE_ADDRESS,
    DECIDE_ADDRESS,
    TAKE_BACK_ADDRESS,
    PREPARE_REQUEST,
    CHANGE_REQUEST,
    CHANGE_APPOINTMENT,
    SHOW_FORM_CODE,
    CHECK_SIGNER,
    CHECK_PATIENT,
    WITHDRAW_PATIENT_CHECK,
    WITHDRAW_REQUEST,
    CLOSE_REQUEST,
    REOPEN_REQUEST,
    SEND_REQUEST,
    UNDO_SENDING,
    UNLOCK_LINK,
    EXTEND_LINK,
    SEND_REQUEST_AGAIN,
    RESUME_REQUEST,
    PAUSE_REMINDERS,
    END_PAUSE,
    ADD_NOTE,
    CHOOSE_CALL_AGAIN,
    END_CALL_TO_PERSON,
    EMAIL_FORM,
    DOWNLOAD_FILE,
    ASK_FOR_MORE_FILES,
    BLOCK_FILES,
    ASK_FOR_RIGHT_FILES,
    PRINT_PAPER_FORM,
    ATTACH_PAPER_FORM,
    CONFIRM_PAPER_FORM,
    CHECK_PAPER_SIGNER,
    // Staff may not do these.
    SWITCH_PUBLIC_PAGE_ON,
    SWITCH_PUBLIC_PAGE_OFF,
    DELETE_NOTE
  }

  /** What shows Requests. It waits for no change of the practice, but it can wait for others. */
  enum Showing {
    LIST,
    SEARCH,
    ALL_OPEN,
    WHETHER_CHANGED,
    OPEN,
    HISTORY,
    EARLIER_NOTES,
    FORM,
    VIEWED_BY,
    FORM_PROGRESS,
    SIGNED_FORM,
    PAPER_FORM
  }

  private Callable<Response> shows(Showing what) {
    var own = "/api/staff/practices/%s".formatted(both.one().id());
    var request = own + "/requests/%s".formatted(both.one().request());
    var page = new HashMap<String, Object>();
    page.put("page", UUID.randomUUID());
    page.put("openedBy", admin.email());
    return () ->
        switch (what) {
          case LIST -> postIn(session, own + "/requests/list", Map.of("list", "OPEN"));
          case SEARCH ->
              postIn(
                  session,
                  own + "/requests/search",
                  Map.of("text", "Invented", "statuses", List.of()));
          case ALL_OPEN -> getIn(session, own + "/requests/open");
          case WHETHER_CHANGED -> getIn(session, own + "/requests/open/mark");
          case OPEN -> postIn(session, request + "/open", page);
          case HISTORY -> {
            page.put("before", UUID.randomUUID());
            yield postIn(session, request + "/history", page);
          }
          case EARLIER_NOTES -> {
            page.put("before", both.one().note());
            yield postIn(session, request + "/notes/earlier", page);
          }
          case FORM ->
              postIn(
                  session,
                  own + "/signing-packs/%s/open".formatted(both.one().signingPack()),
                  page);
          case VIEWED_BY -> getIn(session, request + "/viewed-by");
          case FORM_PROGRESS ->
              getIn(session, own + "/signing-packs/%s/form".formatted(both.one().signingPack()));
          case PAPER_FORM -> getIn(session, request + "/paper-form");
          case SIGNED_FORM ->
              postIn(
                  session,
                  own + "/signing-packs/%s/signed-form/open".formatted(both.one().signingPack()),
                  Map.of("openedBy", admin.email()));
        };
  }

  private void assertShowsNothingAfter(Showing what, String change, int status, String code)
      throws Exception {
    var openings = "SELECT t::text FROM transfers.request_opening t ORDER BY id";
    var before = helper.asAdministrator(openings);
    var answer =
        helper.whileOneWaits(
            "LOCK TABLE transfers.request IN ACCESS EXCLUSIVE MODE",
            shows(what),
            () -> helper.asAdministrator(change));
    assertRefused(answer, status, code);
    assertThat(answer.jsonPath().getMap("").keySet())
        .doesNotContain(
            "requests", "found", "count", "patient", "name", "history", "openings", "stage");
    assertThat(helper.asAdministrator(openings)).isEqualTo(before);
  }

  @ParameterizedTest
  @EnumSource(Showing.class)
  void whoIsRemovedWhileWaitingSeesNoRequest(Showing what) throws Exception {
    assertShowsNothingAfter(
        what,
        """
        WITH gone AS (UPDATE core.person SET removed_at = now() WHERE id = '%s')
        DELETE FROM core.session\
        """
            .formatted(admin.id()),
        401,
        "not-signed-in");
  }

  @ParameterizedTest
  @EnumSource(Showing.class)
  void inAPracticeSuspendedWhileWaitingNobodySeesARequest(Showing what) throws Exception {
    assertShowsNothingAfter(
        what,
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'".formatted(both.one().id()),
        403,
        "practice-suspended");
  }

  @Test
  void whoBecomesStaffWhileWaitingDoesNotSeeWhoOpenedARequest() throws Exception {
    assertShowsNothingAfter(
        Showing.VIEWED_BY,
        "UPDATE core.person SET role = 'STAFF' WHERE id = '%s'".formatted(admin.id()),
        403,
        "not-allowed");
  }

  /** As if its only file had passed everything and was released. */
  private void received(Practice practice) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.delivery SET state = 'SENT', sent_at = '%3$s', sender_name = 'Invented', press = gen_random_uuid(),
          kind = 'FULL', released_at = '%3$s', left_out = '{}' WHERE id = '%1$s';
        UPDATE core.incoming_file SET state = 'PASSED', etag = 'invented', upload_id = NULL,
          finished_at = '%3$s', compared = 'MATCHED', passed_at = '%3$s', next_try = '%3$s', number = 1,
          delete_at = '%3$s'::timestamptz + interval '30 days'
        WHERE id = '%2$s'\
        """
            .formatted(practice.delivery(), practice.upload(), clock.instant()));
    records.arriveLate(
        UUID.fromString(
            helper
                .asAdministrator(
                    "SELECT stored_name FROM core.incoming_file WHERE id = '%s'"
                        .formatted(practice.upload()))
                .getFirst()));
  }

  private Response blockItsFile(String own) {
    return postIn(
        session,
        own + "/requests/%s/wrong-patient".formatted(both.one().request()),
        Map.of(
            "pressedBy",
            admin.email(),
            "press",
            UUID.randomUUID(),
            "newest",
            both.one().delivery(),
            "answers",
            List.of(Map.of("file", both.one().upload(), "answer", "SOMEONE_ELSE"))));
  }

  private Callable<Response> does(Waiting what) {
    var own = "/api/staff/practices/%s".formatted(both.one().id());
    if (what == Waiting.RECORD_OLD_PRACTICE_CALL || what == Waiting.DECIDE_OLD_PRACTICE_CALL) {
      practices.checkCompletely(both.one(), "0255501199");
      // So that the Practice Admin is the second person.
      helper.asAdministrator(
          "UPDATE transfers.directory_call SET called_by = '%s' WHERE id = '%s'"
              .formatted(staff.id(), both.one().directoryCall()));
    }
    var entry = both.one().directoryEntry();
    var addresses =
        List.of(Waiting.PROPOSE_ADDRESS, Waiting.DECIDE_ADDRESS, Waiting.TAKE_BACK_ADDRESS);
    if (addresses.contains(what)) {
      practices.checkCompletely(both.one(), "0255501199");
      practices.confirmAddress(both.one(), entry);
    }
    var shown = what == Waiting.PROPOSE_ADDRESS ? addressOf(entry) : "";
    if (what == Waiting.DECIDE_ADDRESS || what == Waiting.TAKE_BACK_ADDRESS) {
      practices.proposeAddress(both.one(), entry, "new@listing.example");
    }
    if (what == Waiting.DECIDE_ADDRESS) {
      helper.asAdministrator(
          "UPDATE transfers.address_change SET proposed_by = '%s' WHERE state = 'PENDING'"
              .formatted(staff.id()));
    }
    if (what == Waiting.SEND_REQUEST || what == Waiting.SEND_REQUEST_AGAIN) {
      practices.checkCompletely(both.one(), "0255501199");
    }
    if (what == Waiting.EXTEND_LINK) {
      practices.openLink(both.one());
    }
    if (what == Waiting.REOPEN_REQUEST) {
      helper.asAdministrator(
          """
          UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF',
            closed_choice = 'NOT_NEEDED', sign_by = NULL WHERE id = '%s'\
          """
              .formatted(both.one().request()));
    }
    if (what == Waiting.UNLOCK_LINK) {
      practices.openLink(both.one());
      helper.asAdministrator(
          "UPDATE core.access_grant SET locked_at = '%s' WHERE id = '%s'"
              .formatted(clock.instant(), both.one().link()));
    }
    var isOfReceived =
        List.of(Waiting.ASK_FOR_MORE_FILES, Waiting.BLOCK_FILES, Waiting.ASK_FOR_RIGHT_FILES)
            .contains(what);
    if (what == Waiting.DOWNLOAD_FILE || isOfReceived) {
      received(both.one());
    }
    if (isOfReceived) {
      practices.checkCompletely(both.one(), "0255501199");
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.request SET status = 'RECEIVED' WHERE id = '%s'\
          """
              .formatted(both.one().request()));
    }
    if (what == Waiting.ASK_FOR_RIGHT_FILES) {
      // Without an address, nobody was asked yet.
      blockItsFile(own).then().statusCode(200).body("asked", equalTo("WAITS"));
    }
    if (what == Waiting.SWITCH_PUBLIC_PAGE_ON) {
      practices.checkCompletely(both.one(), "0255501199");
    }
    if (what == Waiting.SWITCH_PUBLIC_PAGE_OFF) {
      practices.openPage(both.one());
    }
    return () ->
        switch (what) {
          case INVITE -> invite(session, form(NAME, GUEST, STAFF));
          case SEND_AGAIN -> sendAgain(session, both.one().invitation(), GUEST, 1);
          case CANCEL -> cancel(session, both.one().invitation());
          case CHANGE_ROLE -> changeRole(session, staff.id(), ADMIN);
          case REMOVE -> remove(session, staff.id());
          case RESET ->
              postIn(
                  session,
                  path("/people/%s/reset".formatted(staff.id())),
                  Map.of("timesSent", 0, "open", false));
          case SAVE_DETAILS ->
              postIn(session, own + "/details", Map.of("version", 1, "name", "Invented Other"));
          case CHANGE_SETTING ->
              postIn(
                  session,
                  own + "/settings",
                  Map.of(
                      "setting",
                      "SIGNING_CODE",
                      "value",
                      9,
                      "seenValue",
                      10,
                      "seenSource",
                      "STARTING_VALUE",
                      "pressedBy",
                      admin.email()));
          case SAVE_REPLY_INBOX ->
              postIn(
                  session,
                  own + "/reply-inbox",
                  Map.of("address", GUEST, "seen", both.one().replyInbox()));
          case WITHDRAW_REPLY_INBOX ->
              postIn(
                  session, own + "/reply-inbox/withdraw", Map.of("inbox", both.one().replyInbox()));
          case CONFIRM_REPLY_INBOX ->
              postIn(
                  session,
                  own + "/reply-inbox/confirm",
                  Map.of("inbox", both.one().replyInbox(), "code", "123456"));
          case SEND_ANOTHER_CODE ->
              postIn(
                  session,
                  own + "/reply-inbox/another-code",
                  Map.of("inbox", both.one().replyInbox(), "codesSent", 1));
          case ADD_OLD_PRACTICE ->
              postIn(
                  session,
                  own + "/directory/entries",
                  Map.of(
                      "form",
                      UUID.randomUUID(),
                      "typedBy",
                      admin.email(),
                      "shown",
                      List.of(),
                      "details",
                      Map.of(
                          "name", "Invented Elsewhere",
                          "suburb", "Invented Bay",
                          "state", "QLD",
                          "phone", "0755501234",
                          "listing", "https://listing.example/bay")));
          case RECORD_OLD_PRACTICE_CALL ->
              postIn(
                  session,
                  own + "/directory/entries/%s/calls".formatted(both.other().directoryEntry()),
                  Map.of(
                      "form",
                      UUID.randomUUID(),
                      "typedBy",
                      admin.email(),
                      "details",
                      Map.of(
                          "called",
                          true,
                          "listing",
                          "https://listing.example/bay",
                          "email",
                          "records@listing.example")));
          case DECIDE_OLD_PRACTICE_CALL ->
              postIn(
                  session,
                  own + "/directory/calls/%s/decide".formatted(both.one().directoryCall()),
                  Map.of("listed", true, "pressedBy", admin.email()));
          case PROPOSE_ADDRESS ->
              postIn(
                  session,
                  own + "/directory/entries/%s/changes".formatted(entry),
                  Map.of(
                      "form",
                      UUID.randomUUID(),
                      "typedBy",
                      admin.email(),
                      "oldEmail",
                      shown,
                      "details",
                      Map.of(
                          "called",
                          true,
                          "listing",
                          "https://listing.example/bay",
                          "email",
                          "new@listing.example")));
          case DECIDE_ADDRESS ->
              postIn(
                  session,
                  own + "/directory/changes/%s/decide".formatted(proposal()),
                  Map.of("approved", true, "pressedBy", admin.email()));
          case TAKE_BACK_ADDRESS ->
              postIn(
                  session,
                  own + "/directory/changes/%s/take-back".formatted(proposal()),
                  Map.of("pressedBy", admin.email()));
          case PREPARE_REQUEST -> {
            var form = request(both.one().directoryEntry());
            form.put("form", UUID.randomUUID());
            yield postIn(session, own + "/signing-packs", form);
          }
          case CHANGE_REQUEST -> {
            var form = request(both.one().directoryEntry());
            form.put("version", 1);
            yield postIn(session, own + "/signing-packs/" + both.one().signingPack(), form);
          }
          case CHANGE_APPOINTMENT ->
              postIn(
                  session,
                  own + "/signing-packs/%s/appointment".formatted(both.one().signingPack()),
                  Map.of("version", 1, "typedBy", admin.email(), "appointment", "4/1/2027"));
          case SHOW_FORM_CODE ->
              postIn(
                  session,
                  own + "/signing-packs/%s/form/code".formatted(both.one().signingPack()),
                  Map.of("typedBy", admin.email(), "device", "PHONE"));
          case SWITCH_PUBLIC_PAGE_ON ->
              postIn(session, own + "/public-page/on", Map.of("version", 1));
          case SWITCH_PUBLIC_PAGE_OFF ->
              postIn(session, own + "/public-page/off", Map.of("version", 1));
          case EMAIL_FORM ->
              postIn(
                  session,
                  own + "/signing-packs/%s/form/email".formatted(both.one().signingPack()),
                  Map.of("typedBy", admin.email(), "address", GUEST));
          case CHECK_SIGNER ->
              postIn(
                  session,
                  own + "/signing-packs/%s/signer-check".formatted(both.one().signingPack()),
                  Map.of("typedBy", admin.email(), "version", 1, "seen", "Another licence"));
          case CHECK_PATIENT ->
              postIn(
                  session,
                  own + "/signing-packs/%s/patient-check".formatted(both.one().signingPack()),
                  Map.of(
                      "recordedBy",
                      admin.email(),
                      "packVersion",
                      1,
                      "version",
                      1,
                      "kind",
                      "MATCHED",
                      "knownBefore",
                      true));
          case WITHDRAW_PATIENT_CHECK ->
              postIn(
                  session,
                  own
                      + "/signing-packs/%s/patient-check/withdraw"
                          .formatted(both.one().signingPack()),
                  Map.of("withdrawnBy", admin.email(), "version", 1));
          case WITHDRAW_REQUEST ->
              postIn(
                  session,
                  own + "/requests/%s/withdraw".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "status",
                      "WAITING_FOR_SIGNATURE",
                      "since",
                      helper.sinceOf(both.one().request()),
                      "telling",
                      "NOBODY"));
          case REOPEN_REQUEST ->
              postIn(
                  session,
                  own + "/requests/%s/reopen".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "since", clock.instant().toString()));
          case CLOSE_REQUEST ->
              postIn(
                  session,
                  own + "/requests/%s/close".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "status",
                      "WAITING_FOR_SIGNATURE",
                      "since",
                      helper.sinceOf(both.one().request()),
                      "telling",
                      "NOBODY",
                      "choice",
                      "NOT_NEEDED"));
          case SEND_REQUEST ->
              postIn(
                  session,
                  own + "/requests/%s/send".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "address",
                      "records@listing.example",
                      "urgent",
                      false,
                      "version",
                      0));
          case UNDO_SENDING ->
              postIn(
                  session,
                  own + "/requests/%s/undo".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "version", 1));
          case DOWNLOAD_FILE ->
              postIn(
                  session,
                  own
                      + "/requests/%s/files/%s/download"
                          .formatted(both.one().request(), both.one().upload()),
                  Map.of("openedBy", admin.email()));
          case ASK_FOR_MORE_FILES ->
              postIn(
                  session,
                  own + "/requests/%s/more-files".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "press",
                      UUID.randomUUID(),
                      "status",
                      "RECEIVED",
                      "newest",
                      both.one().delivery(),
                      "address",
                      "records@listing.example",
                      "message",
                      "Invented page two"));
          case BLOCK_FILES -> blockItsFile(own);
          case ASK_FOR_RIGHT_FILES ->
              postIn(
                  session,
                  own + "/requests/%s/wrong-patient/ask".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "address", "records@listing.example"));
          case PRINT_PAPER_FORM ->
              postIn(
                  session,
                  own + "/requests/%s/paper-form/print".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email()));
          case ATTACH_PAPER_FORM ->
              postIn(
                  session,
                  own + "/requests/%s/paper-form/files/add".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "press",
                      UUID.randomUUID(),
                      "name",
                      "scan.pdf",
                      "size",
                      3,
                      "modified",
                      0));
          case CONFIRM_PAPER_FORM ->
              postIn(
                  session,
                  own + "/requests/%s/paper-form/confirm".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "file",
                      UUID.randomUUID(),
                      "version",
                      1,
                      "signedOn",
                      "4/1/2027",
                      "readable",
                      true,
                      "signed",
                      true,
                      "rightForm",
                      true));
          case CHECK_PAPER_SIGNER ->
              postIn(
                  session,
                  own + "/requests/%s/paper-form/signer-check".formatted(both.one().request()),
                  Map.of("typedBy", admin.email(), "version", 0, "seen", "Another licence"));
          case UNLOCK_LINK ->
              postIn(
                  session,
                  own + "/requests/%s/unlock".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "lockedAt", clock.instant().toString()));
          case EXTEND_LINK ->
              postIn(
                  session,
                  own + "/requests/%s/extend".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "moves", 0, "until", "2027-03-24"));
          case SEND_REQUEST_AGAIN ->
              postIn(
                  session,
                  own + "/requests/%s/send-again".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "address",
                      "records@listing.example",
                      "urgent",
                      false,
                      "version",
                      0));
          case RESUME_REQUEST ->
              postIn(
                  session,
                  own + "/requests/%s/resume".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "answer", both.one().answer()));
          case PAUSE_REMINDERS ->
              postIn(
                  session,
                  own + "/requests/%s/pause".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "until", "8/1/2027"));
          case END_PAUSE ->
              postIn(
                  session,
                  own + "/requests/%s/pause/end".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "shownUntil", "2027-01-08"));
          case ADD_NOTE ->
              postIn(
                  session,
                  own + "/requests/%s/notes".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "text",
                      "Another note",
                      "press",
                      UUID.randomUUID()));
          case CHOOSE_CALL_AGAIN ->
              postIn(
                  session,
                  own + "/requests/%s/call-again".formatted(both.one().request()),
                  Map.of(
                      "pressedBy",
                      admin.email(),
                      "about",
                      "PATIENT",
                      "day",
                      "4/1/2027",
                      "version",
                      "000000"));
          case END_CALL_TO_PERSON ->
              postIn(
                  session,
                  own + "/requests/%s/told".formatted(both.one().request()),
                  Map.of("pressedBy", admin.email(), "calls", List.of(both.one().patientCall())));
          case DELETE_NOTE ->
              postIn(
                  session,
                  own
                      + "/requests/%s/notes/%s/delete"
                          .formatted(both.one().request(), both.one().note()),
                  Map.of("pressedBy", admin.email()));
        };
  }

  private String addressOf(UUID entry) {
    return helper
        .asAdministrator(
            "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                .formatted(entry))
        .getFirst();
  }

  private String proposal() {
    return helper
        .asAdministrator("SELECT id::text FROM transfers.address_change WHERE state = 'PENDING'")
        .getFirst();
  }

  private Map<String, Object> request(UUID oldPractice) {
    return new HashMap<>(
        Map.of(
            "typedBy",
            admin.email(),
            "oldPractices",
            List.of(oldPractice),
            "shown",
            List.of(),
            "details",
            Map.of(
                "name",
                remember("Invented Patient of the Team"),
                "dateOfBirth",
                "23/04/1961",
                "phone",
                remember("0491570006"),
                "someoneElseSigns",
                false)));
  }

  /** The gate had let the request in, and then the person who sent it was removed. */
  @ParameterizedTest
  @EnumSource(Waiting.class)
  void whoIsRemovedWhileWaitingChangesNothing(Waiting what) throws Exception {
    assertRefusedAfter(
        what, "removed_at = now()", 401, "not-signed-in", "DELETE FROM core.session");
  }

  /** The person still has the role, and only the session is gone (Story 1.10). */
  @ParameterizedTest
  @EnumSource(Waiting.class)
  void whoIsResetWhileWaitingChangesNothing(Waiting what) throws Exception {
    assertRefusedAfter(
        what,
        "reset_at = now(), reset_links = 1",
        401,
        "not-signed-in",
        "DELETE FROM core.session");
  }

  @ParameterizedTest
  @EnumSource(
      value = Waiting.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = {
        "ADD_OLD_PRACTICE",
        "RECORD_OLD_PRACTICE_CALL",
        "DECIDE_OLD_PRACTICE_CALL",
        "PROPOSE_ADDRESS",
        "DECIDE_ADDRESS",
        "TAKE_BACK_ADDRESS",
        "PREPARE_REQUEST",
        "CHANGE_REQUEST",
        "CHANGE_APPOINTMENT",
        "CHECK_SIGNER",
        "CHECK_PATIENT",
        "WITHDRAW_PATIENT_CHECK",
        "SHOW_FORM_CODE",
        "WITHDRAW_REQUEST",
        "CLOSE_REQUEST",
        "REOPEN_REQUEST",
        "SEND_REQUEST",
        "UNDO_SENDING",
        "UNLOCK_LINK",
        "EXTEND_LINK",
        "SEND_REQUEST_AGAIN",
        "RESUME_REQUEST",
        "PAUSE_REMINDERS",
        "END_PAUSE",
        "ADD_NOTE",
        "CHOOSE_CALL_AGAIN",
        "END_CALL_TO_PERSON",
        "EMAIL_FORM",
        "DOWNLOAD_FILE",
        "ASK_FOR_MORE_FILES",
        "BLOCK_FILES",
        "ASK_FOR_RIGHT_FILES",
        "PRINT_PAPER_FORM",
        "ATTACH_PAPER_FORM",
        "CONFIRM_PAPER_FORM",
        "CHECK_PAPER_SIGNER"
      })
  void whoBecomesStaffWhileWaitingChangesNothing(Waiting what) throws Exception {
    assertRefusedAfter(what, "role = 'STAFF'", 403, "not-allowed", "SELECT 1");
  }

  @ParameterizedTest
  @EnumSource(Waiting.class)
  void inAPracticeSuspendedWhileWaitingNothingChanges(Waiting what) throws Exception {
    var work = does(what);
    // The suspension itself ends the codes of old practices.
    helper.asAdministrator(
        "UPDATE core.access_code SET ended_at = made_at WHERE purpose = 'OPEN_LINK'");
    var before = everything();
    var rest = theRest();
    var answer =
        helper.whileItChanges(
            "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
                .formatted(both.one().id()),
            work);
    assertRefused(answer, 403, "practice-suspended");
    assertThat(everything()).isEqualTo(before);
    assertThat(theRest()).contains("SUSPENDED");
    assertThat(theRest().replace("SUSPENDED", "ACTIVE")).isEqualTo(rest);
  }

  private void assertRefusedAfter(
      Waiting what, String change, int status, String code, String alsoRuns) throws Exception {
    var before = new String[2];
    var answer =
        helper.whileOneWaits(
            LOCK,
            does(what),
            () -> {
              helper.asAdministrator(
                  "UPDATE core.person SET %s WHERE id = '%s'".formatted(change, admin.id()));
              helper.asAdministrator(alsoRuns);
              before[0] = everything();
              before[1] = theRest();
            });
    assertRefused(answer, status, code);
    assertThat(everything()).isEqualTo(before[0]);
    assertThat(theRest()).isEqualTo(before[1]);
    // The next one isn't let in at all.
    assertRefused(getIn(session, path("")), status, code);
  }

  private String theRest() {
    return helper
        .asAdministrator(
            """
            SELECT (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.practice t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.reply_inbox t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.access_code t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.directory_entry t)
              || (SELECT string_agg(t::text, ' ' ORDER BY entry_id)
                FROM transfers.directory_addition t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.directory_call t)
              || coalesce((SELECT string_agg(t::text, ' ') FROM transfers.directory_address t), '')
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.address_change t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.signing_pack t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.request t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.request_opening t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.request_note t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id)
                FROM transfers.request_note_deletion t)
              || (SELECT string_agg(t::text, ' ' ORDER BY request_id, about) FROM transfers.call_again t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.patient_call t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM transfers.files_asked t)
              || coalesce((SELECT string_agg(t::text, ' ') FROM transfers.files_blocked t), '')
              || coalesce((SELECT string_agg(t::text, ' ') FROM transfers.blocked_file t), '')
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.outside_entry t)
              || (SELECT string_agg(t::text, ' ' ORDER BY pack_id) FROM transfers.signer_check t)
              || (SELECT string_agg(t::text, ' ' ORDER BY pack_id) FROM transfers.patient_check t)
              || coalesce((SELECT string_agg(t::text, ' ') FROM transfers.paper_print t), '')
              || coalesce((SELECT string_agg(t::text, ' ') FROM transfers.paper_form t), '')
              || coalesce((SELECT string_agg(t::text, ' ') FROM transfers.paper_signer_check t), '')
              || coalesce((SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.incoming_file t), '')
              || coalesce((SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.upload_start t), '')
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.access_grant t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.visitor_session t)
              || (SELECT string_agg(t::text, ' ' ORDER BY id) FROM core.public_page t)
              || (SELECT string_agg(t::text, ' ' ORDER BY address) FROM core.public_page_address t)\
            """)
        .getFirst();
  }

  /** Without the practice, but with the person: what somebody does with the own account. */
  @Test
  void whoIsRemovedWhileForgettingComputersLeavesNoEntry() throws Exception {
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM core.person FOR UPDATE",
            () -> helper.forgetComputers(session),
            () -> helper.asAdministrator("DELETE FROM core.session"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(entries("%")).isEmpty();
  }

  /**
   * Whoever may not invite any more leaves no open invitation behind. One that another Practice
   * Admin has sent again since, or the Super Admin, stays.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theOpenInvitationsOfWhoeverLeavesEnd(boolean leaves) {
    secondPracticeAdmin();
    var second = practices.sessionOf(staff);
    var dead = invited(second, GUEST, ADMIN);
    var token = sentToken();
    var kept = invited(second, OTHER_GUEST, STAFF);
    sendAgain(session, kept, OTHER_GUEST, 1).then().statusCode(200);

    (leaves ? remove(session, staff.id()) : changeRole(session, staff.id(), STAFF))
        .then()
        .statusCode(204);

    assertRefused(post("/api/staff/set-up/open", Map.of("token", token)), 403, "link-refused");
    assertThat(seen(dead, "state")).isNull();
    assertThat(seen(both.one().invitation(), "state")).isEqualTo("WAITING");
    assertThat(entries("INVITATION_CANCELLED"))
        .containsExactly("INVITATION_CANCELLED %s %s {}".formatted(admin.id(), dead));
    helper.accountWithCodes(sentToken());
    assertThat(seen(kept, "state")).isEqualTo("JOINED");
  }

  /** The Super Admin belongs to no practice, so nobody's end ends what the Super Admin sent. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatTheSuperAdminSentAgainStays(boolean leaves) {
    secondPracticeAdmin();
    var superAdmin = helper.signedIn(helper.account());
    var kept = invited(practices.sessionOf(staff), GUEST, STAFF);
    postIn(
            superAdmin,
            "/api/staff/invitations/%s/send-again".formatted(kept),
            Map.of("email", GUEST, "timesSent", 1))
        .then()
        .statusCode(200);

    (leaves ? remove(session, staff.id()) : changeRole(session, staff.id(), STAFF))
        .then()
        .statusCode(204);

    var people = getIn(superAdmin, "/api/staff/practices/%s/people".formatted(both.one().id()));
    people.then().statusCode(200);
    var role = "people.find { it.id == '%s' }?.role";
    assertThat(people.jsonPath().getString(role.formatted(staff.id())))
        .isEqualTo(leaves ? null : STAFF);
    assertThat(people.jsonPath().getString(role.formatted(admin.id()))).isEqualTo(ADMIN);
    assertThat(people.jsonPath().getString(role.formatted(kept))).isEqualTo(STAFF);
    helper.accountWithCodes(sentToken());
    assertThat(seen(kept, "state")).isEqualTo("JOINED");
  }

  /**
   * The invited person joins at the moment when the inviter is removed. Whoever is first decides.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void joiningMeetsTheRemovalOfTheInviter(boolean joinsFirst) throws Exception {
    secondPracticeAdmin();
    var invitation = invited(practices.sessionOf(staff), GUEST, STAFF);
    var token = sentToken();
    var code = helper.open(token).codeAt(clock.instant());
    Callable<Response> join = () -> helper.finish(token, PASSWORD, code);
    Callable<Response> removal = () -> remove(session, staff.id());
    var lock =
        "SELECT 1 FROM core.set_up_link WHERE invitation_id = '%s' FOR UPDATE"
            .formatted(invitation);
    var answers =
        joinsFirst
            ? helper.whileLocked(lock, join, removal)
            : helper.whileLocked(lock, removal, join);
    answers.getFirst().get().then().statusCode(204);
    if (joinsFirst) {
      sessionIn(answers.getFirst().get());
      answers.getLast().get().then().statusCode(204);
      assertThat(seen(invitation, "state")).isEqualTo("JOINED");
      assertThat(entries("INVITATION_CANCELLED")).isEmpty();
    } else {
      assertRefused(answers.getLast().get(), 403, "link-refused");
      assertThat(seen(invitation, "state")).isNull();
    }
    assertThat(seen(staff.id(), "state")).isNull();
  }

  /** A sign-in at the moment of the removal: before it or after it, no session is left. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void signingInMeetsTheRemoval(boolean signsInFirst) throws Exception {
    var person = joined(GUEST, STAFF);
    var code = person.app().codeAt(clock.instant());
    Callable<Response> signIn =
        () ->
            helper.signInWith(
                helper.otherAddress(),
                null,
                Map.of("email", GUEST, "password", PASSWORD, "code", code, "remember", true));
    Callable<Response> removal = () -> remove(session, person.id());
    var lock = "SELECT 1 FROM core.person WHERE id = '%s' FOR UPDATE".formatted(person.id());
    var answers =
        signsInFirst
            ? helper.whileLocked(lock, signIn, removal)
            : helper.whileLocked(lock, removal, signIn);
    answers.get(signsInFirst ? 1 : 0).get().then().statusCode(204);
    var signedIn = answers.get(signsInFirst ? 0 : 1).get();
    if (signsInFirst) {
      remember(signedIn.getCookie(COMPUTER));
      assertThat(helper.stateOf(sessionIn(signedIn))).isEqualTo("ENDED");
    } else {
      assertRefused(signedIn, 403, "sign-in-refused");
    }
    assertThat(
            helper.asAdministrator(
                """
                SELECT 1 FROM core.session WHERE person_id = '%1$s'
                UNION ALL SELECT 1 FROM core.remembered_computer WHERE person_id = '%1$s'\
                """
                    .formatted(person.id())))
        .isEmpty();
  }

  /** Between two questions of the same request: an invitation is not sent to a member. */
  @Test
  void whoJoinsWhileItIsSentAgainHasNoInvitationAnyMore() throws Exception {
    var invitation = invited(session, GUEST, STAFF);
    var answer =
        helper.whileOneWaits(
            "LOCK TABLE core.email IN ACCESS EXCLUSIVE MODE",
            () -> sendAgain(session, invitation, GUEST, 7),
            () -> {
              helper.asAdministrator(
                  "UPDATE core.invitation SET state = 'JOINED' WHERE id = '%s'"
                      .formatted(invitation));
              helper.asAdministrator(
                  """
                  INSERT INTO core.person (id, name, email, role, created_at, practice_id)
                  SELECT id, name, email, role, sent_at, practice_id FROM core.invitation
                  WHERE id = '%s'\
                  """
                      .formatted(invitation));
            });
    assertRefused(answer, 409, "invitation-ended");
    assertThat(entries("INVITATION_SENT_AGAIN")).isEmpty();
  }
}
