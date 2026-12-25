package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.EMAIL;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.History;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.core.signin.Passkeys;
import com.filesacross.core.signin.Passwords;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SetUp;
import com.filesacross.core.signin.SuperAdminAccount.NewLink;
import com.filesacross.core.signin.SuperAdminAccount.State;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.KnownSecrets;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The private command and the set-up screen behind its link. */
@ServerTest
class SetUpTest {

  private static final EmailAddress OTHER =
      EmailAddress.of(KnownSecrets.remember("other.invented@clinic.example")).orElseThrow();
  private static final String LOCK_LINK = "SELECT 1 FROM core.set_up_link FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject Transactions transactions;
  @Inject SecretBox secretBox;
  @Inject Passwords passwords;
  @Inject Sessions sessions;
  @Inject Passkeys passkeys;
  @Inject History history;
  @Inject SetUp setUp;

  @BeforeEach
  void startEmpty() {
    helper.startEmpty();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** SETUP_OK. */
  @Test
  void aLinkAGoodPasswordAndTheRightCodeFinishTheAccountOnce() {
    var token = helper.newLink();
    post("/api/staff/set-up/open", Map.of("token", token))
        .then()
        .statusCode(200)
        .body("email", equalTo(EMAIL));

    var app = helper.finishSetUp(token);

    assertThat(helper.command().state()).isEqualTo(State.FINISHED);
    assertLinkRefused(token);
    assertThat(helper.history())
        .containsExactly(
            "ACCOUNT_CREATED SERVER_COMMAND",
            "SET_UP_LINK_MADE SERVER_COMMAND",
            "SET_UP_FINISHED PERSON");

    // The code of the set-up is used up too.
    helper.signIn(EMAIL, PASSWORD, app.codeAt(clock.instant())).then().statusCode(403);
    clock.forward(Duration.ofSeconds(30));
    helper.signedIn(app);
  }

  @Test
  void nothingIsStoredThatCouldBeRead() {
    var token = helper.newLink();
    var app = helper.finishSetUp(token);

    var stored =
        helper.asAdministrator(
            "SELECT p::text FROM core.person p UNION ALL SELECT l::text FROM core.set_up_link l");
    assertThat(stored).hasSize(2);
    assertThat(String.join("\n", stored)).doesNotContain(token, PASSWORD, app.key());
    assertThat(stored.getFirst()).contains("$argon2id$v=19$m=19456,t=2,p=1$");
  }

  /** SETUP_AGAIN. */
  @Test
  void aFinishedAccountIsNeverCreatedAgain() {
    var app = helper.account();

    assertThatThrownBy(helper::newLink).isInstanceOf(IllegalStateException.class);

    helper.signedIn(app);
  }

  @Test
  void anUnfinishedOneGetsANewLinkAndTheEarlierOneStops() {
    var first = helper.newLink();
    helper.open(first);

    var second = helper.newLink();

    assertLinkRefused(first);
    helper.finishSetUp(second);
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.person")).containsExactly("1");
  }

  /** SETUP_RESET. */
  @Test
  void aResetStopsThePasswordAppSessionsAndLock() {
    var app = helper.account();
    var session = helper.signedIn(app);
    for (var count = 0; count < 5; count++) {
      helper.signIn(EMAIL, PASSWORD, "000000");
    }
    clock.forward(Duration.ofSeconds(30));

    var link = helper.reset();

    helper.session(session).then().statusCode(401);
    helper.signIn(EMAIL, PASSWORD, app.codeAt(clock.instant())).then().statusCode(403);
    assertThat(
            helper.asAdministrator(
                "SELECT num_nulls(password_hash, authenticator_secret) FROM core.person"))
        .containsExactly("2");
    var newApp = helper.finishSetUp(link);
    clock.forward(Duration.ofSeconds(30));
    helper.signIn(EMAIL, PASSWORD, app.codeAt(clock.instant())).then().statusCode(403);
    helper.signedIn(newApp);
    assertThat(helper.history()).contains("SIGN_IN_RESET SERVER_COMMAND");
  }

  @Test
  void aResetNeedsAnAccount() {
    assertThatThrownBy(helper::reset).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void onlyThePrivateCommandMayCreateOrReset() {
    var visitor = new Caller.Visitor();
    var admin = new Caller.Person(UUID.randomUUID(), Role.SUPER_ADMIN, null);
    var email = EmailAddress.of(EMAIL).orElseThrow();
    for (var caller : List.of(visitor, admin)) {
      assertThatThrownBy(() -> helper.command().create(caller, email))
          .hasMessageContaining("is not allowed");
      assertThatThrownBy(() -> helper.command().reset(caller))
          .hasMessageContaining("is not allowed");
    }
    assertThat(helper.command().state()).isEqualTo(State.NONE);
  }

  /** SETUP_BAD_LINK: used and replaced ones are tried above. */
  @Test
  void anOldOrInventedLinkGetsTheSameAnswer() {
    var token = helper.newLink();
    helper.open(token);
    clock.forward(Duration.ofMinutes(30));

    assertLinkRefused(token);
    assertLinkRefused(KnownSecrets.remember("an-invented-token"));
    assertLinkRefused("");
    var nothing = post("/api/staff/set-up/open", "{}");
    nothing.then().statusCode(403).body("code", equalTo("link-refused"));
    post("/api/staff/set-up/open", "").then().statusCode(400);
    post("/api/staff/set-up/finish", "").then().statusCode(400);
  }

  private void assertLinkRefused(String token) {
    var bodies =
        List.of(
            post("/api/staff/set-up/open", Map.of("token", token)),
            // Whatever else is typed, the link is the first thing that is said.
            helper.finish(token, PASSWORD, "123456"),
            helper.finish(token, "short", "1"));
    for (var answer : bodies) {
      assertThat(answer.statusCode()).isEqualTo(403);
      assertThat(answer.asString())
          .isEqualTo("{\"type\":\"about:blank\",\"status\":403,\"code\":\"link-refused\"}");
    }
  }

  @Test
  void finishingNeedsAnOpenedLink() {
    var token = helper.newLink();
    helper.finish(token, PASSWORD, "123456").then().statusCode(403);
  }

  @Test
  void aBadPasswordOrCodeFinishesNothingAndSaysWhy() {
    var token = helper.newLink();
    var app = helper.open(token);
    var code = app.codeAt(clock.instant());

    assertRefused(token, KnownSecrets.remember("elevenchars"), code, "password-too-short");
    assertRefused(token, KnownSecrets.remember("long".repeat(33)), code, "password-too-long");
    assertRefused(token, "a".repeat(500_000), code, "password-too-long");
    assertRefused(token, PASSWORD, "", "wrong-code");
    var tooOld = app.codeAt(clock.instant().minusSeconds(60));
    assertRefused(token, PASSWORD, tooOld, "wrong-code");
    post("/api/staff/set-up/finish", Map.of("token", token))
        .then()
        .statusCode(422)
        .body("code", equalTo("password-too-short"));
    assertThat(helper.command().state()).isEqualTo(State.WAITING);

    // The same link still works, with exactly 12 characters.
    helper.finish(token, KnownSecrets.remember("twelve chars"), code).then().statusCode(204);
  }

  private void assertRefused(String token, String password, String code, String reason) {
    helper.finish(token, password, code).then().statusCode(422).body("code", equalTo(reason));
  }

  @Test
  void whoSawAnEarlierKeyCannotUseIt() {
    var token = helper.newLink();
    var seen = helper.open(token);
    var last = helper.open(token);

    assertRefused(token, PASSWORD, seen.codeAt(clock.instant()), "wrong-code");
    helper.finish(token, PASSWORD, last.codeAt(clock.instant())).then().statusCode(204);
  }

  /**
   * What the person sees now belongs to the newest opening, so the finish of an older one stops.
   */
  @Test
  void aLinkOpenedAgainWhileAFinishRunsBelongsToTheNewOpening() {
    var newest = new AtomicReference<AuthenticatorApp>();
    var token = helper.newLink();
    var disturbed =
        setUpWith(
            new SecretBox() {
              @Override
              public byte[] close(byte[] secret, UUID owner) {
                return secretBox.close(secret, owner);
              }

              @Override
              public byte[] open(byte[] closed, UUID owner) {
                newest.set(helper.open(token));
                return secretBox.open(closed, owner);
              }
            });
    var first = helper.open(token);

    assertThat(disturbed.finish(token, PASSWORD, first.codeAt(clock.instant())).result())
        .isEqualTo(SetUp.Result.LINK_REFUSED);

    assertThat(helper.command().state()).isEqualTo(State.WAITING);
    helper.finish(token, PASSWORD, newest.get().codeAt(clock.instant())).then().statusCode(204);
  }

  @Test
  void wrongTriesFromBeforeTheSetUpDoNotLockTheNewAccount() {
    var token = helper.newLink();
    for (var count = 0; count < 5; count++) {
      helper.signIn(EMAIL, PASSWORD, "000000").then().statusCode(403);
    }

    var app = helper.finishSetUp(token);

    clock.forward(Duration.ofSeconds(30));
    helper.signedIn(app);
  }

  /** The command has seen "not finished", and then the set-up finishes first. */
  @Test
  void aSetUpThatFinishesDuringTheCommandIsKept() throws Exception {
    var token = helper.newLink();
    var code = helper.open(token).codeAt(clock.instant());

    var results =
        helper.<Object>whileLocked(
            LOCK_LINK,
            () -> helper.finish(token, PASSWORD, code).statusCode(),
            () -> helper.command().create(new Caller.ServerCommand(), OTHER));

    assertThat(results.getFirst().get()).isEqualTo(204);
    assertThatThrownBy(() -> results.getLast().get())
        .hasCauseInstanceOf(IllegalStateException.class);
    assertThat(helper.command().state()).isEqualTo(State.FINISHED);
    assertThat(helper.asAdministrator("SELECT email FROM core.person")).containsExactly(EMAIL);
    assertThat(helper.asAdministrator("SELECT 1 FROM core.set_up_link WHERE used_at IS NULL"))
        .isEmpty();
  }

  @Test
  void aCommandDuringTheSetUpStopsIt() throws Exception {
    var token = helper.newLink();
    var code = helper.open(token).codeAt(clock.instant());

    var results =
        helper.<Object>whileLocked(
            LOCK_LINK,
            () -> helper.command().create(new Caller.ServerCommand(), OTHER),
            () -> helper.finish(token, PASSWORD, code).statusCode());

    assertThat(results.getFirst().get()).isInstanceOf(NewLink.class);
    assertThat(results.getLast().get()).isEqualTo(403);
    assertThat(helper.command().state()).isEqualTo(State.WAITING);
    assertThat(helper.asAdministrator("SELECT email FROM core.person"))
        .containsExactly(OTHER.value());
  }

  /** Something else happens between reading the link and using it. */
  @Test
  void aLinkThatIsReplacedInTheMiddleDoesNothing() {
    var disturbed =
        setUpWith(
            new SecretBox() {
              @Override
              public byte[] close(byte[] secret, UUID owner) {
                helper.newLink();
                return secretBox.close(secret, owner);
              }

              @Override
              public byte[] open(byte[] closed, UUID owner) {
                helper.newLink();
                return secretBox.open(closed, owner);
              }
            });

    assertThat(disturbed.open(helper.newLink())).isEmpty();

    var token = helper.newLink();
    var app = helper.open(token);
    assertThat(disturbed.finish(token, PASSWORD, app.codeAt(clock.instant())).result())
        .isEqualTo(SetUp.Result.LINK_REFUSED);
    assertThat(helper.command().state()).isEqualTo(State.WAITING);
  }

  private SetUp setUpWith(SecretBox box) {
    return new SetUp(transactions, box, passwords, sessions, passkeys, history, clock);
  }

  @Test
  void aMissingTokenIsRefused() {
    assertThat(setUp.open(null)).isEmpty();
    assertThat(setUp.finish(null, PASSWORD, "123456").result())
        .isEqualTo(SetUp.Result.LINK_REFUSED);
  }
}
