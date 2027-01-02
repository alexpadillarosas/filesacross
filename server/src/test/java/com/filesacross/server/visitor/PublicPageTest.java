package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.PAGE_VISIT;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static com.filesacross.server.testing.Sites.on;
import static com.filesacross.server.testing.TwoPractices.pageAddressOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.pages.PublicBodies;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a stranger gets from the public page of a practice (Story 7.2). */
@ServerTest
class PublicPageTest {

  private static final String OPEN = "/api/visitor/public-pages/open";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject DataSource dataSource;
  @Inject PublicPages pages;
  @Inject PublicBodies bodies;
  @Inject CleanUp cleanUp;

  private Both both;

  @BeforeEach
  void oneIsOn() {
    helper.startEmpty();
    both = practices.add();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    switchOn(both.one());
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private void switchOn(Practice practice) {
    helper.asAdministrator(
        "UPDATE core.public_page SET is_on = true WHERE id = '%s'"
            .formatted(practice.publicPage()));
    helper.asAdministrator("DELETE FROM core.page_visit");
  }

  // What a browser sends

  private Response open(String address, String cookie) {
    var request =
        on(VISITOR_HOST)
            .header("Origin", VISITOR_ORIGIN)
            .header("X-Forwarded-For", helper.otherAddress())
            .contentType("application/json")
            .body(Map.of("address", address));
    return (cookie == null ? request : request.header("Cookie", cookie)).post(OPEN);
  }

  private Response goOn(Object page, String cookie) {
    var request =
        on(VISITOR_HOST)
            .header("Origin", VISITOR_ORIGIN)
            .header("X-Forwarded-For", helper.otherAddress())
            .contentType("application/json");
    return (cookie == null ? request : request.header("Cookie", cookie))
        .post("/api/visitor/public-pages/%s/continue".formatted(page));
  }

  private static String cookieOf(Response opened) {
    opened.then().statusCode(200);
    var cookies = opened.getHeaders().getValues("Set-Cookie");
    assertThat(cookies).hasSize(1);
    var cookie = cookies.getFirst();
    assertThat(cookie)
        .matches(
            PAGE_VISIT
                + opened.jsonPath().getString("page")
                + "=\\d{10}\\.[A-Za-z0-9_-]{43}; Path=/; Secure; HttpOnly; SameSite=Strict");
    var value = cookie.substring(0, cookie.indexOf(';'));
    remember(tokenIn(value));
    return value;
  }

  private static String tokenIn(String cookie) {
    return cookie.substring(cookie.lastIndexOf('.') + 1);
  }

  /** As a browser would have it whose visitor typed the secret there. */
  private static String prepared(Practice practice, String token) {
    return PAGE_VISIT + practice.publicPage() + "=1." + token;
  }

  private String visitId() {
    return helper.asAdministrator("SELECT id FROM core.page_visit").getFirst();
  }

  /** Everything that a browser gets, byte for byte. */
  private static String everythingIn(Response answer) {
    var all = new StringBuilder(answer.statusLine()).append('\n');
    answer.getHeaders().asList().stream()
        .filter(header -> !header.getName().equalsIgnoreCase("Date"))
        .forEach(header -> all.append(header).append('\n'));
    return all.append(answer.asString()).toString();
  }

  private static void assertNotAvailable(Response answer) {
    answer.then().statusCode(404).body("code", equalTo("page-not-available"));
    assertThat(answer.getHeaders().getValues("Set-Cookie")).isEmpty();
  }

  private String visits() {
    return helper.asAdministrator("SELECT count(*) FROM core.page_visit").getFirst();
  }

  // SHOWN, TYPED

  @Test
  void anybodySeesOnlyTheCheckedNameAndNumberAndTheColour() {
    helper.asAdministrator("UPDATE core.practice SET colour = '#123456'");
    var answer = open(pageAddressOf(both.one()), null);
    cookieOf(answer);
    assertThat(answer.jsonPath().getMap("$"))
        .isEqualTo(
            Map.of(
                "page",
                both.one().publicPage().toString(),
                "visit",
                visitId(),
                "name",
                both.one().name(),
                "phone",
                "(02) 5550 1199",
                "colour",
                "#123456",
                "mostOldPractices",
                10,
                "codesPerHour",
                3,
                "secondsLeft",
                1800,
                "secondsUntilWarning",
                1740,
                "canStay",
                true));
    assertThat(answer.getHeader("Cache-Control")).contains("no-store");
  }

  @Test
  void capitalsOpenThePageAsSmallLettersDo() {
    cookieOf(open(pageAddressOf(both.one()).toUpperCase(java.util.Locale.ROOT), null));
  }

  /** Nobody else can ever get an address like it, so a mistake of the eye opens the page too. */
  @Test
  void whatLooksLikeTheAddressOpensThePage() {
    helper.asAdministrator(
        """
        INSERT INTO core.public_page_address (address, page_id, added_at, added_by, practice_id)
        VALUES ('corner-moon-clinic', '%s', now(), gen_random_uuid(), '%s')\
        """
            .formatted(both.one().publicPage(), both.one().id()));
    for (var typed :
        List.of(
            "cornermoonclinic",
            "corner-m00n-clinic",
            "comer-moon-c1inic",
            "CORNER-MOON-CLINIC",
            "c-o-r-n-e-r-moon-clinic")) {
      open(typed, null)
          .then()
          .statusCode(200)
          .body("page", equalTo(both.one().publicPage().toString()));
    }
    assertNotAvailable(open("corner-moon-clinics", null));
  }

  /** CHECK_ENDED: until the new number is checked, visitors see the old one. */
  @Test
  void aNumberThatNobodyCheckedIsNeverShown() {
    helper.asAdministrator(
        """
        UPDATE core.practice SET phone = '0255507777', name = 'Renamed Practice',
          identity_version = identity_version + 1 WHERE id = '%s'\
        """
            .formatted(both.one().id()));
    var opened = open(pageAddressOf(both.one()), null);
    var cookie = cookieOf(opened);
    opened.then().body("phone", equalTo("(02) 5550 1199")).body("name", equalTo(both.one().name()));

    helper.asAdministrator("DELETE FROM core.reply_inbox");
    clock.forward(Duration.ofMinutes(1));
    practices.checkCompletely(both.one(), "0255507777");
    for (var answer :
        List.of(open(pageAddressOf(both.one()), null), goOn(both.one().publicPage(), cookie))) {
      answer
          .then()
          .statusCode(200)
          .body("phone", equalTo("(02) 5550 7777"))
          .body("name", equalTo("Renamed Practice"));
    }
  }

  @Test
  void bothAddressesOpenTheSamePage() {
    helper.asAdministrator(
        """
        INSERT INTO core.public_page_address (address, page_id, added_at, added_by, practice_id)
        VALUES ('another-one', '%s', now(), gen_random_uuid(), '%s')\
        """
            .formatted(both.one().publicPage(), both.one().id()));
    for (var address : List.of("another-one", pageAddressOf(both.one()))) {
      open(address, null)
          .then()
          .statusCode(200)
          .body("page", equalTo(both.one().publicPage().toString()));
    }
  }

  // NOT_AVAILABLE

  /** Why a page can't be used. */
  enum Reason {
    OFF,
    SUSPENDED,
    NO_NEW_REQUESTS,
    NEVER_CHECKED,
    OFF_AND_SUSPENDED,
    INVENTED
  }

  /**
   * @return the address to try
   */
  private String makeUnavailable(Reason reason) {
    var practice = both.one();
    switch (reason) {
      case OFF -> helper.asAdministrator("UPDATE core.public_page SET is_on = false");
      case SUSPENDED -> practices.suspend(practice);
      case NO_NEW_REQUESTS -> practices.switchOff(practice);
      case NEVER_CHECKED -> helper.asAdministrator("DELETE FROM core.practice_check");
      case OFF_AND_SUSPENDED -> {
        helper.asAdministrator("UPDATE core.public_page SET is_on = false");
        practices.suspend(practice);
      }
      case INVENTED -> {
        return "nobody-has-this-one";
      }
    }
    return pageAddressOf(practice);
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void everyReasonHasTheAnswerOfAnInventedAddress(Reason reason) {
    var opened = open(pageAddressOf(both.one()), null);
    var cookie = cookieOf(opened);
    var invented = everythingIn(open("nobody-has-that-one-either", null));
    var inventedLater = everythingIn(goOn(UUID.randomUUID(), cookie));
    var before = visits();

    var address = makeUnavailable(reason);
    var answer = open(address, null);
    assertNotAvailable(answer);
    assertThat(everythingIn(answer)).isEqualTo(invented);
    // Also for a browser that had it open.
    assertThat(everythingIn(open(address, cookie))).isEqualTo(invented);
    assertThat(everythingIn(open(address.replace("-", "").replace('i', '1'), null)))
        .isEqualTo(invented);
    assertThat(visits()).isEqualTo(before);

    if (reason != Reason.INVENTED) {
      var later = goOn(both.one().publicPage(), cookie);
      assertNotAvailable(later);
      assertThat(everythingIn(later)).isEqualTo(inventedLater).isEqualTo(invented);
    }
  }

  /** For every reason, the same statements. */
  @Test
  void everyReasonAsksTheDatabaseTheSame() {
    var cookie = cookieOf(open(pageAddressOf(both.one()), null));
    var token = tokenIn(cookie);
    var toOpen = new ArrayList<List<String>>();
    var toGoOn = new ArrayList<List<String>>();
    for (var reason : Reason.values()) {
      oneIsOn();
      helper.asAdministrator(
          """
          INSERT INTO core.page_visit (id, page_id, token_hash, started_at, ends_at, practice_id)
          VALUES (gen_random_uuid(), '%s', sha256('%s'), '%s', '%s', '%s')\
          """
              .formatted(
                  both.one().publicPage(),
                  token,
                  clock.instant(),
                  clock.instant().plus(Duration.ofMinutes(30)),
                  both.one().id()));
      var address = makeUnavailable(reason);
      var page = reason == Reason.INVENTED ? UUID.randomUUID() : both.one().publicPage();
      toOpen.add(statementsOf(true, asking -> asking.open(address, _ -> token).isEmpty()));
      toGoOn.add(statementsOf(true, asking -> asking.find(page, token).isEmpty()));
    }
    oneIsOn();
    toOpen.add(
        statementsOf(
            false, asking -> asking.open(pageAddressOf(both.one()), _ -> token).isEmpty()));
    toGoOn.add(
        statementsOf(false, asking -> asking.find(both.one().publicPage(), token).isEmpty()));
    assertThat(toOpen.getFirst()).hasSizeGreaterThan(5);
    assertThat(toOpen).allSatisfy(one -> assertThat(one).isEqualTo(toOpen.getFirst()));
    assertThat(toGoOn.getFirst()).hasSizeGreaterThan(5);
    assertThat(toGoOn).allSatisfy(one -> assertThat(one).isEqualTo(toGoOn.getFirst()));
  }

  /** CLOSED: what is on in the database isn't available, and nothing is different. */
  @Test
  void aServerWithoutPublicPagesOpensNone() {
    var address = pageAddressOf(both.one());
    assertThat(pages.open(address, _ -> null)).isPresent();
    var closed =
        new PublicPages(transactions, new Gate(), () -> false, bodies, new History(clock), clock);
    assertThat(closed.open(address, _ -> null)).isEmpty();
    var token = pages.open(address, _ -> null).orElseThrow().token();
    assertThat(pages.find(both.one().publicPage(), token)).isPresent();
    assertThat(closed.find(both.one().publicPage(), token)).isEmpty();
  }

  private interface Asking {
    boolean isRefusedBy(PublicPages asked);
  }

  /** What is prepared for the database, in this order. */
  private List<String> statementsOf(boolean isOpen, Asking asking) {
    var statements = new ArrayList<String>();
    var recording = new Transactions(recordingIn(statements));
    var asked =
        new PublicPages(recording, new Gate(), () -> isOpen, bodies, new History(clock), clock);
    assertThat(asking.isRefusedBy(asked)).isTrue();
    return statements;
  }

  private DataSource recordingIn(List<String> statements) {
    return wrapping(
        DataSource.class,
        dataSource,
        (call, result) ->
            result instanceof Connection connection
                ? wrapping(
                    Connection.class,
                    connection,
                    (asked, answer) -> {
                      if (asked.startsWith("prepareStatement ")) {
                        statements.add(asked);
                      }
                      return answer;
                    })
                : result);
  }

  private static <T> T wrapping(Class<T> type, T real, BiFunction<String, Object, Object> after) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> {
              try {
                var first = arguments == null || arguments.length == 0 ? "" : arguments[0];
                return after.apply(method.getName() + " " + first, method.invoke(real, arguments));
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
            }));
  }

  /** The shape is public, so these are refused at once, with the same answer. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "ab",
        "two--hyphens",
        "-first",
        "last-",
        "with space",
        "slash/",
        "caf\u00e9-practice",
        "12345",
        "a/../../b",
        "%61bc",
        "' OR true --"
      })
  void whatCanBeNoAddressHasTheSameAnswer(String typed) {
    assertThat(everythingIn(open(typed, null)))
        .isEqualTo(everythingIn(open("nobody-has-this-one", null)));
    assertNotAvailable(open("a".repeat(1_000), null));
  }

  @Test
  void aRequestWithoutAnAddressIsABadOne() {
    on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .contentType("application/json")
        .body("{}")
        .post(OPEN)
        .then()
        .statusCode(400)
        .body("code", equalTo("bad-request"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"invented", "00000000-0000-0000-0000-000000000000", "%20"})
  void whatIsNoPageHasTheSameAnswerToo(String page) {
    var cookie = cookieOf(open(pageAddressOf(both.one()), null));
    assertThat(everythingIn(goOn(page, cookie)))
        .isEqualTo(everythingIn(open("nobody-has-this-one", null)));
  }

  // The visit

  /** OFF_MEANWHILE: nothing has to end the visit. */
  @Test
  void aPageThatWasSwitchedOffStopsAtItsNextUse() {
    var cookie = cookieOf(open(pageAddressOf(both.one()), null));
    goOn(both.one().publicPage(), cookie).then().statusCode(200);
    helper.asAdministrator("UPDATE core.public_page SET is_on = false");
    assertNotAvailable(goOn(both.one().publicPage(), cookie));
    helper.asAdministrator("UPDATE core.public_page SET is_on = true");
    goOn(both.one().publicPage(), cookie).then().statusCode(200);
  }

  /** IDLE: 30 minutes after the last use. */
  @Test
  void aVisitEndsWithoutActivityAndTheNextOneIsNew() {
    var address = pageAddressOf(both.one());
    var cookie = cookieOf(open(address, null));
    var first = visitId();
    clock.forward(Duration.ofMinutes(29));
    goOn(both.one().publicPage(), cookie)
        .then()
        .statusCode(200)
        .body("secondsLeft", equalTo(1800))
        .body("secondsUntilWarning", equalTo(1740))
        .body("canStay", equalTo(true));
    clock.forward(Duration.ofMinutes(30));
    assertNotAvailable(goOn(both.one().publicPage(), cookie));
    var next = cookieOf(open(address, cookie));
    assertThat(next).isNotEqualTo(cookie);
    assertThat(visits()).isEqualTo("1");
    assertThat(visitId()).isNotEqualTo(first);
    assertNotAvailable(goOn(both.one().publicPage(), cookie));
    goOn(both.one().publicPage(), next).then().statusCode(200);
  }

  /** However much somebody does, a visit ends an hour after it began, as a form does. */
  @Test
  void aVisitHasALongestTimeAndThenBeginsAgain() {
    var address = pageAddressOf(both.one());
    var page = both.one().publicPage();
    var cookie = cookieOf(open(address, null));
    var first = visitId();
    clock.forward(Duration.ofMinutes(25));
    goOn(page, cookie)
        .then()
        .statusCode(200)
        .body("secondsLeft", equalTo(1800))
        .body("canStay", equalTo(true));
    clock.forward(Duration.ofMinutes(25));
    goOn(page, cookie)
        .then()
        .statusCode(200)
        .body("secondsLeft", equalTo(600))
        .body("secondsUntilWarning", equalTo(540))
        .body("canStay", equalTo(false));
    // Opening it again makes it no longer.
    clock.forward(Duration.ofMinutes(9).plusSeconds(30));
    var again = open(address, cookie);
    again
        .then()
        .body("secondsLeft", equalTo(30))
        .body("secondsUntilWarning", equalTo(0))
        .body("canStay", equalTo(false));
    cookie = cookieOf(again);
    assertThat(visitId()).isEqualTo(first);
    clock.forward(Duration.ofSeconds(30));
    assertNotAvailable(goOn(page, cookie));
    var next = open(address, cookie);
    next.then().body("secondsLeft", equalTo(1800)).body("canStay", equalTo(true));
    goOn(page, cookieOf(next)).then().statusCode(200);
    assertThat(visits()).isEqualTo("1");
    assertThat(visitId()).isNotEqualTo(first);
  }

  /** Another setting for forms counts here too, also before the clean-up has shortened anything. */
  @Test
  void theLongestTimeIsThatOfForms() {
    var cookie = cookieOf(open(pageAddressOf(both.one()), null));
    helper.asAdministrator("INSERT INTO core.setting VALUES ('signing.longest', 30)");
    clock.forward(Duration.ofMinutes(20));
    goOn(both.one().publicPage(), cookie)
        .then()
        .statusCode(200)
        .body("secondsLeft", equalTo(600))
        .body("canStay", equalTo(false));
    helper.asAdministrator("UPDATE core.setting SET value = 15");
    assertNotAvailable(goOn(both.one().publicPage(), cookie));
  }

  /** The visit goes on, and whoever knows the secret from before has nothing. */
  @Test
  void eachOpeningHasItsOwnSecret() {
    var page = both.one().publicPage();
    var before = cookieOf(open(pageAddressOf(both.one()), null));
    var first = visitId();
    var now = cookieOf(open(pageAddressOf(both.one()), before));
    assertThat(tokenIn(now)).isNotEqualTo(tokenIn(before));
    assertThat(visits()).isEqualTo("1");
    assertThat(visitId()).isEqualTo(first);
    assertNotAvailable(goOn(page, before));
    goOn(page, now).then().statusCode(200);
    // Nor does opening with it lead into the visit of the other one.
    var later = cookieOf(open(pageAddressOf(both.one()), before));
    assertThat(visits()).isEqualTo("2");
    goOn(page, later).then().statusCode(200);
    goOn(page, now).then().statusCode(200);
  }

  /** Two windows of one browser with the same page. They share its cookie, and so both go on. */
  @Test
  void twoWindowsWithTheSamePageGoOn() throws Exception {
    var page = both.one().publicPage();
    var address = pageAddressOf(both.one());
    var first = cookieOf(open(address, null));
    var second = cookieOf(open(address, first));
    for (var window = 0; window < 2; window++) {
      goOn(page, second).then().statusCode(200);
    }
    // Both open it at the same moment. Whichever answer the browser keeps, it works.
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.page_visit FOR UPDATE",
            () -> open(address, second),
            () -> open(address, second));
    for (var answer : answers) {
      goOn(page, cookieOf(answer.get())).then().statusCode(200);
    }
  }

  /** TWO_PAGES: each page has its own cookie and its own visit. */
  @Test
  void twoPagesInOneBrowserStayApart() {
    switchOn(both.other());
    var one = both.one().publicPage();
    var other = both.other().publicPage();
    var ofOne = cookieOf(open(pageAddressOf(both.one()), null));
    assertNotAvailable(goOn(other, ofOne));
    assertNotAvailable(goOn(other, prepared(both.other(), tokenIn(ofOne))));
    var ofOther = cookieOf(open(pageAddressOf(both.other()), ofOne));
    assertThat(tokenIn(ofOther)).isNotEqualTo(tokenIn(ofOne));
    var all = ofOne + "; " + ofOther;
    goOn(one, all).then().statusCode(200).body("name", equalTo(both.one().name()));
    goOn(other, all).then().statusCode(200).body("name", equalTo(both.other().name()));
    // One is over, and the other one goes on.
    helper.asAdministrator(
        "UPDATE core.page_visit SET ends_at = started_at + interval '1 microsecond' WHERE page_id ="
            + " '%s'".formatted(one));
    clock.forward(Duration.ofMinutes(1));
    assertNotAvailable(goOn(one, all));
    goOn(other, all).then().statusCode(200).body("page", equalTo(other.toString()));
  }

  @Test
  void anotherBrowserHasNothingOpen() {
    var first = cookieOf(open(pageAddressOf(both.one()), null));
    var second = cookieOf(open(pageAddressOf(both.one()), null));
    assertThat(second).isNotEqualTo(first);
    assertThat(visits()).isEqualTo("2");
    assertNotAvailable(goOn(both.one().publicPage(), null));
    assertNotAvailable(goOn(both.one().publicPage(), prepared(both.one(), "invented")));
    assertNotAvailable(goOn(both.one().publicPage(), prepared(both.one(), "a".repeat(43))));
  }

  /** Whatever a browser sends, the secret of a visit is one that the server made for it. */
  @Test
  void aSecretThatTheBrowserBringsIsNeverUsed() {
    for (var token : List.of("invented", "a".repeat(43), "a".repeat(44), "")) {
      var prepared = prepared(both.one(), token);
      var cookie = cookieOf(open(pageAddressOf(both.one()), prepared));
      assertThat(tokenIn(cookie)).isNotEqualTo(token);
      assertNotAvailable(goOn(both.one().publicPage(), prepared));
    }
  }

  /** A mistake of a page that asks again and again fills nothing. */
  @Test
  void openingAgainKeepsOneRow() {
    var cookie = cookieOf(open(pageAddressOf(both.one()), null));
    for (var time = 0; time < 5; time++) {
      cookie = cookieOf(open(pageAddressOf(both.one()), cookie));
    }
    assertThat(visits()).isEqualTo("1");
  }

  /** Nothing about the person, and the secret only as its hash. */
  @Test
  void whatIsStoredSaysNothingAboutTheVisitor() {
    var history = helper.history();
    var network = helper.otherAddress();
    var opened =
        on(VISITOR_HOST)
            .header("Origin", VISITOR_ORIGIN)
            .header("X-Forwarded-For", network)
            .header("User-Agent", "Invented Browser 7")
            .contentType("application/json")
            .body(Map.of("address", pageAddressOf(both.one())))
            .post(OPEN);
    var cookie = cookieOf(opened);
    for (var text : List.of(network, "Invented Browser 7", tokenIn(cookie))) {
      assertThat(helper.placesOf(text)).as(text).isEmpty();
    }
    assertThat(
            helper.asAdministrator(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_name = 'page_visit' ORDER BY 1\
                """))
        .containsExactly("ends_at", "id", "page_id", "practice_id", "started_at", "token_hash");
    // Nobody hears that somebody was there, and no email holds the address.
    assertThat(helper.history()).isEqualTo(history);
    assertThat(helper.placesOf(pageAddressOf(both.one())))
        .containsExactly("core.public_page_address.address");
  }

  // Locks

  /** Neither waits: while the practice changes its settings, strangers open its page. */
  @Test
  void aStrangerNeverWaitsForThePractice() throws SQLException {
    var cookie = cookieOf(open(pageAddressOf(both.one()), null));
    helper.whileHeld(
        "SELECT 1 FROM core.practice FOR NO KEY UPDATE",
        () -> {
          cookieOf(open(pageAddressOf(both.one()), null));
          goOn(both.one().publicPage(), cookie).then().statusCode(200);
        });
    // Nor for a switch of the page that isn't finished.
    helper.whileHeld(
        "UPDATE core.public_page SET is_on = false, version = version + 1",
        () -> {
          cookieOf(open(pageAddressOf(both.one()), null));
          goOn(both.one().publicPage(), cookie).then().statusCode(200);
        });
  }

  /** What is over goes with the hourly clean-up, which waits for no visitor. */
  @Test
  void theCleanUpRemovesWhatIsOverAndWaitsForNobody() throws SQLException {
    cookieOf(open(pageAddressOf(both.one()), null));
    cookieOf(open(pageAddressOf(both.one()), null));
    clock.forward(Duration.ofMinutes(29));
    var open = cookieOf(open(pageAddressOf(both.one()), null));
    clock.forward(Duration.ofMinutes(1));
    var held =
        helper
            .asAdministrator("SELECT id FROM core.page_visit ORDER BY ends_at, id LIMIT 1")
            .getFirst();
    helper.whileHeld(
        "SELECT 1 FROM core.page_visit WHERE id = '%s' FOR UPDATE".formatted(held),
        this::cleanUpNow);
    assertThat(visits()).isEqualTo("2");
    cleanUpNow();
    assertThat(visits()).isEqualTo("1");
    goOn(both.one().publicPage(), open).then().statusCode(200);
  }

  private void cleanUpNow() {
    helper.asAdministrator(
        "UPDATE core.job SET done_at = NULL, due_at = '%s' WHERE type = 'CLEAN_UP'"
            .formatted(clock.instant()));
    cleanUp.runDue();
  }
}
