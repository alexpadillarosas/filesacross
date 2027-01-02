package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.encryption.LocalSecretBox;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import io.quarkus.arc.Arc;
import io.quarkus.test.junit.QuarkusMock;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The address for replies to a practice, and the codes that confirm it. */
@ServerTest
class ReplyInboxTest {

  private static final String INBOX = remember("replies@clinic.example");
  private static final String OTHER_INBOX = remember("front.desk@clinic.example");

  /** While another transaction holds it, every change of the practice waits. */
  private static final String LOCK =
      "SELECT 1 FROM core.practice WHERE abn = '%s' FOR UPDATE".formatted(TwoPractices.ABN);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailWorker worker;
  @Inject CleanUp cleanUp;

  private Both both;
  private String admin;

  @BeforeEach
  void aPracticeWithoutAReplyInbox() {
    helper.startEmpty();
    both = practices.add();
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator(
        "DELETE FROM core.reply_inbox WHERE practice_id = '%s'".formatted(both.one().id()));
    admin = practices.sessionOf(both.one(), "PRACTICE_ADMIN", null);
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private JsonPath details() {
    var answer = getIn(admin, "/api/staff/practices/%s/details".formatted(both.one().id()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private Response send(String session, String what, Map<String, ?> body) {
    return postIn(
        session, "/api/staff/practices/%s/reply-inbox%s".formatted(both.one().id(), what), body);
  }

  private Response save(String address, String seen) {
    var body = new HashMap<String, Object>();
    body.put("address", address);
    body.put("seen", seen);
    return send(admin, "", body);
  }

  /** As from a page that was opened just now. */
  private Response save(String address) {
    var now = details();
    var waiting = now.getString("newReplyInbox.id");
    return save(address, waiting != null ? waiting : now.getString("replyInbox.id"));
  }

  /** The ID of the new one. */
  private String saved(String address) {
    var answer = save(address);
    answer.then().statusCode(200).body("newReplyInbox.address", equalTo(address));
    return answer.jsonPath().getString("newReplyInbox.id");
  }

  private Response anotherCode(String inbox, int codesSent) {
    return send(admin, "/another-code", Map.of("inbox", inbox, "codesSent", codesSent));
  }

  private Response confirm(String inbox, String code) {
    return send(admin, "/confirm", Map.of("inbox", inbox, "code", code));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** The code in the one email that is sent now. */
  private String sentCode() {
    var before = SentEmails.all();
    worker.sendDue();
    var sent = SentEmails.all().stream().filter(email -> !before.contains(email)).toList();
    assertThat(sent).hasSize(1);
    return SentEmails.codeIn(sent.getFirst());
  }

  private static String wrong(String code) {
    return code.equals("000000") ? "000001" : "000000";
  }

  private void setting(String name, int value) {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('%s', %d)".formatted(name, value));
  }

  private void assertNotConfirmed() {
    assertThat(details().getString("replyInbox")).isNull();
    assertThat(details().getList("missing", String.class)).contains("REPLY_INBOX");
  }

  private List<String> codeRows(String what) {
    return helper.asAdministrator(
        "SELECT %s FROM core.access_code WHERE reply_inbox_id IS NOT NULL AND practice_id = '%s' ORDER BY made_at, id"
            .formatted(what, both.one().id()));
  }

  /** CODE_OK. */
  @Test
  void theRightCodeConfirmsTheAddress() {
    var inbox = saved(INBOX);
    var waiting = details();
    assertThat(waiting.getString("replyInbox")).isNull();
    assertThat(waiting.getString("newReplyInbox.codeState")).isEqualTo("WORKS");
    assertThat(waiting.getString("newReplyInbox.emailState")).isEqualTo("NOT_SENT");
    assertThat(Instant.parse(waiting.getString("newReplyInbox.codeWorksUntil")))
        .isEqualTo(clock.instant().plus(Duration.ofMinutes(20)));
    assertNotConfirmed();

    var code = sentCode();
    assertThat(details().getString("newReplyInbox.emailState")).isEqualTo("SENT");
    clock.forward(Duration.ofMinutes(20).minusSeconds(1));
    confirm(inbox, code)
        .then()
        .statusCode(200)
        .body("replyInbox.address", equalTo(INBOX))
        .body("newReplyInbox", nullValue())
        .body("missing", not(hasItem("REPLY_INBOX")));

    var person = practices.person(both.one(), "PRACTICE_ADMIN").id();
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_kind, actor_id, subject_id,
                  coalesce(details #>> '{REPLY_INBOX,OLD}', '-'), details #>> '{REPLY_INBOX,NEW}')
                FROM core.history WHERE type LIKE 'REPLY%' ORDER BY happened_at\
                """))
        .containsExactly(
            "REPLY_INBOX_CHANGED PERSON %s %s - %s".formatted(person, inbox, INBOX),
            "REPLY_INBOX_CONFIRMED PERSON %s %s - %s".formatted(person, inbox, INBOX));
  }

  /** However it was pasted, it is the one address, checked in one place. */
  @Test
  void theCodeGoesToExactlyThatAddress() {
    save("\u200b Replies@Clinic.Example\u00a0").then().statusCode(200);
    sentCode();
    assertThat(SentEmails.all().getFirst().to()).isEqualTo(INBOX);
    assertThat(SentEmails.all().getFirst().text()).contains("20 minutes");
  }

  @ParameterizedTest
  @ValueSource(strings = {"%1$.3s %2$s", "\u200b%1$s%2$s\u00a0", "WIDE"})
  void aPastedCodeWorksHoweverItIsWritten(String shape) {
    var inbox = saved(INBOX);
    var code = sentCode();
    var typed =
        shape.equals("WIDE")
            ? code.chars()
                .mapToObj(digit -> String.valueOf((char) (digit - '0' + '\uff10')))
                .collect(Collectors.joining())
            : shape.formatted(code.substring(0, 3), code.substring(3));
    confirm(inbox, typed).then().statusCode(200).body("replyInbox.address", equalTo(INBOX));
  }

  /** The answer was lost, so the same page sends the same again. */
  @Test
  void theSameAgainIsNoError() {
    var first = save(INBOX, null);
    var inbox = first.jsonPath().getString("newReplyInbox.id");
    save(INBOX, null).then().statusCode(200).body("newReplyInbox.id", equalTo(inbox));
    assertThat(codeRows("id")).hasSize(1);

    var code = sentCode();
    confirm(inbox, code).then().statusCode(200);
    confirm(inbox, code).then().statusCode(200).body("replyInbox.id", equalTo(inbox));
    assertThat(helper.history())
        .containsExactly("REPLY_INBOX_CHANGED PERSON", "REPLY_INBOX_CONFIRMED PERSON");
  }

  @Test
  void aRepeatedRequestForAnotherCodeSendsOne() {
    var inbox = saved(INBOX);
    anotherCode(inbox, 1).then().statusCode(200).body("newReplyInbox.codesSent", equalTo(2));
    anotherCode(inbox, 1).then().statusCode(200).body("newReplyInbox.codesSent", equalTo(2));
    assertThat(codeRows("id")).hasSize(2);
    assertThat(helper.history())
        .containsExactly("REPLY_INBOX_CHANGED PERSON", "CODE_SENT_AGAIN PERSON");
  }

  /** Emails can arrive in any order, so each code that was sent works until its own end. */
  @Test
  void anEarlierCodeForTheSameAddressStillWorks() {
    var inbox = saved(INBOX);
    var first = sentCode();
    anotherCode(inbox, 1).then().statusCode(200);
    sentCode();
    confirm(inbox, first).then().statusCode(200);
  }

  /** CODE_BAD: a wrong one, then the 6th try, also with the right one. */
  @Test
  void wrongCodesAreCountedAndThenNothingWorks() {
    var inbox = saved(INBOX);
    var code = sentCode();
    for (var number = 1; number <= 4; number++) {
      assertRefused(confirm(inbox, wrong(code)), 422, "wrong-code");
      assertThat(codeRows("tries")).containsExactly("" + number);
    }
    assertRefused(confirm(inbox, wrong(code)), 429, "too-many-tries");
    assertThat(details().getString("newReplyInbox.codeState")).isEqualTo("TOO_MANY_TRIES");
    assertRefused(confirm(inbox, code), 429, "too-many-tries");
    assertThat(codeRows("tries")).containsExactly("5");
    assertNotConfirmed();
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', details ->> 'REASON', details ->> 'WRONG_TRIES')
                FROM core.history WHERE type = 'CODE_REFUSED' AND actor_kind = 'PERSON'
                  AND subject_id = '%s' ORDER BY xmin::text::bigint, cmin::text::bigint\
                """
                    .formatted(inbox)))
        .containsExactly("WRONG 1", "WRONG 2", "WRONG 3", "WRONG 4", "WRONG 5", "TOO_MANY_TRIES");

    // Another code is the way out.
    anotherCode(inbox, 1).then().statusCode(200).body("newReplyInbox.codeState", equalTo("WORKS"));
    confirm(inbox, sentCode()).then().statusCode(200);
  }

  /** The last try may be the right one. */
  @Test
  void theFifthTryStillCounts() {
    var inbox = saved(INBOX);
    var code = sentCode();
    for (var number = 1; number <= 4; number++) {
      assertRefused(confirm(inbox, wrong(code)), 422, "wrong-code");
    }
    confirm(inbox, code).then().statusCode(200);
  }

  /** CODE_BAD: too old. */
  @Test
  void anOldCodeIsRefused() {
    var inbox = saved(INBOX);
    var code = sentCode();
    clock.forward(Duration.ofMinutes(20));
    assertRefused(confirm(inbox, code), 422, "code-too-old");
    assertThat(details().getString("newReplyInbox.codeState")).isEqualTo("TOO_OLD");
    assertThat(details().getString("newReplyInbox.codeWorksUntil")).isNull();
    assertNotConfirmed();
    assertThat(helper.history()).contains("CODE_REFUSED PERSON TOO_OLD");
  }

  /** CODE_BAD: used already, for another address since. */
  @Test
  void aUsedCodeConfirmsNothingElse() {
    var first = saved(INBOX);
    var used = sentCode();
    confirm(first, used).then().statusCode(200);
    var second = saved(OTHER_INBOX);
    var code = sentCode();
    if (!used.equals(code)) {
      assertRefused(confirm(second, used), 422, "wrong-code");
    }
    assertThat(details().getString("replyInbox.address")).isEqualTo(INBOX);
  }

  /** INBOX_CHANGED, and CODE_BAD for an earlier address. */
  @Test
  void anotherAddressEndsTheCodeOfTheOneBefore() {
    var first = saved(INBOX);
    var early = sentCode();
    var second = saved(OTHER_INBOX);
    var late = sentCode();
    assertRefused(confirm(first, early), 409, "details-changed");
    if (!early.equals(late)) {
      assertRefused(confirm(second, early), 422, "wrong-code");
    }
    assertNotConfirmed();
    assertThat(helper.history()).contains("CODE_REFUSED PERSON REPLACED");
    assertRefused(anotherCode(first, 1), 409, "details-changed");
    confirm(second, late).then().statusCode(200).body("replyInbox.address", equalTo(OTHER_INBOX));
  }

  /** The same address again, after another one, is another save: its earlier code is dead too. */
  @Test
  void anAddressThatComesBackNeedsANewCode() {
    var first = saved(INBOX);
    var early = sentCode();
    saved(OTHER_INBOX);
    var again = saved(INBOX);
    assertThat(again).isNotEqualTo(first);
    var code = sentCode();
    if (!early.equals(code)) {
      assertRefused(confirm(again, early), 422, "wrong-code");
    }
    confirm(again, code).then().statusCode(200);
  }

  /** An email that still waits for a dead code isn't sent. */
  @Test
  void onlyTheCodeOfTheLastAddressIsSent() {
    saved(INBOX);
    saved(OTHER_INBOX);
    sentCode();
    assertThat(SentEmails.all().getFirst().to()).isEqualTo(OTHER_INBOX);
  }

  @Test
  void theConfirmedOneStaysInUseUntilTheNewOneIsConfirmed() {
    var first = saved(INBOX);
    confirm(first, sentCode()).then().statusCode(200);
    var second = saved(OTHER_INBOX);
    var both = details();
    assertThat(both.getString("replyInbox.address")).isEqualTo(INBOX);
    assertThat(both.getString("newReplyInbox.address")).isEqualTo(OTHER_INBOX);
    assertThat(both.getList("missing", String.class)).doesNotContain("REPLY_INBOX");

    // Back to the one in use: nothing to confirm, and the code of the other one is dead.
    var code = sentCode();
    save(INBOX)
        .then()
        .statusCode(200)
        .body("replyInbox.id", equalTo(first))
        .body("newReplyInbox", nullValue());
    assertRefused(confirm(second, code), 409, "details-changed");

    var third = saved(OTHER_INBOX);
    confirm(third, sentCode())
        .then()
        .statusCode(200)
        .body("replyInbox.address", equalTo(OTHER_INBOX))
        .body("newReplyInbox", nullValue());
  }

  /** CODE_LIMIT. */
  @Test
  void theFourthCodeWithinAnHourIsNotSent() {
    var start = clock.instant();
    var inbox = saved(INBOX);
    clock.forward(Duration.ofMinutes(10));
    anotherCode(inbox, 1).then().statusCode(200);
    clock.forward(Duration.ofMinutes(10));
    anotherCode(inbox, 2).then().statusCode(200);
    clock.forward(Duration.ofMinutes(39));
    helper.asAdministrator("TRUNCATE core.history");

    var refused = anotherCode(inbox, 3);
    assertRefused(refused, 429, "code-limit");
    assertThat(Instant.parse(refused.jsonPath().getString("nextAt")))
        .isEqualTo(start.plus(Duration.ofHours(1)));
    // Another address is no way round it, and the one that waits stays.
    assertRefused(save(OTHER_INBOX), 429, "code-limit");
    assertThat(details().getString("newReplyInbox.id")).isEqualTo(inbox);
    assertThat(details().getInt("newReplyInbox.codesSent")).isEqualTo(3);
    assertThat(codeRows("id")).hasSize(3);
    assertThat(helper.history()).isEmpty();

    clock.stopAt(start.plus(Duration.ofHours(1)));
    anotherCode(inbox, 3).then().statusCode(200);
  }

  /** What stays of codes from before V24 has no hash, and only says something about an address. */
  @Test
  void codesFromBeforeDoNotCountForTheHour() {
    var inbox = saved(INBOX);
    helper.asAdministrator(
        """
        UPDATE core.access_code SET code_hash = NULL, key_version = NULL, ended_at = made_at;
        INSERT INTO core.access_code (id, purpose, reply_inbox_id, made_at, expires_at, ended_at,
          practice_id)
        SELECT gen_random_uuid(), purpose, reply_inbox_id, made_at, expires_at, ended_at,
          practice_id FROM core.access_code, generate_series(1, 2)
        WHERE reply_inbox_id = '%s'\
        """
            .formatted(inbox));
    assertThat(codeRows("code_hash")).hasSize(3).containsOnlyNulls();
    clock.forward(Duration.ofMinutes(1));
    anotherCode(inbox, 1).then().statusCode(200);
  }

  /** The clean-up doesn't forget codes that still count for the limit. */
  @Test
  void theCleanUpKeepsWhatCounts() {
    var first = saved(INBOX);
    var second = saved(OTHER_INBOX);
    clock.forward(Duration.ofMinutes(59));
    clean();
    assertThat(codeRows("reply_inbox_id")).containsExactlyInAnyOrder(first, second);
    clock.forward(Duration.ofMinutes(1));
    clean();
    assertThat(codeRows("reply_inbox_id")).isEmpty();
    assertThat(
            helper.asAdministrator(
                "SELECT id FROM core.reply_inbox WHERE practice_id = '%s'"
                    .formatted(both.one().id())))
        .containsExactly(second);
    // The page still knows that it waits, and that no code works.
    assertThat(details().getString("newReplyInbox.codeState")).isEqualTo("TOO_OLD");
    anotherCode(second, 1).then().statusCode(200);
    confirm(second, sentCode()).then().statusCode(200);
  }

  private void clean() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  /** Each number comes from the registry of settings. */
  @Test
  void theSettingsDecide() {
    setting("emailed-code.length", 5);
    setting("emailed-code.per-hour", 1);
    setting("emailed-code.wrong-tries", 3);
    var inbox = saved(INBOX);
    var code = sentCode();
    assertThat(SentEmails.all().getFirst().text()).contains("5 minutes");
    assertRefused(anotherCode(inbox, 1), 429, "code-limit");
    assertRefused(confirm(inbox, wrong(code)), 422, "wrong-code");
    assertRefused(confirm(inbox, wrong(code)), 422, "wrong-code");
    assertRefused(confirm(inbox, wrong(code)), 429, "too-many-tries");
    clock.forward(Duration.ofMinutes(5));
    assertRefused(confirm(inbox, code), 422, "code-too-old");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "wrong", "a@b", "two@clinic.example,three@clinic.example"})
  void whatIsNoAddressIsNotSaved(String typed) {
    assertRefused(save(typed), 422, "email-wrong");
    assertThat(details().getString("newReplyInbox")).isNull();
    assertThat(helper.history()).isEmpty();
  }

  /** What can't be a code is no try. */
  @ParameterizedTest
  @ValueSource(strings = {"", "12345", "1234567", "12a456", "123456\u0663"})
  void whatCanNotBeACodeIsNotCounted(String typed) {
    var inbox = saved(INBOX);
    assertRefused(confirm(inbox, typed), 422, "wrong-code");
    assertThat(codeRows("tries")).containsExactly("0");
  }

  /** TWO_EDITORS, with the Reply Inbox. Another practice isn't held up. */
  @Test
  void onlyOneRequestOfAPracticeRunsAtATime() throws Exception {
    var other = practices.sessionOf(both.other(), "PRACTICE_ADMIN", null);
    var theirs = "/api/staff/practices/%s/reply-inbox/another-code".formatted(both.other().id());
    var first =
        helper.whileOneWaits(
            LOCK,
            () -> save(INBOX, null).statusCode(),
            () -> {
              assertRefused(save(OTHER_INBOX, null), 503, "temporarily-unavailable");
              postIn(other, theirs, Map.of("inbox", both.other().replyInbox(), "codesSent", 1))
                  .then()
                  .statusCode(200);
            });
    assertThat(first).isEqualTo(200);
    assertRefused(save(OTHER_INBOX, null), 409, "details-changed");
    assertThat(details().getString("newReplyInbox.address")).isEqualTo(INBOX);
    assertThat(codeRows("id")).hasSize(1);
  }

  @Test
  void twoPressesAtTheSameMomentSendOneCode() throws Exception {
    var first =
        helper.whileOneWaits(
            LOCK,
            () -> save(INBOX, null).statusCode(),
            () -> assertRefused(save(INBOX, null), 503, "temporarily-unavailable"));
    assertThat(first).isEqualTo(200);
    save(INBOX, null).then().statusCode(200);
    assertThat(codeRows("id")).hasSize(1);

    var inbox = details().getString("newReplyInbox.id");
    var again =
        helper.whileOneWaits(
            LOCK,
            () -> anotherCode(inbox, 1).statusCode(),
            () -> assertRefused(anotherCode(inbox, 1), 503, "temporarily-unavailable"));
    assertThat(again).isEqualTo(200);
    anotherCode(inbox, 1).then().statusCode(200);
    assertThat(codeRows("id")).hasSize(2);
  }

  /** Many tries at once give none for free. */
  @Test
  void triesAtTheSameMomentAreAllCounted() throws Exception {
    var inbox = saved(INBOX);
    var code = sentCode();
    var answers =
        helper.whileOneWaits(
            LOCK,
            () -> confirm(inbox, wrong(code)).statusCode(),
            () -> assertRefused(confirm(inbox, code), 503, "temporarily-unavailable"));
    assertThat(answers).isEqualTo(422);
    assertThat(codeRows("tries")).containsExactly("1");

    var tries =
        Collections.nCopies(12, (Callable<Integer>) () -> confirm(inbox, wrong(code)).statusCode());
    var judged = 0;
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var answer : callers.invokeAll(tries)) {
        if (answer.get() != 503) {
          judged++;
        }
      }
    }
    assertThat(codeRows("tries")).containsExactly("" + Math.min(5, 1 + judged));
    assertNotConfirmed();
  }

  /** What is slow and has few places, in a form that a test can count and stop. */
  private static final class Slow extends AccessCodes implements SecretBox {
    private final SecretBox real = new LocalSecretBox("dev-only-authenticator-key");
    private final AtomicInteger hashes = new AtomicInteger();
    private final AtomicInteger encryptions = new AtomicInteger();
    private volatile Runnable whileComparing = () -> {};
    private volatile Runnable whileEncrypting = () -> {};

    Slow(Outbox outbox, LinkKeys keys, Clock clock) {
      super(outbox, keys, clock);
    }

    @Override
    public NewCode prepare(Purpose purpose) {
      hashes.incrementAndGet();
      return super.prepare(purpose);
    }

    @Override
    public boolean isRight(Try counted, String digits) {
      whileComparing.run();
      return super.isRight(counted, digits);
    }

    @Override
    public byte[] close(byte[] secret, UUID owner) {
      encryptions.incrementAndGet();
      whileEncrypting.run();
      return real.close(secret, owner);
    }

    @Override
    public byte[] open(byte[] closed, UUID owner) {
      return real.open(closed, owner);
    }

    static Slow install() {
      var slow = new Slow(of(Outbox.class), of(LinkKeys.class), of(Clock.class));
      QuarkusMock.installMockForType(slow, AccessCodes.class);
      QuarkusMock.installMockForType(slow, SecretBox.class);
      return slow;
    }

    private static <T> T of(Class<T> type) {
      return Arc.container().instance(type).get();
    }
  }

  @Test
  void whatSendsNothingIsNeitherHashedNorEncrypted() {
    setting("emailed-code.per-hour", 2);
    var inbox = saved(INBOX);
    var slow = Slow.install();
    save(INBOX, null).then().statusCode(200);
    anotherCode(inbox, 7).then().statusCode(200);
    assertRefused(save(OTHER_INBOX, null), 409, "details-changed");
    assertRefused(save("wrong", inbox), 422, "email-wrong");
    assertRefused(anotherCode(UUID.randomUUID().toString(), 1), 404, "not-found");
    assertThat(slow.hashes).hasValue(0);
    assertThat(slow.encryptions).hasValue(0);

    anotherCode(inbox, 1).then().statusCode(200);
    assertThat(slow.hashes).hasValue(1);
    assertThat(slow.encryptions).hasValue(1);
    assertRefused(anotherCode(inbox, 2), 429, "code-limit");
    assertRefused(save(OTHER_INBOX, inbox), 429, "code-limit");
    assertThat(slow.hashes).hasValue(1);
    assertThat(slow.encryptions).hasValue(1);
  }

  /** While encryption is slow, many requests of one practice take one place, not all of them. */
  @Test
  void manyRequestsOfOnePracticeDoNotStopASignIn() throws Exception {
    var app = helper.account();
    helper.signedIn(app); // the first one after a start encrypts something once
    clock.forward(Duration.ofSeconds(30));
    var slow = Slow.install();
    var started = new CountDownLatch(1);
    var goOn = new CountDownLatch(1);
    slow.whileEncrypting =
        () -> {
          started.countDown();
          await(goOn);
        };
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = callers.submit(() -> save(INBOX, null).statusCode());
      try {
        await(started);
        var burst =
            Collections.nCopies(30, (Callable<Integer>) () -> save(OTHER_INBOX, null).statusCode());
        for (var answer : callers.invokeAll(burst)) {
          assertThat(answer.get()).isEqualTo(503);
        }
        helper.signedIn(app);
        assertThat(slow.encryptions).hasValue(1);
      } finally {
        goOn.countDown();
      }
      assertThat(first.get()).isEqualTo(200);
    }
    assertThat(slow.hashes).hasValue(1);
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Everything is checked again with the code, because it took time to prepare. */
  @Test
  void whatChangesWhileACodeIsPreparedCounts() {
    var inbox = saved(INBOX);
    var slow = Slow.install();
    slow.whileEncrypting = () -> withdraw(inbox).then().statusCode(200);
    assertRefused(anotherCode(inbox, 1), 409, "details-changed");
    assertThat(codeRows("id")).hasSize(1);
    assertThat(details().getString("newReplyInbox")).isNull();
    worker.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** After the comparison, a right code and a wrong one get the same answer. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anAddressGivenUpDuringTheComparisonIsNotConfirmed(boolean right) {
    var inbox = saved(INBOX);
    var code = sentCode();
    Slow.install().whileComparing = () -> withdraw(inbox).then().statusCode(200);
    assertRefused(confirm(inbox, right ? code : wrong(code)), 409, "details-changed");
    assertNotConfirmed();
    assertThat(helper.history())
        .containsExactly(
            "REPLY_INBOX_CHANGED PERSON",
            "REPLY_INBOX_WITHDRAWN PERSON",
            "CODE_REFUSED PERSON REPLACED");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anAddressConfirmedDuringTheComparisonStaysConfirmed(boolean right) {
    var inbox = saved(INBOX);
    var code = sentCode();
    Slow.install().whileComparing =
        () ->
            helper.asAdministrator(
                "UPDATE core.reply_inbox SET state = 'CONFIRMED', confirmed_at = now() WHERE id = '%s'"
                    .formatted(inbox));
    confirm(inbox, right ? code : wrong(code))
        .then()
        .statusCode(200)
        .body("replyInbox.id", equalTo(inbox));
    assertThat(helper.history()).containsExactly("REPLY_INBOX_CHANGED PERSON");
  }

  /** A useless try says nothing new when it is repeated. Counted ones are all there. */
  @Test
  void theHistoryHasEachUselessTryOnce() {
    setting("emailed-code.wrong-tries", 3);
    var inbox = saved(INBOX);
    var code = sentCode();
    for (var number = 1; number <= 6; number++) {
      confirm(inbox, wrong(code));
    }
    clock.forward(Duration.ofMinutes(20));
    confirm(inbox, code);
    confirm(inbox, code);
    saved(OTHER_INBOX);
    confirm(inbox, code);
    confirm(inbox, code);
    assertThat(
            helper.asAdministrator(
                """
                SELECT details ->> 'REASON' FROM core.history WHERE type = 'CODE_REFUSED'
                ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
                """))
        .containsExactly("WRONG", "WRONG", "WRONG", "TOO_MANY_TRIES", "TOO_OLD", "REPLACED");
  }

  @Test
  void nothingIsSentForASuspendedPractice() {
    saved(INBOX);
    practices.suspend(both.one());
    worker.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM core.email WHERE template = 'REPLY_INBOX_CODE' AND practice_id = '%s'"
                    .formatted(both.one().id())))
        .containsExactly("FAILED");
  }

  /** Also after the clean-up, which removes other old codes. */
  @ParameterizedTest
  @ValueSource(strings = {"NO_MAILBOX", "COMPLAINT"})
  void anAddressThatCanNotGetEmailsGetsNoOtherCode(String report) {
    var inbox = saved(INBOX);
    sentCode();
    helper.asAdministrator(
        "UPDATE core.email SET report = '%s' WHERE practice_id = '%s'"
            .formatted(report, both.one().id()));
    assertRefused(anotherCode(inbox, 1), 409, "address-hopeless");
    assertRefused(save(INBOX), 409, "address-hopeless");
    clock.forward(Duration.ofHours(2));
    clean();
    assertRefused(anotherCode(inbox, 1), 409, "address-hopeless");
    assertThat(codeRows("id")).hasSize(1);
    assertThat(helper.history())
        // The invented forms were open for longer than any form can be, so the clean-up ended them.
        .filteredOn(entry -> !entry.startsWith("SIGNING_ENDED "))
        .containsExactly("REPLY_INBOX_CHANGED PERSON");

    confirm(saved(OTHER_INBOX), sentCode()).then().statusCode(200);
  }

  private Response withdraw(String inbox) {
    return send(admin, "/withdraw", Map.of("inbox", inbox));
  }

  @Test
  void aWaitingAddressCanBeGivenUp() {
    var first = saved(INBOX);
    confirm(first, sentCode()).then().statusCode(200);
    var second = saved(OTHER_INBOX);
    clock.forward(Duration.ofMinutes(1));
    for (var number = 1; number <= 2; number++) {
      withdraw(second)
          .then()
          .statusCode(200)
          .body("replyInbox.id", equalTo(first))
          .body("newReplyInbox", nullValue());
    }
    worker.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertRefused(anotherCode(second, 1), 409, "details-changed");
    assertRefused(withdraw(first), 409, "details-changed");
    assertThat(details().getString("replyInbox.id")).isEqualTo(first);
    var person = practices.person(both.one(), "PRACTICE_ADMIN").id();
    assertThat(inboxHistory("REPLY_INBOX_WITHDRAWN"))
        .containsExactly("%s %s %s -> %s".formatted(person, second, OTHER_INBOX, INBOX));
  }

  /** With their actor, their subject, and the old and the new address. */
  private List<String> inboxHistory(String type) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', actor_id, subject_id, coalesce(details #>> '{REPLY_INBOX,OLD}', '-'),
          '->', coalesce(details #>> '{REPLY_INBOX,NEW}', '-'))
        FROM core.history WHERE type = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(type));
  }

  @Test
  void theHistoryHasTheAddressThatWasReplaced() {
    var first = saved(INBOX);
    confirm(first, sentCode()).then().statusCode(200);
    var second = saved(OTHER_INBOX);
    confirm(second, sentCode()).then().statusCode(200);
    var person = practices.person(both.one(), "PRACTICE_ADMIN").id();
    for (var type : List.of("REPLY_INBOX_CHANGED", "REPLY_INBOX_CONFIRMED")) {
      assertThat(inboxHistory(type))
          .containsExactly(
              "%s %s - -> %s".formatted(person, first, INBOX),
              "%s %s %s -> %s".formatted(person, second, INBOX, OTHER_INBOX));
    }
  }

  /** Each live code counts its own tries, so a new one helps after wrong ones. */
  @Test
  void anotherCodeStillWorksWhenTheFirstIsUsedUp() {
    var inbox = saved(INBOX);
    var first = sentCode();
    for (var number = 1; number <= 4; number++) {
      assertRefused(confirm(inbox, wrong(first)), 422, "wrong-code");
    }
    clock.forward(Duration.ofSeconds(1));
    anotherCode(inbox, 1).then().statusCode(200);
    var second = sentCode();
    var neither =
        List.of("000000", "000001", "000002").stream()
            .filter(code -> !code.equals(first) && !code.equals(second))
            .findFirst()
            .orElseThrow();
    assertRefused(confirm(inbox, neither), 422, "wrong-code");
    assertThat(codeRows("tries")).containsExactly("5", "1");
    assertThat(details().getString("newReplyInbox.codeState")).isEqualTo("WORKS");
    confirm(inbox, second).then().statusCode(200);
  }

  @Test
  void theEmailShownIsTheOneOfTheNewestCode() {
    var inbox = saved(INBOX);
    sentCode();
    assertThat(details().getString("newReplyInbox.emailState")).isEqualTo("SENT");
    clock.forward(Duration.ofSeconds(1));
    anotherCode(inbox, 1).then().body("newReplyInbox.emailState", equalTo("NOT_SENT"));
    sentCode();
    assertThat(details().getString("newReplyInbox.emailState")).isEqualTo("SENT");
  }

  /** While a code works, nothing is sent. */
  @Test
  void theSameAddressAgainGetsACodeWhenNoneWorks() {
    var inbox = saved(INBOX);
    sentCode();
    save(INBOX).then().statusCode(200).body("newReplyInbox.codesSent", equalTo(1));
    clock.forward(Duration.ofMinutes(20));
    save(INBOX)
        .then()
        .statusCode(200)
        .body("newReplyInbox.id", equalTo(inbox))
        .body("newReplyInbox.codesSent", equalTo(2))
        .body("newReplyInbox.codeState", equalTo("WORKS"));
    confirm(inbox, sentCode()).then().statusCode(200);
    assertThat(helper.history())
        .containsExactly(
            "REPLY_INBOX_CHANGED PERSON", "CODE_SENT_AGAIN PERSON", "REPLY_INBOX_CONFIRMED PERSON");
  }

  /** Not in the rows that wait, and not in the History. */
  @Test
  void aCodeIsNeverReadableInTheDatabase() {
    var inbox = saved(INBOX);
    var waiting = everythingInTheDatabase();
    var code = sentCode();
    assertRefused(confirm(inbox, wrong(code)), 422, "wrong-code");
    var tried = everythingInTheDatabase();
    confirm(inbox, code).then().statusCode(200);
    for (var rows : List.of(waiting, tried, everythingInTheDatabase())) {
      // As a word of its own. The digits alone can be part of an ID.
      assertThat(rows).doesNotContainPattern("(?<![0-9a-f-])" + code + "(?![0-9a-f-])");
    }
    // Nor in a form that somebody could try without the key.
    assertThat(waiting).contains("\"code_hash\":\"\\\\x").doesNotContain("$argon2id$");
    assertThat(
            helper.asAdministrator("SELECT count(*) FROM core.email WHERE closed_link IS NOT NULL"))
        .containsExactly("0");
  }

  private String everythingInTheDatabase() {
    return String.join(
        "\n",
        helper.asAdministrator(
            """
            SELECT row_to_json(a)::text FROM core.access_code a
            UNION ALL SELECT row_to_json(e)::text FROM core.email e
            UNION ALL SELECT row_to_json(h)::text FROM core.history h\
            """));
  }

  /** The gate refuses Staff, and nothing of another practice exists. */
  @Test
  void onlyTheOwnPracticeAdminChangesIt() {
    var inbox = saved(INBOX);
    var code = sentCode();
    helper.asAdministrator("TRUNCATE core.history");
    var staff = practices.sessionOf(both.one(), "STAFF", null);
    var other = practices.sessionOf(both.other(), "PRACTICE_ADMIN", null);
    var requests =
        Map.of(
            "", Map.of("address", OTHER_INBOX, "seen", inbox),
            "/another-code", Map.of("inbox", inbox, "codesSent", 1),
            "/confirm", Map.of("inbox", inbox, "code", code),
            "/withdraw", Map.of("inbox", inbox));
    requests.forEach((what, body) -> {
      assertRefused(send(staff, what, body), 403, "not-allowed");
      assertRefused(send(other, what, body), 404, "not-found");
    });
    // In the own practice, with the ID of the other one.
    var theirs = both.other().replyInbox().toString();
    assertRefused(anotherCode(theirs, 1), 404, "not-found");
    assertRefused(confirm(theirs, code), 404, "not-found");
    assertRefused(withdraw(theirs), 404, "not-found");
    assertRefused(save(OTHER_INBOX, theirs), 409, "details-changed");

    practices.suspend(both.one());
    requests.forEach(
        (what, body) -> assertRefused(send(admin, what, body), 403, "practice-suspended"));
    assertThat(helper.history()).isEmpty();
    // Nobody of the practice sees it now, so this asks the database.
    assertThat(
            helper.asAdministrator(
                "SELECT id FROM core.reply_inbox WHERE practice_id = '%s'"
                    .formatted(both.one().id())))
        .containsExactly(inbox);
    assertThat(codeRows("tries")).containsExactly("0");
  }

  @Test
  void whatNoPageSendsIsABadRequest() {
    assertRefused(send(admin, "/another-code", Map.of("codesSent", 1)), 400, "bad-request");
    assertRefused(
        send(admin, "/another-code", Map.of("inbox", UUID.randomUUID())), 400, "bad-request");
    assertRefused(send(admin, "/confirm", Map.of("code", "123456")), 400, "bad-request");
  }
}
