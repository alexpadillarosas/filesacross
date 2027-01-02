package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.COMPUTER;
import static com.filesacross.server.testing.SignInHelper.COOKIE;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.WRONG_PASSWORD;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.gate.Product;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.History;
import com.filesacross.core.signin.Passwords;
import com.filesacross.core.signin.RecoveryCodes;
import com.filesacross.core.signin.RememberedComputers;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignIn;
import com.filesacross.core.signin.SignInResult;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

/** Setting up, signing in and signing out as a person of a practice, beside the Super Admin. */
@ServerTest
class PeopleOfPracticesTest {

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject SecretBox secretBox;
  @Inject Passwords passwords;
  @Inject Sessions sessions;
  @Inject RecoveryCodes recoveryCodes;
  @Inject RememberedComputers computers;
  @Inject History history;

  private AuthenticatorApp superAdmin;
  private Practice practice;
  private Person kim;

  @BeforeEach
  void aPracticeAndTheSuperAdmin() {
    helper.startEmpty();
    superAdmin = helper.account();
    practice = practices.add().one();
    kim = practices.person(practice, "STAFF");
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** Kim's account is finished, and the History empty again. */
  private AuthenticatorApp kimsApp() {
    var app = helper.accountWithCodes(kim.link()).app();
    helper.asAdministrator("TRUNCATE core.history");
    return app;
  }

  /** Each entry with "practice", when it belongs to this one, or "platform". */
  private List<String> historyWithPractice() {
    return helper.asAdministrator(
        """
        SELECT type || ' ' || CASE practice_id WHEN '%s' THEN 'practice' ELSE
          coalesce('other ' || practice_id, 'platform') END
        FROM core.history ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(practice.id()));
  }

  /** How many rows of Kim there are in a table, for each practice. */
  private List<String> practicesOfKimIn(String table) {
    return helper.asAdministrator(
        "SELECT DISTINCT practice_id FROM core.%s WHERE person_id = '%s'"
            .formatted(table, kim.id()));
  }

  @Test
  void aSetUpLinkStartsASessionInThePractice() {
    helper.asAdministrator("DELETE FROM core.session WHERE person_id = '" + kim.id() + "'");
    helper.asAdministrator("DELETE FROM core.recovery_code WHERE person_id = '" + kim.id() + "'");
    var app = helper.open(kim.link());

    var session = sessionIn(helper.finish(kim.link(), PASSWORD, app.codeAt(clock.instant())));

    helper
        .session(session)
        .then()
        .body("role", equalTo("STAFF"))
        .body("state", equalTo("SAVE_CODES"));
    var made = helper.firstCodes(session);
    SignInHelper.codesIn(made);
    assertThat(helper.stateOf(sessionIn(helper.confirm(session, made)))).isEqualTo("SIGNED_IN");
    for (var table : List.of("session", "recovery_code")) {
      assertThat(practicesOfKimIn(table)).as(table).containsExactly(practice.id().toString());
    }
    assertThat(historyWithPractice())
        .contains("SET_UP_FINISHED practice")
        .allMatch(entry -> entry.endsWith(" practice"));
    // It works once, as any other link.
    helper.finish(kim.link(), PASSWORD, app.codeAt(clock.instant())).then().statusCode(403);
  }

  @Test
  void aSessionKnowsTheConditionOfItsPractice() {
    var session = practices.sessionOf(practice, "STAFF", null);
    assertCondition(session, false, Set.of(Product.TRANSFERS));
    practices.switchOff(practice);
    assertCondition(session, false, Set.of());
    practices.suspend(practice);
    assertCondition(session, true, Set.of());
    // And nothing of the other practice, which stayed as it was.
    var other = practices.add("Invented Practice Three", TwoPractices.ABN);
    assertThat(sessions.find(practices.sessionOf(other, "STAFF", null)).orElseThrow().caller())
        .isInstanceOfSatisfying(
            Caller.Person.class,
            person ->
                assertThat(person.practice())
                    .isEqualTo(
                        new PracticeState(
                            other.id(), false, Set.of(), false, Set.of(Product.TRANSFERS))));
  }

  private void assertCondition(String session, boolean suspended, Set<Product> switchedOn) {
    assertThat(sessions.find(session).orElseThrow().caller())
        .isEqualTo(
            new Caller.Person(
                kim.id(),
                Role.STAFF,
                new PracticeState(practice.id(), suspended, Set.of(), false, switchedOn)));
  }

  @Test
  void signingOutEndsTheSessionAndARememberedComputerSignsInAgain() {
    var app = kimsApp();
    var session = sessionIn(helper.signIn(kim.email(), PASSWORD, app.codeAt(clock.instant())));
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");

    helper.signOut(session).then().statusCode(204);

    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
    assertThat(historyWithPractice()).containsExactly("SIGNED_IN practice", "SIGNED_OUT practice");

    clock.forward(Duration.ofSeconds(30));
    var computer = helper.rememberComputer(kim.email(), app);
    assertThat(helper.isRemembered(computer)).isTrue();
    var again = helper.signInOn(computer, kim.email(), PASSWORD);
    assertThat(helper.stateOf(sessionIn(again))).isEqualTo("SIGNED_IN");
    // The new token of the same computer. The sign-in didn't take it for one of somebody else.
    assertThat(helper.isRemembered(again.getCookie(COMPUTER))).isTrue();
  }

  /** On a computer where the Super Admin was signed in and remembered. */
  @Test
  void aSignInWithinAPracticeEndsWhatAnotherPersonLeftOnTheComputer() {
    var app = kimsApp();
    var session = helper.signedIn(superAdmin);
    clock.forward(Duration.ofSeconds(30));
    var computer = helper.rememberComputer(superAdmin);

    var token = sessionIn(signInAsKim(app, computer, session));

    helper.session(token).then().body("role", equalTo("STAFF"));
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
    assertThat(helper.isRemembered(computer)).isFalse();
    // Everything about this sign-in belongs to the practice, and what ended to no practice.
    assertThat(historyWithPractice())
        .containsExactly(
            "SIGNED_IN platform",
            "COMPUTER_REMEMBERED platform",
            "SIGNED_IN platform",
            "COMPUTER_REMEMBERED practice",
            "SIGNED_IN practice",
            "COMPUTER_FORGOTTEN platform",
            "SIGNED_OUT platform");
    // 30 days for them, and 7 for the Super Admin.
    assertThat(
            helper.asAdministrator(
                "SELECT max(ends_at - made_at) FROM core.remembered_computer WHERE person_id = '"
                    + kim.id()
                    + "'"))
        .containsExactly("30 days");
  }

  private Response signInAsKim(AuthenticatorApp app, String computer, String session) {
    return helper.signInWith(
        helper.otherAddress(),
        COMPUTER + "=" + computer + "; " + COOKIE + "=" + session,
        Map.of(
            "email",
            kim.email(),
            "password",
            PASSWORD,
            "code",
            app.codeAt(clock.instant()),
            "remember",
            true));
  }

  @Test
  void aRefusedSignInForgetsTheComputerOfAnotherPersonToo() {
    kimsApp();
    var computer = helper.rememberComputer(superAdmin);
    helper.asAdministrator("TRUNCATE core.history");

    helper.signInOn(computer, kim.email(), WRONG_PASSWORD).then().statusCode(403);

    assertThat(helper.isRemembered(computer)).isFalse();
    assertThat(historyWithPractice())
        .containsExactly("SIGN_IN_REFUSED practice", "COMPUTER_FORGOTTEN platform");
  }

  /** The account belongs to the practice, and the address of the visitor to nobody. */
  @Test
  void aBlockedAddressIsRecordedForThePlatformOnce() {
    kimsApp();
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('sign-in.wrong-tries-per-address', 10)");
    var address = helper.otherAddress();
    for (var number = 0; number < 10; number++) {
      helper.signInFrom(address, kim.email(), WRONG_PASSWORD, "1").then().statusCode(403);
    }
    helper.signInFrom(address, kim.email(), WRONG_PASSWORD, "1").then().statusCode(429);

    assertThat(historyWithPractice())
        .filteredOn(entry -> !entry.startsWith("SIGN_IN_REFUSED"))
        .containsExactly("SIGN_IN_LOCKED practice", "ADDRESS_BLOCKED platform");
    assertThat(
            helper.asAdministrator(
                "SELECT details::text FROM core.history WHERE type = 'ADDRESS_BLOCKED'"))
        .containsExactly("{\"MINUTES\": 15, \"WRONG_TRIES\": 10}");
  }

  /** Each of the two that follow a finished sign-in can fail without the other one. */
  @Test
  void aFinishedSignInStaysOneWhenWhatFollowsFails() throws Exception {
    var app = kimsApp();
    var broken =
        new Transactions(
            new PGSimpleDataSource() {
              private static final long serialVersionUID = 1L;

              @Override
              public Connection getConnection() throws SQLException {
                throw new SQLException("invented", "08006");
              }
            });
    var session = helper.signedIn(superAdmin);
    clock.forward(Duration.ofSeconds(30));
    var computer = helper.rememberComputer(superAdmin);

    var withoutForgetting =
        signInWith(new RememberedComputers(broken, sessions, history, clock), sessions);
    assertSignsIn(withoutForgetting, app, computer, session);
    assertThat(helper.isRemembered(computer)).isTrue();
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");

    clock.forward(Duration.ofSeconds(30));
    session = helper.signedIn(superAdmin);
    var withoutEnding = signInWith(computers, new Sessions(broken, history, clock));
    assertSignsIn(withoutEnding, app, computer, session);
    assertThat(helper.isRemembered(computer)).isFalse();
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
  }

  private SignIn signInWith(RememberedComputers usedComputers, Sessions usedSessions) {
    return new SignIn(
        transactions,
        secretBox,
        passwords,
        usedSessions,
        recoveryCodes,
        usedComputers,
        history,
        clock);
  }

  private void assertSignsIn(SignIn signIn, AuthenticatorApp app, String computer, String session)
      throws Exception {
    var result =
        signIn.signIn(
            new SignIn.Attempt(
                kim.email(),
                PASSWORD,
                app.codeAt(clock.instant()),
                null,
                false,
                InetAddress.getByName(helper.otherAddress()),
                session,
                computer));
    assertThat(result)
        .isInstanceOfSatisfying(
            SignInResult.SignedIn.class,
            signedIn -> assertThat(helper.stateOf(signedIn.token())).isEqualTo("SIGNED_IN"));
  }
}
