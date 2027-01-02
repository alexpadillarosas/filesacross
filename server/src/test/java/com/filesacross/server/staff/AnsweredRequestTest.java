package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.UploadLinks;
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
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.LinkState;
import com.filesacross.transfers.requests.Sendings;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

/** What Staff do after an answer of an Old Practice (Story 3.7, FR-18). */
@ServerTest
class AnsweredRequestTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000aa"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  /** The words of the product requirements, for the email and for the page. */
  private static final String USB =
      "Please don't post a USB stick. For security reasons we can't use them.";

  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Sendings sendings;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject EmailSender recording;
  @Inject Transactions transactions;
  @Inject Outbox outbox;
  @Inject SendingAddress from;
  @Inject UploadLinks uploadLinks;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;

  private Both both;
  private Practice practice;
  private Person staff;
  private String session;
  private Opened opened;
  private String address;

  @BeforeEach
  void anOpenedRequest() {
    helper.startEmpty();
    both = practices.add();
    practice = both.one();
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM core.email");
    opened = requests.open(practice, How.DRAWN, List.of(CLINIC)).getFirst();
    staff = practices.person(practice, "STAFF");
    session = practices.sessionOf(staff);
    address =
        one(
            "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                .formatted(CLINIC.entry()));
    SentEmails.clear();
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private void answered(String kind) {
    clock.forward(Duration.ofSeconds(1));
    opened.post("/answer", Map.of("kind", kind, "press", UUID.randomUUID())).then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String status() {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(opened.request()));
  }

  private String newest() {
    return one(
        "SELECT id FROM transfers.request_answer WHERE request_id = '%s' ORDER BY id DESC"
            .formatted(opened.request()));
  }

  private String path(String what) {
    return "/api/staff/practices/%s/requests/%s/%s"
        .formatted(practice.id(), opened.request(), what);
  }

  private Response resume(String shown) {
    return postIn(session, path("resume"), Map.of("pressedBy", staff.email(), "answer", shown));
  }

  private Response sendAgain(int version) {
    return send("send-again", version);
  }

  private Response send(String what, int version) {
    return postIn(
        session,
        path(what),
        Map.of(
            "pressedBy", staff.email(), "address", address, "urgent", false, "version", version));
  }

  private int version() {
    return page().getInt("sending.version");
  }

  private JsonPath page() {
    var answer =
        postIn(session, path("open"), Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private void afterTheSeconds() {
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(opened.request()));
  }

  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT (to_jsonb(t) - 'sending_next' - 'sending_tries')::text FROM transfers.request t
        UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.request_answer t
        UNION ALL SELECT t::text FROM core.access_grant t UNION ALL SELECT t::text FROM core.email t
        ORDER BY 1\
        """);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private String linkUntil() {
    return one(
        """
        SELECT id || ' ' || expires_at FROM core.access_grant
        WHERE purpose = 'UPLOAD' AND ended_at IS NULL\
        """);
  }

  // RESUME

  @ParameterizedTest
  @ValueSource(strings = {"NEEDS_HELP", "PHONE_FIRST"})
  void afterResumeTheOldPracticeGoesOnWithTheSameLink(String kind) {
    var before = linkUntil();
    answered(kind);
    resume(newest()).then().statusCode(204);

    assertThat(status()).isEqualTo("OPENED");
    assertThat(linkUntil()).isEqualTo(before);
    // The same visit, and all four answers again.
    opened
        .post("/request", null)
        .then()
        .statusCode(200)
        .body("answers.size()", equalTo(4))
        .body("answer", equalTo(null));
    assertThat(history())
        .hasSize(2)
        .last()
        .isEqualTo(
            "REQUEST_STATUS_CHANGED PERSON {\"STATUS\": {\"NEW\": \"OPENED\", \"OLD\": \"CANNOT_UPLOAD\"}}");
    // The email about the answer that nobody needs any more doesn't leave.
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    // What was answered stays there.
    var page = page();
    assertThat(page.getList("answers.kind")).containsExactly(kind);
    assertThat(page.getString("resume")).isNull();
  }

  @Test
  void resumePressedTwiceCountsOnce() throws Exception {
    answered("NEEDS_HELP");
    var shown = newest();
    for (var one : helper.whileLocked(HOLD, () -> resume(shown), () -> resume(shown))) {
      one.get().then().statusCode(204);
    }
    resume(shown).then().statusCode(204);
    assertThat(history()).hasSize(2);
  }

  /** Nobody passes over an answer that the page didn't show. */
  @Test
  void resumeNamesTheAnswerThatThePageShowed() {
    assertRefused(resume(UUID.randomUUID().toString()), 409, "request-changed");
    answered("NEEDS_HELP");
    var older = newest();
    resume(older).then().statusCode(204);
    answered("PHONE_FIRST");
    var before = everything();
    assertRefused(resume(older), 409, "request-changed");
    assertRefused(resume(UUID.randomUUID().toString()), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
    resume(newest()).then().statusCode(204);
    assertThat(page().getList("answers.kind")).containsExactly("PHONE_FIRST", "NEEDS_HELP");
  }

  /** S10: with a link that is over, it would help nobody. One that is locked can be unlocked. */
  @ParameterizedTest
  @EnumSource(LinkState.class)
  void resumeNeedsALinkThatCanWork(LinkState state) {
    answered("NEEDS_HELP");
    switch (state) {
      case WORKS -> {}
      case ENDED ->
          helper.asAdministrator(
              """
              SET LOCAL session_replication_role = replica;
              UPDATE core.access_grant SET ended_at = made_at, end_reason = 'NOT_POSSIBLE'
              WHERE purpose = 'UPLOAD'\
              """);
      case EXPIRED -> helper.asAdministrator(SignInHelper.endingLink());
      // They had begun to send a file all the same.
      case FINISHING -> {
        opened
            .post(
                "/files/add",
                Map.of("press", UUID.randomUUID(), "name", "a.pdf", "size", 9, "modified", 1))
            .then()
            .statusCode(200);
        helper.asAdministrator(
            """
            SET LOCAL session_replication_role = replica;
            UPDATE core.access_grant SET expires_at = '%s' WHERE purpose = 'UPLOAD'\
            """
                .formatted(clock.instant().plusSeconds(1)));
        clock.forward(Duration.ofSeconds(2));
      }
      case LOCKED ->
          helper.asAdministrator(
              "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'");
      case ON_HOLD -> helper.asAdministrator(TwoPractices.MARKED);
      // Only together with the end of the Request, so there is nothing to resume.
      case STOPPED -> {
        close("CANNOT_UPLOAD").then().statusCode(204);
        assertThat(page().getString("resume")).isNull();
        assertRefused(resume(newest()), 409, "request-ended");
        return;
      }
      // Only once the practice has the record, so there is nothing to resume either.
      case ADDING -> {
        helper.asAdministrator(
            """
            SET LOCAL session_replication_role = replica;
            UPDATE transfers.request SET status = 'RECEIVED'\
            """);
        assertThat(page().getString("resume")).isNull();
        assertRefused(resume(newest()), 409, "request-changed");
        return;
      }
    }
    // The page says of each what the Old Practice can do with it.
    assertThat(page().getString("resume.link")).isEqualTo(state.name());
    if (List.of(LinkState.WORKS, LinkState.LOCKED, LinkState.ON_HOLD).contains(state)) {
      resume(newest()).then().statusCode(204);
    } else {
      var before = everything();
      assertRefused(resume(newest()), 409, "link-ended");
      assertThat(everything()).isEqualTo(before);
    }
  }

  @Test
  void whatEndedIsNotResumed() {
    answered("NOT_A_PATIENT");
    var before = everything();
    assertRefused(resume(newest()), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
    close("REFUSED").then().statusCode(204);
    assertRefused(resume(newest()), 409, "request-ended");
  }

  /** Neither another practice, nor whoever is signed in there in an old page. */
  @Test
  void onlyThePracticeItselfResumesOrSendsAgain() {
    answered("NEEDS_HELP");
    var stranger = practices.person(both.other(), "STAFF");
    var strange = practices.sessionOf(stranger);
    var before = everything();
    for (var of : List.of(practice.id(), both.other().id())) {
      for (var what : List.of("resume", "send-again")) {
        var body =
            what.equals("resume")
                ? Map.of("pressedBy", stranger.email(), "answer", newest())
                : Map.of(
                    "pressedBy",
                    stranger.email(),
                    "address",
                    address,
                    "urgent",
                    false,
                    "version",
                    1);
        var path = "/api/staff/practices/%s/requests/%s/%s".formatted(of, opened.request(), what);
        var answer = postIn(strange, path, body);
        // The practice of the stranger was never checked, and hears only that.
        assertThat(answer.statusCode()).isIn(403, 404);
      }
    }
    assertRefused(
        postIn(session, path("resume"), Map.of("pressedBy", stranger.email(), "answer", newest())),
        404,
        "not-found");
    assertThat(everything()).isEqualTo(before);
  }

  // RESUME_REFUSED

  /** A new link with its full time and a new email. The old one stays dead, also in between. */
  @Test
  void aRefusedRequestGoesAgainWithANewLink() {
    answered("CANNOT_SEND");
    var old = opened;
    var page = page();
    assertThat(page.getList("sending.missing")).isEmpty();
    // It was urgent the first time, and is that again only when somebody chooses it.
    assertThat(page.getBoolean("sending.urgent")).isFalse();
    assertThat(page.getString("stop")).isNotNull();
    emails.sendDue();
    SentEmails.clear();

    var version = version();
    sendAgain(version).then().statusCode(204);
    sendAgain(version).then().statusCode(204);
    assertThat(status()).isEqualTo("REFUSED");
    assertThat(page().getString("sending.pending")).isNotNull();
    assertEnded(old);
    afterTheSeconds();
    emails.sendDue();

    assertThat(status()).isEqualTo("SENT");
    assertThat(one("SELECT count(*) FROM core.access_grant WHERE purpose = 'UPLOAD'"))
        .isEqualTo("2");
    assertThat(
            one(
                """
                SELECT (expires_at - made_at)::text FROM core.access_grant
                WHERE purpose = 'UPLOAD' AND ended_at IS NULL\
                """))
        .isEqualTo("60 days");
    assertEnded(old);
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(address);
          assertThat(SentEmails.tokenIn(email)).isNotEqualTo(old.token());
        });
    assertThat(history().subList(history().size() - 2, history().size()))
        .satisfies(entries -> {
          assertThat(entries.get(0)).startsWith("SENDING_STARTED PERSON");
          assertThat(entries.get(1))
              .startsWith("REQUEST_STATUS_CHANGED JOB")
              .contains("\"SENT\"", "\"REFUSED\"");
        });
  }

  private static void assertEnded(Opened link) {
    link.reopen().then().statusCode(200).body("state", equalTo("ENDED"));
    assertRefused(link.post("/resume", Map.of("reopen", true)), 403, "link-refused");
    assertRefused(link.post("/request", null), 401, "not-signed-in");
  }

  @Test
  void undoLeavesItRefused() {
    answered("CANNOT_SEND");
    sendAgain(version()).then().statusCode(204);
    postIn(session, path("undo"), Map.of("pressedBy", staff.email(), "version", version()))
        .then()
        .statusCode(204);
    afterTheSeconds();
    assertThat(status()).isEqualTo("REFUSED");
    assertThat(history()).noneMatch(entry -> entry.contains("\"SENT\""));
    sendAgain(version()).then().statusCode(204);
    afterTheSeconds();
    assertThat(status()).isEqualTo("SENT");
  }

  /** The conditions of the first time, but for two: how old the signature is, and the product. */
  static Stream<List<String>> conditions() {
    return SendRequestTest.conditions().stream()
        .filter(one -> !List.of("SIGNATURE_TOO_OLD", "PRODUCT_OFF").contains(one.get(1)));
  }

  @ParameterizedTest
  @MethodSource("conditions")
  void whatIsMissingIsAskedAgainWhenSomebodyPresses(List<String> condition) {
    answered("CANNOT_SEND");
    var version = version();
    helper.asAdministrator(condition.get(0).formatted(opened.request()));
    clock.forward(Duration.ofSeconds(5));
    if (!List.of("ADDRESS_CHANGED", "PRACTICE_SUSPENDED").contains(condition.get(1))) {
      assertThat(page().getList("sending.missing")).containsExactly(condition.get(1));
    }
    var before = everything();
    var isConflict = List.of("request-not-ready", "address-changed").contains(condition.get(2));
    assertRefused(sendAgain(version), isConflict ? 409 : 403, condition.get(2));
    assertThat(everything()).isEqualTo(before);
  }

  @ParameterizedTest
  @MethodSource("conditions")
  void whatIsMissingIsAskedAgainWhenItLeaves(List<String> condition) {
    answered("NOT_A_PATIENT");
    emails.sendDue();
    SentEmails.clear();
    sendAgain(version()).then().statusCode(204);
    clock.forward(Duration.ofSeconds(5));
    helper.asAdministrator(condition.get(0).formatted(opened.request()));
    clock.forward(Duration.ofSeconds(5));
    sendings.runDue();
    emails.sendDue();
    assertThat(status()).isEqualTo("REFUSED");
    assertThat(SentEmails.all()).isEmpty();
    assertThat(history().getLast())
        .isEqualTo("SENDING_STOPPED JOB {\"REASON\": \"%s\"}".formatted(condition.get(1)));
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    assertThat(page().getString("sending.notSent")).isEqualTo(condition.get(1));
    assertEnded(opened);
  }

  /** What somebody chose for a sending that can be undone says nothing about the one that left. */
  @Test
  void whetherTheLastOneWasUrgentStaysTrue() {
    answered("CANNOT_SEND");
    assertThat(page().getBoolean("sent.urgent")).isTrue();
    sendAgain(version()).then().statusCode(204);
    assertThat(page().getBoolean("sent.urgent")).isTrue();
    postIn(session, path("undo"), Map.of("pressedBy", staff.email(), "version", version()))
        .then()
        .statusCode(204);
    assertThat(page().getBoolean("sent.urgent")).isTrue();
    // Neither does one that couldn't leave.
    sendAgain(version()).then().statusCode(204);
    helper.asAdministrator(
        "UPDATE core.person SET removed_at = now(), set_up_at = NULL WHERE id = '%s'"
            .formatted(staff.id()));
    afterTheSeconds();
    staff = practices.person(practice, "PRACTICE_ADMIN");
    session = practices.sessionOf(staff);
    assertThat(page().getString("sending.notSent")).isEqualTo("SENDER_LEFT");
    assertThat(page().getBoolean("sent.urgent")).isTrue();
    sendAgain(version()).then().statusCode(204);
    afterTheSeconds();
    assertThat(status()).isEqualTo("SENT");
    assertThat(page().getBoolean("sent.urgent")).isFalse();
  }

  /** It counts from the signature to the first sending, and that was in time (D-47). */
  @Test
  void theTimeToSendIsNoLimitForSendingAgain() {
    answered("CANNOT_SEND");
    helper.asAdministrator(
        "UPDATE transfers.request SET send_by = '%s'"
            .formatted(clock.instant().minus(Duration.ofSeconds(1))));
    assertThat(page().getList("sending.missing")).isEmpty();
    sendAgain(version()).then().statusCode(204);
    afterTheSeconds();
    assertThat(status()).isEqualTo("SENT");
  }

  @Test
  void itCannotBeSentAgainAndUndoneForEver() {
    answered("CANNOT_SEND");
    for (var round = 0; round < 20; round++) {
      sendAgain(version()).then().statusCode(204);
      clock.forward(Duration.ofSeconds(1));
      postIn(session, path("undo"), Map.of("pressedBy", staff.email(), "version", version()))
          .then()
          .statusCode(204);
    }
    var version = version();
    var before = everything();
    assertRefused(sendAgain(version), 429, "sending-limit");
    assertThat(everything()).isEqualTo(before);
    assertThat(status()).isEqualTo("REFUSED");
  }

  /** What is open goes on without the product, and the first time doesn't. */
  @Test
  void withTransfersOffARefusedOneStillGoesAgain() {
    answered("CANNOT_SEND");
    practices.switchOff(practice);
    assertThat(page().getList("sending.missing")).isEmpty();
    sendAgain(version()).then().statusCode(204);
    afterTheSeconds();
    assertThat(status()).isEqualTo("SENT");
  }

  /** An old page can't take the one for the other. */
  @Test
  void theFirstTimeAndAgainAreNotTheSame() {
    answered("CANNOT_SEND");
    var before = everything();
    assertRefused(send("send", version()), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void beforeARefusalNothingGoesAgain() {
    assertRefused(sendAgain(1), 409, "request-sent");
    answered("NEEDS_HELP");
    assertRefused(sendAgain(1), 409, "request-sent");
    assertThat(page().getString("sending")).isNull();
  }

  @Test
  void whoeverPressedMustStillBeThere() {
    answered("CANNOT_SEND");
    sendAgain(version()).then().statusCode(204);
    helper.asAdministrator(
        "UPDATE core.person SET removed_at = now(), set_up_at = NULL WHERE id = '%s'"
            .formatted(staff.id()));
    afterTheSeconds();
    assertThat(status()).isEqualTo("REFUSED");
    assertThat(history().getLast()).contains("SENDER_LEFT");
  }

  /** The Patient check ended because of the answer, and Staff made a new one. */
  @Test
  void afterANewPatientCheckItGoesAgain() {
    answered("NOT_A_PATIENT");
    var pack = "/api/staff/practices/%s/signing-packs/%s/patient-check";
    var checks = pack.formatted(practice.id(), practice.signingPack());
    postIn(session, checks + "/withdraw", Map.of("withdrawnBy", staff.email(), "version", 1))
        .then()
        .statusCode(200);
    assertRefused(sendAgain(version()), 409, "request-not-ready");
    var packVersion =
        Integer.parseInt(
            one(
                "SELECT version FROM transfers.signing_pack WHERE id = '%s'"
                    .formatted(practice.signingPack())));
    postIn(
            session,
            checks,
            Map.of(
                "recordedBy",
                staff.email(),
                "packVersion",
                packVersion,
                "version",
                2,
                "kind",
                "PHOTO_ID_IN_PERSON"))
        .then()
        .statusCode(200);
    sendAgain(version()).then().statusCode(204);
    afterTheSeconds();
    assertThat(status()).isEqualTo("SENT");
  }

  // OTHER_CLINIC

  /** The Patient signs for the new clinic. What the first one refused stays as it is until then. */
  @Test
  void anotherClinicIsAskedWithASignatureOfItsOwn() {
    answered("NOT_A_PATIENT");
    var other =
        one(
            """
            INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
              needs_approval)
            VALUES (gen_random_uuid(), 'Zebra Surgery', 'Lithgow', 'NSW', '0255505050',
              'https://listing.example/z', false) RETURNING id\
            """);
    practices.confirmAddress(practice, UUID.fromString(other));
    var made =
        postIn(
            session,
            "/api/staff/practices/%s/signing-packs".formatted(practice.id()),
            Map.of(
                "form",
                UUID.randomUUID(),
                "typedBy",
                staff.email(),
                "details",
                Map.of(
                    "name",
                    OpenedRequests.PATIENT,
                    "dateOfBirth",
                    "23/4/1961",
                    "email",
                    OpenedRequests.EMAIL,
                    "someoneElseSigns",
                    false),
                "oldPractices",
                List.of(other),
                "shown",
                List.of()));
    made.then().statusCode(200);
    var pack = UUID.fromString(made.jsonPath().getString("id"));
    assertThat(pack).isNotEqualTo(practice.signingPack());
    var ofNew = "SELECT status FROM transfers.request WHERE pack_id = '%s'".formatted(pack);
    assertThat(one(ofNew)).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(status()).isEqualTo("REFUSED");

    requests.sign(practice.withPack(pack), How.DRAWN);
    assertThat(one(ofNew)).isEqualTo("READY_TO_SEND");
    // Each signature names only the clinic that it is for.
    assertThat(
            helper.asAdministrator(
                "SELECT pack_id || ' ' || entry_id FROM transfers.signed_recipient"))
        .containsExactlyInAnyOrder(
            practice.signingPack() + " " + CLINIC.entry(), pack + " " + other);
    assertThat(status()).isEqualTo("REFUSED");
    close("REFUSED").then().statusCode(204);
    assertThat(status()).isEqualTo("CLOSED");
    assertThat(one(ofNew)).isEqualTo("READY_TO_SEND");
  }

  // The History

  /** Each thing that Staff do after an answer stands there with its time. */
  @Test
  void theHistoryHasTheTimeOfEverythingThatStaffDid() {
    answered("NEEDS_HELP");
    clock.forward(Duration.ofMinutes(1));
    resume(newest()).then().statusCode(204);
    assertNewest("REQUEST_STATUS_CHANGED", clock.instant());

    answered("CANNOT_SEND");
    clock.forward(Duration.ofMinutes(1));
    sendAgain(version()).then().statusCode(204);
    assertNewest("SENDING_STARTED", clock.instant());
    postIn(session, path("undo"), Map.of("pressedBy", staff.email(), "version", version()))
        .then()
        .statusCode(204);

    clock.forward(Duration.ofMinutes(1));
    close("REFUSED").then().statusCode(204);
    assertNewest("REQUEST_STATUS_CHANGED", clock.instant());
  }

  private void assertNewest(String event, Instant at) {
    clock.forward(Duration.ofMinutes(1));
    var page = page();
    assertThat(page.getString("history[0].event")).isEqualTo(event);
    assertThat(page.getString("history[0].at")).isEqualTo(at.toString());
  }

  private EmailWorker workerWith(EmailSender sender) {
    var none =
        new EmailReports() {
          @Override
          public List<Report> next() {
            return List.of();
          }

          @Override
          public void remove(Report report) {}
        };
    return new EmailWorker(
        transactions, outbox, sender, none, from, uploadLinks, modules, gate, clock);
  }

  /**
   * A worker has the news of an answer when Staff see the answer itself, and the provider doesn't
   * take it. The next try would call them to nothing.
   */
  @ParameterizedTest
  @CsvSource({"resume, NEEDS_HELP", "withdraw, NEEDS_HELP", "close, CANNOT_SEND"})
  void theNewsOfAnAnswerIsAskedAgainBeforeTheNextTry(String what, String kind) {
    answered(kind);
    var asked = new AtomicInteger();
    EmailSender slow =
        email -> {
          // The Patient hears beside it that there is a problem.
          if (email.to().equals(OpenedRequests.EMAIL)) {
            return recording.send(email);
          }
          if (asked.incrementAndGet() == 1) {
            var shown = status();
            (switch (what) {
                  case "resume" -> resume(newest());
                  case "withdraw" -> withdraw(shown);
                  default -> close(shown);
                })
                .then()
                .statusCode(204);
          }
          throw new TemporarilyUnavailableException("invented");
        };
    workerWith(slow).sendDue();
    assertThat(asked).hasValue(1);
    for (var minutes = 0; minutes < 60; minutes += 15) {
      clock.forward(Duration.ofMinutes(15));
      emails.sendDue();
    }
    // The Old Practice and the Patient hear of an end, each once.
    assertThat(SentEmails.all()).hasSize(what.equals("resume") ? 0 : 2);
    assertThat(people.others())
        .extracting(EmailSender.Email::subject)
        .allMatch(subject -> subject.endsWith(" has ended"))
        .hasSize(what.equals("resume") ? 0 : 1);
    assertThat(one("SELECT count(*) FROM core.email WHERE template = 'REQUEST_ANSWERED'"))
        .isEqualTo("0");
  }

  /** While Staff are still needed, the same news is tried again, and arrives. */
  @Test
  void theNewsOfAnAnswerThatCountsIsTriedAgain() {
    answered("NEEDS_HELP");
    workerWith(
            _ -> {
              throw new TemporarilyUnavailableException("invented");
            })
        .sendDue();
    clock.forward(Duration.ofMinutes(1));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
  }

  // Close and withdraw

  private Response close(String shown) {
    var body = new HashMap<String, Object>();
    body.put("status", shown);
    body.put("since", helper.sinceOf(opened.request()));
    body.put("telling", "EMAIL");
    body.put("pressedBy", staff.email());
    body.put("choice", "NOT_NEEDED");
    return postIn(session, path("close"), body);
  }

  private Response withdraw(String shown) {
    return postIn(
        session,
        path("withdraw"),
        Map.of(
            "status",
            shown,
            "since",
            helper.sinceOf(opened.request()),
            "telling",
            "EMAIL",
            "pressedBy",
            staff.email()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRefusedOneCanBeClosedOrWithdrawn(boolean isClosed) {
    answered("CANNOT_SEND");
    // Also while it is about to leave again.
    sendAgain(version()).then().statusCode(204);
    (isClosed ? close("REFUSED") : withdraw("REFUSED")).then().statusCode(204);
    afterTheSeconds();
    emails.sendDue();
    assertThat(status()).isEqualTo("CLOSED");
    // The first email had left, so the Old Practice hears of the end, and of nothing else. The
    // Patient has one about the problem or about the withdrawal.
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(people.left()).hasSize(1);
    assertThat(people.others())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(address);
          assertThat(email.subject()).endsWith(" has ended");
        });
    assertRefused(sendAgain(1), 409, "request-ended");
    assertThat(page().getList("answers")).hasSize(1);
    assertThat(page().getString("stop")).isNull();
    opened.reopen().then().statusCode(200).body("state", equalTo("STOPPED"));
  }

  @Test
  void whatAsksForHelpCanEndToo() {
    answered("NEEDS_HELP");
    assertThat(page().getString("stop.telling")).isEqualTo("EMAIL");
    close("CANNOT_UPLOAD").then().statusCode(204);
    assertThat(status()).isEqualTo("CLOSED");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void sendingAgainAndClosingAtTheSameMoment(boolean isSendFirst) throws Exception {
    answered("CANNOT_SEND");
    var version = version();
    Callable<Response> send = () -> sendAgain(version);
    Callable<Response> close = () -> close("REFUSED");
    var done =
        isSendFirst ? helper.whileLocked(HOLD, send, close) : helper.whileLocked(HOLD, close, send);
    done.get(isSendFirst ? 1 : 0).get().then().statusCode(204);
    assertThat(done.get(isSendFirst ? 0 : 1).get().statusCode()).isEqualTo(isSendFirst ? 204 : 409);
    afterTheSeconds();
    assertThat(status()).isEqualTo("CLOSED");
  }

  // USB_OFF

  /** One setting for both places, and the same words in both. */
  @Test
  void theSettingCountsForTheEmailAndForThePage() throws Exception {
    var words =
        new ObjectMapper()
            .readTree(Files.readString(Path.of("../secure-app/src/i18n/en-AU.json")))
            .at("/link/request/noUsb")
            .asString();
    assertThat(words).isEqualTo(USB);
    for (var isOn : List.of(true, false, true)) {
      refuseUsbSticks(isOn);
      // The page changes at once.
      opened.post("/request", null).then().statusCode(200).body("usbRefused", equalTo(isOn));
    }
    // It goes four times on one day here.
    helper.asAdministrator("INSERT INTO core.setting VALUES ('request.sent-per-day', 4)");
    for (var isOn : List.of(true, false, true)) {
      refuseUsbSticks(isOn);
      assertThat(emailSentWith()).as("With the setting " + isOn).isEqualTo(isOn);
    }
  }

  private void refuseUsbSticks(boolean isOn) {
    var admin = practices.person(practice, "PRACTICE_ADMIN");
    var settings = "/api/staff/practices/%s/settings".formatted(practice.id());
    var now =
        SignInHelper.getIn(practices.sessionOf(admin), settings)
            .jsonPath()
            .getMap("settings.find { it.setting == 'NO_USB_STICKS' }");
    postIn(
            practices.sessionOf(admin),
            settings,
            Map.of(
                "setting",
                "NO_USB_STICKS",
                "value",
                isOn ? 1 : 2,
                "seenValue",
                now.get("value"),
                "seenSource",
                now.get("source"),
                "pressedBy",
                admin.email()))
        .then()
        .statusCode(200);
  }

  /** Whether the email of a Request that goes again now has the sentence. */
  private boolean emailSentWith() {
    // The rows of the status table aren't what this is about.
    helper.asAdministrator("ALTER TABLE transfers.request DISABLE TRIGGER check_status");
    try {
      helper.asAdministrator("UPDATE transfers.request SET status = 'REFUSED'");
    } finally {
      helper.asAdministrator("ALTER TABLE transfers.request ENABLE TRIGGER check_status");
    }
    sendAgain(version()).then().statusCode(204);
    afterTheSeconds();
    SentEmails.clear();
    emails.sendDue();
    var text = SentEmails.all().getLast().text();
    assertThat(text).contains("You can upload the record with this link.");
    remember(SentEmails.tokenIn(SentEmails.all().getLast()));
    if (!text.contains(USB)) {
      assertThat(text).doesNotContain("USB");
    }
    return text.contains(USB);
  }
}
