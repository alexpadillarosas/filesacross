package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.COOKIE;
import static com.filesacross.server.testing.SignInHelper.EMAIL;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.WRONG_PASSWORD;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.STAFF_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignInHelper.Account;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Somebody who is signed in chooses another password (Story 1.10). */
@ServerTest
class PasswordTest {

  private static final String NEW = remember("another invented password");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailWorker worker;

  private Account account;
  private String session;

  @BeforeEach
  void signedIn() {
    helper.startEmpty();
    account = helper.accountWithCodes();
    session = helper.signedIn(account.app());
    clock.forward(Duration.ofSeconds(30));
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String code() {
    return account.app().codeAt(clock.instant());
  }

  private Response change(String by, String password, String code, String newPassword) {
    return changeFrom(helper.otherAddress(), by, password, code, newPassword);
  }

  private static Response changeFrom(
      String address, String by, String password, String code, String newPassword) {
    var body = new HashMap<String, Object>();
    body.put("password", password);
    body.put("code", code);
    body.put("newPassword", newPassword);
    return Sites.on(STAFF_HOST)
        .header("Origin", STAFF_ORIGIN)
        .header("X-Forwarded-For", address)
        .header("Cookie", COOKIE + "=" + by)
        .contentType("application/json")
        .body(body)
        .post("/api/staff/password");
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private String stored() {
    return helper
        .asAdministrator(
            "SELECT password_hash FROM core.person WHERE email = '%s'".formatted(EMAIL))
        .getFirst();
  }

  /** CHANGE_OK. */
  @Test
  void theNewPasswordEndsEveryOtherSession() {
    var other = helper.signedIn(account.app());
    clock.forward(Duration.ofSeconds(30));
    helper.asAdministrator("TRUNCATE core.history");

    change(session, PASSWORD, code(), NEW).then().statusCode(204);

    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
    assertThat(helper.stateOf(other)).isEqualTo("ENDED");
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_id = subject_id, actor_id = p.id, details)
                FROM core.history, core.person p\
                """))
        .containsExactly("PASSWORD_CHANGED t t {\"SESSIONS\": 1}");
    worker.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(EMAIL);
          assertThat(email.text())
              .contains("password was changed", "Use the private command on the server")
              .doesNotContain("://", "#");
        });

    clock.forward(Duration.ofSeconds(30));
    assertRefused(helper.signIn(EMAIL, PASSWORD, code()), 403, "sign-in-refused");
    sessionIn(helper.signIn(EMAIL, NEW, code()));
  }

  /** In a practice the email and the entry belong to that practice. */
  @Test
  void somebodyOfAPracticeChangesTheirsToo() {
    var both = practices.add();
    var staff = practices.person(both.one(), "STAFF");
    var theirs = helper.accountWithCodes(staff.link());
    var signedIn =
        sessionIn(helper.signIn(staff.email(), PASSWORD, theirs.app().codeAt(clock.instant())));
    clock.forward(Duration.ofSeconds(30));
    change(signedIn, PASSWORD, theirs.app().codeAt(clock.instant()), NEW).then().statusCode(204);
    assertThat(
            helper.asAdministrator(
                """
                SELECT type FROM core.history
                WHERE type = 'PASSWORD_CHANGED' AND practice_id = '%s' AND subject_id = '%s'\
                """
                    .formatted(both.one().id(), staff.id())))
        .hasSize(1);
    worker.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(staff.email()));
    // Nobody else's changed.
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
  }

  /** CHANGE_WRONG: one answer, whatever was wrong, and the count of the sign-in. */
  @Test
  void wrongTriesLockTheAccountAsInASignIn() {
    var before = stored();
    assertRefused(change(session, WRONG_PASSWORD, code(), NEW), 403, "sign-in-refused");
    assertRefused(change(session, PASSWORD, "000000", NEW), 403, "sign-in-refused");
    assertRefused(change(session, null, null, NEW), 403, "sign-in-refused");
    assertRefused(helper.signIn(EMAIL, WRONG_PASSWORD, code()), 403, "sign-in-refused");
    assertRefused(change(session, PASSWORD, null, NEW), 403, "sign-in-refused");
    // The sixth is right, and refused too. So is a sign-in.
    var sixth = change(session, PASSWORD, code(), NEW);
    assertRefused(sixth, 403, "sign-in-refused");
    assertRefused(helper.signIn(EMAIL, PASSWORD, code()), 403, "sign-in-refused");
    assertThat(stored()).isEqualTo(before);
    assertThat(helper.history())
        .containsExactly(
            "CONFIRMATION_REFUSED PERSON WRONG_PASSWORD",
            "CONFIRMATION_REFUSED PERSON WRONG_CODE",
            "CONFIRMATION_REFUSED PERSON WRONG_PASSWORD",
            "SIGN_IN_REFUSED VISITOR WRONG_PASSWORD",
            "CONFIRMATION_REFUSED PERSON WRONG_CODE",
            "SIGN_IN_LOCKED VISITOR",
            "CONFIRMATION_REFUSED PERSON LOCKED",
            "SIGN_IN_REFUSED VISITOR LOCKED");
    worker.sendDue();
    assertThat(SentEmails.all()).isEmpty();

    clock.forward(Duration.ofMinutes(15));
    change(session, PASSWORD, code(), NEW).then().statusCode(204);
  }

  @Test
  void oneAddressCannotTryForEver() {
    helper.asAdministrator(
        "INSERT INTO core.sign_in_try (scope, key_hash, wrong, started_at, last_at)"
            + " SELECT 'ADDRESS', sha256('invented'), 0, now(), now()");
    var address = helper.otherAddress();
    Response last = null;
    for (var time = 0; time < 200 && (last == null || last.statusCode() == 403); time++) {
      last = changeFrom(address, session, WRONG_PASSWORD, "000000", NEW);
    }
    assertRefused(last, 429, "too-many-tries");
  }

  /** Also two requests at the same moment with the same code. */
  @Test
  void aCodeIsUsedOnlyOnce() throws Exception {
    var code = code();
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.person FOR UPDATE",
            () -> change(session, PASSWORD, code, NEW),
            () -> change(session, PASSWORD, code, NEW + " 2"));
    answers.getFirst().get().then().statusCode(204);
    assertRefused(answers.getLast().get(), 403, "sign-in-refused");
    assertRefused(change(session, NEW, code, PASSWORD), 403, "sign-in-refused");
    assertRefused(helper.signIn(EMAIL, NEW, code), 403, "sign-in-refused");
  }

  /** The new one is looked at first, so that a mistake there uses no code and counts nothing. */
  @Test
  void theNewPasswordMustBeLongEnough() {
    var before = stored();
    for (var newPassword : Stream.of(null, "", "elevenchars").toList()) {
      assertRefused(change(session, PASSWORD, code(), newPassword), 422, "password-too-short");
    }
    assertRefused(change(session, PASSWORD, code(), "a".repeat(129)), 422, "password-too-long");
    assertThat(stored()).isEqualTo(before);
    assertThat(helper.history()).isEmpty();
    change(session, PASSWORD, code(), NEW).then().statusCode(204);
  }

  /** The private command got its turn first, after the gate had let the request in. */
  @Test
  void whoIsResetWhileWaitingChangesNothing() throws Exception {
    var code = code();
    var answers =
        helper.<Object>whileLocked(
            "SELECT 1 FROM core.person FOR UPDATE",
            helper::reset,
            () -> change(session, PASSWORD, code, NEW));
    answers.getFirst().get();
    assertRefused((Response) answers.getLast().get(), 401, "not-signed-in");
    assertThat(stored()).isNull();
    assertThat(helper.history())
        .containsExactly("SIGN_IN_RESET SERVER_COMMAND", "SET_UP_LINK_MADE SERVER_COMMAND");
  }

  /** Only somebody who knows the present password hears that it is the same. */
  @Test
  void theSamePasswordIsRefusedOnlyAfterEverythingElseWasRight() {
    var before = stored();
    var other = helper.signedIn(account.app());
    clock.forward(Duration.ofSeconds(30));
    assertRefused(change(session, WRONG_PASSWORD, code(), WRONG_PASSWORD), 403, "sign-in-refused");
    assertRefused(change(session, WRONG_PASSWORD, code(), PASSWORD), 403, "sign-in-refused");
    assertRefused(change(session, PASSWORD, "000000", PASSWORD), 403, "sign-in-refused");
    assertRefused(change(session, PASSWORD, code(), PASSWORD), 422, "password-same");
    // The code is used up.
    assertRefused(change(session, PASSWORD, code(), PASSWORD), 403, "sign-in-refused");
    assertThat(stored()).isEqualTo(before);
    assertThat(helper.stateOf(other)).isEqualTo("SIGNED_IN");
    assertThat(helper.history()).doesNotContain("PASSWORD_CHANGED PERSON");
    worker.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** Each one sends an email, so somebody can't change it without end. */
  @Test
  void onePersonChangesItOnlySoOftenWithinADay() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('password-change.per-day', 3)");
    var start = clock.instant();
    var passwords = java.util.List.of(PASSWORD, NEW, PASSWORD, NEW);
    for (var time = 0; time < 3; time++) {
      change(session, passwords.get(time), code(), passwords.get(time + 1)).then().statusCode(204);
      clock.forward(Duration.ofSeconds(30));
    }
    var before = helper.history();
    // Nothing is looked at, so nobody learns whether a password is right.
    for (var password : java.util.List.of(NEW, WRONG_PASSWORD)) {
      var refused = change(session, password, code(), PASSWORD);
      assertRefused(refused, 429, "password-limit");
      assertThat(Instant.parse(refused.jsonPath().getString("nextAt")))
          .isEqualTo(start.plus(Duration.ofDays(1)));
    }
    assertThat(helper.history()).isEqualTo(before);

    clock.stopAt(start.plus(Duration.ofDays(1)));
    session = sessionIn(helper.signIn(EMAIL, NEW, code()));
    clock.forward(Duration.ofSeconds(30));
    change(session, NEW, code(), PASSWORD).then().statusCode(204);
  }

  /** So that a password manager knows whose password it is. */
  @Test
  void theSessionNamesItsOwnAddressOnceItIsComplete() {
    helper.session(session).then().body("email", equalTo(EMAIL));
    var half = sessionIn(helper.recover(account.recoveryCodes().getFirst()));
    helper.session(half).then().body("email", org.hamcrest.Matchers.nullValue());
  }
}
