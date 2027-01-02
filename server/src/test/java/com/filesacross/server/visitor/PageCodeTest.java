package com.filesacross.server.visitor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.pages.PageCodes;
import com.filesacross.core.pages.PublicBodies;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.server.testing.PageVisitor;
import com.filesacross.server.testing.RecordedStatements;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.net.InetAddress;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The code that confirms the email address on the form of a public page (Story 7.4). */
@ServerTest
class PageCodeTest {

  /** Without what TwoPractices brings. */
  private static final String CODES =
      "SELECT ended_at IS NULL FROM core.page_code WHERE code_hash <> sha256('b') ORDER BY id";

  private static final String CONFIRMED =
      """
      SELECT form_id FROM core.page_confirmation c
      WHERE EXISTS (SELECT FROM core.page_visit v WHERE v.id = c.visit_id) ORDER BY id\
      """;

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailWorker emails;
  @Inject CleanUp cleanUp;
  @Inject DataSource dataSource;
  @Inject PublicPages pages;
  @Inject PublicBodies bodies;
  @Inject LinkKeys keys;
  @Inject Outbox outbox;

  private Both both;
  private PageVisitor visitor;

  @BeforeEach
  void oneIsOpen() {
    helper.startEmpty();
    both = practices.add();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    visitor = another();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** Another browser, in another network, with another form. */
  private PageVisitor another() {
    return PageVisitor.of(both.one(), practices, helper);
  }

  private static void assertWrong(Response answer) {
    answer.then().statusCode(422).body("code", equalTo("wrong-code"));
  }

  /** Everything that a browser gets, byte for byte. */
  private static String everythingIn(Response answer) {
    var all = new StringBuilder(answer.statusLine()).append('\n');
    answer.getHeaders().asList().stream()
        .filter(header -> !header.getName().equalsIgnoreCase("Date"))
        .forEach(header -> all.append(header).append('\n'));
    return all.append(answer.asString()).toString();
  }

  private static String otherThan(String code) {
    return code.startsWith("0") ? "1" + code.substring(1) : "0" + code.substring(1);
  }

  private void set(String key, int value) {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('%s', %d)".formatted(key, value));
  }

  private int count(String sql) {
    return Integer.parseInt(helper.asAdministrator("SELECT count(*) FROM " + sql).getFirst());
  }

  // CODE

  @Test
  void theRightCodeConfirmsTheAddressOnce() {
    var asked = visitor.ask();
    asked.then().statusCode(200).body("minutes", equalTo(10)).body("codesPerHour", equalTo(3));
    emails.sendDue();
    var email = SentEmails.all().getFirst();
    assertThat(email.to()).isEqualTo(PageVisitor.ADDRESS);
    var code = SentEmails.codeIn(email);
    assertThat(code).matches("\\d{3} \\d{3}");

    visitor.enter(code).then().statusCode(204);
    assertThat(helper.asAdministrator(CONFIRMED)).containsExactly(visitor.id());
    assertWrong(visitor.enter(code));
    assertThat(helper.asAdministrator(CONFIRMED)).hasSize(1);
    // The right one is no try, and the one after it was.
    assertThat(count("core.page_try WHERE what = 'CODE'")).isEqualTo(1);
  }

  /** As somebody types or pastes it. */
  @Test
  void spacesAreNoMistake() {
    visitor.enter(" " + visitor.code(emails).replace(" ", "  ") + "\n").then().statusCode(204);
  }

  @Test
  void aCodeWorksForTenMinutesAndNoLonger() {
    var code = visitor.code(emails);
    clock.forward(Duration.ofMinutes(10).minusSeconds(1));
    visitor.enter(code).then().statusCode(204);

    var later = another();
    var old = later.code(emails);
    clock.forward(Duration.ofMinutes(10));
    assertWrong(later.enter(old));
  }

  /** WRONG_CODE: whatever the reason is, nobody can tell. */
  @Test
  void everyCodeThatConfirmsNothingHasTheSameAnswer() {
    var answers = new ArrayList<String>();
    var code = visitor.code(emails);
    answers.add(everythingIn(visitor.enter(otherThan(code))));
    answers.add(everythingIn(visitor.enter("no code")));
    answers.add(everythingIn(visitor.enter("")));
    // In another browser, for another address, and for another form.
    var others = another();
    answers.add(everythingIn(visitor.in(others.cookie()).enter(code)));
    answers.add(everythingIn(visitor.with("email", "kim@patient.example").enter(code)));
    answers.add(everythingIn(visitor.with("email", "no address").enter(code)));
    answers.add(everythingIn(visitor.with("form", UUID.randomUUID().toString()).enter(code)));
    // Where nobody asked for any.
    answers.add(everythingIn(another().enter(code)));
    // None of them used it up.
    visitor.enter(code).then().statusCode(204);
    answers.add(everythingIn(visitor.enter(code)));
    var old = another();
    var oldCode = old.code(emails);
    clock.forward(Duration.ofMinutes(11));
    answers.add(everythingIn(old.enter(oldCode)));

    assertThat(answers.getFirst()).contains("422", "wrong-code");
    assertThat(answers).containsOnly(answers.getFirst());
    assertThat(helper.asAdministrator(CONFIRMED)).containsExactly(visitor.id());
  }

  /** SEVERAL_CODES */
  @Test
  void twoCodesCountUntilOneIsUsed() {
    var first = visitor.code(emails);
    var second = visitor.code(emails);
    assertThat(helper.asAdministrator(CODES)).containsExactly("t", "t");
    visitor.enter(first).then().statusCode(204);
    assertThat(helper.asAdministrator(CODES)).containsExactly("f", "f");
    assertWrong(visitor.enter(second));
  }

  /** One that is still waiting would bring a code that opens nothing. */
  @Test
  void whatWasNotSentYetGoesWithTheCodeThatWasUsed() {
    var code = visitor.code(emails);
    visitor.ask().then().statusCode(200);
    visitor.enter(code).then().statusCode(204);
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** TWO_TABS: the code for one form ends none of the other one. */
  @Test
  void twoFormsInOneBrowserHaveTheirOwnCodes() {
    var other = visitor.with("form", UUID.randomUUID().toString());
    var first = visitor.code(emails);
    var second = other.code(emails);
    assertWrong(other.enter(first));
    visitor.enter(first).then().statusCode(204);
    assertThat(helper.asAdministrator(CONFIRMED)).containsExactly(visitor.id());
    other.enter(second).then().statusCode(204);
  }

  // BLOCKED

  @Test
  void theFifthTryCanBeTheRightOneAndASixthIsNotCompared() {
    var code = visitor.code(emails);
    for (var count = 0; count < 4; count++) {
      assertWrong(visitor.enter(otherThan(code)));
    }
    visitor.enter(code).then().statusCode(204);

    var other = another().from(visitor.network());
    var theirs = other.code(emails);
    for (var count = 0; count < 5; count++) {
      assertWrong(other.enter(otherThan(theirs)));
    }
    for (var typed : List.of(theirs, otherThan(theirs))) {
      other
          .enter(typed)
          .then()
          .statusCode(429)
          .body("code", equalTo("page-code-blocked"))
          .body("minutes", equalTo(60));
    }
    // Another browser in the same network goes on.
    var third = another().from(visitor.network());
    third.confirm(emails);
    // What is refused doesn't make it longer.
    clock.forward(Duration.ofMinutes(59));
    other.in(practices.openPage(both.one())).confirm(emails);
  }

  /** It is the same visit, so the page must have been used meanwhile. */
  @Test
  void afterAnHourTheSameBrowserCanTryAgain() {
    for (var count = 0; count < 5; count++) {
      assertWrong(visitor.enter("000 000"));
    }
    helper.asAdministrator(
        "UPDATE core.page_visit SET ends_at = '%s'"
            .formatted(clock.instant().plus(Duration.ofHours(3))));
    helper.asAdministrator("UPDATE core.page_try SET made_at = made_at - interval '59 minutes'");
    visitor.enter("000 000").then().statusCode(429);
    helper.asAdministrator("UPDATE core.page_try SET made_at = made_at - interval '1 minute'");
    assertWrong(visitor.enter("000 000"));
  }

  @Test
  void aNetworkHasTwentyWrongTries() {
    for (var browser = 0; browser < 4; browser++) {
      var one = another().from(visitor.network());
      for (var count = 0; count < 5; count++) {
        assertWrong(one.enter("000 000"));
      }
    }
    visitor.enter("000 000").then().statusCode(429);
    assertWrong(visitor.from(helper.otherAddress()).enter("000 000"));
  }

  /** What was counted first can't be taken back by whoever tries many at once. */
  @Test
  void manyTriesAtOnceAreNeverMoreThanFive() throws Exception {
    var code = visitor.code(emails);
    var tries = new ArrayList<Callable<Integer>>();
    for (var count = 0; count < 4; count++) {
      tries.add(() -> visitor.enter(otherThan(code)).statusCode());
    }
    assertWrong(visitor.enter("000 000"));
    assertWrong(visitor.enter("000 000"));
    assertWrong(visitor.enter("000 000"));
    var answers =
        helper.whileAllWait("LOCK TABLE core.page_try IN ACCESS EXCLUSIVE MODE", tries, () -> {});
    var heard = new ArrayList<Integer>();
    for (var answer : answers) {
      heard.add(answer.get());
    }
    assertThat(heard).containsExactlyInAnyOrder(422, 422, 429, 429);
    assertThat(count("core.page_try WHERE what = 'CODE'")).isEqualTo(5);
    visitor.enter(code).then().statusCode(429);
  }

  /** Committed before it is compared, so it counts although the answer never came. */
  @Test
  void aTryCountsWhenTheComparingFails() {
    var code = visitor.code(emails);
    helper.asAdministrator(
        "ALTER TABLE core.page_confirmation ADD CONSTRAINT fails CHECK (false) NOT VALID");
    try {
      visitor.enter(code).then().statusCode(500);
    } finally {
      helper.asAdministrator("ALTER TABLE core.page_confirmation DROP CONSTRAINT fails");
    }
    assertThat(count("core.page_try WHERE what = 'CODE'")).isEqualTo(1);
    // And nothing else of it stayed.
    visitor.enter(code).then().statusCode(204);
  }

  @Test
  void theSameCodeTwiceAtOnceConfirmsOnce() throws Exception {
    var code = visitor.code(emails);
    Callable<Integer> enter = () -> visitor.enter(code).statusCode();
    var answers = helper.whileLocked("SELECT 1 FROM core.page_visit FOR UPDATE", enter, enter);
    assertThat(List.of(answers.getFirst().get(), answers.getLast().get()))
        .containsExactlyInAnyOrder(204, 422);
    assertThat(helper.asAdministrator(CONFIRMED)).hasSize(1);
  }

  // LIMITS

  private static void assertLimit(Response answer) {
    answer.then().statusCode(429).body("code", equalTo("page-codes-limit"));
  }

  private PageVisitor to(PageVisitor one, int number) {
    return one.with("email", "person" + number + "@patient.example");
  }

  @Test
  void aBrowserGetsFiveCodesAnHour() {
    for (var count = 0; count < 5; count++) {
      to(visitor, count).ask().then().statusCode(200);
    }
    // Also for another form, and from another network.
    assertLimit(to(visitor, 5).ask());
    assertLimit(
        to(visitor, 5)
            .with("form", UUID.randomUUID().toString())
            .from(helper.otherAddress())
            .ask());
    to(another(), 6).ask().then().statusCode(200);
    assertThat(count("core.page_try")).isEqualTo(6);
    helper.asAdministrator("UPDATE core.page_try SET made_at = made_at - interval '1 hour'");
    to(visitor, 5).ask().then().statusCode(200);
  }

  /** One code was sent, and so many others were asked for that have only this in common with it. */
  @ParameterizedTest
  @CsvSource({
    "network_hash, 30, true, true",
    "page_hash, 60, false, true",
    "made_at, 300, false, false"
  })
  void aNetworkAPageAndAllPagesHaveTheirOwnLimits(
      String same, int most, boolean otherNetworkGoesOn, boolean otherPageGoesOn) {
    visitor.ask().then().statusCode(200);
    helper.asAdministrator(
        """
        INSERT INTO core.page_try (id, what, browser_hash, network_hash, page_hash, made_at)
        SELECT gen_random_uuid(), 'ASK', sha256(('b' || n)::bytea),
          CASE WHEN '%1$s' = 'network_hash' THEN network_hash ELSE sha256(('n' || n)::bytea) END,
          CASE WHEN '%1$s' = 'page_hash' THEN page_hash ELSE sha256(('p' || n)::bytea) END, made_at
        FROM core.page_try, generate_series(1, %2$d) n\
        """
            .formatted(same, most - 2));
    to(another().from(visitor.network()), 1).ask().then().statusCode(200);
    assertLimit(to(another().from(visitor.network()), 2).ask());
    assertThat(to(another(), 3).ask().statusCode()).isEqualTo(otherNetworkGoesOn ? 200 : 429);
    assertThat(to(PageVisitor.of(both.other(), practices, helper), 4).ask().statusCode())
        .isEqualTo(otherPageGoesOn ? 200 : 429);
    helper.asAdministrator("UPDATE core.page_try SET made_at = made_at - interval '1 hour'");
    to(another().from(visitor.network()), 5).ask().then().statusCode(200);
  }

  @Test
  void twoAtOnceNeverGetMoreThanTheLimit() throws Exception {
    for (var count = 0; count < 4; count++) {
      to(visitor, count).ask().then().statusCode(200);
    }
    Callable<Integer> ask = () -> to(visitor, 9).ask().statusCode();
    var answers = helper.whileLocked("LOCK TABLE core.page_try IN ACCESS EXCLUSIVE MODE", ask, ask);
    assertThat(List.of(answers.getFirst().get(), answers.getLast().get()))
        .containsExactlyInAnyOrder(200, 429);
  }

  /** ADDRESS_LIMIT: nobody hears it, over all pages together. */
  @Test
  void aFourthCodeForAnAddressIsNotSentAndNobodyHearsIt() {
    var usual = everythingIn(visitor.ask());
    another().ask().then().statusCode(200);
    PageVisitor.of(both.other(), practices, helper).ask().then().statusCode(200);
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(3);

    assertThat(everythingIn(another().with("email", " ZOE@Patient.Example ").ask()))
        .isEqualTo(usual);
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(3);
    assertThat(count("core.email WHERE template = 'PAGE_CODE' AND state = 'WAITING'")).isZero();
    // It uses up none of the next hour.
    helper.asAdministrator("UPDATE core.page_try SET made_at = made_at - interval '1 hour'");
    another().code(emails);
  }

  @Test
  void anAddressGetsTenCodesADay() {
    for (var count = 0; count < 10; count++) {
      another().code(emails);
      helper.asAdministrator("UPDATE core.page_try SET made_at = made_at - interval '61 min'");
    }
    SentEmails.clear();
    another().ask().then().statusCode(200);
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    helper.asAdministrator("UPDATE core.page_try SET made_at = made_at - interval '14 hours'");
    another().code(emails);
  }

  @Test
  void twoAtOnceForOneAddressSendNoMoreThanItMayGet() throws Exception {
    another().ask();
    another().ask();
    var one = another();
    var two = another();
    helper.whileLocked(
        "LOCK TABLE core.page_try IN ACCESS EXCLUSIVE MODE",
        () -> one.ask().statusCode(),
        () -> two.ask().statusCode());
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(3);
  }

  /** What is sent and what isn't ask the database the same, in the same order. */
  @Test
  void everyAddressAsksTheDatabaseTheSame() throws Exception {
    var all = new ArrayList<List<String>>();
    for (var count = 0; count < 5; count++) {
      all.add(statementsOfAsking(PageVisitor.ADDRESS));
    }
    all.add(statementsOfAsking("nobody@nowhere.example"));
    all.add(statementsOfAsking("quokka@patient.example"));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(5);
    assertThat(all.getFirst()).hasSizeGreaterThan(15);
    assertThat(all).allSatisfy(one -> assertThat(one).isEqualTo(all.getFirst()));
  }

  private List<String> statementsOfAsking(String address) throws Exception {
    var cookie = another().cookie();
    var token = cookie.substring(cookie.indexOf("=1.") + 3);
    var statements = new ArrayList<String>();
    var recording = new Transactions(RecordedStatements.in(dataSource, statements));
    var asked =
        new PublicPages(recording, new Gate(), () -> true, bodies, new History(clock), clock);
    var visit = asked.find(both.one().publicPage(), token).orElseThrow();
    statements.clear();
    var answer =
        new PageCodes(recording, asked, keys, outbox, clock)
            .ask(
                visit,
                token,
                UUID.randomUUID(),
                address,
                InetAddress.getByName(helper.otherAddress()));
    assertThat(answer).containsInstanceOf(PageCodes.Asked.Done.class);
    return statements;
  }

  /** UNREACHABLE: an address that sent an email back is asked for like any other. */
  @Test
  void anAddressThatIsKnownHasTheUsualAnswer() {
    var usual = everythingIn(another().with("email", "nobody@nowhere.example").ask());
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET patient_email = 'zoe@patient.example', version = version + 1\
        """);
    assertThat(everythingIn(visitor.ask())).isEqualTo(usual);
    assertThat(everythingIn(another().with("email", SignInHelper.EMAIL).ask())).isEqualTo(usual);
  }

  @Test
  void whatCanBeNoAddressIsSaidAndNotCounted() {
    visitor.with("email", "zoe@").ask().then().statusCode(422).body("code", equalTo("email-wrong"));
    assertThat(count("core.page_try")).isZero();
    visitor.send("codes", "{}").then().statusCode(400).body("code", equalTo("bad-request"));
    visitor.send("codes/enter", "{}").then().statusCode(400).body("code", equalTo("bad-request"));
  }

  // ASK_ROBOT, OFF_MEANWHILE

  @Test
  void withoutAnOpenPageNothingIsAvailable() {
    var code = visitor.code(emails);
    var before = count("core.page_try");
    for (var nobody :
        List.of(visitor.in(null), visitor.in(another().cookie().replaceAll(".$", "!")))) {
      for (var answer : List.of(nobody.ask(), nobody.enter(code))) {
        answer.then().statusCode(404).body("code", equalTo("page-not-available"));
      }
    }
    assertThat(count("core.page_try")).isEqualTo(before);
    practices.switchOff(both.one());
    visitor.enter(code).then().statusCode(404).body("code", equalTo("page-not-available"));
    visitor.ask().then().statusCode(404);
  }

  @Test
  void aSuspendedPracticeConfirmsNothingAndSendsNoCode() {
    visitor.ask().then().statusCode(200);
    practices.suspend(both.one());
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    visitor.ask().then().statusCode(404).body("code", equalTo("page-not-available"));
    visitor.enter("000 000").then().statusCode(404).body("code", equalTo("page-not-available"));
  }

  // Others are served first

  /** Two hundred strangers wait, and whoever works goes before all of them. */
  @Test
  void codesOfStrangersWaitBehindTheOthers() {
    visitor.ask().then().statusCode(200);
    helper.asAdministrator(
        """
        INSERT INTO core.email (id, template, about_id, recipient, subject, body, closed_link,
          state, valid_until, due_at, practice_id)
        SELECT gen_random_uuid(), 'PAGE_CODE', gen_random_uuid(), recipient, subject, body,
          closed_link, 'WAITING', valid_until, due_at - interval '1 minute', practice_id
        FROM core.email, generate_series(1, 200) WHERE template = 'PAGE_CODE'\
        """);
    for (var kind : List.of("UPLOAD_CODE", "REPLY_INBOX_CODE")) {
      helper.asAdministrator(
          """
          SET session_replication_role = replica;
          INSERT INTO core.email (id, template, access_code_id, recipient, subject, body,
            closed_link, state, valid_until, due_at, practice_id)
          SELECT gen_random_uuid(), '%s', gen_random_uuid(), %s, subject, body, closed_link,
            'WAITING', valid_until, due_at, practice_id
          FROM core.email WHERE template = 'PAGE_CODE' LIMIT 1;
          SET session_replication_role = DEFAULT\
          """
              .formatted(kind, kind.equals("UPLOAD_CODE") ? "recipient" : "NULL"));
    }
    var due =
        helper.asAdministrator(
            """
            SELECT e.template FROM core.find_due_emails('%s') WITH ORDINALITY d
              JOIN core.email e ON e.id = d.found_id ORDER BY d.ordinality\
            """
                .formatted(clock.instant()));
    assertThat(due).hasSize(100);
    assertThat(due.subList(0, 2)).containsExactlyInAnyOrder("UPLOAD_CODE", "REPLY_INBOX_CODE");
    assertThat(due.subList(2, 100)).containsOnly("PAGE_CODE");
  }

  /** At every limit of the strangers, whoever signs in isn't asked to wait. */
  @Test
  void theLimitsOfStrangersCountForNobodyElse() {
    set("page.codes-of-all-pages-per-hour", 100);
    visitor.ask().then().statusCode(200);
    helper.asAdministrator(
        """
        INSERT INTO core.page_try (id, what, browser_hash, network_hash, page_hash, made_at)
        SELECT gen_random_uuid(), kind, browser_hash, network_hash, page_hash, made_at
        FROM core.page_try, generate_series(1, 300), unnest(ARRAY['ASK', 'CODE']) kind\
        """);
    assertLimit(another().ask());
    var app = helper.account();
    assertThat(helper.signedIn(app)).isNotBlank();
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.network_try UNION ALL SELECT count(*) FROM core.link_try"))
        .containsExactly("0", "1");
  }

  // Locks

  @Test
  void aStrangerNeverWaitsForThePractice() throws SQLException {
    var code = visitor.code(emails);
    helper.whileHeld(
        "SELECT 1 FROM core.practice FOR NO KEY UPDATE",
        () -> {
          visitor.ask().then().statusCode(200);
          visitor.enter(code).then().statusCode(204);
        });
  }

  // What stays

  /** LEFT. Only hashes, and the address in the email until it has left. */
  @Test
  void nothingIsReadableAndTheCleanUpTakesAllOfItAway() {
    var history = helper.history();
    var code = visitor.code(emails);
    assertWrong(visitor.enter(otherThan(code)));
    visitor.enter(code).then().statusCode(204);
    another().ask().then().statusCode(200);
    assertThat(helper.placesOf(PageVisitor.ADDRESS)).containsExactly("core.email.recipient");
    emails.sendDue();
    for (var word :
        List.of(
            PageVisitor.ADDRESS, code, code.replace(" ", ""), "Quillfeather", "Typed Rooms P")) {
      assertThat(helper.placesOf(word)).as(word).isEmpty();
    }
    assertThat(helper.history()).isEqualTo(history);

    clock.forward(Duration.ofHours(2));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    for (var table : List.of("page_code", "page_confirmation", "email")) {
      assertThat(
              helper.asAdministrator(
                  "SELECT 1 FROM core.%s WHERE practice_id = '%s'%s"
                      .formatted(
                          table,
                          both.one().id(),
                          table.equals("email") ? " AND template = 'PAGE_CODE'" : "")))
          .as(table)
          .isEmpty();
    }
    assertThat(count("core.page_try")).isEqualTo(3);
    clock.forward(Duration.ofHours(23));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    assertThat(count("core.page_try")).isZero();
  }
}
