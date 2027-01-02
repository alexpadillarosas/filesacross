package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.outside.OutsideStore;
import com.filesacross.core.outside.OutsideWork;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.OutsideFiles;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.AnswerKind;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.Sendings;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Staff withdraw or close a Request that the Old Practice has (Story 3.8, FR-10). One whose email
 * hasn't left is in SendRequestTest, and the table of all statuses in StopRequestTest.
 */
@ServerTest
class WithdrawSentRequestTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000aa"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final Asked ROOMS =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000bb"),
          "Harbour Rooms",
          "Nowra",
          "0255501234",
          "QQQ-QQQ");

  private static final String NOTE = remember("The invented patient moved to Hobart");
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";
  private static final String NOT_DELIVERED = "ENDED_EMAIL_NOT_DELIVERED JOB {}";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject ReferenceWork references;
  @Inject Sendings sendings;
  @Inject Outbox outbox;
  @Inject EmailSender recording;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;
  @Inject CleanUp cleanUp;
  @Inject OutsideWork outsideWork;
  @Inject OutsideStore store;

  private final List<EmailReports.Report> reports = new ArrayList<>();
  private Both both;
  private Practice practice;
  private Person staff;
  private String session;

  /** Two of one signature, each opened by its Old Practice in a browser that is remembered. */
  private Opened opened;

  private Opened other;
  private String address;

  @BeforeEach
  void twoOpenedRequests() {
    helper.startEmpty();
    both = practices.add();
    practice = both.one();
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM core.email");
    var sent = requests.open(practice, How.DRAWN, List.of(CLINIC, ROOMS));
    opened = sent.get(0);
    other = sent.get(1);
    staff = practices.person(practice, "STAFF");
    session = practices.sessionOf(staff);
    address = addressOf(CLINIC);
    SentEmails.clear();
    helper.asAdministrator("TRUNCATE core.history, core.outside_entry");
    helper.asAdministrator("UPDATE core.outside_counter SET last_number = 0");
    reports.clear();
  }

  @AfterEach
  void asBefore() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
    clock.runNormally();
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String count(String rows) {
    return one("SELECT count(*) FROM " + rows);
  }

  private String addressOf(Asked asked) {
    return one(
        "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
            .formatted(asked.entry()));
  }

  private String stateOf(Opened request) {
    return one(
        """
        SELECT concat_ws(' ', status, closed_reason, closed_choice) FROM transfers.request
        WHERE id = '%s'\
        """
            .formatted(request.request()));
  }

  private String path(Opened request, String what) {
    return "/api/staff/practices/%s/requests/%s/%s"
        .formatted(practice.id(), request.request(), what);
  }

  private Response end(Opened request, String kind, String shown, String choice) {
    return end(request, kind, shown, choice, "EMAIL");
  }

  private Response end(Opened request, String kind, String shown, String choice, String telling) {
    var body = new HashMap<String, Object>();
    body.put("status", shown);
    body.put("since", helper.sinceOf(request.request()));
    body.put("telling", telling);
    body.put("pressedBy", staff.email());
    if (kind.equals("close")) {
      body.put("choice", choice);
      body.put("note", choice.equals("OTHER") ? NOTE : null);
    }
    return postIn(session, path(request, kind), body);
  }

  private Response withdraw() {
    return withdraw("EMAIL");
  }

  private Response withdraw(String telling) {
    return end(opened, "withdraw", "OPENED", null, telling);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private JsonPath page(Opened request) {
    var answer =
        postIn(
            session,
            path(request, "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private void answered(Opened request, String kind) {
    clock.forward(Duration.ofSeconds(1));
    request
        .post("/answer", Map.of("kind", kind, "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
  }

  private List<String> history(Opened request) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(request.request()));
  }

  /** The kind and the subject of what waits for the log outside the database. */
  private List<String> outside() {
    return helper.asAdministrator(
        "SELECT number || ' ' || kind || ' ' || subject_id FROM core.outside_entry ORDER BY number");
  }

  private List<String> notices() {
    return helper.asAdministrator(
        "SELECT state || ' ' || about_id FROM core.email WHERE template = 'REQUEST_ENDED' ORDER BY id");
  }

  /** The first answer to a code only gives a browser the cookie that tells it from others. */
  private static void knows(Opened browser) {
    browser
        .post("/enter", Map.of("token", browser.token(), "code", "012345", "remember", true))
        .getCookies()
        .forEach((name, value) -> browser.cookies().put(name, remember(value)));
  }

  /** Everything that a refusal or a fault could change. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.signing_pack t
        UNION ALL SELECT t::text FROM transfers.patient_check t
        UNION ALL SELECT t::text FROM core.access_grant t
        UNION ALL SELECT t::text FROM core.access_code t
        UNION ALL SELECT (to_jsonb(t) - 'ends_at')::text FROM core.link_visit t
        UNION ALL SELECT t::text FROM core.remembered_browser t
        UNION ALL SELECT t::text FROM core.email t UNION ALL SELECT t::text FROM core.outside_entry t
        UNION ALL SELECT t::text FROM core.outside_counter t
        UNION ALL SELECT t::text FROM transfers.directory_address t ORDER BY 1\
        """);
  }

  private EmailWorker workerWith(EmailSender sender) {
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
    return new EmailWorker(transactions, outbox, sender, given, from, links, modules, gate, clock);
  }

  /** The provider says something about the newest email of this kind about this Request. */
  private void report(Opened request, String template, EmailReports.Kind kind) {
    var id =
        one(
            """
            SELECT message_id FROM core.email WHERE about_id = '%s' AND template = '%s'
            ORDER BY id DESC LIMIT 1\
            """
                .formatted(request.request(), template));
    reports.add(new EmailReports.Report(id, kind, "receipt"));
    workerWith(recording).readReports();
    // Otherwise the same report would come back for ever.
    assertThat(reports).isEmpty();
  }

  private void hasAnotherAddress() {
    practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
  }

  // WITHDRAW and CLOSE

  static Stream<Arguments> endings() {
    return Stream.of("SENT", "OPENED", "CANNOT_UPLOAD", "REFUSED", "BEING_CHECKED")
        .flatMap(status -> Stream.of("withdraw", "close").map(kind -> Arguments.of(status, kind)));
  }

  /** A moment later nothing of this Request works, and everything of the other one does. */
  @ParameterizedTest
  @MethodSource("endings")
  void afterTheEndNothingOfTheRequestWorks(String status, String kind) {
    clock.forward(Duration.ofMinutes(2));
    // Somebody else has the link, and a code is on its way to them.
    var colleague =
        new Opened(CLINIC, opened.request(), opened.token(), opened.link(), new HashMap<>());
    colleague.post("/code", Map.of("token", opened.token(), "codesSent", 1)).then().statusCode(200);
    knows(colleague);
    if (status.equals("REFUSED")) {
      answered(opened, "CANNOT_SEND");
    } else {
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.request SET status = '%s' WHERE id = '%s'\
          """
              .formatted(status, opened.request()));
      assertThat(count("core.link_visit WHERE grant_id = '%s'".formatted(opened.link())))
          .isEqualTo("1");
    }
    assertThat(page(opened).getString("stop.telling")).isEqualTo("EMAIL");
    helper.asAdministrator("TRUNCATE core.history");

    end(opened, kind, status, "OTHER").then().statusCode(204);

    assertThat(stateOf(opened))
        .isEqualTo(kind.equals("withdraw") ? "CLOSED WITHDRAWN" : "CLOSED CLOSED_BY_STAFF OTHER");
    // At once, and not only when somebody comes back.
    for (var rows :
        List.of(
            "core.link_visit WHERE grant_id = '%s'",
            "core.remembered_browser WHERE grant_id = '%s'",
            "core.access_code WHERE grant_id = '%s' AND ended_at IS NULL",
            "core.access_grant WHERE id = '%s' AND ended_at IS NULL")) {
      assertThat(count(rows.formatted(opened.link()))).as(rows).isEqualTo("0");
    }
    for (var browser : List.of(opened, colleague)) {
      for (var what : List.of("/request", "/signed-form", "/active")) {
        assertRefused(browser.post(what, null), 401, "not-signed-in");
      }
      assertRefused(browser.call("GET", "", null), 401, "not-signed-in");
      assertRefused(
          browser.post("/answer", Map.of("kind", "CANNOT_SEND", "press", UUID.randomUUID())),
          401,
          "not-signed-in");
      assertRefused(browser.post("/resume", Map.of("reopen", true)), 403, "link-refused");
      var shown = browser.reopen();
      shown
          .then()
          .statusCode(200)
          .body("state", equalTo("STOPPED"))
          .body("visit", nullValue())
          .body("codeOpen", equalTo(false))
          .body("practice.name", equalTo("Invented Practice One"))
          .body("practice.phone", equalTo("(02) 5550 1199"));
      // Neither whom it was about, nor which of the two ends it was, nor why.
      assertThat(shown.asString())
          .doesNotContain("Zo", "7KQ", "WITHDRAWN", "CLOSED", NOTE, "reason");
      assertRefused(
          browser.post("/code", Map.of("token", opened.token(), "codesSent", 2)),
          409,
          "link-changed");
      assertRefused(
          browser.post(
              "/enter", Map.of("token", opened.token(), "code", "012345", "remember", true)),
          409,
          "link-changed");
    }
    // The typed Reference has the same answer as always, and no code leaves for it.
    helper.asAdministrator("UPDATE core.access_code SET made_at = made_at - interval '2 hours'");
    Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .contentType("application/json")
        .body(Map.of("reference", CLINIC.reference(), "press", UUID.randomUUID()))
        .post("/api/visitor/references/ask")
        .then()
        .statusCode(200);
    references.runDue();

    // Of everything that waited, only the news of the end leaves.
    emails.sendDue();
    assertBothHearOfTheEnd();
    // The end, and that the Patient is emailed. After a refusal they know of the problem already,
    // or that email isn't needed any more.
    assertThat(history(opened))
        .hasSize(!status.equals("REFUSED") ? 2 : kind.equals("withdraw") ? 3 : 1);
    assertThat(outside())
        .containsExactly(
            "1 %s %s"
                .formatted(
                    kind.equals("withdraw") ? "REQUEST_WITHDRAWN" : "REQUEST_CLOSED",
                    opened.request()));
    var after = page(opened);
    assertThat(after.getString("told")).isEqualTo("EMAILED");
    assertThat(after.getString("stop")).isNull();
    // What was signed stays, so no day for its deletion is set (D-2).
    assertThat(count("transfers.request WHERE delete_at IS NOT NULL")).isEqualTo("0");

    assertThat(stateOf(other)).isEqualTo("OPENED");
    other.post("/request", null).then().statusCode(200);
  }

  /** The Old Practice, and the Patient (Story 5.9). One email each, and nobody else has one. */
  private void assertBothHearOfTheEnd() {
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(people.others()).singleElement().satisfies(this::isTheNotice);
    assertThat(people.left())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(OpenedRequests.EMAIL));
  }

  private void assertOnlyThePatientHearsOfTheEnd() {
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(OpenedRequests.EMAIL));
    assertThat(people.left()).hasSize(1);
  }

  private void isTheNotice(Email email) {
    assertThat(email.to()).isEqualTo(address);
    assertThat(email.subject())
        .isEqualTo("Records request 7KQ-4TX from Invented Practice One has ended");
    assertThat(email.text())
        .contains("Please don't send anything for it.", "(02) 5550 1199")
        .doesNotContain("Zo", NOTE, "patient", "http", "withdr", "closed");
    assertThat(email.sender().name()).isEqualTo("Invented Practice One, by FilesAcross");
    assertThat(email.sender().replyTo())
        .isEqualTo(
            one(
                "SELECT reply_inbox FROM core.practice_identity WHERE practice_id = '%s' ORDER BY version DESC"
                    .formatted(practice.id())));
  }

  /** They stay with the Request, and the end changes nothing about who may do what with them. */
  @ParameterizedTest
  @ValueSource(strings = {"withdraw", "close"})
  void theNotesStayAndMoreCanFollow(String kind) {
    var before = noteOn(opened, "Before the end");
    end(opened, kind, "OPENED", "NOT_NEEDED").then().statusCode(204);
    clock.forward(Duration.ofMinutes(1));
    var after = noteOn(opened, "After the end");
    assertThat(page(opened).getList("notes.id")).containsExactly(after, before);
    assertThat(page(other).getList("notes")).isEmpty();

    var admin = practices.person(practice, "PRACTICE_ADMIN");
    postIn(
            practices.sessionOf(admin),
            path(opened, "notes/" + before + "/delete"),
            Map.of("pressedBy", admin.email()))
        .then()
        .statusCode(204);
    assertThat(page(opened).getList("notes.text")).containsExactly("After the end");
    assertThat(outside())
        .containsExactly(
            "1 %s %s"
                .formatted(
                    kind.equals("withdraw") ? "REQUEST_WITHDRAWN" : "REQUEST_CLOSED",
                    opened.request()),
            "2 NOTE_DELETED " + before);
  }

  /** Gives its ID. */
  private String noteOn(Opened request, String text) {
    var press = UUID.randomUUID();
    postIn(
            session,
            path(request, "notes"),
            Map.of("pressedBy", staff.email(), "text", text, "press", press))
        .then()
        .statusCode(204);
    return one("SELECT id FROM transfers.request_note WHERE press = '%s'".formatted(press));
  }

  /** Its time is over, so nothing of the link is current. It ends all the same. */
  @Test
  void oneWithALinkThatIsOverEndsToo() {
    answered(opened, "NEEDS_HELP");
    helper.asAdministrator(SignInHelper.endingLink());
    clock.forward(Duration.ofMinutes(1));
    end(opened, "withdraw", "CANNOT_UPLOAD", null).then().statusCode(204);
    opened.reopen().then().body("state", equalTo("STOPPED"));
    assertThat(count("core.link_visit WHERE grant_id = '%s'".formatted(opened.link())))
        .isEqualTo("0");
    emails.sendDue();
    assertBothHearOfTheEnd();
  }

  // RACE_ANSWER

  static Stream<Arguments> everyAnswerAndOrder() {
    return Stream.of("withdraw", "close")
        .flatMap(kind ->
            Stream.of(AnswerKind.values())
                .flatMap(said ->
                    Stream.of(true, false).map(first -> Arguments.of(kind, said.name(), first))));
  }

  @ParameterizedTest
  @MethodSource("everyAnswerAndOrder")
  void anAnswerAtTheSameMomentNeverStopsTheEnd(String kind, String said, boolean isAnswerFirst)
      throws Exception {
    Callable<Response> answers =
        () -> opened.post("/answer", Map.of("kind", said, "press", UUID.randomUUID()));
    // The page showed what was so before the answer.
    Callable<Response> ends = () -> end(opened, kind, "OPENED", "NOT_NEEDED");
    var done =
        isAnswerFirst
            ? helper.whileLocked(HOLD, answers, ends)
            : helper.whileLocked(HOLD, ends, answers);
    done.get(isAnswerFirst ? 1 : 0).get().then().statusCode(204);
    var answer = done.get(isAnswerFirst ? 0 : 1).get();
    if (isAnswerFirst) {
      answer.then().statusCode(200);
    } else {
      assertRefused(answer, 401, "not-signed-in");
    }
    assertThat(stateOf(opened))
        .isEqualTo(
            kind.equals("withdraw") ? "CLOSED WITHDRAWN" : "CLOSED CLOSED_BY_STAFF NOT_NEEDED");
    assertThat(
            count("transfers.request_answer WHERE request_id = '%s'".formatted(opened.request())))
        .isEqualTo(isAnswerFirst ? "1" : "0");
    // Nothing calls Staff to an answer that nobody needs any more.
    emails.sendDue();
    assertBothHearOfTheEnd();
    opened.reopen().then().body("state", equalTo("STOPPED"));
  }

  /** While somebody asks for a code or enters one. Whoever is later finds the end. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void openingAtTheSameMomentLeavesNothingOpen(boolean isOpeningFirst) throws Exception {
    clock.forward(Duration.ofMinutes(2));
    var colleague =
        new Opened(CLINIC, opened.request(), opened.token(), opened.link(), new HashMap<>());
    colleague.post("/code", Map.of("token", opened.token(), "codesSent", 1)).then().statusCode(200);
    emails.sendDue();
    var body = new HashMap<String, Object>();
    body.put("token", opened.token());
    body.put("code", SentEmails.codeIn(SentEmails.all().getFirst()));
    body.put("remember", true);
    knows(colleague);
    Callable<Response> opens = () -> colleague.post("/enter", body);
    Callable<Response> ends = this::withdraw;
    var done =
        isOpeningFirst
            ? helper.whileLocked(HOLD, opens, ends)
            : helper.whileLocked(HOLD, ends, opens);
    done.get(isOpeningFirst ? 1 : 0).get().then().statusCode(204);
    var answer = done.get(isOpeningFirst ? 0 : 1).get();
    // Entering a code takes two transactions, and the end can come between them.
    assertThat(answer.statusCode()).isIn(isOpeningFirst ? List.of(200, 409) : List.of(409));
    answer.getCookies().forEach((name, value) -> colleague.cookies().put(name, remember(value)));
    assertRefused(colleague.post("/request", null), 401, "not-signed-in");
    colleague.reopen().then().body("state", equalTo("STOPPED")).body("visit", nullValue());
    assertThat(count("core.link_visit WHERE grant_id = '%s'".formatted(opened.link())))
        .isEqualTo("0");
  }

  // TWICE

  @ParameterizedTest
  @CsvSource({"withdraw, withdraw", "close, close", "withdraw, close", "close, withdraw"})
  void twoAtOnceEndItOnce(String first, String second) throws Exception {
    var answers =
        helper.whileLocked(
            HOLD,
            () -> end(opened, first, "OPENED", "NOT_NEEDED"),
            () -> end(opened, second, "OPENED", "NOT_NEEDED"));
    answers.get(0).get().then().statusCode(204);
    if (first.equals(second)) {
      answers.get(1).get().then().statusCode(204);
    } else {
      assertRefused(answers.get(1).get(), 409, "request-ended");
    }
    // Later, because the answer was lost.
    end(opened, first, "OPENED", "NOT_NEEDED").then().statusCode(204);
    assertThat(history(opened)).hasSize(2);
    assertThat(outside()).hasSize(1);
    assertThat(notices()).hasSize(1);
    emails.sendDue();
    assertBothHearOfTheEnd();
  }

  // As a whole or not at all

  /** A fault or a crash at any step leaves everything as it was, and the next press ends it. */
  @ParameterizedTest
  @CsvSource({
    "UPDATE, transfers.request",
    "UPDATE, core.access_code",
    "DELETE, core.link_visit",
    "DELETE, core.remembered_browser",
    "UPDATE, core.access_grant",
    "INSERT, core.history",
    "INSERT, core.email",
    // The one to the Patient, after the one to the Old Practice.
    "INSERT, core.email WHEN (NEW.template LIKE 'PERSON%')",
    "UPDATE, core.outside_counter",
    "INSERT, core.outside_entry"
  })
  void aFaultAtAnyStepKeepsEverythingAsItWas(String change, String table) {
    clock.forward(Duration.ofMinutes(2));
    opened.post("/code", Map.of("token", opened.token(), "codesSent", 1)).then().statusCode(200);
    var before = everything();
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE %s ON %s
          FOR EACH ROW %s EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(
                change, table.split(" ", 2)[0], table.contains(" ") ? table.split(" ", 2)[1] : ""));
    assertThat(withdraw().statusCode()).isGreaterThanOrEqualTo(500);
    helper.asAdministrator("DROP FUNCTION transfers.invented_failure CASCADE");
    assertThat(everything()).isEqualTo(before);
    opened.post("/request", null).then().statusCode(200);

    withdraw().then().statusCode(204);
    assertThat(outside()).containsExactly("1 REQUEST_WITHDRAWN " + opened.request());
    assertThat(notices()).containsExactly("WAITING " + opened.request());
  }

  // ADDRESS_GONE

  /** Before the end, so there is no email at all, and the question already says to phone. */
  @ParameterizedTest
  @ValueSource(strings = {"REPLACED", "RETURNED", "NO_MAILBOX", "COMPLAINT"})
  void withoutTheAddressStaffAreToldToPhone(String what) {
    gone(what);
    helper.asAdministrator("TRUNCATE core.outside_entry");
    assertThat(page(opened).getString("stop.telling")).isEqualTo("PHONE");
    // The page was older, and said that an email goes. Nobody would phone.
    var before = everything();
    assertRefused(withdraw("EMAIL"), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
    withdraw("PHONE").then().statusCode(204);
    // The answer was lost, and the same press comes again.
    withdraw("PHONE").then().statusCode(204);
    assertThat(outside()).hasSize(1);
    assertThat(notices()).isEmpty();
    assertThat(page(opened).getString("told")).isEqualTo("NOT_TOLD");
    emails.sendDue();
    assertOnlyThePatientHearsOfTheEnd();
    assertThat(history(opened)).doesNotContain(NOT_DELIVERED);
  }

  /** Between the end and the moment when the email leaves. */
  @ParameterizedTest
  @ValueSource(strings = {"REPLACED", "RETURNED", "NO_MAILBOX", "COMPLAINT"})
  void anAddressThatGoesMeanwhileGetsNothing(String what) {
    withdraw().then().statusCode(204);
    assertThat(page(opened).getString("told")).isEqualTo("WAITING");
    gone(what);
    emails.sendDue();
    assertOnlyThePatientHearsOfTheEnd();
    assertThat(notices()).isEmpty();
    assertThat(history(opened)).last().isEqualTo(NOT_DELIVERED);
    assertThat(page(opened).getString("told")).isEqualTo("NOT_TOLD");
  }

  private void gone(String what) {
    if (what.equals("REPLACED")) {
      hasAnotherAddress();
    } else {
      report(opened, "REQUEST", EmailReports.Kind.valueOf(what));
    }
  }

  /** Two entries can have the same mailbox, and what came back from it counts for both. */
  @Test
  void whatCameBackFromTheSameMailboxCountsToo() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.directory_address SET address = '%s', problem = 'RETURNED'
        WHERE entry_id = '%s'\
        """
            .formatted(address, ROOMS.entry()));
    assertThat(page(opened).getString("stop.telling")).isEqualTo("PHONE");
    withdraw("PHONE").then().statusCode(204);
    assertThat(notices()).isEmpty();
  }

  /** The address is still the right one while somebody checks whether the entry is there twice. */
  @Test
  void duringAHoldTheOldPracticeIsTold() {
    helper.asAdministrator(TwoPractices.MARKED);
    assertThat(page(opened).getString("stop.telling")).isEqualTo("EMAIL");
    withdraw().then().statusCode(204);
    emails.sendDue();
    assertBothHearOfTheEnd();
  }

  // What becomes of the notice

  /** It never stops the address, and the report is done with. Staff see it once. */
  @Test
  void aNoticeThatComesBackStopsNoAddress() {
    withdraw().then().statusCode(204);
    emails.sendDue();
    report(opened, "REQUEST_ENDED", EmailReports.Kind.DELAYED);
    assertThat(page(opened).getString("told")).isEqualTo("EMAILED");
    report(opened, "REQUEST_ENDED", EmailReports.Kind.RETURNED);
    report(opened, "REQUEST_ENDED", EmailReports.Kind.NO_MAILBOX);
    report(opened, "REQUEST_ENDED", EmailReports.Kind.COMPLAINT);
    assertThat(history(opened)).hasSize(3).last().isEqualTo(NOT_DELIVERED);
    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("0");
    assertThat(outside()).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"RETURNED", "NO_MAILBOX", "NOT_TRIED"})
  void whenItComesBackThePageSaysToPhone(String kind) {
    withdraw().then().statusCode(204);
    emails.sendDue();
    clock.forward(Duration.ofSeconds(1));
    report(opened, "REQUEST_ENDED", EmailReports.Kind.valueOf(kind));
    assertThat(page(opened).getString("told")).isEqualTo("NOT_TOLD");
    assertThat(page(opened).getString("history[0].event")).isEqualTo("ENDED_EMAIL_NOT_DELIVERED");
  }

  private void reopen() {
    clock.forward(Duration.ofSeconds(1));
    postIn(
            session,
            path(opened, "reopen"),
            Map.of("pressedBy", staff.email(), "since", helper.sinceOf(opened.request())))
        .then()
        .statusCode(204);
  }

  /**
   * It was opened again and isn't sent yet, and the email about the first end never arrived. So
   * with the next end somebody is asked to phone, and then nobody any more.
   */
  @ParameterizedTest
  @ValueSource(strings = {"RETURNED", "NO_MAILBOX", "NOT_TRIED", "FAILED"})
  void anEndThatNobodyHeardOfIsToldByPhoneWithTheNextOne(String kind) {
    end(opened, "close", "OPENED", "NOT_REACHED").then().statusCode(204);
    if (kind.equals("FAILED")) {
      // Its time was over before it could leave.
      clock.forward(Duration.ofDays(8));
      emails.sendDue();
      session = practices.sessionOf(staff);
    } else {
      emails.sendDue();
      clock.forward(Duration.ofSeconds(1));
      report(opened, "REQUEST_ENDED", EmailReports.Kind.valueOf(kind));
    }
    assertThat(page(opened).getString("told")).isEqualTo("NOT_TOLD");
    reopen();
    assertThat(page(opened).getString("stop.telling")).isEqualTo("PHONE_NOT_TOLD");
    assertRefused(
        end(opened, "close", "READY_TO_SEND", "NOT_REACHED", "NOBODY"), 409, "request-changed");
    end(opened, "close", "READY_TO_SEND", "NOT_REACHED", "PHONE_NOT_TOLD").then().statusCode(204);
    assertThat(page(opened).getString("told")).isEqualTo("NOT_TOLD");
    reopen();
    assertThat(page(opened).getString("stop.telling")).isEqualTo("NOBODY");
    var before = notices();
    end(opened, "withdraw", "READY_TO_SEND", null, "NOBODY").then().statusCode(204);
    emails.sendDue();
    assertThat(notices()).isEqualTo(before);
  }

  /**
   * It had left, so its row stays after the next sending, and what the mailbox says is recorded.
   */
  @Test
  void aNoticeThatComesBackAfterTheNextSendingIsStillRecorded() {
    end(opened, "close", "OPENED", "NOT_REACHED").then().statusCode(204);
    emails.sendDue();
    reopen();
    postIn(
            session,
            path(opened, "send"),
            Map.of(
                "pressedBy",
                staff.email(),
                "address",
                address,
                "urgent",
                false,
                "version",
                page(opened).getInt("sending.version")))
        .then()
        .statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    emails.sendDue();
    assertThat(stateOf(opened)).isEqualTo("SENT");
    assertThat(notices()).containsExactly("SENT " + opened.request());
    clock.forward(Duration.ofSeconds(1));
    report(opened, "REQUEST_ENDED", EmailReports.Kind.RETURNED);
    assertThat(history(opened)).last().isEqualTo(NOT_DELIVERED);
    // The new link has its own end, which nobody has told yet.
    assertThat(page(opened).getString("stop.telling")).isEqualTo("EMAIL");
  }

  /** The email with the Request came back only after the end. Nobody sends there any more. */
  @Test
  void aLateReportAboutTheRequestStillStopsTheAddress() {
    withdraw().then().statusCode(204);
    var mark =
        "SELECT mark FROM transfers.directory_address WHERE entry_id = '%s'"
            .formatted(CLINIC.entry());
    var confirmed = one(mark);
    report(opened, "REQUEST", EmailReports.Kind.RETURNED);
    // Of the confirmation that a restored database has. It is still the same one, only stopped.
    assertThat(one("SELECT mark FROM core.outside_entry WHERE kind = 'ADDRESS_STOPPED'"))
        .isEqualTo(confirmed)
        .isEqualTo(one(mark));
    // Spam says more, and a restored database must know that too.
    report(opened, "REQUEST", EmailReports.Kind.COMPLAINT);
    assertThat(
            one(
                "SELECT problem FROM transfers.directory_address WHERE entry_id = '%s'"
                    .formatted(CLINIC.entry())))
        .isEqualTo("COMPLAINT");
    assertThat(outside())
        .containsExactly(
            "1 REQUEST_WITHDRAWN " + opened.request(),
            "2 ADDRESS_STOPPED " + CLINIC.entry(),
            "3 ADDRESS_STOPPED " + CLINIC.entry());
  }

  /** The provider refuses it, or doesn't answer for hours. Then only a call can tell them. */
  @Test
  void aNoticeThatNeverLeavesIsShown() {
    withdraw().then().statusCode(204);
    var down =
        workerWith(_ -> {
          throw new com.filesacross.core.TemporarilyUnavailableException("invented");
        });
    down.sendDue();
    assertThat(page(opened).getString("told")).isEqualTo("WAITING");
    // Each time it ends after the first one that fails, and there are two.
    for (var hour = 0; hour < 24; hour++) {
      clock.forward(Duration.ofHours(1));
      down.sendDue();
    }
    session = practices.sessionOf(staff);
    assertNeitherIsEmailedAnyMore("WITHDRAWN");
    assertThat(page(opened).getString("told")).isEqualTo("NOT_TOLD");
  }

  /** Each of them is phoned. The two emails are given up in no order. */
  private void assertNeitherIsEmailedAnyMore(String news) {
    var entries = history(opened);
    assertThat(entries).hasSize(4);
    assertThat(entries.subList(2, 4))
        .containsExactlyInAnyOrder(
            NOT_DELIVERED,
            "PERSON_NOT_EMAILED JOB {\"CHOICE\": \"%s\", \"REASON\": \"NOT_DELIVERED\", \"SIGNER\": \"PATIENT\"}"
                .formatted(news));
    assertThat(
            helper.asAdministrator(
                "SELECT about FROM transfers.patient_call WHERE request_id = '%s'"
                    .formatted(opened.request())))
        .containsExactly(news);
  }

  /** As long as the practice is suspended, nothing of it leaves. After seven days it is no news. */
  @ParameterizedTest
  @CsvSource({"6, true", "7, false"})
  void aSuspensionMakesTheNoticeWaitForSevenDaysAtMost(int days, boolean leaves) {
    withdraw().then().statusCode(204);
    practices.suspend(practice);
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    clock.forward(Duration.ofDays(days));
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    if (leaves) {
      assertBothHearOfTheEnd();
    } else {
      assertThat(SentEmails.all()).isEmpty();
      assertNeitherIsEmailedAnyMore("WITHDRAWN");
    }
  }

  /** While it is suspended, nobody withdraws anything, and the old link says nothing of the end. */
  @Test
  void aSuspendedPracticeWithdrawsNothing() {
    practices.suspend(practice);
    var before = everything();
    assertThat(withdraw().statusCode()).isIn(401, 403);
    assertThat(everything()).isEqualTo(before);
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    session = practices.sessionOf(staff);
    withdraw().then().statusCode(204);
    practices.suspend(practice);
    opened.reopen().then().body("state", equalTo("ON_HOLD")).body("practice", nullValue());
  }

  /** What the practice typed since, and nobody checked, isn't in it. */
  @Test
  void theNoticeSaysWhatWasCheckedLast() {
    helper.asAdministrator("UPDATE core.practice SET name = 'Another Name', phone = '0255509999'");
    withdraw().then().statusCode(204);
    emails.sendDue();
    assertBothHearOfTheEnd();
  }

  /** Whoever opened it has it, also when the answer of the provider was lost every time. */
  @Test
  void whoeverOpenedItIsToldWhateverTheOutboxSays() {
    clock.forward(Duration.ofMinutes(2));
    var colleague =
        new Opened(CLINIC, opened.request(), opened.token(), opened.link(), new HashMap<>());
    colleague.post("/code", Map.of("token", opened.token(), "codesSent", 1)).then().statusCode(200);
    emails.sendDue();
    knows(colleague);
    var code = SentEmails.codeIn(SentEmails.all().getFirst());
    colleague
        .post("/enter", Map.of("token", opened.token(), "code", code, "remember", false))
        .then()
        .statusCode(200);
    SentEmails.clear();
    helper.asAdministrator(
        """
        UPDATE core.email SET state = 'FAILED', tries = 6, message_id = NULL, report = NULL
        WHERE template = 'REQUEST' AND about_id = '%s'\
        """
            .formatted(opened.request()));
    assertThat(page(opened).getString("stop.telling")).isEqualTo("EMAIL");
    withdraw().then().statusCode(204);
    emails.sendDue();
    assertBothHearOfTheEnd();
    assertThat(page(opened).getString("told")).isEqualTo("EMAILED");
  }

  /** The email with the Request never left, and a reminder with the same link did. */
  @ParameterizedTest
  @CsvSource({"SENT, EMAIL", "FAILED, NOBODY"})
  void whoeverGotOnlyAReminderIsTold(String state, String telling) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request r SET status = 'SENT', sent_to = s.address, sent_mark = s.mark
          FROM transfers.request_sending s WHERE s.request_id = r.id AND s.grant_id = '%1$s';
        SET LOCAL session_replication_role = DEFAULT;
        UPDATE core.email SET state = 'FAILED', tries = 1, refused_tries = 1, message_id = NULL,
          report = NULL WHERE template = 'REQUEST';
        INSERT INTO transfers.request_reminder (id, request_id, grant_id, number, was_opened, made_at, made_on,
          practice_id)
        SELECT gen_random_uuid(), request_id, grant_id, 1, false, sent_at, sent_at::date, practice_id
        FROM transfers.request_sending WHERE grant_id = '%s';
        INSERT INTO core.email (id, template, about_id, grant_id, state, message_id, tries,
          refused_tries, valid_until, due_at, practice_id)
        SELECT gen_random_uuid(), 'REQUEST_REMINDER', id, grant_id, '%s', %s, 1, %s, made_at, made_at,
          practice_id FROM transfers.request_reminder WHERE grant_id = '%1$s'\
        """
            .formatted(
                opened.link(),
                state,
                state.equals("SENT") ? "'invented-reminder'" : "NULL",
                state.equals("SENT") ? 0 : 1));
    assertThat(page(opened).getString("stop.telling")).isEqualTo(telling);
    end(opened, "withdraw", "SENT", null, telling).then().statusCode(204);
    SentEmails.clear();
    emails.sendDue();
    if (state.equals("SENT")) {
      assertBothHearOfTheEnd();
    } else {
      assertOnlyThePatientHearsOfTheEnd();
    }
  }

  /** What the page says about it is read from emails, which stay as long as the Request. */
  @Test
  void yearsLaterThePageStillSaysWhoWasTold() {
    withdraw().then().statusCode(204);
    emails.sendDue();
    assertThat(page(other).getString("stop.telling")).isEqualTo("EMAIL");
    outsideWork.runDue();
    // One whose link still waits for somebody would end with the time of that link.
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = 'BEING_CHECKED' WHERE id = '%s'\
        """
            .formatted(other.request()));
    for (var year = 0; year < 7; year++) {
      clock.forward(Duration.ofDays(365));
      helper.asAdministrator("UPDATE core.job SET due_at = '%s'".formatted(clock.instant()));
      cleanUp.runDue();
    }
    session = practices.sessionOf(staff);
    assertThat(page(opened).getString("told")).isEqualTo("EMAILED");
    assertThat(page(other).getString("stop.telling")).isEqualTo("EMAIL");
  }

  // The same after its Record arrived another way

  private Response arrive() {
    var page = page(opened);
    return postIn(
        session,
        path(opened, "arrived"),
        Map.of(
            "pressedBy",
            staff.email(),
            "route",
            "PAPER",
            "status",
            page.getString("status"),
            "since",
            page.getString("since"),
            "telling",
            page.getString("arriving.telling")));
  }

  private List<String> newsOfArrival() {
    return helper.asAdministrator(
        "SELECT state FROM core.email WHERE template = 'REQUEST_ARRIVED' ORDER BY id");
  }

  @ParameterizedTest
  @ValueSource(strings = {"RETURNED", "NO_MAILBOX", "NOT_TRIED"})
  void whenTheNewsOfTheArrivalComesBackSomebodyMustPhone(String kind) {
    arrive().then().statusCode(204);
    emails.sendDue();
    assertThat(page(opened).getString("told")).isEqualTo("EMAILED");
    clock.forward(Duration.ofSeconds(1));
    report(opened, "REQUEST_ARRIVED", EmailReports.Kind.valueOf(kind));
    // A second report of it says nothing new.
    report(opened, "REQUEST_ARRIVED", EmailReports.Kind.NO_MAILBOX);
    assertThat(page(opened).getString("told")).isEqualTo("NOT_TOLD");
    // The arrival, and that the Patient is emailed.
    assertThat(history(opened)).hasSize(3).last().isEqualTo(NOT_DELIVERED);
    assertThat(page(opened).getString("otherArrival.route")).isEqualTo("PAPER");
    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("0");
  }

  /** Somebody asked for more since, and that Request ended. What failed isn't about that end. */
  @Test
  void aLateFailureOfTheNewsIsNoneOfALaterEnd() {
    arrive().then().statusCode(204);
    emails.sendDue();
    clock.forward(Duration.ofMinutes(1));
    var page = page(opened);
    postIn(
            session,
            path(opened, "more-files"),
            Map.of(
                "pressedBy",
                staff.email(),
                "press",
                UUID.randomUUID(),
                "status",
                "COMPLETE",
                "since",
                page.getString("since"),
                "address",
                page.getString("moreFiles.address"),
                "message",
                "An invented page"))
        .then()
        .statusCode(204);
    requests.openNewest(opened);
    end(opened, "close", "OPENED", "NOT_NEEDED").then().statusCode(204);
    emails.sendDue();
    clock.forward(Duration.ofSeconds(1));
    report(opened, "REQUEST_ARRIVED", EmailReports.Kind.RETURNED);
    assertThat(history(opened)).doesNotContain(NOT_DELIVERED);
    assertThat(page(opened).getString("told")).isEqualTo("EMAILED");
    reopen();
    assertThat(page(opened).getString("arriving.telling")).isEqualTo("NOBODY");
  }

  @ParameterizedTest
  @ValueSource(strings = {"REPLACED", "RETURNED", "NO_MAILBOX", "COMPLAINT"})
  void theNewsOfTheArrivalGoesToNoAddressThatIsGone(String what) {
    arrive().then().statusCode(204);
    gone(what);
    emails.sendDue();
    assertOnlyThePatientHearsOfTheEnd();
    assertThat(newsOfArrival()).isEmpty();
    assertThat(history(opened)).last().isEqualTo(NOT_DELIVERED);
    assertThat(page(opened).getString("told")).isEqualTo("NOT_TOLD");
  }

  @ParameterizedTest
  @CsvSource({"6, true", "7, false"})
  void aSuspensionMakesTheNewsOfTheArrivalWaitForSevenDaysAtMost(int days, boolean leaves) {
    arrive().then().statusCode(204);
    practices.suspend(practice);
    emails.sendDue();
    clock.forward(Duration.ofDays(days));
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    if (leaves) {
      assertThat(people.others())
          .singleElement()
          .satisfies(email -> assertThat(email.to()).isEqualTo(address));
      assertThat(people.left()).hasSize(1);
    } else {
      assertThat(SentEmails.all()).isEmpty();
      assertNeitherIsEmailedAnyMore("ARRIVED");
    }
  }

  // LOG_DOWN

  /** The store outside the database is away. The end counts at once, and its entry follows. */
  @Test
  void aWithdrawalCountsWhileTheStoreIsDown() {
    var isDown = new AtomicBoolean(true);
    var work =
        new OutsideWork(
            transactions,
            entry -> {
              if (isDown.get()) {
                throw new com.filesacross.core.TemporarilyUnavailableException("invented");
              }
              store.add(entry);
            },
            clock);
    withdraw().then().statusCode(204);
    work.runDue();
    assertThat(stateOf(opened)).isEqualTo("CLOSED WITHDRAWN");
    opened.reopen().then().body("state", equalTo("STOPPED"));
    emails.sendDue();
    assertBothHearOfTheEnd();
    assertThat(page(opened).getString("told")).isEqualTo("EMAILED");
    assertThat(outside()).containsExactly("1 REQUEST_WITHDRAWN " + opened.request());
    assertThat(OutsideFiles.all()).isEmpty();

    isDown.set(false);
    clock.forward(Duration.ofMinutes(1));
    work.runDue();
    assertThat(outside()).isEmpty();
    assertThat(OutsideFiles.all())
        .singleElement()
        .asString()
        .contains(" REQUEST_WITHDRAWN %s %s - ".formatted(practice.id(), opened.request()));
  }

  /** The counter of the log is the last lock, so nobody else waits for what this one waits for. */
  @Test
  void anotherPracticeGoesOnWhileOneWaits() throws Exception {
    var theirs = practices.person(both.other(), "STAFF");
    var theirSession = practices.sessionOf(theirs);
    helper
        .whileOneWaits(
            "SELECT 1 FROM transfers.patient_check FOR UPDATE",
            () -> end(opened, "close", "OPENED", "NOT_BELIEVED"),
            () -> {
              postIn(
                      theirSession,
                      "/api/staff/practices/%s/requests/%s/withdraw"
                          .formatted(both.other().id(), both.other().request()),
                      Map.of(
                          "status",
                          "WAITING_FOR_SIGNATURE",
                          "since",
                          helper.sinceOf(both.other().request()),
                          "telling",
                          "NOBODY",
                          "pressedBy",
                          theirs.email()))
                  .then()
                  .statusCode(204);
              assertThat(outside())
                  .containsExactly("1 REQUEST_WITHDRAWN " + both.other().request());
            })
        .then()
        .statusCode(204);
    assertThat(outside())
        .containsExactly(
            "1 REQUEST_WITHDRAWN " + both.other().request(),
            "2 REQUEST_CLOSED " + opened.request(),
            "3 PERSON_NOT_BELIEVED " + practice.signingPack());
  }

  // Files that arrived and weren't released

  /**
   * An older page doesn't know of them. The end counts all the same, and the page says it after.
   */
  @ParameterizedTest
  @CsvSource({
    "withdraw, OPENED, BEING_CHECKED, true",
    "withdraw, BEING_CHECKED, BEING_CHECKED, true",
    "close, BEING_CHECKED, BEING_CHECKED, true",
    "withdraw, OPENED, OPENED, false",
    "close, OPENED, OPENED, false"
  })
  void thePageSaysWhenFilesHadArrived(String kind, String shown, String now, boolean areDeleted) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = '%s' WHERE id = '%s'\
        """
            .formatted(now, opened.request()));
    assertThat(page(opened).getBoolean("filesDeleted")).isFalse();
    end(opened, kind, shown, "NOT_NEEDED").then().statusCode(204);
    assertThat(page(opened).getBoolean("filesDeleted")).isEqualTo(areDeleted);
    // What happens later doesn't change what happened then.
    emails.sendDue();
    clock.forward(Duration.ofSeconds(1));
    report(opened, "REQUEST_ENDED", EmailReports.Kind.RETURNED);
    assertThat(page(opened).getBoolean("filesDeleted")).isEqualTo(areDeleted);
  }

  // The others of the same signature

  /** Only those that were sent. What waits or has ended has no link that goes on. */
  @ParameterizedTest
  @CsvSource({
    "WAITING_FOR_SIGNATURE, false",
    "NEW_FROM_WEBSITE, false",
    "READY_TO_SEND, false",
    "RECEIVED, false",
    "COMPLETE, false",
    "SENT, true"
  })
  void onlyWhatWasSentIsListed(String status, boolean isListed) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = '%s' WHERE id = '%s'\
        """
            .formatted(status, other.request()));
    List<String> expected = isListed ? List.of(other.request()) : List.of();
    assertThat(page(opened).getList("sentOthers.id", String.class)).isEqualTo(expected);
    withdraw().then().statusCode(204);
    assertThat(page(opened).getList("sentOthers.id", String.class)).isEqualTo(expected);
  }

  /**
   * D-16, open: the check of the Patient ends for all, and what was sent goes on. The page lists
   * those, because records can still arrive with their links.
   */
  @Test
  void whoIsNotBelievedStillHasTheOtherRequest() {
    var before = page(opened);
    assertThat(before.getList("sentOthers.id")).containsExactly(other.request());
    assertThat(before.getString("sentOthers[0].oldPractice")).isEqualTo("Harbour Rooms");
    assertThat(before.getString("sentOthers[0].reference")).isEqualTo("QQQ-QQQ");
    assertThat(before.getString("sentOthers[0].status")).isEqualTo("OPENED");

    end(opened, "close", "OPENED", "NOT_BELIEVED").then().statusCode(204);

    other.post("/request", null).then().statusCode(200);
    assertThat(page(opened).getList("sentOthers.id")).containsExactly(other.request());
    assertThat(outside())
        .containsExactly(
            "1 REQUEST_CLOSED " + opened.request(),
            "2 PERSON_NOT_BELIEVED " + practice.signingPack());
    end(other, "close", "OPENED", "NOT_BELIEVED").then().statusCode(204);
    assertThat(page(opened).getList("sentOthers")).isEmpty();
    emails.sendDue();
    assertThat(SentEmails.all())
        .extracting(Email::to)
        .containsExactlyInAnyOrder(
            address,
            addressOf(ROOMS),
            // The Patient has a problem with each of the two.
            OpenedRequests.EMAIL,
            OpenedRequests.EMAIL);
  }
}
