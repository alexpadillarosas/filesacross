package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.COMPUTER;
import static com.filesacross.server.testing.SignInHelper.COOKIE;
import static com.filesacross.server.testing.SignInHelper.EMAIL;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.WRONG_PASSWORD;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.encryption.SecretBox;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.KnownSecrets;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** "Remember this computer", "Forget all my computers", and the time that a session has left. */
@ServerTest
class RememberedComputersTest {

  private static final String UNKNOWN = KnownSecrets.remember("nobody.invented@clinic.example");
  private static final String OTHER = KnownSecrets.remember("sam.invented@clinic.example");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject SecretBox secretBox;

  private AuthenticatorApp app;

  @BeforeEach
  void oneAccount() {
    helper.startEmpty();
    app = helper.account();
    helper.asOwner("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private void nextCode() {
    clock.forward(Duration.ofSeconds(30));
  }

  private static void assertRefused(Response answer) {
    answer.then().statusCode(403).body("code", equalTo("sign-in-refused"));
    assertThat(answer.getHeaders().hasHeaderWithName("Set-Cookie")).isFalse();
  }

  private static String nextTokenIn(Response answer) {
    sessionIn(answer);
    return KnownSecrets.remember(answer.getCookie(COMPUTER));
  }

  /** REMEMBERED, on day 6. */
  @Test
  void onARememberedComputerThePasswordIsEnough() {
    var computer = helper.rememberComputer(app);
    clock.forward(Duration.ofDays(6));
    assertThat(helper.isRemembered(computer)).isTrue();

    var answer = helper.signInOn(computer, EMAIL, PASSWORD);

    assertThat(helper.stateOf(sessionIn(answer))).isEqualTo("SIGNED_IN");
    // New after each use, and with the end that was fixed at the beginning.
    assertThat(nextTokenIn(answer)).isNotEqualTo(computer);
    assertThat(answer.getHeaders().getValues("Set-Cookie"))
        .filteredOn(cookie -> cookie.startsWith(COMPUTER))
        .singleElement()
        .asString()
        .contains("; Path=/; Secure; HttpOnly; SameSite=Strict", "; Max-Age=86400")
        .doesNotContain("Domain");
    assertThat(helper.asOwner("SELECT ends_at - made_at FROM core.remembered_computer"))
        .containsExactly("7 days");
    assertThat(helper.asOwner("SELECT c::text FROM core.remembered_computer c").toString())
        .doesNotContain(computer.substring(computer.indexOf('.') + 1));
    assertThat(
            helper.asOwner(
                "SELECT details ->> 'METHOD' FROM core.history WHERE type = 'SIGNED_IN'"
                    + " ORDER BY happened_at"))
        .containsExactly("AUTHENTICATOR_CODE", "REMEMBERED_COMPUTER");
    assertThat(
            helper.asOwner(
                "SELECT details ->> 'DAYS' FROM core.history WHERE type = 'COMPUTER_REMEMBERED'"))
        .containsExactly("7");
    assertThat(helper.history())
        .containsExactly(
            "COMPUTER_REMEMBERED PERSON",
            "SIGNED_IN PERSON",
            "SESSION_ENDED PERSON",
            "SIGNED_IN PERSON");
  }

  @Test
  void theNextTokenWorksTheNextTime() {
    var second = nextTokenIn(helper.signInOn(helper.rememberComputer(app), EMAIL, PASSWORD));
    var third = nextTokenIn(helper.signInOn(second, EMAIL, PASSWORD));
    assertThat(helper.isRemembered(third)).isTrue();
  }

  @Test
  void thePasswordIsStillNeededAndCounted() {
    var computer = helper.rememberComputer(app);
    for (var number = 0; number < 5; number++) {
      assertRefused(helper.signInOn(computer, EMAIL, WRONG_PASSWORD));
    }
    assertRefused(helper.signInOn(computer, EMAIL, PASSWORD));
    clock.forward(Duration.ofMinutes(15));
    sessionIn(helper.signInOn(computer, EMAIL, PASSWORD));
  }

  @Test
  void anyOtherComputerStillNeedsTheCode() {
    helper.rememberComputer(app);
    nextCode();
    assertRefused(helper.signIn(EMAIL, PASSWORD, ""));
    // Without the tick nothing is remembered.
    var answer = helper.signIn(EMAIL, PASSWORD, app.codeAt(clock.instant()));
    sessionIn(answer);
    assertThat(answer.getCookie(COMPUTER)).isNull();
  }

  /** REMEMBER_ENDED for the Super Admin, although the computer was used in between. */
  @Test
  void afterSevenDaysTheCodeIsAskedAgain() {
    var computer = helper.rememberComputer(app);
    clock.forward(Duration.ofDays(7).minusSeconds(1));
    computer = nextTokenIn(helper.signInOn(computer, EMAIL, PASSWORD));

    clock.forward(Duration.ofSeconds(1));

    assertThat(helper.isRemembered(computer)).isFalse();
    assertRefused(helper.signInOn(computer, EMAIL, PASSWORD));
    assertThat(helper.asOwner("SELECT 1 FROM core.remembered_computer")).isEmpty();
  }

  /** REMEMBER_ENDED for 30 days. The length of the others is tested here with this one role. */
  @Test
  void theNumberOfDaysComesFromTheSettings() {
    helper.asOwner(
        "INSERT INTO core.setting VALUES ('remembered-computer.length-super-admin', 30)");
    var computer = helper.rememberComputer(app);
    clock.forward(Duration.ofDays(29));
    computer = nextTokenIn(helper.signInOn(computer, EMAIL, PASSWORD));
    clock.forward(Duration.ofDays(2));
    assertRefused(helper.signInOn(computer, EMAIL, PASSWORD));

    assertThat(
            helper.asOwner(
                "SELECT details ->> 'DAYS' FROM core.history WHERE type = 'COMPUTER_REMEMBERED'"))
        .containsExactly("30");

    helper.asOwner("UPDATE core.setting SET value = 0");
    var answer =
        helper.signInWith(
            helper.otherAddress(),
            null,
            Map.of(
                "email",
                EMAIL,
                "password",
                PASSWORD,
                "code",
                app.codeAt(clock.instant()),
                "remember",
                true));
    sessionIn(answer);
    assertThat(answer.getCookie(COMPUTER)).isNull();
  }

  /** With 0 no more computers are remembered, and the ones that are keep their end. */
  @Test
  void aComputerThatIsRememberedKeepsItsEndWhenTheSettingChanges() {
    var computer = helper.rememberComputer(app);
    helper.asOwner("INSERT INTO core.setting VALUES ('remembered-computer.length-super-admin', 0)");
    clock.forward(Duration.ofDays(7).minusSeconds(1));
    computer = nextTokenIn(helper.signInOn(computer, EMAIL, PASSWORD));

    clock.forward(Duration.ofSeconds(1));
    assertRefused(helper.signInOn(computer, EMAIL, PASSWORD));
  }

  @Test
  void aCodeWithoutTheTickForgetsTheComputer() {
    var computer = helper.rememberComputer(app);
    nextCode();
    var answer =
        helper.signInWith(
            helper.otherAddress(),
            COMPUTER + "=" + computer,
            Map.of("email", EMAIL, "password", PASSWORD, "code", app.codeAt(clock.instant())));

    sessionIn(answer);
    assertThat(answer.getCookie(COMPUTER)).isNull();
    assertThat(helper.isRemembered(computer)).isFalse();
    assertThat(helper.history())
        .endsWith("COMPUTER_FORGOTTEN PERSON NOT_TICKED", "SIGNED_IN PERSON");
  }

  /** STOLEN_TOKEN: a second use of the same token means that there are two copies. */
  @Test
  void aTokenThatWasReplacedForgetsTheComputer() {
    var first = helper.rememberComputer(app);
    var second = nextTokenIn(helper.signInOn(first, EMAIL, PASSWORD));
    var third = nextTokenIn(helper.signInOn(second, EMAIL, PASSWORD));
    assertThat(helper.isRemembered(first)).isFalse();
    assertThat(helper.isRemembered(third)).isTrue();

    assertRefused(helper.signInOn(first, EMAIL, PASSWORD));

    assertThat(helper.isRemembered(third)).isFalse();
    assertRefused(helper.signInOn(third, EMAIL, PASSWORD));
    assertThat(helper.history())
        .containsSubsequence(
            "COMPUTER_FORGOTTEN VISITOR REPLACED", "SIGN_IN_REFUSED VISITOR WRONG_CODE")
        .filteredOn(entry -> entry.startsWith("COMPUTER_FORGOTTEN"))
        .hasSize(1);
  }

  @Test
  void theSameTokenTwiceAtOnceWorksOnce() throws Exception {
    var computer = helper.rememberComputer(app);
    Callable<Integer> signIn = () -> helper.signInOn(computer, EMAIL, PASSWORD).statusCode();
    var answers = helper.whileLocked("SELECT 1 FROM core.person FOR UPDATE", signIn, signIn);

    assertThat(List.of(answers.getFirst().get(), answers.getLast().get()))
        .containsExactlyInAnyOrder(204, 403);
    assertThat(helper.asOwner("SELECT 1 FROM core.remembered_computer")).isEmpty();
  }

  /** STOLEN_TOKEN: the same happens whether the typed address has an account or not. */
  @Test
  void aTokenOfSomebodyElseForgetsTheComputer() throws Exception {
    // The database allows only one Super Admin, and no other role exists yet.
    helper.asOwner("DROP INDEX core.one_super_admin");
    try {
      var other = UUID.randomUUID();
      var secret = secretBox.close(new byte[20], other);
      helper.asOwner(
          """
          INSERT INTO core.person SELECT '%s', '%s', role, password_hash, '\\x%s'::bytea, 0,
            created_at, set_up_at FROM core.person\
          """
              .formatted(other, OTHER, HexFormat.of().formatHex(secret)));
      for (var email : List.of(OTHER, UNKNOWN)) {
        helper.asOwner("TRUNCATE core.history");
        var computer = helper.rememberComputer(app);

        assertRefused(helper.signInOn(computer, email, PASSWORD));

        assertThat(helper.isRemembered(computer)).isFalse();
        assertThat(helper.history()).contains("COMPUTER_FORGOTTEN VISITOR OTHER_PERSON");
        nextCode();
      }

      // With the right code, the other person gets in, and the computer is forgotten too.
      var computer = helper.rememberComputer(app);
      var code = new AuthenticatorApp("A".repeat(32)).codeAt(clock.instant());
      sessionIn(
          helper.signInWith(
              helper.otherAddress(),
              COMPUTER + "=" + computer,
              Map.of("email", OTHER, "password", PASSWORD, "code", code)));
      assertThat(helper.isRemembered(computer)).isFalse();
    } finally {
      helper.asOwner("DELETE FROM core.person WHERE email = '" + OTHER + "'");
      helper.asOwner(
          "CREATE UNIQUE INDEX one_super_admin ON core.person (role) WHERE role = 'SUPER_ADMIN'");
    }
  }

  @Test
  void anInventedTokenChangesNothing() {
    var computer = helper.rememberComputer(app);
    for (var token : List.of("", "invented", "x.y", UUID.randomUUID() + ".x", "a".repeat(5000))) {
      assertThat(helper.isRemembered(token)).isFalse();
      assertRefused(helper.signInOn(token, EMAIL, PASSWORD));
      helper.asOwner("DELETE FROM core.sign_in_try");
    }
    sessionIn(helper.signInOn(computer, EMAIL, PASSWORD));
  }

  /** Remembering again on the same computer replaces it, with a new end. */
  @Test
  void aComputerIsRememberedOnce() {
    var computer = helper.rememberComputer(app);
    clock.forward(Duration.ofDays(3));
    var answer =
        helper.signInWith(
            helper.otherAddress(),
            COMPUTER + "=" + computer,
            Map.of(
                "email",
                EMAIL,
                "password",
                PASSWORD,
                "code",
                app.codeAt(clock.instant()),
                "remember",
                true));
    assertThat(helper.isRemembered(nextTokenIn(answer))).isTrue();
    assertThat(helper.isRemembered(computer)).isFalse();
    assertThat(helper.asOwner("SELECT count(*) FROM core.remembered_computer"))
        .containsExactly("1");
  }

  /** New ones are shown at that sign-in, and only the code proves who sees them. */
  @Test
  void withoutRecoveryCodesTheCodeIsNeeded() {
    var computer = helper.rememberComputer(app);
    helper.asOwner("DELETE FROM core.recovery_code");
    assertThat(helper.isRemembered(computer)).isFalse();
    assertRefused(helper.signInOn(computer, EMAIL, PASSWORD));
  }

  /** FORGET_ALL. */
  @Test
  void forgettingAllComputersEndsEveryOtherSession() {
    var first = helper.rememberComputer(app);
    nextCode();
    var second = helper.rememberComputer(app);
    nextCode();
    var otherSession = helper.signedIn(app);
    nextCode();
    var session = helper.signedIn(app);

    var answer = helper.forgetComputers(session);

    answer.then().statusCode(204);
    assertThat(answer.getHeader("Set-Cookie")).contains(COMPUTER + "=;", "Max-Age=0", "Secure");
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
    assertThat(helper.stateOf(otherSession)).isEqualTo("ENDED");
    for (var computer : List.of(first, second)) {
      assertThat(helper.isRemembered(computer)).isFalse();
      assertRefused(helper.signInOn(computer, EMAIL, PASSWORD));
    }
    assertThat(
            helper.asOwner(
                "SELECT details::text FROM core.history WHERE type = 'ALL_COMPUTERS_FORGOTTEN'"))
        .containsExactly("{\"SESSIONS\": 3, \"COMPUTERS\": 2}");
  }

  /** The sign-in has read the computer before it is forgotten, and waits for the person. */
  @Test
  void forgettingWinsOverASignInAtTheSameMoment() throws Exception {
    var computer = helper.rememberComputer(app);
    nextCode();
    var session = helper.signedIn(app);
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.person FOR UPDATE",
            () -> helper.forgetComputers(session).statusCode(),
            () -> helper.signInOn(computer, EMAIL, PASSWORD).statusCode());

    assertThat(answers.getFirst().get()).isEqualTo(204);
    assertThat(answers.getLast().get()).isEqualTo(403);
    assertThat(helper.asOwner("SELECT count(*) FROM core.session")).containsExactly("1");
  }

  @Test
  void aResetForgetsTheComputers() {
    var computer = helper.rememberComputer(app);
    helper.reset();
    assertThat(helper.isRemembered(computer)).isFalse();
    assertThat(helper.asOwner("SELECT 1 FROM core.remembered_computer")).isEmpty();
  }

  /** Signing out ends the session, and the computer stays remembered. */
  @Test
  void signingOutKeepsTheComputer() {
    var computer = helper.rememberComputer(app);
    nextCode();
    helper.signOut(helper.signedIn(app)).then().statusCode(204);
    assertThat(helper.isRemembered(computer)).isTrue();
  }

  /** WARNING: the page counts from what the server says. */
  @Test
  void aSessionSaysHowLongItLastsAndWhenToWarn() {
    var session = helper.signedIn(app);
    assertTimes(session, 8 * 3600, 8 * 3600 - 600);
    clock.forward(Duration.ofHours(8).minusMinutes(10));
    assertTimes(session, 600, 0);
    helper.asOwner("INSERT INTO core.setting VALUES ('session.warning', 2)");
    assertTimes(session, 600, 480);
    clock.forward(Duration.ofMinutes(9));
    assertTimes(session, 60, 0);
  }

  private void assertTimes(String session, int end, int warning) {
    helper
        .session(session)
        .then()
        .statusCode(200)
        .body("endsInSeconds", equalTo(end))
        .body("warnInSeconds", equalTo(warning));
  }

  /** Whatever is asked, and in the History once. */
  @Test
  void aSessionWhoseTimeIsOverIsRefusedAndRecorded() {
    var session = helper.signedIn(app);
    clock.forward(Duration.ofHours(8));
    helper.forgetComputers(session).then().statusCode(401);
    helper.newCodes(session, PASSWORD, "123456").then().statusCode(401);
    helper.session(session).then().statusCode(401);
    assertThat(helper.history()).containsExactly("SIGNED_IN PERSON", "SESSION_ENDED PERSON");
  }

  @Test
  void theCookieOfTheSessionStillEndsWithTheBrowser() {
    var answer =
        helper.signInWith(
            helper.otherAddress(),
            null,
            Map.of(
                "email",
                EMAIL,
                "password",
                PASSWORD,
                "code",
                app.codeAt(clock.instant()),
                "remember",
                true));
    sessionIn(answer);
    assertThat(answer.getHeaders().getValues("Set-Cookie"))
        .filteredOn(cookie -> cookie.startsWith(COOKIE))
        .singleElement()
        .asString()
        .doesNotContain("Max-Age");
  }
}
