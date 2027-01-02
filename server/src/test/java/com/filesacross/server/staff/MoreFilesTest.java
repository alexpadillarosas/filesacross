package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.ReceivedFiles.CLINIC;
import static com.filesacross.server.testing.SignInHelper.LINK_VISIT;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.ReceivedFiles;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.DeliveryWork;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.Reminders;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Something is missing, and somebody asks the Old Practice for more files on the same Request
 * (Story 4.9, FR-26).
 */
@ServerTest
class MoreFilesTest {

  /** As Staff write it. The Patient is named in it, and nobody may find that elsewhere. */
  private static final String MESSAGE =
      remember(
          "Page 2 of Zoë's invented referral, 3 March 2019.\n\nAnd <b>the blood test</b> \uD83E\uDE78");

  private static final String DROP = "\uD83E\uDE78";

  private static final String ASKED = "MORE_FILES_ASKED";
  private static final String STATUS = "REQUEST_STATUS_CHANGED";
  private static final String FIRST_WORDS = "A patient who has moved to our practice has asked";
  private static final String MORE_WORDS =
      "We need more files for our signed request for a patient's records. What we need is on the"
          + " page behind this link:";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestSender sender;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject ReceivedFiles all;
  @Inject EmailWorker emails;
  @Inject Reminders reminders;
  @Inject DeliveryWork deliveries;
  @Inject LinkDeadlines deadlines;
  @Inject Sendings sendings;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;

  @BeforeEach
  void anOpenedRequest() {
    all.begin();
  }

  @AfterEach
  void nobodyAndNoFileIsNamed() {
    all.end();
  }

  private static void assertRefused(Response answer, int status, String code) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(status);
    answer.then().body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain("referral", "Zoë");
  }

  private static void assertDone(Response answer) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(204);
  }

  private String path() {
    return all.path(all.practice(), all.opened().request(), "more-files");
  }

  /** What a page sends that was loaded just now. */
  private Map<String, Object> form() {
    return form(MESSAGE);
  }

  private Map<String, Object> form(String message) {
    var body = new HashMap<String, Object>();
    body.put("pressedBy", all.admin().email());
    body.put("press", UUID.randomUUID());
    body.put("status", all.status());
    body.put("since", helper.sinceOf(all.opened().request()));
    helper
        .asAdministrator(
            """
            SELECT id FROM transfers.files_asked WHERE request_id = '%s'
            ORDER BY after_round DESC, asked_at DESC, id DESC LIMIT 1\
            """
                .formatted(all.opened().request()))
        .forEach(asked -> body.put("asked", asked));
    helper
        .asAdministrator(
            """
            SELECT id FROM transfers.delivery WHERE request_id = '%s' AND released_at IS NOT NULL
            ORDER BY round DESC LIMIT 1\
            """
                .formatted(all.opened().request()))
        .forEach(newest -> body.put("newest", newest));
    body.put("address", all.address());
    body.put("message", message);
    return body;
  }

  private Response ask(Map<String, Object> body) {
    return postIn(all.session(), path(), body);
  }

  /** Everything that a refusal could change. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.files_asked t
        UNION ALL SELECT t::text FROM transfers.delivery t
        UNION ALL SELECT t::text FROM core.incoming_file t
        UNION ALL SELECT t::text FROM transfers.request_sending t
        UNION ALL SELECT t::text FROM core.access_grant t
        UNION ALL SELECT t::text FROM core.visitor_session t
        UNION ALL SELECT t::text FROM core.email t
        UNION ALL SELECT t::text FROM core.outside_entry t ORDER BY 1\
        """);
  }

  private void assertChangesNothing(Map<String, Object> body, int status, String code) {
    var before = everything();
    assertRefused(ask(body), status, code);
    assertThat(everything()).isEqualTo(before);
  }

  /** The emails about what came have left, so that only the new one waits. */
  private void sendWhatWaits() {
    emails.sendDue();
    SentEmails.clear();
  }

  /** It is asked for, and the Old Practice has the new link open. */
  private Opened askAndOpen() {
    sendWhatWaits();
    assertDone(ask(form()));
    return openNewest();
  }

  private Opened openNewest() {
    var link =
        all.one(
            """
            SELECT id FROM core.access_grant WHERE purpose = 'UPLOAD' AND subject_id = '%s'
              AND ended_at IS NULL\
            """
                .formatted(all.opened().request()));
    assertThat(link).isNotEqualTo(all.opened().link());
    return requests.openNewest(all.opened());
  }

  private String grants(String column) {
    return String.join(
        " ",
        helper.asAdministrator(
            """
            SELECT %s FROM core.access_grant WHERE purpose = 'UPLOAD' AND subject_id = '%s'
            ORDER BY made_at, id\
            """
                .formatted(column, all.opened().request())));
  }

  private String timesAsked() {
    return all.count("transfers.files_asked");
  }

  private String lockOfRequest() {
    return "SELECT id FROM transfers.request WHERE id = '%s' FOR UPDATE"
        .formatted(all.opened().request());
  }

  private void end(ClosedReason why) {
    transactions.run(
        PracticeScope.of(all.practice().id()),
        connection -> {
          var request = UUID.fromString(all.opened().request());
          lifecycle.change(connection, Actor.VISITOR, request, Status.CLOSED, why);
          return null;
        });
  }

  private static void refuse(Opened by) {
    by.post(
            "/answer",
            Map.of("kind", "CANNOT_SEND", "reason", "Invented", "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
  }

  /** Nothing is deleted before the practice was warned twice. */
  private void endTimeOf(List<String> files) {
    var end = all.endOf(files.getFirst());
    for (var before : List.of(Duration.ofDays(7), Duration.ofHours(26), Duration.ofSeconds(1))) {
      all.workAt(end.minus(before));
    }
    assertThat(files).allSatisfy(file -> assertThat(all.stateOf(file)).isEqualTo("PASSED"));
    all.workAt(end);
  }

  private void bring(Status to, List<String> files) {
    if (to == Status.COMPLETE) {
      all.confirm(files).then().statusCode(204);
    } else if (to == Status.NOT_COLLECTED) {
      endTimeOf(files);
      all.signInAgain();
    }
    assertThat(all.status()).isEqualTo(to.name());
  }

  // ASK

  @ParameterizedTest
  @EnumSource(names = {"RECEIVED", "NOT_COLLECTED", "COMPLETE"})
  void itGoesBackToSentWithANewLink(Status from) {
    bring(from, all.downloaded(1));
    sendWhatWaits();
    clock.forward(Duration.ofMinutes(1));
    var page = all.page();
    assertThat(page.getString("moreFiles.address")).isEqualTo(all.address());
    assertThat(page.getList("moreFiles.missing")).isEmpty();
    var body = form();
    assertThat(page.getString("moreFiles.newest")).isEqualTo(body.get("newest"));
    helper.asAdministrator("TRUNCATE core.history");
    assertDone(ask(body));

    assertThat(all.status()).isEqualTo("SENT");
    assertThat(grants("ended_at IS NULL")).isEqualTo("f t");
    assertThat(
            all.one(
                "SELECT made_by FROM core.access_grant WHERE purpose = 'UPLOAD' AND ended_at IS NULL"
                    + " AND subject_id = '%s'".formatted(all.opened().request())))
        .isEqualTo(all.admin().id().toString());
    // As long as the first one, by the clock on the wall.
    assertThat(
            helper.asAdministrator(
                """
                SELECT DISTINCT (expires_at AT TIME ZONE 'Australia/Sydney')
                  - (made_at AT TIME ZONE 'Australia/Sydney') FROM core.access_grant
                WHERE purpose = 'UPLOAD' AND subject_id = '%s'\
                """
                    .formatted(all.opened().request())))
        .hasSize(1);
    assertThat(all.history(ASKED)).singleElement().asString().startsWith(ASKED + " PERSON");
    assertThat(all.history(STATUS))
        .singleElement()
        .asString()
        .contains("PERSON", '"' + from.name() + '"', "\"SENT\"");
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(all.address());
          assertThat(email.text()).contains(MORE_WORDS).doesNotContain(FIRST_WORDS);
          assertThat(SentEmails.tokenIn(email)).isNotEqualTo(all.opened().token());
        });

    var shown = all.page();
    assertThat(shown.getMap("moreFiles")).isNull();
    assertThat(shown.getList("askedFiles.message")).isEqualTo(List.of(MESSAGE));
    assertThat(shown.getList("askedFiles.open")).isEqualTo(List.of(true));
    // So a page without an answer finds its own, whatever became of the words.
    assertThat(shown.getString("askedFiles[0].press")).isEqualTo(body.get("press").toString());
    assertThat(shown.getString("askedFiles[0].by")).isNotBlank();
    assertThat(shown.getList("history.event", String.class)).contains(ASKED);
    helper.asAdministrator("UPDATE core.person SET name = NULL");
    assertThat(all.page().getMap("askedFiles[0]"))
        .containsEntry("message", MESSAGE)
        .doesNotContainKey("by");
  }

  /** Each thing that it writes down. A fault in any of them undoes all of it. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "transfers.files_asked | INSERT | true",
        "core.history | INSERT | NEW.type = 'MORE_FILES_ASKED'",
        "core.history | INSERT | NEW.type = 'REQUEST_STATUS_CHANGED'",
        "transfers.request | UPDATE | NEW.status = 'SENT'",
        "core.access_grant | INSERT | true",
        "core.email | INSERT | NEW.template = 'REQUEST'"
      })
  void aFaultUndoesAllOfIt(String table, String change, String when) {
    all.receive(1);
    sendWhatWaits();
    var body = form();
    all.fail(table, change, when);
    var before = everything();
    assertThat(ask(body).statusCode()).isGreaterThanOrEqualTo(500);
    assertThat(everything()).isEqualTo(before);
    all.failNoMore();
    assertDone(ask(body));
    assertThat(timesAsked()).isEqualTo("1");
  }

  // EMPTY

  @Test
  void whatIsMissingMustBeWritten() {
    all.receive(1);
    for (var nothing : List.of("", "  \n\t ", "\u200B\u00A0")) {
      assertChangesNothing(form(nothing), 422, "message-missing");
    }
    assertChangesNothing(form(null), 422, "message-missing");
    for (var length : new int[] {1001, 5000, 20_000}) {
      assertChangesNothing(form("a".repeat(length)), 422, "message-too-long");
    }
    assertChangesNothing(form(DROP.repeat(1001)), 422, "message-too-long");
  }

  /** Signs, and not their halves. What stands around them isn't counted. */
  @Test
  void aThousandSignsAreEnough() {
    all.receive(1);
    assertDone(ask(form("\n  " + DROP.repeat(1000) + "  \n")));
    assertThat(all.one("SELECT length(message) FROM transfers.files_asked")).isEqualTo("1000");
  }

  // OLD_FILES, EXPIRES, ROUND_EXPIRES, SECOND_NO

  /** Each way that the new link can go or end. What is here stays until its own time is over. */
  @ParameterizedTest
  @ValueSource(strings = {"SENT", "OPENED", "REFUSED", "EXPIRED", "CLOSED", "BEING_CHECKED"})
  void theFilesThatAreHereKeepTheirOwnEnd(String what) {
    var files = all.receive(2);
    var end = all.endOf(files.getFirst());
    clock.forward(Duration.ofMinutes(1));
    if (what.equals("SENT")) {
      sendWhatWaits();
      assertDone(ask(form()));
    } else {
      var again = askAndOpen();
      switch (what) {
        case "REFUSED" -> refuse(again);
        case "EXPIRED" -> end(ClosedReason.EXPIRED);
        case "CLOSED" -> end(ClosedReason.CLOSED_BY_STAFF);
        case "BEING_CHECKED" ->
            TestSender.send(again, sender.upload(again, "1 " + ReceivedFiles.NAME))
                .then()
                .statusCode(200);
        default -> {}
      }
    }
    var status = all.status();
    assertThat(status).isEqualTo(what.equals("EXPIRED") ? "CLOSED" : what);
    assertThat(files).allSatisfy(file -> assertThat(all.stateOf(file)).isEqualTo("PASSED"));
    assertThat(all.endOf(files.getFirst())).isEqualTo(end);
    all.download(files.getFirst()).then().statusCode(200);
    assertThat(all.page().getList("rounds.round", Integer.class)).containsExactly(1);

    endTimeOf(files);
    assertThat(files).allSatisfy(file -> assertThat(all.stateOf(file)).isIn("REMOVING", ""));
    // The end of the older files says nothing about what is asked for now.
    assertThat(all.status()).isNotIn("NOT_COLLECTED", "RECEIVED", "COMPLETE");
  }

  /** ROUND_EXPIRES: nobody answers, so the job closes it, and not what came before. */
  @Test
  void whenNothingComesItClosesAndTheFirstFilesStay() {
    // Less than the files have.
    helper.asAdministrator(
        "INSERT INTO core.practice_setting (practice_id, key, value) VALUES ('%s', 'upload-link.length', 14)"
            .formatted(all.practice().id()));
    var files = all.receive(1);
    clock.forward(Duration.ofMinutes(1));
    sendWhatWaits();
    assertDone(ask(form()));
    emails.sendDue();
    clock.forward(Duration.ofDays(14));
    deadlines.run(
        PracticeScope.of(all.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
    assertThat(all.status()).isEqualTo("CLOSED");
    all.signInAgain();
    assertThat(all.page().getString("closedReason")).isEqualTo("EXPIRED");
    all.download(files.getFirst()).then().statusCode(200);
  }

  /** REOPENED: what was missing is still missing. */
  @Test
  void openedAgainAfterItsEndItStillSaysWhatIsMissing() {
    all.receive(1);
    clock.forward(Duration.ofMinutes(1));
    askAndOpen();
    end(ClosedReason.EXPIRED);
    var own =
        "/api/staff/practices/%s/requests/%s/"
            .formatted(all.practice().id(), all.opened().request());
    var closed = all.page();
    postIn(
            all.session(),
            own + "reopen",
            Map.of("pressedBy", all.admin().email(), "since", closed.getString("since")))
        .then()
        .statusCode(204);
    var page = all.page();
    assertThat(page.getList("askedFiles.open")).isEqualTo(List.of(true));
    sendWhatWaits();
    postIn(
            all.session(),
            own + "send",
            Map.of(
                "pressedBy",
                all.admin().email(),
                "address",
                all.address(),
                "urgent",
                false,
                "version",
                page.getInt("sending.version")))
        .then()
        .statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    emails.sendDue();
    var email = SentEmails.all().getLast();
    assertThat(email.text()).contains(MORE_WORDS);
    requests
        .openFrom(all.opened(), email)
        .post("/request", null)
        .then()
        .statusCode(200)
        .body("asked.message", equalTo(MESSAGE));
  }

  /** Sixty days by the calendar, also when one of them has an hour more. */
  @Test
  void theNewLinkWorksForTheWholeTimeByTheCalendar() {
    all.receive(1);
    clock.stopAt(ReceivedFiles.moment("2027-02-20T12:00"));
    all.signInAgain();
    assertDone(ask(form()));
    assertThat(
            Instant.parse(
                all.one(
                    """
                    SELECT to_char(expires_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"')
                    FROM core.access_grant WHERE ended_at IS NULL AND subject_id = '%s'\
                    """
                        .formatted(all.opened().request()))))
        .isEqualTo(ReceivedFiles.moment("2027-04-21T12:00"));
  }

  /** What the page says about closing it for good is about the moment when the new link ends. */
  @ParameterizedTest
  @CsvSource({"2027-01-20, true", "2026-12-20, true", "2027-02-22, true", "2027-02-23, false"})
  void itSaysWhenNobodyCanOpenItAgain(String sendBy, boolean isLastTime) {
    all.receive(1);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET send_by = '%s' WHERE id = '%s'\
        """
            .formatted(ReceivedFiles.moment(sendBy + "T00:00"), all.opened().request()));
    assertThat(all.page().getBoolean("moreFiles.lastTime")).isEqualTo(isLastTime);
    askAndOpen();
    clock.stopAt(ReceivedFiles.moment("2027-02-22T12:00"));
    end(ClosedReason.EXPIRED);
    all.signInAgain();
    assertThat("SIGNATURE_TOO_OLD".equals(all.page().getString("reopening.why")))
        .isEqualTo(isLastTime);
  }

  // ALL_ROUNDS, NEW_FILES

  /** From the first file to Complete, each with its own receipt, and no second signature. */
  @Test
  void aSecondRoundCompletesTheSameRequest() {
    var first = all.receive(1);
    clock.forward(Duration.ofDays(1));
    all.signInAgain();
    var signed = all.count("transfers.signed_form");
    var second = all.receive(askAndOpen(), 2);
    var page = all.page();
    assertThat(page.getList("rounds.round", Integer.class)).containsExactly(2, 1);
    assertThat(page.getList("askedFiles.open")).isEqualTo(List.of(false));
    // The sender called only the first one the whole Record.
    assertThat(page.getList("rounds.forMore")).isEqualTo(List.of(true, false));
    assertThat(page.getString("rounds[0].files[0].savedAs")).contains("-round2-1");
    assertThat(all.endOf(second.getFirst())).isAfter(all.endOf(first.getFirst()));

    var files = List.of(second.get(0), second.get(1), first.getFirst());
    second.forEach(file -> all.download(file).then().statusCode(200));
    assertRefused(all.confirm(files), 409, "files-not-downloaded");
    assertRefused(all.confirm(second), 409, "files-changed");
    all.download(first.getFirst()).then().statusCode(200);
    all.confirm(files).then().statusCode(204);
    assertThat(all.status()).isEqualTo("COMPLETE");
    assertThat(all.count("transfers.receipt WHERE kind = 'DELIVERY'")).isEqualTo("1");
    assertThat(all.count("transfers.signed_form")).isEqualTo(signed);

    // And it can go on once more.
    clock.forward(Duration.ofDays(1));
    all.signInAgain();
    assertDone(ask(form()));
    assertThat(all.page().getList("askedFiles.open")).isEqualTo(List.of(true, false));
  }

  /** What was complete gets a second receipt of its own. */
  @Test
  void afterCompleteASecondRoundIsConfirmedLikeTheFirst() {
    bring(Status.COMPLETE, all.downloaded(1));
    clock.forward(Duration.ofDays(1));
    all.signInAgain();
    var files = all.receive(askAndOpen(), 1);
    all.download(files.getFirst()).then().statusCode(200);
    all.confirm(files).then().statusCode(204);
    assertThat(all.status()).isEqualTo("COMPLETE");
    assertThat(all.count("transfers.receipt WHERE kind = 'DELIVERY'")).isEqualTo("2");
  }

  /** The answer was lost, and a colleague asked for more before the same press came again. */
  @Test
  void whatWasConfirmedIsSaidAlsoAfterSomebodyAskedForMore() {
    var files = all.downloaded(1);
    var old = all.press(all.admin(), files);
    all.confirm(old).then().statusCode(204);
    clock.forward(Duration.ofMinutes(1));
    var again = askAndOpen();
    var before = everything();
    all.confirm(old).then().statusCode(204);
    assertThat(everything()).isEqualTo(before);
    var other = new HashMap<>(old);
    other.put("newest", UUID.randomUUID().toString());
    assertRefused(all.confirm(other), 409, "request-changed");

    // That is about the round of then. The next one is confirmed only by somebody who saw it.
    var second = all.receive(again, 1);
    all.confirm(old).then().statusCode(204);
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(all.stateOf(second.getFirst())).isEqualTo("PASSED");
    assertRefused(all.confirm(second), 409, "files-not-downloaded");
    all.download(second.getFirst()).then().statusCode(200);
    all.confirm(second).then().statusCode(204);
    assertThat(all.status()).isEqualTo("COMPLETE");
    assertThat(all.stateOf(second.getFirst())).isNotEqualTo("PASSED");
    assertThat(all.count("transfers.receipt WHERE kind = 'DELIVERY'")).isEqualTo("2");
  }

  /** Two moments can be the same, so the number of the round says which one came first. */
  @Test
  void askedAtTheMomentOfTheReleaseItIsStillOpen() {
    all.receive(1);
    var released = Instant.parse(all.page().getString("rounds[0].receivedAt"));
    clock.stopAt(released);
    sendWhatWaits();
    assertDone(ask(form()));
    assertThat(
            all.one(
                "SELECT a.asked_at = d.released_at FROM transfers.files_asked a"
                    + " JOIN transfers.delivery d USING (request_id)"))
        .isEqualTo("t");
    assertThat(all.page().getList("askedFiles.open")).isEqualTo(List.of(true));
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains(MORE_WORDS));
  }

  // ADDRESS, OTHER_ADDRESS, CHECK_MISSING, PRODUCT_OFF

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "DELETE FROM transfers.patient_check | PATIENT_CHECK | 409 | request-not-ready",
        "DELETE FROM transfers.signed_recipient | NEW_SIGNATURE | 409 | request-not-ready",
        "DELETE FROM transfers.directory_address | ADDRESS | 409 | request-not-ready",
        "UPDATE core.practice SET identity_version = identity_version + 1 | PRACTICE_NOT_CHECKED"
            + " | 403 | practice-not-checked"
      })
  void everyConditionOfASendingIsAskedAgain(String change, String reason, int status, String code) {
    all.receive(1);
    var body = form();
    helper.asAdministrator(change);
    assertThat(all.page().getList("moreFiles.missing")).isEqualTo(List.of(reason));
    assertChangesNothing(body, status, code);
  }

  @Test
  void anAddressThatIsBeingReplacedGetsNothing() {
    all.receive(1);
    var body = form();
    practices.proposeAddress(all.practice(), CLINIC.entry(), remember("other.more@clinic.example"));
    assertThat(all.page().getList("moreFiles.missing")).hasSize(1);
    assertChangesNothing(body, 409, "request-not-ready");
    practices.takeBackAddress(CLINIC.entry());
    assertDone(ask(body));
  }

  @Test
  void onlyTheAddressThatThePageShowedGetsIt() {
    all.receive(1);
    var body = form();
    practices.replaceAddress(all.practice(), CLINIC.entry(), remember("new.more@clinic.example"));
    assertChangesNothing(body, 409, "address-changed");
    body.put("address", all.page().getString("moreFiles.address"));
    sendWhatWaits();
    assertDone(ask(body));
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo("new.more@clinic.example"));
  }

  @Test
  void aSuspendedPracticeAsksNobody() {
    all.receive(1);
    var body = form();
    all.suspend();
    assertChangesNothing(body, 403, "practice-suspended");
    all.endSuspension();
    assertDone(ask(body));
  }

  /** What is under way goes on. One that is complete begins again, and that is something new. */
  @ParameterizedTest
  @EnumSource(names = {"RECEIVED", "NOT_COLLECTED", "COMPLETE"})
  void whileNewRequestsAreStoppedOnlyACompleteOneStays(Status from) {
    bring(from, all.downloaded(1));
    practices.switchOff(all.practice());
    var missing = all.page().getList("moreFiles.missing", String.class);
    if (from == Status.COMPLETE) {
      assertThat(missing).containsExactly("PRODUCT_OFF");
      assertChangesNothing(form(), 403, "product-off");
    } else {
      assertThat(missing).isEmpty();
      assertDone(ask(form()));
    }
  }

  /**
   * CHECK_MISSING: Staff close the other Request of the signature, because they don't believe who
   * it was. Nothing is open any more, and yet the check can be made that asking needs. Only once.
   */
  @Test
  void atCompleteAMissingCheckCanBeMade() {
    bring(Status.COMPLETE, all.downloaded(1));
    var other = all.other().request();
    postIn(
            all.session(),
            all.path(all.practice(), other, "close"),
            Map.of(
                "status",
                all.status(all.other()),
                "since",
                helper.sinceOf(other),
                "telling",
                "EMAIL",
                "pressedBy",
                all.admin().email(),
                "choice",
                "NOT_BELIEVED"))
        .then()
        .statusCode(204);
    var page = all.page();
    assertThat(page.getList("moreFiles.missing")).isEqualTo(List.of("PATIENT_CHECK"));
    assertThat(page.getBoolean("canCheckPatient")).isTrue();
    assertChangesNothing(form(), 409, "request-not-ready");

    check("MATCHED").then().statusCode(200);
    page = all.page();
    assertThat(page.getBoolean("canCheckPatient")).isFalse();
    assertThat(page.getList("moreFiles.missing")).isEmpty();
    assertRefused(check("MATCHED_AGAIN"), 409, "pack-ended");
    assertRefused(
        postIn(
            all.session(),
            packPath("/patient-check/withdraw"),
            Map.of("version", versionOfCheck(), "withdrawnBy", all.admin().email())),
        409,
        "pack-ended");
    assertDone(ask(form()));
  }

  private String packPath(String what) {
    return "/api/staff/practices/%s/signing-packs/%s"
            .formatted(all.practice().id(), all.page().getString("pack"))
        + what;
  }

  private int versionOfCheck() {
    return all.page().getInt("patientCheck.version");
  }

  /** From a page that shows how it is now. */
  private Response check(String kind) {
    var body = new HashMap<String, Object>();
    body.put("recordedBy", all.admin().email());
    body.put("packVersion", all.page().getInt("packVersion"));
    body.put("version", versionOfCheck());
    body.put("kind", kind.equals("MATCHED") ? kind : "PHOTO_ID_IN_PERSON");
    body.put("knownBefore", kind.equals("MATCHED") ? true : null);
    return postIn(all.session(), packPath("/patient-check"), body);
  }

  /** As before "Send". It stops nothing. */
  @Test
  void anotherOpenRequestForTheSamePatientIsShown() {
    all.receive(1);
    assertThat(all.page().getList("moreFiles.others")).isEmpty();
    helper.asAdministrator(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_phone,
            someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
          SELECT '%1$s', p.patient_name, p.date_of_birth, '0455501199', false, gen_random_uuid(),
            p.prepared_by, p.prepared_at, p.practice_id
          FROM transfers.signing_pack p JOIN transfers.request r ON r.pack_id = p.id
          WHERE r.id = '%2$s';
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
            created_at, practice_id)
          SELECT gen_random_uuid(), '%1$s', entry_id, 'RRR-RRR', 'WAITING_FOR_SIGNATURE',
            status_since, created_at, practice_id FROM transfers.request WHERE id = '%2$s'\
        """
            .formatted(UUID.randomUUID(), all.opened().request()));
    assertThat(all.page().getList("moreFiles.others.reference")).isEqualTo(List.of("RRR-RRR"));
    assertDone(ask(form()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"READY_TO_SEND", "SENT", "OPENED", "REFUSED", "BEING_CHECKED", "CLOSED"})
  void nobodyAsksInAnyOtherStatus(String status) {
    all.receive(1);
    var old = form();
    all.setStatus(status);
    assertThat(all.page().getMap("moreFiles")).isNull();
    assertChangesNothing(form(), 409, "request-changed");
    assertChangesNothing(old, 409, "request-changed");
  }

  // TWICE, LOST_ANSWER, NEWER

  @Test
  void theSamePressAsksOnce() {
    all.receive(1);
    sendWhatWaits();
    var body = form();
    assertDone(ask(body));
    var before = everything();
    assertDone(ask(body));
    assertThat(everything()).isEqualTo(before);
    // Also once the new files are here, and never with other words or by somebody else.
    all.receive(openNewest(), 1);
    before = everything();
    assertDone(ask(body));
    assertThat(everything()).isEqualTo(before);
    body.put("message", "Something else");
    assertChangesNothing(body, 409, "request-changed");
    var staff = practices.person(all.practice(), "STAFF");
    body.put("message", MESSAGE);
    body.put("pressedBy", staff.email());
    assertRefused(postIn(practices.sessionOf(staff), path(), body), 409, "request-changed");
  }

  @Test
  void ofTwoPeopleAtOnceOneAsks() throws Exception {
    all.receive(1);
    sendWhatWaits();
    var staff = practices.person(all.practice(), "STAFF");
    var theirs = practices.sessionOf(staff);
    var mine = form();
    var other = form("Another invented page");
    other.put("pressedBy", staff.email());
    var answers =
        helper.whileLocked(
            lockOfRequest(),
            () -> ask(mine).statusCode(),
            () -> postIn(theirs, path(), other).statusCode());
    assertThat(List.of(answers.get(0).get(), answers.get(1).get()))
        .containsExactlyInAnyOrder(204, 409);
    assertThat(timesAsked()).isEqualTo("1");
    assertThat(all.count("core.email WHERE template = 'REQUEST' AND state = 'WAITING'"))
        .isEqualTo("1");
    assertThat(grants("ended_at IS NULL")).isEqualTo("f t");
  }

  /** Whoever comes first wins, and the other one hears that it is no longer as it was. */
  @Test
  void askingAndConfirmingAtOnceIsOneOfThem() throws Exception {
    var files = all.downloaded(1);
    var body = form();
    var press = all.press(all.admin(), files);
    var answers =
        helper.whileLocked(
            lockOfRequest(), () -> ask(body).statusCode(), () -> all.confirm(press).statusCode());
    assertThat(List.of(answers.get(0).get(), answers.get(1).get()))
        .containsExactlyInAnyOrder(204, 409);
    assertThat(all.status() + " " + timesAsked()).isIn("SENT 1", "COMPLETE 0");
  }

  /** Both are statuses in which somebody can ask, and the page said that the files are here. */
  @Test
  void onceTheyAreConfirmedAnOldPageAsksNobody() {
    var files = all.downloaded(1);
    var body = form();
    all.confirm(files).then().statusCode(204);
    assertChangesNothing(body, 409, "request-changed");
    body.put("status", "COMPLETE");
    assertDone(ask(body));
  }

  /** The practice was free, and only the Request was held. Nor do they hear of the press before. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void whoseSessionEndsInTheWaitAsksNobody(boolean wasAsked) throws Exception {
    all.receive(1);
    var body = form();
    if (wasAsked) {
      assertDone(ask(body));
    }
    var before = everything();
    var answer =
        helper.whileOneWaits(
            lockOfRequest(),
            () -> ask(body),
            () -> helper.asAdministrator("DELETE FROM core.session"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void whoeverHasNotSeenTheNewestFilesIsShownThemFirst() {
    all.receive(1);
    var body = form();
    // A colleague asks, and what comes brings the Request back to where this page has it.
    clock.forward(Duration.ofMinutes(1));
    all.receive(askAndOpen(), 1);
    assertChangesNothing(body, 409, "files-changed");
    body.remove("newest");
    assertChangesNothing(body, 409, "files-changed");
    assertDone(ask(form()));
  }

  // LIMIT

  @Test
  void itCountsAsOneOfTheSendingsOfTheDay() {
    all.receive(1);
    // The email of the first sending isn't there any more, so three others are needed.
    for (var round = 0; round < 3; round++) {
      // An address gets only so many codes in an hour.
      clock.forward(Duration.ofMinutes(61));
      all.signInAgain();
      all.receive(askAndOpen(), 1);
    }
    sendWhatWaits();
    var body = form();
    assertChangesNothing(body, 429, "sending-limit");
    var next = Instant.parse(ask(body).jsonPath().getString("nextAt"));
    clock.stopAt(next.minus(Duration.ofSeconds(1)));
    all.signInAgain();
    assertRefused(ask(body), 429, "sending-limit");
    clock.stopAt(next);
    assertDone(ask(body));
  }

  // SECOND_NO, SENT_AGAIN, REMINDED

  @Test
  void sentAgainAfterANoItStillSaysWhatIsMissing() {
    all.receive(1);
    clock.forward(Duration.ofMinutes(1));
    var again = askAndOpen();
    refuse(again);
    assertThat(all.status()).isEqualTo("REFUSED");
    assertThat(all.page().getList("askedFiles.open")).isEqualTo(List.of(true));
    sendWhatWaits();
    requests
        .sendAgain(all.practice(), again, all.address())
        .post("/request", null)
        .then()
        .statusCode(200)
        .body("asked.message", equalTo(MESSAGE));
  }

  @Test
  void toAnotherAddressItHasTheSameWords() {
    all.receive(1);
    clock.forward(Duration.ofMinutes(1));
    var again = askAndOpen();
    var address = remember("third.more@clinic.example");
    practices.replaceAddress(all.practice(), CLINIC.entry(), address);
    sendWhatWaits();
    requests.pressSendAgain(all.practice(), again, address).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains(MORE_WORDS));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "SENT | We asked you for more files for our signed request for a patient's records",
        "OPENED | You have opened our message about more files for a patient's records.",
        "ASKED | You asked us to remind you that we need more files for a patient's records.",
        "TAKEN_BACK | You sent more files for a patient's records and then took them back",
        "REFUSED | Please send those files again."
      })
  void theReminderHasWordsOfItsOwn(String what, String words) {
    all.receive(1);
    clock.forward(Duration.ofMinutes(1));
    sendWhatWaits();
    assertDone(ask(form()));
    if (!what.equals("SENT")) {
      var again = openNewest();
      switch (what) {
        case "ASKED" -> again.post("/reminder", Map.of("day", "4/1/2027")).then().statusCode(200);
        case "TAKEN_BACK" -> {
          sendOne(again);
          again
              .post("/files/cancel", Map.of("sentAt", TestSender.files(again).getString("sent.at")))
              .then()
              .statusCode(200);
        }
        case "REFUSED" -> {
          sender.check(sendOne(again), new Answer.Refused(RefusedWhy.PASSWORD, null));
          deliveries.runDue();
          // Nobody answers what becomes of it.
          clock.forward(Duration.ofDays(3));
          deliveries.runDue();
        }
        default -> {}
      }
      assertThat(all.status()).isEqualTo("OPENED");
    }
    sendWhatWaits();
    var reminded = new ArrayList<Email>();
    for (var day = 4; day < 24 && reminded.isEmpty(); day++) {
      // On each day at the hour at which the practice has them sent.
      var at = ReceivedFiles.moment("2026-12-21T11:00").plus(Duration.ofDays(day));
      if (at.isAfter(clock.instant())) {
        clock.stopAt(at);
        reminders.runDue();
        emails.sendDue();
      }
      ReceivedFiles.sent().stream()
          .filter(email -> email.subject().contains("Reminder: "))
          .forEach(reminded::add);
    }
    assertThat(reminded)
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains(words));
  }

  private String sendOne(Opened by) {
    var file = sender.upload(by, "1 " + ReceivedFiles.NAME);
    TestSender.send(by, file).then().statusCode(200);
    return file;
  }

  // OLD_LINK, and what the new one says

  /**
   * The link ended when its files were received, and only its visit could still hear of that. Once
   * somebody has asked for more, it can't either.
   */
  @Test
  void theOldLinkOpensNothingAnyMore() {
    all.receive(1);
    clock.forward(Duration.ofMinutes(2));
    var old = all.opened();
    old.post("/released", null).then().statusCode(200).body("released", equalTo(true));
    var again = askAndOpen();
    assertHearsNothing(old);
    for (var what : List.of("/request", "/signed-form", "/files", "/active")) {
      assertRefused(old.post(what, null), 401, "not-signed-in");
    }
    assertRefused(
        old.post("/code", Map.of("token", old.token(), "codesSent", 1)), 409, "link-changed");
    assertRefused(old.post("/resume", Map.of("reopen", true)), 403, "link-refused");
    old.reopen().then().statusCode(200).body("state", equalTo("ENDED")).body("visit", nullValue());

    // What the browser remembers of the old one opens nothing of the new one.
    var mixed =
        new Opened(old.asked(), old.request(), again.token(), again.link(), new LinkedHashMap<>());
    old.cookies()
        .forEach(
            (name, value) -> mixed.cookies().put(name.replace(old.link(), again.link()), value));
    assertThat(mixed.cookies()).containsKey(LINK_VISIT + again.link());
    assertRefused(mixed.post("/request", null), 401, "not-signed-in");
    assertRefused(mixed.post("/resume", Map.of("reopen", true)), 403, "link-refused");
  }

  /** Not that anything came before, nor when, nor where it was sent. */
  private static void assertHearsNothing(Opened by) {
    var said = by.post("/released", null);
    said.then()
        .statusCode(200)
        .body("released", equalTo(false))
        .body("at", nullValue())
        .body("address", nullValue());
    assertThat(said.jsonPath().getList("files")).isEmpty();
    assertThat(said.jsonPath().getList("leftOut")).isEmpty();
    assertRefused(
        by.post("/invitation", Map.of("answer", "YES", "wording", "FIRST")), 404, "not-found");
  }

  @Test
  void onlyAfterACodeThePageSaysWhatIsMissingAndNothingOfWhatCame() {
    all.opened().post("/request", null).then().statusCode(200).body("asked", nullValue());
    all.receive(3);
    clock.forward(Duration.ofMinutes(2));
    var again = askAndOpen();
    var stranger =
        new Opened(
            again.asked(), again.request(), again.token(), again.link(), new LinkedHashMap<>());
    var said = stranger.reopen();
    said.then().statusCode(200).body("state", equalTo("WORKS"));
    var refused = stranger.post("/request", null);
    assertRefused(refused, 401, "not-signed-in");
    assertThat(said.asString() + refused.asString())
        .doesNotContain("asked", "referral", "blood", "more");

    var shown = again.post("/request", null);
    shown.then().statusCode(200).body("asked.message", equalTo(MESSAGE));
    assertThat(shown.jsonPath().getString("asked.at")).isNotBlank();
    assertThat(shown.asString()).doesNotContain("invented ending", "round");
    assertThat(TestSender.files(again).getList("files")).isEmpty();
    assertHearsNothing(again);
    // Once its files are on the way, it is still asked for, until the practice has them.
    TestSender.send(again, sender.upload(again, "1 " + ReceivedFiles.NAME)).then().statusCode(200);
    assertHearsNothing(again);
    assertThat(all.page().getList("askedFiles.open")).isEqualTo(List.of(true));
  }

  // The message

  @Test
  void theMessageStandsInOnePlaceAndInNoListSearchOrEmail() {
    all.receive(1);
    clock.forward(Duration.ofMinutes(2));
    refuse(askAndOpen());
    emails.sendDue();
    assertThat(helper.placesOf("invented referral"))
        .containsExactly("transfers.files_asked.message");
    var own = "/api/staff/practices/%s/requests/".formatted(all.practice().id());
    var answers =
        List.of(
            postIn(all.session(), own + "list", Map.of("list", "OPEN")),
            postIn(
                all.session(), own + "search", Map.of("text", "referral", "statuses", List.of())),
            getIn(all.session(), own + "open"));
    for (var answer : answers) {
      answer.then().statusCode(200);
      assertThat(answer.asString()).doesNotContain("referral", "blood");
    }
    assertThat(SentEmails.all())
        .isNotEmpty()
        .allSatisfy(email ->
            assertThat(email.subject() + email.text()).doesNotContain("referral", "blood", "Zoë"));
  }

  // Who

  @Test
  void everybodyOfThePracticeMayAskAndNobodyElse() {
    all.receive(1);
    var body = form();

    practices.checkCompletely(all.stranger(), "0255501198");
    var theirs = practices.person(all.stranger(), "PRACTICE_ADMIN");
    var session = practices.sessionOf(theirs);
    var foreign = new HashMap<>(body);
    foreign.put("pressedBy", theirs.email());
    var own = all.opened().request();
    var nothing = UUID.randomUUID().toString();
    var strange =
        List.of(
            postIn(session, path(), foreign),
            postIn(session, all.path(all.stranger(), own, "more-files"), foreign),
            postIn(session, all.path(all.stranger(), nothing, "more-files"), foreign));
    for (var answer : strange) {
      assertRefused(answer, 404, "not-found");
      assertThat(answer.asString()).isEqualTo(strange.getLast().asString());
    }

    var superAdmin = helper.signedIn(helper.account());
    var admins = new HashMap<>(body);
    admins.put("pressedBy", SignInHelper.EMAIL);
    assertRefused(postIn(superAdmin, path(), admins), 404, "not-found");
    var entry = SignInHelper.startHelping(superAdmin, all.practice().id());
    assertRefused(
        SignInHelper.callHelping(superAdmin, entry, "POST", path(), admins), 404, "not-found");

    var staff = practices.person(all.practice(), "STAFF");
    body.put("pressedBy", staff.email());
    // From the page of somebody else.
    assertRefused(ask(body), 404, "not-found");
    assertThat(timesAsked()).isEqualTo("0");
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertDone(postIn(practices.sessionOf(staff), path(), body));
  }

  /** The database itself gives whoever helps the practice nothing of it. */
  @Test
  void whoeverHelpsReadsNoMessageFromTheDatabase() {
    all.receive(1);
    assertDone(ask(form()));
    assertThat(asked(PracticeScope.of(all.practice().id()))).isEqualTo(1);
    assertThat(asked(PracticeScope.helping(all.practice().id()))).isZero();
  }

  private int asked(PracticeScope scope) {
    return transactions.run(
        scope,
        connection -> {
          try (var question = connection.createStatement();
              var answer = question.executeQuery("SELECT count(*) FROM transfers.files_asked")) {
            answer.next();
            return answer.getInt(1);
          }
        });
  }

  /** In the order of all locks: whoever waits for one holds nothing that comes later. */
  @Test
  void everyLockIsTakenInItsOrder() throws Exception {
    all.receive(1);
    sendWhatWaits();
    var body = form();
    var locks =
        List.of(
            "SELECT pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0))"
                .formatted(CLINIC.entry()),
            """
            SELECT p.id FROM transfers.signing_pack p JOIN transfers.request r ON r.pack_id = p.id
            WHERE r.id = '%s' FOR UPDATE OF p\
            """
                .formatted(all.opened().request()),
            // No link after it, because the old one has ended already and isn't touched.
            lockOfRequest());
    // It gets as far as the last one each time, and then it can begin again.
    all.fail("core.email", "INSERT", "NEW.template = 'REQUEST'");
    for (var place = 0; place < locks.size(); place++) {
      var later = locks.subList(place + 1, locks.size());
      helper.whileOneWaits(
          locks.get(place),
          () -> ask(body).statusCode(),
          () -> {
            for (var lock : later) {
              assertThat(helper.asAdministrator(lock + " SKIP LOCKED")).as(lock).hasSize(1);
            }
          });
    }
    all.failNoMore();
    assertDone(ask(body));
  }
}
