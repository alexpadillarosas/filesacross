package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.EMAIL;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.WRONG_PASSWORD;
import static com.filesacross.server.testing.SignInHelper.codesIn;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.history.History;
import com.filesacross.core.signin.NewApp;
import com.filesacross.core.signin.RecoveryCodes;
import com.filesacross.core.signin.Sessions;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Recovery codes, and the new authenticator app that follows the use of one. */
@ServerTest
class RecoveryCodesTest {

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject Transactions transactions;
  @Inject SecretBox secretBox;
  @Inject Sessions sessions;
  @Inject RecoveryCodes recoveryCodes;
  @Inject History history;

  private AuthenticatorApp app;
  private List<String> codes;

  @BeforeEach
  void oneAccount() {
    helper.startEmpty();
    var account = helper.accountWithCodes();
    app = account.app();
    codes = account.recoveryCodes();
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private void nextCode() {
    clock.forward(Duration.ofSeconds(30));
  }

  private String code() {
    return app.codeAt(clock.instant());
  }

  private static void assertRefused(Response answer) {
    assertThat(answer.statusCode()).isEqualTo(403);
    assertThat(answer.asString())
        .isEqualTo("{\"type\":\"about:blank\",\"status\":403,\"code\":\"sign-in-refused\"}");
    assertThat(answer.getHeaders().hasHeaderWithName("Set-Cookie")).isFalse();
  }

  private List<String> wrongTries() {
    return helper.asAdministrator("SELECT wrong FROM core.sign_in_try WHERE scope = 'ACCOUNT'");
  }

  /** Until the codes are saved, the session of the set-up can do nothing else. */
  @Test
  void theSetUpEndsWithTenCodesThatAreStoredOnlyAsHashes() {
    helper.startEmpty();
    var token = helper.newLink();
    var newApp = helper.open(token);
    var session = sessionIn(helper.finish(token, PASSWORD, newApp.codeAt(clock.instant())));
    assertThat(helper.stateOf(session)).isEqualTo("SAVE_CODES");

    var made = helper.firstCodes(session);
    var shown = codesIn(made);
    assertThat(shown)
        .hasSize(10)
        .doesNotHaveDuplicates()
        .allMatch(code -> code.matches("([A-Z2-7]{4}-){5}[A-Z2-7]{4}"));
    assertThat(helper.stateOf(session)).isEqualTo("SAVE_CODES");
    var confirmed = helper.confirm(session, made);

    var next = sessionIn(confirmed);
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
    assertThat(helper.stateOf(next)).isEqualTo("SIGNED_IN");
    // Nothing gives them again.
    helper.firstCodes(next).then().statusCode(403);
    var stored =
        String.join("\n", helper.asAdministrator("SELECT c::text FROM core.recovery_code c"));
    assertThat(stored).isNotEmpty();
    for (var code : shown) {
      assertThat(stored).doesNotContain(code, code.replace("-", ""));
    }
    assertThat(helper.history())
        .endsWith(
            "SET_UP_FINISHED PERSON", "RECOVERY_CODES_MADE PERSON", "RECOVERY_CODES_SAVED PERSON");
  }

  @Test
  void anAccountWithoutCodesGetsThemAtTheNextSignIn() {
    helper.asAdministrator("DELETE FROM core.recovery_code");

    var session = helper.signedIn(app);

    assertThat(helper.stateOf(session)).isEqualTo("SAVE_CODES");
    var made = helper.firstCodes(session);
    assertThat(codesIn(made)).hasSize(10);
    assertThat(helper.stateOf(sessionIn(helper.confirm(session, made)))).isEqualTo("SIGNED_IN");
  }

  /** The answer got lost, or the page was closed: the next sign-in shows other ones. */
  @Test
  void codesThatNobodySavedAreMadeAgain() {
    helper.asAdministrator("DELETE FROM core.recovery_code");
    var unseen = codesIn(helper.firstCodes(helper.signedIn(app)));
    nextCode();

    var session = helper.signedIn(app);
    assertThat(helper.stateOf(session)).isEqualTo("SAVE_CODES");
    var made = helper.firstCodes(session);
    sessionIn(helper.confirm(session, made));

    assertRefused(helper.recover(unseen.getFirst()));
    sessionIn(helper.recover(codesIn(made).getFirst()));
  }

  @Test
  void aRecoveryCodeLeadsToANewAppAndNewCodes() {
    var other = helper.signedIn(app);
    nextCode();
    var computer = helper.rememberComputer(app);
    nextCode();
    helper.asAdministrator("TRUNCATE core.history");

    var session = sessionIn(helper.recover(codes.getFirst()));

    assertThat(
            helper.asAdministrator(
                "SELECT details::text FROM core.history WHERE type = 'RECOVERY_CODE_USED'"))
        .containsExactly("{\"SESSIONS\": 2, \"COMPUTERS\": 1}");
    assertThat(helper.stateOf(session)).isEqualTo("NEW_APP");
    // Whoever has the lost phone gets no further.
    assertThat(helper.stateOf(other)).isEqualTo("ENDED");
    assertRefused(helper.signInOn(computer, EMAIL, PASSWORD));
    assertRefused(helper.signIn(EMAIL, PASSWORD, code()));

    helper.openNewApp(session);
    var newApp = helper.openNewApp(session);
    helper.finishNewApp(session, code()).then().statusCode(422).body("code", equalTo("wrong-code"));
    clock.forward(Duration.ofHours(1));
    var connected = sessionIn(helper.finishNewApp(session, newApp.codeAt(clock.instant())));
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
    assertThat(helper.stateOf(connected)).isEqualTo("SAVE_CODES");
    clock.forward(Duration.ofHours(1));
    var made = helper.firstCodes(connected);
    var last = sessionIn(helper.confirm(connected, made));
    assertThat(helper.stateOf(last)).isEqualTo("SIGNED_IN");
    // It lasts as long as if no step had been missing.
    helper.session(last).then().body("endsInSeconds", equalTo(6 * 3600));

    nextCode();
    helper.asAdministrator("DELETE FROM core.sign_in_try");
    assertRefused(helper.signIn(EMAIL, PASSWORD, code()));
    assertRefused(helper.recover(codes.getFirst()));
    assertRefused(helper.recover(codes.getLast()));
    helper.signedIn(newApp);
    assertThat(helper.history())
        .containsExactly(
            "RECOVERY_CODE_USED PERSON",
            "SIGNED_IN PERSON",
            "SIGN_IN_REFUSED VISITOR WRONG_CODE",
            "SIGN_IN_REFUSED VISITOR USED_CODE",
            "AUTHENTICATOR_CONNECTED PERSON",
            "RECOVERY_CODES_MADE PERSON",
            "RECOVERY_CODES_SAVED PERSON",
            "SIGN_IN_REFUSED VISITOR WRONG_CODE",
            "SIGN_IN_REFUSED VISITOR WRONG_RECOVERY_CODE",
            "SIGN_IN_REFUSED VISITOR WRONG_RECOVERY_CODE",
            "SIGNED_IN PERSON");
  }

  @Test
  void leavingBeforeTheNewAppKeepsTheOldOneStopped() {
    var left = sessionIn(helper.recover(codes.get(0)));
    helper.openNewApp(left);
    clock.forward(Duration.ofDays(1));

    assertThat(helper.stateOf(left)).isEqualTo("ENDED");
    assertRefused(helper.signIn(EMAIL, PASSWORD, code()));
    // Another code of the same set still gets the person back in.
    var session = sessionIn(helper.recover(codes.get(1)));
    assertThat(helper.stateOf(session)).isEqualTo("NEW_APP");
  }

  /** After the new app and before the new codes, the rest of the old set still works. */
  @Test
  void leavingBeforeTheNewCodesAsksForThemAgain() {
    var session = sessionIn(helper.recover(codes.get(0)));
    var newApp = helper.openNewApp(session);
    sessionIn(helper.finishNewApp(session, newApp.codeAt(clock.instant())));
    nextCode();

    assertThat(helper.stateOf(helper.signedIn(newApp))).isEqualTo("SAVE_CODES");
    sessionIn(helper.recover(codes.get(1)));
  }

  /** CODE_REUSED. */
  @Test
  void aRecoveryCodeWorksOnceAndASecondTryIsCounted() {
    sessionIn(helper.recover(codes.getFirst()));

    assertRefused(helper.recover(codes.getFirst()));

    assertThat(wrongTries()).containsExactly("1");
    assertThat(helper.history()).endsWith("SIGN_IN_REFUSED VISITOR WRONG_RECOVERY_CODE");
  }

  /** CODE_REUSED, at the same moment: both wait for the same person. */
  @Test
  void theSameRecoveryCodeTwiceAtOnceWorksOnce() throws Exception {
    Callable<Integer> recover = () -> helper.recover(codes.getFirst()).statusCode();
    var answers = helper.whileLocked("SELECT 1 FROM core.person FOR UPDATE", recover, recover);

    assertThat(List.of(answers.getFirst().get(), answers.getLast().get()))
        .containsExactlyInAnyOrder(204, 403);
    assertThat(wrongTries()).containsExactly("1");
    assertThat(helper.asAdministrator("SELECT step FROM core.session")).containsExactly("NEW_APP");
  }

  /** OLD_SET. */
  @Test
  void aNewSetReplacesTheOldOne() {
    var session = helper.signedIn(app);
    nextCode();
    var made = helper.newCodes(session, PASSWORD, code());
    assertThat(codesIn(made)).hasSize(10).doesNotContainAnyElementsOf(codes);
    // Safe to repeat, and the session goes on as it is.
    for (var time = 0; time < 2; time++) {
      var answer = helper.confirm(session, made);
      answer.then().statusCode(204);
      assertThat(answer.getHeaders().hasHeaderWithName("Set-Cookie")).isFalse();
    }
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");

    assertRefused(helper.recover(codes.getFirst()));
    assertThat(wrongTries()).containsExactly("1");
    sessionIn(helper.recover(codesIn(made).getFirst()));
    assertThat(helper.history())
        .containsExactly(
            "SIGNED_IN PERSON",
            "RECOVERY_CODES_MADE PERSON",
            "RECOVERY_CODES_SAVED PERSON",
            "SIGN_IN_REFUSED VISITOR WRONG_RECOVERY_CODE",
            "RECOVERY_CODE_USED PERSON",
            "SIGNED_IN PERSON");
  }

  /** Whoever leaves before saving gets other ones at the next sign-in. */
  @Test
  void theOldSetStopsAtOnceWhenANewOneIsMade() {
    var session = helper.signedIn(app);
    nextCode();
    var unsaved = codesIn(helper.newCodes(session, PASSWORD, code()));

    assertRefused(helper.recover(codes.getFirst()));
    assertRefused(helper.recover(unsaved.getFirst()));
    nextCode();
    var next = helper.signedIn(app);
    assertThat(helper.stateOf(next)).isEqualTo("SAVE_CODES");
    var made = helper.firstCodes(next);
    sessionIn(helper.confirm(next, made));
    sessionIn(helper.recover(codesIn(made).getFirst()));
  }

  /** The rest of the old set works until the new one is saved, but it isn't a new set. */
  @Test
  void aSignInAfterARecoveryCodeEndsOnlyWithNewCodes() {
    var set = helper.asAdministrator("SELECT DISTINCT set_id FROM core.recovery_code").getFirst();
    var session = sessionIn(helper.recover(codes.getFirst()));
    var newApp = helper.openNewApp(session);
    var connected = sessionIn(helper.finishNewApp(session, newApp.codeAt(clock.instant())));

    SignInHelper.postIn(connected, "/api/staff/recovery-codes/saved", Map.of("set", set))
        .then()
        .statusCode(409)
        .body("code", equalTo("codes-replaced"));

    assertThat(helper.stateOf(connected)).isEqualTo("SAVE_CODES");
    sessionIn(helper.confirm(connected, helper.firstCodes(connected)));
  }

  /** The codes were saved in another window, so nothing is missing any more. */
  @Test
  void aCompleteSetEndsAnotherSignInThatWaitsForIt() {
    helper.asAdministrator("DELETE FROM core.recovery_code");
    var first = helper.signedIn(app);
    nextCode();
    var second = helper.signedIn(app);
    var made = helper.firstCodes(first);
    sessionIn(helper.confirm(first, made));

    assertThat(helper.stateOf(sessionIn(helper.confirm(second, made)))).isEqualTo("SIGNED_IN");
  }

  /** The other session ends this one while it waits for the person. */
  @Test
  void aSessionThatEndsMeanwhileSavesNoCodes() throws Exception {
    var session = helper.signedIn(app);
    nextCode();
    var other = helper.signedIn(app);
    nextCode();
    var made = helper.newCodes(session, PASSWORD, code());
    codesIn(made);
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.person FOR UPDATE",
            () -> helper.forgetComputers(other).statusCode(),
            () -> helper.confirm(session, made).statusCode());

    assertThat(answers.getFirst().get()).isEqualTo(204);
    assertThat(answers.getLast().get()).isEqualTo(401);
    assertThat(helper.asAdministrator("SELECT count(saved_at) FROM core.recovery_code"))
        .containsExactly("0");
  }

  @Test
  void aSessionThatEndsMeanwhileGetsNoCodes() throws Exception {
    var other = helper.signedIn(app);
    nextCode();
    helper.asAdministrator("DELETE FROM core.recovery_code");
    var unfinished = helper.signedIn(app);
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.person FOR UPDATE",
            () -> helper.forgetComputers(other).statusCode(),
            () -> helper.firstCodes(unfinished).statusCode());

    assertThat(answers.getFirst().get()).isEqualTo(204);
    assertThat(answers.getLast().get()).isEqualTo(401);
    assertThat(helper.asAdministrator("SELECT 1 FROM core.recovery_code")).isEmpty();
  }

  /** The time can also be over by then. */
  @Test
  void aSessionWhoseTimeIsOverMakesAndSavesNoCodes() {
    var person = UUID.fromString(helper.asAdministrator("SELECT id FROM core.person").getFirst());
    var session = helper.signedIn(app);
    nextCode();
    var made = helper.newCodes(session, PASSWORD, code());
    codesIn(made);
    var set = UUID.fromString(made.jsonPath().getString("set"));
    nextCode();
    var unfinished = helper.signedIn(app);
    clock.forward(Duration.ofHours(8));

    assertThat(recoveryCodes.confirm(PracticeScope.PLATFORM, person, set, session, false).result())
        .isEqualTo(RecoveryCodes.Saved.SESSION_ENDED);
    assertThat(
            recoveryCodes.confirm(PracticeScope.PLATFORM, person, set, unfinished, true).result())
        .isEqualTo(RecoveryCodes.Saved.SESSION_ENDED);
    assertThat(recoveryCodes.makeFirst(PracticeScope.PLATFORM, person, unfinished)).isEmpty();
  }

  @Test
  void theAnswerSaysWhoseCodesTheyAreAndWhenTheyWereMade() {
    var session = helper.signedIn(app);
    nextCode();
    var made = helper.newCodes(session, PASSWORD, code());
    codesIn(made);
    made.then().body("email", equalTo(EMAIL)).body("madeAt", equalTo(clock.instant().toString()));
  }

  /** In another window newer codes were made, so these must not be taken for saved. */
  @Test
  void onlyTheNewestSetCanBeSaved() {
    var session = helper.signedIn(app);
    nextCode();
    var first = helper.newCodes(session, PASSWORD, code());
    codesIn(first);
    nextCode();
    var second = helper.newCodes(session, PASSWORD, code());
    codesIn(second);

    helper.confirm(session, first).then().statusCode(409).body("code", equalTo("codes-replaced"));
    helper.confirm(session, second).then().statusCode(204);
  }

  @Test
  void newCodesNeedThePasswordAndAnUnusedCode() {
    var used = code();
    var session = helper.signedIn(app);
    assertRefused(helper.newCodes(session, PASSWORD, used));
    nextCode();
    assertRefused(helper.newCodes(session, WRONG_PASSWORD, code()));
    assertRefused(helper.newCodes(session, PASSWORD, "000000"));
    assertRefused(helper.newCodes(session, PASSWORD, ""));
    assertThat(wrongTries()).containsExactly("4");

    helper.newCodes(session, PASSWORD, code()).then().statusCode(200);
    assertThat(wrongTries()).isEmpty();
    nextCode();
    for (var number = 0; number < 5; number++) {
      assertRefused(helper.newCodes(session, WRONG_PASSWORD, code()));
    }
    // The same lock as for signing in. The session itself goes on.
    assertRefused(helper.newCodes(session, PASSWORD, code()));
    assertRefused(helper.signIn(EMAIL, PASSWORD, code()));
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
    assertThat(helper.history())
        .contains(
            "CONFIRMATION_REFUSED PERSON USED_CODE",
            "CONFIRMATION_REFUSED PERSON WRONG_PASSWORD",
            "CONFIRMATION_REFUSED PERSON WRONG_CODE",
            "SIGN_IN_LOCKED VISITOR",
            "CONFIRMATION_REFUSED PERSON LOCKED");
  }

  @Test
  void aBlockedAddressGetsNoNewCodes() {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('sign-in.wrong-tries-per-address', 10)");
    var session = helper.signedIn(app);
    // The tests come from this computer itself, as long as no other address is named.
    for (var number = 0; number < 10; number++) {
      helper.signInFrom("127.0.0.1", "invented" + number + "@clinic.example", "x", "1");
    }
    nextCode();
    helper.newCodes(session, PASSWORD, code()).then().statusCode(429);
  }

  @Test
  void wrongRecoveryCodesLockTheAccount() {
    for (var number = 0; number < 5; number++) {
      assertRefused(helper.recover("AAAA-AAAA-AAAA-AAAA-AAAA-AAAA"));
    }
    assertRefused(helper.recover(codes.getFirst()));
    assertRefused(helper.signIn(EMAIL, PASSWORD, code()));
    clock.forward(Duration.ofMinutes(15));
    sessionIn(helper.recover(codes.getFirst()));
  }

  @Test
  void aRecoveryCodeNeedsTheRightPassword() {
    var body =
        java.util.Map.of(
            "email", EMAIL, "password", WRONG_PASSWORD, "recoveryCode", codes.getFirst());
    assertRefused(helper.signInWith(helper.otherAddress(), null, body));
    // It wasn't used up.
    sessionIn(helper.recover(codes.getFirst()));
  }

  @Test
  void aRecoveryCodeCanBeTypedInOtherWays() {
    var typed = codes.getFirst().toLowerCase(Locale.ROOT).replace('-', ' ');
    sessionIn(helper.recover(" " + typed.replace('o', '0').replace('i', '1').replace('b', '8')));
    sessionIn(helper.recover(codes.getLast().replace("-", "")));
    assertRefused(helper.recover("a".repeat(500_000)));
    // As programs copy them: a no-break or thin space, a longer dash, or something invisible.
    var third = codes.get(1);
    sessionIn(
        helper.recover(
            "\u00a0"
                + third.substring(0, 9).replace('-', '\u2013')
                + third.substring(9, 14).replace('-', '\u2009')
                + third.substring(14, 19).replace('-', '\u2011')
                + "\u200b"
                + third.substring(19).replace('-', '\u2212')
                + "\u3000"));
    // An empty one is as none, so the code is missing.
    assertRefused(helper.recover(" "));
    assertThat(helper.history()).endsWith("SIGN_IN_REFUSED VISITOR WRONG_CODE");
  }

  @Test
  void twoConfirmationsAtOnceGiveOneSession() throws Exception {
    helper.asAdministrator("DELETE FROM core.recovery_code");
    var session = helper.signedIn(app);
    var made = helper.firstCodes(session);
    codesIn(made);
    Callable<Integer> confirm = () -> helper.confirm(session, made).statusCode();
    var answers = helper.whileLocked("SELECT 1 FROM core.person FOR UPDATE", confirm, confirm);

    assertThat(List.of(answers.getFirst().get(), answers.getLast().get()))
        .containsExactlyInAnyOrder(204, 401);
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.session WHERE step IS NULL"))
        .containsExactly("1");
    assertThat(helper.history()).filteredOn("RECOVERY_CODES_SAVED PERSON"::equals).hasSize(1);
  }

  @Test
  void twoNewAppsAtOnceConnectOne() throws Exception {
    var session = sessionIn(helper.recover(codes.getFirst()));
    // Nothing to finish before a key was made.
    helper.finishNewApp(session, "123456").then().statusCode(401);
    var typed = helper.openNewApp(session).codeAt(clock.instant());
    Callable<Integer> finish = () -> helper.finishNewApp(session, typed).statusCode();
    var answers = helper.whileLocked("SELECT 1 FROM core.person FOR UPDATE", finish, finish);

    assertThat(List.of(answers.getFirst().get(), answers.getLast().get()))
        .containsExactlyInAnyOrder(204, 401);
    assertThat(helper.history()).filteredOn("AUTHENTICATOR_CONNECTED PERSON"::equals).hasSize(1);
  }

  /** What the person sees now belongs to the newest key, so the finish with an older one stops. */
  @Test
  void aKeyReplacedWhileAFinishRunsLeavesTheNewestOne() {
    var newest = new AtomicReference<AuthenticatorApp>();
    var session = sessionIn(helper.recover(codes.getFirst()));
    var person = UUID.fromString(helper.asAdministrator("SELECT id FROM core.person").getFirst());
    var disturbed =
        new NewApp(
            transactions,
            new SecretBox() {
              @Override
              public byte[] close(byte[] secret, UUID owner) {
                return secretBox.close(secret, owner);
              }

              @Override
              public byte[] open(byte[] closed, UUID owner) {
                newest.set(helper.openNewApp(session));
                return secretBox.open(closed, owner);
              }
            },
            sessions,
            history,
            clock);
    var first = helper.openNewApp(session);

    assertThat(
            disturbed
                .finish(PracticeScope.PLATFORM, person, session, first.codeAt(clock.instant()))
                .result())
        .isEqualTo(NewApp.Result.KEY_REPLACED);

    assertThat(helper.stateOf(session)).isEqualTo("NEW_APP");
    sessionIn(helper.finishNewApp(session, newest.get().codeAt(clock.instant())));
  }

  /** The new key waits first, so it is there before the finish of the older one. */
  @Test
  void theAnswerSaysThatTheKeyWasReplaced() throws Exception {
    var session = sessionIn(helper.recover(codes.getFirst()));
    var typed = helper.openNewApp(session).codeAt(clock.instant());
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.session FOR UPDATE",
            () -> helper.openNewApp(session) == null ? null : "opened",
            () -> helper.finishNewApp(session, typed).jsonPath().getString("code"));

    assertThat(answers.getFirst().get()).isEqualTo("opened");
    assertThat(answers.getLast().get()).isEqualTo("key-replaced");
  }

  @Test
  void aSessionThatEndsMeanwhileGetsNoKey() throws Exception {
    var session = sessionIn(helper.recover(codes.getFirst()));
    var answers =
        helper.<Object>whileLocked(
            "SELECT 1 FROM core.session FOR UPDATE",
            () -> helper.signOut(session).statusCode(),
            () -> SignInHelper.postIn(session, "/api/staff/new-app/open", "{}").statusCode());

    assertThat(answers.getFirst().get()).isEqualTo(204);
    assertThat(answers.getLast().get()).isEqualTo(401);
  }

  /** The reset has passed the person, and the recovery waits for it. */
  @Test
  void aResetEndsTheCodesAlsoOnesBeingUsed() throws Exception {
    var answers =
        helper.<Object>whileLocked(
            "SELECT 1 FROM core.person FOR UPDATE",
            helper::reset,
            () -> helper.recover(codes.getFirst()).statusCode());

    assertThat(answers.getLast().get()).isEqualTo(403);
    assertThat(helper.asAdministrator("SELECT 1 FROM core.recovery_code")).isEmpty();
    assertThat(helper.asAdministrator("SELECT 1 FROM core.session")).isEmpty();
  }

  @Test
  void theHistoryHoldsNoCodes() {
    var session = sessionIn(helper.recover(codes.getFirst()));
    var newApp = helper.openNewApp(session);
    sessionIn(helper.finishNewApp(session, newApp.codeAt(clock.instant())));
    var entries = String.join("\n", helper.asAdministrator("SELECT h::text FROM core.history h"));
    assertThat(entries)
        .contains("RECOVERY_CODE_USED", "\"METHOD\": \"RECOVERY_CODE\"".replace("\"", "\"\""))
        .doesNotContain(codes.getFirst(), codes.getFirst().replace("-", ""), newApp.key(), session);
  }

  @Test
  void aRequestWithoutContentIsRefused() {
    var session = helper.signedIn(app);
    for (var path : List.of("recovery-codes", "recovery-codes/saved")) {
      SignInHelper.postIn(session, "/api/staff/" + path, "").then().statusCode(400);
    }
    SignInHelper.postIn(session, "/api/staff/recovery-codes/saved", "{}").then().statusCode(400);
  }
}
