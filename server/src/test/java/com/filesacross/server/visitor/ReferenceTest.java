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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.access.LinkTries;
import com.filesacross.core.access.LinkVisitor;
import com.filesacross.core.access.LinkVisits;
import com.filesacross.core.access.ReferenceTries;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ReferenceAnswer;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.RequestLinks;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.TypedReferences;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An Old Practice opens a Request by typing its Reference (Story 3.6, AD-12). Until the right code,
 * nothing tells a real one from an invented one: not what is said, and not the work.
 */
@ServerTest
class ReferenceTest {

  private static final String PRACTICE = "Invented Practice One";
  private static final String PHONE = "(02) 5550 1199";
  private static final String INVENTED = "WWW-222";
  private static final Duration TEN_DAYS = Duration.ofDays(10);
  private static final String GRANTS = "core.access_grant WHERE purpose = 'UPLOAD'";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject DataSource dataSource;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Sendings sendings;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Outbox outbox;
  @Inject UploadLinks uploadLinks;
  @Inject LinkVisits visits;
  @Inject LinkTries linkTries;
  @Inject ReferenceTries tries;
  @Inject LinkKeys keys;
  @Inject AccessCodes codes;
  @Inject History history;
  @Inject Gate gate;
  @Inject ReferenceWork work;

  private Both both;
  private Person staff;
  private String session;
  private String request;
  private String reference;
  private String address;
  private String token;
  private String link;

  @BeforeEach
  void aSentRequest() {
    // Later, because some of these press the real button that suspends.
    helper.startEmptyLater();
    both = practices.add();
    practices.nothingIsSigned();
    practices.checkCompletely(both.one(), "0255501199");
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    request = both.one().request().toString();
    reference = one("SELECT reference FROM transfers.request WHERE id = '%s'".formatted(request));
    helper.asAdministrator("DELETE FROM core.email");
    address = practices.confirmAddress(both.one(), both.one().directoryEntry());
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection, Actor.VISITOR, UUID.fromString(request), Status.READY_TO_SEND, null);
          return null;
        });
    postIn(
            session,
            staffPath("send"),
            Map.of("pressedBy", staff.email(), "address", address, "urgent", false, "version", 0))
        .then()
        .statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    SentEmails.clear();
    emails.sendDue();
    token = remember(SentEmails.all().getLast().text().split("/upload#")[1].split("\\s")[0]);
    link = one("SELECT id FROM " + GRANTS + " AND subject_id = '%s'".formatted(request));
    SentEmails.clear();
    helper.asAdministrator("TRUNCATE core.history");
    // The email arrives after the link was made. What was typed before says nothing about it.
    clock.forward(Duration.ofSeconds(1));
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String staffPath(String what) {
    return "/api/staff/practices/%s/requests/%s/%s".formatted(both.one().id(), request, what);
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String count(String table) {
    return one("SELECT count(*) FROM " + table);
  }

  private List<String> historyOfRequest() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(request));
  }

  /** What a browser keeps, and where it is. */
  private final class Browser {

    private final Map<String, String> cookies = new TreeMap<>();
    private String address = helper.otherAddress();

    /** One that was there before. */
    private Browser() {
      cookies.put(LINK_BROWSER, remember(UUID.randomUUID() + "-invtok"));
    }

    private Response call(String path, Object body) {
      var call =
          on(VISITOR_HOST)
              .header("Origin", VISITOR_ORIGIN)
              .header("X-Forwarded-For", address)
              .contentType("application/json");
      if (!cookies.isEmpty()) {
        var all = new ArrayList<String>();
        cookies.forEach((name, value) -> all.add(name + "=" + value));
        call.header("Cookie", String.join("; ", all));
      }
      var answer = call.body(body).request("POST", "/api/visitor" + path);
      answer
          .getDetailedCookies()
          .forEach(cookie -> cookies.put(cookie.getName(), remember(cookie.getValue())));
      return answer;
    }

    private Response ask(String typed) {
      return ask(typed, UUID.randomUUID());
    }

    private Response ask(String typed, UUID press) {
      return call("/references/ask", Map.of("reference", typed, "press", press));
    }

    private Response enter(String typed, String code) {
      return enter(typed, code, false);
    }

    private Response enter(String typed, String code, boolean remember) {
      return call(
          "/references/enter", Map.of("reference", typed, "code", code, "remember", remember));
    }

    private Response openLink() {
      return call("/links/open", Map.of("token", token, "reopen", true));
    }

    private Response enterByLink(String code) {
      return call(
          "/links/" + link + "/enter", Map.of("token", token, "code", code, "remember", false));
    }

    private Response askByLink() {
      var before = openLink().jsonPath().getInt("codesSent");
      return call("/links/" + link + "/code", Map.of("token", token, "codesSent", before));
    }

    private void close() {
      cookies.keySet().removeIf(name -> name.startsWith(LINK_VISIT));
    }
  }

  /**
   * What the server does by itself within a few seconds. Gives the codes that left. What the
   * Patient hears of the Request can leave too, and it is no code.
   */
  private List<String> later() {
    var before = SentEmails.all();
    work.runDue();
    emails.sendDue();
    return people.others().stream()
        .filter(email -> !before.contains(email))
        .map(SentEmails::codeIn)
        .toList();
  }

  private String codeByReference(Browser browser) {
    browser.ask(reference).then().statusCode(200);
    var sent = later();
    assertThat(sent).hasSize(1);
    return sent.getFirst();
  }

  private static String wrong(String right) {
    return right.replace(" ", "").equals("111111") ? "222222" : "111111";
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  // AC 1 and 2: every kind of Reference

  private static final String NOT_SENT = "NEVER SENT";
  private static final String LIMIT = "THREE CODES IN THIS HOUR";
  private static final String ANOTHER_ADDRESS = "ANOTHER ADDRESS";
  private static final String HELD = "SOMEBODY WANTS TO REPLACE THE ADDRESS";
  private static final String HOLD_ENDED = "HELD FOR TWO DAYS, AND WORKS AGAIN";
  private static final String TRIED_BY_LINK = "WRONG CODES BY LINK";
  private static final String TWENTY = "TWENTY WRONG CODES BY LINK, NOT LOCKED YET";

  /** The time of the link is over, and what was sent before is being checked. */
  private static final String FINISHING =
      "UPDATE core.access_grant SET expires_at = made_at + interval '1 minute'"
          + " WHERE purpose = 'UPLOAD'; UPDATE transfers.request SET status = 'BEING_CHECKED'"
          + " WHERE status = 'SENT'";

  private static final String STATUS = "STATUS ";
  private static final String SUSPENDED = "SUSPENDED BY THE SUPER ADMIN";
  private static final String SUSPENSION_ENDED = "SUSPENDED FOR TEN DAYS, AND WORKS AGAIN";

  static Stream<String> kinds() {
    return Stream.concat(
        Stream.of(
            "OPEN",
            "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'",
            "UPDATE core.access_grant SET unlocked_at = made_at + interval '2 minutes'"
                + " WHERE purpose = 'UPLOAD'",
            "UPDATE core.practice SET status = 'SUSPENDED'",
            TwoPractices.MARKED,
            "DELETE FROM transfers.directory_address",
            "UPDATE core.access_grant SET expires_at = made_at + interval '1 minute'"
                + " WHERE purpose = 'UPLOAD'",
            "UPDATE core.access_grant SET ended_at = made_at, end_reason = 'REPLACED'"
                + " WHERE purpose = 'UPLOAD'",
            FINISHING,
            ANOTHER_ADDRESS,
            HELD,
            HOLD_ENDED,
            NOT_SENT,
            LIMIT,
            TRIED_BY_LINK,
            TWENTY,
            SUSPENDED,
            SUSPENSION_ENDED),
        Stream.of(Status.values()).map(status -> STATUS + status));
  }

  /** Not every step is possible yet, so the triggers rest. */
  private void withoutTriggers(String sql) {
    helper.asAdministrator("SET LOCAL session_replication_role = replica; " + sql);
  }

  private static final String SUPER_ADMIN = "SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'";

  /** For the first time, it writes to the History, so nobody may hold that. */
  private void superAdminIsThere() {
    if (helper.asAdministrator(SUPER_ADMIN).isEmpty()) {
      helper.account();
    }
  }

  /** A new session each time, because the last one can be long over. */
  private Response asSuperAdmin(String what, Map<String, ?> body) {
    superAdminIsThere();
    var superAdmin = new Person(UUID.fromString(one(SUPER_ADMIN)), SignInHelper.EMAIL, null);
    return postIn(
        practices.sessionOf(superAdmin),
        "/api/staff/practices/" + both.one().id() + "/" + what,
        body);
  }

  private void suspend() {
    asSuperAdmin("suspend", Map.of("reason", "Invented")).then().statusCode(200);
  }

  private void endSuspension() {
    var stop = one("SELECT id FROM core.practice_stop WHERE ended_at IS NULL");
    asSuperAdmin("suspend/end", Map.of("stop", stop, "resetsDone", true)).then().statusCode(200);
  }

  private void suspendedFor(Duration time) {
    suspend();
    clock.forward(time);
    endSuspension();
  }

  private void make(String kind) {
    var browser = new Browser();
    switch (kind) {
      case "OPEN" -> {}
      case NOT_SENT ->
          withoutTriggers(
              "DELETE FROM core.access_code WHERE grant_id IS NOT NULL; DELETE FROM " + GRANTS);
      case ANOTHER_ADDRESS -> {
        var entry = both.one().directoryEntry();
        practices.replaceAddress(both.one(), entry, "another." + address);
      }
      case HELD, HOLD_ENDED -> {
        // By another practice, as if it knew that this one waits.
        practices.proposeAddress(both.other(), both.one().directoryEntry(), "another." + address);
        if (kind.equals(HOLD_ENDED)) {
          clock.forward(Duration.ofDays(2));
          practices.takeBackAddress(both.one().directoryEntry());
        }
      }
      case LIMIT -> {
        for (var time = 0; time < 2; time++) {
          browser.askByLink().then().statusCode(200);
        }
      }
      case TRIED_BY_LINK -> {
        for (var time = 0; time < 3; time++) {
          tester().enterByLink("000000").then().statusCode(422);
        }
      }
      case TWENTY ->
          helper.asAdministrator(
              """
              INSERT INTO core.link_try (id, grant_id, browser_hash, network_hash, made_at,
                practice_id)
              SELECT gen_random_uuid(), id, sha256('other'), sha256('other'), '%s', practice_id
              FROM core.access_grant, generate_series(1, 20) WHERE id = '%s'\
              """
                  .formatted(clock.instant(), link));
      case SUSPENDED -> suspend();
      case SUSPENSION_ENDED -> suspendedFor(TEN_DAYS);
      default -> {
        if (kind.startsWith(STATUS)) {
          var status = Status.valueOf(kind.substring(STATUS.length()));
          withoutTriggers(
              "UPDATE transfers.request SET status = '%s', closed_reason = %s WHERE id = '%s'"
                  .formatted(
                      status, status == Status.CLOSED ? "'CLOSED_BY_STAFF'" : "NULL", request));
        } else {
          withoutTriggers(kind);
        }
      }
    }
  }

  /** The one whose answers are compared: always the same browser at the same address. */
  private Browser tester() {
    var browser = new Browser();
    browser.cookies.put(LINK_BROWSER, "t".repeat(43));
    browser.address = "203.0.113.77";
    return browser;
  }

  private static String all(Response answer) {
    var headers = new ArrayList<String>();
    answer
        .getHeaders()
        .forEach(header -> {
          // The server's own clock isn't the one of the test.
          if (!header.getName().equalsIgnoreCase("Date")) {
            headers.add(header.toString());
          }
        });
    return answer.statusCode() + "\n" + String.join("\n", headers) + "\n" + answer.asString();
  }

  /** All that somebody can do without the right code, and every answer. */
  private List<String> everythingWith(
      String typed, String usedCode, boolean holdsSomething, boolean worksBetween) {
    helper.asAdministrator(
        "DELETE FROM core.network_try WHERE id IN (SELECT id FROM core.reference_try)");
    helper.asAdministrator("TRUNCATE core.reference_try");
    var browser = tester();
    if (holdsSomething) {
      // Such as somebody who knows how these are named.
      browser.cookies.put(LINK_VISIT + link, "1." + "v".repeat(43));
      browser.cookies.put(LINK_REMEMBERED + link, "1." + "r".repeat(43));
    }
    var answers = new ArrayList<String>();
    Runnable next =
        () -> {
          clock.forward(Duration.ofSeconds(31));
          if (worksBetween) {
            later();
          }
        };
    var press = UUID.fromString("00000000-0000-4000-8000-000000000001");
    answers.add(all(browser.ask(typed, press)));
    next.run();
    answers.add(all(browser.ask(typed, press)));
    for (var time = 0; time < 2; time++) {
      answers.add(all(browser.ask(typed)));
      next.run();
    }
    answers.add(all(browser.enter(typed, "12345")));
    // Its own limit.
    answers.add(all(browser.ask(typed)));
    answers.add(all(browser.enter(typed, usedCode)));
    for (var time = 0; time < 5; time++) {
      next.run();
      answers.add(all(browser.enter(typed, "000000", true)));
    }
    answers.add(all(browser.ask(typed)));
    clock.forward(Duration.ofHours(1));
    next.run();
    answers.add(all(browser.ask(typed)));
    answers.add(all(browser.enter(typed, "000000")));
    return answers;
  }

  @ParameterizedTest
  @MethodSource("kinds")
  void noAnswerTellsARealReferenceFromAnInventedOne(String kind) {
    // A code that was used, and one that is still open.
    var before = new Browser();
    before.askByLink().then().statusCode(200);
    var used = later().getFirst();
    before.enterByLink(used).then().statusCode(200);
    assertThat(used).isNotEqualTo("000 000");
    clock.forward(Duration.ofMinutes(5));
    make(kind);
    var start = clock.instant();
    for (var holdsSomething : List.of(false, true)) {
      clock.stopAt(start);
      var invented = everythingWith(INVENTED, used, holdsSomething, false);
      assertThat(invented.get(1)).startsWith("200\n");
      assertThat(invented.get(5)).startsWith("429\n").contains("code-limit");
      assertThat(invented.get(6)).startsWith("422\n").contains("\"triesLeft\":4");
      assertThat(invented.get(9)).contains("\"triesLeft\":1");
      assertThat(invented.get(10)).startsWith("429\n").contains("too-many-tries");
      assertThat(invented.get(12)).startsWith("429\n");
      assertThat(invented.get(13)).startsWith("200\n");
      for (var one : invented) {
        assertThat(one).contains("Set-Cookie=" + LINK_BROWSER + "=" + "t".repeat(43));
      }
      clock.stopAt(start);
      var real = everythingWith(reference, used, holdsSomething, false);
      assertThat(real).isEqualTo(invented);
      // Also when the job locks the link in between, and sends what it can.
      clock.stopAt(start);
      var later = everythingWith(reference, used, holdsSomething, true);
      assertThat(later).isEqualTo(invented);
      assertThat(String.join("\n", later))
          .doesNotContain(PRACTICE)
          .doesNotContain("5550")
          .doesNotContain(link)
          .doesNotContain(request)
          .doesNotContain(reference);
      helper.asAdministrator("DELETE FROM core.link_try");
    }
  }

  /** What each piece of work did. */
  private final class Counts {

    private final AtomicInteger statements = new AtomicInteger();
    private final AtomicInteger transactionsBegun = new AtomicInteger();
    private final AtomicInteger hashes = new AtomicInteger();

    private String since(Runnable work) {
      statements.set(0);
      transactionsBegun.set(0);
      hashes.set(0);
      work.run();
      return "%s statements, %s transactions, %s hashes"
          .formatted(statements, transactionsBegun, hashes);
    }
  }

  /** The same service, which counts, and in which nothing may ask another service. */
  private TypedReferences counting(Counts counts) {
    var counted =
        new Transactions(
            proxy(
                DataSource.class,
                dataSource,
                (method, result) -> {
                  if (!method.equals("getConnection")) {
                    return result;
                  }
                  counts.transactionsBegun.incrementAndGet();
                  return proxy(
                      Connection.class,
                      (Connection) result,
                      (asked, answer) -> {
                        if (asked.equals("prepareStatement")) {
                          counts.statements.incrementAndGet();
                        }
                        return answer;
                      });
                }));
    return references(
        counted,
        new AccessCodes(outbox, keys, clock) {
          @Override
          public NewCode prepare(Purpose purpose) {
            throw new AssertionError("This would tell that there is such a Request");
          }

          @Override
          protected byte[] hashOf(Hashed code, String digits) {
            counts.hashes.incrementAndGet();
            return super.hashOf(code, digits);
          }
        });
  }

  /** Its own service, so that only the database counts. */
  private TypedReferences references(Transactions transactions, AccessCodes codes) {
    return references(transactions, visits, codes);
  }

  private TypedReferences references(
      Transactions transactions, LinkVisits visits, AccessCodes codes) {
    return new TypedReferences(
        transactions,
        tries,
        linkTries,
        uploadLinks,
        visits,
        codes,
        new RequestLinks(
            transactions, uploadLinks, visits, linkTries, codes, lifecycle, history, gate, clock),
        clock);
  }

  private static <T> T proxy(Class<T> type, T real, BiFunction<String, Object, Object> afterEach) {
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

  private static LinkVisitor visitor(String browser, int address) {
    return new LinkVisitor(browser, InetAddress.ofLiteral("203.0.113." + address));
  }

  /** Only for this one link, so the made-up one of an invented Reference finds nothing there. */
  private RequestLinks.Browser holding(String visit, String remembered) {
    return new RequestLinks.Browser() {
      @Override
      public String visit(UUID link) {
        return link.toString().equals(ReferenceTest.this.link) ? visit : null;
      }

      @Override
      public String remembered(UUID link) {
        return link.toString().equals(ReferenceTest.this.link) ? remembered : null;
      }
    };
  }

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

  @ParameterizedTest
  @MethodSource("kinds")
  void theWorkIsTheSameToo(String kind) {
    // Three codes are open, or two when there will be others.
    for (var time = 0; time < (kind.equals(LIMIT) ? 1 : 3); time++) {
      new Browser().askByLink().then().statusCode(200);
      clock.forward(Duration.ofMinutes(1));
    }
    make(kind);
    var counts = new Counts();
    var service = counting(counts);
    var works = new HashMap<String, BiFunction<String, Integer, ReferenceAnswer>>();
    works.put(
        "ask",
        (typed, number) -> service.ask(typed, UUID.randomUUID(), null, visitor("a", number)));
    works.put(
        "ask with something",
        (typed, number) ->
            service.ask(typed, UUID.randomUUID(), holding("invented", null), visitor("a", number)));
    works.put(
        "ask with more",
        (typed, number) ->
            service.ask(
                typed, UUID.randomUUID(), holding("invented", "other"), visitor("a", number)));
    works.put(
        "enter",
        (typed, number) -> service.enter(typed, "000000", false, EMPTY, visitor("a", number)));
    works.forEach((name, one) -> {
      helper.asAdministrator("TRUNCATE core.reference_try, core.network_try");
      one.apply("CCC-222", 1); // makes what later ones only read
      // The tries of others don't change it, and nor does the last one before the block.
      for (var time = 0; time < 5; time++) {
        var invented = counts.since(() -> one.apply(INVENTED, 2));
        var real = counts.since(() -> one.apply(reference, 3));
        assertThat(real).as("%s %s", name, time).isEqualTo(invented);
        assertThat(invented)
            .endsWith(name.equals("enter") ? ", 5 hashes" : ", 0 hashes")
            .doesNotStartWith("0 ");
      }
    });
  }

  /** The place of the right code would show in the time, if the search ended there. */
  @Test
  void asManyHashesAlsoAfterTheRightCode() {
    var sent = new ArrayList<String>();
    for (var time = 0; time < 3; time++) {
      new Browser().askByLink();
      sent.addAll(later());
      clock.forward(Duration.ofMinutes(1));
    }
    assertThat(sent).hasSize(3);
    for (var code : sent) {
      var counts = new Counts();
      assertThat(
              counts.since(() ->
                  assertThat(counting(counts).enter(reference, code, false, EMPTY, visitor("a", 1)))
                      .isInstanceOf(ReferenceAnswer.Opened.class)))
          .endsWith(", 5 hashes");
    }
  }

  /**
   * While somebody wants to replace the address, the right code is a wrong one, in what it says and
   * in how much work it is. Afterwards the same code opens the Request.
   */
  @Test
  void theRightCodeTellsNothingDuringAHold() {
    var browser = new Browser();
    var code = codeByReference(browser);
    var entry = both.one().directoryEntry();
    practices.proposeAddress(both.other(), entry, "another." + address);
    var wrong = code.equals("000000") ? "000001" : "000000";
    var work = new ArrayList<String>();
    for (var typed : List.of(wrong, code)) {
      var counts = new Counts();
      var service = counting(counts);
      var from = visitor("b" + typed, 9);
      // The first try of a browser makes what later ones only read.
      service.enter(INVENTED, wrong, false, EMPTY, from);
      work.add(
          counts.since(() ->
              assertThat(service.enter(reference, typed, false, EMPTY, from))
                  .isInstanceOf(ReferenceAnswer.WrongCode.class)));
    }
    assertThat(work.getLast()).isEqualTo(work.getFirst());
    assertRefused(browser.enter(reference, code), 422, "wrong-code");
    assertThat(count("core.access_code WHERE ended_at IS NOT NULL")).isEqualTo("0");

    practices.takeBackAddress(entry);
    browser.enter(reference, code).then().statusCode(200);
  }

  /** Somebody can hold these only when they are real, so waiting for them would tell. */
  @Test
  void nothingWaitsForTheRequest() throws SQLException {
    codeByReference(new Browser());
    var browser = new Browser();
    var other = new Browser();
    other.cookies.put(LINK_VISIT + link, "1." + "v".repeat(43));
    helper.whileHeld(
        """
        SELECT 1 FROM core.access_grant g, core.access_code c, transfers.request r,
          transfers.signing_pack s, transfers.directory_entry e, core.practice p
        WHERE c.grant_id = g.id FOR UPDATE\
        """,
        () -> {
          browser.ask(reference).then().statusCode(200);
          other.ask(reference).then().statusCode(200).body("link", nullValue());
          for (var left = 4; left > 0; left--) {
            browser
                .enter(reference, "000000")
                .then()
                .statusCode(422)
                .body("triesLeft", equalTo(left));
          }
          assertRefused(browser.enter(reference, "000000"), 429, "too-many-tries");
        });
  }

  /** Whoever looks at it when somebody tells of a slow answer must not find it there. */
  @Test
  void theDatabaseSaysNothingBesideATry() {
    var browser = new Browser();
    browser.ask(reference);
    browser.ask(INVENTED);
    browser.enter(reference, "000000");
    browser.enter(INVENTED, "000000");
    clock.forward(Duration.ofSeconds(31));
    work.runDue();
    assertThat(
            helper.asAdministrator(
                """
                SELECT DISTINCT concat_ws(' ', kind, made_at, done_at) FROM core.reference_try
                """))
        .hasSize(2);
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
    var rows =
        String.join("\n", helper.asAdministrator("SELECT t::text FROM core.reference_try t"));
    assertThat(rows)
        .doesNotContain(browser.address)
        .doesNotContain(browser.cookies.get(LINK_BROWSER));
  }

  // AC 3 and 4: the right code

  @ParameterizedTest
  @ValueSource(strings = {"as it is", "small", "without the hyphen", "wide", "with spaces"})
  void theRightCodeOpensTheRequest(String how) {
    var typed =
        switch (how) {
          case "small" -> reference.toLowerCase(Locale.ROOT);
          case "without the hyphen" -> reference.replace("-", "");
          case "with spaces" -> " " + reference.replace("-", "\u00a0\u2013 ") + "\n";
          case "wide" -> {
            var wide = new StringBuilder();
            reference.chars().forEach(sign -> wide.appendCodePoint(sign + 0xFEE0));
            yield wide.toString();
          }
          default -> reference;
        };
    var browser = new Browser();
    browser
        .ask(typed)
        .then()
        .statusCode(200)
        .body("rememberDays", equalTo(30))
        .body("link", nullValue());
    var sent = later();
    assertThat(sent).hasSize(1);
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(address);
          assertThat(email.subject()).isEqualTo("Your code for request " + reference);
          assertThat(email.text()).doesNotContain(PRACTICE);
        });
    // One wrong one before it is taken back with everything else.
    assertRefused(browser.enter(typed, wrong(sent.getFirst())), 422, "wrong-code");
    var answer = browser.enter(typed, sent.getFirst());
    answer
        .then()
        .statusCode(200)
        .body("link", equalTo(link))
        .body("state", equalTo("WORKS"))
        .body("practice.name", equalTo(PRACTICE))
        .body("practice.phone", equalTo(PHONE))
        .body("visit.secondsLeft", equalTo(3600));
    assertThat(answer.getHeaders().getValues("Set-Cookie"))
        .hasSize(2)
        .anyMatch(cookie -> cookie.startsWith(LINK_VISIT + link + "="))
        .anyMatch(cookie -> cookie.startsWith(LINK_BROWSER + "="));
    // From here on it is the same as after the link.
    browser
        .call("/links/" + link + "/resume", Map.of("reopen", true))
        .then()
        .statusCode(200)
        .body("visit", notNullValue());
    assertThat(one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(request)))
        .isEqualTo("OPENED");
    assertThat(historyOfRequest()).anyMatch(entry -> entry.startsWith("LINK_OPENED VISITOR"));
    assertThat(count("core.reference_try") + count("core.network_try")).isEqualTo("00");
  }

  /** The practice of that Request may see it, and a code belongs to nothing else. */
  @Test
  void aCodeOpensOnlyItsOwnRequest() {
    var browser = new Browser();
    var code = codeByReference(browser);
    assertRefused(browser.enter(INVENTED, code), 422, "wrong-code");
    helper.asAdministrator(
        "UPDATE transfers.request SET reference = 'QQQ-QQQ' WHERE id = '%s'"
            .formatted(both.other().request()));
    assertRefused(browser.enter("QQQ-QQQ", code), 422, "wrong-code");
    browser.enter(reference, code).then().statusCode(200);
    assertRefused(browser.enter(reference, code), 422, "wrong-code");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF'",
        "UPDATE transfers.directory_entry SET needs_approval = true",
        "UPDATE core.practice SET status = 'SUSPENDED'",
        "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'",
        "DELETE FROM transfers.directory_address"
      })
  void aRightCodeThatOpensNothingAnyMoreIsAWrongOne(String what) {
    var browser = new Browser();
    var code = codeByReference(browser);
    withoutTriggers(what);
    var answer = browser.enter(reference, code, true);
    answer.then().statusCode(422).body("code", equalTo("wrong-code")).body("triesLeft", equalTo(4));
    assertThat(answer.getHeaders().getValues("Set-Cookie")).hasSize(1);
    assertThat(count("core.link_visit") + count("core.remembered_browser")).isEqualTo("00");
    // It counts as a wrong one.
    assertThat(count("core.reference_try WHERE kind = 'CODE'")).isEqualTo("1");
  }

  @Test
  void aBrowserThatKeepsNoCookiesHearsThatAndLosesNoTry() {
    var browser = new Browser();
    var code = codeByReference(browser);
    var other = new Browser();
    other.cookies.clear();
    assertRefused(other.enter(reference, code), 422, "cookies-needed");
    assertThat(count("core.reference_try WHERE kind = 'CODE'")).isEqualTo("0");
    // The cookie came with that answer.
    other.enter(reference, code).then().statusCode(200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "7KQ-4T", "0KQ-4TX", "7KQ-4TX-2", "invented"})
  void whatIsNoReferenceIsNotCounted(String typed) {
    var browser = new Browser();
    assertRefused(browser.ask(typed), 422, "not-a-reference");
    assertRefused(browser.enter(typed, "123456"), 422, "not-a-reference");
    assertThat(count("core.reference_try") + count("core.network_try")).isEqualTo("00");
  }

  // The remembered browser

  @Test
  void aRememberedBrowserNeedsNoCode() {
    var browser = new Browser();
    browser.enter(reference, codeByReference(browser), true).then().statusCode(200);
    browser.close();
    SentEmails.clear();
    var answer = browser.ask(reference);
    answer
        .then()
        .statusCode(200)
        .body("rememberDays", equalTo(30))
        .body("link.link", equalTo(link))
        .body("link.practice.name", equalTo(PRACTICE))
        .body("link.visit.secondsLeft", equalTo(3600));
    assertThat(browser.cookies).containsKey(LINK_VISIT + link);
    // One that has it open needs none either.
    browser.ask(reference).then().statusCode(200).body("link.link", equalTo(link));
    assertThat(count("core.reference_try") + count("core.network_try")).isEqualTo("00");
    assertThat(later()).isEmpty();
    // Another Reference says nothing about this one, and nor do the cookies of somebody else.
    browser.ask(INVENTED).then().statusCode(200).body("link", nullValue());
    var stranger = new Browser();
    stranger.cookies.put(LINK_REMEMBERED + link, "1." + "r".repeat(43));
    stranger.ask(reference).then().statusCode(200).body("link", nullValue());
    // They get a code like everybody.
    assertThat(later()).hasSize(1);
  }

  /** Nobody hears that it was closed, although this browser was let in before. */
  @Test
  void aRememberedBrowserHearsNothingAboutARequestThatEnded() {
    var browser = new Browser();
    browser.enter(reference, codeByReference(browser), true).then().statusCode(200);
    withoutTriggers(
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF'"
            + " WHERE id = '%s'".formatted(request));
    browser.ask(reference).then().statusCode(200).body("link", nullValue());
    SentEmails.clear();
    assertThat(later()).isEmpty();
  }

  // The job

  @Test
  void aCodeLeavesOnlyForARequestThatCanBeOpened() {
    var browser = new Browser();
    browser.ask(INVENTED).then().statusCode(200);
    assertThat(later()).isEmpty();
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("0");
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
    browser.ask(reference).then().statusCode(200);
    // Not before the job, and never by itself.
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(later()).hasSize(1);
    assertThat(later()).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("kinds")
  void noCodeLeavesForWhatCannotBeOpened(String kind) {
    if (kind.equals(LIMIT)) {
      new Browser().askByLink();
      later();
    }
    clock.forward(Duration.ofMinutes(5));
    make(kind);
    later();
    new Browser().ask(reference).then().statusCode(200);
    var works =
        kind.equals("OPEN")
            || kind.equals(TRIED_BY_LINK)
            || kind.equals(SUSPENSION_ENDED)
            || kind.equals(FINISHING)
            || kind.equals(HOLD_ENDED)
            || kind.contains("unlocked_at")
            || Stream.of(Status.SENT, Status.OPENED, Status.CANNOT_UPLOAD, Status.BEING_CHECKED)
                .anyMatch(status -> kind.equals(STATUS + status));
    assertThat(later()).hasSize(works ? 1 : 0);
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
  }

  /** The page asks again when an answer was lost. */
  @Test
  void theSamePressSendsOneCode() throws Exception {
    var press = UUID.randomUUID();
    var service = references(transactions, codes);
    try (var callers = Executors.newFixedThreadPool(2)) {
      var both = new ArrayList<Future<ReferenceAnswer>>();
      for (var time = 0; time < 2; time++) {
        both.add(callers.submit(() -> service.ask(reference, press, null, visitor("a", 1))));
      }
      for (var one : both) {
        assertThat(one.get()).isEqualTo(new ReferenceAnswer.Asked(30));
      }
    }
    assertThat(count("core.reference_try") + count("core.network_try")).isEqualTo("11");
    assertThat(later()).hasSize(1);
    service.ask(reference, press, null, visitor("a", 1));
    assertThat(later()).isEmpty();
  }

  /** FR-14, D-77: at most three in an hour for one Request, by link and by Reference together. */
  @Test
  void theCodesOfBothWaysCountTogether() {
    new Browser().askByLink().then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    new Browser().ask(reference);
    assertThat(later()).hasSize(2);
    clock.forward(Duration.ofMinutes(1));
    new Browser().ask(reference);
    assertThat(later()).hasSize(1);
    // Another visitor presses for the first time, and hears nothing of it.
    new Browser().ask(reference).then().statusCode(200);
    assertThat(later()).isEmpty();
    assertRefused(new Browser().askByLink(), 429, "code-limit");
    clock.forward(Duration.ofHours(1));
    new Browser().ask(reference);
    assertThat(later()).hasSize(1);
  }

  private ReferenceWork workWith(AccessCodes codes) {
    return workWith(transactions, codes);
  }

  private ReferenceWork workWith(Transactions transactions, AccessCodes codes) {
    return workWith(transactions, codes, clock);
  }

  private ReferenceWork workWith(Transactions transactions, AccessCodes codes, Clock clock) {
    return new ReferenceWork(
        transactions,
        tries,
        codes,
        new RequestLinks(
            transactions, uploadLinks, visits, linkTries, codes, lifecycle, history, gate, clock),
        clock);
  }

  /** The service that locks the codes doesn't answer. The code comes when it does again. */
  @Test
  void aCodeThatCouldNotBeMadeIsMadeLater() {
    var asked = new AtomicInteger();
    var broken =
        workWith(
            new AccessCodes(outbox, keys, clock) {
              @Override
              public NewCode prepare(Purpose purpose) {
                asked.incrementAndGet();
                throw new TemporarilyUnavailableException("Invented fault");
              }
            });
    new Browser().ask(reference);
    new Browser().ask(reference);
    broken.runDue();
    // The next one would wait as long.
    assertThat(asked).hasValue(1);
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("0");
    clock.forward(Duration.ofMinutes(9));
    new Browser().ask(reference);
    clock.forward(Duration.ofMinutes(1));
    // Nobody waits for the first two any more.
    assertThat(later()).hasSize(1);
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
  }

  @Test
  void aRequestThatSomebodyHoldsDoesNotKeepTheOthers() throws SQLException {
    new Browser().ask(reference);
    new Browser().ask(INVENTED);
    helper.whileHeld("SELECT 1 FROM " + GRANTS + " FOR UPDATE", work::runDue);
    assertThat(
            helper.asAdministrator(
                "SELECT reference FROM core.reference_try WHERE done_at IS NULL"))
        .containsExactly(reference);
    assertThat(later()).hasSize(1);
  }

  @Test
  void afterStoppingNothingNewBegins() {
    var stopped = workWith(codes);
    stopped.stop();
    new Browser().ask(reference);
    stopped.runDue();
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("1");
  }

  // AC 5: the limits

  @Test
  void fiftyAtOnceCompareNoMoreThanFive() throws Exception {
    var code = codeByReference(new Browser());
    for (var typed : List.of(reference, INVENTED)) {
      var compared = new AtomicInteger();
      var counting =
          new AccessCodes(outbox, keys, clock) {
            @Override
            public Optional<Hashed> rightOneByReference(List<Hashed> codes, String digits) {
              // Saved before anything is compared.
              assertThat(compared.incrementAndGet())
                  .isLessThanOrEqualTo(
                      Integer.parseInt(
                          ReferenceTest.this.count(
                              "core.reference_try WHERE kind = 'CODE' AND reference = '%s'"
                                  .formatted(typed))));
              return super.rightOneByReference(codes, digits);
            }
          };
      helper.asAdministrator("TRUNCATE core.network_try");
      var running = new ArrayList<Future<ReferenceAnswer>>();
      try (var callers = Executors.newFixedThreadPool(10)) {
        for (var number = 0; number < 50; number++) {
          running.add(
              callers.submit(() ->
                  references(transactions, counting)
                      .enter(typed, wrong(code), false, EMPTY, visitor("a", 1))));
        }
      }
      var answers = new ArrayList<ReferenceAnswer>();
      for (var one : running) {
        answers.add(one.get());
      }
      assertThat(answers).filteredOn(ReferenceAnswer.WrongCode.class::isInstance).hasSize(4);
      assertThat(answers).filteredOn(ReferenceAnswer.Blocked.class::isInstance).hasSize(46);
      assertThat(compared).hasValue(5);
    }
  }

  /** Before the job has locked anything. */
  @Test
  void fiftyVisitorsAtOnceNeverOpenItAfterTwenty() throws Exception {
    var code = codeByReference(new Browser());
    try (var callers = Executors.newFixedThreadPool(10)) {
      for (var number = 1; number <= 50; number++) {
        var visitor = visitor("browser " + number, number);
        callers.submit(() ->
            references(transactions, codes).enter(reference, wrong(code), false, EMPTY, visitor));
      }
    }
    assertThat(count("core.reference_try WHERE kind = 'CODE'")).isEqualTo("50");
    assertRefused(new Browser().enter(reference, code), 422, "wrong-code");
    assertThat(count(GRANTS + " AND locked_at IS NULL")).isEqualTo("1");
  }

  /** Row MANY. D-78, open: G-8 counts everything of one network together. */
  @Test
  void oneNetworkCannotTryManyReferences() {
    var browser = new Browser();
    var signs = "23456789CDFGHJKMNPQR";
    for (var place = 0; place < 20; place++) {
      var typed = "XXX-XX" + signs.charAt(place);
      if (place % 2 == 0) {
        browser.ask(typed).then().statusCode(200);
      } else {
        browser.enter(typed, "000000").then().statusCode(place == 19 ? 429 : 422);
      }
    }
    var until = clock.instant().plus(Duration.ofHours(1)).toString();
    for (var typed : List.of(reference, INVENTED)) {
      browser
          .ask(typed)
          .then()
          .statusCode(429)
          .body("code", equalTo("too-many-tries"))
          .body("nextAt", equalTo(until));
      browser
          .enter(typed, "000000")
          .then()
          .statusCode(429)
          .body("code", equalTo("too-many-tries"))
          .body("nextAt", equalTo(until));
    }
    // The way by link too. When D-78 becomes the other option, this is where it goes on.
    assertRefused(browser.enterByLink("000000"), 429, "too-many-tries");
    // Nobody else.
    new Browser().ask(reference).then().statusCode(200);
    clock.forward(Duration.ofHours(1));
    browser.ask(reference).then().statusCode(200);
  }

  /** Others at the same address, such as in a waiting room. */
  @Test
  void anotherBrowserInTheSameNetworkCountsWithIt() {
    var browser = new Browser();
    for (var time = 0; time < 4; time++) {
      browser.enter(reference, "000000");
    }
    var other = new Browser();
    other.address = browser.address;
    assertRefused(other.enter(reference, "000000"), 429, "too-many-tries");
    // And the same browser elsewhere.
    browser.address = helper.otherAddress();
    assertRefused(browser.enter(reference, "000000"), 429, "too-many-tries");
  }

  // LOCKING

  private void tryWrongly(int times) {
    for (var time = 0; time < times; time++) {
      new Browser().enter(reference, "000000");
    }
    clock.forward(Duration.ofSeconds(31));
    work.runDue();
  }

  /**
   * D-77, open: as FR-14 and AD-12 say, twenty wrong codes by anybody within a day lock the link,
   * by link and by Reference together. With the other option, the link would go on here.
   */
  @Test
  void twentyWrongOnesOfBothWaysLockTheLinkAndThePageDoesNotSaySo() {
    var visitor = new Browser();
    visitor.enter(reference, codeByReference(visitor), true).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    var code = codeByReference(new Browser());
    for (var time = 0; time < 9; time++) {
      assertRefused(new Browser().enterByLink("000000"), 422, "wrong-code");
    }
    tryWrongly(10);
    assertThat(count(GRANTS + " AND locked_at IS NULL")).isEqualTo("1");
    visitor.openLink().then().statusCode(200).body("visit", notNullValue());

    var last = new Browser();
    last.enter(reference, "000000").then().statusCode(422).body("triesLeft", equalTo(4));
    // At once, although nothing locked the link yet.
    assertRefused(new Browser().enter(reference, code), 422, "wrong-code");
    clock.forward(Duration.ofSeconds(31));
    work.runDue();
    assertThat(count(GRANTS + " AND locked_at IS NULL")).isEqualTo("0");
    assertThat(count("core.link_visit") + count("core.remembered_browser")).isEqualTo("00");
    assertThat(historyOfRequest())
        .filteredOn(entry -> entry.startsWith("LINK_LOCKED") || entry.contains("WRONG"))
        .hasSize(2)
        .anyMatch(entry -> entry.startsWith("LINK_WRONG_CODES VISITOR"))
        .anyMatch(entry -> entry.startsWith("LINK_LOCKED VISITOR"));
    last.enter(reference, "000000").then().statusCode(422).body("triesLeft", equalTo(3));
    assertRefused(new Browser().enter(reference, code), 422, "wrong-code");
    new Browser().ask(reference).then().statusCode(200);
    assertThat(later()).isEmpty();
    // By link everybody hears it, as before.
    last.openLink().then().body("state", equalTo("LOCKED"));
    work.runDue();
    assertThat(historyOfRequest()).filteredOn(entry -> entry.startsWith("LINK_LOCKED")).hasSize(1);
  }

  /** One more by link after nineteen by Reference locks it at once, as twenty by link do. */
  @Test
  void theWayByLinkCountsThoseByReference() {
    codeByReference(new Browser());
    clock.forward(Duration.ofMinutes(1));
    tryWrongly(19);
    var browser = new Browser();
    browser.openLink().then().body("state", equalTo("WORKS"));
    assertRefused(browser.enterByLink("000000"), 409, "link-changed");
    browser.openLink().then().body("state", equalTo("LOCKED"));
  }

  /** The right one is written down as a wrong one until it was compared, and isn't one. */
  @Test
  void theJobWaitsUntilEveryCodeWasCompared() {
    clock.forward(Duration.ofMinutes(1));
    tryWrongly(19);
    new Browser().enter(reference, "000000");
    work.runDue();
    assertThat(count(GRANTS + " AND locked_at IS NULL")).isEqualTo("1");
    clock.forward(Duration.ofSeconds(30));
    work.runDue();
    assertThat(count(GRANTS + " AND locked_at IS NULL")).isEqualTo("0");
  }

  /** Otherwise the early end of a block would say that there is such a Request. S2. */
  @Test
  void unlockingEndsNoBlockOnThePage() {
    var browser = new Browser();
    for (var time = 0; time < 5; time++) {
      browser.enter(reference, "000000");
    }
    tryWrongly(15);
    var lockedAt =
        one(
            "SELECT to_char(locked_at AT TIME ZONE 'UTC',"
                + " 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"') FROM "
                + GRANTS);
    postIn(
            session,
            staffPath("unlock"),
            Map.of("pressedBy", staff.email(), "lockedAt", Instant.parse(lockedAt).toString()))
        .then()
        .statusCode(204);
    assertRefused(browser.enter(reference, "000000"), 429, "too-many-tries");
    assertRefused(browser.ask(reference), 429, "too-many-tries");
    // The link works at once, and the count for its lock begins at zero.
    browser.openLink().then().body("state", equalTo("WORKS"));
    browser.askByLink().then().statusCode(200);
    var code = later().getFirst();
    clock.forward(Duration.ofSeconds(1));
    tryWrongly(19);
    browser.enterByLink(code).then().statusCode(200);
  }

  // What was corrected after the reviews

  /** Codes by so many visitors that nobody else has to do with, as if they were typed now. */
  private void typedByOthers(int times) {
    helper.asAdministrator(
        """
        INSERT INTO core.reference_try (id, kind, reference, browser_hash, network_hash, made_at,
          due_at)
        SELECT id, 'CODE', '%s', sha256(id::text::bytea), sha256(('n' || id)::bytea), '%2$s',
          '%2$s'::timestamptz + interval '30 seconds'
        FROM (SELECT gen_random_uuid() id FROM generate_series(1, %3$s)) new\
        """
            .formatted(reference, clock.instant(), times));
  }

  /** One by link that is written down, and that nobody has compared yet. */
  private void isBeingComparedByLink() {
    helper.asAdministrator(
        """
        INSERT INTO core.link_try (id, grant_id, browser_hash, network_hash, made_at, practice_id)
        SELECT gen_random_uuid(), id, sha256('other'), sha256('other'), '%s', practice_id
        FROM core.access_grant WHERE id = '%s'\
        """
            .formatted(clock.instant(), link));
  }

  private void assertLocked(boolean isLocked) {
    assertThat(count("core.access_grant WHERE id = '%s' AND locked_at IS NOT NULL".formatted(link)))
        .isEqualTo(isLocked ? "1" : "0");
  }

  private void settle() {
    clock.forward(Duration.ofSeconds(31));
  }

  @Test
  void theRightCodeTakesBackOnlyWhatItsBrowserDidWithThisReference() {
    var browser = new Browser();
    var other = new Browser();
    var code = codeByReference(browser);
    other.ask(reference).then().statusCode(200);
    assertRefused(other.enter(reference, "000000"), 422, "wrong-code");
    browser.ask(INVENTED).then().statusCode(200);
    assertRefused(browser.enter(INVENTED, "000000"), 422, "wrong-code");
    assertRefused(browser.enter(reference, "000000"), 422, "wrong-code");
    browser.enter(reference, code).then().statusCode(200);
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', t.reference, t.kind,
                  t.browser_hash = sha256('%s'::bytea)) FROM core.reference_try t
                JOIN core.network_try n USING (id) ORDER BY t.reference = '%s', t.kind\
                """
                    .formatted(browser.cookies.get(LINK_BROWSER), INVENTED)))
        .containsExactly(
            reference + " ASK f", reference + " CODE f", INVENTED + " ASK t", INVENTED + " CODE t");
    assertThat(count("core.reference_try") + count("core.network_try")).isEqualTo("44");
  }

  @Test
  void aFourthPressIsRefusedAtTheSameAddressAndInTheSameBrowser() {
    for (var typed : List.of(reference, INVENTED)) {
      var browser = new Browser();
      for (var time = 0; time < 3; time++) {
        browser.ask(typed).then().statusCode(200);
      }
      var other = new Browser();
      other.address = browser.address;
      assertRefused(other.ask(typed), 429, "code-limit");
      browser.address = helper.otherAddress();
      assertRefused(browser.ask(typed), 429, "code-limit");
      browser.ask("CCC-222").then().statusCode(200);
      new Browser().ask(typed).then().statusCode(200);
    }
  }

  @Test
  void aVisitorHearsExactlyWhenItGoesOn() {
    var start = Instant.ofEpochSecond(clock.instant().getEpochSecond());
    for (var typed : List.of(reference, INVENTED)) {
      clock.stopAt(start);
      var browser = new Browser();
      for (var time = 0; time < 3; time++) {
        browser.ask(typed).then().statusCode(200);
        clock.forward(Duration.ofMinutes(7));
      }
      // An hour after the first of the last three.
      var next = start.plus(Duration.ofHours(1));
      browser.ask(typed).then().statusCode(429).body("nextAt", equalTo(next.toString()));
      clock.stopAt(next.minusSeconds(1));
      browser.ask(typed).then().statusCode(429).body("nextAt", equalTo(next.toString()));
      clock.stopAt(next);
      browser.ask(typed).then().statusCode(200);

      var guesser = new Browser();
      for (var left = 4; left > 0; left--) {
        guesser.enter(typed, "000000").then().statusCode(422).body("triesLeft", equalTo(left));
        clock.forward(Duration.ofMinutes(7));
      }
      // An hour after the last one.
      var until = clock.instant().plus(Duration.ofHours(1));
      guesser
          .enter(typed, "000000")
          .then()
          .statusCode(429)
          .body("nextAt", equalTo(until.toString()));
      clock.stopAt(until.minusSeconds(1));
      guesser
          .enter(typed, "000000")
          .then()
          .statusCode(429)
          .body("nextAt", equalTo(until.toString()));
      clock.stopAt(until);
      guesser.enter(typed, "000000").then().statusCode(422);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aCodeThatIsStillComparedNeverDecidesTheLock(boolean isByLink) {
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(19);
    settle();
    if (isByLink) {
      isBeingComparedByLink();
    } else {
      assertRefused(new Browser().enter(reference, "000000"), 422, "wrong-code");
    }
    work.runDue();
    assertLocked(false);
    settle();
    work.runDue();
    assertLocked(true);
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
  }

  /** Whatever happens to the link while the right code is compared, it opens the Request. */
  @ParameterizedTest
  @ValueSource(strings = {"the job", "a wrong code by link", "one too many by link"})
  void theRightCodeLocksNothingWhileItIsCompared(String meanwhile) {
    var code = codeByReference(new Browser());
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(meanwhile.equals("a wrong code by link") ? 18 : 19);
    settle();
    var service =
        references(
            transactions,
            new AccessCodes(outbox, keys, clock) {
              @Override
              public Optional<Hashed> rightOneByReference(List<Hashed> codes, String digits) {
                switch (meanwhile) {
                  case "the job" -> work.runDue();
                  case "a wrong code by link" ->
                      assertRefused(new Browser().enterByLink("000000"), 422, "wrong-code");
                  default ->
                      assertRefused(new Browser().enterByLink("000000"), 409, "link-changed");
                }
                assertLocked(false);
                return super.rightOneByReference(codes, digits);
              }
            });
    assertThat(service.enter(reference, code, false, EMPTY, visitor("a", 1)))
        .isInstanceOf(ReferenceAnswer.Opened.class);
  }

  /** From then on it is judged as a wrong one, so it must be one. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aRightCodeThatTakesTooLongToCompareOpensNothing(boolean isByLink) {
    var code = codeByReference(new Browser());
    for (var seconds : List.of(30, 29)) {
      var slow =
          new AccessCodes(outbox, keys, clock) {
            @Override
            public Optional<Hashed> rightOneByReference(List<Hashed> codes, String digits) {
              clock.forward(Duration.ofSeconds(seconds));
              return super.rightOneByReference(codes, digits);
            }

            @Override
            public Optional<Hashed> rightOne(List<Hashed> codes, String digits) {
              clock.forward(Duration.ofSeconds(seconds));
              return super.rightOne(codes, digits);
            }
          };
      Callable<Object> enter =
          () ->
              isByLink
                  ? linksWith(slow)
                      .enter(UUID.fromString(link), token, code, false, EMPTY, visitor("a", 1))
                  : references(transactions, slow)
                      .enter(reference, code, false, EMPTY, visitor("a", 1));
      if (seconds == 30) {
        assertThatThrownBy(enter::call).isInstanceOf(TemporarilyUnavailableException.class);
        assertThat(count("core.link_visit")).isEqualTo("0");
        assertThat(count(isByLink ? "core.link_try" : "core.reference_try WHERE kind = 'CODE'"))
            .isEqualTo("1");
      } else {
        assertThatCode(enter::call).doesNotThrowAnyException();
        assertThat(count("core.link_visit")).isEqualTo("1");
      }
    }
  }

  private RequestLinks linksWith(AccessCodes codes) {
    return new RequestLinks(
        transactions, uploadLinks, visits, linkTries, codes, lifecycle, history, gate, clock);
  }

  @Test
  void afterTwentyByReferenceTheRightCodeByLinkOpensNothingAndLocksNothing() {
    var browser = new Browser();
    browser.askByLink().then().statusCode(200);
    var code = later().getFirst();
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(20);
    assertRefused(browser.enterByLink(code), 409, "link-changed");
    assertLocked(false);
    browser.openLink().then().body("state", equalTo("WORKS")).body("visit", nullValue());
    settle();
    work.runDue();
    assertLocked(true);
  }

  @Test
  void afterNineteenByOthersTheRightCodeOpens() {
    var browser = new Browser();
    var code = codeByReference(browser);
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(19);
    settle();
    work.runDue();
    browser.enter(reference, code).then().statusCode(200).body("link", equalTo(link));
  }

  /**
   * The database is away for a moment, or from then on, as when the server stops. Whatever the page
   * said or didn't say, its press leads to one email, also when the page asks again.
   */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aPressIsNeverLost(boolean isKnown) {
    var browser = new Browser();
    browser.enter(reference, codeByReference(browser), true).then().statusCode(200);
    var held =
        isKnown
            ? holding(
                browser.cookies.get(LINK_VISIT + link).split("\\.")[1],
                browser.cookies.get(LINK_REMEMBERED + link).split("\\.")[1])
            : holding("invented", "other");
    var visitor = visitor("a", 1);
    var healthy = references(transactions, codes);
    // Where it is stored, looked for, asked about, opened (twice) and settled.
    for (var place = 2; place <= (isKnown ? 6 : 4); place++) {
      for (var isForGood : List.of(false, true)) {
        for (var isRepeated : List.of(false, true)) {
          // So that only the presses of this round count.
          helper.asAdministrator("TRUNCATE core.reference_try, core.network_try");
          helper.asAdministrator("DELETE FROM core.email");
          helper.asAdministrator("DELETE FROM core.access_code");
          SentEmails.clear();
          var broken = place;
          var asked = new AtomicInteger();
          var failing =
              new Transactions(
                  proxy(
                      DataSource.class,
                      dataSource,
                      (method, result) -> {
                        if (method.equals("getConnection")) {
                          var number = asked.incrementAndGet();
                          if (isForGood ? number >= broken : number == broken) {
                            close(result);
                            throw new IllegalStateException("Invented fault");
                          }
                        }
                        return result;
                      }));
          var what = "%s %s %s".formatted(place, isForGood, isRepeated);
          var press = UUID.randomUUID();
          try {
            references(failing, codes).ask(reference, press, held, visitor);
          } catch (IllegalStateException e) {
            assertThat(e).as(what).hasMessage("Invented fault");
            // When only the last step fails, the visitor hears what is true all the same.
            assertThat(place).as(what).isLessThan(isKnown ? 6 : 4);
          }
          assertThat(asked.get()).as(what).isGreaterThanOrEqualTo(broken);
          if (isRepeated) {
            assertThat(healthy.ask(reference, press, held, visitor))
                .as(what)
                .isEqualTo(new ReferenceAnswer.Asked(30));
          }
          settle();
          assertThat(later()).as(what).hasSize(1);
          assertThat(later()).as(what).isEmpty();
        }
      }
    }
  }

  private static void close(Object connection) {
    try {
      ((Connection) connection).close();
    } catch (SQLException e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void theThirdPressIsAnsweredAgainAsBefore() {
    for (var typed : List.of(reference, INVENTED)) {
      var browser = new Browser();
      browser.ask(typed);
      browser.ask(typed);
      var third = UUID.randomUUID();
      var first = all(browser.ask(typed, third));
      assertThat(first).startsWith("200\n");
      assertThat(all(browser.ask(typed, third))).isEqualTo(first);
      assertRefused(browser.ask(typed), 429, "code-limit");
      assertThat(all(browser.ask(typed, third))).isEqualTo(first);
    }
  }

  /**
   * The answer to the first press brings the cookie. When it is lost, the page asks without one.
   */
  @Test
  void theFirstPressBelongsToTheCookieInItsAnswer() {
    var browser = new Browser();
    browser.cookies.clear();
    var press = UUID.randomUUID();
    browser.ask(reference, press).then().statusCode(200);
    var cookie = browser.cookies.get(LINK_BROWSER);
    assertThat(
            count("core.reference_try WHERE browser_hash = sha256('%s'::bytea)".formatted(cookie)))
        .isEqualTo("1");
    browser.cookies.clear();
    browser.ask(reference, press).then().statusCode(200);
    assertThat(count("core.reference_try")).isEqualTo("1");
  }

  @Test
  void anIdOfSomethingElseIsNoPress() {
    var seen = new ArrayList<List<String>>();
    for (var typed : List.of(reference, INVENTED)) {
      helper.asAdministrator("TRUNCATE core.reference_try, core.network_try");
      var browser = new Browser();
      var press = UUID.randomUUID();
      browser.ask(typed, press).then().statusCode(200);
      assertRefused(browser.enter(typed, "000000"), 422, "wrong-code");
      var code = one("SELECT id FROM core.reference_try WHERE kind = 'CODE'");
      var tester = tester();
      var answers =
          List.of(
              all(tester.ask(typed, press)),
              all(tester.ask("CCC-222", press)),
              all(tester.ask(typed, UUID.fromString(code))));
      assertThat(answers)
          .allMatch(answer -> answer.startsWith("400\n") && answer.contains("bad-request"))
          .allMatch(answer -> answer.contains("Set-Cookie=" + LINK_BROWSER));
      assertRefused(browser.ask("CCC-222", press), 400, "bad-request");
      seen.add(answers);
      // Nothing was added, and nothing changed.
      assertThat(count("core.reference_try") + count("core.network_try")).isEqualTo("22");
    }
    assertThat(seen.getFirst()).isEqualTo(seen.getLast());
  }

  /** Two that nothing makes wait for each other before the row itself. */
  @Test
  void theSameIdTwiceAtOnceIsOnePress() throws Exception {
    var service = references(transactions, codes);
    for (var time = 0; time < 5; time++) {
      helper.asAdministrator("TRUNCATE core.reference_try, core.network_try");
      var press = UUID.randomUUID();
      var other = UUID.randomUUID();
      // Whoever writes the row of this ID waits until both are there.
      var answers =
          helper.whileAllWait(
              """
              INSERT INTO core.reference_try VALUES ('%s', 'ASK', 'CCC-222', sha256('o'), sha256('o'),
                now(), now())\
              """
                  .formatted(press),
              List.<Callable<ReferenceAnswer>>of(
                  () -> service.ask(reference, press, null, visitor("a", 1)),
                  () -> service.ask(INVENTED, press, null, visitor("b", 2))),
              () -> service.ask("DDD-222", other, null, visitor("c", 3)));
      var got = new ArrayList<ReferenceAnswer>();
      for (var one : answers) {
        got.add(one.get());
      }
      assertThat(got)
          .containsExactlyInAnyOrder(new ReferenceAnswer.Asked(30), new ReferenceAnswer.NoPress());
      assertThat(count("core.reference_try") + count("core.network_try")).isEqualTo("22");
    }
  }

  @Test
  void aBrowserThatOnlyHasTheRequestOpenNeedsNoCode() {
    var browser = new Browser();
    browser.enter(reference, codeByReference(browser), false).then().statusCode(200);
    assertThat(browser.cookies).doesNotContainKey(LINK_REMEMBERED + link);
    browser
        .ask(reference)
        .then()
        .statusCode(200)
        .body("link.link", equalTo(link))
        .body("link.visit.secondsLeft", equalTo(3600));
    settle();
    assertThat(later()).isEmpty();
    assertThat(count("core.reference_try") + count("core.network_try")).isEqualTo("00");
  }

  /** The first three wait inside until the test lets them go. */
  private static final class Gathering {

    private final CountDownLatch arrived = new CountDownLatch(3);
    private final CountDownLatch go = new CountDownLatch(1);
    private final AtomicInteger number = new AtomicInteger();

    private void pass() {
      if (number.incrementAndGet() > 3) {
        return;
      }
      arrived.countDown();
      try {
        go.await(20, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"ask", "enter"})
  void threeAtOnceForOneReferenceLeaveRoomForOthers(String what) throws Exception {
    for (var typed : List.of(reference, INVENTED)) {
      var gathering = new Gathering();
      var slowCodes =
          new AccessCodes(outbox, keys, clock) {
            @Override
            public Optional<Hashed> rightOneByReference(List<Hashed> codes, String digits) {
              gathering.pass();
              return super.rightOneByReference(codes, digits);
            }
          };
      var slowVisits =
          new LinkVisits(codes, linkTries, history, clock) {
            @Override
            public boolean isKnown(
                Connection connection, UUID link, String visit, String remembered)
                throws SQLException {
              gathering.pass();
              return super.isKnown(connection, link, visit, remembered);
            }
          };
      var service = references(transactions, slowVisits, slowCodes);
      BiFunction<String, Integer, ReferenceAnswer> call =
          (one, number) ->
              what.equals("ask")
                  ? service.ask(
                      one,
                      UUID.randomUUID(),
                      holding("invented", null),
                      visitor("b" + number, number))
                  : service.enter(one, "000000", false, EMPTY, visitor("b" + number, number));
      try (var callers = Executors.newFixedThreadPool(3)) {
        try {
          var running = new ArrayList<Future<ReferenceAnswer>>();
          for (var number = 1; number <= 3; number++) {
            var mine = number;
            running.add(callers.submit(() -> call.apply(typed, mine)));
          }
          assertThat(gathering.arrived.await(10, TimeUnit.SECONDS)).isTrue();
          assertThatThrownBy(() -> call.apply(typed, 4))
              .isInstanceOf(TemporarilyUnavailableException.class);
          assertThat(call.apply("CCC-222", 5))
              .isInstanceOf(
                  what.equals("ask")
                      ? ReferenceAnswer.Asked.class
                      : ReferenceAnswer.WrongCode.class);
          gathering.go.countDown();
          for (var one : running) {
            one.get();
          }
          assertThat(call.apply(typed, 6)).isNotNull();
        } finally {
          gathering.go.countDown();
        }
      }
    }
  }

  /**
   * Otherwise three with the right code would make the page say that this Reference is a real one.
   */
  @ParameterizedTest
  @ValueSource(strings = {"the right code", "a remembered browser"})
  void whoeverWaitsForTheRequestTakesNoRoom(String how) throws Exception {
    var browser = new Browser();
    var isRemembered = how.equals("a remembered browser");
    browser.enter(reference, codeByReference(browser), true).then().statusCode(200);
    var held = holding(null, browser.cookies.get(LINK_REMEMBERED + link).split("\\.")[1]);
    clock.forward(Duration.ofMinutes(1));
    var code = codeByReference(new Browser());
    var service = references(transactions, codes);
    var works = new ArrayList<Callable<ReferenceAnswer>>();
    for (var number = 1; number <= 3; number++) {
      var visitor = visitor("b" + number, number);
      works.add(() ->
          isRemembered
              ? service.ask(reference, UUID.randomUUID(), held, visitor)
              : service.enter(reference, code, false, EMPTY, visitor));
    }
    var answers =
        helper.whileAllWait(
            "SELECT 1 FROM " + GRANTS + " FOR UPDATE",
            works,
            () -> {
              assertThat(service.enter(reference, "000000", false, EMPTY, visitor("c", 4)))
                  .isEqualTo(new ReferenceAnswer.WrongCode(4));
              assertThat(
                      service.ask(
                          reference, UUID.randomUUID(), holding("invented", null), visitor("d", 5)))
                  .isEqualTo(new ReferenceAnswer.Asked(30));
            });
    var opened = 0;
    for (var one : answers) {
      opened += one.get() instanceof ReferenceAnswer.Opened ? 1 : 0;
    }
    assertThat(opened).isEqualTo(isRemembered ? 3 : 1);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF'",
        "UPDATE core.access_grant SET expires_at = made_at + interval '1 second'"
            + " WHERE purpose = 'UPLOAD'"
      })
  void twentyWrongCodesChangeNothingWhereNothingCanBeOpened(String what) {
    clock.forward(Duration.ofMinutes(1));
    withoutTriggers(what);
    var before = historyOfRequest();
    typedByOthers(20);
    settle();
    work.runDue();
    assertLocked(false);
    assertThat(historyOfRequest()).isEqualTo(before);
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
  }

  /** Whoever changes a Request, or its link, holds the link with this. */
  private Transactions noticingHolds(AtomicInteger holds) {
    return new Transactions(
        proxy(
            DataSource.class,
            dataSource,
            (method, result) ->
                method.equals("getConnection")
                    ? Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class<?>[] {Connection.class},
                        (_, asked, arguments) -> {
                          if (asked.getName().equals("prepareStatement")
                              && ((String) arguments[0])
                                  .endsWith(" FOR NO KEY UPDATE OF access_grant")) {
                            holds.incrementAndGet();
                          }
                          try {
                            return asked.invoke(result, arguments);
                          } catch (InvocationTargetException e) {
                            throw e.getCause();
                          }
                        })
                    : result));
  }

  /** So many that are due, the oldest first. */
  private void pressed(int times, String reference) {
    helper.asAdministrator(
        """
        INSERT INTO core.reference_try (id, kind, reference, browser_hash, network_hash, made_at,
          due_at)
        SELECT gen_random_uuid(), 'ASK', %s, sha256('b'), sha256('n'), '%s', '%2$s'
        FROM generate_series(0, %s) n\
        """
            .formatted(reference, clock.instant(), times - 1));
    clock.forward(Duration.ofSeconds(1));
  }

  @Test
  void aRequestThatSomebodyHoldsIsWaitedForOnceInARun() throws SQLException {
    var holds = new AtomicInteger();
    // Its minute passes, or a mistake here would let it run for ever.
    var start = System.nanoTime();
    var asked = new AtomicInteger();
    var moving =
        new TestClock() {
          @Override
          public Instant instant() {
            return clock
                .instant()
                .plusNanos(System.nanoTime() - start)
                .plusMillis(100L * asked.incrementAndGet());
          }
        };
    var job = workWith(noticingHolds(holds), codes, moving);
    // Codes for it too.
    typedByOthers(3);
    settle();
    pressed(100, "'" + reference + "'");
    // Newer than a whole hundred of those that fail.
    pressed(1, "'" + INVENTED + "'");
    helper.whileHeld("SELECT 1 FROM " + GRANTS + " FOR UPDATE", job::runDue);
    assertThat(holds).hasValue(1);
    assertThat(count("core.reference_try WHERE done_at IS NOT NULL")).isEqualTo("1");
    assertThat(one("SELECT reference FROM core.reference_try WHERE done_at IS NOT NULL"))
        .isEqualTo(INVENTED);
  }

  @Test
  void aRunGoesOnAsLongAsThereIsMore() {
    var signs = "'23456789CDFGHJKMNPQR'";
    pressed(
        250,
        "substr(%1$s, n %% 20 + 1, 1) || 'CC-CC' || substr(%1$s, n / 20 + 1, 1)".formatted(signs));
    new Browser().ask(reference).then().statusCode(200);
    assertThat(later()).hasSize(1);
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
  }

  @Test
  void aRunJudgesAReferenceOnceAndSendsBefore() {
    typedByOthers(5);
    settle();
    new Browser().ask(reference).then().statusCode(200);
    var holds = new AtomicInteger();
    var sending =
        new AccessCodes(outbox, keys, clock) {
          @Override
          public NewCode prepare(Purpose purpose) {
            assertThat(ReferenceTest.this.count("core.reference_try WHERE done_at IS NULL"))
                .isEqualTo("6");
            return super.prepare(purpose);
          }
        };
    workWith(noticingHolds(holds), sending).runDue();
    // To see whether it can be sent, to send it, for its answer, and to judge all five.
    assertThat(holds).hasValue(4);
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("1");
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
  }

  /** Also when the Request is held all the time. */
  @Test
  void codesThatNoLimitCountsAnyMoreAreLeftAlone() throws SQLException {
    typedByOthers(1);
    clock.forward(Duration.ofHours(24));
    helper.whileHeld("SELECT 1 FROM " + GRANTS + " FOR UPDATE", work::runDue);
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
  }

  /** From now on it is the link of this test. */
  private void makeAnotherLink() {
    var made =
        transactions.run(
            PracticeScope.of(both.one().id()),
            connection ->
                uploadLinks.make(
                    connection,
                    UUID.fromString(request),
                    staff.id(),
                    clock.instant().plus(Duration.ofDays(30)),
                    UUID.fromString(
                        one(
                            "SELECT sent_mark FROM transfers.request WHERE id = '%s'"
                                .formatted(request)))));
    link = made.toString();
    var version =
        Integer.parseInt(
            one("SELECT key_version FROM core.access_grant WHERE id = '%s'".formatted(link)));
    token = remember(uploadLinks.linkOf(made, version).split("#")[1]);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void codesFromBeforeSayNothingAboutANewLink(boolean isByLink) {
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(20);
    clock.forward(Duration.ofSeconds(1));
    makeAnotherLink();
    clock.forward(Duration.ofSeconds(1));
    var browser = new Browser();
    if (isByLink) {
      browser.askByLink().then().statusCode(200);
      var code = later().getFirst();
      browser.enterByLink(code).then().statusCode(200).body("visit", notNullValue());
    } else {
      browser.enter(reference, codeByReference(browser)).then().statusCode(200);
    }
    settle();
    work.runDue();
    assertLocked(false);
  }

  /** While the job waits for the link, Staff send the Request again. */
  @Test
  void aPressIsForTheLinkThatTookThePlaceOfTheOldOne() throws Exception {
    new Browser().ask(reference).then().statusCode(200);
    var another = UUID.randomUUID();
    helper.whileItChanges(
        """
        UPDATE core.access_grant SET ended_at = '%1$s', end_reason = 'REPLACED' WHERE id = '%2$s';
        INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, key_version,
          made_by, made_at, expires_at, basis)
        SELECT '%3$s', practice_id, purpose, subject_id, sha256('another'), key_version, made_by,
          '%1$s', expires_at, basis FROM core.access_grant WHERE id = '%2$s'\
        """
            .formatted(clock.instant(), link, another),
        () -> {
          work.runDue();
          return null;
        });
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertThat(one("SELECT grant_id FROM core.access_code WHERE grant_id IS NOT NULL"))
        .isEqualTo(another.toString());
  }

  @Test
  void afterTooManyNoCodeIsSentEvenWhileTheyAreCompared() {
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(20);
    new Browser().ask(reference).then().statusCode(200);
    assertThat(later()).isEmpty();
    assertThat(count("core.reference_try WHERE kind = 'ASK' AND done_at IS NULL")).isEqualTo("0");
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("0");
  }

  // A real suspension (Story 6.2), beside the kinds above

  private void assertNothingWaits() {
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isEqualTo("0");
  }

  /** What let somebody in before opens nothing, also not after the end. */
  @Test
  void aSuspensionEndsTheCodesAndTheRememberedBrowsers() {
    var remembered = new Browser();
    remembered.enter(reference, codeByReference(remembered), true).then().statusCode(200);
    remembered.close();
    clock.forward(Duration.ofMinutes(1));
    var browser = new Browser();
    var code = codeByReference(browser);
    suspend();
    var before = historyOfRequest();

    var answer = browser.enter(reference, code, true);
    answer.then().statusCode(422).body("code", equalTo("wrong-code")).body("triesLeft", equalTo(4));
    assertThat(answer.getHeaders().getValues("Set-Cookie")).hasSize(1);
    remembered.ask(reference).then().statusCode(200).body("link", nullValue());
    settle();
    assertThat(later()).isEmpty();
    assertNothingWaits();
    assertThat(count("core.link_visit") + count("core.remembered_browser")).isEqualTo("00");

    clock.forward(TEN_DAYS);
    endSuspension();
    remembered.ask(reference).then().statusCode(200).body("link", nullValue());
    var next = later();
    assertThat(next).hasSize(1);
    if (!next.contains(code)) {
      assertRefused(browser.enter(reference, code), 422, "wrong-code");
    }
    assertThat(historyOfRequest()).isEqualTo(before);
    browser.enter(reference, next.getFirst()).then().statusCode(200).body("link", equalTo(link));
  }

  /** It was typed before, and the job comes only afterwards. */
  @ParameterizedTest
  @ValueSource(strings = {"a press", "twenty wrong codes"})
  void whatWaitsWhenTheSuspensionBeginsIsOnlyFinished(String what) {
    clock.forward(Duration.ofMinutes(1));
    if (what.equals("a press")) {
      new Browser().ask(reference).then().statusCode(200);
    } else {
      typedByOthers(20);
      settle();
    }
    suspend();
    assertThat(count("core.reference_try WHERE done_at IS NULL")).isNotEqualTo("0");
    var before = historyOfRequest();
    assertThat(later()).isEmpty();
    assertNothingWaits();
    assertLocked(false);
    assertThat(historyOfRequest()).isEqualTo(before);
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL")).isEqualTo("0");

    // Nothing of it comes later either.
    clock.forward(TEN_DAYS);
    endSuspension();
    assertThat(later()).isEmpty();
    assertLocked(false);
    assertThat(codeByReference(new Browser())).isNotEmpty();
  }

  /** The wrong codes of that day still count when it ends on the same day. */
  @Test
  void afterAShortSuspensionTheNextWrongCodeLocks() {
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(20);
    settle();
    suspend();
    work.runDue();
    assertLocked(false);
    clock.forward(Duration.ofHours(1));
    endSuspension();
    typedByOthers(1);
    settle();
    work.runDue();
    assertLocked(true);
    assertNothingWaits();
  }

  /** The code is made, and its email waits when the suspension begins. */
  @Test
  void anEmailWithACodeThatWaitsNeverLeaves() {
    new Browser().ask(reference).then().statusCode(200);
    work.runDue();
    assertThat(count("core.email WHERE state = 'WAITING' AND left(template, 7) <> 'PERSON_'"))
        .isEqualTo("1");
    suspend();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    clock.forward(Duration.ofMinutes(1));
    endSuspension();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(codeByReference(new Browser())).isNotEmpty();
  }

  private static final String HOLDS_PRACTICE = "SELECT 1 FROM core.practice FOR UPDATE";

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theRightCodeBesideTheSuspension(boolean suspensionFirst) throws Exception {
    superAdminIsThere();
    var browser = new Browser();
    var code = codeByReference(browser);
    Callable<Integer> suspends =
        () -> asSuperAdmin("suspend", Map.of("reason", "Invented")).statusCode();
    Callable<Integer> enters = () -> browser.enter(reference, code, true).statusCode();
    var answers =
        suspensionFirst
            ? helper.whileLocked(HOLDS_PRACTICE, suspends, enters)
            : helper.whileLocked(HOLDS_PRACTICE, enters, suspends).reversed();
    assertThat(answers.get(0).get()).isEqualTo(200);
    assertThat(answers.get(1).get()).isEqualTo(suspensionFirst ? 422 : 200);
    assertThat(one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(request)))
        .isEqualTo(suspensionFirst ? "SENT" : "OPENED");
    // Whoever was first is out again too.
    assertThat(count("core.link_visit") + count("core.remembered_browser")).isEqualTo("00");
    browser.ask(reference).then().statusCode(200).body("link", nullValue());
    assertThat(later()).isEmpty();
  }

  /** Where the job is when the practice is suspended. */
  private enum Job {
    /** It waits for the link, and has decided nothing. */
    WAITS("SELECT 1 FROM " + GRANTS + " FOR UPDATE"),
    /** It has made the code, and not saved it yet. */
    SENDS("LOCK TABLE core.email IN SHARE MODE");

    private final String held;

    Job(String held) {
      this.held = held;
    }
  }

  private Object runTheJob() {
    work.runDue();
    return null;
  }

  @ParameterizedTest
  @EnumSource(Job.class)
  void theSuspensionBesideTheJobThatSends(Job job) throws Exception {
    superAdminIsThere();
    new Browser().ask(reference).then().statusCode(200);
    helper.whileOneWaits(job.held, this::runTheJob, this::suspend);
    assertNothingWaits();
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL"))
        .isEqualTo(job == Job.WAITS ? "0" : "1");
    assertNoCodeIsLeft();
  }

  /** The suspension has changed everything, and isn't saved, so the job doesn't see it. */
  @Test
  void theJobBesideASuspensionThatIsNotSavedYet() throws Exception {
    superAdminIsThere();
    new Browser().ask(reference).then().statusCode(200);
    helper.whileOneWaits(
        // Of Staff. It ends these after everything about the link.
        "SELECT 1 FROM core.session WHERE practice_id IS NOT NULL FOR UPDATE",
        () -> {
          suspend();
          return null;
        },
        work::runDue);
    assertNothingWaits();
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL AND ended_at IS NULL"))
        .isEqualTo("1");
    assertNoCodeIsLeft();
  }

  /** Whatever the job had made, it doesn't leave, and opens nothing afterwards. */
  private void assertNoCodeIsLeft() {
    clock.forward(Duration.ofMinutes(1));
    endSuspension();
    // Also when no email was looked at meanwhile, which would end the code too.
    assertThat(count("core.access_code WHERE grant_id IS NOT NULL AND ended_at IS NULL"))
        .isEqualTo("0");
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(codeByReference(new Browser())).isNotEmpty();
  }

  @Test
  void theSuspensionBesideTheJobThatLocks() throws Exception {
    superAdminIsThere();
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(20);
    settle();
    var before = historyOfRequest();
    helper.whileOneWaits(Job.WAITS.held, this::runTheJob, this::suspend);
    assertNothingWaits();
    assertLocked(false);
    assertThat(historyOfRequest()).isEqualTo(before);
  }

  /** The stored end is over, but not the one that is later by the suspension. */
  @Test
  void theReferenceWorksInTheDaysThatTheSuspensionAdded() {
    var end =
        Instant.parse(
            one(
                "SELECT to_char(expires_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM "
                    + GRANTS
                    + " AND id = '%s'".formatted(link)));
    clock.forward(Duration.ofDays(5));
    suspendedFor(TEN_DAYS);
    clock.stopAt(end.plus(Duration.ofDays(1)));
    var browser = new Browser();
    var code = codeByReference(browser);
    assertRefused(browser.enter(reference, wrong(code)), 422, "wrong-code");
    browser.enter(reference, code, true).then().statusCode(200).body("link", equalTo(link));
    browser.close();
    browser.ask(reference).then().statusCode(200).body("link.link", equalTo(link));
    // Too many wrong ones lock it then too.
    clock.forward(Duration.ofMinutes(1));
    typedByOthers(20);
    settle();
    work.runDue();
    assertLocked(true);
    helper.asAdministrator(
        "UPDATE core.access_grant SET locked_at = NULL WHERE id = '%s'".formatted(link));

    clock.stopAt(end.plus(TEN_DAYS).plusSeconds(1));
    browser.ask(reference).then().statusCode(200).body("link", nullValue());
    assertThat(later()).isEmpty();
    assertNothingWaits();
  }

  /** Whoever opens a Request holds several of these, in any order. */
  @Test
  void whatNobodyWaitsForIsFinishedWithoutWaitingForWhoeverTakesItBack() throws SQLException {
    new Browser().ask(reference);
    new Browser().ask(INVENTED);
    clock.forward(Duration.ofMinutes(10));
    helper.whileHeld(
        "DELETE FROM core.reference_try WHERE reference = '%s'".formatted(reference),
        () ->
            transactions.run(
                PracticeScope.NONE,
                connection -> {
                  tries.finishOld(connection, Duration.ofMinutes(10));
                  return null;
                }));
    assertThat(
            helper.asAdministrator(
                "SELECT reference FROM core.reference_try WHERE done_at IS NULL"))
        .containsExactly(reference);
  }
}
