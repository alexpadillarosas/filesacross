package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.LINK_BROWSER;
import static com.filesacross.server.testing.SignInHelper.LINK_REMEMBERED;
import static com.filesacross.server.testing.SignInHelper.LINK_VISIT;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.AccessCodes.Hashed;
import com.filesacross.core.access.AccessCodes.Purpose;
import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.access.LinkTries;
import com.filesacross.core.access.LinkVisitor;
import com.filesacross.core.access.LinkVisits;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.LinkAnswer;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.RequestLinks;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** An Old Practice opens a Request with the link from its email (Story 3.4, AD-12). */
@ServerTest
class LinkTest {

  private static final String PRACTICE = "Invented Practice One";
  private static final String PHONE = "(02) 5550 1199";
  private static final String GRANTS = "core.access_grant WHERE purpose = 'UPLOAD'";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Sendings sendings;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Outbox outbox;
  @Inject EmailSender recording;
  @Inject SendingAddress from;
  @Inject UploadLinks uploadLinks;
  @Inject LinkVisits visits;
  @Inject LinkTries tries;
  @Inject LinkKeys keys;
  @Inject AccessCodes codes;
  @Inject History history;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;
  @Inject CleanUp cleanUp;
  @Inject DataSource dataSource;

  private Both both;
  private Person staff;
  private String session;

  /** Two sent Requests of one patient, to two Old Practices. */
  private Sent first;

  private Sent second;

  /**
   * @param link the ID of its grant
   */
  private record Sent(String request, String address, String token, String link) {}

  @BeforeEach
  void twoSentRequests() {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    practices.checkCompletely(both.one(), "0255501199");
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    var one = both.one().request().toString();
    var other =
        helper
            .asAdministrator(
                """
                INSERT INTO transfers.request (id, pack_id, entry_id, reference, status,
                  status_since, created_at, practice_id)
                SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', status, status_since,
                  created_at, practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
                """
                    .formatted(both.other().directoryEntry(), one))
            .getFirst();
    helper.asAdministrator("DELETE FROM core.email");
    first = sent(one, both.one().directoryEntry());
    second = sent(other, both.other().directoryEntry());
    SentEmails.clear();
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private Sent sent(String request, UUID entry) {
    var address = practices.confirmAddress(both.one(), entry);
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection, Actor.VISITOR, UUID.fromString(request), Status.READY_TO_SEND, null);
          return null;
        });
    postIn(
            session,
            path(request, "send"),
            Map.of("pressedBy", staff.email(), "address", address, "urgent", false, "version", 0))
        .then()
        .statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    SentEmails.clear();
    people.sendOthers();
    var text = SentEmails.all().getLast().text();
    var token = remember(text.split("/upload#")[1].split("\\s")[0]);
    var link = one("SELECT id FROM " + GRANTS + " AND subject_id = '%s'".formatted(request));
    return new Sent(request, address, token, link);
  }

  private String path(String request, String what) {
    return "/api/staff/practices/%s/requests/%s/%s".formatted(both.one().id(), request, what);
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  /** The invented practices begin with a clean-up that isn't due for a day. */
  private void cleanNow() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  private String count(String table) {
    return one("SELECT count(*) FROM " + table);
  }

  private String statusOf(Sent sent) {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(sent.request()));
  }

  private List<String> historyOf(Sent sent) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(sent.request()));
  }

  /** What a browser keeps, and where it is. */
  private final class Browser {

    private final Map<String, String> cookies = new HashMap<>();
    private String address = helper.otherAddress();

    private Response call(String method, String path, Object body) {
      var request =
          on(VISITOR_HOST)
              .header("Origin", VISITOR_ORIGIN)
              .header("X-Forwarded-For", address)
              .contentType("application/json");
      if (!cookies.isEmpty()) {
        var all = new ArrayList<String>();
        cookies.forEach((name, value) -> all.add(name + "=" + value));
        request.header("Cookie", String.join("; ", all));
      }
      if (body != null) {
        request.body(body);
      }
      var answer = request.request(method, "/api/visitor/links" + path);
      answer
          .getDetailedCookies()
          .forEach(cookie -> {
            if (cookie.getMaxAge() == 0) {
              cookies.remove(cookie.getName());
            } else {
              cookies.put(cookie.getName(), remember(cookie.getValue()));
            }
          });
      assertNothingOfThePatient(answer);
      return answer;
    }

    private Response open(Sent sent) {
      return open(sent, true);
    }

    /**
     * @param reopens not when the page asks by itself
     */
    private Response open(Sent sent, boolean reopens) {
      return call("POST", "/open", Map.of("token", sent.token(), "reopen", reopens));
    }

    private Response resume(Sent sent) {
      return call("POST", "/" + sent.link() + "/resume", Map.of("reopen", true));
    }

    private String visitOf(Sent sent) {
      return cookies.get(LINK_VISIT + sent.link());
    }

    /** It forgets every visit then. */
    private void close() {
      cookies.keySet().removeIf(name -> name.startsWith(LINK_VISIT));
    }

    private Response askForCode(Sent sent, int codesSent) {
      return call(
          "POST",
          "/" + sent.link() + "/code",
          Map.of("token", sent.token(), "codesSent", codesSent));
    }

    private Response enter(Sent sent, String code, boolean remember) {
      return call(
          "POST",
          "/" + sent.link() + "/enter",
          Map.of("token", sent.token(), "code", code, "remember", remember));
    }

    private Response enter(Sent sent, String code) {
      return enter(sent, code, false);
    }

    private Response look(Sent sent) {
      return call("GET", "/" + sent.link(), null);
    }

    private Response stay(Sent sent) {
      return call("POST", "/" + sent.link() + "/active", null);
    }

    private Response leave(Sent sent) {
      return call("POST", "/" + sent.link() + "/leave", null);
    }

    /** Asks for a code and gives it as the email shows it. */
    private String code(Sent sent) {
      var before = open(sent).jsonPath().getInt("codesSent");
      askForCode(sent, before).then().statusCode(200).body("codesSent", equalTo(before + 1));
      var others = SentEmails.all();
      emails.sendDue();
      // They are in no order.
      return SentEmails.all().stream()
          .filter(email -> !others.contains(email))
          .map(SentEmails::codeIn)
          .reduce((one, other) -> {
            throw new AssertionError("More than one");
          })
          .orElseThrow();
    }

    private void isIn(Sent sent) {
      enter(sent, code(sent)).then().statusCode(200).body("visit.secondsLeft", equalTo(3600));
    }
  }

  private void assertNothingOfThePatient(Response answer) {
    // The ID of the link is made by chance, so any digits can be in it.
    assertThat(answer.asString().replaceAll("\"link\":\"[\\da-f-]{36}\"", ""))
        .doesNotContain(
            "Invented Patient",
            "1961",
            "@patient.example",
            "old.example",
            both.one().signingPack().toString());
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** One of the codes that aren't right. */
  private static String wrong(String right) {
    return right.replace(" ", "").equals("111111") ? "222222" : "111111";
  }

  private JsonPath requestPage(Sent sent) {
    var answer =
        postIn(
            session,
            path(sent.request(), "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private Response unlock(Sent sent, String lockedAt) {
    return postIn(
        session,
        path(sent.request(), "unlock"),
        Map.of("pressedBy", staff.email(), "lockedAt", lockedAt));
  }

  // OPEN_LINK

  @Test
  void theLinkShowsWhoAsksAndSendsNothing() {
    var browser = new Browser();
    for (var time = 0; time < 5; time++) {
      browser
          .open(first)
          .then()
          .statusCode(200)
          .body("link", equalTo(first.link()))
          .body("state", equalTo("WORKS"))
          .body("practice.name", equalTo(PRACTICE))
          .body("practice.phone", equalTo(PHONE))
          .body("codesSent", equalTo(0))
          .body("codeOpen", equalTo(false))
          .body("rememberDays", equalTo(30))
          .body("visit", nullValue());
    }
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("0");
    assertThat(statusOf(first)).isEqualTo("SENT");
    assertThat(historyOf(first)).isEmpty();
    assertRefused(browser.look(first), 401, "not-signed-in");
    assertRefused(browser.resume(first), 403, "link-refused");
  }

  private static List<String> cookiesIn(Response answer) {
    return answer.getHeaders().getValues("Set-Cookie");
  }

  @Test
  void theCookiesAreOnlyForThisServerAndNoScriptReadsThem() {
    var browser = new Browser();
    // Nothing that could open something comes before the code.
    var first = cookiesIn(browser.open(this.first));
    assertThat(first)
        .singleElement()
        .asString()
        .matches(
            LINK_BROWSER + "=[\\w-]{43}; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=86400");
    // Its day begins again, and it stays the same, because a late answer could bring an older one.
    assertThat(cookiesIn(browser.open(second))).isEqualTo(first);
    assertThat(cookiesIn(browser.askForCode(this.first, 0))).isEqualTo(first);
    emails.sendDue();
    assertThat(cookiesIn(browser.enter(this.first, browser.code(this.first), true)))
        .satisfiesExactlyInAnyOrder(
            one ->
                assertThat(one)
                    .startsWith(LINK_VISIT + this.first.link() + "=")
                    .endsWith("; Path=/; Secure; HttpOnly; SameSite=Strict"),
            one ->
                assertThat(one)
                    .startsWith(LINK_REMEMBERED + this.first.link() + "=")
                    .endsWith("; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=2592000"));
    // It goes back to the browser, so it must look like one of ours.
    browser.cookies.put(LINK_BROWSER, "planted");
    assertThat(cookiesIn(browser.open(second)).getFirst()).doesNotContain("planted");
  }

  /** Somebody who had this computer before could have put them there, and know them. */
  @Test
  void whatTheBrowserHeldBeforeTheCodeOpensNothing() {
    var browser = new Browser();
    browser.open(first);
    var planted = "1." + "p".repeat(43);
    for (var kind : List.of(LINK_VISIT, LINK_REMEMBERED)) {
      browser.cookies.put(kind + first.link(), planted);
    }
    // An address, a browser and tokens that somebody noted.
    var noted = new Browser();
    noted.cookies.putAll(browser.cookies);
    browser.enter(first, browser.code(first), true).then().statusCode(200);
    browser.look(first).then().statusCode(200);
    assertOpensNothing(noted);
    // Nor is it stored, or it could count later.
    assertThat(
            one(
                """
                SELECT (SELECT count(*) FROM core.link_visit WHERE token_hash = sha256('%1$s'))
                  + (SELECT count(*) FROM core.remembered_browser WHERE token_hash = sha256('%1$s'))\
                """
                    .formatted("p".repeat(43))))
        .isEqualTo("0");

    // The same when a remembered browser starts a visit.
    browser.leave(first).then().statusCode(204);
    var again = new Browser();
    again.cookies.putAll(browser.cookies);
    again.cookies.remove(LINK_REMEMBERED + first.link());
    browser.open(first).then().body("visit.secondsLeft", equalTo(3600));
    browser.look(first).then().statusCode(200);
    assertOpensNothing(again);
  }

  private void assertOpensNothing(Browser browser) {
    var all = Map.copyOf(browser.cookies);
    assertRefused(browser.look(first), 401, "not-signed-in");
    assertRefused(browser.stay(first), 401, "not-signed-in");
    assertRefused(browser.resume(first), 403, "link-refused");
    browser.open(first).then().body("state", equalTo("WORKS")).body("visit", nullValue());
    browser.cookies.clear();
    browser.cookies.putAll(all);
  }

  /** Each of these is one more than it keeps. The oldest goes, whatever it was. */
  @Test
  void aBrowserWithManyLinksKeepsTheNewest() {
    var browser = new Browser();
    var names = new ArrayList<String>();
    for (var number = 1; number <= 20; number++) {
      var name = LINK_VISIT + UUID.randomUUID();
      names.add(name);
      browser.cookies.put(name, number + "." + "a".repeat(43));
    }
    browser.isIn(first);
    browser.look(first).then().statusCode(200);
    assertThat(browser.cookies)
        .doesNotContainKey(names.getFirst())
        .containsKeys(names.subList(1, 20).toArray(String[]::new));
  }

  /** Invented, for something else, and one that belongs to another ID: the same answer. */
  @Test
  void whatIsNoLinkIsNotToldApart() {
    var form = remember("code of " + practices.openForm(both.one()));
    var browser = new Browser();
    browser.open(first);
    var bodies = new ArrayList<String>();
    for (var token : List.of("invented", "x".repeat(5000), "a#b", form)) {
      bodies.add(browser.call("POST", "/open", Map.of("token", token, "reopen", true)).asString());
    }
    var mixed = new Sent(second.request(), second.address(), first.token(), second.link());
    bodies.add(browser.askForCode(mixed, 0).asString());
    bodies.add(browser.enter(mixed, "123456").asString());
    var unknown = UUID.randomUUID().toString();
    bodies.add(browser.askForCode(new Sent("", "", first.token(), unknown), 0).asString());
    bodies.add(browser.resume(new Sent("", "", "", unknown)).asString());
    bodies.add(browser.resume(second).asString());
    assertThat(bodies.stream().distinct()).hasSize(1);
    assertThat(bodies.getFirst()).contains("link-refused");
    assertThat(count("core.link_try")).isEqualTo("0");
    browser.call("POST", "/open", Map.of("token", "", "reopen", true)).then().statusCode(403);
    browser.call("POST", "/open", Map.of()).then().statusCode(400);
    browser.call("POST", "/open", Map.of("token", first.token())).then().statusCode(400);
    browser.leave(new Sent("", "", "", unknown)).then().statusCode(204);
  }

  // CODE and LIMIT

  @Test
  void theCodeGoesToTheAddressOfTheLinkOnly() {
    var browser = new Browser();
    browser.open(first);
    browser.askForCode(first, 0).then().statusCode(200).body("codeOpen", equalTo(true));
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(first.address());
          assertThat(email.sender()).isNull();
          var reference =
              one(
                  "SELECT reference FROM transfers.request WHERE id = '%s'"
                      .formatted(first.request()));
          assertThat(email.subject()).isEqualTo("Your code for request " + reference);
          assertThat(email.text())
              .containsPattern("(?m)^Your code is [0-9]{3} [0-9]{3}$")
              .contains("for 20 minutes")
              .doesNotContain("Invented", "http", PRACTICE);
        });
    // Pressed twice, or its answer was lost: no other email, and the page hears that.
    browser
        .askForCode(first, 0)
        .then()
        .statusCode(200)
        .body("codesSent", equalTo(1))
        .body("codeSent", equalTo(false));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    // The same press sends one when none works any more. Otherwise nobody could type anything.
    clock.forward(Duration.ofMinutes(20));
    browser
        .askForCode(first, 0)
        .then()
        .statusCode(200)
        .body("codesSent", equalTo(2))
        .body("codeSent", equalTo(true))
        .body("codeOpen", equalTo(true));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(2);
  }

  /** A sender that accepts nothing. */
  private void sendNothing() {
    EmailSender broken =
        email -> {
          throw new IllegalStateException("Invented fault");
        };
    var noReports =
        new EmailReports() {
          @Override
          public List<Report> next() {
            return List.of();
          }

          @Override
          public void remove(Report report) {
            // There is none.
          }
        };
    new EmailWorker(
            transactions, outbox, broken, noReports, from, uploadLinks, modules, gate, clock)
        .sendDue();
  }

  @Test
  void aCodeThatNeverLeftEndsAndStaffSeeIt() {
    var browser = new Browser();
    browser.open(first);
    // More often than codes can be sent in an hour.
    for (var time = 0; time < 5; time++) {
      browser.askForCode(first, time).then().statusCode(200).body("codeOpen", equalTo(true));
      sendNothing();
      browser.open(first).then().body("codeOpen", equalTo(false));
    }
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("0");
    assertThat(count("core.email WHERE template = 'UPLOAD_CODE'")).isEqualTo("0");
    assertThat(historyOf(first)).containsExactly("LINK_CODE_NEVER_LEFT JOB {}");
    clock.forward(Duration.ofDays(1).plusSeconds(1));
    browser.askForCode(first, 5).then().statusCode(200);
    sendNothing();
    assertThat(historyOf(first)).hasSize(2);
    browser.isIn(first);
  }

  @Test
  void afterThreeInAnHourItSaysWhenTheNextOneCanGo() {
    var browser = new Browser();
    browser.open(first);
    for (var sent = 0; sent < 3; sent++) {
      browser.askForCode(first, sent).then().statusCode(200);
      clock.forward(Duration.ofMinutes(10));
    }
    assertRefused(browser.askForCode(first, 3), 429, "code-limit");
    // Also in another browser. The first one was sent 30 minutes ago.
    new Browser()
        .askForCode(first, 3)
        .then()
        .body("nextAt", equalTo(clock.instant().plus(Duration.ofMinutes(30)).toString()));
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("3");
    // Another Request of the same practice has its own.
    browser.askForCode(second, 0).then().statusCode(200);
    clock.forward(Duration.ofMinutes(30));
    browser.askForCode(first, 3).then().statusCode(200);
  }

  /** Two windows press at the same moment. */
  @Test
  void twoPressesAtOnceSendOneCode() throws Exception {
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM " + GRANTS + " FOR UPDATE",
            () -> new Browser().askForCode(first, 0).statusCode(),
            () -> new Browser().askForCode(first, 0).statusCode());
    for (var answer : answers) {
      assertThat(answer.get()).isIn(200, 503);
    }
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("1");
  }

  /** OUTBOX_FULL. */
  @Test
  void theCodeLeavesBeforeAHundredOtherEmails() {
    helper.asAdministrator(
        """
        INSERT INTO core.email (id, template, about_id, subject, body, valid_until, due_at,
          practice_id)
        SELECT gen_random_uuid(), 'REQUEST_ENDS_SOON', gen_random_uuid(), 'a', 'b',
          '2027-01-01', '2026-12-24', '%s' FROM generate_series(1, 150)\
        """
            .formatted(both.one().id()));
    var browser = new Browser();
    browser.open(first);
    browser.askForCode(first, 0).then().statusCode(200);
    assertThat(one("SELECT found_id FROM core.find_due_emails('2026-12-25')"))
        .isEqualTo(one("SELECT id FROM core.email WHERE template = 'UPLOAD_CODE'"));
  }

  private static final String ANOTHER_ADDRESS = "ANOTHER ADDRESS";
  private static final String SAME_ADDRESS = "SAME ADDRESS";

  /**
   * Either SQL, or the confirmed address of the first Request is replaced, and then perhaps that is
   * reversed.
   */
  private void happens(String what) {
    if (!what.equals(ANOTHER_ADDRESS) && !what.equals(SAME_ADDRESS)) {
      // The end of a link never moves, and a trigger refuses it. So the time that was sent is
      // shortened behind the back of the database.
      helper.asAdministrator(
          what.contains("SET expires_at")
              ? "SET session_replication_role = replica; %s; SET session_replication_role = DEFAULT"
                  .formatted(what)
              : what);
      return;
    }
    var entry = both.one().directoryEntry();
    practices.replaceAddress(both.one(), entry, "another." + first.address());
    if (what.equals(SAME_ADDRESS)) {
      practices.reverseAddress(entry);
    }
  }

  /** The address was replaced, or the practice suspended, before the email left. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "DELETE FROM transfers.directory_address",
        ANOTHER_ADDRESS,
        "UPDATE core.practice SET status = 'SUSPENDED'",
        "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'"
      })
  void aCodeThatCanOpenNothingDoesNotLeave(String what) {
    var browser = new Browser();
    browser.open(first);
    browser.askForCode(first, 0).then().statusCode(200);
    happens(what);
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(historyOf(first)).isEmpty();
    // It doesn't come later either.
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    clock.forward(Duration.ofMinutes(16));
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /**
   * The address is replaced in the middle of the press, before each question about it in turn. The
   * code goes to the one that the link went to, or to nobody.
   */
  @Test
  void aCodeNeverGoesToTheAddressThatTookItsPlace() {
    var browser =
        new RequestLinks.Browser() {
          @Override
          public String visit(UUID link) {
            return null;
          }

          @Override
          public String remembered(UUID link) {
            return null;
          }
        };
    var questions = 0;
    for (var at = 1; at == 1 || at <= questions; at++) {
      var asked = new AtomicInteger();
      var turn = at;
      var service =
          beforeEachQuestion(() -> {
            if (asked.incrementAndGet() == turn) {
              happens(ANOTHER_ADDRESS);
            }
          });
      var link = UUID.fromString(first.link());
      var answer = service.sendCode(link, first.token(), 0, browser);
      questions = Math.max(questions, asked.get());
      assertThat(answer).isInstanceOf(LinkAnswer.Changed.class);
      assertThat(count("core.email WHERE template = 'UPLOAD_CODE'")).isEqualTo("0");
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica; DELETE FROM transfers.address_change;
          UPDATE transfers.directory_address a SET address = r.sent_to, mark = r.sent_mark
          FROM transfers.request r WHERE r.id = '%s' AND a.entry_id = r.entry_id\
          """
              .formatted(first.request()));
    }
    assertThat(questions).isPositive();
  }

  /** The same service, where something happens before each question about a confirmed address. */
  private RequestLinks beforeEachQuestion(Runnable happens) {
    var watched =
        (DataSource)
            Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (_, method, arguments) -> {
                  var result = method.invoke(dataSource, arguments);
                  return result instanceof Connection real ? watching(real, happens) : result;
                });
    return new RequestLinks(
        new Transactions(watched),
        uploadLinks,
        visits,
        tries,
        codes,
        lifecycle,
        history,
        gate,
        clock);
  }

  private static Object watching(Connection real, Runnable happens) {
    return Proxy.newProxyInstance(
        Connection.class.getClassLoader(),
        new Class<?>[] {Connection.class},
        (_, method, arguments) -> {
          if (method.getName().equals("prepareStatement")
              && ((String) arguments[0]).contains("transfers.directory_address")) {
            happens.run();
          }
          try {
            return method.invoke(real, arguments);
          } catch (InvocationTargetException e) {
            throw e.getCause();
          }
        });
  }

  /** D-66. The request email decides about an address, and this one only says what happened. */
  @ParameterizedTest
  @CsvSource({
    "RETURNED, LINK_CODE_CAME_BACK",
    "NO_MAILBOX, LINK_CODE_CAME_BACK",
    "COMPLAINT, LINK_CODE_MARKED_AS_SPAM",
    "NOT_TRIED, LINK_CODE_NEVER_LEFT"
  })
  void aReportAboutACodeStopsNoAddress(EmailReports.Kind kind, String event) {
    var browser = new Browser();
    browser.code(first);
    report(kind);
    clock.forward(Duration.ofMinutes(5));
    browser.code(first);
    report(kind);
    assertThat(historyOf(first)).containsExactly(event + " JOB {}");
    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("0");
    browser.open(first).then().body("state", equalTo("WORKS"));
    // It is still known after the clean-up of an hour.
    clock.forward(Duration.ofHours(3));
    cleanNow();
    assertThat(count("core.email WHERE template = 'UPLOAD_CODE' AND report IS NOT NULL"))
        .isEqualTo("2");
  }

  private void report(EmailReports.Kind kind) {
    var reports = new ArrayList<EmailReports.Report>();
    reports.add(
        new EmailReports.Report(
            one(
                "SELECT message_id FROM core.email WHERE template = 'UPLOAD_CODE' ORDER BY id DESC"),
            kind,
            "receipt"));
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
    new EmailWorker(transactions, outbox, recording, given, from, uploadLinks, modules, gate, clock)
        .readReports();
    assertThat(reports).isEmpty();
  }

  // RIGHT_CODE

  /** As it stands in the email, without the space, pasted with more around it, and wide. */
  @ParameterizedTest
  @ValueSource(strings = {"SHOWN", "PLAIN", "PASTED", "WIDE"})
  void theRightCodeOpensTheRequest(String how) {
    var browser = new Browser();
    var code = browser.code(first);
    var typed =
        switch (how) {
          case "PLAIN" -> code.replace(" ", "");
          case "PASTED" -> " \u00a0" + code + "\n";
          case "WIDE" ->
              code.chars()
                  .map(one -> one == ' ' ? one : one - '0' + '\uff10')
                  .collect(
                      StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                  .toString();
          default -> code;
        };
    browser
        .enter(first, remember(typed.strip()).isEmpty() ? "" : typed)
        .then()
        .statusCode(200)
        .body("state", equalTo("WORKS"))
        .body("visit.secondsLeft", equalTo(3600))
        .body("visit.secondsUntilWarning", equalTo(3540));
    assertThat(statusOf(first)).isEqualTo("OPENED");
    assertThat(historyOf(first))
        .containsExactly(
            "REQUEST_STATUS_CHANGED VISITOR {\"STATUS\": {\"NEW\": \"OPENED\", \"OLD\": \"SENT\"}}",
            "LINK_OPENED VISITOR {}");
    assertThat(count("core.link_try") + count("core.network_try")).isEqualTo("00");
    // Pressed once more where it is open. Nothing changes, whatever is ticked now.
    var again = browser.enter(first, code, true);
    again.then().statusCode(200).body("visit.secondsLeft", equalTo(3600));
    assertThat(cookiesIn(again)).noneMatch(one -> one.contains(first.link()));
    assertThat(count("core.remembered_browser")).isEqualTo("0");
    assertThat(historyOf(first)).hasSize(2);
    browser.look(first).then().statusCode(200).body("secondsLeft", equalTo(3600));
    // Loaded again, without the token of the link.
    browser.resume(first).then().statusCode(200).body("visit.secondsLeft", equalTo(3600));
  }

  /** The code was used, and the browser never got what the answer brought. */
  @Test
  void whenTheAnswerToTheRightCodeIsLostAnotherCodeHelpsAndNoTryIsGone() {
    var browser = new Browser();
    var code = browser.code(first);
    var before = Map.copyOf(browser.cookies);
    browser.enter(first, code).then().statusCode(200);
    browser.cookies.clear();
    browser.cookies.putAll(before);
    for (var time = 0; time < 7; time++) {
      assertRefused(browser.enter(first, code), 422, "code-too-old");
    }
    assertThat(count("core.link_try") + count("core.network_try")).isEqualTo("00");
    browser.enter(first, wrong(code)).then().statusCode(422);
    browser.isIn(first);
  }

  @Test
  void aCodeWorksOnceAndEndsNoOtherOne() {
    var one = new Browser();
    var other = new Browser();
    var older = one.code(first);
    var newer = one.code(first);
    one.enter(first, newer).then().statusCode(200);
    other.open(first).then().body("codeOpen", equalTo(true)).body("visit", nullValue());
    // Typing it is no guess, so it says so.
    assertRefused(other.enter(first, newer), 422, "code-too-old");
    assertThat(count("core.link_try")).isEqualTo("0");
    other.enter(first, older).then().statusCode(200);
    // The second one changes nothing about the status.
    assertThat(historyOf(first)).filteredOn(entry -> entry.startsWith("LINK_OPENED ")).hasSize(2);
    one.look(first).then().statusCode(200);
    assertRefused(new Browser().resume(first), 403, "link-refused");
  }

  @Test
  void aCodeLastsTwentyMinutesAndOnlyForItsRequest() {
    var browser = new Browser();
    var code = browser.code(first);
    browser.open(second);
    assertRefused(browser.enter(second, code), 422, "code-too-old");
    clock.forward(Duration.ofMinutes(20));
    assertRefused(browser.enter(first, code), 422, "code-too-old");
    // A try counts also when no code works.
    assertThat(count("core.link_try")).isEqualTo("2");
    browser.open(first).then().body("codeOpen", equalTo(false));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "12345", "1234567", "abcdef", "12345a", "482 91"})
  void whatIsNoCodeIsNotCounted(String typed) {
    var browser = new Browser();
    browser.code(first);
    for (var time = 0; time < 6; time++) {
      assertRefused(browser.enter(first, typed), 422, "not-a-code");
    }
    assertThat(count("core.link_try")).isEqualTo("0");
  }

  /** The page tries once more with the cookie that came with the refusal. */
  @Test
  void aBrowserThatKeepsNoCookiesHearsThatAndLosesNoTry() {
    var browser = new Browser();
    var code = browser.code(first);
    for (var time = 0; time < 2; time++) {
      browser.cookies.clear();
      assertRefused(browser.enter(first, code), 422, "cookies-needed");
    }
    assertThat(count("core.link_try")).isEqualTo("0");
    // It only got too old.
    browser.enter(first, code).then().statusCode(200);
  }

  // IDLE

  @Test
  void itClosesAfterAnHourWithoutAnything() {
    var browser = new Browser();
    browser.isIn(first);
    clock.forward(Duration.ofMinutes(59));
    // The page asks by itself, which is nothing that the visitor did.
    browser
        .look(first)
        .then()
        .body("secondsLeft", equalTo(60))
        .body("secondsUntilWarning", equalTo(0));
    browser.stay(first).then().statusCode(200).body("secondsLeft", equalTo(3600));
    clock.forward(Duration.ofMinutes(59));
    browser.look(first).then().body("secondsLeft", equalTo(60));
    clock.forward(Duration.ofMinutes(1));
    assertRefused(browser.look(first), 401, "not-signed-in");
    assertRefused(browser.stay(first), 401, "not-signed-in");
    assertRefused(browser.resume(first), 403, "link-refused");
    browser.open(first).then().statusCode(200).body("visit", nullValue());
    browser.isIn(first);
    // D-69: there is no longest time.
    for (var hour = 0; hour < 12; hour++) {
      clock.forward(Duration.ofMinutes(59));
      browser.stay(first).then().statusCode(200);
    }
  }

  @Test
  void thePlatformSetsTheTimes() {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('link.idle', 15), ('link.warning', 5)");
    var browser = new Browser();
    browser
        .enter(first, browser.code(first))
        .then()
        .body("visit.secondsLeft", equalTo(900))
        .body("visit.secondsUntilWarning", equalTo(600));
  }

  /** What the Super Admin saved, and the clean-up brings to every practice. */
  private void countsNow(String key, int value) {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('%s', %d) ON CONFLICT (key) DO UPDATE SET value = %2$d"
            .formatted(key, value));
    helper.asAdministrator("UPDATE core.job SET due_at = '%s'".formatted(clock.instant()));
    cleanUp.runDue();
  }

  /** G-16, D-69. */
  @Test
  void aShorterTimeEndsWhatIsOpenAndALongerOneNeedsActivity() {
    var browser = new Browser();
    browser.isIn(first);
    countsNow("link.idle", 15);
    browser.look(first).then().body("secondsLeft", equalTo(900));
    countsNow("link.idle", 120);
    browser.look(first).then().body("secondsLeft", equalTo(900));
    browser.stay(first).then().body("secondsLeft", equalTo(7200));
    countsNow("link.idle", 15);
    clock.forward(Duration.ofMinutes(15));
    assertRefused(browser.look(first), 401, "not-signed-in");
    assertRefused(browser.stay(first), 401, "not-signed-in");
  }

  // REMEMBERED

  @Test
  void aBrowserIsForgottenAfterTheShorterTime() {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true).then().statusCode(200);
    browser.close();
    countsNow("remembered-browser.length", 2);
    clock.forward(Duration.ofDays(2).minusSeconds(1));
    browser.open(first).then().body("visit.secondsLeft", equalTo(3600));
    browser.close();
    clock.forward(Duration.ofSeconds(1));
    browser.open(first).then().statusCode(200).body("visit", nullValue());
  }

  /** So nothing comes back when it is possible again. */
  @Test
  void whatWasForgottenStaysForgotten() {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true).then().statusCode(200);
    browser.close();
    countsNow("remembered-browser.length", 0);
    assertThat(count("core.remembered_browser")).isEqualTo("0");
    countsNow("remembered-browser.length", 30);
    browser.open(first).then().statusCode(200).body("visit", nullValue());
  }

  @Test
  void aShorterTimeForCodesCountsForOneThatWasSent() {
    var browser = new Browser();
    var code = browser.code(first);
    countsNow("emailed-code.length", 5);
    clock.forward(Duration.ofMinutes(5));
    assertRefused(browser.enter(first, code), 422, "code-too-old");
  }

  /** G-25: the words that the Super Admin chose, with the fields and the code. */
  @Test
  void theCodeComesWithTheChosenWords() {
    helper.asAdministrator(
        """
        INSERT INTO core.email_wording VALUES ('UPLOAD_CODE', 1, 'Invented words for {REFERENCE}',
          'Good day.' || E'\\n\\n' || 'Your code is {CODE}' || E'\\n\\n'
          || 'It works once, for {MINUTES}.' || E'\\n\\n'
          || 'Didn''t ask for a code? You can ignore this email.', gen_random_uuid(), now())\
        """);
    var browser = new Browser();
    var code = browser.code(first);
    var email =
        SentEmails.all().stream()
            .filter(sent -> sent.text().contains("Good day"))
            .findFirst()
            .orElseThrow();
    assertThat(email.subject())
        .isEqualTo(
            "Invented words for "
                + one(
                    "SELECT reference FROM transfers.request WHERE id = '%s'"
                        .formatted(first.request())));
    assertThat(email.text())
        .contains("Your code is " + code, "It works once, for 20 minutes.")
        .doesNotContain("{");
    browser.enter(first, code).then().statusCode(200);
  }

  @Test
  void aRememberedBrowserNeedsNoCodeForThisRequest() {
    var browser = new Browser();
    var answer = browser.enter(first, browser.code(first), true);
    answer.then().statusCode(200);
    // The browser was closed, which forgets the visit.
    browser.close();
    clock.forward(Duration.ofDays(2));
    // The page asks by itself, which opens nothing.
    browser.open(first, false).then().statusCode(200).body("visit", nullValue());
    browser.open(first).then().body("visit.secondsLeft", equalTo(3600));
    browser.open(first).then().body("visit.secondsLeft", equalTo(3600));
    browser.look(first).then().statusCode(200);
    assertThat(historyOf(first).subList(1, 4))
        .containsExactly(
            "LINK_OPENED VISITOR {}",
            "BROWSER_REMEMBERED VISITOR {\"DAYS\": 30}",
            // Once for each visit.
            "LINK_OPENED_WITHOUT_CODE VISITOR {}");
    // Also when the page is loaded again after an hour.
    clock.forward(Duration.ofHours(2));
    assertRefused(browser.look(first), 401, "not-signed-in");
    browser.resume(first).then().statusCode(200).body("visit.secondsLeft", equalTo(3600));

    // Not another Request, and not another browser.
    browser.open(second).then().statusCode(200).body("visit", nullValue());
    assertRefused(browser.look(second), 401, "not-signed-in");
    new Browser().open(first).then().body("visit", nullValue());

    clock.forward(Duration.ofDays(28));
    browser.open(first).then().body("state", equalTo("WORKS")).body("visit", nullValue());
  }

  /** Two windows with two links come back after a restart, before either answer is there. */
  @Test
  void twoRememberedLinksOpenAtOnceAfterARestart() {
    var browser = new Browser();
    for (var sent : List.of(first, second)) {
      browser.enter(sent, browser.code(sent), true).then().statusCode(200);
    }
    browser.close();
    clock.forward(Duration.ofHours(2));
    var other = new Browser();
    other.cookies.putAll(browser.cookies);
    browser.resume(first).then().statusCode(200).body("visit.secondsLeft", equalTo(3600));
    other.resume(second).then().statusCode(200).body("visit.secondsLeft", equalTo(3600));
    // The browser has one place for both answers.
    browser.cookies.putAll(other.cookies);
    for (var sent : List.of(first, second)) {
      browser.look(sent).then().statusCode(200);
      browser.resume(sent).then().body("visit.secondsLeft", equalTo(3600));
      assertThat(historyOf(sent))
          .filteredOn(entry -> entry.startsWith("LINK_OPENED_WITHOUT_CODE"))
          .hasSize(1);
    }
  }

  @Test
  void aBrowserThatIsRememberedAgainGetsANewSecret() {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true).then().statusCode(200);
    browser.leave(first);
    var old = new Browser();
    old.cookies.putAll(browser.cookies);
    var code = browser.code(first);
    // It opened without a code.
    browser.leave(first);
    browser.enter(first, code, true).then().statusCode(200);
    assertThat(count("core.remembered_browser")).isEqualTo("1");
    old.close();
    assertOpensNothing(old);
    browser.leave(first);
    browser.open(first).then().body("visit.secondsLeft", equalTo(3600));
  }

  @Test
  void whatIsNotTickedIsNotRemembered() {
    var browser = new Browser();
    browser.isIn(first);
    browser.leave(first).then().statusCode(204);
    browser.open(first).then().body("visit", nullValue());
    assertThat(count("core.remembered_browser")).isEqualTo("0");
  }

  @Test
  void thePlatformCanSwitchRememberingOff() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('remembered-browser.length', 0)");
    var browser = new Browser();
    var code = browser.code(first);
    browser.open(first).then().body("rememberDays", equalTo(0));
    // A page from before still has the box.
    assertThat(cookiesIn(browser.enter(first, code, true)))
        .singleElement()
        .asString()
        .startsWith(LINK_VISIT);
    browser.leave(first);
    browser.open(first).then().body("visit", nullValue());
    assertThat(historyOf(first)).hasSize(2);
  }

  @Test
  void switchingRememberingOffCountsAtOnce() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('remembered-browser.length', 7)");
    var browser = new Browser();
    var answer = browser.enter(first, browser.code(first), true);
    // The cookie lasts as long as the server really remembers.
    assertThat(cookiesIn(answer)).anyMatch(one -> one.endsWith("; Max-Age=604800"));
    browser.close();
    helper.asAdministrator(
        "UPDATE core.setting SET value = 0 WHERE key = 'remembered-browser.length'");
    assertRefused(browser.resume(first), 403, "link-refused");
    browser.open(first).then().body("visit", nullValue());
  }

  /** A program that opens and closes the link all the time fills no History. */
  @Test
  void aRememberedBrowserNeedsACodeAfterAHundredTimesInADay() {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true);
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details, practice_id)
        SELECT gen_random_uuid(), 'LINK_OPENED_WITHOUT_CODE', '%s', 'VISITOR', '%s', '{}', '%s'
        FROM generate_series(1, 99)\
        """
            .formatted(clock.instant(), first.request(), both.one().id()));
    browser.leave(first);
    browser.open(first).then().body("visit.secondsLeft", equalTo(3600));
    browser.leave(first);
    browser.open(first).then().statusCode(200).body("visit", nullValue());
    clock.forward(Duration.ofDays(1).plusSeconds(1));
    browser.open(first).then().body("visit.secondsLeft", equalTo(3600));
  }

  // WRONG_CODE

  @Test
  void fiveWrongOnesBlockThisVisitorForAnHourAndNobodyElse() {
    var browser = new Browser();
    var code = browser.code(first);
    for (var left = 4; left > 0; left--) {
      browser
          .enter(first, wrong(code))
          .then()
          .statusCode(422)
          .body("code", equalTo("wrong-code"))
          .body("triesLeft", equalTo(left));
      clock.forward(Duration.ofMinutes(1));
    }
    var until = clock.instant().plus(Duration.ofHours(1)).toString();
    var last = browser.enter(first, wrong(code));
    assertRefused(last, 429, "too-many-tries");
    last.then().body("nextAt", equalTo(until)).body("triesLeft", nullValue());
    clock.forward(Duration.ofMinutes(1));
    // The right one too, and going on isn't counted.
    for (var time = 0; time < 30; time++) {
      var refused = browser.enter(first, code);
      assertRefused(refused, 429, "too-many-tries");
      refused.then().body("nextAt", equalTo(until));
    }
    assertThat(count("core.link_try")).isEqualTo("5");

    // Neither another browser at the same address nor the same one at another address helps.
    var neighbour = new Browser();
    neighbour.address = browser.address;
    neighbour.open(first);
    assertRefused(neighbour.enter(first, code), 429, "too-many-tries");
    var moved = new Browser();
    moved.cookies.putAll(browser.cookies);
    assertRefused(moved.enter(first, code), 429, "too-many-tries");
    // The same address can go on with the other Request.
    neighbour.isIn(second);

    // The code still works for somebody else, and so does the block after that.
    new Browser().open(first).then().body("codeOpen", equalTo(true));
    var other = new Browser();
    other.open(first);
    other.enter(first, code).then().statusCode(200);
    assertRefused(browser.enter(first, code), 429, "too-many-tries");

    clock.forward(Duration.ofHours(1));
    browser.isIn(first);
  }

  @Test
  void aHomeNetworkCountsAsOneVisitor() {
    var code = new Browser().code(first);
    for (var time = 1; time <= 5; time++) {
      var browser = new Browser();
      browser.address = "2001:db8:7:7::" + time;
      browser.open(first);
      browser.enter(first, wrong(code));
    }
    var same = new Browser();
    same.address = "2001:db8:7:7:abcd::9";
    same.open(first);
    assertRefused(same.enter(first, code), 429, "too-many-tries");
    same.address = "2001:db8:7:8::9";
    same.enter(first, code).then().statusCode(200);
  }

  /** Twenty by one address over everything, whichever practice asks. */
  @Test
  void oneAddressCannotTryManyRequests() {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('link-code.wrong-tries-by-network', 10)");
    practices.checkCompletely(both.other(), "0255501188");
    practices.openLink(both.other());
    var theirs =
        new Sent(
            both.other().request().toString(),
            "",
            practices.linkTokenOf(both.other()),
            both.other().link().toString());
    var address = helper.otherAddress();
    for (var sent : List.of(first, second)) {
      for (var time = 0; time < 5; time++) {
        var browser = new Browser();
        browser.address = address;
        browser.open(sent);
        browser.enter(sent, "111111");
      }
    }
    var browser = new Browser();
    browser.address = address;
    browser.open(theirs).then().body("state", equalTo("WORKS"));
    assertRefused(browser.enter(theirs, "111111"), 429, "too-many-tries");
    browser.address = helper.otherAddress();
    assertRefused(browser.enter(theirs, "111111"), 422, "wrong-code");
    assertThat(helper.asAdministrator("SELECT DISTINCT length(network_hash) FROM core.network_try"))
        .containsExactly("32");
  }

  /** Only those of the last hour count for the next block. */
  @Test
  void fourWrongOnesAreForgottenAfterAnHour() {
    var browser = new Browser();
    var code = browser.code(first);
    for (var time = 0; time < 4; time++) {
      browser.enter(first, wrong(code));
    }
    clock.forward(Duration.ofMinutes(61));
    var next = browser.code(first);
    browser
        .enter(first, wrong(next))
        .then()
        .statusCode(422)
        .body("code", equalTo("wrong-code"))
        .body("triesLeft", equalTo(4));
  }

  /** The first link was replaced. Another link is no way round the limits. */
  @Test
  void twoLinksOfOneRequestCountTogether() {
    var browser = new Browser();
    var code = browser.code(first);
    browser.askForCode(first, 1).then().statusCode(200);
    for (var time = 0; time < 3; time++) {
      browser.enter(first, wrong(code));
    }
    var next = replaced(first);
    browser.open(first).then().body("state", equalTo("ENDED"));
    browser.askForCode(next, 0).then().statusCode(200);
    assertRefused(browser.askForCode(next, 1), 429, "code-limit");
    browser.enter(next, "111111").then().statusCode(422).body("triesLeft", equalTo(1));
    assertRefused(browser.enter(next, "111111"), 429, "too-many-tries");
    // Staff unlocked the new one, so that the old practice can go on with it.
    clock.forward(Duration.ofSeconds(1));
    helper.asAdministrator(
        "UPDATE core.access_grant SET unlocked_at = '%s' WHERE id = '%s'"
            .formatted(clock.instant(), next.link()));
    clock.forward(Duration.ofSeconds(1));
    emails.sendDue();
    browser.isIn(next);
  }

  private Sent replaced(Sent sent) {
    var grant =
        transactions.run(
            PracticeScope.of(both.one().id()),
            connection ->
                uploadLinks.make(
                    connection,
                    UUID.fromString(sent.request()),
                    staff.id(),
                    clock.instant().plus(Duration.ofDays(30)),
                    UUID.fromString(
                        one(
                            "SELECT sent_mark FROM transfers.request WHERE id = '%s'"
                                .formatted(sent.request())))));
    var version =
        Integer.parseInt(
            one("SELECT key_version FROM core.access_grant WHERE id = '%s'".formatted(grant)));
    var token = remember(uploadLinks.linkOf(grant, version).split("#")[1]);
    return new Sent(sent.request(), sent.address(), token, grant.toString());
  }

  /** The tenth of an address, and another one on another link at the same moment. */
  @Test
  void oneAddressOnTwoLinksAtOnceIsCountedOneByOne() throws Exception {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('link-code.wrong-tries-by-network', 10)");
    var code = new Browser().code(first);
    var otherCode = new Browser().code(second);
    enter(links(), wrong(code), "one", 1);
    helper.asAdministrator(
        """
        INSERT INTO core.network_try SELECT gen_random_uuid(), network_hash, made_at
        FROM core.network_try, generate_series(1, 8)\
        """);
    var answers =
        helper.whileLocked(
            "LOCK TABLE core.network_try IN ACCESS EXCLUSIVE MODE",
            () -> enter(links(), first, code, "two", 1),
            () -> enter(links(), second, otherCode, "three", 1));
    assertThat(List.of(answers.get(0).get(), answers.get(1).get()))
        .filteredOn(LinkAnswer.Blocked.class::isInstance)
        .hasSize(1);
  }

  /** The first of ten was nearly a whole block before the last, and the clean-up keeps it. */
  @Test
  void theLongestBlockLastsUntilItsEnd() {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('link-code.wrong-tries-by-network', 10),"
            + " ('link-code.block', 240)");
    var address = helper.otherAddress();
    var early = new Browser();
    early.address = address;
    early.open(first);
    early.enter(first, "000000");
    clock.forward(Duration.ofMinutes(239));
    var late = new Browser();
    late.address = address;
    late.open(second);
    late.enter(second, "000000");
    helper.asAdministrator(
        """
        INSERT INTO core.network_try SELECT gen_random_uuid(), network_hash, made_at
        FROM (SELECT * FROM core.network_try ORDER BY made_at DESC LIMIT 1) t,
          generate_series(1, 8)\
        """);
    clock.forward(Duration.ofMinutes(238));
    cleanNow();
    assertRefused(late.enter(second, "000000"), 429, "too-many-tries");
    clock.forward(Duration.ofMinutes(2));
    assertRefused(late.enter(second, "000000"), 422, "code-too-old");
  }

  @Test
  void thePlatformSetsTheLengthOfTheBlock() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('link-code.block', 30)");
    var browser = new Browser();
    var code = browser.code(first);
    for (var time = 0; time < 5; time++) {
      browser.enter(first, wrong(code));
    }
    clock.forward(Duration.ofMinutes(30).minusSeconds(1));
    assertRefused(browser.enter(first, code), 429, "too-many-tries");
    clock.forward(Duration.ofSeconds(1));
    browser.isIn(first);
  }

  /** Nothing keeps the old length, as the page with the settings says. */
  @Test
  void anotherLengthCountsAlsoForABlockThatRuns() {
    var browser = new Browser();
    var code = browser.code(first);
    for (var time = 0; time < 5; time++) {
      browser.enter(first, wrong(code));
    }
    clock.forward(Duration.ofMinutes(15));
    assertRefused(browser.enter(first, code), 429, "too-many-tries");
    countsNow("link-code.block", 240);
    clock.forward(Duration.ofMinutes(60));
    assertRefused(browser.enter(first, browser.code(first)), 429, "too-many-tries");
    countsNow("link-code.block", 30);
    browser.isIn(first);
  }

  // MANY_WRONG

  /** By so many visitors that none of them is blocked. */
  private void tryWrongly(Sent sent, int times) {
    for (var time = 0; time < times; time++) {
      var browser = new Browser();
      browser.open(sent);
      browser.enter(sent, "000000");
    }
  }

  private static final String OPEN_ROWS =
      """
      SELECT concat_ws(' ', (SELECT count(*) FROM core.link_visit),
        (SELECT count(*) FROM core.remembered_browser),
        (SELECT count(*) FROM core.access_code WHERE grant_id IS NOT NULL AND ended_at IS NULL))\
      """;

  @Test
  void twentyWrongOnesLockTheLinkAndStaffUnlockIt() {
    var remembered = new Browser();
    remembered.enter(first, remembered.code(first), true).then().statusCode(200);
    var other = new Browser();
    other.isIn(second);
    var code = new Browser().code(first);
    assertThat(code).isNotEqualTo("000 000");
    clock.forward(Duration.ofMinutes(1));
    tryWrongly(first, 19);
    remembered.look(first).then().statusCode(200);
    assertThat(requestPage(first).getString("sent.lockedAt")).isNull();

    clock.forward(Duration.ofSeconds(1));
    var last = new Browser();
    last.open(first);
    assertRefused(last.enter(first, "000000"), 409, "link-changed");
    var lockedAt = clock.instant().toString();
    last.open(first)
        .then()
        .statusCode(200)
        .body("state", equalTo("LOCKED"))
        .body("practice.name", equalTo(PRACTICE))
        .body("practice.phone", equalTo(PHONE))
        .body("visit", nullValue());
    // Nobody gets in: not with the right code, and not where it was open or remembered.
    assertRefused(last.enter(first, code), 409, "link-changed");
    assertRefused(last.askForCode(first, 2), 409, "link-changed");
    assertRefused(remembered.look(first), 401, "not-signed-in");
    assertRefused(remembered.resume(first), 403, "link-refused");
    remembered.open(first).then().body("state", equalTo("LOCKED")).body("visit", nullValue());
    // The other Request goes on.
    other.look(second).then().statusCode(200);
    assertThat(one(OPEN_ROWS)).isEqualTo("1 0 0");
    assertThat(historyOf(first))
        .endsWith(
            "LINK_WRONG_CODES VISITOR {\"WRONG_TRIES\": 10}",
            "LINK_LOCKED VISITOR {\"WRONG_TRIES\": 20}");

    var page = requestPage(first);
    assertThat(page.getString("sent.lockedAt")).isEqualTo(lockedAt);
    assertThat(page.getString("status")).isEqualTo("OPENED");
    assertThat(page.getString("history[0].event")).isEqualTo("LINK_LOCKED");
    assertThat(lockedInTheList()).containsExactly(first.request());

    // An older page, another practice and the Super Admin change nothing.
    assertRefused(unlock(first, "2026-12-24T01:00:00Z"), 409, "request-changed");
    var theirs = practices.person(both.other(), "STAFF");
    var asked = Map.of("pressedBy", theirs.email(), "lockedAt", lockedAt);
    var theirPath =
        "/api/staff/practices/%s/requests/%s/unlock".formatted(both.other().id(), first.request());
    assertRefused(
        postIn(practices.sessionOf(theirs), path(first.request(), "unlock"), asked),
        404,
        "not-found");
    assertRefused(postIn(practices.sessionOf(theirs), theirPath, asked), 404, "not-found");
    // The page belongs to somebody who has signed out since.
    assertRefused(
        postIn(
            session,
            path(first.request(), "unlock"),
            Map.of("pressedBy", theirs.email(), "lockedAt", lockedAt)),
        404,
        "not-found");

    clock.forward(Duration.ofMinutes(5));
    unlock(first, lockedAt).then().statusCode(204);
    // The answer was lost.
    unlock(first, lockedAt).then().statusCode(204);
    assertThat(historyOf(first))
        .filteredOn(entry -> entry.startsWith("LINK_UNLOCKED"))
        .containsExactly("LINK_UNLOCKED PERSON {}");
    assertThat(requestPage(first).getString("sent.lockedAt")).isNull();
    assertThat(lockedInTheList()).isEmpty();

    // Nothing comes back, and a new code opens it.
    clock.forward(Duration.ofMinutes(1));
    remembered.open(first).then().body("state", equalTo("WORKS")).body("visit", nullValue());
    assertRefused(remembered.enter(first, code), 422, "code-too-old");
    // The count begins at zero.
    tryWrongly(first, 19);
    remembered.open(first).then().body("state", equalTo("WORKS"));
    clock.forward(Duration.ofHours(1));
    remembered.isIn(first);
    tryWrongly(first, 1);
    remembered.open(first).then().body("state", equalTo("LOCKED"));
    // And an old page doesn't undo the second lock.
    assertRefused(unlock(first, lockedAt), 409, "request-changed");
  }

  /** Blocked by their own wrong ones, and with no code left for this hour. No time passes. */
  @Test
  void afterUnlockingTheSameVisitorGoesOnAtOnce() {
    var browser = new Browser();
    for (var time = 0; time < 3; time++) {
      browser.code(first);
    }
    assertRefused(browser.askForCode(first, 3), 429, "code-limit");
    for (var time = 0; time < 5; time++) {
      browser.enter(first, "000000");
    }
    assertRefused(browser.enter(first, "000000"), 429, "too-many-tries");
    tryWrongly(first, 15);
    browser.open(first).then().body("state", equalTo("LOCKED"));
    unlock(first, clock.instant().toString()).then().statusCode(204);
    browser.isIn(first);
  }

  /** Twenty by anybody are also twenty by one who goes on after each block. */
  @Test
  void oneVisitorAloneCanReachTheLock() {
    var browser = new Browser();
    browser.open(first);
    for (var block = 0; block < 4; block++) {
      browser.open(first).then().body("state", equalTo("WORKS"));
      for (var time = 0; time < 5; time++) {
        browser.enter(first, "000000");
      }
      clock.forward(Duration.ofMinutes(61));
    }
    browser.open(first).then().body("state", equalTo("LOCKED"));
  }

  @Test
  void staffSeeTenWrongOnesOnceADay() {
    tryWrongly(first, 9);
    assertThat(historyOf(first)).isEmpty();
    tryWrongly(first, 5);
    assertThat(historyOf(first)).containsExactly("LINK_WRONG_CODES VISITOR {\"WRONG_TRIES\": 10}");
    clock.forward(Duration.ofDays(1).plusSeconds(1));
    tryWrongly(first, 9);
    assertThat(historyOf(first)).hasSize(1);
    tryWrongly(first, 1);
    assertThat(historyOf(first)).hasSize(2);
  }

  /** Staff can't help the Old Practice by unlocking it, so they aren't asked to. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.access_grant SET expires_at = '2026-12-24T01:00:30Z' WHERE purpose = 'UPLOAD'",
        "UPDATE core.access_grant SET ended_at = made_at, end_reason = 'REPLACED' WHERE purpose = 'UPLOAD'",
        "DELETE FROM transfers.directory_address",
        ANOTHER_ADDRESS,
        SAME_ADDRESS
      })
  void aLockThatNobodyCanUndoIsNotShown(String what) {
    tryWrongly(first, 20);
    var lockedAt = clock.instant().toString();
    assertThat(lockedInTheList()).containsExactly(first.request());
    clock.forward(Duration.ofMinutes(1));
    happens(what);
    assertThat(lockedInTheList()).isEmpty();
    assertThat(requestPage(first).getString("sent.lockedAt")).isNull();
    assertRefused(unlock(first, lockedAt), 409, "request-changed");
    assertThat(historyOf(first)).noneMatch(entry -> entry.startsWith("LINK_UNLOCKED"));
  }

  private List<String> lockedInTheList() {
    var answer = postIn(session, path("list", "").replaceAll("/$", ""), Map.of("list", "OPEN"));
    answer.then().statusCode(200);
    return answer.jsonPath().getList("requests.findAll { it.locked }.id");
  }

  @Test
  void onlyTheTriesOfADayCount() {
    var browser = new Browser();
    browser.code(first);
    tryWrongly(first, 10);
    clock.forward(Duration.ofHours(12));
    tryWrongly(first, 9);
    clock.forward(Duration.ofHours(12).plusSeconds(1));
    tryWrongly(first, 9);
    browser.open(first).then().body("state", equalTo("WORKS"));
    tryWrongly(first, 2);
    browser.open(first).then().body("state", equalTo("LOCKED"));
  }

  // TRIES_AT_ONCE, and other things at the same moment

  /** Its own service for each, so that only the database counts. */
  private RequestLinks links() {
    return links(codes);
  }

  private RequestLinks links(AccessCodes codes) {
    return new RequestLinks(
        transactions, uploadLinks, visits, tries, codes, lifecycle, history, gate, clock);
  }

  private static LinkVisitor visitor(String browser, int address) {
    return new LinkVisitor(browser, InetAddress.ofLiteral("203.0.113." + address));
  }

  /** A browser without any secret. */
  private static final RequestLinks.Browser EMPTY =
      new RequestLinks.Browser() {
        @Override
        public String visit(UUID link) {
          return null;
        }

        @Override
        public String remembered(UUID link) {
          return null;
        }
      };

  private LinkAnswer enter(RequestLinks links, String code, String browser, int address) {
    return enter(links, first, code, browser, address);
  }

  private static LinkAnswer enter(
      RequestLinks links, Sent sent, String code, String browser, int address) {
    return links.enter(
        UUID.fromString(sent.link()), sent.token(), code, false, EMPTY, visitor(browser, address));
  }

  private List<LinkAnswer> fiftyAtOnce(boolean isOneVisitor, String code) throws Exception {
    var running = new ArrayList<Future<LinkAnswer>>();
    try (var callers = Executors.newFixedThreadPool(10)) {
      for (var number = 0; number < 50; number++) {
        var visitor = isOneVisitor ? 1 : number;
        running.add(callers.submit(() -> enter(links(), code, "browser " + visitor, visitor)));
      }
    }
    var answers = new ArrayList<LinkAnswer>();
    for (var one : running) {
      answers.add(one.get());
    }
    return answers;
  }

  @Test
  void fiftyTriesOfOneVisitorAtOnceAreFive() throws Exception {
    var code = new Browser().code(first);
    var answers = fiftyAtOnce(true, wrong(code));
    assertThat(answers).filteredOn(LinkAnswer.WrongCode.class::isInstance).hasSize(4);
    assertThat(answers).filteredOn(LinkAnswer.Blocked.class::isInstance).hasSize(46);
    assertThat(count("core.link_try")).isEqualTo("5");
    assertThat(count("core.network_try")).isEqualTo("5");
  }

  @Test
  void fiftyVisitorsAtOnceCompareNoMoreThanTwenty() throws Exception {
    var code = new Browser().code(first);
    var answers = fiftyAtOnce(false, wrong(code));
    assertThat(answers)
        .filteredOn(LinkAnswer.WrongCode.class::isInstance)
        .hasSizeLessThanOrEqualTo(19);
    assertThat(answers)
        .allMatch(one -> one instanceof LinkAnswer.WrongCode || one instanceof LinkAnswer.Changed);
    assertThat(count("core.link_try")).isEqualTo("20");
    assertThat(count(GRANTS + " AND locked_at IS NOT NULL")).isEqualTo("1");
    // The one for Staff only comes when the first ten were judged before the lock.
    assertThat(historyOf(first))
        .endsWith("LINK_LOCKED VISITOR {\"WRONG_TRIES\": 20}")
        .hasSizeLessThanOrEqualTo(2)
        .doesNotHaveDuplicates();
  }

  /** Something failed between the last try and the lock. The next one locks it, whatever it is. */
  @Test
  void aCrashAfterCountingStillLeadsToTheLock() {
    var browser = new Browser();
    var code = browser.code(first);
    clock.forward(Duration.ofMinutes(1));
    tryWrongly(first, 19);
    helper.asAdministrator(
        """
        INSERT INTO core.link_try (id, grant_id, browser_hash, network_hash, made_at, practice_id)
        SELECT gen_random_uuid(), grant_id, sha256('other'), sha256('other'), made_at, practice_id
        FROM core.link_try LIMIT 1\
        """);
    assertRefused(browser.enter(first, code), 409, "link-changed");
    browser.open(first).then().body("state", equalTo("LOCKED")).body("visit", nullValue());
  }

  /** The twentieth wrong one and the right one at the same moment, in both orders. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theRightCodeWhileTheLinkIsLocked(boolean isWrongFirst) throws Exception {
    var code = new Browser().code(first);
    clock.forward(Duration.ofMinutes(1));
    tryWrongly(first, 19);
    Callable<LinkAnswer> wrong = () -> enter(links(), wrong(code), "one", 1);
    Callable<LinkAnswer> right = () -> enter(links(), code, "two", 2);
    var lock = "SELECT 1 FROM " + GRANTS + " FOR UPDATE";
    var answers =
        isWrongFirst
            ? helper.whileLocked(lock, wrong, right)
            : helper.whileLocked(lock, right, wrong);
    var given = new ArrayList<LinkAnswer>();
    for (var answer : answers) {
      given.add(answer.get());
    }
    var lockedAt = one("SELECT locked_at FROM " + GRANTS + " AND id = '" + first.link() + "'");
    if (lockedAt == null) {
      // The right one was taken back before the other was judged, so there were only nineteen.
      assertThat(given).anyMatch(LinkAnswer.Shown.class::isInstance);
      assertThat(count("core.link_try")).isEqualTo("19");
    } else {
      assertThat(one(OPEN_ROWS)).isEqualTo("0 0 0");
      // The right one can be taken back after the lock. A try that isn't compared yet counts for
      // the
      // next one, or a crash could give one for free, so the lock can come one wrong one too early.
      assertThat(count("core.link_try")).isIn("19", "20", "21");
    }
    // Never open and locked.
    assertThat(count("core.link_visit") + (lockedAt == null)).isNotEqualTo("1false");
  }

  /** Whichever is first, the link is open for a new code afterwards. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void unlockingBesideAWrongTry(boolean isUnlockedFirst) throws Exception {
    new Browser().code(first);
    clock.forward(Duration.ofMinutes(1));
    tryWrongly(first, 20);
    var lockedAt = clock.instant().toString();
    clock.forward(Duration.ofMinutes(1));
    Callable<Integer> unlock = () -> unlock(first, lockedAt).statusCode();
    Callable<Integer> tried =
        () -> {
          enter(links(), "000000", "late", 1);
          return 204;
        };
    var lock = "SELECT 1 FROM " + GRANTS + " FOR UPDATE";
    var answers =
        isUnlockedFirst
            ? helper.whileLocked(lock, unlock, tried)
            : helper.whileLocked(lock, tried, unlock);
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(204);
    }
    new Browser().open(first).then().body("state", equalTo("WORKS"));
    assertThat(historyOf(first)).filteredOn(entry -> entry.startsWith("LINK_LOCKED")).hasSize(1);
  }

  @Test
  void theSameRightCodeTwiceAtOnceOpensOneVisit() throws Exception {
    var code = new Browser().code(first);
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM " + GRANTS + " FOR UPDATE",
            () -> enter(links(), code, "one", 1),
            () -> enter(links(), code, "one", 1));
    // Only one gets the new secret. The page sends nothing twice at once.
    var given = List.of(answers.get(0).get(), answers.get(1).get());
    assertThat(given).filteredOn(LinkAnswer.Shown.class::isInstance).hasSize(1);
    assertThat(given).filteredOn(LinkAnswer.CodeTooOld.class::isInstance).hasSize(1);
    assertThat(count("core.link_visit") + count("core.link_try")).isEqualTo("10");
    assertThat(historyOf(first)).hasSize(2);
    // Two browsers with one code: only one of them gets in.
    var next = new Browser().code(first);
    var two =
        helper.whileLocked(
            "SELECT 1 FROM " + GRANTS + " FOR UPDATE",
            () -> enter(links(), next, "two", 2),
            () -> enter(links(), next, "three", 3));
    assertThat(List.of(two.get(0).get(), two.get(1).get()))
        .filteredOn(LinkAnswer.Shown.class::isInstance)
        .hasSize(1);
  }

  /** The address was replaced after the code was compared, and before anything opened. */
  @Test
  void anAddressReplacedBetweenTheCodeAndTheEntryOpensNothing() throws Exception {
    var code = new Browser().code(first);
    var answer = new AtomicReference<LinkAnswer>();
    helper.whileItChanges(
        // As everything that changes an address does it: see Addresses.hold.
        "SELECT pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0));"
                .formatted(both.one().directoryEntry())
            + practices.replacementOf(
                both.one(), both.one().directoryEntry(), "another@old.example"),
        () -> {
          answer.set(enter(links(), code, "one", 1));
          return null;
        });
    assertThat(answer.get()).isInstanceOf(LinkAnswer.Changed.class);
    assertThat(statusOf(first)).isEqualTo("SENT");
    assertThat(count("core.link_visit")).isEqualTo("0");
    new Browser()
        .open(first)
        .then()
        .body("state", equalTo("ENDED"))
        .body("practice.name", equalTo(PRACTICE));
  }

  /** The practice is suspended while a remembered browser opens the link. */
  @Test
  void aSuspensionBesideARememberedBrowserLeavesNothingOpen() throws Exception {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true).then().statusCode(200);
    browser.close();
    var state =
        helper.whileItChanges(
            "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
                .formatted(both.one().id()),
            () -> browser.open(first).jsonPath().getString("state"));
    assertThat(state).isEqualTo("ON_HOLD");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    assertThat(one(OPEN_ROWS)).startsWith("0 0 ");
    browser.open(first).then().body("state", equalTo("WORKS")).body("visit", nullValue());
  }

  // TWO_REQUESTS

  @Test
  void twoRequestsInOneBrowserNeverMix() {
    var browser = new Browser();
    browser.isIn(first);
    browser.isIn(second);
    browser.look(first).then().statusCode(200);
    clock.forward(Duration.ofMinutes(30));
    browser.stay(second).then().body("secondsLeft", equalTo(3600));
    // Only that one.
    browser.look(first).then().body("secondsLeft", equalTo(1800));
    browser.leave(first).then().statusCode(204);
    assertRefused(browser.look(first), 401, "not-signed-in");
    browser.look(second).then().statusCode(200);
    assertThat(historyOf(first)).hasSize(2);
    assertThat(historyOf(second)).hasSize(2);
  }

  /** Both windows opened their link before either answer came, so each got its own cookies. */
  @Test
  void twoWindowsThatOpenTwoLinksAtOnceBothGoOn() {
    var one = new Browser();
    var other = new Browser();
    var code = one.code(first);
    var otherCode = other.code(second);
    // The browser keeps the later ones, and sends them for both.
    one.cookies.putAll(other.cookies);
    one.enter(first, code).then().statusCode(200);
    other.enter(second, otherCode).then().statusCode(200);
    one.cookies.putAll(other.cookies);
    one.look(first).then().statusCode(200);
    one.look(second).then().statusCode(200);
  }

  // ENDED

  /** What happened, the state that the page hears, and whether it may say who asks. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "DELETE FROM transfers.directory_address | ENDED | true",
        ANOTHER_ADDRESS + " | ENDED | true",
        SAME_ADDRESS + " | ENDED | true",
        "UPDATE core.access_grant SET expires_at = '2026-12-24T01:00:30Z' WHERE purpose = 'UPLOAD' | EXPIRED | true",
        "UPDATE core.access_grant SET ended_at = made_at, end_reason = 'REPLACED' WHERE purpose = 'UPLOAD' | ENDED | true",
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF' | STOPPED | true",
        TwoPractices.MARKED + " | ON_HOLD | true",
        "UPDATE core.practice SET status = 'SUSPENDED' | ON_HOLD | false"
      })
  void whatHasEndedOpensNothingAndSaysWhomToPhone(String what, String state, boolean says) {
    var open = new Browser();
    open.enter(first, open.code(first), true).then().statusCode(200);
    var other = new Browser();
    var code = other.code(first);
    clock.forward(Duration.ofMinutes(1));
    var sent = SentEmails.all().size();
    happens(what);

    for (var browser : List.of(open, other)) {
      browser
          .open(first)
          .then()
          .statusCode(200)
          .body("state", equalTo(state))
          .body("practice.name", says ? equalTo(PRACTICE) : nullValue())
          .body("practice.phone", says ? equalTo(PHONE) : nullValue())
          .body("codeOpen", equalTo(false))
          .body("visit", nullValue());
      assertRefused(browser.askForCode(first, 2), 409, "link-changed");
      assertRefused(browser.enter(first, code), 409, "link-changed");
      assertRefused(browser.look(first), 401, "not-signed-in");
      assertRefused(browser.stay(first), 401, "not-signed-in");
    }
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(sent);
    assertThat(count("core.link_try")).isEqualTo("0");
    if (!state.equals("ON_HOLD") || !says) {
      // For good.
      assertThat(one(OPEN_ROWS)).startsWith("0 0 ");
    }
  }

  /** Somebody else may read that mailbox since then, and nobody used the link in between. */
  @Test
  void theSameAddressAfterAReversalNeedsAnotherSending() {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true).then().statusCode(200);
    happens(SAME_ADDRESS);
    assertRefused(browser.look(first), 401, "not-signed-in");
    assertRefused(browser.stay(first), 401, "not-signed-in");
    browser.open(first).then().body("state", equalTo("ENDED")).body("visit", nullValue());
    assertThat(count("core.link_visit") + count("core.remembered_browser")).isEqualTo("00");
  }

  /** What the link is good for, and whether Staff can do something about its lock. */
  @ParameterizedTest
  @EnumSource(Status.class)
  void onlySomeStatusesLetTheLinkWork(Status status) {
    var works =
        switch (status) {
          case SENT, OPENED, CANNOT_UPLOAD, BEING_CHECKED -> true;
          case WAITING_FOR_SIGNATURE,
              NEW_FROM_WEBSITE,
              READY_TO_SEND,
              REFUSED,
              RECEIVED,
              NOT_COLLECTED,
              COMPLETE,
              CLOSED ->
              false;
        };
    // Not every step is possible yet, so the triggers rest.
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = '%s', closed_reason = %s WHERE id = '%s'\
        """
            .formatted(
                status, status == Status.CLOSED ? "'CLOSED_BY_STAFF'" : "NULL", first.request()));
    // Here Staff closed it.
    var over = status == Status.CLOSED ? "STOPPED" : "ENDED";
    var browser = new Browser();
    browser.open(first).then().body("state", equalTo(works ? "WORKS" : over));
    if (!works) {
      assertRefused(browser.askForCode(first, 0), 409, "link-changed");
      assertRefused(browser.enter(first, "000000"), 409, "link-changed");
    }
    helper.asAdministrator(
        "UPDATE core.access_grant SET locked_at = '%s' WHERE id = '%s'"
            .formatted(clock.instant(), first.link()));
    browser.open(first).then().body("state", equalTo(works ? "LOCKED" : over));
    assertThat(requestPage(first).getString("sent.lockedAt") != null).isEqualTo(works);
  }

  /** The practice typed another name and phone since, and nobody has checked those. */
  @Test
  void itShowsTheDetailsThatWereChecked() {
    helper.asAdministrator(
        "UPDATE core.practice SET name = 'Unchecked Name' WHERE id = '%s'"
            .formatted(both.one().id()));
    helper.asAdministrator(
        "UPDATE core.practice SET phone = '0255507777' WHERE id = '%s'".formatted(both.one().id()));
    new Browser()
        .open(first)
        .then()
        .body("practice.name", equalTo(PRACTICE))
        .body("practice.phone", equalTo(PHONE));
  }

  /** G-9 and G-10: whatever was open before stays closed when the practice may go on. */
  @Test
  void aSuspensionEndsWhatWasOpenForGood() {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true).then().statusCode(200);
    var other = new Browser();
    var code = other.code(first);
    other.askForCode(first, 2).then().statusCode(200);
    var sent = SentEmails.all().size();
    practices.suspend(both.one());
    assertThat(one(OPEN_ROWS)).isEqualTo("0 0 0");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    assertRefused(browser.look(first), 401, "not-signed-in");
    browser.open(first).then().body("state", equalTo("WORKS")).body("visit", nullValue());
    // Nor does a code from before open anything, or leave now.
    assertRefused(other.enter(first, code), 422, "code-too-old");
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(sent);
    assertThat(historyOf(first)).noneMatch(entry -> entry.startsWith("LINK_CODE"));
  }

  /**
   * Whoever suspends may not be in the scope of the practice, where the rows are hidden. The rights
   * and the policy stand for those that Story 6.2 gives.
   */
  @Test
  void aSuspensionByThePlatformEndsEverythingToo() throws Exception {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true).then().statusCode(200);
    new Browser().code(first);
    try (var connection = helper.administratorDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      // It refuses the platform. What is tried here is only the rule below it.
      statement.execute("ALTER TABLE core.practice DISABLE TRIGGER check_stop");
      statement.execute(
          "CREATE POLICY platform ON core.practice TO filesacross_app USING (core.is_platform())");
      statement.execute("SET LOCAL ROLE filesacross_app");
      statement.execute("SELECT set_config('filesacross.practice', 'platform', true)");
      assertThat(
              statement.executeUpdate(
                  "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
                      .formatted(both.one().id())))
          .isEqualTo(1);
      try (var answer = statement.executeQuery("SELECT core.is_platform()")) {
        answer.next();
        // It goes on in its own scope.
        assertThat(answer.getBoolean(1)).isTrue();
      }
      statement.execute("RESET ROLE");
      try (var answer = statement.executeQuery(OPEN_ROWS)) {
        answer.next();
        assertThat(answer.getString(1)).isEqualTo("0 0 0");
      }
      connection.rollback();
    }
  }

  @Test
  void whatWasSentGoesOnWhenTheProductIsSwitchedOff() {
    practices.switchOff(both.one());
    var browser = new Browser();
    browser.isIn(first);
    browser.look(first).then().statusCode(200);
  }

  // The keys

  /** Without the key, all six digits can be tried and none fits. */
  @Test
  void aStolenDatabaseGivesNoCodes() {
    var browser = new Browser();
    var code = browser.code(first).replace(" ", "");
    var stored =
        transactions.run(
            PracticeScope.of(both.one().id()),
            connection -> codes.open(connection, UUID.fromString(first.link())));
    assertThat(codes.rightOne(stored, code)).isPresent();
    var id = stored.getFirst().id();
    assertThat(
            one(
                """
                SELECT count(*) FROM core.access_code, generate_series(0, 999999) n,
                  LATERAL (SELECT lpad(n::text, 6, '0') AS digits) d
                WHERE id = '%s' AND code_hash IN (sha256(digits::bytea),
                  sha256((id::text || digits)::bytea), sha256(('code OPEN_LINK ' || id || ' ' || digits)::bytea))\
                """
                    .formatted(id)))
        .isEqualTo("0");
    var stranger = new AccessCodes(outbox, new LinkKeys(1, "another key", null), clock);
    assertThat(stranger.rightOne(stored, code)).isEmpty();
    // A code is good for one thing only.
    var hash = stored.getFirst();
    assertThat(
            codes.rightOne(
                List.of(
                    new Hashed(
                        Purpose.CONFIRM_REPLY_INBOX, hash.id(), hash.hash(), hash.keyVersion())),
                code))
        .isEmpty();
  }

  @Test
  void aCodeFromBeforeTheKeyWasReplacedStillWorks() {
    var code = new Browser().code(first);
    var newer = new AccessCodes(outbox, new LinkKeys(2, "another", "dev-only-link-key"), clock);
    assertThat(enter(links(newer), code, "one", 1))
        .isInstanceOfSatisfying(
            LinkAnswer.Shown.class, shown -> assertThat(shown.visit()).isNotNull());
    var next = new Browser().code(first);
    var newest = new AccessCodes(outbox, new LinkKeys(3, "third", "another"), clock);
    assertThat(enter(links(newest), next, "two", 2)).isInstanceOf(LinkAnswer.WrongCode.class);
  }

  /** Neither the token of a link nor the one of a browser stands anywhere. */
  @Test
  void theDatabaseHoldsNoToken() {
    var browser = new Browser();
    browser.enter(first, browser.code(first), true);
    var rows =
        String.join(
            "\n",
            helper.asAdministrator(
                """
                SELECT t::text FROM core.access_grant t UNION ALL SELECT t::text FROM core.link_visit t
                UNION ALL SELECT t::text FROM core.remembered_browser t
                UNION ALL SELECT t::text FROM core.link_try t
                UNION ALL SELECT t::text FROM core.history t UNION ALL SELECT t::text FROM core.email t\
                """));
    assertThat(rows)
        .doesNotContain(first.token(), browser.address)
        .doesNotContain(browser.visitOf(first).split("\\.")[1])
        .doesNotContain(browser.cookies.get(LINK_REMEMBERED + first.link()).split("\\.")[1])
        .doesNotContain(browser.cookies.get(LINK_BROWSER));
    assertThat(keys).asString().doesNotContain("dev-only");
  }
}
