package com.filesacross.server.staff;

import static com.filesacross.server.testing.PasskeyHelper.idIn;
import static com.filesacross.server.testing.PasskeyHelper.list;
import static com.filesacross.server.testing.PasskeyHelper.valuesIn;
import static com.filesacross.server.testing.SignInHelper.EMAIL;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.WRONG_PASSWORD;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.core.signin.SuperAdminAccount.State;
import com.filesacross.server.testing.PasskeyDevice;
import com.filesacross.server.testing.PasskeyDevice.Mistake;
import com.filesacross.server.testing.PasskeyHelper;
import com.filesacross.server.testing.PasskeyHelper.Complete;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Two passkeys take the place of the password of the Super Admin (Story 6.8). */
@ServerTest
class PasskeysTest {

  /** What every change of the account waits for. */
  private static final String LOCK =
      "SELECT 1 FROM core.person WHERE role = 'SUPER_ADMIN' FOR UPDATE";

  /** What is left of a password, an app, codes, computers and links. */
  private static final String OLD_WAY =
      """
      SELECT concat_ws(' ', password_hash IS NOT NULL OR authenticator_secret IS NOT NULL
          OR authenticator_last_step IS NOT NULL OR set_up_at IS NOT NULL,
        (SELECT count(*) FROM core.recovery_code), (SELECT count(*) FROM core.remembered_computer),
        (SELECT count(*) FROM core.set_up_link)) FROM core.person\
      """;

  private static final String SESSIONS = "SELECT count(*) FROM core.session";

  @Inject SignInHelper helper;
  @Inject PasskeyHelper passkeys;
  @Inject TwoPractices practices;
  @Inject TestClock clock;
  @Inject EmailWorker worker;

  @BeforeEach
  void startEmpty() {
    helper.startEmpty();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private static void assertProblem(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private static void assertRefused(Response answer) {
    assertProblem(answer, 403, "sign-in-refused");
    assertThat(answer.getCookie(SignInHelper.COOKIE)).isNull();
  }

  /** Nobody asked, or not any more: nothing was tried, so nothing is counted. */
  private static void assertEnded(Response answer) {
    assertProblem(answer, 409, "question-ended");
    assertThat(answer.getCookie(SignInHelper.COOKIE)).isNull();
  }

  private String wrongTries() {
    return helper
        .asAdministrator("SELECT coalesce(sum(wrong), 0) FROM core.sign_in_try")
        .getFirst();
  }

  private static List<Boolean> used(String session) {
    var all = list(session);
    all.then().statusCode(200);
    return all.jsonPath().getList("passkeys").stream()
        .map(one -> ((Map<?, ?>) one).get("lastUsedAt") != null)
        .toList();
  }

  private List<String> subjects() {
    worker.sendDue();
    return SentEmails.all().stream().map(email -> email.subject()).sorted().toList();
  }

  // Setting up ------------------------------------------------------------------------------------

  /** SET_UP, OLD_WAY and EMAIL. */
  @Test
  void twoPasskeysThatWereUsedTakeThePlaceOfEverythingElse() {
    var account = helper.accountWithCodes();
    var app = account.app();
    var computer = helper.rememberComputer(app);
    clock.forward(Duration.ofSeconds(30));
    var elsewhere = helper.signedIn(app);
    clock.forward(Duration.ofSeconds(30));
    var session = helper.signedIn(app);
    list(session)
        .then()
        .statusCode(200)
        .body("complete", equalTo(false))
        .body("passkeys.size()", equalTo(0));
    helper.asAdministrator("TRUNCATE core.history");

    var first = new PasskeyDevice(false);
    var firstId = passkeys.added(session, " Laptop ", first, app);
    assertThat(helper.history()).containsExactly("PASSKEY_ADDED PERSON");
    assertThat(used(session)).containsExactly(false);
    var withFirst = sessionIn(passkeys.useFirst(session, firstId, first));
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
    assertThat(helper.stateOf(elsewhere)).isEqualTo("SIGNED_IN");

    var second = new PasskeyDevice(true);
    var secondId = passkeys.added(withFirst, "Phone", second, app);
    assertThat(helper.stateOf(withFirst)).isEqualTo("SIGNED_IN");
    var both = passkeys.useFirst(withFirst, secondId, second);
    var session2 = sessionIn(both);

    assertThat(helper.asAdministrator(OLD_WAY)).containsExactly("f 0 0 0");
    assertThat(helper.stateOf(elsewhere)).isEqualTo("ENDED");
    assertThat(helper.stateOf(withFirst)).isEqualTo("ENDED");
    assertThat(helper.stateOf(session2)).isEqualTo("SIGNED_IN");
    list(session2)
        .then()
        .body("complete", equalTo(true))
        .body("passkeys.name", equalTo(List.of("Laptop", "Phone")))
        .body("passkeys.canBeCopied", equalTo(List.of(false, true)))
        .body("passkeys.ofThisSession", equalTo(List.of(false, true)));
    assertThat(helper.history())
        .containsSubsequence(
            "PASSKEY_ADDED PERSON",
            "PASSKEY_FIRST_USED PERSON",
            "SIGNED_OUT PERSON",
            "SIGNED_IN PERSON",
            "PASSKEY_ADDED PERSON",
            "PASSKEY_FIRST_USED PERSON",
            "PASSKEYS_COMPLETE PERSON",
            "SIGNED_IN PERSON");
    assertThat(
            helper.asAdministrator(
                "SELECT DISTINCT actor_id = subject_id AND actor_id = p.id FROM core.history,"
                    + " core.person p"))
        .containsExactly("t");
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', details ->> 'COMPUTERS', details ->> 'SESSIONS')"
                    + " FROM core.history WHERE type = 'PASSKEYS_COMPLETE'"))
        .containsExactly("1 3");

    clock.forward(Duration.ofSeconds(30));
    var unknown = helper.signIn("nobody@clinic.example", PASSWORD, "123456");
    for (var old :
        List.of(
            helper.signIn(EMAIL, PASSWORD, app.codeAt(clock.instant())),
            helper.recover(account.recoveryCodes().getFirst()),
            helper.signInOn(computer, EMAIL, PASSWORD))) {
      assertRefused(old);
      assertThat(old.asString()).isEqualTo(unknown.asString());
    }
    sessionIn(passkeys.signIn(first));
    sessionIn(passkeys.signIn(second));
    // The second one took the place of the first one, which was still waiting.
    assertThat(subjects())
        .containsExactly(
            "A passkey was added to your FilesAcross sign-in",
            "Only your passkeys let you in to FilesAcross now");
  }

  @Test
  void theSuperAdminIsToldOfEachPasskey() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var id = passkeys.added(session, "Laptop", new PasskeyDevice(false), app);
    assertThat(subjects()).hasSize(1);
    var email = SentEmails.all().getFirst();
    assertThat(email.to()).isEqualTo(EMAIL);
    assertThat(email.subject() + email.text()).contains("passkey").doesNotContain("Laptop", "#");

    passkeys.remove(session, id, passkeys.typed(app)).then().statusCode(204);

    assertThat(subjects()).doesNotHaveDuplicates().hasSize(2);
    assertThat(helper.history()).endsWith("PASSKEY_REMOVED PERSON");
  }

  /** ONE_ONLY: with one of two, the old way stays whole. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void untilBothWereUsedTheOldWayStaysWhole(boolean secondWasMade) {
    var account = helper.accountWithCodes();
    var app = account.app();
    var session = helper.signedIn(app);
    var first = new PasskeyDevice(false);
    session =
        sessionIn(passkeys.useFirst(session, passkeys.added(session, "Laptop", first, app), first));
    if (secondWasMade) {
      var second = new PasskeyDevice(false);
      passkeys.added(session, "Phone", second, app);
      assertRefused(passkeys.signIn(second));
    }

    var before = wrongTries();
    assertRefused(passkeys.signIn(first));
    assertThat(helper.history()).endsWith("SIGN_IN_REFUSED VISITOR PASSKEYS_INCOMPLETE");
    // It was the right one, only too early.
    assertThat(wrongTries()).isEqualTo(before);

    clock.forward(Duration.ofSeconds(30));
    var computer = helper.rememberComputer(app);
    helper.signInOn(computer, EMAIL, PASSWORD).then().statusCode(204);
    helper.recover(account.recoveryCodes().getFirst()).then().statusCode(204);
    assertThat(helper.command().state()).isEqualTo(State.FINISHED);
  }

  /** Two that were made and never used let nobody in, and take nothing away. */
  @Test
  void passkeysThatWereNeverUsedCountForNothing() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var devices = List.of(new PasskeyDevice(false), new PasskeyDevice(false));
    devices.forEach(device -> passkeys.added(session, "Laptop", device, app));

    devices.forEach(device -> assertRefused(passkeys.signIn(device)));

    assertProblem(passkeys.start(session, "Third", passkeys.typed(app)), 409, "passkeys-full");
    clock.forward(Duration.ofSeconds(30));
    helper.signedIn(app);
  }

  @Test
  void theNameIsCheckedBeforeTheDeviceMakesAnything() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var proof = passkeys.typed(app);
    assertProblem(passkeys.start(session, " ", proof), 422, "name-missing");
    assertProblem(passkeys.start(session, "a".repeat(61), proof), 422, "name-too-long");
    var device = new PasskeyDevice(false);
    var asked = passkeys.start(session, "a".repeat(60), proof);
    asked.then().statusCode(200).body("email", equalTo(EMAIL));
    assertProblem(passkeys.keep(session, "", device.make(valuesIn(asked))), 422, "name-missing");
  }

  /** The device is told which passkeys are there, and the same one is never kept twice. */
  @Test
  void oneDeviceIsNeverBoth() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var device = new PasskeyDevice(false);
    passkeys.added(session, "Laptop", device, app);

    var asked = passkeys.start(session, "Again", passkeys.typed(app));

    asked.then().statusCode(200).body("present", equalTo(List.of(device.credential())));
    assertRefused(passkeys.keep(session, "Again", device.make(valuesIn(asked))));
    assertThat(used(session)).hasSize(1);
  }

  // Whoever only has the session
  // --------------------------------------------------------------------

  @Test
  void aSessionAloneChangesNothing() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var thief = new PasskeyDevice(false);

    assertRefused(passkeys.add(session, "Thief", thief, Map.of()));
    assertRefused(
        passkeys.add(
            session,
            "Thief",
            thief,
            Map.of("password", WRONG_PASSWORD, "code", app.codeAt(clock.instant()))));
    // Without a question, or with one for something else.
    assertRefused(passkeys.keep(session, "Thief", thief.make(invented())));
    assertProblem(passkeys.askToConfirm(session, null), 409, "list-changed");

    assertThat(used(session)).isEmpty();
    assertThat(helper.history()).filteredOn(entry -> entry.contains("PASSKEY_ADDED")).isEmpty();
    assertThat(helper.history()).contains("CONFIRMATION_REFUSED PERSON WRONG_PASSWORD");
  }

  private static Map<String, String> invented() {
    return Map.of("challenge", "A".repeat(43), "address", "app.localhost", "owner", "AAAA");
  }

  /** Not even a wrong password for as long as it takes. */
  @Test
  void wrongConfirmationsLockLikeWrongSignIns() {
    var app = helper.account();
    var session = helper.signedIn(app);
    for (var number = 0; number < 5; number++) {
      assertRefused(
          passkeys.start(session, "Thief", Map.of("password", WRONG_PASSWORD, "code", "000000")));
    }
    assertRefused(passkeys.start(session, "Mine", passkeys.typed(app)));
  }

  @Test
  void aStolenSessionOfPasskeysAddsNothingWithoutOneInUse() {
    var account = passkeys.complete();
    var session = account.session();
    var thief = new PasskeyDevice(false);

    // The old way confirms nothing any more. A page that still asks for it shows an old list.
    assertProblem(
        passkeys.add(session, "Thief", thief, passkeys.typed(account.app())), 409, "list-changed");
    // The passkey of the thief itself, that nobody has added.
    var asked = passkeys.askToConfirm(session, null);
    assertRefused(passkeys.start(session, "Thief", Map.of("use", thief.use(valuesIn(asked)))));
    // A new one that was never used confirms nothing.
    var spare = new PasskeyDevice(false);
    var spareId = passkeys.added(session, "Spare", spare, account.first());
    assertRefused(passkeys.remove(session, spareId, passkeys.proof(session, spareId, spare)));
    assertThat(used(session)).containsExactly(true, true, false);
    sessionIn(passkeys.useFirst(session, spareId, spare));
    assertThat(used(sessionIn(passkeys.signIn(spare)))).hasSize(3);
  }

  /** Each question is for one purpose, and a removal for one passkey. */
  @Test
  void aConfirmationIsOnlyForWhatItWasAskedFor() {
    var account = passkeys.complete();
    var spare = new PasskeyDevice(false);
    var spareId = passkeys.added(account.session(), "Spare", spare, account.first());
    var session = sessionIn(passkeys.useFirst(account.session(), spareId, spare));

    var toRemoveFirst = passkeys.proof(session, account.firstId(), account.second());
    assertRefused(passkeys.remove(session, account.secondId(), toRemoveFirst));
    // It is used up now, also for the right one.
    assertEnded(passkeys.remove(session, account.firstId(), toRemoveFirst));
    var toRemove = passkeys.proof(session, spareId, account.second());
    assertEnded(passkeys.start(session, "Other", toRemove));
    // An answer from the page for signing in, and the other way round.
    var asked = passkeys.ask();
    assertEnded(
        passkeys.remove(session, spareId, Map.of("use", account.second().use(asked.question()))));
    var toConfirm = valuesIn(passkeys.askToConfirm(session, spareId));
    assertRefused(passkeys.signIn(asked.browser(), account.second().use(toConfirm)));

    assertThat(used(session)).hasSize(3);
  }

  // Two at least
  // -----------------------------------------------------------------------------------

  /** REPLACE. */
  @Test
  void anOldPasskeyGoesOnlyAfterItsReplacementWasUsed() {
    var account = passkeys.complete();
    var session = account.session();
    var withFirst = sessionIn(passkeys.signIn(account.first()));
    assertProblem(passkeys.askToConfirm(session, account.firstId()), 409, "passkey-needed");

    var spare = new PasskeyDevice(false);
    var spareId = passkeys.added(session, "Spare", spare, account.second());
    assertProblem(passkeys.askToConfirm(session, account.firstId()), 409, "passkey-needed");
    assertProblem(passkeys.askToConfirm(session, null), 409, "passkeys-full");
    session = sessionIn(passkeys.useFirst(session, spareId, spare));
    helper.asAdministrator("TRUNCATE core.history");

    var proof = passkeys.proof(session, account.firstId(), account.second());
    passkeys.remove(session, account.firstId(), proof).then().statusCode(204);

    assertThat(helper.stateOf(withFirst)).isEqualTo("ENDED");
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
    assertRefused(passkeys.signIn(account.first()));
    sessionIn(passkeys.signIn(account.second()));
    assertThat(helper.history()).startsWith("PASSKEY_REMOVED PERSON");
    assertThat(
            helper.asAdministrator(
                "SELECT details ->> 'SESSIONS' FROM core.history WHERE type = 'PASSKEY_REMOVED'"))
        .containsExactly("1");
    assertThat(subjects()).anyMatch(subject -> subject.contains("removed"));
    assertProblem(passkeys.askToConfirm(session, account.firstId()), 404, "not-found");
  }

  /** A replacement that was never used can go again, and the one of this session with it. */
  @Test
  void aReplacementCanBeTakenBack() {
    var account = passkeys.complete();
    var session = account.session();
    var spareId = passkeys.added(session, "Spare", new PasskeyDevice(false), account.first());
    passkeys
        .remove(session, spareId, passkeys.proof(session, spareId, account.first()))
        .then()
        .statusCode(204);
    assertThat(used(session)).containsExactly(true, true);

    var spare = new PasskeyDevice(false);
    var id = passkeys.added(session, "Spare", spare, account.first());
    // Its first use can also be on the page for signing in.
    helper.asAdministrator("TRUNCATE core.history");
    sessionIn(passkeys.signIn(spare));
    var proof = passkeys.proof(session, account.secondId(), account.second());
    passkeys.remove(session, account.secondId(), proof).then().statusCode(204);
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
    assertThat(id).isNotNull();
    assertThat(helper.history()).contains("PASSKEY_FIRST_USED PERSON");
    assertThat(
            helper.asAdministrator(
                "SELECT details ->> 'METHOD' FROM core.history WHERE type = 'SIGNED_IN'"
                    + " ORDER BY happened_at DESC, id DESC LIMIT 1"))
        .containsExactly("PASSKEY");
  }

  /** Before there are two, everything can still be taken back. */
  @Test
  void aHalfFinishedSetUpCanBeTakenBack() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var device = new PasskeyDevice(false);
    var id = passkeys.added(session, "Laptop", device, app);
    var withPasskey = sessionIn(passkeys.useFirst(session, id, device));

    passkeys.remove(withPasskey, id, passkeys.typed(app)).then().statusCode(204);

    assertThat(helper.stateOf(withPasskey)).isEqualTo("ENDED");
    clock.forward(Duration.ofSeconds(30));
    assertThat(used(helper.signedIn(app))).isEmpty();
  }

  // The question and its answer -------------------------------------------------------------------

  /** OTHER_SITE, and no check of the owner. */
  @ParameterizedTest
  @EnumSource(Mistake.class)
  void anAnswerWithAMistakeLetsNobodyIn(Mistake mistake) {
    var account = passkeys.complete();
    account.first().with(mistake);
    assertRefused(passkeys.signIn(account.first()));
    assertThat(helper.history()).endsWith("SIGN_IN_REFUSED VISITOR WRONG_PASSKEY");
    sessionIn(passkeys.signIn(account.first().isRight()));
  }

  @ParameterizedTest
  @EnumSource(
      value = Mistake.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = {"OTHER_SIGNATURE", "OTHER_OWNER"}) // a new passkey has neither
  void aPasskeyWithAMistakeIsNotKept(Mistake mistake) {
    var app = helper.account();
    var session = helper.signedIn(app);
    var device = new PasskeyDevice(false).with(mistake);
    assertRefused(passkeys.add(session, "Laptop", device, passkeys.typed(app)));
    assertThat(used(session)).isEmpty();
  }

  /** REPLAY. */
  @Test
  void anAnswerWorksOnceAndOnlyInTimeAndInItsOwnBrowser() {
    var device = passkeys.complete().first();
    var asked = passkeys.ask();
    var answer = device.use(asked.question());
    sessionIn(passkeys.signIn(asked.browser(), answer));
    assertEnded(passkeys.signIn(asked.browser(), answer));

    var other = passkeys.ask();
    assertRefused(passkeys.signIn(other.browser(), answer));
    var own = passkeys.ask();
    assertRefused(passkeys.signIn(passkeys.ask().browser(), device.use(own.question())));

    var late = passkeys.ask();
    clock.forward(Duration.ofMinutes(5));
    assertEnded(passkeys.signIn(late.browser(), device.use(late.question())));
    var inTime = passkeys.ask();
    clock.forward(Duration.ofMinutes(5).minusSeconds(1));
    sessionIn(passkeys.signIn(inTime.browser(), device.use(inTime.question())));
  }

  /** A wrong answer uses the question up too, so nobody tries again and again with one. */
  @Test
  void aWrongAnswerUsesTheQuestionUp() {
    var device = passkeys.complete().first();
    var asked = passkeys.ask();
    assertRefused(
        passkeys.signIn(
            asked.browser(), device.with(Mistake.OWNER_NOT_CHECKED).use(asked.question())));
    assertEnded(passkeys.signIn(asked.browser(), device.isRight().use(asked.question())));
  }

  /** The passkey stays, and an email says what it may mean. */
  @Test
  void aCounterThatDoesNotGoUpIsRefused() {
    var account = passkeys.complete();
    var device = account.first();
    sessionIn(passkeys.signIn(device));
    worker.sendDue();
    device.setCounter(0);
    assertRefused(passkeys.signIn(device));
    assertThat(helper.history()).endsWith("SIGN_IN_REFUSED VISITOR PASSKEY_COPIED");
    assertThat(subjects()).contains("One of your FilesAcross passkeys may have been copied");
    assertThat(used(account.session())).containsExactly(true, true);
    device.setCounter(2);
    sessionIn(passkeys.signIn(device));
  }

  /** Those of Apple and Google never count, and those of some computers sign with RS256. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void devicesOfOtherKindsWorkToo(boolean rsa) {
    var app = helper.account();
    var session = helper.signedIn(app);
    var first = rsa ? PasskeyDevice.withRsa() : new PasskeyDevice(true).withoutCounter();
    var second = rsa ? PasskeyDevice.withRsa() : new PasskeyDevice(true).withoutCounter();
    for (var device : List.of(first, second)) {
      var id = passkeys.added(session, "Device", device, app);
      session = sessionIn(passkeys.useFirst(session, id, device));
    }
    for (var time = 0; time < 2; time++) {
      session = sessionIn(passkeys.signIn(first));
    }
    passkeys.added(session, "Spare", new PasskeyDevice(false), second);
    assertRefused(passkeys.signIn(first.with(Mistake.OTHER_SIGNATURE)));
  }

  /** Whoever uses it could never sign in with it, so it never ends the old way. */
  @Test
  void aDeviceThatNamesNoOwnerIsNeverOneOfTheTwo() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var silent = new PasskeyDevice(false).withoutOwner();
    var id = passkeys.added(session, "Old key", silent, app);
    var before = wrongTries();

    assertProblem(passkeys.useFirst(session, id, silent), 409, "passkey-unsuitable");

    assertThat(used(session)).containsExactly(false);
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
    assertThat(helper.history()).endsWith("CONFIRMATION_REFUSED PERSON PASSKEY_WITHOUT_OWNER");
    // Nobody guessed anything.
    assertThat(wrongTries()).isEqualTo(before);
  }

  @Test
  void anAnswerWithoutAnOwnerLetsNobodyIn() {
    var device = passkeys.complete().first().withoutOwner();
    assertRefused(passkeys.signIn(device));
    assertThat(helper.history()).endsWith("SIGN_IN_REFUSED VISITOR PASSKEY_WITHOUT_OWNER");
  }

  @Test
  void anAnswerWithoutAnOwnerConfirmsNothing() {
    var account = passkeys.complete();
    var proof = passkeys.proof(account.session(), null, account.first().withoutOwner());
    assertRefused(passkeys.start(account.session(), "Other", proof));
  }

  /** The device didn't change, only the clock of the server. */
  @Test
  void aClockThatWasSetBackRefusesNobody() {
    var app = helper.account();
    var session = helper.signedIn(app);
    var first = new PasskeyDevice(false);
    var second = new PasskeyDevice(false);
    var firstId = passkeys.added(session, "Laptop", first, app);
    var secondId = passkeys.added(session, "Phone", second, app);
    clock.forward(Duration.ofHours(-1));
    session = sessionIn(passkeys.useFirst(session, firstId, first));
    sessionIn(passkeys.useFirst(session, secondId, second));
    clock.forward(Duration.ofHours(-1));
    sessionIn(passkeys.signIn(first));
  }

  @Test
  void theSameAnswerAtTheSameMomentWorksOnce() throws Exception {
    var device = passkeys.complete().first();
    var asked = passkeys.ask();
    var answer = device.use(asked.question());
    var before = helper.asAdministrator(SESSIONS);
    var results =
        helper.whileLocked(
            "SELECT 1 FROM core.passkey_challenge FOR UPDATE",
            () -> passkeys.signIn(asked.browser(), answer).statusCode(),
            () -> passkeys.signIn(asked.browser(), answer).statusCode());
    assertThat(List.of(results.get(0).get(), results.get(1).get()))
        .containsExactlyInAnyOrder(204, 409);
    assertThat(helper.asAdministrator(SESSIONS)).isNotEqualTo(before);
  }

  /** Everything else is right each time, so it is this one part that is refused. */
  @ParameterizedTest
  @ValueSource(strings = {"", "%", "AAAA", "long"})
  void whateverSomebodySendsIsOnlyRefused(String text) {
    var sent = text.equals("long") ? "A".repeat(60_000) : text;
    var device = passkeys.complete().first();
    for (var field : List.of("credential", "clientData", "authenticatorData", "signature")) {
      var asked = passkeys.ask();
      var body = new HashMap<>(device.use(asked.question()));
      body.put(field, sent);
      assertRefused(passkeys.signIn(asked.browser(), body));
    }
    sessionIn(passkeys.signIn(device));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "%", "AAAA", "long"})
  void whateverSomebodySendsAsANewPasskeyIsOnlyRefused(String text) {
    var sent = text.equals("long") ? "A".repeat(60_000) : text;
    var app = helper.account();
    var session = helper.signedIn(app);
    var device = new PasskeyDevice(false);
    for (var field : List.of("clientData", "attestation")) {
      var asked = passkeys.start(session, "Laptop", passkeys.typed(app));
      var body = new HashMap<>(device.make(valuesIn(asked)));
      body.put(field, sent);
      assertRefused(passkeys.keep(session, "Laptop", body));
    }
    passkeys.added(session, "Laptop", device, app);
  }

  // What a visitor can find out -------------------------------------------------------------------

  /** Nothing says whether there is a passkey, or whose it is. */
  @Test
  void theQuestionIsTheSameForEverybody() {
    var none = passkeys.ask(helper.otherAddress());
    passkeys.complete();
    var some = passkeys.ask(helper.otherAddress());
    assertThat(valuesIn(none).keySet()).isEqualTo(valuesIn(some).keySet());
    some.then()
        .body("allowed", equalTo(List.of()))
        .body("address", equalTo("app.localhost"))
        .body("seconds", equalTo(300));
    assertThat(none.jsonPath().getString("challenge"))
        .isNotEqualTo(some.jsonPath().getString("challenge"));
    assertThat(some.getHeader("Set-Cookie"))
        .contains("__Host-passkey=", "HttpOnly", "Secure", "SameSite=Strict", "Max-Age=300");
    // Neither a passkey that is known, nor one that isn't.
    assertThat(passkeys.signIn(new PasskeyDevice(false)).asString())
        .isEqualTo(helper.signIn("nobody@clinic.example", PASSWORD, "123456").asString());
  }

  @Test
  void anAddressHoldsOnlySoManyQuestionsAndTries() {
    var address = helper.otherAddress();
    for (var number = 0; number < 20; number++) {
      passkeys.ask(address).then().statusCode(200);
    }
    assertProblem(passkeys.ask(address), 429, "too-many-tries");
    passkeys.ask(helper.otherAddress()).then().statusCode(200);
    assertProblem(passkeys.ask(address, "invented"), 429, "too-many-tries");
    clock.forward(Duration.ofMinutes(5));
    passkeys.ask(address).then().statusCode(200);
    // The old ones are gone, so nobody fills the table.
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.passkey_challenge"))
        .containsExactly("1");
  }

  /** Whoever presses, cancels and presses again keeps one question, and only the newest counts. */
  @Test
  void aBrowserHoldsOneQuestion() {
    var device = passkeys.complete().first();
    var address = helper.otherAddress();
    var first = PasskeyHelper.askedIn(passkeys.ask(address));
    var newest = first;
    for (var number = 0; number < 30; number++) {
      newest = PasskeyHelper.askedIn(passkeys.ask(address, newest.browser()));
    }
    assertEnded(passkeys.signIn(first.browser(), device.use(first.question())));
    sessionIn(passkeys.signIn(newest.browser(), device.use(newest.question())));
  }

  /** Without a question no answer can be right, so there is nothing to count and to write down. */
  @Test
  void anAnswerThatNobodyAskedForIsNoWrongTry() {
    var device = passkeys.complete().first();
    var address = helper.otherAddress();
    var history = helper.history();
    for (var number = 0; number < 40; number++) {
      assertEnded(passkeys.signInFrom(address, "invented", device.use(invented())));
    }
    assertThat(helper.history()).isEqualTo(history);
    assertThat(wrongTries()).isEqualTo("0");
  }

  @Test
  void wrongAnswersBlockTheirAddressAndNeverTheAccount() {
    var device = passkeys.complete().first();
    var address = helper.otherAddress();
    Response answer = null;
    for (var number = 0; number < 100; number++) {
      var asked = passkeys.ask();
      answer =
          passkeys.signInFrom(
              address, asked.browser(), new PasskeyDevice(false).use(asked.question()));
      if (answer.statusCode() == 429) {
        break;
      }
      assertRefused(answer);
    }
    assertProblem(answer, 429, "too-many-tries");
    sessionIn(passkeys.signIn(device));
  }

  @Test
  void aNewSignInReplacesTheSessionOfTheSameBrowser() {
    var account = passkeys.complete();
    var asked = passkeys.ask();
    var answer = passkeys.signInAfter(account.session(), asked, account.first());
    assertThat(helper.stateOf(sessionIn(answer))).isEqualTo("SIGNED_IN");
    assertThat(helper.stateOf(account.session())).isEqualTo("ENDED");
  }

  /** Also the session of somebody of a practice, whom the Super Admin follows there. */
  @Test
  void aNewSignInEndsTheSessionOfAnybodyInTheSameBrowser() {
    var account = passkeys.complete();
    var other = practices.sessionOf(practices.add().one(), "STAFF", null);
    var asked = passkeys.ask();
    var answer = passkeys.signInAfter(other, asked, account.first());
    assertThat(helper.stateOf(sessionIn(answer))).isEqualTo("SIGNED_IN");
    assertThat(helper.stateOf(other)).isEqualTo("ENDED");
  }

  // Without a password ----------------------------------------------------------------------------

  @Test
  void nothingOfTheOldWayComesBack() {
    var account = passkeys.complete();
    var session = account.session();
    clock.forward(Duration.ofSeconds(30));
    var code = account.app().codeAt(clock.instant());
    assertProblem(helper.newCodes(session, PASSWORD, code), 403, "not-allowed");
    assertProblem(
        postIn(
            session,
            "/api/staff/password",
            Map.of("password", PASSWORD, "code", code, "newPassword", "another invented one")),
        403,
        "not-allowed");
    assertThat(helper.asAdministrator(OLD_WAY)).containsExactly("f 0 0 0");
    assertThat(helper.command().state()).isEqualTo(State.FINISHED);
  }

  // Both devices lost -----------------------------------------------------------------------------

  /** LOST. */
  @Test
  void thePrivateCommandGivesALinkForTwoNewPasskeysAndNothingElse() {
    var account = passkeys.complete();
    worker.sendDue();
    helper.asAdministrator("TRUNCATE core.history");

    var token = helper.reset();

    assertThat(helper.stateOf(account.session())).isEqualTo("ENDED");
    assertRefused(passkeys.signIn(account.first()));
    assertRefused(passkeys.signIn(account.second()));
    assertThat(helper.history()).startsWith("SIGN_IN_RESET SERVER_COMMAND");
    assertThat(
            helper.asAdministrator(
                "SELECT details ->> 'PASSKEYS' FROM core.history WHERE type = 'SIGN_IN_RESET'"))
        .containsExactly("2");
    assertThat(subjects()).anyMatch(subject -> subject.contains("reset"));

    var browser = passkeys.open(token);
    assertProblem(helper.finish(token, PASSWORD, "123456"), 403, "link-refused");
    var first = new PasskeyDevice(false);
    var firstId = idIn(passkeys.addWith(browser, "New laptop", first));
    var firstUse = passkeys.useFirstWith(browser, firstId, first, false);
    firstUse.then().statusCode(200).body("finished", equalTo(false));
    assertThat(firstUse.getCookie(SignInHelper.COOKIE)).isNull();
    assertRefused(passkeys.signIn(first));
    assertThat(helper.command().state()).isEqualTo(State.WAITING);
    // The same device can't be the second one.
    assertProblem(passkeys.useFirstWith(browser, firstId, first, true), 404, "not-found");

    var second = new PasskeyDevice(false);
    var secondId = idIn(passkeys.addWith(browser, "New phone", second));
    assertProblem(
        passkeys.addWith(browser, "Third", new PasskeyDevice(false)), 409, "passkeys-full");
    assertProblem(passkeys.useFirstWith(browser, secondId, second, false), 409, "list-changed");
    var last = passkeys.useFirstWith(browser, secondId, second, true);
    last.then().statusCode(200).body("finished", equalTo(true));
    var session = last.getCookie(SignInHelper.COOKIE);
    assertThat(helper.stateOf(session)).isEqualTo("SIGNED_IN");
    assertThat(helper.command().state()).isEqualTo(State.FINISHED);

    // The link works once.
    assertProblem(
        SignInHelper.post("/api/staff/set-up/open", Map.of("token", token)), 403, "link-refused");
    assertProblem(
        passkeys.addWith(browser, "Third", new PasskeyDevice(false)), 403, "link-refused");
    sessionIn(passkeys.signIn(first));
  }

  /** Nobody who saw the link makes the second passkey after the right person made the first. */
  @Test
  void onlyTheBrowserThatOpenedTheLinkLastGoesOn() {
    passkeys.complete();
    var token = helper.reset();
    var before = passkeys.open(token);
    var device = new PasskeyDevice(false);
    idIn(passkeys.addWith(before, "Laptop", device));

    var browser = passkeys.open(token);

    assertProblem(passkeys.addWith(before, "Phone", new PasskeyDevice(false)), 403, "link-refused");
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.passkey")).containsExactly("0");
    assertThat(helper.history()).endsWith("PASSKEY_REMOVED PERSON");
    idIn(passkeys.addWith(browser, "Laptop", device));
    clock.forward(Duration.ofMinutes(30));
    assertProblem(
        passkeys.addWith(browser, "Phone", new PasskeyDevice(false)), 403, "link-refused");
    assertProblem(
        passkeys.addWith("invented", "Phone", new PasskeyDevice(false)), 403, "link-refused");
  }

  /** Once there were two passkeys, no later link of the command is for a password either. */
  @Test
  void aSecondLinkIsForPasskeysToo() {
    passkeys.complete();
    var first = helper.reset();
    var browser = passkeys.open(first);
    idIn(passkeys.addWith(browser, "Laptop", new PasskeyDevice(false)));
    worker.sendDue();
    helper.asAdministrator("TRUNCATE core.history");
    var second = helper.newLink();
    // What was begun with the first one is gone.
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.passkey")).containsExactly("0");
    assertThat(helper.history()).contains("PASSKEY_REMOVED SERVER_COMMAND");
    assertThat(subjects()).anyMatch(subject -> subject.contains("removed"));
    assertProblem(
        passkeys.addWith(browser, "Phone", new PasskeyDevice(false)), 403, "link-refused");
    passkeys.open(second);
    passkeys.open(helper.reset());
  }

  /** Before there were two in use, the command goes back to a password, without the passkey. */
  @Test
  void aResetBeforeThatStartsWithAPassword() {
    var app = helper.account();
    var session = helper.signedIn(app);
    passkeys.added(session, "Laptop", new PasskeyDevice(false), app);
    helper.finishSetUp(helper.reset());
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.passkey")).containsExactly("0");
  }

  /** The link is as good as 256 random bits, so whoever has it may come from anywhere. */
  @Test
  void aBlockedAddressCanStillUseTheLink() {
    var account = passkeys.complete();
    var token = helper.reset();
    var address = helper.otherAddress();
    Response tried;
    do {
      var asked = passkeys.ask();
      tried = passkeys.signInFrom(address, asked.browser(), account.first().use(asked.question()));
    } while (tried.statusCode() == 403);
    assertProblem(tried, 429, "too-many-tries");
    var before = wrongTries();

    var browser = passkeys.open(token);
    var first = new PasskeyDevice(false);
    var id = idIn(passkeys.addWith(browser, "Laptop", first));
    var asked = valuesIn(passkeys.askForFirstUseWith(browser, id));
    var wrong = first.with(Mistake.OTHER_SIGNATURE).use(asked);
    assertRefused(passkeys.useFirstWith(browser, id, wrong, false, address));
    asked = valuesIn(passkeys.askForFirstUseWith(browser, id));
    passkeys
        .useFirstWith(browser, id, first.isRight().use(asked), false, address)
        .then()
        .statusCode(200);

    assertThat(wrongTries()).isEqualTo(before);
  }

  // What was begun before the old way changed ----------------------------------------------------

  /** Whoever knew the old password may have begun with an own passkey. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aNewPasswordRemovesWhatWasBegun(boolean inTheSessionOfThePasskey) {
    var app = helper.account();
    var session = helper.signedIn(app);
    var thief = new PasskeyDevice(false);
    var withPasskey =
        sessionIn(passkeys.useFirst(session, passkeys.added(session, "Thief", thief, app), thief));
    clock.forward(Duration.ofSeconds(30));
    var own = inTheSessionOfThePasskey ? withPasskey : helper.signedIn(app);
    worker.sendDue();
    clock.forward(Duration.ofSeconds(30));

    postIn(
            own,
            "/api/staff/password",
            Map.of(
                "password",
                PASSWORD,
                "code",
                app.codeAt(clock.instant()),
                "newPassword",
                "another invented one"))
        .then()
        .statusCode(204);

    assertThat(helper.stateOf(own)).isEqualTo("SIGNED_IN");
    if (!inTheSessionOfThePasskey) {
      assertThat(helper.stateOf(withPasskey)).isEqualTo("ENDED");
    }
    assertThat(used(own)).isEmpty();
    assertThat(helper.history()).contains("PASSKEY_REMOVED PERSON");
    assertThat(subjects()).anyMatch(subject -> subject.contains("removed"));
  }

  @Test
  void aRecoveryCodeRemovesWhatWasBegun() {
    var account = helper.accountWithCodes();
    var app = account.app();
    var session = helper.signedIn(app);
    var thief = new PasskeyDevice(false);
    var withPasskey =
        sessionIn(passkeys.useFirst(session, passkeys.added(session, "Thief", thief, app), thief));
    worker.sendDue();

    helper.recover(account.recoveryCodes().getFirst()).then().statusCode(204);

    assertThat(helper.stateOf(withPasskey)).isEqualTo("ENDED");
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.passkey")).containsExactly("0");
    assertThat(helper.history()).contains("PASSKEY_REMOVED PERSON");
    assertThat(subjects()).anyMatch(subject -> subject.contains("removed"));
  }

  // At the same moment ----------------------------------------------------------------------------

  /** Whichever comes first, nobody stays signed in with a passkey that was removed. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aRemovalMeetsASignIn(boolean removalFirst) throws Exception {
    var account = passkeys.complete();
    var spare = new PasskeyDevice(false);
    var spareId = passkeys.added(account.session(), "Spare", spare, account.first());
    var session = sessionIn(passkeys.useFirst(account.session(), spareId, spare));
    var proof = passkeys.proof(session, account.firstId(), account.second());
    var asked = passkeys.ask();
    var answer = account.first().use(asked.question());
    java.util.concurrent.Callable<Response> removal =
        () -> passkeys.remove(session, account.firstId(), proof);
    java.util.concurrent.Callable<Response> signIn = () -> passkeys.signIn(asked.browser(), answer);

    var results =
        removalFirst
            ? helper.whileLocked(LOCK, removal, signIn)
            : helper.whileLocked(LOCK, signIn, removal);

    results.get(removalFirst ? 0 : 1).get().then().statusCode(204);
    var signedIn = results.get(removalFirst ? 1 : 0).get();
    if (removalFirst) {
      assertRefused(signedIn);
    } else {
      assertThat(helper.stateOf(sessionIn(signedIn))).isEqualTo("ENDED");
    }
  }

  /** Two removals at once never leave fewer than two. */
  @Test
  void twoRemovalsAtOnceLeaveTwo() throws Exception {
    var account = passkeys.complete();
    var spare = new PasskeyDevice(false);
    var spareId = passkeys.added(account.session(), "Spare", spare, account.first());
    var one = sessionIn(passkeys.useFirst(account.session(), spareId, spare));
    var other = sessionIn(passkeys.signIn(spare));
    var proofOne = passkeys.proof(one, account.firstId(), spare);
    var proofOther = passkeys.proof(other, account.secondId(), spare);

    var results =
        helper.whileLocked(
            LOCK,
            () -> passkeys.remove(one, account.firstId(), proofOne).statusCode(),
            () -> passkeys.remove(other, account.secondId(), proofOther).statusCode());

    assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactly(204, 409);
    assertThat(used(one)).containsExactly(true, true);
  }

  /** The two first uses of a set-up at once: exactly one of them ends the old way. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void twoFirstUsesAtOnceEndTheOldWayOnce(boolean warned) throws Exception {
    var app = helper.account();
    var one = helper.signedIn(app);
    var first = new PasskeyDevice(false);
    var second = new PasskeyDevice(false);
    var firstId = passkeys.added(one, "Laptop", first, app);
    var secondId = passkeys.added(one, "Phone", second, app);
    clock.forward(Duration.ofSeconds(30));
    var other = helper.signedIn(app);
    var firstAnswer = first.use(valuesIn(passkeys.askForFirstUse(one, firstId)));
    var secondAnswer = second.use(valuesIn(passkeys.askForFirstUse(other, secondId)));

    var results =
        helper.whileLocked(
            LOCK,
            () -> passkeys.useFirst(one, firstId, firstAnswer, false),
            () -> passkeys.useFirst(other, secondId, secondAnswer, warned));

    if (!warned) {
      // This page still said that the old way goes on, so it does until the next press.
      assertProblem(results.get(1).get(), 409, "list-changed");
      assertThat(helper.stateOf(sessionIn(results.get(0).get()))).isEqualTo("SIGNED_IN");
      assertThat(used(other)).containsExactly(true, false);
      assertThat(helper.command().state()).isEqualTo(State.FINISHED);
      sessionIn(passkeys.useFirst(other, secondId, second));
      assertThat(helper.asAdministrator(OLD_WAY)).containsExactly("f 0 0 0");
      return;
    }
    assertThat(helper.stateOf(sessionIn(results.get(0).get()))).isEqualTo("ENDED");
    assertThat(helper.stateOf(sessionIn(results.get(1).get()))).isEqualTo("SIGNED_IN");
    assertThat(helper.history()).filteredOn("PASSKEYS_COMPLETE PERSON"::equals).hasSize(1);
    assertThat(helper.asAdministrator(OLD_WAY)).containsExactly("f 0 0 0");
  }

  /** A sign-in with the password that waited while the old way ended is refused. */
  @Test
  void aPasswordMeetsTheEndOfTheOldWay() throws Exception {
    var app = helper.account();
    var session = helper.signedIn(app);
    var first = new PasskeyDevice(false);
    var second = new PasskeyDevice(false);
    var withFirst =
        sessionIn(passkeys.useFirst(session, passkeys.added(session, "Laptop", first, app), first));
    var secondId = passkeys.added(withFirst, "Phone", second, app);
    var answer = second.use(valuesIn(passkeys.askForFirstUse(withFirst, secondId)));
    clock.forward(Duration.ofSeconds(30));
    var code = app.codeAt(clock.instant());

    var results =
        helper.whileLocked(
            LOCK,
            () -> passkeys.useFirst(withFirst, secondId, answer, true),
            () -> helper.signIn(EMAIL, PASSWORD, code));

    sessionIn(results.get(0).get());
    assertRefused(results.get(1).get());
    assertThat(helper.asAdministrator(SESSIONS)).containsExactly("1");
  }

  /** A reset that comes in the middle of the last step wins, and leaves its link. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aResetMeetsTheLastStep(boolean resetFirst) throws Exception {
    var app = helper.account();
    var session = helper.signedIn(app);
    var first = new PasskeyDevice(false);
    var second = new PasskeyDevice(false);
    var withFirst =
        sessionIn(passkeys.useFirst(session, passkeys.added(session, "Laptop", first, app), first));
    var secondId = passkeys.added(withFirst, "Phone", second, app);
    var answer = second.use(valuesIn(passkeys.askForFirstUse(withFirst, secondId)));
    java.util.concurrent.Callable<Object> reset = helper::reset;
    java.util.concurrent.Callable<Object> last =
        () -> passkeys.useFirst(withFirst, secondId, answer, true).statusCode();

    var results =
        resetFirst ? helper.whileLocked(LOCK, reset, last) : helper.whileLocked(LOCK, last, reset);

    var token = (String) results.get(resetFirst ? 0 : 1).get();
    assertThat(results.get(resetFirst ? 1 : 0).get()).isEqualTo(resetFirst ? 401 : 204);
    assertThat(helper.asAdministrator(SESSIONS)).containsExactly("0");
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.passkey")).containsExactly("0");
    assertThat(helper.command().state()).isEqualTo(State.WAITING);
    if (resetFirst) {
      helper.finishSetUp(token);
    } else {
      passkeys.open(token);
    }
  }

  /** Both need the passkey and the person, and never wait for each other. */
  @Test
  void aFirstUseMeetsARemoval() throws Exception {
    var account = passkeys.complete();
    var spare = new PasskeyDevice(false);
    var spareId = passkeys.added(account.session(), "Spare", spare, account.first());
    var other = sessionIn(passkeys.signIn(account.first()));
    var answer = spare.use(valuesIn(passkeys.askForFirstUse(account.session(), spareId)));
    var proof = passkeys.proof(other, spareId, account.first());

    var results =
        helper.whileLocked(
            "SELECT 1 FROM core.passkey WHERE name = 'Spare' FOR UPDATE",
            () -> passkeys.useFirst(account.session(), spareId, answer, false),
            () -> passkeys.remove(other, spareId, proof));

    var session = sessionIn(results.get(0).get());
    results.get(1).get().then().statusCode(204);
    assertThat(helper.stateOf(session)).isEqualTo("ENDED");
    assertThat(used(other)).containsExactly(true, true);
  }

  /** The one that a question is about can go at this moment. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aRemovalMeetsAQuestion(boolean firstUse) throws Exception {
    var account = passkeys.complete();
    var spareId =
        passkeys.added(account.session(), "Spare", new PasskeyDevice(false), account.first());
    var other = sessionIn(passkeys.signIn(account.first()));
    var proof = passkeys.proof(other, spareId, account.first());

    var results =
        helper.whileLocked(
            LOCK,
            () -> passkeys.remove(other, spareId, proof),
            () ->
                firstUse
                    ? passkeys.askForFirstUse(account.session(), spareId)
                    : passkeys.askToConfirm(account.session(), spareId));

    results.get(0).get().then().statusCode(204);
    assertProblem(results.get(1).get(), 404, "not-found");
  }

  @Test
  void aLinkThatIsOpenedAgainMeetsAQuestion() throws Exception {
    passkeys.complete();
    var token = helper.reset();
    var browser = passkeys.open(token);
    var id = idIn(passkeys.addWith(browser, "Laptop", new PasskeyDevice(false)));

    var results =
        helper.<Object>whileLocked(
            LOCK, () -> passkeys.open(token), () -> passkeys.askForFirstUseWith(browser, id));

    assertThat(results.get(0).get()).isNotNull();
    assertProblem((Response) results.get(1).get(), 403, "link-refused");
  }

  /** The command without --reset asked before the last step was done, and comes after it. */
  @Test
  void aCommandDuringTheLastStepWithALinkChangesNothing() throws Exception {
    passkeys.complete();
    var browser = passkeys.open(helper.reset());
    var first = new PasskeyDevice(false);
    var second = new PasskeyDevice(false);
    var firstId = idIn(passkeys.addWith(browser, "Laptop", first));
    passkeys.useFirstWith(browser, firstId, first, false).then().statusCode(200);
    var secondId = idIn(passkeys.addWith(browser, "Phone", second));
    var answer = second.use(valuesIn(passkeys.askForFirstUseWith(browser, secondId)));
    var address = helper.otherAddress();
    var otherEmail = EmailAddress.of("other@clinic.example").orElseThrow();

    var results =
        helper.<Object>whileLocked(
            LOCK,
            () -> passkeys.useFirstWith(browser, secondId, answer, true, address),
            () -> helper.command().create(new Caller.ServerCommand(), otherEmail));

    var session = ((Response) results.get(0).get()).getCookie(SignInHelper.COOKIE);
    assertThatThrownBy(() -> results.get(1).get()).hasCauseInstanceOf(IllegalStateException.class);
    assertThat(used(session)).containsExactly(true, true);
    assertThat(helper.asAdministrator("SELECT email FROM core.person")).containsExactly(EMAIL);
    assertThat(helper.command().state()).isEqualTo(State.FINISHED);
    sessionIn(passkeys.signIn(first));
  }

  // Others ----------------------------------------------------------------------------------------

  /** OTHERS: nobody of a practice has a passkey, and the tables refuse one. */
  @Test
  void thePeopleOfAPracticeHaveNone() {
    var practice = practices.add().one();
    for (var role : List.of("PRACTICE_ADMIN", "STAFF")) {
      var session = practices.sessionOf(practice, role, null);
      assertProblem(list(session), 403, "not-allowed");
      assertProblem(
          passkeys.start(session, "Laptop", Map.of("password", PASSWORD, "code", "123456")),
          403,
          "not-allowed");
    }
  }

  /** The state before this version, and an older backup: no passkey anywhere. */
  @Test
  void withoutPasskeysEverythingWorksAsBefore() {
    var app = helper.account();
    helper.asAdministrator("DELETE FROM core.passkey");
    var session = helper.signedIn(app);
    list(session).then().statusCode(200).body("complete", equalTo(false));
    assertThat(helper.asAdministrator("SELECT passkeys_only FROM core.person"))
        .containsExactly("f");
    assertRefused(passkeys.signIn(new PasskeyDevice(false)));
  }

  /** Nothing that a device or a person said about itself is kept in the History. */
  @Test
  void theHistoryHoldsNoPersonalDetails() {
    Complete account = passkeys.complete();
    assertThat(helper.asAdministrator("SELECT h::text FROM core.history h").toString())
        .doesNotContain("Laptop", "Phone", "clinic", account.first().credential());
  }
}
