package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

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
import com.filesacross.transfers.requests.ChangeWork;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Sending a Request again after its address changed or was confirmed again (Story 3.10, FR-9), with
 * three practices that each have an open Request at the same Old Practice.
 */
@ServerTest
class SendAgainTest {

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
  private static final UUID ENTRY = CLINIC.entry();
  private static final String NEW = remember("new.desk@middle.example");
  private static final String LISTING = "https://listing.example/middle";
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";
  private static final String EARLIER = " JOB {\"CHOICE\": \"EARLIER\"}";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Sendings sendings;
  @Inject ChangeWork work;
  @Inject ReferenceWork references;
  @Inject Outbox outbox;
  @Inject EmailSender recording;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;

  /** What one practice has at the Old Practice, and somebody of it. */
  private record Side(Practice practice, Person staff, Opened opened) {

    private String request() {
      return opened.request();
    }

    private String path(String what) {
      return "/api/staff/practices/%s/%s".formatted(practice.id(), what);
    }
  }

  private final List<EmailReports.Report> reports = new ArrayList<>();
  private Side one;

  /** Of the same signature, to the other Old Practice. */
  private Side rooms;

  private Side two;
  private Side three;
  private Person colleague;
  private String address;

  @BeforeEach
  void threePracticesWithAnOpenRequestEach() {
    // Later, because some of these press the real button that suspends.
    helper.startEmptyLater();
    var both = practices.add();
    var third = practices.add(remember("Invented Practice Three"), remember("98999999903"));
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM transfers.address_change");
    helper.asAdministrator("DELETE FROM transfers.directory_call WHERE state = 'WAITING'");
    helper.asAdministrator("TRUNCATE transfers.past_hold");
    helper.asAdministrator("DELETE FROM core.email");
    var sent = requests.open(both.one(), How.DRAWN, List.of(CLINIC, ROOMS));
    var staff = practices.person(both.one(), "STAFF");
    colleague = practices.person(both.one(), "PRACTICE_ADMIN");
    one = new Side(both.one(), staff, sent.get(0));
    rooms = new Side(both.one(), staff, sent.get(1));
    two = opened(both.other(), "4TX-7KQ");
    three = opened(third, "4TX-QQQ");
    address = addressNow();
    reports.clear();
    forgetWhatWas();
  }

  private Side opened(Practice practice, String reference) {
    var asked = new Asked(ENTRY, CLINIC.name(), CLINIC.suburb(), CLINIC.phone(), reference);
    var opened = requests.open(practice, How.DRAWN, List.of(asked)).getFirst();
    return new Side(practice, practices.person(practice, "STAFF"), opened);
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private void forgetWhatWas() {
    SentEmails.clear();
    helper.asAdministrator("TRUNCATE core.history, core.outside_entry");
    helper.asAdministrator("UPDATE core.outside_counter SET last_number = 0");
  }

  private String ask(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String count(String rows) {
    return ask("SELECT count(*) FROM " + rows);
  }

  private String ofEntry(String column, UUID entry) {
    return ask(
        "SELECT coalesce(%s::text, '-') FROM transfers.directory_address WHERE entry_id = '%s'"
            .formatted(column, entry));
  }

  private String addressNow() {
    return ofEntry("address", ENTRY);
  }

  private String markNow() {
    return ofEntry("mark", ENTRY);
  }

  private String problemNow() {
    return ofEntry("problem", ENTRY);
  }

  private String ofRequest(String column, Side side) {
    return ask(
        "SELECT coalesce(%s::text, '-') FROM transfers.request WHERE id = '%s'"
            .formatted(column, side.request()));
  }

  private String statusOf(Side side) {
    return ofRequest("status", side);
  }

  private static void assertRefused(Response answer, int status, String code) {
    assertThat(answer.statusCode() + " " + answer.jsonPath().getString("code"))
        .isEqualTo(status + " " + code);
  }

  private Response post(Side side, String what, Object body) {
    return postIn(practices.sessionOf(side.staff()), side.path(what), body);
  }

  private Response get(Side side, String what) {
    return getIn(practices.sessionOf(side.staff()), side.path(what));
  }

  private JsonPath page(Side side) {
    var answer =
        post(
            side,
            "requests/%s/open".formatted(side.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", side.staff().email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** What the list says about this Request. */
  private String inList(Side side) {
    return list(side)
        .getString("requests.find { it.id == '%s' }.addressNews".formatted(side.request()));
  }

  /** Whether the list says of this Request that only sending it again is left. */
  private boolean isOffered(Side side) {
    return list(side)
        .getBoolean("requests.find { it.id == '%s' }.toSendAgain".formatted(side.request()));
  }

  private JsonPath list(Side side) {
    var answer = post(side, "requests/list", Map.of("list", "OPEN"));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private void assertNews(String news, Side... sides) {
    for (var side : sides) {
      assertThat(page(side).getString("sent.addressNews")).isEqualTo(news);
      assertThat(inList(side)).isEqualTo(news);
    }
  }

  private Response send(Side side, String what, String to, int version) {
    return post(
        side,
        "requests/%s/%s".formatted(side.request(), what),
        Map.of(
            "pressedBy", side.staff().email(), "address", to, "urgent", false, "version", version));
  }

  private int version(Side side) {
    return Integer.parseInt(ofRequest("sending_version", side));
  }

  private Response sendAgain(Side side, String to) {
    return send(side, "send-again", to, version(side));
  }

  private Response undo(Side side) {
    return post(
        side,
        "requests/%s/undo".formatted(side.request()),
        Map.of("pressedBy", side.staff().email(), "version", version(side)));
  }

  private void afterTheSeconds() {
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
  }

  /** The whole way, with the new link open in a browser of its own. */
  private Side sentAgain(Side side, String to) {
    sendAgain(side, to).then().statusCode(204);
    afterTheSeconds();
    assertThat(statusOf(side)).isEqualTo("SENT");
    SentEmails.clear();
    people.sendOthers();
    var email = SentEmails.all().getLast();
    assertThat(email.to()).isEqualTo(to);
    var link =
        ask(
            """
            SELECT id FROM core.access_grant
            WHERE purpose = 'UPLOAD' AND subject_id = '%s' AND ended_at IS NULL\
            """
                .formatted(side.request()));
    var opened =
        new Opened(
            side.opened().asked(),
            side.request(),
            remember(SentEmails.tokenIn(email)),
            link,
            new LinkedHashMap<>());
    requests.enter(opened);
    return new Side(side.practice(), side.staff(), opened);
  }

  private static String stateOf(Side side) {
    var answer = side.opened().reopen();
    answer.then().statusCode(200);
    return answer.jsonPath().getString("state");
  }

  /** The link, the visit, the remembered browser and every code, without a word of the Patient. */
  private static void assertDead(Side... sides) {
    for (var side : sides) {
      var link = side.opened();
      var answer = link.reopen();
      answer.then().statusCode(200).body("state", equalTo("ENDED")).body("visit", nullValue());
      assertThat(answer.asString()).doesNotContain("Invented>", "Zo", link.asked().reference());
      assertRefused(link.call("GET", "", null), 401, "not-signed-in");
      assertRefused(link.post("/request", null), 401, "not-signed-in");
      assertRefused(link.post("/resume", Map.of("reopen", true)), 403, "link-refused");
      assertRefused(
          link.post("/code", Map.of("token", link.token(), "codesSent", 1)), 409, "link-changed");
    }
  }

  /** Typed on the public page. The answer says nothing, so only an email shows whether it works. */
  private int codesByReference(Side side) {
    Sites.on(Sites.VISITOR_HOST)
        .header("Origin", Sites.VISITOR_ORIGIN)
        .header("X-Forwarded-For", helper.otherAddress())
        .contentType("application/json")
        .body(Map.of("reference", side.opened().asked().reference(), "press", UUID.randomUUID()))
        .post("/api/visitor/references/ask")
        .then()
        .statusCode(200);
    SentEmails.clear();
    references.runDue();
    emails.sendDue();
    return SentEmails.all().size();
  }

  private Map<String, Object> form(Person who, String email) {
    return new HashMap<>(
        Map.of(
            "form",
            UUID.randomUUID(),
            "typedBy",
            who.email(),
            "details",
            Map.of("called", true, "listing", LISTING, "email", email)));
  }

  private Response call(Side side, UUID entry, String email) {
    return post(side, "directory/entries/%s/calls".formatted(entry), form(side.staff(), email));
  }

  private void confirmedAgain(Side side) {
    call(side, ENTRY, address)
        .then()
        .statusCode(200)
        .body("address", equalTo("CONFIRMED"))
        .body("call.state", equalTo("CONFIRMED"));
  }

  private Response decide(Side of, Person who, String call, boolean isListed) {
    return postIn(
        practices.sessionOf(who),
        of.path("directory/calls/%s/decide".formatted(call)),
        Map.of("listed", isListed, "pressedBy", who.email()));
  }

  private Response superAdminDecides(String session, Side of, String call) {
    return postIn(
        session,
        "/api/staff/directory/calls/%s/%s/decide".formatted(of.practice().id(), call),
        Map.of("listed", true, "pressedBy", SignInHelper.EMAIL));
  }

  /** Every call of this practice needs a second person, because its people added the number. */
  private void addedBy(Person person) {
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_addition (entry_id, form_id, added_by, added_at, practice_id)
        SELECT '%s', gen_random_uuid(), id, now(), practice_id FROM core.person WHERE id = '%s'\
        """
            .formatted(ENTRY, person.id()));
  }

  private EmailWorker worker() {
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
    return new EmailWorker(
        transactions, outbox, recording, given, from, links, modules, gate, clock);
  }

  /** The provider says something about the email that brought this link. */
  private void report(Side side, EmailReports.Kind kind) {
    var id =
        ask(
            "SELECT message_id FROM core.email WHERE grant_id = '%s' AND template = 'REQUEST'"
                .formatted(side.opened().link()));
    reports.add(new EmailReports.Report(id, kind, "receipt"));
    worker().readReports();
    assertThat(reports).isEmpty();
  }

  private void asApplication(Practice as, String sql) {
    transactions.run(
        PracticeScope.of(as.id()),
        connection -> {
          try (var statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
          }
        });
  }

  private List<String> historyOf(Object subject) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(subject));
  }

  /** Everything that a refusal could change. Opening a page isn't in it. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.address_change t
        UNION ALL SELECT t::text FROM transfers.directory_address t
        UNION ALL SELECT t::text FROM transfers.directory_call t
        UNION ALL SELECT t::text FROM transfers.stopped_mailbox t
        UNION ALL SELECT t::text FROM transfers.renewed_mark t
        UNION ALL SELECT t::text FROM transfers.request_sending t
        UNION ALL SELECT (to_jsonb(t) - 'sending_next' - 'sending_tries')::text
          FROM transfers.request t
        UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM core.access_grant t
        UNION ALL SELECT t::text FROM core.email t UNION ALL SELECT t::text FROM core.outside_entry t
        ORDER BY 1\
        """);
  }

  private void replaced(String email) {
    practices.replaceAddress(one.practice(), ENTRY, email);
  }

  /** What the Old Practice did, or what Epic 4 will do. */
  private void bringTo(Side side, Status status) {
    switch (status) {
      case OPENED -> {}
      case CANNOT_UPLOAD, REFUSED ->
          side.opened()
              .post(
                  "/answer",
                  Map.of(
                      "kind",
                      status == Status.REFUSED ? "CANNOT_SEND" : "NEEDS_HELP",
                      "press",
                      UUID.randomUUID()))
              .then()
              .statusCode(200);
      default ->
          helper.asAdministrator(
              """
              SET LOCAL session_replication_role = replica;
              UPDATE transfers.request SET status = '%s', closed_reason = %s WHERE id = '%s'\
              """
                  .formatted(
                      status,
                      status == Status.CLOSED ? "'CLOSED_BY_STAFF'" : "NULL",
                      side.request()));
    }
    assertThat(statusOf(side)).isEqualTo(status.name());
  }

  // AGAIN, ANSWERED

  /** Also with an old signature, and while the practice takes no new Requests. */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"SENT", "OPENED", "CANNOT_UPLOAD", "REFUSED"})
  void itGoesToTheNewAddressWithANewLink(Status status) {
    bringTo(one, status);
    emails.sendDue();
    replaced(NEW);
    work.runDue();
    clock.forward(Duration.ofDays(210));
    practices.switchOff(one.practice());
    var kept =
        """
        SELECT concat_ws(' ', reference, f.file_id, p.signed_at, r.created_at)
        FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
          LEFT JOIN transfers.signed_form f ON f.pack_id = p.id WHERE r.id = '%s'\
        """
            .formatted(one.request());
    var before = ask(kept);
    var happened = historyOf(one.request());

    var page = page(one);
    assertThat(page.getString("sending.address")).isEqualTo(NEW);
    assertThat(page.getList("sending.missing")).isEmpty();
    // The first time was urgent, and somebody must choose it again.
    assertThat(page.getBoolean("sending.urgent")).isFalse();
    assertThat(page.getBoolean("sent.urgent")).isTrue();
    assertRefused(send(one, "send", NEW, version(one)), 403, "product-off");

    sendAgain(one, NEW).then().statusCode(204);
    assertThat(statusOf(one)).isEqualTo(status.name());
    page = page(one);
    assertThat(page.getString("sending.pending.address")).isEqualTo(NEW);
    assertThat(page.getString("sent.address")).isEqualTo(address);
    assertThat(page.getString("resume")).isNull();
    if (status == Status.CANNOT_UPLOAD) {
      assertRefused(
          post(
              one,
              "requests/%s/resume".formatted(one.request()),
              Map.of(
                  "pressedBy",
                  one.staff().email(),
                  "answer",
                  ask("SELECT id FROM transfers.request_answer WHERE kind = 'NEEDS_HELP'"))),
          409,
          "request-changed");
    }
    assertDead(one);

    undo(one).then().statusCode(204);
    undo(one).then().statusCode(204);
    afterTheSeconds();
    assertThat(statusOf(one)).isEqualTo(status.name());
    assertThat(ofRequest("sent_to", one)).isEqualTo(address);
    assertThat(page(one).getBoolean("sent.urgent")).isTrue();
    assertDead(one);

    var again = sentAgain(one, NEW);
    assertThat(ofRequest("sent_to", one)).isEqualTo(NEW);
    assertThat(ofRequest("sent_mark", one)).isEqualTo(markNow());
    assertThat(ofRequest("address_noted", one)).isEqualTo("-");
    assertThat(
            ask(
                "SELECT (expires_at - made_at)::text FROM core.access_grant WHERE id = '%s'"
                    .formatted(again.opened().link())))
        .isEqualTo("60 days");
    assertThat(ask(kept)).isEqualTo(before);
    assertDead(one);
    assertThat(stateOf(again)).isEqualTo("WORKS");
    assertThat(codesByReference(again)).isEqualTo(1);
    page = page(one);
    assertThat(page.getString("sent.address")).isEqualTo(NEW);
    assertThat(page.getString("sent.addressNews")).isNull();
    assertThat(page.getList("sent.earlier.address")).containsExactly(address);
    assertThat(page.getList("answers.kind"))
        .hasSize(status == Status.CANNOT_UPLOAD || status == Status.REFUSED ? 1 : 0);
    // What was there stays, and only this came.
    var now = historyOf(one.request());
    assertThat(now.subList(0, happened.size())).isEqualTo(happened);
    assertThat(now.subList(happened.size(), now.size()))
        .extracting(line -> line.split(" ")[0])
        .startsWith(
            "SENDING_STARTED", "SENDING_UNDONE", "SENDING_STARTED", "REQUEST_STATUS_CHANGED");
    // Once it is there, nobody sends it a third time to the same address.
    var stays = everything();
    assertRefused(sendAgain(one, NEW), 409, "request-sent");
    assertThat(everything()).isEqualTo(stays);
  }

  /** "Days" begin again with each sending, in the list and for everything that counts them. */
  @Test
  void itsDaysBeginAgain() {
    clock.forward(Duration.ofDays(9));
    replaced(NEW);
    assertThat(list(one).getInt("requests.find { it.id == '%s' }.days".formatted(one.request())))
        .isEqualTo(9);
    sentAgain(one, NEW);
    assertThat(list(one).getInt("requests.find { it.id == '%s' }.days".formatted(one.request())))
        .isZero();
  }

  /** What the Old Practice couldn't send can go to the new address, and Staff hear of that. */
  @Test
  void aRefusedOneSaysThatItsAddressIsNew() {
    bringTo(two, Status.REFUSED);
    assertNews(null, two);
    assertThat(isOffered(two)).isFalse();
    replaced(NEW);
    assertNews("REPLACED", two);
    assertThat(isOffered(two)).isTrue();
    assertThat(list(two).getInt("toSendAgain")).isEqualTo(1);
    work.runDue();
    assertThat(historyOf(two.request())).noneMatch(line -> line.startsWith("ADDRESS"));
  }

  /** It says that its address is new, and nobody can send it now. */
  @Test
  void oneWhoseFilesAreCheckedIsNotOffered() {
    replaced(NEW);
    bringTo(two, Status.BEING_CHECKED);
    assertNews("REPLACED", two);
    assertThat(isOffered(two)).isFalse();
    assertThat(list(two).getInt("toSendAgain")).isZero();
  }

  static List<List<String>> notToOffer() {
    return conditionsOf("PATIENT_CHECK", "SIGNER_CHECK", "NEW_SIGNATURE", "POSSIBLE_DUPLICATE");
  }

  /** The list promises nothing that the page then refuses. The page says what is missing. */
  @ParameterizedTest
  @MethodSource("notToOffer")
  void whatMissesMoreIsNotOffered(List<String> condition) {
    replaced(NEW);
    assertThat(isOffered(two)).isTrue();
    helper.asAdministrator(condition.get(0).formatted(two.request()));
    assertNews("REPLACED", two);
    assertThat(isOffered(two)).isFalse();
    assertThat(list(two).getInt("toSendAgain")).isZero();
    assertThat(page(two).getList("sending.missing")).containsExactly(condition.get(1));
  }

  static List<List<String>> conditionsOf(String... names) {
    return SendRequestTest.conditions().stream()
        .filter(one -> List.of(names).contains(one.get(1)))
        .toList();
  }

  static Stream<Arguments> notAboutTheAddress() {
    return conditionsOf(
            "PATIENT_CHECK",
            "SIGNER_CHECK",
            "NEW_SIGNATURE",
            "PRACTICE_NOT_CHECKED",
            "PRACTICE_SUSPENDED")
        .stream()
        .flatMap(condition ->
            Stream.of(Status.SENT, Status.OPENED, Status.CANNOT_UPLOAD)
                .map(status -> Arguments.of(condition, status)));
  }

  /** The other rules of the first sending are asked each time, before and after the seconds. */
  @ParameterizedTest
  @MethodSource("notAboutTheAddress")
  void whatElseIsMissingStopsItToo(List<String> condition, Status status) {
    bringTo(one, status);
    emails.sendDue();
    SentEmails.clear();
    replaced(NEW);
    sendAgain(one, NEW).then().statusCode(204);
    helper.asAdministrator(condition.get(0).formatted(one.request()));
    afterTheSeconds();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(statusOf(one)).isEqualTo(status.name());
    var before = everything();
    var isRequest = condition.get(2).equals("request-not-ready");
    assertRefused(sendAgain(one, NEW), isRequest ? 409 : 403, condition.get(2));
    assertThat(everything()).isEqualTo(before);
    var isSuspended = condition.get(1).equals("PRACTICE_SUSPENDED");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    var page = page(one);
    assertThat(page.getString("sending.notSent")).isEqualTo(condition.get(1));
    assertThat(page.getList("sending.missing"))
        .isEqualTo(isSuspended ? List.of() : List.of(condition.get(1)));
    assertDead(one);
  }

  /** Also those that went elsewhere since, or there after the address was confirmed again. */
  @Test
  void whatAnApprovalAffectedIsCounted() {
    replaced(NEW);
    var again = sentAgain(one, NEW);
    report(again, EmailReports.Kind.RETURNED);
    clock.forward(Duration.ofMinutes(1));
    call(two, ENTRY, NEW).then().statusCode(200).body("address", equalTo("CONFIRMED"));
    sentAgain(two, NEW);
    clock.forward(Duration.ofMinutes(1));
    replaced(remember("later@middle.example"));
    sentAgain(one, "later@middle.example");
    // The newest change first.
    var changes =
        getIn(helper.signedIn(helper.account()), "/api/staff/directory/changes/ended").jsonPath();
    assertThat(changes.getList("changes.requests")).isEqualTo(List.of(1, 2));
    assertThat(changes.getList("changes.practices")).isEqualTo(List.of(1, 2));
  }

  /** The two doors are never each other's, whatever the address is. */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      mode = EnumSource.Mode.EXCLUDE,
      names = {"SENT", "OPENED", "CANNOT_UPLOAD", "REFUSED"})
  void nothingElseIsSentAgain(Status status) {
    replaced(NEW);
    bringTo(one, status);
    var before = everything();
    var code =
        switch (status) {
          case WAITING_FOR_SIGNATURE, READY_TO_SEND -> "request-changed";
          case COMPLETE, CLOSED -> "request-ended";
          // Nobody has checked it yet.
          case NEW_FROM_WEBSITE -> "request-not-ready";
          default -> "request-sent";
        };
    assertRefused(sendAgain(one, NEW), 409, code);
    assertThat(everything()).isEqualTo(before);
    if (status != Status.READY_TO_SEND) {
      assertThat(page(one).getString("sending")).isNull();
    }
    afterTheSeconds();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    // And a first sending never goes to one that was sent.
    assertRefused(send(two, "send", NEW, version(two)), 409, "request-changed");
  }

  /** D-15: as long as the address is the one that it went to, there is no second email. */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"SENT", "OPENED", "CANNOT_UPLOAD"})
  void withoutAChangeItIsNotSentAgain(Status status) {
    bringTo(one, status);
    var before = everything();
    assertThat(page(one).getString("sending")).isNull();
    assertNews(null, one);
    assertRefused(sendAgain(one, address), 409, "request-sent");
    assertThat(everything()).isEqualTo(before);
  }

  // RETURNED

  /** Of another practice, and for each entry with the same mailbox. */
  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"RETURNED", "NO_MAILBOX", "COMPLAINT"})
  void oneEmailThatComesBackStopsTheAddressForEverybody(EmailReports.Kind kind) {
    practices.replaceAddress(three.practice(), ROOMS.entry(), address);
    var other = sentAgain(rooms, address);
    var works = List.of(one, two, three, other);
    for (var side : works) {
      assertThat(stateOf(side)).isEqualTo("WORKS");
    }
    assertThat(codesByReference(two)).isEqualTo(1);
    // The wait between two codes.
    clock.forward(Duration.ofMinutes(5));
    forgetWhatWas();

    report(three, kind);

    assertDead(one, two, three, other);
    assertThat(codesByReference(two)).isZero();
    assertThat(codesByReference(one)).isZero();
    var problem = kind == EmailReports.Kind.COMPLAINT ? "COMPLAINT" : "RETURNED";
    assertThat(problemNow()).isEqualTo(problem);
    assertThat(ofEntry("problem", ROOMS.entry())).isEqualTo(problem);
    assertNews("STOPPED", one, two, three, other);
    for (var side : List.of(one, two)) {
      var page = page(side);
      assertThat(page.getList("sending.missing")).containsExactly("ADDRESS_STOPPED");
      assertThat(page.getString("sending.address")).isNull();
      assertRefused(sendAgain(side, address), 409, "request-not-ready");
      // Neither whose email it was, nor how it came back.
      assertThat(page.getList("waiting.reasons.reason")).containsExactly("EMAIL_RETURNED");
      assertThat(page.prettify().replace("EMAIL_RETURNED", ""))
          .doesNotContain(three.practice().name(), kind.name());
      var entry = get(side, "directory/entries/" + ENTRY);
      // The address stands only in the call of the practice itself.
      assertThat(entry.jsonPath().getString("oldPractice.email")).isNull();
      assertThat(entry.asString())
          .doesNotContain(three.practice().name(), three.practice().id().toString(), kind.name());
      assertThat(historyOf(side.request())).isEmpty();
    }
    assertThat(historyOf(three.request()))
        .containsExactly(
            (kind == EmailReports.Kind.COMPLAINT
                    ? "SENT_EMAIL_MARKED_AS_SPAM"
                    : "SENT_EMAIL_CAME_BACK")
                + " JOB {}");
    assertThat(count("core.outside_entry WHERE kind = 'ADDRESS_STOPPED'")).isEqualTo("2");
  }

  /** Our own mistake, or a list of the provider, says nothing about the Old Practice. */
  @Test
  void whatTheProviderNeverTriedStopsNoAddress() {
    bringTo(one, Status.SENT);
    report(one, EmailReports.Kind.NOT_TRIED);
    assertThat(problemNow()).isEqualTo("-");
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
    for (var side : List.of(one, two, three)) {
      assertThat(stateOf(side)).isEqualTo("WORKS");
    }
    assertThat(historyOf(one.request())).containsExactly("SENT_EMAIL_NEVER_LEFT JOB {}");
    var page = page(one);
    assertThat(page.getString("sent.emailState")).isEqualTo("NOT_TRIED");
    assertThat(page.getString("sent.addressNews")).isNull();
  }

  /** It says which of them it was, and only once. */
  @Test
  void whatWasNeverTriedOfAnEarlierSendingIsSaid() {
    replaced(NEW);
    sentAgain(one, NEW);
    forgetWhatWas();
    report(one, EmailReports.Kind.NOT_TRIED);
    report(one, EmailReports.Kind.NOT_TRIED);
    assertThat(historyOf(one.request())).containsExactly("SENT_EMAIL_NEVER_LEFT" + EARLIER);
    var page = page(one);
    assertThat(page.getString("sent.emailState")).isEqualTo("SENT");
    assertThat(page.getList("sent.earlier.emailState")).containsExactly("NOT_TRIED");
  }

  // CONFIRM_SAME

  /** One call of whichever practice, and then each practice sends its own again. */
  @Test
  void aCallConfirmsTheSameAddressAgain() {
    practices.replaceAddress(three.practice(), ROOMS.entry(), address);
    var other = sentAgain(rooms, address);
    report(three, EmailReports.Kind.RETURNED);
    var marks = List.of(markNow(), ofEntry("mark", ROOMS.entry()));
    forgetWhatWas();
    clock.forward(Duration.ofDays(1));

    confirmedAgain(two);

    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("0");
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
    assertThat(marks).doesNotContain(markNow(), ofEntry("mark", ROOMS.entry()));
    assertThat(historyOf(ENTRY))
        .containsExactly("SHARED_ENTRY_CALLED PERSON {}", "SHARED_ENTRY_CONFIRMED PERSON {}");
    assertThat(
            helper.asAdministrator(
                """
                SELECT kind || ' ' || mark FROM core.outside_entry
                WHERE kind = 'ADDRESS_CONFIRMED_AGAIN' ORDER BY number\
                """))
        .containsExactly(
            "ADDRESS_CONFIRMED_AGAIN " + marks.get(1), "ADDRESS_CONFIRMED_AGAIN " + marks.get(0));
    // Nothing old works, nothing leaves by itself, and it isn't called a replacement.
    assertDead(one, two, three, other);
    work.runDue();
    afterTheSeconds();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertNews("CONFIRMED_AGAIN", one, two, three, other);
    assertThat(codesByReference(one)).isZero();
    assertThat(historyOf(one.request())).isEmpty();
    var page = page(one);
    var day = LocalDate.ofInstant(clock.instant(), ZoneId.of("Australia/Sydney"));
    assertThat(page.getString("sending.confirmedOn")).isEqualTo(day.toString());
    assertThat(page.getString("sending.address")).isEqualTo(address);
    // Nobody learns who called.
    assertThat(page.prettify()).doesNotContain(two.practice().name(), two.staff().email());
    assertThat(get(one, "directory/entries/" + ENTRY).asString())
        .doesNotContain(
            two.practice().name(),
            two.practice().id().toString(),
            two.staff().email(),
            two.staff().id().toString());

    for (var side : List.of(one, other)) {
      var again = sentAgain(side, address);
      assertThat(stateOf(again)).isEqualTo("WORKS");
      assertDead(side);
      assertThat(page(side).getString("sent.addressNews")).isNull();
    }
    assertDead(two, three);
    assertNews("CONFIRMED_AGAIN", two, three);
  }

  /** However often it was confirmed since, nobody replaced it. */
  @Test
  void confirmedTwiceItIsStillTheSameAddress() {
    // So that the job looks at the Requests of this entry.
    practices.proposeAddress(two.practice(), ENTRY, NEW);
    practices.takeBackAddress(ENTRY);
    report(two, EmailReports.Kind.RETURNED);
    clock.forward(Duration.ofMinutes(1));
    confirmedAgain(one);
    var again = sentAgain(one, address);
    report(again, EmailReports.Kind.RETURNED);
    clock.forward(Duration.ofMinutes(1));
    confirmedAgain(one);
    work.runDue();
    assertNews("CONFIRMED_AGAIN", one, two, three);
    assertThat(historyOf(three.request())).isEmpty();
    assertThat(ofRequest("address_noted", three)).isEqualTo("-");
  }

  /** The call was about the mailbox, so its day counts for each entry that has it. */
  @Test
  void theDayOfTheCallIsKeptNotOfTheDecision() {
    practices.replaceAddress(three.practice(), ROOMS.entry(), address);
    addedBy(one.staff());
    report(three, EmailReports.Kind.RETURNED);
    var midnight = clock.instant().truncatedTo(ChronoUnit.DAYS);
    // In Sydney it is the next day already.
    clock.stopAt(midnight.plus(Duration.ofMinutes(13 * 60 + 30)));
    var call = call(one, ENTRY, address).jsonPath().getString("call.id");
    clock.forward(Duration.ofDays(1));
    decide(one, colleague, call, true).then().statusCode(200);
    var day = midnight.plus(Duration.ofDays(1)).toString().substring(0, 10);
    assertThat(ofEntry("confirmed_on", ENTRY)).isEqualTo(day);
    assertThat(ofEntry("confirmed_on", ROOMS.entry())).isEqualTo(day);
    assertThat(page(one).getString("sending.confirmedOn")).isEqualTo(day);
    // Another address, by the release before, which says nothing about the day.
    replaced(NEW);
    assertThat(ofEntry("confirmed_on", ENTRY)).isEqualTo("-");
  }

  /** Somebody replaces the same mailbox at another entry, and needs its mark as the proof. */
  @Test
  void aProposalForAnotherEntryHoldsTheMailboxToo() {
    practices.replaceAddress(three.practice(), ROOMS.entry(), address);
    report(one, EmailReports.Kind.RETURNED);
    practices.proposeAddress(two.practice(), ROOMS.entry(), NEW);
    assertRefused(call(one, ENTRY, address), 409, "entry-change-waits");
    assertThat(problemNow()).isEqualTo("RETURNED");
    practices.takeBackAddress(ROOMS.entry());
    confirmedAgain(one);
  }

  /** As the first time, whoever added the number needs a second person. */
  @Test
  void aSecondPersonConfirmsItAgain() {
    addedBy(one.staff());
    report(two, EmailReports.Kind.RETURNED);
    var recorded = call(one, ENTRY, address);
    recorded
        .then()
        .statusCode(200)
        .body("address", equalTo("STOPPED"))
        .body("call.state", equalTo("WAITING"));
    var call = recorded.jsonPath().getString("call.id");
    assertThat(problemNow()).isEqualTo("RETURNED");
    assertThat(get(one, "directory/calls/waiting").jsonPath().getList("calls.id"))
        .containsExactly(call);
    assertRefused(decide(one, one.staff(), call, true), 409, "second-person-needed");
    // Another practice neither sees it nor decides.
    assertThat(get(two, "directory/calls/waiting").jsonPath().getList("calls.id")).isEmpty();
    assertRefused(decide(two, two.staff(), call, true), 404, "not-found");
    // The product off stops new work, and this belongs to what is open.
    practices.switchOff(one.practice());
    decide(one, colleague, call, true)
        .then()
        .statusCode(200)
        .body("address", equalTo("CONFIRMED"))
        .body("call.state", equalTo("CONFIRMED"));
    assertThat(problemNow()).isEqualTo("-");
    assertDead(one, two);
    assertThat(stateOf(sentAgain(one, address))).isEqualTo("WORKS");
  }

  /** Dropped as the first time, and then nothing has changed. */
  @Test
  void aSecondPersonCanDropIt() {
    addedBy(one.staff());
    report(two, EmailReports.Kind.RETURNED);
    var mark = markNow();
    var call = call(one, ENTRY, address).jsonPath().getString("call.id");
    decide(one, colleague, call, false)
        .then()
        .statusCode(200)
        .body("address", equalTo("STOPPED"))
        .body("call.state", equalTo("NOT_LISTED"));
    assertThat(problemNow()).isEqualTo("RETURNED");
    assertThat(markNow()).isEqualTo(mark);
  }

  /** Each call is in exactly one of the two lists of the Super Admin. */
  private static void assertListed(String superAdmin, String call, boolean isWaiting) {
    for (var isWaitingList : List.of(true, false)) {
      var calls =
          getIn(superAdmin, "/api/staff/directory/calls" + (isWaitingList ? "/waiting" : ""))
              .jsonPath()
              .getList("calls.call.id", String.class);
      assertThat(calls.contains(call)).isEqualTo(isWaitingList == isWaiting);
    }
  }

  /** K4: a call is about one confirmation, and never good for a later one. */
  @Test
  void anOlderCallStaysOver() {
    addedBy(one.staff());
    report(three, EmailReports.Kind.RETURNED);
    var call = call(one, ENTRY, address).jsonPath().getString("call.id");
    var superAdmin = helper.signedIn(helper.account());
    assertListed(superAdmin, call, true);
    confirmedAgain(two);
    assertListed(superAdmin, call, false);
    assertThat(get(one, "directory/calls/waiting").jsonPath().getList("calls.id")).isEmpty();
    var again = sentAgain(two, address);
    report(again, EmailReports.Kind.RETURNED);
    // Stopped again, and still with another mark than the one of the call.
    assertListed(superAdmin, call, false);
    assertThat(problemNow()).isEqualTo("RETURNED");
    assertThat(get(one, "directory/calls/waiting").jsonPath().getList("calls.id")).isEmpty();
    decide(one, colleague, call, true)
        .then()
        .statusCode(200)
        .body("address", equalTo("STOPPED"))
        .body("call.state", equalTo("OVERTAKEN"));
    assertThat(problemNow()).isEqualTo("RETURNED");
    assertDead(again);
  }

  /** D-84: somebody there didn't want our emails, so the Super Admin confirms the call. */
  @Test
  void afterSpamOnlyTheSuperAdminConfirmsIt() {
    report(three, EmailReports.Kind.COMPLAINT);
    // It isn't said before somebody called.
    get(one, "directory/entries/" + ENTRY).then().body("onlyFilesAcross", equalTo(false));
    var recorded = call(one, ENTRY, address);
    recorded
        .then()
        .statusCode(200)
        .body("address", equalTo("STOPPED"))
        .body("onlyFilesAcross", equalTo(true))
        .body("call.state", equalTo("WAITING"));
    var call = recorded.jsonPath().getString("call.id");
    assertRefused(decide(one, colleague, call, true), 409, "only-filesacross-confirms");
    assertThat(problemNow()).isEqualTo("COMPLAINT");
    var superAdmin = helper.signedIn(helper.account());
    assertListed(superAdmin, call, true);
    getIn(superAdmin, "/api/staff/directory/calls/waiting")
        .then()
        .statusCode(200)
        .body("calls.call.id", equalTo(List.of(call)));
    superAdminDecides(superAdmin, one, call)
        .then()
        .statusCode(200)
        .body("state", equalTo("CONFIRMED"));
    assertThat(problemNow()).isEqualTo("-");
    assertNews("CONFIRMED_AGAIN", one, two, three);
    assertThat(stateOf(sentAgain(two, address))).isEqualTo("WORKS");
  }

  /** It came back first, and is marked as spam while the call waits. */
  @Test
  void spamAfterTheCallNeedsTheSuperAdminToo() {
    addedBy(one.staff());
    report(three, EmailReports.Kind.RETURNED);
    var mark = markNow();
    var call = call(one, ENTRY, address).jsonPath().getString("call.id");
    report(three, EmailReports.Kind.COMPLAINT);
    assertThat(problemNow()).isEqualTo("COMPLAINT");
    assertThat(markNow()).isEqualTo(mark);
    assertRefused(decide(one, colleague, call, true), 409, "only-filesacross-confirms");
    assertThat(problemNow()).isEqualTo("COMPLAINT");
  }

  /**
   * "Stop new requests" goes on for everything but this address. The weaker question at the door
   * lets nobody in with a healthy one.
   */
  @Test
  void withTheProductOffOnlyAStoppedAddressIsConfirmed() {
    practices.switchOff(two.practice());
    var before = everything();
    assertRefused(call(two, ENTRY, address), 403, "product-off");
    assertRefused(call(two, ROOMS.entry(), NEW), 403, "product-off");
    assertRefused(
        post(
            two,
            "directory/entries/%s/calls/check".formatted(ENTRY),
            Map.of("called", true, "listing", LISTING, "email", address)),
        403,
        "product-off");
    assertThat(everything()).isEqualTo(before);
    // The page about it opens, because the Request leads there.
    get(two, "directory/entries/" + ENTRY).then().statusCode(200);

    report(one, EmailReports.Kind.RETURNED);
    post(
            two,
            "directory/entries/%s/calls/check".formatted(ENTRY),
            Map.of("called", true, "listing", LISTING, "email", address))
        .then()
        .statusCode(200);
    confirmedAgain(two);
    assertThat(stateOf(sentAgain(two, address))).isEqualTo("WORKS");
  }

  /** Its checks ended, so it can't confirm for everybody any more, but it can drop. */
  @Test
  void aPracticeThatIsNotCheckedConfirmsNothingAgain() {
    addedBy(one.staff());
    report(two, EmailReports.Kind.RETURNED);
    var call = call(one, ENTRY, address).jsonPath().getString("call.id");
    helper.asAdministrator(
        "UPDATE core.practice SET identity_version = identity_version + 1 WHERE id = '%s'"
            .formatted(one.practice().id()));
    assertRefused(call(one, ENTRY, address), 403, "practice-not-checked");
    assertRefused(decide(one, colleague, call, true), 403, "practice-not-checked");
    assertThat(problemNow()).isEqualTo("RETURNED");
    decide(one, colleague, call, false).then().statusCode(200);
  }

  // CONFIRM_OTHER

  /** Another address is a proposal, as for every entry that has one. */
  @Test
  void anotherAddressNeedsAProposal() {
    report(one, EmailReports.Kind.RETURNED);
    assertRefused(call(one, ENTRY, NEW), 409, "entry-address-stopped");
    var proposal = form(one.staff(), NEW);
    proposal.put("oldEmail", address);
    var change =
        post(one, "directory/entries/%s/changes".formatted(ENTRY), proposal)
            .then()
            .statusCode(200)
            .extract()
            .jsonPath()
            .getString("change.id");
    // As long as it waits, a call about the first one would take its proof away.
    assertRefused(call(two, ENTRY, address), 409, "entry-change-waits");
    assertNews("STOPPED", one, two);
    postIn(
            practices.sessionOf(colleague),
            one.path("directory/changes/%s/decide".formatted(change)),
            Map.of("approved", true, "pressedBy", colleague.email()))
        .then()
        .statusCode(200)
        .body("change.state", equalTo("WAITS_FOR_SUPER_ADMIN"));
    var superAdmin = helper.signedIn(helper.account());
    postIn(
            superAdmin,
            "/api/staff/directory/changes/%s/%s/decide".formatted(one.practice().id(), change),
            Map.of("approved", true, "pressedBy", SignInHelper.EMAIL))
        .then()
        .statusCode(200);
    assertThat(addressNow()).isEqualTo(NEW);
    assertThat(problemNow()).isEqualTo("-");
    assertNews("REPLACED", one, two, three);
    assertThat(stateOf(sentAgain(one, NEW))).isEqualTo("WORKS");
  }

  // STILL_PROPOSED

  static List<List<String>> notNow() {
    return SendRequestTest.conditions().stream()
        .filter(one ->
            List.of(
                    "ADDRESS",
                    "SECOND_PERSON",
                    "POSSIBLE_DUPLICATE",
                    "ADDRESS_STOPPED",
                    "CHANGE_PROPOSED")
                .contains(one.get(1)))
        .toList();
  }

  /** Before somebody presses, and in the seconds after it. The page says why each time. */
  @ParameterizedTest
  @MethodSource("notNow")
  void withoutAnAddressThatIsConfirmedNothingLeaves(List<String> condition) {
    replaced(NEW);
    sendAgain(one, NEW).then().statusCode(204);
    // The time of these tests is ten years later than the one of the database.
    helper.asAdministrator(
        condition.get(0).replace("now()", "now() + interval '11 years'").formatted(one.request()));
    afterTheSeconds();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(statusOf(one)).isEqualTo("OPENED");
    var page = page(one);
    assertThat(page.getString("sending.notSent")).isEqualTo(condition.get(1));
    assertThat(page.getList("sending.missing")).containsExactly(condition.get(1));
    var before = everything();
    assertRefused(sendAgain(one, NEW), 409, condition.get(2));
    assertThat(everything()).isEqualTo(before);
    assertDead(one);
  }

  /** The first address comes back in the seconds, so what was pressed isn't true any more. */
  @Test
  void anotherAddressInTheSecondsStopsIt() {
    replaced(NEW);
    sendAgain(one, NEW).then().statusCode(204);
    practices.reverseAddress(ENTRY);
    afterTheSeconds();
    assertThat(statusOf(one)).isEqualTo("OPENED");
    assertThat(page(one).getString("sending.notSent")).isEqualTo("ADDRESS_CHANGED");
    // It is the address of before, and still nothing of before works.
    assertThat(addressNow()).isEqualTo(address);
    assertDead(one, two);
    assertNews("REPLACED", one, two);
    assertThat(page(two).getString("sending.confirmedOn")).isNull();
    assertThat(stateOf(sentAgain(two, address))).isEqualTo("WORKS");
    assertDead(two);
  }

  /** It is on hold again, and after that it can be sent a third time. */
  @Test
  void aSecondChangeAfterItWasSentAgain() {
    replaced(NEW);
    var again = sentAgain(one, NEW);
    practices.proposeAddress(two.practice(), ENTRY, remember("third.desk@middle.example"));
    assertThat(stateOf(again)).isEqualTo("ON_HOLD");
    assertNews("PROPOSED", again);
    assertRefused(sendAgain(one, NEW), 409, "request-not-ready");
    practices.takeBackAddress(ENTRY);
    assertThat(stateOf(again)).isEqualTo("WORKS");
    practices.replaceAddress(two.practice(), ENTRY, remember("fourth.desk@middle.example"));
    assertDead(again);
    work.runDue();
    var third = sentAgain(one, "fourth.desk@middle.example");
    assertThat(stateOf(third)).isEqualTo("WORKS");
    assertDead(one, again);
    assertThat(page(one).getList("sent.earlier.address")).containsExactly(NEW, address);
  }

  // SEVERAL

  @Test
  void noneOfSeveralIsSentByItself() {
    practices.replaceAddress(one.practice(), ROOMS.entry(), remember("desk@harbour.example"));
    replaced(NEW);
    for (var time = 0; time < 2; time++) {
      work.runDue();
      afterTheSeconds();
      emails.sendDue();
    }
    assertThat(SentEmails.all()).isEmpty();
    assertNews("REPLACED", one, rooms, two, three);
    assertThat(list(one).getInt("toSendAgain")).isEqualTo(2);
    assertThat(list(two).getInt("toSendAgain")).isEqualTo(1);

    sendAgain(one, NEW).then().statusCode(204);
    // One that is about to leave waits for nobody.
    assertThat(list(one).getInt("toSendAgain")).isEqualTo(1);
    afterTheSeconds();
    emails.sendDue();
    assertThat(SentEmails.all()).extracting(EmailSender.Email::to).containsExactly(NEW);
    assertNews(null, one);
    assertNews("REPLACED", rooms, two, three);
    assertThat(List.of(statusOf(rooms), statusOf(two), statusOf(three))).containsOnly("OPENED");
    assertThat(list(one).getInt("toSendAgain")).isEqualTo(1);
    // Another practice can do nothing with it.
    assertRefused(
        post(
            two,
            "requests/%s/send-again".formatted(rooms.request()),
            Map.of(
                "pressedBy",
                two.staff().email(),
                "address",
                "desk@harbour.example",
                "urgent",
                false,
                "version",
                version(rooms))),
        404,
        "not-found");
  }

  // OLD_LINK

  /** A code that is on its way when the address changes, and an email that waits. */
  @Test
  void whatWasOnItsWayStaysDead() {
    var link = one.opened();
    link.cookies().clear();
    link.post("/code", Map.of("token", link.token(), "codesSent", 1)).then().statusCode(200);
    SentEmails.clear();
    emails.sendDue();
    var code = SentEmails.codeIn(SentEmails.all().getLast());
    var enter = Map.of("token", link.token(), "code", code, "remember", true);
    // The first answer only gives the browser the cookie that tells it from others.
    var first = link.post("/enter", enter);
    assertRefused(first, 422, "cookies-needed");
    first.getCookies().forEach((name, value) -> link.cookies().put(name, remember(value)));
    replaced(NEW);
    assertRefused(link.post("/enter", enter), 409, "link-changed");
    sendAgain(one, NEW).then().statusCode(204);
    assertRefused(link.post("/enter", enter), 409, "link-changed");
    afterTheSeconds();
    assertRefused(link.post("/enter", enter), 409, "link-changed");
    assertDead(one);
    assertThat(count("core.link_visit WHERE grant_id = '%1$s'".formatted(link.link())))
        .isEqualTo("0");
    assertThat(count("core.remembered_browser WHERE grant_id = '%s'".formatted(link.link())))
        .isEqualTo("0");
    // The email of the new link is the only one that waits.
    assertThat(
            helper.asAdministrator(
                "SELECT template || ' ' || recipient FROM core.email WHERE state = 'WAITING'"))
        .containsExactly("REQUEST " + NEW);
  }

  /** Nobody opened the old link meanwhile, and no job looked at it. So the sending ends it all. */
  @Test
  void theSendingEndsWhatWasOpen() {
    var link = one.opened();
    link.post("/code", Map.of("token", link.token(), "codesSent", 1)).then().statusCode(200);
    var left =
        """
        SELECT concat_ws(' ', (SELECT count(*) FROM core.link_visit WHERE grant_id = g.id),
          (SELECT count(*) FROM core.remembered_browser WHERE grant_id = g.id),
          (SELECT count(*) FROM core.email e JOIN core.access_code c ON c.id = e.access_code_id
            WHERE c.grant_id = g.id AND e.state = 'WAITING'),
          g.ended_at IS NOT NULL) FROM core.access_grant g WHERE g.id = '%s'\
        """
            .formatted(link.link());
    assertThat(ask(left)).isEqualTo("1 1 1 f");
    replaced(NEW);
    sendAgain(one, NEW).then().statusCode(204);
    assertThat(ask(left)).isEqualTo("1 1 1 f");
    afterTheSeconds();
    assertThat(ask(left)).isEqualTo("0 0 0 t");
  }

  /** An email of the sending before that never left would bring a dead link. */
  @Test
  void anEmailThatStillWaitsIsRemoved() {
    replaced(NEW);
    sendAgain(one, NEW).then().statusCode(204);
    afterTheSeconds();
    practices.replaceAddress(one.practice(), ENTRY, remember("later@middle.example"));
    sendAgain(one, "later@middle.example").then().statusCode(204);
    afterTheSeconds();
    assertThat(
            helper.asAdministrator(
                "SELECT recipient FROM core.email WHERE state = 'WAITING' AND template = 'REQUEST'"))
        .containsExactly("later@middle.example");
    // Nothing went wrong with it, and it isn't the one that is on its way.
    var earlier = page(one);
    assertThat(earlier.getList("sent.earlier.address")).containsExactly(NEW, address);
    assertThat(earlier.getList("sent.earlier.emailState")).containsExactly(null, "SENT");
    emails.sendDue();
    assertThat(SentEmails.all())
        .extracting(EmailSender.Email::to)
        .containsExactly("later@middle.example");
  }

  // LATE_REPORT

  /** It says something about the address of then, and nothing about the one of now. */
  @Test
  void aLateReportLeavesTheNewAddressAsItIs() {
    replaced(NEW);
    var again = sentAgain(one, NEW);
    var mark = markNow();
    forgetWhatWas();
    report(one, EmailReports.Kind.RETURNED);
    report(one, EmailReports.Kind.COMPLAINT);
    assertThat(markNow()).isEqualTo(mark);
    assertThat(problemNow()).isEqualTo("-");
    assertThat(stateOf(again)).isEqualTo("WORKS");
    assertThat(historyOf(one.request()))
        .containsExactly("SENT_EMAIL_CAME_BACK" + EARLIER, "SENT_EMAIL_MARKED_AS_SPAM" + EARLIER);
    var page = page(one);
    assertThat(page.getString("sent.emailState")).isEqualTo("SENT");
    assertThat(page.getList("sent.earlier.emailState")).containsExactly("COMPLAINT");
    assertThat(page.getList("history.findAll { it.event.startsWith('SENT_EMAIL') }.earlierSending"))
        .containsOnly(true);
    // The mailbox of then is known as stopped for whoever would bring it back.
    assertThat(count("transfers.stopped_mailbox WHERE address = '%s'".formatted(address)))
        .isEqualTo("1");
    // And what comes back from the new one stops that.
    report(again, EmailReports.Kind.RETURNED);
    assertThat(problemNow()).isEqualTo("RETURNED");
    assertDead(again);
  }

  /** The text of the address is the same, and what came back is from before the call. */
  @Test
  void aLateReportLeavesWhatWasConfirmedAgain() {
    report(one, EmailReports.Kind.RETURNED);
    confirmedAgain(one);
    var again = sentAgain(one, address);
    var mark = markNow();
    report(two, EmailReports.Kind.RETURNED);
    assertThat(problemNow()).isEqualTo("-");
    assertThat(markNow()).isEqualTo(mark);
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
    assertThat(stateOf(again)).isEqualTo("WORKS");
    // One about the new email counts, first as returned and then as spam, and never back.
    report(again, EmailReports.Kind.RETURNED);
    report(again, EmailReports.Kind.COMPLAINT);
    assertThat(problemNow()).isEqualTo("COMPLAINT");
    assertThat(markNow()).isEqualTo(mark);
  }

  /**
   * D-84: a person did that, perhaps after the call and with an email from before it. So only the
   * word of the Super Admin says more.
   */
  @Test
  void spamCountsUntilTheSuperAdminConfirmsIt() {
    report(one, EmailReports.Kind.RETURNED);
    confirmedAgain(one);
    var again = sentAgain(one, address);
    report(two, EmailReports.Kind.COMPLAINT);
    assertThat(problemNow()).isEqualTo("COMPLAINT");
    assertDead(again);
    clock.forward(Duration.ofMinutes(1));
    var call = call(one, ENTRY, address).jsonPath().getString("call.id");
    superAdminDecides(helper.signedIn(helper.account()), one, call).then().statusCode(200);
    report(three, EmailReports.Kind.COMPLAINT);
    report(again, EmailReports.Kind.COMPLAINT);
    assertThat(problemNow()).isEqualTo("-");
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
  }

  /** Confirmed for another entry, by its first call. The entry of the email has another address. */
  @Test
  void aFirstCallSinceThenMakesAReportOldToo() {
    replaced(NEW);
    var other = two.practice().directoryEntry();
    helper.asAdministrator(
        "DELETE FROM transfers.directory_address WHERE entry_id = '%s'".formatted(other));
    clock.forward(Duration.ofMinutes(1));
    call(one, other, address).then().statusCode(200).body("address", equalTo("CONFIRMED"));
    report(two, EmailReports.Kind.RETURNED);
    assertThat(ofEntry("problem", other)).isEqualTo("-");
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
    report(two, EmailReports.Kind.COMPLAINT);
    assertThat(ofEntry("problem", other)).isEqualTo("COMPLAINT");
    assertThat(problemNow()).isEqualTo("-");
  }

  /** As long as that change counts. Once it was wrong, nobody vouches for the mailbox. */
  @Test
  void anApprovedChangeSinceThenMakesAReportOldToo() {
    replaced(NEW);
    clock.forward(Duration.ofMinutes(1));
    practices.replaceAddress(three.practice(), ROOMS.entry(), address);
    report(two, EmailReports.Kind.RETURNED);
    report(two, EmailReports.Kind.COMPLAINT);
    assertThat(ofEntry("problem", ROOMS.entry())).isEqualTo("-");
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
    practices.reverseAddress(ROOMS.entry());
    report(three, EmailReports.Kind.RETURNED);
    assertThat(count("transfers.stopped_mailbox WHERE address = '%s'".formatted(address)))
        .isEqualTo("1");
  }

  /** What came back was sent after the call, so the call says nothing about it. */
  @Test
  void aReportAboutAnEmailFromAfterTheCallCounts() {
    report(one, EmailReports.Kind.RETURNED);
    confirmedAgain(one);
    var again = sentAgain(one, address);
    replaced(NEW);
    report(again, EmailReports.Kind.RETURNED);
    assertThat(count("transfers.stopped_mailbox WHERE address = '%s'".formatted(address)))
        .isEqualTo("1");
    assertThat(problemNow()).isEqualTo("-");
  }

  /** So that a restored database knows of it: what came back first, and then that it is spam. */
  @Test
  void thatItIsSpamIsInTheLogToo() {
    var mark = markNow();
    report(two, EmailReports.Kind.RETURNED);
    report(three, EmailReports.Kind.RETURNED);
    assertThat(stoppedInLog()).containsExactly(ENTRY + " " + mark);
    report(two, EmailReports.Kind.COMPLAINT);
    report(three, EmailReports.Kind.COMPLAINT);
    assertThat(stoppedInLog()).containsExactly(ENTRY + " " + mark, ENTRY + " " + mark);
  }

  /** Its mark leads to the mailbox, which the log doesn't name. */
  @Test
  void aMailboxThatNoEntryHasIsInTheLogToo() {
    var mark = markNow();
    replaced(NEW);
    report(two, EmailReports.Kind.RETURNED);
    report(three, EmailReports.Kind.RETURNED);
    assertThat(stoppedInLog()).containsExactly(ENTRY + " " + mark);
    report(three, EmailReports.Kind.COMPLAINT);
    assertThat(stoppedInLog()).containsExactly(ENTRY + " " + mark, ENTRY + " " + mark);
  }

  private List<String> stoppedInLog() {
    return helper.asAdministrator(
        """
        SELECT subject_id || ' ' || mark FROM core.outside_entry WHERE kind = 'ADDRESS_STOPPED'
        ORDER BY number\
        """);
  }

  /** The first email after a refusal went to the address that is still confirmed. */
  @Test
  void aReportAboutAnEarlierEmailToTheSameAddressCounts() {
    bringTo(one, Status.REFUSED);
    emails.sendDue();
    var again = sentAgain(one, address);
    report(one, EmailReports.Kind.RETURNED);
    assertThat(problemNow()).isEqualTo("RETURNED");
    assertDead(again, two, three);
  }

  // TWICE

  @Test
  void pressedTwiceItLeavesOnce() throws Exception {
    replaced(NEW);
    var version = version(one);
    for (var press :
        helper.whileLocked(
            HOLD,
            () -> send(one, "send-again", NEW, version),
            () -> send(one, "send-again", NEW, version))) {
      press.get().then().statusCode(204);
    }
    assertThat(version(one)).isEqualTo(version + 1);
    undo(one).then().statusCode(204);
    sendAgain(one, NEW).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    for (var run :
        helper.whileLocked(
            HOLD,
            () -> {
              sendings.runDue();
              return true;
            },
            () -> {
              sendings.runDue();
              return true;
            })) {
      assertThat(run.get()).isTrue();
    }
    emails.sendDue();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertThat(count("transfers.request_sending WHERE request_id = '%s'".formatted(one.request())))
        .isEqualTo("2");
    // The same page once more, after it has left.
    send(one, "send-again", NEW, version(one)).then().statusCode(204);
    afterTheSeconds();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    // That an earlier one was undone doesn't mean that this one was.
    assertRefused(undo(one), 409, "request-sent");
  }

  /** Whichever comes first, the page says what is true. */
  @Test
  void undoingAndLeavingAtTheSameMoment() throws Exception {
    replaced(NEW);
    sendAgain(one, NEW).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    var ends =
        helper.whileLocked(
            HOLD,
            () -> undo(one).statusCode(),
            () -> {
              sendings.runDue();
              return 0;
            });
    var isUndone = ends.getFirst().get() == 204;
    ends.getLast().get();
    assertThat(statusOf(one)).isEqualTo(isUndone ? "OPENED" : "SENT");
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(isUndone ? 0 : 1);
  }

  // At the same moment

  /** Whichever comes first, there is one confirmation, and one call that did it. */
  @Test
  void twoPracticesConfirmItAtTheSameMoment() throws Exception {
    report(three, EmailReports.Kind.RETURNED);
    var states = new ArrayList<String>();
    for (var call :
        helper.whileLocked(
            HOLD, () -> call(one, ENTRY, address), () -> call(two, ENTRY, address))) {
      var answer = call.get();
      // The second one can also hear that the address is stopped no more.
      answer.then().statusCode(200).body("address", equalTo("CONFIRMED"));
      states.add(answer.jsonPath().getString("call.state"));
    }
    assertThat(states).containsExactlyInAnyOrder("CONFIRMED", "OVERTAKEN");
    assertThat(count("transfers.renewed_mark")).isEqualTo("1");
  }

  /** One of them waits for the other one, so the call confirms nothing that was proposed away. */
  @Test
  void aProposalBesideTheCall() throws Exception {
    report(three, EmailReports.Kind.RETURNED);
    var proposal = form(two.staff(), NEW);
    proposal.put("oldEmail", address);
    var ends =
        helper.whileLocked(
            "SELECT 1 FROM transfers.directory_entry WHERE id = '%s' FOR UPDATE".formatted(ENTRY),
            () -> call(one, ENTRY, address),
            () -> post(two, "directory/entries/%s/changes".formatted(ENTRY), proposal));
    var call = ends.getFirst().get();
    ends.getLast().get().then().statusCode(200);
    var isFirst = call.statusCode() == 200;
    if (!isFirst) {
      assertRefused(call, 409, "entry-change-waits");
    }
    assertThat(problemNow()).isEqualTo(isFirst ? "-" : "RETURNED");
    // Whichever was first, the proposal has the mark of now, so it can be approved.
    assertThat(ask("SELECT old_mark FROM transfers.address_change WHERE state = 'PENDING'"))
        .isEqualTo(markNow());
  }

  /**
   * The email is from before the call. That it came back is old then, but never that it is spam.
   */
  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"RETURNED", "COMPLAINT"})
  void aReportBesideTheCall(EmailReports.Kind kind) throws Exception {
    report(three, EmailReports.Kind.RETURNED);
    var ends =
        helper.whileLocked(
            "SELECT 1 FROM transfers.directory_entry WHERE id = '%s' FOR UPDATE".formatted(ENTRY),
            () -> call(one, ENTRY, address).jsonPath().getString("call.state"),
            () -> {
              report(two, kind);
              return "";
            });
    var state = ends.getFirst().get();
    ends.getLast().get();
    var isSpam = kind == EmailReports.Kind.COMPLAINT;
    assertThat(state).isIn(isSpam ? List.of("CONFIRMED", "WAITING") : List.of("CONFIRMED"));
    assertThat(problemNow()).isEqualTo(isSpam ? "COMPLAINT" : "-");
  }

  // After a change that was wrong

  /** B came back and was confirmed again, and still the way back to A is open. */
  @Test
  void aReversalAfterItWasConfirmedAgain() {
    replaced(NEW);
    var again = sentAgain(one, NEW);
    report(again, EmailReports.Kind.RETURNED);
    call(two, ENTRY, NEW).then().statusCode(200).body("address", equalTo("CONFIRMED"));
    assertThat(ofEntry("confirmed_on", ENTRY)).isNotEqualTo("-");
    reverseTheChangeToNew();
    assertThat(addressNow()).isEqualTo(address);
    // That was the day of the other address.
    assertThat(ofEntry("confirmed_on", ENTRY)).isEqualTo("-");
    assertDead(one, again, two, three);
    assertNews("REPLACED", one, two, three);
  }

  private void reverseTheChangeToNew() {
    var change =
        ask("SELECT id FROM transfers.address_change WHERE new_address = '%s'".formatted(NEW));
    postIn(
            helper.signedIn(helper.account()),
            "/api/staff/directory/changes/%s/%s/reverse".formatted(one.practice().id(), change),
            Map.of("pressedBy", SignInHelper.EMAIL))
        .then()
        .statusCode(200);
  }

  /**
   * One mailbox of two entries. Emails to it came back while only the other one had it, so the
   * entry that gets it back is stopped too, and one call is good for both.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aReversalToAMailboxThatIsStoppedElsewhere(boolean needsSecond) {
    practices.replaceAddress(three.practice(), ROOMS.entry(), address);
    var other = sentAgain(rooms, address);
    replaced(NEW);
    report(other, EmailReports.Kind.RETURNED);
    assertThat(problemNow()).isEqualTo("-");
    assertThat(count("transfers.stopped_mailbox")).isEqualTo("0");
    reverseTheChangeToNew();
    assertThat(problemNow()).isEqualTo("RETURNED");

    clock.forward(Duration.ofMinutes(1));
    if (needsSecond) {
      addedBy(two.staff());
    }
    var recorded = call(two, ENTRY, address);
    recorded.then().statusCode(200);
    if (needsSecond) {
      assertThat(problemNow()).isEqualTo("RETURNED");
      var second = practices.person(two.practice(), "PRACTICE_ADMIN");
      decide(two, second, recorded.jsonPath().getString("call.id"), true)
          .then()
          .statusCode(200)
          .body("call.state", equalTo("CONFIRMED"));
    }
    assertThat(problemNow()).isEqualTo("-");
    assertThat(ofEntry("problem", ROOMS.entry())).isEqualTo("-");
    assertDead(one, two, three, other);
    assertThat(stateOf(sentAgain(two, address))).isEqualTo("WORKS");
    assertThat(stateOf(sentAgain(rooms, address))).isEqualTo("WORKS");
  }

  // Ending it

  /** The new link ends too, and nobody at the first address hears anything. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void itCanStillBeWithdrawn(boolean hasLeft) {
    replaced(NEW);
    sendAgain(one, NEW).then().statusCode(204);
    if (hasLeft) {
      afterTheSeconds();
      emails.sendDue();
    }
    SentEmails.clear();
    var telling = page(one).getString("stop.telling");
    post(
            one,
            "requests/%s/withdraw".formatted(one.request()),
            Map.of(
                "status",
                statusOf(one),
                "since",
                helper.sinceOf(one.request()),
                "telling",
                telling,
                "pressedBy",
                one.staff().email()))
        .then()
        .statusCode(204);
    afterTheSeconds();
    emails.sendDue();
    assertThat(statusOf(one)).isEqualTo("CLOSED");
    assertThat(SentEmails.all()).extracting(EmailSender.Email::to).doesNotContain(address);
    assertThat(
            count(
                "core.access_grant WHERE purpose = 'UPLOAD' AND ended_at IS NULL AND subject_id = '%s'"
                    .formatted(one.request())))
        .isEqualTo("0");
  }

  // The database alone

  /** Also when a mistake in the program asks for it. */
  @Test
  void theDatabaseWantsItsProof() {
    var clear =
        "UPDATE transfers.directory_address SET problem = NULL WHERE entry_id = '%s'"
            .formatted(ENTRY);
    var stop =
        "UPDATE transfers.directory_address SET problem = 'RETURNED' WHERE entry_id = '%s'"
            .formatted(ENTRY);
    var noCall = "only after a call of this practice about it";
    var noReport = "only for a report about an email of this practice";
    assertThatThrownBy(() -> asApplication(one.practice(), stop)).hasStackTraceContaining(noReport);
    report(one, EmailReports.Kind.RETURNED);
    assertThatThrownBy(() -> asApplication(one.practice(), clear)).hasStackTraceContaining(noCall);
    // The call that confirmed it the first time isn't about this.
    confirmedAgain(two);
    // The report is about the mark of before.
    assertThatThrownBy(() -> asApplication(one.practice(), stop)).hasStackTraceContaining(noReport);
    var again = sentAgain(one, address);
    report(again, EmailReports.Kind.RETURNED);
    // The call of the other practice is used, and that practice has no other one.
    for (var practice : List.of(one.practice(), two.practice(), three.practice())) {
      assertThatThrownBy(() -> asApplication(practice, clear)).hasStackTraceContaining(noCall);
    }
    // One that only waits isn't enough, and nobody can point it to a later mark.
    addedBy(three.staff());
    call(three, ENTRY, address).then().statusCode(200).body("call.state", equalTo("WAITING"));
    assertThatThrownBy(() -> asApplication(three.practice(), clear))
        .hasStackTraceContaining(noCall);
    assertThat(problemNow()).isEqualTo("RETURNED");
  }

  /** An entry that may be there twice is asked about first, also for what a call confirms again. */
  @Test
  void theDatabaseConfirmsNoDoubtfulEntryAgain() {
    addedBy(one.staff());
    report(two, EmailReports.Kind.RETURNED);
    call(one, ENTRY, address).then().statusCode(200).body("call.state", equalTo("WAITING"));
    var confirming =
        """
        UPDATE transfers.directory_call SET state = 'CONFIRMED', ended_at = '%s',
            decided_by = '%s' WHERE state = 'WAITING';
        UPDATE transfers.directory_address SET problem = NULL WHERE entry_id = '%s'\
        """
            .formatted(clock.instant(), colleague.id(), ENTRY);
    helper.asAdministrator(TwoPractices.MARKED);
    assertThatThrownBy(() -> asApplication(one.practice(), confirming))
        .hasStackTraceContaining("only after a call of this practice about it");
    assertThat(problemNow()).isEqualTo("RETURNED");
    helper.asAdministrator(TwoPractices.UNMARKED);
    asApplication(one.practice(), confirming);
    assertThat(problemNow()).isEqualTo("-");
  }

  /** Without the Super Admin, not even a confirmed call brings back what was marked as spam. */
  @Test
  void theDatabaseWantsTheSuperAdminAfterSpam() {
    report(one, EmailReports.Kind.COMPLAINT);
    call(one, ENTRY, address).then().statusCode(200).body("call.state", equalTo("WAITING"));
    assertThatThrownBy(() ->
            asApplication(
                one.practice(),
                """
                UPDATE transfers.directory_call SET state = 'CONFIRMED', ended_at = '%s',
                    decided_by = '%s' WHERE state = 'WAITING';
                UPDATE transfers.directory_address SET problem = NULL WHERE entry_id = '%s'\
                """
                    .formatted(clock.instant(), colleague.id(), ENTRY)))
        .hasStackTraceContaining("only after a call of this practice about it");
    assertThat(problemNow()).isEqualTo("COMPLAINT");
  }

  /** When only the Super Admin confirms, that counts here too. */
  @Test
  void theSuperAdminCanKeepTheLastWord() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('shared-entry.who-may-confirm', 2)");
    report(two, EmailReports.Kind.RETURNED);
    var recorded = call(one, ENTRY, address);
    recorded.then().statusCode(200).body("call.state", equalTo("WAITING"));
    var call = recorded.jsonPath().getString("call.id");
    assertRefused(decide(one, colleague, call, true), 409, "only-filesacross-confirms");
    superAdminDecides(helper.signedIn(helper.account()), one, call).then().statusCode(200);
    assertThat(problemNow()).isEqualTo("-");
  }
}
