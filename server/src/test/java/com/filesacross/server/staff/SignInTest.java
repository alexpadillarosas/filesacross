package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.COOKIE;
import static com.filesacross.server.testing.SignInHelper.EMAIL;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.WRONG_PASSWORD;
import static com.filesacross.server.testing.SignInHelper.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.history.History;
import com.filesacross.core.signin.Passwords;
import com.filesacross.core.signin.RecoveryCodes;
import com.filesacross.core.signin.RememberedComputers;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignIn;
import com.filesacross.core.signin.SignInResult;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.KnownSecrets;
import com.filesacross.server.testing.PasskeyHelper;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@ServerTest
class SignInTest {

  private static final String UNKNOWN = KnownSecrets.remember("nobody.invented@clinic.example");

  @Inject SignInHelper helper;
  @Inject PasskeyHelper passkeys;
  @Inject TestClock clock;
  @Inject Transactions transactions;
  @Inject SecretBox secretBox;
  @Inject Passwords passwords;
  @Inject Sessions sessions;
  @Inject RecoveryCodes recoveryCodes;
  @Inject RememberedComputers computers;
  @Inject History history;
  @Inject DataSource dataSource;
  @Inject TwoPractices practices;

  private AuthenticatorApp app;

  @BeforeEach
  void oneAccount() {
    helper.startEmpty();
    app = helper.account();
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String code() {
    return app.codeAt(clock.instant());
  }

  private Response goodTry() {
    return helper.signIn(EMAIL, PASSWORD, code());
  }

  private void wrongTries(int count) {
    for (var number = 0; number < count; number++) {
      assertRefused(helper.signIn(EMAIL, WRONG_PASSWORD, code()));
    }
  }

  private static void assertRefused(Response answer) {
    assertThat(answer.statusCode()).isEqualTo(403);
    assertThat(answer.asString())
        .isEqualTo("{\"type\":\"about:blank\",\"status\":403,\"code\":\"sign-in-refused\"}");
    assertThat(answer.getHeaders().hasHeaderWithName("Set-Cookie")).isFalse();
  }

  /** SIGN_IN_OK. */
  @Test
  void theRightEmailPasswordAndCodeStartASession() {
    var answer = helper.signIn(" Robin.INVENTED@Clinic.Example", PASSWORD, code());

    answer.then().statusCode(204);
    var token = KnownSecrets.remember(answer.getCookie(COOKIE));
    assertThat(token).hasSize(43);
    assertThat(answer.getHeader("Set-Cookie").split(";\\s*"))
        .containsExactlyInAnyOrder(
            COOKIE + "=" + token, "Path=/", "Secure", "HttpOnly", "SameSite=Strict");
    helper
        .session(token)
        .then()
        .statusCode(200)
        .body("role", equalTo("SUPER_ADMIN"))
        .body("state", equalTo("SIGNED_IN"));
    assertThat(helper.history()).containsExactly("SIGNED_IN PERSON");
    assertThat(helper.asAdministrator("SELECT s::text FROM core.session s").toString())
        .doesNotContain(token);
    assertThat(helper.asAdministrator("SELECT expires_at - started_at FROM core.session"))
        .containsExactly("08:00:00");
  }

  @Test
  void everySignInHasANewTokenAndEndsTheOneBeforeInTheSameBrowser() {
    var first = helper.signedIn(app);
    clock.forward(Duration.ofSeconds(30));
    var otherBrowser = helper.signedIn(app);
    clock.forward(Duration.ofSeconds(30));

    var again =
        Sites.on(Sites.STAFF_HOST)
            .header("Origin", Sites.STAFF_ORIGIN)
            .header("Cookie", COOKIE + "=" + first)
            .contentType("application/json")
            .body(java.util.Map.of("email", EMAIL, "password", PASSWORD, "code", code()))
            .post("/api/staff/session");

    again.then().statusCode(204);
    assertThat(List.of(first, otherBrowser)).doesNotContain(again.getCookie(COOKIE));
    helper.session(first).then().statusCode(401);
    helper.session(otherBrowser).then().statusCode(200);
  }

  /** UNKNOWN_OR_WRONG. The body is compared as a whole, and the History knows the reason. */
  @Test
  void everyWrongTryGetsTheSameAnswer() {
    var good = code();
    assertRefused(helper.signIn(UNKNOWN, PASSWORD, good));
    assertRefused(helper.signIn(EMAIL, WRONG_PASSWORD, good));
    assertRefused(helper.signIn(EMAIL, PASSWORD, "000000"));
    assertRefused(helper.signIn(EMAIL, PASSWORD, null));
    assertRefused(helper.signIn(EMAIL, PASSWORD, app.codeAt(clock.instant().minusSeconds(90))));
    assertRefused(helper.signIn(null, null, null));
    assertRefused(helper.signIn("a".repeat(500_000), PASSWORD, good));
    helper.asAdministrator("DELETE FROM core.sign_in_try");
    assertRefused(helper.signIn(EMAIL, "a".repeat(500_000), good));

    assertThat(helper.history())
        .containsExactly(
            "SIGN_IN_REFUSED VISITOR UNKNOWN_ACCOUNT",
            "SIGN_IN_REFUSED VISITOR WRONG_PASSWORD",
            "SIGN_IN_REFUSED VISITOR WRONG_CODE",
            "SIGN_IN_REFUSED VISITOR WRONG_CODE",
            "SIGN_IN_REFUSED VISITOR WRONG_CODE",
            "SIGN_IN_REFUSED VISITOR UNKNOWN_ACCOUNT",
            "SIGN_IN_REFUSED VISITOR UNKNOWN_ACCOUNT",
            "SIGN_IN_REFUSED VISITOR WRONG_PASSWORD");
  }

  /** What can never be an address gets the same answer, the same count and the same entries. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "<robin.invented@clinic.example>",
        "robin.invented@clinic.example,kim@clinic.example",
        "robin.invented@straße.example"
      })
  void anAddressThatIsRefusedIsLikeAnUnknownOne(String typed) {
    for (var number = 0; number < 6; number++) {
      assertRefused(helper.signIn(typed, PASSWORD, code()));
    }
    var refused = helper.history();
    helper.asAdministrator("TRUNCATE core.history, core.sign_in_try");
    for (var number = 0; number < 6; number++) {
      assertRefused(helper.signIn(UNKNOWN, PASSWORD, code()));
    }
    assertThat(refused).isEqualTo(helper.history());
    // Wide letters are the same ones.
    helper
        .signIn("\uff32obin.invented\uff20clinic.example", PASSWORD, code())
        .then()
        .statusCode(204);
  }

  @Test
  void anAccountBeforeItsSetUpIsLikeNone() {
    helper.reset();
    assertRefused(helper.signIn(EMAIL, PASSWORD, code()));
    assertThat(helper.history()).last().isEqualTo("SIGN_IN_REFUSED VISITOR UNKNOWN_ACCOUNT");
  }

  /** CODE_TWICE. */
  @Test
  void aCodeWorksOnce() {
    var code = code();
    helper.signIn(EMAIL, PASSWORD, code).then().statusCode(204);

    assertRefused(helper.signIn(EMAIL, PASSWORD, code));
    // Nor the one before it, which would otherwise still be accepted.
    assertRefused(helper.signIn(EMAIL, PASSWORD, app.codeAt(clock.instant().minusSeconds(30))));

    assertThat(helper.history())
        .containsExactly(
            "SIGNED_IN PERSON",
            "SIGN_IN_REFUSED VISITOR USED_CODE",
            "SIGN_IN_REFUSED VISITOR USED_CODE");
  }

  @Test
  void theSameCodeAtTheSameMomentWorksOnce() throws Exception {
    var code = code();
    var answers = atTheSameTime(4, () -> helper.signIn(EMAIL, PASSWORD, code).statusCode());

    assertThat(answers).containsExactlyInAnyOrder(204, 403, 403, 403);
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.session")).containsExactly("1");
  }

  /** LOCKED. */
  @Test
  void afterFiveWrongTriesInARowEvenTheRightOneIsRefused() {
    wrongTries(3);
    assertRefused(helper.signIn(EMAIL, PASSWORD, "000000"));
    assertRefused(helper.signIn(EMAIL, PASSWORD, null));

    assertRefused(goodTry());
    clock.forward(Duration.ofMinutes(14).plusSeconds(59));
    assertRefused(goodTry());

    assertThat(helper.history()).filteredOn(entry -> entry.startsWith("SIGN_IN_LOCKED")).hasSize(1);
    assertThat(helper.history()).endsWith("SIGN_IN_REFUSED VISITOR LOCKED");
    assertThat(
            helper.asAdministrator(
                "SELECT details::text FROM core.history WHERE type = 'SIGN_IN_LOCKED'"))
        .containsExactly("{\"MINUTES\": 15, \"WRONG_TRIES\": 5}");
  }

  /** LOCK_ENDS. */
  @Test
  void fifteenMinutesLaterTheCountStartsAtZero() {
    wrongTries(5);
    clock.forward(Duration.ofMinutes(15));
    goodTry().then().statusCode(204);

    clock.forward(Duration.ofSeconds(30));
    wrongTries(4);
    goodTry().then().statusCode(204);
  }

  @Test
  void afterALockAWrongTryIsTheFirstAgain() {
    wrongTries(5);
    clock.forward(Duration.ofMinutes(15));
    wrongTries(4);
    goodTry().then().statusCode(204);
  }

  /** "In a row" has no time limit for one account. */
  @Test
  void slowWrongTriesCountToo() {
    for (var number = 0; number < 5; number++) {
      wrongTries(1);
      clock.forward(Duration.ofHours(3));
    }
    clock.forward(Duration.ofHours(-3));
    assertRefused(goodTry());
  }

  @Test
  void triesAtTheSameMomentAreCountedOneByOne() throws Exception {
    var code = code();
    atTheSameTime(8, () -> helper.signIn(EMAIL, WRONG_PASSWORD, code).statusCode());

    assertRefused(goodTry());
    assertThat(helper.history()).filteredOn(entry -> entry.startsWith("SIGN_IN_LOCKED")).hasSize(1);
  }

  @Test
  void anUnknownEmailLocksInTheSameWay() {
    for (var number = 0; number < 6; number++) {
      assertRefused(helper.signIn(UNKNOWN, PASSWORD, code()));
    }
    assertThat(helper.history())
        .contains("SIGN_IN_LOCKED VISITOR")
        .endsWith("SIGN_IN_REFUSED VISITOR LOCKED");
    goodTry().then().statusCode(204);
  }

  /** AD-11: both numbers come from the registry, and are read each time. */
  @Test
  void theNumbersComeFromTheSettings() {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('sign-in.wrong-tries', 3), ('sign-in.lock', 5),"
            + " ('session.length', 1)");
    wrongTries(3);
    assertRefused(goodTry());
    clock.forward(Duration.ofMinutes(5));
    var token = helper.signedIn(app);

    clock.forward(Duration.ofMinutes(59));
    helper.session(token).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    helper.session(token).then().statusCode(401);
  }

  /** LIVE: a new number counts at once, also for tries in a row that began before. */
  @Test
  void aNewNumberOfTriesCountsInTheMiddleOfARow() {
    wrongTries(3);
    helper.asAdministrator("INSERT INTO core.setting VALUES ('sign-in.wrong-tries', 4)");
    wrongTries(1);
    assertRefused(goodTry());
    assertThat(helper.history()).filteredOn(entry -> entry.startsWith("SIGN_IN_LOCKED")).hasSize(1);
  }

  /** FIXED_AT_START: a session and a lock keep the length that they began with. */
  @Test
  void aNewLengthCountsOnlyForWhatStartsLater() {
    var before = helper.signedIn(app);
    wrongTries(5);
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('session.length', 1), ('sign-in.lock', 5)");
    clock.forward(Duration.ofMinutes(14));
    assertRefused(goodTry());
    clock.forward(Duration.ofMinutes(1));
    var after = helper.signedIn(app);

    clock.forward(Duration.ofHours(1));
    helper.session(after).then().statusCode(401);
    helper.session(before).then().statusCode(200);
  }

  /** Q-18: whatever is stored, the lock stays. */
  @Test
  void aStoredValueOutOfItsRangeIsNotUsed() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('sign-in.wrong-tries', 1000000)");
    wrongTries(5);
    assertRefused(goodTry());
  }

  @Test
  void oneAddressCannotTryManyAccounts() {
    var address = helper.otherAddress();
    for (var number = 0; number < 20; number++) {
      assertRefused(
          helper.signInFrom(address, "invented" + number + "@clinic.example", PASSWORD, "1"));
    }

    var blocked = helper.signInFrom(address, EMAIL, PASSWORD, code());
    blocked.then().statusCode(429).body("code", equalTo("too-many-tries"));
    goodTry().then().statusCode(204);

    // The block is in the History once, and not each try that it stopped.
    var before = helper.history();
    assertThat(before).filteredOn("ADDRESS_BLOCKED VISITOR"::equals).hasSize(1);
    for (var number = 0; number < 3; number++) {
      helper.signInFrom(address, EMAIL, WRONG_PASSWORD, "1").then().statusCode(429);
    }
    assertThat(helper.history()).isEqualTo(before);

    clock.forward(Duration.ofMinutes(15));
    helper.signInFrom(address, EMAIL, PASSWORD, code()).then().statusCode(204);
  }

  @Test
  void theTriesOfAnAddressAreForgottenAfterTheSameTime() {
    var address = helper.otherAddress();
    for (var round = 0; round < 2; round++) {
      for (var number = 0; number < 19; number++) {
        assertRefused(helper.signInFrom(address, "x" + number + "@clinic.example", "x", "1"));
      }
      clock.forward(Duration.ofMinutes(15));
    }
    helper.signInFrom(address, EMAIL, PASSWORD, code()).then().statusCode(204);
  }

  @Test
  void anAddressIsBlockedAlsoWhenItsTriesComeAtTheSameMoment() throws Exception {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('sign-in.wrong-tries-per-address', 10)");
    var address = helper.otherAddress();
    var number = new AtomicInteger();
    var answers = new ArrayList<Integer>();
    // Fewer at once than one address may have, and the limit is reached inside a round.
    for (var round = 0; round < 4; round++) {
      answers.addAll(
          atTheSameTime(
              4,
              () ->
                  helper
                      .signInFrom(
                          address, "y" + number.incrementAndGet() + "@clinic.example", "x", "1")
                      .statusCode()));
    }

    assertThat(Collections.frequency(answers, 403)).isEqualTo(10);
    assertThat(Collections.frequency(answers, 429)).isEqualTo(6);
  }

  /** The others of that address hear at once that they must come back, and do no work. */
  @Test
  void oneAddressHasAtMostFiveTriesRunningAtOnce() throws Exception {
    var opened = new AtomicInteger();
    var five = new CountDownLatch(5);
    var goOn = new CountDownLatch(1);
    var slow =
        signInWith((closed, owner) -> {
          opened.incrementAndGet();
          five.countDown();
          await(goOn);
          return secretBox.open(closed, owner);
        });
    // One IPv6 network is one visitor, as for the counts.
    var host = new AtomicInteger();
    Callable<SignInResult> fromOneNetwork =
        () -> slow.signIn(attempt(UNKNOWN, "2001:db8:1:2::" + host.incrementAndGet()));
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      var running = Stream.generate(() -> callers.submit(fromOneNetwork)).limit(5).toList();
      five.await();
      assertThatThrownBy(fromOneNetwork::call).isInstanceOf(TemporarilyUnavailableException.class);
      assertThat(opened).hasValue(5);

      var other = callers.submit(() -> slow.signIn(attempt(EMAIL, helper.otherAddress())));
      goOn.countDown();
      assertThat(other.get()).isInstanceOf(SignInResult.SignedIn.class);
      for (var one : running) {
        assertThat(one.get()).isInstanceOf(SignInResult.Refused.class);
      }
    }
    assertThat(fromOneNetwork.call()).isInstanceOf(SignInResult.Refused.class);
  }

  /** Making new recovery codes and changing the password check one too, so all share the five. */
  @Test
  void theFiveTriesOfAnAddressAreSharedWithNewCodesAndPasswords() throws Exception {
    var person = UUID.fromString(helper.asAdministrator("SELECT id FROM core.person").getFirst());
    var five = new CountDownLatch(5);
    var goOn = new CountDownLatch(1);
    var slow =
        signInWith((closed, owner) -> {
          five.countDown();
          await(goOn);
          return secretBox.open(closed, owner);
        });
    var address = helper.otherAddress();
    var typed =
        new SignIn.Confirmation(
            PracticeScope.PLATFORM, person, WRONG_PASSWORD, "1", InetAddress.getByName(address));
    var attempt = attempt(UNKNOWN, address);
    var own = SignedIn.with(person, helper.signedIn(app));
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      var running = new ArrayList<Future<?>>();
      for (var number = 0; number < 2; number++) {
        running.add(callers.submit(() -> slow.makeRecoveryCodes(typed)));
      }
      running.add(callers.submit(() -> slow.changePassword(typed, own, PASSWORD + " 2")));
      for (var number = 0; number < 2; number++) {
        running.add(callers.submit(() -> slow.signIn(attempt)));
      }
      five.await();
      assertThatThrownBy(() -> slow.makeRecoveryCodes(typed))
          .isInstanceOf(TemporarilyUnavailableException.class);
      assertThatThrownBy(() -> slow.signIn(attempt))
          .isInstanceOf(TemporarilyUnavailableException.class);
      assertThatThrownBy(() -> slow.changePassword(typed, own, PASSWORD + " 2"))
          .isInstanceOf(TemporarilyUnavailableException.class);
      goOn.countDown();
      for (var one : running) {
        assertThat(one.get()).isInstanceOf(SignInResult.Refused.class);
      }
    }
    assertThat(slow.makeRecoveryCodes(typed)).isInstanceOf(SignInResult.Refused.class);
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  void oldCountsAreDeleted() {
    wrongTries(1);
    clock.forward(Duration.ofDays(31));
    assertRefused(helper.signIn(UNKNOWN, PASSWORD, "1"));
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.sign_in_try"))
        .containsExactly("2");
  }

  /** SIGNED_OUT. */
  @Test
  void signingOutEndsTheSessionOnTheServer() {
    var token = helper.signedIn(app);

    var answer = helper.signOut(token);

    answer.then().statusCode(204);
    assertThat(answer.getHeader("Set-Cookie")).contains(COOKIE + "=;", "Max-Age=0", "Secure");
    helper
        .session(token)
        .then()
        .statusCode(401)
        .contentType("application/problem+json")
        .body("code", equalTo("not-signed-in"));
    helper.signOut(token).then().statusCode(401);
    assertThat(helper.history()).containsExactly("SIGNED_IN PERSON", "SIGNED_OUT PERSON");
  }

  @Test
  void twoSignOutsAtTheSameMomentAreRecordedOnce() throws Exception {
    var token = helper.signedIn(app);
    Callable<Integer> signOut = () -> helper.signOut(token).statusCode();
    // Both have found the session before the first one ends it.
    var answers = helper.whileLocked("SELECT 1 FROM core.session FOR UPDATE", signOut, signOut);
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(204);
    }
    assertThat(helper.history()).containsExactly("SIGNED_IN PERSON", "SIGNED_OUT PERSON");
  }

  /** SESSION_OLD. */
  @Test
  void aSessionEndsAfterEightHours() {
    var token = helper.signedIn(app);
    clock.forward(Duration.ofHours(8).minusSeconds(1));
    helper.session(token).then().statusCode(200);

    clock.forward(Duration.ofSeconds(1));

    helper.session(token).then().statusCode(401);
    // The next sign-in removes what is left of it.
    helper.signedIn(app);
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.session")).containsExactly("1");
  }

  /** Nobody signed out, although the next sign-in in the same browser replaces it. */
  @Test
  void aSessionWhoseTimeIsOverIsNeverRecordedAsSignedOut() {
    var token = helper.signedIn(app);
    clock.forward(Duration.ofHours(8));

    helper
        .signInWith(
            helper.otherAddress(),
            COOKIE + "=" + token,
            Map.of("email", EMAIL, "password", PASSWORD, "code", code()))
        .then()
        .statusCode(204);

    assertThat(helper.history())
        .containsExactly("SIGNED_IN PERSON", "SESSION_ENDED PERSON", "SIGNED_IN PERSON");
  }

  @Test
  void anInventedOrVeryLongCookieIsNoSession() {
    for (var token : List.of("", "invented", "a".repeat(5000))) {
      helper.session(token).then().statusCode(401);
    }
  }

  @Test
  void theHistoryHoldsNoPersonalDetails() {
    var code = code();
    assertRefused(helper.signIn(UNKNOWN, WRONG_PASSWORD, code));
    wrongTries(5);
    clock.forward(Duration.ofMinutes(15));
    var token = helper.signedIn(app);
    helper.signOut(token);

    var entries = String.join("\n", helper.asAdministrator("SELECT h::text FROM core.history h"));
    assertThat(entries)
        .contains("SIGNED_OUT", "SIGN_IN_LOCKED")
        .doesNotContain(EMAIL, UNKNOWN, "clinic", token, WRONG_PASSWORD, "\"" + code, "198.18");
  }

  @Test
  void aBodyThatIsNoJsonIsRefusedWithoutRepeatingIt() {
    for (var body : List.of("{\"password\": \"" + PASSWORD, "[\"" + PASSWORD + "\"]")) {
      var answer = post("/api/staff/session", body);
      answer.then().statusCode(400).contentType("application/problem+json");
      assertThat(answer.asString()).doesNotContain(PASSWORD);
    }
    post("/api/staff/session", "").then().statusCode(400);
    post("/api/staff/session", "null").then().statusCode(400);
  }

  /** The key can't be reached: nobody can sign in, and nobody is counted as wrong. */
  @Test
  void withoutTheEncryptionServiceNothingIsCounted() throws Exception {
    var broken =
        signInWith((closed, owner) -> {
          throw new TemporarilyUnavailableException("invented");
        });
    for (var email : List.of(EMAIL, UNKNOWN)) {
      assertThatThrownBy(() -> broken.signIn(attempt(email)))
          .isInstanceOf(TemporarilyUnavailableException.class);
    }
    assertThat(helper.history()).isEmpty();
    assertThat(helper.asAdministrator("SELECT 1 FROM core.sign_in_try")).isEmpty();
  }

  /** The command resets the account after its password was read, and before the session starts. */
  @Test
  void aResetInTheMiddleOfASignInWins() throws Exception {
    var disturbed =
        signInWith((closed, owner) -> {
          helper.reset();
          return secretBox.open(closed, owner);
        });

    assertThat(disturbed.signIn(attempt(EMAIL))).isInstanceOf(SignInResult.Refused.class);
    assertThat(helper.asAdministrator("SELECT 1 FROM core.session")).isEmpty();
  }

  private SignIn.Attempt attempt(String email) throws Exception {
    return attempt(email, helper.otherAddress());
  }

  private SignIn.Attempt attempt(String email, String address) throws Exception {
    return attempt(email, PASSWORD, code(), address);
  }

  private static SignIn.Attempt attempt(String email, String password, String code, String address)
      throws Exception {
    return new SignIn.Attempt(
        email, password, code, null, false, InetAddress.getByName(address), null, null);
  }

  private interface Opening {
    byte[] open(byte[] closed, UUID owner);
  }

  private SignIn signInWith(Opening opening) {
    return signInWith(opening, passwords);
  }

  private SignIn signInWith(Opening opening, Passwords checking) {
    var box =
        new SecretBox() {
          @Override
          public byte[] close(byte[] secret, UUID owner) {
            return secretBox.close(secret, owner);
          }

          @Override
          public byte[] open(byte[] closed, UUID owner) {
            return opening.open(closed, owner);
          }
        };
    return new SignIn(
        transactions, box, checking, sessions, recoveryCodes, computers, history, clock);
  }

  /** The first acceptance criterion: the times of a known and an unknown email don't differ. */
  @Test
  void theTimeDoesNotRevealWhetherAnAccountExists() throws Exception {
    var signIn = signInWith(secretBox::open);
    var known = new ArrayList<Long>();
    var unknown = new ArrayList<Long>();
    for (var number = -10; number < 200; number++) {
      // In turns, so that whatever else this computer does hits both alike.
      var knownFirst = number % 2 == 0;
      var first = time(signIn, knownFirst ? EMAIL : UNKNOWN);
      var second = time(signIn, knownFirst ? UNKNOWN : EMAIL);
      if (number >= 0) { // the first ones only warm up
        known.add(knownFirst ? first : second);
        unknown.add(knownFirst ? second : first);
      }
    }

    var difference = Math.abs(quarter(known, 2) - quarter(unknown, 2));
    var spread =
        Math.max(quarter(known, 3) - quarter(known, 1), quarter(unknown, 3) - quarter(unknown, 1));
    assertThat(difference)
        .as("difference of the middle times, compared with the normal spread, in nanoseconds")
        .isLessThan(spread);
    assertThat(helper.history()).noneMatch(entry -> entry.contains("LOCKED"));
  }

  /** The same work is what makes the times alike, also for an account that is locked. */
  @Test
  void everyTryDoesTheSameWork() throws Exception {
    var opened = new AtomicInteger();
    var checked = new AtomicInteger();
    var counting =
        signInWith(
            (closed, owner) -> {
              opened.incrementAndGet();
              return secretBox.open(closed, owner);
            },
            new Passwords() {
              @Override
              public boolean matches(String password, String stored) {
                checked.incrementAndGet();
                return super.matches(password, stored);
              }
            });
    var tries = 0;
    for (var locked : List.of(false, true)) {
      if (locked) {
        wrongTries(5);
        for (var number = 0; number < 5; number++) {
          helper.signIn(UNKNOWN, PASSWORD, "1");
        }
      }
      for (var email : List.of(EMAIL, UNKNOWN)) {
        for (var password : List.of(WRONG_PASSWORD, "a".repeat(500_000))) {
          var result = counting.signIn(attempt(email, password, "123456", helper.otherAddress()));
          assertThat(result).isInstanceOf(SignInResult.Refused.class);
          tries++;
          assertThat(opened).as("%s, locked: %s", email, locked).hasValue(tries);
          assertThat(checked).as("%s, locked: %s", email, locked).hasValue(tries);
        }
      }
    }
    assertThat(helper.history()).endsWith("SIGN_IN_REFUSED VISITOR LOCKED");

    helper.asAdministrator("DELETE FROM core.sign_in_try");
    var computer = helper.rememberComputer(app);
    var address = InetAddress.getByName(helper.otherAddress());
    for (var recoveryCode : new String[] {null, "invented", null}) {
      // The last one is right, and needs no code.
      var password = tries % 2 == 0 && recoveryCode == null ? PASSWORD : WRONG_PASSWORD;
      counting.signIn(
          new SignIn.Attempt(EMAIL, password, null, recoveryCode, false, address, null, computer));
      tries++;
      assertThat(opened).hasValue(tries);
      assertThat(checked).hasValue(tries);
    }
  }

  /** For each way to sign in, whatever was wrong. Nothing may be used up. */
  @Test
  void everyRefusedTryRunsTheSameStatements() throws Exception {
    var codes = freshAccount().recoveryCodes();
    var computer = helper.rememberComputer(app);
    clock.forward(Duration.ofSeconds(30));
    var statements = new AtomicInteger();
    var counting = signInCounting(statements);
    counting.signIn(attempt(UNKNOWN)); // makes what later ones only read
    var usedCode = app.codeAt(clock.instant().minusSeconds(30));
    var wrongComputer = UUID.randomUUID() + ".invented";
    for (var locked : List.of(false, true)) {
      // Email address, password, code, recovery code and token of the computer.
      var ways =
          Map.of(
              "code",
              List.of(
                  tried(UNKNOWN, PASSWORD, "000000", null, null),
                  tried(EMAIL, WRONG_PASSWORD, "000000", null, null),
                  tried(EMAIL, WRONG_PASSWORD, code(), null, null),
                  tried(EMAIL, PASSWORD, "000000", null, null),
                  tried(EMAIL, PASSWORD, usedCode, null, null)),
              "recovery code",
              List.of(
                  tried(UNKNOWN, PASSWORD, null, codes.getFirst(), null),
                  tried(EMAIL, WRONG_PASSWORD, null, "invented", null),
                  tried(EMAIL, WRONG_PASSWORD, null, codes.getFirst(), null),
                  tried(EMAIL, PASSWORD, null, "invented", null)),
              "computer",
              List.of(
                  tried(UNKNOWN, PASSWORD, null, null, wrongComputer),
                  tried(UNKNOWN, PASSWORD, null, null, null),
                  tried(EMAIL, WRONG_PASSWORD, null, null, wrongComputer),
                  tried(EMAIL, WRONG_PASSWORD, null, null, computer),
                  tried(EMAIL, PASSWORD, null, null, wrongComputer),
                  tried(EMAIL, PASSWORD, null, null, null)));
      for (var way : ways.entrySet()) {
        var counts = new ArrayList<Integer>();
        for (var attempt : way.getValue()) {
          helper.asAdministrator("DELETE FROM core.sign_in_try");
          if (locked) {
            for (var number = 0; number < 5; number++) {
              helper.signIn(attempt.email(), WRONG_PASSWORD, "000000");
            }
          }
          statements.set(0);
          assertThat(counting.signIn(attempt)).isInstanceOf(SignInResult.Refused.class);
          counts.add(statements.get());
        }
        assertThat(Set.copyOf(counts))
            .as("%s, locked: %s: %s", way.getKey(), locked, counts)
            .hasSize(1);
      }
    }
    helper.asAdministrator("DELETE FROM core.sign_in_try");
    helper.signInOn(computer, EMAIL, PASSWORD).then().statusCode(204);
    goodTry().then().statusCode(204);
    helper.recover(codes.getFirst()).then().statusCode(204);
  }

  /** The address of somebody whom only passkeys let in is one that nobody has. */
  @Test
  void aPasswordForSomebodyWithPasskeysRunsTheSameStatementsAsForNobody() throws Exception {
    helper.startEmpty();
    passkeys.complete();
    var statements = new AtomicInteger();
    var counting = signInCounting(statements);
    counting.signIn(attempt(UNKNOWN)); // makes what later ones only read
    for (var recoveryCode : new String[] {null, "invented"}) {
      var counts = new ArrayList<Integer>();
      for (var email : List.of(UNKNOWN, EMAIL)) {
        helper.asAdministrator("DELETE FROM core.sign_in_try");
        statements.set(0);
        var code = recoveryCode == null ? "000000" : null;
        assertThat(counting.signIn(tried(email, PASSWORD, code, recoveryCode, null)))
            .isInstanceOf(SignInResult.Refused.class);
        counts.add(statements.get());
      }
      assertThat(Set.copyOf(counts)).as("%s", counts).hasSize(1);
    }
  }

  private SignIn signInCounting(AtomicInteger statements) {
    var counted = new Transactions(countingIn(statements));
    return new SignIn(
        counted,
        secretBox,
        passwords,
        sessions,
        recoveryCodes,
        new RememberedComputers(counted, sessions, history, clock),
        history,
        clock);
  }

  /** Whichever practice the computer and the typed address belong to, it is forgotten alike. */
  @Test
  void theComputerOfSomebodyElseIsTheSameWorkInEveryPractice() throws Exception {
    var both = practices.add();
    var staff = practices.person(both.one(), "STAFF");
    var colleague = practices.person(both.one(), "PRACTICE_ADMIN");
    var elsewhere = practices.person(both.other(), "STAFF");
    var superAdmin =
        UUID.fromString(
            helper
                .asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'")
                .getFirst());
    for (var person : List.of(staff, colleague, elsewhere)) {
      helper.accountWithCodes(person.link());
    }
    var statements = new AtomicInteger();
    var counting = signInCounting(statements);
    counting.signIn(attempt(UNKNOWN)); // makes what later ones only read
    var counts = new ArrayList<Integer>();
    for (var tried :
        List.of(
            Map.entry(staff.id(), colleague.email()),
            Map.entry(staff.id(), elsewhere.email()),
            Map.entry(staff.id(), EMAIL),
            Map.entry(staff.id(), UNKNOWN),
            Map.entry(superAdmin, staff.email()),
            Map.entry(superAdmin, UNKNOWN))) {
      helper.asAdministrator("DELETE FROM core.sign_in_try");
      var computer = computerOf(tried.getKey());
      statements.set(0);
      assertThat(counting.signIn(tried(tried.getValue(), WRONG_PASSWORD, null, null, computer)))
          .isInstanceOf(SignInResult.Refused.class);
      counts.add(statements.get());
      assertThat(helper.isRemembered(computer)).isFalse();
    }
    assertThat(Set.copyOf(counts)).as("%s", counts).hasSize(1);
  }

  /** The token of a computer that is remembered for this person. */
  private String computerOf(UUID person) {
    var id = UUID.randomUUID();
    var token = KnownSecrets.remember(id + ".invented" + UUID.randomUUID());
    helper.asAdministrator(
        """
        INSERT INTO core.remembered_computer (id, person_id, token_hash, made_at, ends_at, practice_id)
        SELECT '%s', id, sha256('%s'), '%s', '%s', practice_id FROM core.person WHERE id = '%s'\
        """
            .formatted(
                id, token, clock.instant(), clock.instant().plus(Duration.ofDays(1)), person));
    assertThat(helper.isRemembered(token)).isTrue();
    return token;
  }

  private SignIn.Attempt tried(
      String email, String password, String code, String recoveryCode, String computer)
      throws Exception {
    var address = InetAddress.getByName(helper.otherAddress());
    return new SignIn.Attempt(email, password, code, recoveryCode, false, address, null, computer);
  }

  /** The same database, with a count of the statements that are prepared. */
  private DataSource countingIn(AtomicInteger statements) {
    return counting(
        DataSource.class,
        dataSource,
        (method, result) -> {
          if (method.equals("getConnection")) {
            return counting(
                Connection.class,
                (Connection) result,
                (asked, answer) -> {
                  if (asked.equals("prepareStatement")) {
                    statements.incrementAndGet();
                  }
                  return answer;
                });
          }
          return result;
        });
  }

  private static <T> T counting(
      Class<T> type, T real, BiFunction<String, Object, Object> afterEach) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> {
              try {
                return afterEach.apply(method.getName(), method.invoke(real, arguments));
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
            }));
  }

  /** A recovery code stops the app after its code was checked, and before the session starts. */
  @Test
  void aCodeOfTheOldAppStopsWithIt() throws Exception {
    var account = freshAccount();
    var disturbed =
        signInWith((closed, owner) -> {
          var opened = secretBox.open(closed, owner);
          var session = SignInHelper.sessionIn(helper.recover(account.recoveryCodes().getFirst()));
          var newApp = helper.openNewApp(session);
          // Its code belongs to an earlier step, so that only the change of the app counts.
          helper
              .finishNewApp(session, newApp.codeAt(clock.instant().minusSeconds(30)))
              .then()
              .statusCode(204);
          return opened;
        });

    assertThat(disturbed.signIn(attempt(EMAIL))).isInstanceOf(SignInResult.Refused.class);
  }

  /** The command resets the account while its owner asks for new recovery codes. */
  @Test
  void aResetInTheMiddleOfNewRecoveryCodesWins() throws Exception {
    var person = UUID.fromString(helper.asAdministrator("SELECT id FROM core.person").getFirst());
    var typed =
        new SignIn.Confirmation(
            PracticeScope.PLATFORM,
            person,
            PASSWORD,
            code(),
            InetAddress.getByName(helper.otherAddress()));
    var disturbed =
        signInWith((closed, owner) -> {
          helper.reset();
          return secretBox.open(closed, owner);
        });

    assertThat(disturbed.makeRecoveryCodes(typed)).isInstanceOf(SignInResult.Refused.class);
    // Now there is no finished account at all.
    assertThat(disturbed.makeRecoveryCodes(typed)).isInstanceOf(SignInResult.Refused.class);
    assertThat(helper.asAdministrator("SELECT 1 FROM core.recovery_code")).isEmpty();
  }

  private SignInHelper.Account freshAccount() {
    helper.startEmpty();
    var account = helper.accountWithCodes();
    app = account.app();
    return account;
  }

  private long time(SignIn signIn, String email) throws Exception {
    // Neither may be locked, or only two locked ones would be compared.
    transactions.run(
        PracticeScope.NONE,
        connection -> {
          try (var change = connection.prepareStatement("DELETE FROM core.sign_in_try")) {
            return change.executeUpdate();
          }
        });
    var attempt = attempt(email, WRONG_PASSWORD, "123456", helper.otherAddress());
    var started = System.nanoTime();
    var result = signIn.signIn(attempt);
    var time = System.nanoTime() - started;
    assertThat(result).isInstanceOf(SignInResult.Refused.class);
    return time;
  }

  private static long quarter(List<Long> times, int number) {
    return times.stream().sorted().toList().get(times.size() * number / 4);
  }

  private static <T> List<T> atTheSameTime(int count, Callable<T> work) throws Exception {
    var start = new CountDownLatch(1);
    try (var callers = Executors.newFixedThreadPool(count)) {
      var running =
          Collections.nCopies(count, work).stream()
              .map(one ->
                  callers.submit(() -> {
                    start.await();
                    return one.call();
                  }))
              .toList();
      start.countDown();
      var results = new ArrayList<T>();
      for (var one : running) {
        results.add(one.get());
      }
      return results;
    }
  }
}
