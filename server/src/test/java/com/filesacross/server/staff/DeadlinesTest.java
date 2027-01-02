package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.Deadlines;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.SignatureTooOldException;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What ends by itself: nobody signed in time, or nobody sent it in time (Story 2.8, AD-10). */
@ServerTest
class DeadlinesTest {

  private static final String REFERENCE = "QQQ-QQQ";
  private static final String INBOX = remember("records.inbox@clinic.example");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject CleanUp cleanUp;
  @Inject Deadlines deadlines;
  @Inject EmailWorker emails;
  @Inject Outbox outbox;
  @Inject Gate gate;

  private Both both;
  private String pack;

  /** Prepared on the day of each test, by the lifecycle itself. */
  private String request;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    practices.confirmAddress(both.one(), both.one().directoryEntry());
    helper.asAdministrator("DELETE FROM transfers.request_opening");
    helper.asAdministrator("DELETE FROM transfers.request");
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    pack = both.one().signingPack().toString();
  }

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  private void zone(String zone) {
    helper.asAdministrator("UPDATE core.practice SET time_zone = '%s'".formatted(zone));
  }

  private void confirmTheInbox() {
    practices.checkInbox(both.one(), INBOX);
  }

  private interface Work {
    void run(Connection connection) throws SQLException;
  }

  private void inPractice(Work work) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          work.run(connection);
          return null;
        });
  }

  private void prepareAt(String moment) {
    clock.stopAt(Instant.parse(moment));
    inPractice(connection ->
        lifecycle.start(
            connection,
            Actor.person(both.one().practiceAdmin()),
            both.one().signingPack(),
            List.of(both.one().directoryEntry()),
            Status.WAITING_FOR_SIGNATURE));
    request =
        helper
            .asAdministrator(
                "SELECT id FROM transfers.request WHERE pack_id = '%s'".formatted(pack))
            .getFirst();
    helper.asAdministrator("UPDATE transfers.request SET reference = '%s'".formatted(REFERENCE));
  }

  private void signAt(String moment) {
    prepareAt(moment);
    move(Status.READY_TO_SEND, null);
    helper.asAdministrator("TRUNCATE core.history");
  }

  private void move(Status to, ClosedReason reason) {
    inPractice(connection ->
        lifecycle.change(
            connection,
            Actor.person(both.one().practiceAdmin()),
            UUID.fromString(request),
            to,
            reason));
  }

  private void runAt(String moment) {
    clock.stopAt(Instant.parse(moment));
    run();
  }

  /** The clean-up is due whenever this runs. */
  private void run() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  private String state() {
    return helper
        .asAdministrator(
            "SELECT concat_ws(' ', status, closed_reason) FROM transfers.request WHERE id = '%s'"
                .formatted(request))
        .getFirst();
  }

  private String momentOf(String column) {
    return helper
        .asAdministrator(
            """
            SELECT coalesce(to_char(%s, 'YYYY-MM-DD HH24:MI'), 'none') FROM transfers.request
            WHERE id = '%s'\
            """
                .formatted(column, request))
        .getFirst();
  }

  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, actor_id, subject_id, details) FROM core.history
        WHERE type LIKE 'REQUEST%' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private List<String> waitingEmails() {
    return helper.asAdministrator(
        "SELECT concat_ws(' ', template, state, about_id) FROM core.email");
  }

  /**
   * NOT_SIGNED: 14 days later at the same time of day, also when the clocks change in between. Both
   * changes of Sydney, and a place without any.
   */
  @ParameterizedTest
  @CsvSource({
    "Australia/Sydney, 2026-12-24T01:00:00Z, 2027-01-07T01:00:00Z",
    // To summer time on 3 October 2027, and back on 4 April 2027.
    "Australia/Sydney, 2027-09-25T01:00:00Z, 2027-10-09T00:00:00Z",
    "Australia/Sydney, 2027-03-27T01:00:00Z, 2027-04-10T02:00:00Z",
    "Australia/Brisbane, 2027-09-25T01:00:00Z, 2027-10-09T01:00:00Z"
  })
  void whatNobodySignedClosesAfter14Days(String zone, String prepared, String end) {
    zone(zone);
    prepareAt(prepared);
    helper.asAdministrator("TRUNCATE core.history");

    runAt(Instant.parse(end).minusMillis(1).toString());
    assertThat(state()).isEqualTo("WAITING_FOR_SIGNATURE");
    runAt(end);
    assertThat(state()).isEqualTo("CLOSED NOT_SIGNED");
    assertThat(entries())
        .containsExactly(
            ("REQUEST_STATUS_CHANGED JOB %s {\"REASON\": \"NOT_SIGNED\","
                    + " \"STATUS\": {\"NEW\": \"CLOSED\", \"OLD\": \"WAITING_FOR_SIGNATURE\"}}")
                .formatted(request));
    assertThat(momentOf("delete_at")).isNotEqualTo("none");

    run();
    assertThat(entries()).hasSize(1);
    for (var to : List.of(Status.WAITING_FOR_SIGNATURE, Status.READY_TO_SEND)) {
      assertThatThrownBy(() -> move(to, null)).isInstanceOf(StatusRefusedException.class);
    }
  }

  /** The value of the setting counts when the clock starts, and not later. */
  @Test
  void anotherValueCountsForNewOnes() {
    helper.asAdministrator(
        "INSERT INTO core.practice_setting VALUES ('%s', 'request.sign-within', 2)"
            .formatted(both.one().id()));
    prepareAt("2026-12-24T01:00:00Z");
    assertThat(momentOf("sign_by")).isEqualTo("2026-12-26 01:00");
    helper.asAdministrator(
        "UPDATE core.practice_setting SET value = 60 WHERE key = 'request.sign-within'");
    runAt("2026-12-26T01:00:00Z");
    assertThat(state()).isEqualTo("CLOSED NOT_SIGNED");
  }

  /** NOT_SENT: six months by the calendar, and on the last day of a shorter month. */
  @ParameterizedTest
  @CsvSource({
    "2027-08-31T01:00:00Z, 2028-02-29T00:00:00Z",
    "2026-08-31T01:00:00Z, 2027-02-28T00:00:00Z",
    "2027-01-15T01:00:00Z, 2027-07-15T02:00:00Z"
  })
  void whatNobodySentClosesAfterSixMonths(String signed, String end) {
    zone("Australia/Sydney");
    signAt(signed);

    runAt(Instant.parse(end).minusMillis(1).toString());
    assertThat(state()).isEqualTo("READY_TO_SEND");
    runAt(end);
    assertThat(state()).isEqualTo("CLOSED NOT_SENT_IN_TIME");
    // The Patient, who signed it, still waits for records.
    // Nobody has checked this practice, so somebody phones.
    assertThat(waitingEmails()).isEmpty();
    assertThat(
            helper.asAdministrator(
                "SELECT about FROM transfers.patient_call WHERE request_id = '%s'"
                    .formatted(request)))
        .containsExactly("PROBLEM");
    // What was signed is kept. How long is for a later story.
    assertThat(momentOf("delete_at")).isEqualTo("none");
    assertThat(entries())
        .singleElement()
        .asString()
        .contains("REQUEST_STATUS_CHANGED JOB " + request, "\"NOT_SENT_IN_TIME\"");
    assertThatThrownBy(() -> move(Status.READY_TO_SEND, null))
        .isInstanceOf(StatusRefusedException.class);
  }

  /** NOT_SENT: the inbox hears it 7 days before, once, with the Reference and nothing more. */
  @Test
  void theInboxIsWarnedOnce() {
    zone("Australia/Sydney");
    confirmTheInbox();
    signAt("2026-08-31T01:00:00Z");

    runAt("2027-02-20T23:59:59Z");
    assertThat(waitingEmails()).isEmpty();
    runAt("2027-02-21T00:00:00Z");
    assertThat(waitingEmails()).containsExactly("REQUEST_ENDS_SOON WAITING " + request);
    emails.sendDue();
    run();
    emails.sendDue();
    runAt("2027-02-25T00:00:00Z");
    emails.sendDue();

    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(INBOX);
          assertThat(email.subject()).isEqualTo("A signed request closes soon");
          assertThat(email.text())
              .contains("the reference " + REFERENCE, "before 28 February 2027")
              .doesNotContain("Invented", "1961", "Shared", "patient", "http", both.one().name());
        });
    assertThat(state()).isEqualTo("READY_TO_SEND");
    assertThat(momentOf("warned_at")).isEqualTo("2027-02-21 00:00");
    // Nothing of it stays, except that it was sent.
    assertThat(
            helper.asAdministrator("SELECT num_nonnulls(recipient, subject, body) FROM core.email"))
        .containsExactly("0");
  }

  /** Whatever ends or goes on in between, a warning that waits isn't sent any more. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aWarningThatIsNotTrueAnyMoreIsNotSent(boolean isClosed) {
    zone("Australia/Sydney");
    confirmTheInbox();
    signAt("2026-08-31T01:00:00Z");
    runAt("2027-02-21T00:00:00Z");
    assertThat(waitingEmails()).hasSize(1);
    move(
        isClosed ? Status.CLOSED : Status.COMPLETE, isClosed ? ClosedReason.CLOSED_BY_STAFF : null);
    // Only the Patient hears of it.
    assertThat(waitingEmails())
        .containsExactly(
            "%s WAITING %s".formatted(isClosed ? "PERSON_PROBLEM" : "PERSON_ARRIVED", request));
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isNotEqualTo(INBOX));
  }

  /** Before the job has run too. A signature that is too old is never used. */
  @Test
  void whatIsOverCannotBeSentAnyMore() {
    zone("Australia/Sydney");
    signAt("2026-08-31T01:00:00Z");
    clock.stopAt(Instant.parse("2027-02-28T00:00:00Z"));
    assertThatThrownBy(() -> move(Status.SENT, null)).isInstanceOf(SignatureTooOldException.class);
    assertThat(state()).isEqualTo("READY_TO_SEND");
    assertThat(entries()).isEmpty();
    clock.stopAt(Instant.parse("2027-02-28T00:00:00Z").minusMillis(1));
    move(Status.SENT, null);
    assertThat(state()).isEqualTo("SENT");
    // The time is only for sending it at first. To another address, it can go later too.
    clock.stopAt(Instant.parse("2027-03-28T00:00:00Z"));
    move(Status.SENT, null);
    assertThat(state()).isEqualTo("SENT");
  }

  /** Its end is the same as before, and the practice hears of it again. */
  @Test
  void whatIsOpenedAgainIsWarnedAboutAgain() {
    zone("Australia/Sydney");
    confirmTheInbox();
    signAt("2026-08-31T01:00:00Z");
    runAt("2027-02-21T00:00:00Z");
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    move(Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertThat(momentOf("warned_at")).isEqualTo("none");

    clock.stopAt(Instant.parse("2027-02-21T03:00:00Z"));
    move(Status.READY_TO_SEND, null);
    run();
    emails.sendDue();
    run();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(2);
  }

  /** The next one a day later, as long as none went out. */
  @ParameterizedTest
  @ValueSource(strings = {"SUSPENDED", "NEVER_CHECKED", "TOO_MANY_TRIES"})
  void aWarningThatNeverWentOutIsRepeated(String why) {
    zone("Australia/Sydney");
    confirmTheInbox();
    signAt("2026-08-31T01:00:00Z");
    for (var day : List.of("21", "22")) {
      runAt("2027-02-" + day + "T00:00:00Z");
      assertThat(waitingEmails()).containsExactly("REQUEST_ENDS_SOON WAITING " + request);
      switch (why) {
        case "SUSPENDED" -> practices.suspend(both.one());
        case "NEVER_CHECKED" -> helper.asAdministrator("DELETE FROM core.practice_check");
        default -> helper.asAdministrator("UPDATE core.email SET tries = 6");
      }
      emails.sendDue();
      assertThat(waitingEmails()).containsExactly("REQUEST_ENDS_SOON FAILED " + request);
      helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
      practices.check(both.one(), "0255501199");
      runAt("2027-02-" + day + "T23:59:59Z");
      assertThat(waitingEmails()).containsExactly("REQUEST_ENDS_SOON FAILED " + request);
    }
    assertThat(SentEmails.all()).isEmpty();

    runAt("2027-02-23T00:00:00Z");
    assertThat(waitingEmails()).containsExactly("REQUEST_ENDS_SOON WAITING " + request);
    // One that still waits is never replaced, and one that went out is the last.
    runAt("2027-02-24T00:00:00Z");
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    runAt("2027-02-26T00:00:00Z");
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertThat(state()).isEqualTo("READY_TO_SEND");
  }

  /** G-16: whoever took over a sign-in and changed the inbox gets nothing until it is checked. */
  @Test
  void theWarningGoesToTheInboxThatWasCheckedLast() {
    zone("Australia/Sydney");
    confirmTheInbox();
    signAt("2026-08-31T01:00:00Z");
    helper.asAdministrator(
        """
        UPDATE core.reply_inbox SET address = 'newer@clinic.example' WHERE state = 'CONFIRMED';
        UPDATE core.practice SET identity_version = identity_version + 1\
        """);
    runAt("2027-02-21T00:00:00Z");
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(INBOX));
  }

  /** Closed before the 7 days began, so there is nothing to warn about. */
  @Test
  void aClosedRequestIsNotWarnedAbout() {
    confirmTheInbox();
    signAt("2026-08-31T01:00:00Z");
    move(Status.CLOSED, ClosedReason.WITHDRAWN);
    runAt("2027-02-22T00:00:00Z");
    assertThat(waitingEmails()).containsExactly("PERSON_WITHDRAWN WAITING " + request);
    runAt("2027-03-22T00:00:00Z");
    assertThat(state()).isEqualTo("CLOSED WITHDRAWN");
  }

  /** Nobody can be told, but the time goes on. A later address is told while there is time. */
  @Test
  void withoutACheckedInboxNobodyIsWarned() {
    zone("Australia/Sydney");
    signAt("2026-08-31T01:00:00Z");
    runAt("2027-02-21T00:00:00Z");
    assertThat(waitingEmails()).isEmpty();
    assertThat(momentOf("warned_at")).isEqualTo("none");
    confirmTheInbox();
    runAt("2027-02-24T00:00:00Z");
    assertThat(waitingEmails()).hasSize(1);
    // No address counts any more when the email goes.
    helper.asAdministrator("DELETE FROM core.practice_check");
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    runAt("2027-02-28T00:00:00Z");
    assertThat(state()).isEqualTo("CLOSED NOT_SENT_IN_TIME");
  }

  /** Both are held while the practice is suspended, and what was over ends afterwards. */
  @Test
  void aSuspendedPracticeWaits() {
    zone("Australia/Sydney");
    confirmTheInbox();
    prepareAt("2026-12-24T01:00:00Z");
    practices.suspend(both.one());
    runAt("2027-01-08T01:00:00Z");
    assertThat(state()).isEqualTo("WAITING_FOR_SIGNATURE");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    run();
    assertThat(state()).isEqualTo("CLOSED NOT_SIGNED");
  }

  /** It was suspended after the job looked, and before it acted. */
  @Test
  void aPracticeThatIsSuspendedMeanwhileWaitsToo() throws Exception {
    prepareAt("2026-12-24T01:00:00Z");
    clock.stopAt(Instant.parse("2027-01-08T01:00:00Z"));
    helper.whileItChanges(
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'".formatted(both.one().id()),
        this::onlyTheDeadlines);
    assertThat(state()).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(entries()).hasSize(1);
  }

  private Void onlyTheDeadlines() {
    deadlines.run(PracticeScope.of(both.one().id()), clock.instant().plus(Duration.ofMinutes(1)));
    return null;
  }

  /** SIGNED_MEANWHILE: the Patient presses at the last moment, while the job runs. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theSignatureAndTheJobAtTheSameMoment(boolean signatureFirst) throws Exception {
    practices.check(both.one(), "0255501199");
    prepareAt("2026-12-24T01:00:00Z");
    clock.stopAt(Instant.parse("2027-01-07T01:00:00Z"));
    var visitor = practices.openForm(both.one());
    var says = look(both.one(), visitor);
    Callable<Object> signs = () -> sign(both.one(), visitor, says).statusCode();
    Callable<Object> ends = this::onlyTheDeadlines;
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            signatureFirst ? signs : ends,
            signatureFirst ? ends : signs);
    var signed = answers.get(signatureFirst ? 0 : 1).get();
    answers.get(signatureFirst ? 1 : 0).get();

    var isSigned = state().equals("READY_TO_SEND");
    assertThat(signed).isEqualTo(isSigned ? 204 : 401);
    assertThat(state()).isEqualTo(isSigned ? "READY_TO_SEND" : "CLOSED NOT_SIGNED");
    assertThat(
            helper.asAdministrator(
                """
                SELECT (signed_at IS NOT NULL) || ' ' || (SELECT count(*) FROM transfers.signed_form)
                FROM transfers.signing_pack WHERE id = '%s'\
                """
                    .formatted(pack)))
        .containsExactly(isSigned ? "true 1" : "false 0");
    assertThat(entries().getLast()).contains(isSigned ? "\"READY_TO_SEND\"" : "\"NOT_SIGNED\"");
  }

  private static JsonPath look(Practice practice, String visitor) {
    var answer =
        Sites.on(VISITOR_HOST)
            .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
            .get("/api/visitor/forms/" + practice.openForm());
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private static Response sign(Practice practice, String visitor, JsonPath says) {
    return Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
        .contentType("application/json")
        .body(
            Map.of(
                "fingerprint",
                says.getString("says.fingerprint"),
                "confirmed",
                true,
                "method",
                "DRAWN",
                "strokes",
                List.of(List.of(100, 200, 400, 100, 700, 300))))
        .post("/api/visitor/forms/" + practice.openForm() + "/sign");
  }

  /** Whoever pressed at the same moment as the job hears what happened. */
  @Test
  void whatTheJobClosedCannotBeClosedAgain() {
    prepareAt("2026-12-24T01:00:00Z");
    runAt("2027-01-07T01:00:00Z");
    var staff = practices.person(both.one(), "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/close".formatted(both.one().id(), request),
            Map.of(
                "status",
                "WAITING_FOR_SIGNATURE",
                "since",
                helper.sinceOf(request),
                "telling",
                "NOBODY",
                "pressedBy",
                staff.email(),
                "choice",
                "NOT_NEEDED"));
    assertThat(answer.statusCode()).isEqualTo(409);
    assertThat(answer.jsonPath().getString("code")).isEqualTo("request-ended");
    assertThat(state()).isEqualTo("CLOSED NOT_SIGNED");
  }

  /** One that fails stays due, and the other practice isn't held up. */
  @Test
  void oneThatFailsStopsNoOther() {
    prepareAt("2026-12-24T01:00:00Z");
    var stuck = request;
    transactions.run(
        PracticeScope.of(both.other().id()),
        connection -> {
          lifecycle.start(
              connection,
              Actor.person(both.other().practiceAdmin()),
              both.other().signingPack(),
              List.of(both.other().directoryEntry()),
              Status.WAITING_FOR_SIGNATURE);
          return null;
        });
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER fail BEFORE UPDATE ON transfers.request FOR EACH ROW
          WHEN (OLD.id = '%s') EXECUTE FUNCTION public.fail()\
        """
            .formatted(stuck));
    try {
      runAt("2027-01-07T01:00:00Z");
    } finally {
      helper.asAdministrator("DROP FUNCTION public.fail CASCADE");
    }
    assertThat(state()).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(
            helper.asAdministrator(
                "SELECT status FROM transfers.request WHERE practice_id = '%s'"
                    .formatted(both.other().id())))
        .containsExactly("CLOSED");
    run();
    assertThat(state()).isEqualTo("CLOSED NOT_SIGNED");
  }

  /** To another Old Practice, a minute later. */
  private String prepareOneMoreAt(String moment) {
    clock.stopAt(Instant.parse(moment));
    inPractice(connection ->
        lifecycle.start(
            connection,
            Actor.person(both.one().practiceAdmin()),
            both.one().signingPack(),
            List.of(both.other().directoryEntry()),
            Status.WAITING_FOR_SIGNATURE));
    return helper
        .asAdministrator(
            "SELECT id FROM transfers.request WHERE pack_id = '%s' AND id <> '%s'"
                .formatted(pack, request))
        .getFirst();
  }

  private String statusOf(String one) {
    return helper
        .asAdministrator("SELECT status FROM transfers.request WHERE id = '%s'".formatted(one))
        .getFirst();
  }

  /** Also in the same practice, where the one that fails comes first. */
  @Test
  void oneThatFailsStopsNoYoungerOne() {
    prepareAt("2026-12-24T01:00:00Z");
    var younger = prepareOneMoreAt("2026-12-24T01:01:00Z");
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER fail BEFORE UPDATE ON transfers.request FOR EACH ROW
          WHEN (OLD.id = '%s') EXECUTE FUNCTION public.fail()\
        """
            .formatted(request));
    try {
      runAt("2027-01-07T02:00:00Z");
    } finally {
      helper.asAdministrator("DROP FUNCTION public.fail CASCADE");
    }
    assertThat(statusOf(request)).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(statusOf(younger)).isEqualTo("CLOSED");
  }

  /** The other practices need their part of the time too. */
  @Test
  void aRunStopsAtItsEndAndTheRestStaysDue() {
    prepareAt("2026-12-24T01:00:00Z");
    var younger = prepareOneMoreAt("2026-12-24T01:01:00Z");
    var now = Instant.parse("2027-01-07T02:00:00Z");
    clock.stopAt(now);
    var end = now.plusSeconds(60);
    // The end comes as soon as the first one is closed.
    var passing =
        new Clock() {
          @Override
          public Instant instant() {
            return statusOf(request).equals("CLOSED") ? end : now;
          }

          @Override
          public ZoneId getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
          }
        };
    new Deadlines(transactions, lifecycle, outbox, gate, passing)
        .run(PracticeScope.of(both.one().id()), end);
    assertThat(statusOf(request)).isEqualTo("CLOSED");
    assertThat(statusOf(younger)).isEqualTo("WAITING_FOR_SIGNATURE");
    run();
    assertThat(statusOf(younger)).isEqualTo("CLOSED");
  }

  @Test
  void whatIsOverEndsAlsoWhenTheCleanUpFailed() {
    prepareAt("2026-12-24T01:00:00Z");
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER fail BEFORE UPDATE OF done_at ON core.job FOR EACH ROW
          EXECUTE FUNCTION public.fail()\
        """);
    try {
      runAt("2027-01-07T01:00:00Z");
    } finally {
      helper.asAdministrator("DROP FUNCTION public.fail CASCADE");
    }
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.job WHERE done_at IS NOT NULL"))
        .containsExactly("0");
    assertThat(state()).isEqualTo("CLOSED NOT_SIGNED");
  }
}
