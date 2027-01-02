package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignInHelper.Account;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Light, dark or the mode of the computer, for the own account (Story 1.11). */
@ServerTest
class ModeTest {

  /** While another transaction holds the person, a choice waits. */
  private static final String LOCK = "SELECT 1 FROM core.person FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;

  private Account account;
  private String session;

  @BeforeEach
  void signedIn() {
    helper.startEmpty();
    account = helper.accountWithCodes();
    session = helper.signedIn(account.app());
    clock.forward(Duration.ofSeconds(30));
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** On a page that knows who is signed in. */
  private Response choose(String by, Object mode, Object version) {
    var session = helper.session(by).jsonPath();
    return chooseAs(session.getString("email"), by, mode, version);
  }

  private static Response chooseAs(Object email, String by, Object mode, Object version) {
    var body = new HashMap<String, Object>();
    body.put("email", email);
    body.put("mode", mode);
    body.put("version", version);
    return postIn(by, "/api/staff/mode", body);
  }

  private static void assertStored(Response answer, String mode, int version) {
    answer.then().statusCode(200).body("mode", equalTo(mode)).body("version", equalTo(version));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** What a page of this session is told. */
  private String seen(String by) {
    var answer = helper.session(by);
    answer.then().statusCode(200);
    return answer.jsonPath().getString("mode") + " " + answer.jsonPath().getInt("modeVersion");
  }

  /** Every person with everything, so that a change of somebody else shows. */
  private List<String> everybody() {
    return helper.asAdministrator("SELECT p::text FROM core.person p ORDER BY id");
  }

  /**
   * NEW_ACCOUNT, for the Super Admin and for somebody who joins. No palette was ever chosen, which
   * is shown as Lavender: the browser tests see it.
   */
  @Test
  void aNewAccountHasSystemAndNoChosenPalette() {
    var staff = practices.person(practices.add().one(), "STAFF");
    var theirs = helper.accountWithCodes(staff.link());
    var joined =
        sessionIn(helper.signIn(staff.email(), PASSWORD, theirs.app().codeAt(clock.instant())));

    assertThat(seen(session)).isEqualTo("SYSTEM 0");
    assertThat(seen(joined)).isEqualTo("SYSTEM 0");
    assertThat(helper.asAdministrator("SELECT count(palette) FROM core.person"))
        .containsExactly("0");
  }

  /** CHOSEN and OTHER_COMPUTER. */
  @Test
  void aChoiceIsStoredForEveryComputerOfThisPersonAndForNobodyElse() {
    var both = practices.add();
    var staff = practices.person(both.one(), "STAFF");
    var theirs = practices.sessionOf(staff);
    helper.asAdministrator("TRUNCATE core.history");
    var before = everybody();

    assertStored(choose(theirs, "DARK", 0), "DARK", 1);

    assertThat(seen(practices.sessionOf(staff))).isEqualTo("DARK 1");
    assertThat(everybody()).hasSameSizeAs(before);
    assertThat(everybody().stream().filter(row -> !before.contains(row)))
        .singleElement()
        .satisfies(row -> assertThat(row).contains(staff.id().toString()));
    assertThat(seen(practices.sessionOf(both.one(), "PRACTICE_ADMIN", null))).isEqualTo("SYSTEM 0");
    assertThat(seen(session)).isEqualTo("SYSTEM 0");

    // No row stays, however often somebody presses.
    assertStored(choose(theirs, "LIGHT", 1), "LIGHT", 2);
    assertStored(choose(theirs, "SYSTEM", 2), "SYSTEM", 3);
    assertThat(helper.history()).isEmpty();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** Whoever still has a step to do has shown the password, and sees the own mode already. */
  @Test
  void theModeIsThereBeforeTheSignInIsComplete() {
    assertStored(choose(session, "DARK", 0), "DARK", 1);
    var half = sessionIn(helper.recover(account.recoveryCodes().getFirst()));
    assertThat(seen(half)).isEqualTo("DARK 1");
    assertRefused(choose(half, "LIGHT", 1), 403, "not-allowed");
    assertThat(seen(half)).isEqualTo("DARK 1");
  }

  /** The answer was lost, and the page sends the same press again. */
  @Test
  void aRepeatIsNoOtherChoice() {
    assertStored(choose(session, "DARK", 0), "DARK", 1);
    assertStored(choose(session, "DARK", 0), "DARK", 1);
    assertThat(seen(session)).isEqualTo("DARK 1");
  }

  /** The first press gets lost on its way, and arrives after the second one. */
  @ParameterizedTest
  @CsvSource({"DARK,LIGHT", "DARK,SYSTEM"})
  void aLatePressNeverReplacesANewerOne(String late, String newer) {
    assertStored(choose(session, newer, 0), newer, 1);
    assertRefused(choose(session, late, 0), 409, "mode-changed");
    assertThat(seen(session)).isEqualTo(newer + " 1");
    // From another window, with what is stored now.
    assertStored(choose(session, late, 1), late, 2);
  }

  /** An old tab of the first person, and a second one who signed in meanwhile with this browser. */
  @Test
  void aChoiceOfSomebodyElseIsNeverStored() {
    var both = practices.add();
    var first = practices.person(both.one(), "STAFF");
    var second = practices.person(both.one(), "PRACTICE_ADMIN");
    var shared = practices.sessionOf(second);
    var before = everybody();
    for (var version : new int[] {0, 7}) {
      var answer = chooseAs(first.email(), shared, "DARK", version);
      assertRefused(answer, 409, "mode-changed");
      assertThat(answer.asString()).doesNotContain(first.email(), second.email());
    }
    // Not even when nothing would change.
    assertRefused(chooseAs(first.email(), shared, "SYSTEM", 0), 409, "mode-changed");
    assertThat(everybody()).isEqualTo(before);
    assertStored(chooseAs(second.email(), shared, "DARK", 0), "DARK", 1);
  }

  /** Two windows at the same moment. */
  @Test
  void ofTwoAtOnceOneIsToldThatTheOtherWasFirst() throws Exception {
    var answers =
        helper.whileLocked(
            LOCK, () -> choose(session, "DARK", 0), () -> choose(session, "LIGHT", 0));
    assertStored(answers.getFirst().get(), "DARK", 1);
    assertRefused(answers.getLast().get(), 409, "mode-changed");
    assertThat(seen(session)).isEqualTo("DARK 1");
  }

  /** The gate had let the request in. It waits for the person, and not for the practice. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.person SET removed_at = now() WHERE id = '%s'",
        "DELETE FROM core.session WHERE person_id = '%s'",
        "UPDATE core.session SET expires_at = '2026-12-24T01:00:01Z', started_at = '2026-12-24T01:00:00Z'"
            + " WHERE person_id = '%s'"
      })
  void whoIsRemovedResetOrSignedOutWhileWaitingChangesNothing(String end) throws Exception {
    var staff = practices.person(practices.add().one(), "STAFF");
    var theirs = practices.sessionOf(staff);
    var answer =
        helper.whileItChanges(
            LOCK + "; " + end.formatted(staff.id()), () -> choose(theirs, "DARK", 0));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(helper.asAdministrator("SELECT DISTINCT mode || mode_version FROM core.person"))
        .containsExactly("SYSTEM0");
  }

  @Test
  void onlyARealModeIsStored() {
    var before = everybody();
    for (var wrong : new Object[] {null, "", "dark", "BLUE", true, List.of()}) {
      assertRefused(choose(session, wrong, 0), 400, "bad-request");
    }
    for (var wrong : new Object[] {null, "one", List.of()}) {
      assertRefused(choose(session, "DARK", wrong), 400, "bad-request");
    }
    assertRefused(choose(session, "DARK", -1), 409, "mode-changed");
    var email = helper.session(session).jsonPath().getString("email");
    for (var wrong : new Object[] {null, List.of(email)}) {
      var answer = chooseAs(wrong, session, "DARK", 0);
      assertRefused(answer, 400, "bad-request");
      assertThat(answer.asString()).doesNotContain(email);
    }
    assertRefused(chooseAs(email, "invented", "DARK", 0), 401, "not-signed-in");
    assertThat(everybody()).isEqualTo(before);
  }
}
