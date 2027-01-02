package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.history.Actor;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.AnswerKind;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What an Old Practice answers when it doesn't send the Record (Story 3.7, FR-18). */
@ServerTest
class AnswerTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000aa"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final Asked SURGERY =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000ab"),
          "Zebra Surgery",
          "Lithgow",
          "0255505050",
          "GGG-GGH");

  private static final String REASON = remember("Invented words of the old practice");
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject ReferenceWork references;

  private final List<String> log = new ArrayList<>();
  private final Handler recorder =
      new Handler() {
        @Override
        public void publish(LogRecord line) {
          synchronized (log) {
            log.add(line.getLoggerName() + " " + line.getMessage() + " " + line.getThrown());
            if (line.getParameters() != null) {
              log.add(List.of(line.getParameters()).toString());
            }
          }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  private Practice practice;
  private Person staff;
  private String session;
  private Opened opened;

  @BeforeEach
  void anOpenedRequest() {
    begin(List.of(CLINIC));
    Logger.getLogger("").addHandler(recorder);
  }

  /** All of one signature. The first one is {@link #opened}. */
  private List<Opened> begin(List<Asked> asked) {
    helper.startEmpty();
    practice = practices.add().one();
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM core.email");
    var all = requests.open(practice, How.DRAWN, asked);
    opened = all.getFirst();
    staff = practices.person(practice, "STAFF");
    session = practices.sessionOf(staff);
    SentEmails.clear();
    helper.asAdministrator("TRUNCATE core.history");
    return all;
  }

  /** Whatever a test did, the reason is never in the log. */
  @AfterEach
  void theReasonIsNotInTheLog() {
    Logger.getLogger("").removeHandler(recorder);
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
    clock.runNormally();
    assertThat(withoutIds(String.join("\n", log))).doesNotContain(REASON, "Zoë", "1961");
  }

  private static Response answer(Opened by, AnswerKind kind, String reason, UUID press) {
    var body = new HashMap<String, Object>();
    body.put("kind", kind);
    body.put("reason", reason);
    body.put("press", press);
    return by.post("/answer", body);
  }

  private Response answer(AnswerKind kind) {
    return answer(opened, kind, null, UUID.randomUUID());
  }

  private static boolean wasAnswered(Opened by, UUID press) {
    // Without any cookie, because the visit is gone when somebody asks.
    var answer =
        new Opened(by.asked(), by.request(), by.token(), by.link(), Map.of())
            .post("/answered", Map.of("press", press));
    answer.then().statusCode(200).body("size()", equalTo(1));
    return answer.jsonPath().getBoolean("answered");
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain(REASON, "Zo", "1961", "zoe");
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String status() {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(opened.request()));
  }

  private List<String> rows() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', kind, reason) FROM transfers.request_answer
        WHERE request_id = '%s' ORDER BY answered_at, id\
        """
            .formatted(opened.request()));
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(opened.request()));
  }

  private List<Email> notices() {
    emails.sendDue();
    return SentEmails.all().stream()
        .filter(email -> email.subject().startsWith("There is an answer"))
        .toList();
  }

  private JsonPath page() {
    return page(opened);
  }

  private JsonPath page(Opened of) {
    var answer =
        postIn(
            session,
            path(of, "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private String path(String what) {
    return path(opened, what);
  }

  private String path(Opened of, String what) {
    return "/api/staff/practices/%s/requests/%s/%s".formatted(practice.id(), of.request(), what);
  }

  private Response resume(String shown) {
    return postIn(session, path("resume"), Map.of("pressedBy", staff.email(), "answer", shown));
  }

  private String newest() {
    return one(
        """
        SELECT id FROM transfers.request_answer WHERE request_id = '%s'
        ORDER BY answered_at DESC, id DESC\
        """
            .formatted(opened.request()));
  }

  /** What a colleague at another computer gets with the same link and a code of its own. */
  private Opened colleague() {
    var other = newBrowser();
    clock.forward(Duration.ofMinutes(1));
    enter(other, codeFor(other));
    helper.asAdministrator("TRUNCATE core.history");
    SentEmails.clear();
    return other;
  }

  private Opened newBrowser() {
    return new Opened(
        opened.asked(), opened.request(), opened.token(), opened.link(), new LinkedHashMap<>());
  }

  private static void enter(Opened other, String code) {
    var body = Map.of("token", other.token(), "code", code, "remember", true);
    // The first answer only gives the browser the cookie that tells it from others.
    for (var expected : List.of(422, 200)) {
      var answer = other.post("/enter", body);
      answer.then().statusCode(expected);
      answer.getCookies().forEach((name, value) -> other.cookies().put(name, remember(value)));
    }
  }

  private String codeFor(Opened by) {
    // What waited before, as the one about an answer, is no code.
    emails.sendDue();
    SentEmails.clear();
    askForCode(by);
    emails.sendDue();
    return SentEmails.codeIn(SentEmails.all().getLast());
  }

  private void askForCode(Opened by) {
    var sent = one("SELECT codes_sent FROM core.access_grant WHERE id = '%s'".formatted(by.link()));
    by.post("/code", Map.of("token", by.token(), "codesSent", Integer.parseInt(sent)))
        .then()
        .statusCode(200)
        .body("codeSent", equalTo(true));
  }

  /** As if they were sent long ago, so that the limit of an hour isn't what refuses another one. */
  private void forgetCodes() {
    helper.asAdministrator("UPDATE core.access_code SET made_at = made_at - interval '2 hours'");
  }

  private String open(String table) {
    return one("SELECT count(*) FROM " + table);
  }

  private void inPractice(Transactions.Work<Object> work) {
    transactions.run(PracticeScope.of(practice.id()), work);
  }

  // HELP

  @ParameterizedTest
  @EnumSource(names = {"NEEDS_HELP", "PHONE_FIRST"})
  void afterAskingForHelpTheLinkStillWorks(AnswerKind kind) {
    answer(kind)
        .then()
        .statusCode(200)
        .body("answer", equalTo(kind.name()))
        .body("answers", empty());

    assertThat(status()).isEqualTo("CANNOT_UPLOAD");
    var shown = opened.post("/request", null);
    shown
        .then()
        .statusCode(200)
        .body("answer", equalTo(kind.name()))
        .body("answers", empty())
        .body("patient.name", equalTo(OpenedRequests.PATIENT));
    // Also later, in a browser that is remembered and in a new one with a new code.
    opened.post("/leave", null).then().statusCode(204);
    assertRefused(opened.post("/request", null), 401, "not-signed-in");
    var back = opened.post("/resume", Map.of("reopen", true));
    back.then().statusCode(200).body("state", equalTo("WORKS"));
    back.getCookies().forEach((name, value) -> opened.cookies().put(name, remember(value)));
    opened.post("/request", null).then().statusCode(200).body("answer", equalTo(kind.name()));
    assertThat(history())
        .contains(
            "REQUEST_STATUS_CHANGED VISITOR {\"CHOICE\": \""
                + kind
                + "\", \"STATUS\": {\"NEW\": \"CANNOT_UPLOAD\", \"OLD\": \"OPENED\"}}");
    colleague().post("/request", null).then().statusCode(200);
  }

  /** Coming in with a code opens what was only sent, and takes nothing back that was answered. */
  @Test
  void aColleagueWhoComesInLaterLeavesTheAnswerAsItIs() {
    var other = newBrowser();
    clock.forward(Duration.ofMinutes(1));
    var code = codeFor(other);
    SentEmails.clear();
    answer(opened, AnswerKind.NEEDS_HELP, REASON, UUID.randomUUID()).then().statusCode(200);
    var kept =
        """
        SELECT to_jsonb(r)::text FROM transfers.request r WHERE id = '%1$s'
        UNION ALL SELECT a::text FROM transfers.request_answer a WHERE request_id = '%1$s'
        UNION ALL SELECT e::text FROM core.email e WHERE template = 'REQUEST_ANSWERED'\
        """
            .formatted(opened.request());
    var before = helper.asAdministrator(kept);
    assertThat(before).hasSize(3);

    enter(other, code);
    assertThat(helper.asAdministrator(kept)).isEqualTo(before);
    other
        .post("/request", null)
        .then()
        .statusCode(200)
        .body("answer", equalTo("NEEDS_HELP"))
        .body("answers", empty());
    assertThat(notices()).hasSize(1);
  }

  /** What Staff see, and when. */
  @Test
  void staffSeeTheAnswerWithItsTimeAndItsReason() {
    clock.forward(Duration.ofMinutes(3));
    answer(opened, AnswerKind.PHONE_FIRST, REASON, UUID.randomUUID()).then().statusCode(200);
    var page = page();
    assertThat(page.getString("status")).isEqualTo("CANNOT_UPLOAD");
    assertThat(page.getList("answers")).hasSize(1);
    assertThat(page.getString("answers[0].kind")).isEqualTo("PHONE_FIRST");
    assertThat(page.getString("answers[0].reason")).isEqualTo(REASON);
    assertThat(page.getString("answers[0].at")).isEqualTo(clock.instant().toString());
    assertThat(page.getString("resume.link")).isEqualTo("WORKS");
    assertThat(page.getString("resume.until")).startsWith("2027-02-22");
    assertThat(page.getString("history[0].event")).isEqualTo("REQUEST_STATUS_CHANGED");
    assertThat(page.getString("history[0].answer")).isEqualTo("PHONE_FIRST");
    assertThat(page.getString("history[0].choice")).isNull();
    assertThat(page.getString("history[0].at")).isEqualTo(clock.instant().toString());
  }

  // REFUSE

  /** Nothing opens it again: no link, code, session, remembered browser or typed Reference. */
  @ParameterizedTest
  @EnumSource(names = {"NOT_A_PATIENT", "CANNOT_SEND"})
  void afterARefusalNothingOpensTheLinkAgain(AnswerKind kind) {
    var other = colleague();
    clock.forward(Duration.ofMinutes(1));
    var codeBefore = codeFor(other);
    SentEmails.clear();
    forgetCodes();
    // One more has its code on the way.
    clock.forward(Duration.ofMinutes(1));
    askForCode(
        new Opened(CLINIC, opened.request(), opened.token(), opened.link(), new HashMap<>()));
    assertThat(open("core.access_code WHERE purpose = 'OPEN_LINK' AND ended_at IS NULL"))
        .isNotEqualTo("0");

    answer(kind)
        .then()
        .statusCode(200)
        .body("answer", equalTo(kind.name()))
        .body("answers", empty());

    assertThat(status()).isEqualTo("REFUSED");
    // At once, and not only when somebody comes back.
    assertThat(open("core.link_visit") + open("core.remembered_browser")).isEqualTo("00");
    for (var browser : List.of(opened, other)) {
      for (var what : List.of("/request", "/signed-form", "/active")) {
        assertRefused(browser.post(what, null), 401, "not-signed-in");
      }
      assertRefused(browser.call("GET", "", null), 401, "not-signed-in");
      assertRefused(browser.post("/resume", Map.of("reopen", true)), 403, "link-refused");
      browser
          .reopen()
          .then()
          .statusCode(200)
          .body("state", equalTo("ENDED"))
          .body("visit", nullValue());
      browser
          .post("/enter", Map.of("token", other.token(), "code", codeBefore, "remember", true))
          .then()
          .body("visit", nullValue());
      browser
          .post("/code", Map.of("token", other.token(), "codesSent", 3))
          .then()
          .body("codeSent", nullValue());
    }
    assertThat(open("core.access_code WHERE purpose = 'OPEN_LINK' AND ended_at IS NULL"))
        .isEqualTo("0");
    assertThat(open("core.access_grant WHERE purpose = 'UPLOAD' AND ended_at IS NULL"))
        .isEqualTo("0");
    // Neither the code that waited nor a new one for the Reference leaves.
    forgetCodes();
    clock.forward(Duration.ofMinutes(5));
    Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .contentType("application/json")
        .body(Map.of("reference", CLINIC.reference(), "press", UUID.randomUUID()))
        .post("/api/visitor/references/ask")
        .then()
        .statusCode(200);
    references.runDue();
    assertThat(notices()).hasSize(1);
    // The practice hears of the answer, and the Patient that there is a problem.
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(people.left())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(OpenedRequests.EMAIL));
  }

  /** The pages that refuse to open say how to phone, and never what was answered. */
  @Test
  void theEndedPageDoesNotSayWhichAnswerItWas() {
    answer(opened, AnswerKind.NOT_A_PATIENT, REASON, UUID.randomUUID()).then().statusCode(200);
    var answer = opened.reopen();
    assertThat(answer.asString())
        .contains("Invented Practice One", "(02) 5550 1199")
        .doesNotContain("NOT_A_PATIENT", "REFUSED", REASON, "Zo", "7KQ");
  }

  // REASON

  static Stream<Arguments> reasons() {
    var emoji = "\uD83D\uDC4B";
    return Stream.of(
        Arguments.of(null, null),
        Arguments.of("", null),
        Arguments.of(" \n\t\u00A0", null),
        Arguments.of("\u202E\u200B\u2066", null),
        Arguments.of("  Moved\r\n to\u2028Perth ", "Moved to Perth"),
        Arguments.of("a".repeat(500), "a".repeat(500)),
        Arguments.of(emoji.repeat(500), emoji.repeat(500)),
        Arguments.of("abc\u202Ecba", "abccba"),
        Arguments.of("\u05E9\u05DC\u05D5\u05DD", "\u05E9\u05DC\u05D5\u05DD"),
        Arguments.of("<script>alert(1)</script>", "<script>alert(1)</script>"),
        Arguments.of("{REFERENCE} {LINK} %s '; --", "{REFERENCE} {LINK} %s '; --"),
        Arguments.of("before\u0000after", "before after"));
  }

  @ParameterizedTest
  @MethodSource("reasons")
  void aReasonIsKeptAsPlainTextOnOneLine(String typed, String kept) {
    answer(opened, AnswerKind.NEEDS_HELP, typed, UUID.randomUUID()).then().statusCode(200);
    assertThat(page().getString("answers[0].reason")).isEqualTo(kept);
  }

  /** Half of a sign, which no text can hold, isn't kept. */
  @Test
  void aBrokenSignIsNoProblem() {
    opened
        .post(
            "/answer",
            "{\"kind\": \"NEEDS_HELP\", \"reason\": \"a\\ud83db\", \"press\": \"%s\"}"
                .formatted(UUID.randomUUID()))
        .then()
        .statusCode(200);
    assertThat(rows()).containsExactly("NEEDS_HELP a b");
  }

  @ParameterizedTest
  @ValueSource(ints = {501, 100_000})
  void aReasonThatIsTooLongChangesNothing(int length) {
    var press = UUID.randomUUID();
    var typed = REASON + "a".repeat(length - REASON.length());
    assertRefused(answer(opened, AnswerKind.CANNOT_SEND, typed, press), 422, "reason-too-long");
    assertThat(status()).isEqualTo("OPENED");
    assertThat(rows()).isEmpty();
    assertThat(notices()).isEmpty();
    // The same press can be sent again with fewer words.
    answer(opened, AnswerKind.CANNOT_SEND, REASON, press).then().statusCode(200);
    assertThat(rows()).containsExactly("CANNOT_SEND " + REASON);
  }

  /** Only on the page of the Request, for the people of the practice. */
  @ParameterizedTest
  @EnumSource(AnswerKind.class)
  void theReasonStandsNowhereElse(AnswerKind kind) {
    var press = UUID.randomUUID();
    var said = new ArrayList<String>();
    said.add(answer(opened, kind, REASON, press).asString());
    said.add(answer(opened, kind, REASON, press).asString());
    said.add(answer(opened, AnswerKind.NEEDS_HELP, REASON, UUID.randomUUID()).asString());
    said.add(opened.post("/request", null).asString());
    said.add(opened.post("/resume", Map.of("reopen", true)).asString());
    said.add(opened.reopen().asString());
    said.add(opened.post("/answered", Map.of("press", press)).asString());
    var list = "/api/staff/practices/%s/requests/list".formatted(practice.id());
    said.add(postIn(session, list, Map.of("list", "OPEN")).asString());
    var parts = Map.of("page", UUID.randomUUID(), "openedBy", staff.email());
    var page = postIn(session, path("open"), parts);
    assertThat(page.asString()).containsOnlyOnce(REASON);
    said.add(postIn(session, path("history"), parts).asString());
    assertThat(notices()).hasSize(1);
    SentEmails.all().forEach(email -> said.add(email.toString()));
    assertThat(said).isNotEmpty().noneMatch(text -> text.contains(REASON));
    // In the database, it is in this one row.
    for (var table :
        helper.asAdministrator(
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace
            WHERE relkind = 'r' AND nspname IN ('core', 'transfers')\
            """)) {
      assertThat(
              one("SELECT count(*) FROM %s t WHERE t::text LIKE '%%%s%%'".formatted(table, REASON)))
          .as(table)
          .isEqualTo(table.equals("transfers.request_answer") ? "1" : "0");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"reason\": \"%s\", \"press\": \"%s\"}",
        "{\"kind\": \"NEEDS_HELP\", \"reason\": \"%s\"}",
        "{\"kind\": \"INVENTED\", \"reason\": \"%s\", \"press\": \"%s\"}",
        "{\"kind\": \"NEEDS_HELP\", \"reason\": [\"%s\"], \"press\": \"%s\"}",
        "{\"kind\": \"NEEDS_HELP\", \"reason\": \"%s\", \"press\": \"no ID\"}"
      })
  void aBodyThatIsWrongSaysNothingBack(String body) {
    assertRefused(
        opened.post("/answer", body.formatted(REASON, UUID.randomUUID())), 400, "bad-request");
    assertThat(rows()).isEmpty();
    assertThat(status()).isEqualTo("OPENED");
  }

  // The notice

  /** The Reference and nothing else, to the Reply Inbox that was checked last (G-16). */
  @ParameterizedTest
  @EnumSource(AnswerKind.class)
  void theReplyInboxHearsThatThereIsAnAnswer(AnswerKind kind) {
    helper.asAdministrator(
        """
        UPDATE core.reply_inbox SET address = 'newer@clinic.example' WHERE state = 'CONFIRMED';
        UPDATE core.practice SET identity_version = identity_version + 1\
        """);
    answer(opened, kind, REASON, UUID.randomUUID()).then().statusCode(200);
    assertThat(notices())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo("checked@clinic.example");
          assertThat(email.subject()).isEqualTo("There is an answer to request 7KQ-4TX");
          assertThat(email.text())
              .contains("the reference 7KQ-4TX.")
              .doesNotContain("Zo", "1961", "Middle Street", "http", REASON, kind.name());
        });
    assertThat(notices()).hasSize(1);
  }

  /** Nobody ever checked an inbox, so no email leaves, but the answer counts. */
  @Test
  void withoutACheckedInboxTheAnswerIsStillThere() {
    answer(AnswerKind.NEEDS_HELP).then().statusCode(200);
    helper.asAdministrator("DELETE FROM core.practice_check");
    assertThat(notices()).isEmpty();
    assertThat(rows()).containsExactly("NEEDS_HELP");
    assertThat(page().getList("answers")).hasSize(1);
  }

  /** The limit takes away an email, and never an answer. */
  @Test
  void afterFiveEmailsInADayTheAnswersStillCount() {
    for (var round = 1; round <= 7; round++) {
      clock.forward(Duration.ofMinutes(1));
      assertThat(status()).isEqualTo("OPENED");
      answer(AnswerKind.NEEDS_HELP).then().statusCode(200);
      assertThat(rows()).hasSize(round);
      assertThat(notices()).hasSize(Math.min(round, 5));
      resume(newest()).then().statusCode(204);
    }
    assertThat(page().getList("answers")).hasSize(7);
    clock.forward(Duration.ofDays(1));
    session = practices.sessionOf(staff);
    // The visit is over after a day, so somebody comes back.
    var again = colleague();
    answer(again, AnswerKind.CANNOT_SEND, null, UUID.randomUUID()).then().statusCode(200);
    assertThat(notices()).hasSize(1);
  }

  /** It ends the link, so somebody must hear of it. */
  @Test
  void aRefusalAlwaysTellsThePractice() {
    for (var round = 1; round <= 6; round++) {
      clock.forward(Duration.ofMinutes(1));
      answer(AnswerKind.PHONE_FIRST).then().statusCode(200);
      assertThat(notices()).hasSize(Math.min(round, 5));
      resume(newest()).then().statusCode(204);
    }
    clock.forward(Duration.ofMinutes(1));
    answer(AnswerKind.NOT_A_PATIENT).then().statusCode(200);
    assertThat(notices()).hasSize(6);
  }

  /** Only the answers that keep the link count for the limit. */
  @Test
  void earlierRefusalsTakeAwayNoEmail() {
    helper.asAdministrator(
        """
        INSERT INTO transfers.request_answer (id, request_id, practice_id, kind, press, answered_at)
        SELECT gen_random_uuid(), id, practice_id, 'CANNOT_SEND', gen_random_uuid(), '%s'
        FROM transfers.request, generate_series(1, 5) WHERE id = '%s'\
        """
            .formatted(clock.instant(), opened.request()));
    clock.forward(Duration.ofMinutes(1));
    answer(AnswerKind.NEEDS_HELP).then().statusCode(200);
    assertThat(notices()).hasSize(1);
  }

  /** The answer itself, and after a refusal that the Patient is emailed about a problem. */
  private static int entriesAfter(AnswerKind kind) {
    return kind.status() == Status.REFUSED ? 2 : 1;
  }

  // TWICE

  @ParameterizedTest
  @EnumSource(AnswerKind.class)
  void theSamePressTwentyTimesAtOnceCountsOnce(AnswerKind kind) throws Exception {
    var press = UUID.randomUUID();
    var answers = new ArrayList<Future<Response>>();
    try (var callers = Executors.newFixedThreadPool(20)) {
      for (var time = 0; time < 20; time++) {
        answers.add(callers.submit(() -> answer(opened, kind, REASON, press)));
      }
    }
    var kept = 0;
    for (var one : answers) {
      // After a refusal, nothing is open any more for whoever comes later.
      assertThat(one.get().statusCode())
          .isIn(kind.status() == Status.REFUSED ? List.of(200, 401) : List.of(200));
      kept += one.get().statusCode() == 200 ? 1 : 0;
    }
    assertThat(kept).isPositive();
    assertThat(rows()).containsExactly(kind + " " + REASON);
    assertThat(history()).hasSize(entriesAfter(kind));
    assertThat(notices()).hasSize(1);
    assertThat(wasAnswered(opened, press)).isTrue();
  }

  /** The page never heard that a refusal counted, and the link is over. */
  @Test
  void onlyThePageThatSentARefusalHearsThatItCounted() {
    var press = UUID.randomUUID();
    assertThat(wasAnswered(opened, press)).isFalse();
    answer(opened, AnswerKind.CANNOT_SEND, null, press).then().statusCode(200);
    assertRefused(answer(opened, AnswerKind.CANNOT_SEND, null, press), 401, "not-signed-in");
    assertThat(wasAnswered(opened, press)).isTrue();
    assertThat(wasAnswered(opened, UUID.randomUUID())).isFalse();
    var nowhere =
        new Opened(CLINIC, opened.request(), "none", UUID.randomUUID().toString(), Map.of());
    assertThat(wasAnswered(nowhere, press)).isFalse();
    var link = new Opened(CLINIC, opened.request(), "none", practice.openForm() + "", Map.of());
    assertThat(wasAnswered(link, press)).isFalse();
  }

  /** The answer was lost, Staff pressed "Resume", and then the page sends the same again. */
  @Test
  void anOldPressAfterResumeChangesNothing() {
    var press = UUID.randomUUID();
    answer(opened, AnswerKind.NEEDS_HELP, null, press).then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
    resume(newest()).then().statusCode(204);
    clock.forward(Duration.ofSeconds(1));
    // It says what stands now, so the page shows the four answers again.
    answer(opened, AnswerKind.NEEDS_HELP, null, press)
        .then()
        .statusCode(200)
        .body("answer", nullValue())
        .body("answers", hasSize(4));
    assertThat(status()).isEqualTo("OPENED");
    assertThat(rows()).hasSize(1);
    // A new press is a new answer.
    answer(AnswerKind.NEEDS_HELP).then().statusCode(200);
    assertThat(status()).isEqualTo("CANNOT_UPLOAD");
    assertThat(rows()).hasSize(2);
  }

  /** The same press again is "done", also with its reason. Another one with a reason isn't. */
  @Test
  void theSameAnswerAgainSaysWhetherItsWordsWereKept() {
    var press = UUID.randomUUID();
    answer(opened, AnswerKind.PHONE_FIRST, REASON, press).then().statusCode(200);
    var before = helper.asAdministrator("SELECT a::text FROM transfers.request_answer a");
    for (var again :
        List.of(
            answer(opened, AnswerKind.PHONE_FIRST, REASON, press),
            answer(AnswerKind.PHONE_FIRST),
            answer(opened, AnswerKind.PHONE_FIRST, " ", UUID.randomUUID()))) {
      again.then().statusCode(200).body("answer", equalTo("PHONE_FIRST")).body("answers", empty());
    }
    var other = UUID.randomUUID();
    var late = answer(opened, AnswerKind.PHONE_FIRST, REASON + " and more", other);
    assertRefused(late, 409, "already-answered");
    late.then().body("kind", equalTo("PHONE_FIRST"));
    assertThat(wasAnswered(opened, other)).isFalse();
    assertThat(helper.asAdministrator("SELECT a::text FROM transfers.request_answer a"))
        .isEqualTo(before);
    assertThat(notices()).hasSize(1);
  }

  /** While two releases run, the older one meets what only the newer one knows. */
  @Test
  void anAnswerOfALaterReleaseIsNoFault() {
    var press = UUID.randomUUID();
    helper.asAdministrator(
        "ALTER TABLE transfers.request_answer DROP CONSTRAINT request_answer_kind_check");
    try {
      helper.asAdministrator(
          """
          INSERT INTO transfers.request_answer (id, request_id, practice_id, kind, press, answered_at)
          SELECT gen_random_uuid(), id, practice_id, 'INVENTED', '%s', '%s'
          FROM transfers.request WHERE id = '%s'\
          """
              .formatted(press, clock.instant(), opened.request()));
      assertThat(wasAnswered(opened, press)).isTrue();
      assertRefused(answer(opened, AnswerKind.NEEDS_HELP, null, press), 409, "request-changed");
      assertThat(status()).isEqualTo("OPENED");
    } finally {
      helper.asAdministrator(
          """
          DELETE FROM transfers.request_answer WHERE kind = 'INVENTED';
          ALTER TABLE transfers.request_answer ADD CONSTRAINT request_answer_kind_check
            CHECK (kind IN ('NEEDS_HELP', 'PHONE_FIRST', 'NOT_A_PATIENT', 'CANNOT_SEND'))\
          """);
    }
  }

  /** A fault before the end: nothing is kept, and the same press works afterwards. */
  @ParameterizedTest
  @CsvSource({
    "transfers.request_answer, INSERT",
    "transfers.request, UPDATE",
    "core.history, INSERT",
    "core.email, INSERT",
    "core.access_grant, UPDATE"
  })
  void aFaultKeepsNothing(String table, String change) {
    var press = UUID.randomUUID();
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE %s ON %s
          FOR EACH ROW EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(change, table));
    var failed = answer(opened, AnswerKind.CANNOT_SEND, REASON, press);
    assertThat(failed.statusCode()).isGreaterThanOrEqualTo(500);
    assertThat(failed.asString()).doesNotContain(REASON);
    helper.asAdministrator("DROP FUNCTION transfers.invented_failure CASCADE");
    assertThat(status()).isEqualTo("OPENED");
    assertThat(rows()).isEmpty();
    assertThat(wasAnswered(opened, press)).isFalse();
    answer(opened, AnswerKind.CANNOT_SEND, REASON, press).then().statusCode(200);
    assertThat(rows()).hasSize(1);
  }

  // TWO_ANSWERS

  static Stream<Arguments> pairs() {
    return Stream.of(AnswerKind.values())
        .flatMap(
            first -> Stream.of(AnswerKind.values()).map(second -> Arguments.of(first, second)));
  }

  /** Two people, each with a computer of their own. The one who came first counts. */
  @ParameterizedTest
  @MethodSource("pairs")
  void ofTwoAnswersAtOnceTheFirstCounts(AnswerKind first, AnswerKind second) throws Exception {
    var other = colleague();
    var press = UUID.randomUUID();
    var answers =
        helper.whileLocked(
            HOLD,
            () -> answer(opened, first, "One", UUID.randomUUID()),
            () -> answer(other, second, "Two", press));
    answers.get(0).get().then().statusCode(200).body("answer", equalTo(first.name()));
    var late = answers.get(1).get();
    if (first.status() == Status.REFUSED) {
      assertRefused(late, 401, "not-signed-in");
    } else {
      // Also when both say the same, because the words of the second one aren't kept.
      assertRefused(late, 409, "already-answered");
      late.then().body("kind", equalTo(first.name()));
    }
    assertThat(wasAnswered(other, press)).isFalse();
    assertThat(rows()).containsExactly(first + " One");
    assertThat(status()).isEqualTo(first.status().name());
    assertThat(history()).hasSize(entriesAfter(first));
    assertThat(notices()).hasSize(1);
  }

  // Beside something else at the same moment

  private Object close(ClosedReason why) {
    inPractice(connection -> {
      PracticeLock.hold(connection);
      lifecycle.change(
          connection,
          Actor.person(staff.id()),
          UUID.fromString(opened.request()),
          Status.CLOSED,
          why);
      return null;
    });
    return why;
  }

  static Stream<Arguments> endings() {
    return Stream.of(AnswerKind.NEEDS_HELP, AnswerKind.NOT_A_PATIENT)
        .flatMap(kind ->
            Stream.of(ClosedReason.WITHDRAWN, ClosedReason.CLOSED_BY_STAFF)
                .flatMap(why ->
                    Stream.of(true, false).map(isFirst -> Arguments.of(kind, why, isFirst))));
  }

  /** Whatever came first, it ends closed. An answer that came later isn't kept. */
  @ParameterizedTest
  @MethodSource("endings")
  void anAnswerBesideAWithdrawalOrAClose(AnswerKind kind, ClosedReason why, boolean isFirst)
      throws Exception {
    Callable<Object> answer = () -> answer(opened, kind, null, UUID.randomUUID());
    Callable<Object> end = () -> close(why);
    var done =
        isFirst ? helper.whileLocked(HOLD, answer, end) : helper.whileLocked(HOLD, end, answer);
    var said = (Response) done.get(isFirst ? 0 : 1).get();
    done.get(isFirst ? 1 : 0).get();
    if (isFirst) {
      said.then().statusCode(200);
    } else {
      assertRefused(said, 401, "not-signed-in");
    }
    assertThat(rows()).hasSize(isFirst ? 1 : 0);
    assertThat(status()).isEqualTo("CLOSED");
    // It would call Staff to something that is over.
    assertThat(notices()).isEmpty();
  }

  /** Whoever reads the page can press "Resume" while somebody answers again. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anAnswerBesideResume(boolean isAnswerFirst) throws Exception {
    answer(AnswerKind.NEEDS_HELP).then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
    var shown = newest();
    Callable<Response> answer =
        () -> answer(opened, AnswerKind.PHONE_FIRST, null, UUID.randomUUID());
    Callable<Response> resume = () -> resume(shown);
    var done =
        isAnswerFirst
            ? helper.whileLocked(HOLD, answer, resume)
            : helper.whileLocked(HOLD, resume, answer);
    var answered = done.get(isAnswerFirst ? 0 : 1).get();
    done.get(isAnswerFirst ? 1 : 0).get().then().statusCode(204);
    if (isAnswerFirst) {
      assertRefused(answered, 409, "already-answered");
      assertThat(status()).isEqualTo("OPENED");
      assertThat(rows()).containsExactly("NEEDS_HELP");
    } else {
      answered.then().statusCode(200);
      assertThat(status()).isEqualTo("CANNOT_UPLOAD");
      assertThat(rows()).containsExactly("NEEDS_HELP", "PHONE_FIRST");
      // The page that shows the older one doesn't pass over it.
      assertRefused(resume(shown), 409, "request-changed");
      assertThat(status()).isEqualTo("CANNOT_UPLOAD");
    }
  }

  static Stream<Arguments> stops() {
    return Stream.of(
            "UPDATE core.practice SET status = 'SUSPENDED'",
            "UPDATE core.access_grant SET ended_at = now(), end_reason = 'REPLACED' WHERE purpose = 'UPLOAD'",
            "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'",
            SignInHelper.endingLink())
        .flatMap(change ->
            Stream.of(AnswerKind.NEEDS_HELP, AnswerKind.NOT_A_PATIENT)
                .map(kind -> Arguments.of(change, kind)));
  }

  /** ENDED: while the answer waits, the link or the practice stops. */
  @ParameterizedTest
  @MethodSource("stops")
  void whatStopsWhileTheAnswerWaitsRefusesIt(String change, AnswerKind kind) throws Exception {
    clock.forward(Duration.ofSeconds(2));
    assertRefused(helper.whileItChanges(change, () -> answer(kind)), 401, "not-signed-in");
    assertThat(status()).isEqualTo("OPENED");
    assertThat(rows()).isEmpty();
    assertThat(notices()).isEmpty();
  }

  // ENDED

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.practice SET status = 'SUSPENDED'",
        TwoPractices.MARKED,
        "UPDATE core.access_grant SET ended_at = now(), end_reason = 'REPLACED' WHERE purpose = 'UPLOAD'",
        "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'",
        "THE TIME OF THE LINK",
        "UPDATE core.link_visit SET ends_at = started_at + interval '1 millisecond'"
      })
  void whatHasStoppedTakesNoAnswer(String change) {
    helper.asAdministrator(change.startsWith("THE TIME") ? SignInHelper.endingLink() : change);
    clock.forward(Duration.ofSeconds(2));
    for (var kind : AnswerKind.values()) {
      assertRefused(answer(opened, kind, REASON, UUID.randomUUID()), 401, "not-signed-in");
    }
    assertThat(status()).isEqualTo("OPENED");
    assertThat(rows()).isEmpty();
    assertThat(history()).isEmpty();
  }

  /** With the product off, what is open goes on, and so does an answer. */
  @Test
  void withTransfersOffAnAnswerStillCounts() {
    practices.switchOff(practice);
    answer(AnswerKind.CANNOT_SEND).then().statusCode(200);
    assertThat(status()).isEqualTo("REFUSED");
    assertThat(notices()).hasSize(1);
  }

  /** The table of the product requirements: an answer is only possible at Opened (D-21). */
  @ParameterizedTest
  @EnumSource(Status.class)
  void anAnswerIsPossibleOnlyWhileItIsOpened(Status now) {
    helper.asAdministrator("ALTER TABLE transfers.request DISABLE TRIGGER check_status");
    try {
      helper.asAdministrator(
          "UPDATE transfers.request SET status = '%s', closed_reason = %s WHERE id = '%s'"
              .formatted(now, now == Status.CLOSED ? "'EXPIRED'" : "NULL", opened.request()));
    } finally {
      helper.asAdministrator("ALTER TABLE transfers.request ENABLE TRIGGER check_status");
    }
    if (now == Status.OPENED) {
      opened.post("/request", null).then().statusCode(200).body("answers", hasSize(4));
      return;
    }
    var isOpen = List.of(Status.SENT, Status.CANNOT_UPLOAD, Status.BEING_CHECKED).contains(now);
    if (isOpen) {
      opened.post("/request", null).then().statusCode(200).body("answers", empty());
    }
    for (var kind : AnswerKind.values()) {
      assertRefused(answer(kind), isOpen ? 409 : 401, isOpen ? "request-changed" : "not-signed-in");
    }
    assertThat(rows()).isEmpty();
    assertThat(status()).isEqualTo(now.name());
  }

  /** A link with no code isn't enough, and neither is the visit of another link. */
  @Test
  void whoeverOnlyHasTheLinkCanNotAnswer() {
    var stolen =
        new Opened(CLINIC, opened.request(), opened.token(), opened.link(), new HashMap<>());
    assertRefused(
        answer(stolen, AnswerKind.CANNOT_SEND, REASON, UUID.randomUUID()), 401, "not-signed-in");
    assertThat(rows()).isEmpty();
  }

  /** The others of the same signature don't hear of it. */
  @Test
  void anotherRequestOfTheSameSignatureGoesOn() {
    var before =
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', 'WAITING_FOR_SIGNATURE', status_since,
          created_at, practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
        """;
    var other = one(before.formatted(practice.directoryEntry(), opened.request()));
    answer(AnswerKind.CANNOT_SEND).then().statusCode(200);
    assertThat(one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(other)))
        .isEqualTo("WAITING_FOR_SIGNATURE");
  }

  /** Both were sent and opened, so each has an answer of its own, and its own words. */
  @Test
  void twoRequestsOfOneSignatureHaveEachTheirOwnAnswer() {
    var second = begin(List.of(CLINIC, SURGERY)).getLast();
    var words = List.of(REASON + " one", REASON + " two");
    var presses = List.of(UUID.randomUUID(), UUID.randomUUID());
    answer(opened, AnswerKind.NEEDS_HELP, words.get(0), presses.get(0)).then().statusCode(200);
    second
        .post("/request", null)
        .then()
        .statusCode(200)
        .body("answer", nullValue())
        .body("answers", hasSize(4));
    assertThat(page(second).getList("answers")).isEmpty();
    clock.forward(Duration.ofSeconds(1));
    answer(second, AnswerKind.PHONE_FIRST, words.get(1), presses.get(1)).then().statusCode(200);

    opened.post("/request", null).then().statusCode(200).body("answer", equalTo("NEEDS_HELP"));
    second.post("/request", null).then().statusCode(200).body("answer", equalTo("PHONE_FIRST"));
    assertThat(page(opened).getList("answers.reason")).containsExactly(words.get(0));
    assertThat(page(second).getList("answers.reason")).containsExactly(words.get(1));
    assertThat(wasAnswered(opened, presses.get(0))).isTrue();
    assertThat(wasAnswered(second, presses.get(1))).isTrue();
    assertThat(wasAnswered(opened, presses.get(1))).isFalse();
    assertThat(wasAnswered(second, presses.get(0))).isFalse();
  }

  @Test
  void theEmailsAboutOneDoNotStopThoseAboutAnother() {
    var second = begin(List.of(CLINIC, SURGERY)).getLast();
    for (var round = 1; round <= 6; round++) {
      clock.forward(Duration.ofMinutes(1));
      answer(AnswerKind.NEEDS_HELP).then().statusCode(200);
      resume(newest()).then().statusCode(204);
    }
    answer(AnswerKind.NEEDS_HELP).then().statusCode(200);
    assertThat(notices()).isEmpty();
    answer(second, AnswerKind.NEEDS_HELP, null, UUID.randomUUID()).then().statusCode(200);
    assertThat(notices())
        .singleElement()
        .satisfies(email -> assertThat(email.subject()).endsWith("GGG-GGH"));
  }
}
