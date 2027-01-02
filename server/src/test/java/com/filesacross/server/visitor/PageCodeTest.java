package com.filesacross.server.visitor;

import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.pages.PageCodes;
import com.filesacross.core.pages.PublicBodies;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.server.testing.PageVisitor;
import com.filesacross.server.testing.RecordedStatements;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.net.InetAddress;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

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
  @Inject Transactions transactions;
  @Inject EmailSender sender;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;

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
    // The answer can have been lost, so it is right again, and confirms nothing more.
    visitor.enter(code).then().statusCode(204);
    assertThat(helper.asAdministrator(CONFIRMED)).hasSize(1);
    // The right one is no try.
    assertThat(count("core.page_try WHERE what = 'CODE'")).isZero();
    // Only for the same address, and not after the signature.
    assertWrong(visitor.with("email", "kim@patient.example").enter(code));
    visitor.sign().then().statusCode(204);
    assertWrong(visitor.enter(code));
    assertThat(count("core.page_try WHERE what = 'CODE'")).isEqualTo(2);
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
    // None of them used it up. What was signed does.
    visitor.enter(code).then().statusCode(204);
    visitor.sign().then().statusCode(204);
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

  /** Somebody reads the form meanwhile, so the page stays open. */
  private void stay(PageVisitor one, int minutes) {
    for (var left = minutes; left > 0; left -= 10) {
      clock.forward(Duration.ofMinutes(Math.min(left, 10)));
      one.check().then().statusCode(200);
    }
  }

  @Test
  void theFifthTryCanBeTheRightOneAndASixthIsNotCompared() {
    // Or the page closes before the hour is over.
    set("signing.longest", 240);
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
    clock.forward(Duration.ofMinutes(5));
    for (var typed : List.of(theirs, otherThan(theirs))) {
      other
          .enter(typed)
          .then()
          .statusCode(429)
          .body("code", equalTo("page-code-blocked"))
          .body("minutes", equalTo(55));
    }
    // Another browser in the same network goes on.
    var third = another().from(visitor.network());
    third.confirm(emails);
    // What is refused doesn't make it longer.
    stay(other, 54);
    clock.forward(Duration.ofSeconds(30));
    other.enter(theirs).then().statusCode(429).body("minutes", equalTo(1));
    clock.forward(Duration.ofSeconds(31));
    other.confirm(emails);
  }

  @Test
  void afterAnHourTheSameBrowserCanTryAgain() {
    for (var count = 0; count < 5; count++) {
      assertWrong(visitor.enter("000 000"));
    }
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
        .containsExactly(204, 204);
    assertThat(helper.asAdministrator(CONFIRMED)).hasSize(1);
    assertThat(count("core.page_try WHERE what = 'CODE'")).isZero();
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

  /**
   * One code was sent, and so many others were asked for that have only this in common with it.
   * Each limit is the one that the Super Admin chose, or else the usual one.
   */
  @ParameterizedTest
  @CsvSource({
    "network_hash, , 30, true, true",
    "network_hash, page.codes-per-network-per-hour, 10, true, true",
    "page_hash, , 60, false, true",
    "page_hash, page.codes-per-page-per-hour, 20, false, true",
    "made_at, , 300, false, false",
    "made_at, page.codes-of-all-pages-per-hour, 100, false, false"
  })
  void aNetworkAPageAndAllPagesHaveTheirOwnLimits(
      String same, String key, int most, boolean otherNetworkGoesOn, boolean otherPageGoesOn) {
    if (key != null) {
      set(key, most);
    }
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

  /** One customer can have all the networks of IPv6 that begin with the same 48 bits. */
  @ParameterizedTest
  @CsvSource({", 90", "page.codes-per-wide-network-per-hour, 30"})
  void aWideNetworkHasALimitOfItsOwn(String key, int most) {
    if (key != null) {
      set(key, most);
    }
    visitor.from("2001:db8:1:1::1").ask().then().statusCode(200);
    helper.asAdministrator(
        """
        INSERT INTO core.page_try (id, what, browser_hash, network_hash, wide_network_hash,
          page_hash, made_at)
        SELECT gen_random_uuid(), 'ASK', sha256(('b' || n)::bytea), sha256(('n' || n)::bytea),
          wide_network_hash, sha256(('p' || n)::bytea), made_at
        FROM core.page_try, generate_series(1, %d) n\
        """
            .formatted(most - 2));
    to(another().from("2001:db8:1:2::1"), 1).ask().then().statusCode(200);
    assertLimit(to(another().from("2001:db8:1:3::1"), 2).ask());
    to(another().from("2001:db8:2:1::1"), 3).ask().then().statusCode(200);
    to(another(), 4).ask().then().statusCode(200);
  }

  @ParameterizedTest
  @CsvSource({", 60", "page.wrong-codes-per-wide-network, 20"})
  void aWideNetworkHasItsOwnLimitOfWrongCodes(String key, int most) {
    if (key != null) {
      set(key, most);
    }
    assertWrong(visitor.from("2001:db8:1:1::1").enter("000 000"));
    helper.asAdministrator(
        """
        INSERT INTO core.page_try (id, what, browser_hash, network_hash, wide_network_hash,
          page_hash, made_at)
        SELECT gen_random_uuid(), 'CODE', sha256(('b' || n)::bytea), sha256(('n' || n)::bytea),
          wide_network_hash, page_hash, made_at
        FROM core.page_try, generate_series(1, %d) n\
        """
            .formatted(most - 2));
    assertWrong(another().from("2001:db8:1:2::1").enter("000 000"));
    another().from("2001:db8:1:3::1").enter("000 000").then().statusCode(429);
    assertWrong(another().from("2001:db8:2:1::1").enter("000 000"));
  }

  /** The smallest value that the Super Admin can choose. */
  @ParameterizedTest
  @CsvSource({
    "page.codes-per-browser-per-hour, 3",
    "page.codes-per-address-per-hour, 1",
    "page.codes-per-address-per-day, 3",
    "page.wrong-codes-per-browser, 3",
    "page.wrong-codes-per-network, 10"
  })
  void theOtherLimitsFollowTheSettingsToo(String key, int most) {
    set(key, most);
    for (var count = 0; count < most; count++) {
      switch (key) {
        case "page.codes-per-browser-per-hour" -> to(visitor, count).ask().then().statusCode(200);
        case "page.wrong-codes-per-browser" -> assertWrong(visitor.enter("000 000"));
        case "page.wrong-codes-per-network" ->
            assertWrong(another().from(visitor.network()).enter("000 000"));
        default -> {
          another().code(emails);
          if (key.endsWith("per-day")) {
            helper.asAdministrator(
                "UPDATE core.page_try SET made_at = made_at - interval '61 minutes'");
          }
        }
      }
    }
    switch (key) {
      case "page.codes-per-browser-per-hour" -> assertLimit(to(visitor, most).ask());
      case "page.wrong-codes-per-browser", "page.wrong-codes-per-network" ->
          visitor.enter("000 000").then().statusCode(429);
      default -> {
        another().ask().then().statusCode(200);
        emails.sendDue();
        assertThat(SentEmails.all()).hasSize(most);
      }
    }
  }

  @Test
  void howLongACodeWorksAndABlockLastsCanBeChosen() {
    set("page.code-life", 5);
    set("page.wrong-codes-block", 30);
    visitor.ask().then().statusCode(200).body("minutes", equalTo(5));
    emails.sendDue();
    var code = SentEmails.codeIn(SentEmails.all().getFirst());
    clock.forward(Duration.ofMinutes(5));
    for (var count = 0; count < 5; count++) {
      assertWrong(visitor.enter(code));
    }
    visitor.enter(code).then().statusCode(429).body("minutes", equalTo(30));
    stay(visitor, 30);
    visitor.confirm(emails);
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

  /** What stands after a plus sign leads to the same person, so it brings no more codes. */
  @Test
  void aPlusSignMakesNoOtherAddressForTheLimit() {
    var typed =
        List.of("zoe@patient.example", "zoe+one@patient.example", "zoe+two@patient.example");
    for (var email : typed) {
      another().with("email", email).ask().then().statusCode(200);
    }
    emails.sendDue();
    // Each goes where it was typed.
    assertThat(SentEmails.all()).extracting(Email::to).containsExactlyInAnyOrderElementsOf(typed);
    another().with("email", "zoe+three@patient.example").ask().then().statusCode(200);
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(3);
    another().with("email", "zoes@patient.example").ask().then().statusCode(200);
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(4);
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

  /** Whatever is wrong with a code, comparing it is the same work. */
  @Test
  void everyWrongCodeAsksTheDatabaseTheSame() throws Exception {
    var open = another();
    var code = open.code(emails);
    var signed = another().with("email", "signed@patient.example");
    var used = signed.code(emails);
    signed.enter(used).then().statusCode(204);
    signed.sign().then().statusCode(204);
    var late = another().with("email", "late@patient.example");
    var lateCode = late.code(emails);
    helper.asAdministrator(
        """
        UPDATE core.page_code SET made_at = made_at - interval '10 minutes', ends_at = '%s'
        WHERE form_id = '%s'\
        """
            .formatted(clock.instant(), late.id()));
    var all = new ArrayList<List<String>>();
    all.add(statementsOfEntering(open, otherThan(code)));
    all.add(statementsOfEntering(open.with("email", "kim@patient.example"), code));
    all.add(statementsOfEntering(open.in(another().cookie()), code));
    all.add(statementsOfEntering(signed, used));
    all.add(statementsOfEntering(late, lateCode));
    assertThat(all.getFirst()).hasSizeGreaterThan(8);
    assertThat(all).allSatisfy(one -> assertThat(one).isEqualTo(all.getFirst()));
  }

  private static String tokenIn(PageVisitor one) {
    return one.cookie().substring(one.cookie().indexOf("=1.") + 3);
  }

  private PublicPages pagesWith(Transactions recording, boolean areOpen) {
    return new PublicPages(recording, new Gate(), () -> areOpen, bodies, new History(clock), clock);
  }

  private List<String> statementsOfEntering(PageVisitor one, String code) throws Exception {
    var statements = new ArrayList<String>();
    var recording = new Transactions(RecordedStatements.in(dataSource, statements));
    var asked = pagesWith(recording, true);
    var visit = asked.find(both.one().publicPage(), tokenIn(one)).orElseThrow();
    statements.clear();
    assertThat(
            new PageCodes(recording, asked, keys, outbox, clock)
                .enter(
                    visit,
                    tokenIn(one),
                    UUID.fromString(one.id()),
                    one.address(),
                    code,
                    InetAddress.getByName(one.network())))
        .containsInstanceOf(PageCodes.Entered.Wrong.class);
    return statements;
  }

  private List<String> statementsOfAsking(String address) throws Exception {
    var token = tokenIn(another());
    var statements = new ArrayList<String>();
    var recording = new Transactions(RecordedStatements.in(dataSource, statements));
    var asked = pagesWith(recording, true);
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

  /** UNREACHABLE: nobody hears that an email came back, and the next one leaves like the first. */
  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"RETURNED", "NO_MAILBOX", "COMPLAINT", "NOT_TRIED"})
  void anAddressThatSentACodeBackIsAskedForLikeAnyOther(EmailReports.Kind kind) {
    another().code(emails);
    var reports = new ArrayList<EmailReports.Report>();
    reports.add(
        new EmailReports.Report(
            helper
                .asAdministrator("SELECT message_id FROM core.email WHERE template = 'PAGE_CODE'")
                .getFirst(),
            kind,
            "receipt"));
    var usual = everythingIn(another().with("email", "nobody@nowhere.example").ask());
    var before = helper.history();
    var given =
        new EmailReports() {
          @Override
          public List<Report> next() {
            return List.copyOf(reports);
          }

          @Override
          public void remove(Report report) {
            reports.remove(report);
          }
        };
    new EmailWorker(transactions, outbox, sender, given, from, links, modules, gate, clock)
        .readReports();
    assertThat(reports).isEmpty();
    assertThat(helper.history()).isEqualTo(before);
    assertThat(everythingIn(visitor.ask())).isEqualTo(usual);
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).extracting(Email::to).contains(PageVisitor.ADDRESS);
  }

  /** A server that got a new key still knows what was made with the one before. */
  @Test
  void aNewKeyOfTheServerForgetsNothing() {
    var code = visitor.code(emails);
    another().ask().then().statusCode(200);
    another().ask().then().statusCode(200);
    var newer = new LinkKeys(2, "another", "dev-only-link-key");
    var codes = new PageCodes(transactions, pages, newer, outbox, clock);
    var visit = pages.find(both.one().publicPage(), tokenIn(visitor)).orElseThrow();
    var form = UUID.fromString(visitor.id());
    var here = InetAddress.getLoopbackAddress();
    // It is the fourth one within the hour.
    assertThat(codes.ask(visit, tokenIn(visitor), form, PageVisitor.ADDRESS, here))
        .containsInstanceOf(PageCodes.Asked.Done.class);
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(codes.enter(visit, tokenIn(visitor), form, PageVisitor.ADDRESS, code, here))
        .containsInstanceOf(PageCodes.Entered.Right.class);
    for (var key : List.of(newer, new LinkKeys(3, "third", "another"))) {
      var known =
          transactions.<Boolean>run(
              PracticeScope.of(both.one().id()),
              connection ->
                  new PageCodes(transactions, pages, key, outbox, clock)
                      .confirmation(
                          connection,
                          visit.id(),
                          form,
                          EmailAddress.of(PageVisitor.ADDRESS).orElseThrow(),
                          false)
                      .isPresent());
      assertThat(known).isTrue();
    }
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

  private enum Reason {
    NO_COOKIE,
    OTHER_PAGE,
    INVENTED_PAGE,
    OFF,
    SUSPENDED,
    NO_NEW_REQUESTS,
    NEVER_CHECKED,
    OVER
  }

  /** ASK_ROBOT: whatever the reason, all three answer as if there were no such page. */
  @ParameterizedTest
  @EnumSource(Reason.class)
  void allThreeAnswerLikeAnInventedAddress(Reason reason) {
    var one = visitor;
    var page = both.one().publicPage();
    switch (reason) {
      case NO_COOKIE -> one = visitor.in(null);
      case OTHER_PAGE -> one = visitor.in(practices.openPage(both.other()));
      case INVENTED_PAGE -> page = UUID.randomUUID();
      case OFF -> helper.asAdministrator("UPDATE core.public_page SET is_on = false");
      case SUSPENDED -> practices.suspend(both.one());
      case NO_NEW_REQUESTS -> practices.switchOff(both.one());
      case NEVER_CHECKED -> helper.asAdministrator("DELETE FROM core.practice_check");
      case OVER -> clock.forward(Duration.ofHours(25));
    }
    var invented = everythingIn(visitor.post("open", Map.of("address", "nobody-has-this-one")));
    var bodies =
        Map.of(
            "codes", Map.of("form", one.id(), "email", one.address()),
            "codes/enter", Map.of("form", one.id(), "email", one.address(), "code", "000000"),
            "signature", one.signature("0".repeat(64)));
    for (var what : bodies.keySet()) {
      for (var body : List.of(bodies.get(what), Map.of())) {
        assertThat(everythingIn(one.post(page + "/" + what, body))).as(what).isEqualTo(invented);
      }
    }
    assertThat(count("core.page_try")).isZero();
  }

  /** As in production: a visit that was open when the server closed its pages gets nothing. */
  @Test
  void aServerWithoutPublicPagesSendsAndConfirmsNothing() {
    var code = visitor.code(emails);
    visitor.ask().then().statusCode(200);
    var visit = pages.find(both.one().publicPage(), tokenIn(visitor)).orElseThrow();
    var closed = pagesWith(transactions, false);
    var codes = new PageCodes(transactions, closed, keys, outbox, clock);
    var form = UUID.fromString(visitor.id());
    var here = InetAddress.getLoopbackAddress();
    assertThat(codes.ask(visit, tokenIn(visitor), form, PageVisitor.ADDRESS, here)).isEmpty();
    assertThat(codes.enter(visit, tokenIn(visitor), form, PageVisitor.ADDRESS, code, here))
        .isEmpty();
    assertThat(helper.asAdministrator(CONFIRMED)).isEmpty();
    assertThat(helper.asAdministrator(CODES)).hasSize(2);
  }

  /** Nobody could type it any more. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCodeLeavesOnlyWhileThePageIsOn(boolean isOnAgain) {
    visitor.ask().then().statusCode(200);
    helper.asAdministrator("UPDATE core.public_page SET is_on = false");
    if (isOnAgain) {
      helper.asAdministrator("UPDATE core.public_page SET is_on = true");
    }
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(isOnAgain ? 1 : 0);
    assertThat(count("core.email WHERE template = 'PAGE_CODE' AND state = 'WAITING'")).isZero();
  }

  @Test
  void aSuspendedPracticeConfirmsNothingAndSendsNoCode() {
    visitor.ask().then().statusCode(200);
    practices.suspend(both.one());
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    // It ends, and doesn't wait until the suspension does.
    assertThat(count("core.email WHERE template = 'PAGE_CODE' AND state = 'WAITING'")).isZero();
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    practices.suspend(both.one());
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
          SELECT gen_random_uuid(), '%s', gen_random_uuid(), recipient, subject, body,
            closed_link, 'WAITING', valid_until, due_at, practice_id
          FROM core.email WHERE template = 'PAGE_CODE' LIMIT 1;
          SET session_replication_role = DEFAULT\
          """
              .formatted(kind));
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

  /** Somebody waits for it with the page open, and for other emails nobody does. */
  @Test
  void aCodeGoesBeforeEmailsThatNobodyWaitsFor() {
    visitor.ask().then().statusCode(200);
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO core.email (id, template, about_id, recipient, subject, body, state,
          valid_until, due_at, practice_id, sender_name, reply_to)
        SELECT gen_random_uuid(), 'PAGE_FORM_SIGNED', gen_random_uuid(), recipient, subject, body,
          'WAITING', valid_until, due_at - interval '1 minute', practice_id,
          'Invented Clinic', 'replies@clinic.example'
        FROM core.email WHERE template = 'PAGE_CODE';
        SET session_replication_role = DEFAULT\
        """);
    assertThat(
            helper.asAdministrator(
                """
                SELECT e.template FROM core.find_due_emails('%s') WITH ORDINALITY d
                  JOIN core.email e ON e.id = d.found_id ORDER BY d.ordinality\
                """
                    .formatted(clock.instant())))
        .containsExactly("PAGE_CODE", "PAGE_FORM_SIGNED");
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
    visitor.enter("000 000").then().statusCode(429);
    helper.asAdministrator(
        """
        INSERT INTO core.email (id, template, about_id, recipient, subject, body, closed_link,
          state, valid_until, due_at, practice_id)
        SELECT gen_random_uuid(), 'PAGE_CODE', gen_random_uuid(), recipient, subject, body,
          closed_link, 'WAITING', valid_until, due_at, practice_id
        FROM core.email, generate_series(1, 200) WHERE template = 'PAGE_CODE'\
        """);

    // Each from the same internet connection.
    var app = helper.account();
    helper
        .signInFrom(
            visitor.network(),
            SignInHelper.EMAIL,
            SignInHelper.PASSWORD,
            app.codeAt(clock.instant()))
        .then()
        .statusCode(204);
    practices.openLink(both.one());
    SentEmails.clear();
    on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("X-Forwarded-For", visitor.network())
        .contentType("application/json")
        .body(Map.of("token", practices.linkTokenOf(both.one()), "codesSent", 0))
        .post("/api/visitor/links/%s/code".formatted(both.one().link()))
        .then()
        .statusCode(200)
        .body("codeSent", equalTo(true));
    emails.sendDue();
    assertThat(SentEmails.all())
        .extracting(Email::to)
        .contains(
            helper
                .asAdministrator(
                    "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                        .formatted(both.one().directoryEntry()))
                .getFirst());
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
    for (var word : List.of(PageVisitor.ADDRESS, code, "Quillfeather", "Typed Rooms P")) {
      assertThat(helper.placesOf(word)).as(word).isEmpty();
    }
    assertThat(helper.placesOfDigits(code.replace(" ", ""))).isEmpty();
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
    // One address gets so many codes a day, so it is counted for all of a day.
    clock.forward(Duration.ofHours(22).minusMinutes(1));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    assertThat(count("core.page_try")).isEqualTo(3);
    clock.forward(Duration.ofMinutes(2));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    assertThat(count("core.page_try")).isZero();
  }
}
