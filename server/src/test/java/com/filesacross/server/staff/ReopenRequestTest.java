package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.EmailedForm;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.Disposal;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.NewerRequestException;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.SignatureTooOldException;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Staff open a Request again that closed too early (Story 5.4, FR-23). The form was signed on 24
 * December 2026, so it can be sent until 24 June 2027.
 */
@ServerTest
class ReopenRequestTest {

  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";
  private static final String LAST_DAY = "2027-06-24";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Sendings sendings;
  @Inject LinkDeadlines deadlines;
  @Inject EmailedForm emailed;

  @BeforeEach
  void twoPracticesWithSignedForms() {
    all.begin();
  }

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  private static void assertDone(Response answer) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(204);
  }

  private static void assertRefused(Response answer, int status, String code) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(status);
    answer.then().body("code", equalTo(code));
  }

  private static void assertCannot(Response answer, String why) {
    assertRefused(answer, 409, "cannot-reopen");
    answer.then().body("why", equalTo(why));
  }

  /** The Request of the practice that was there first. Nobody has signed it. */
  private Sent unsigned() {
    var practice = all.one();
    return new Sent(practice, practice.directoryEntry(), practice.request().toString(), null, null);
  }

  private void move(Sent which, Status to, ClosedReason why) {
    all.move(which.practice(), which.request(), to, why);
  }

  private void expire(Sent which) {
    move(which, Status.CLOSED, ClosedReason.EXPIRED);
  }

  /** Everything that a refusal could change. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.signing_pack t
        UNION ALL SELECT t::text FROM core.access_grant t
        UNION ALL SELECT t::text FROM core.email t
        UNION ALL SELECT t::text FROM core.outside_entry t ORDER BY 1\
        """);
  }

  private String moment(Sent which, String column) {
    return all.ask(
        "SELECT coalesce(%s::text, 'none') FROM transfers.request WHERE id = '%s'"
            .formatted(column, which.request()));
  }

  /** What the page says about opening it, with a line for what it leaves out. */
  private String says(Sent which) {
    var page = all.page(which);
    return List.of("to", "day", "othersWait", "why").stream()
        .map(name -> page.getString("reopening." + name))
        .map(value -> value == null ? "-" : value)
        .reduce((before, next) -> before + " " + next)
        .orElseThrow();
  }

  private List<String> statuses(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', actor_kind, actor_id, details #>> '{STATUS,OLD}',
          details #>> '{STATUS,NEW}') FROM core.history
        WHERE subject_id = '%s' AND type = 'REQUEST_STATUS_CHANGED' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(which.request()));
  }

  private List<String> outside() {
    return helper.asAdministrator("SELECT kind FROM core.outside_entry ORDER BY number");
  }

  /** The emails about an end of it, in any state. */
  private List<String> notices() {
    return helper.asAdministrator(
        "SELECT state FROM core.email WHERE template = 'REQUEST_ENDED' ORDER BY id");
  }

  /** All but the one that tells the Patient of a problem, which {@link #problems} has. */
  private List<String> emailRows() {
    return helper.asAdministrator(
        "SELECT t::text FROM core.email t WHERE template <> 'PERSON_PROBLEM' ORDER BY id");
  }

  /** What waits to tell the Patient of a problem (Story 5.9). */
  private List<String> problems() {
    return helper.asAdministrator(
        "SELECT state FROM core.email WHERE template = 'PERSON_PROBLEM' ORDER BY id");
  }

  private Instant end() {
    return Instant.parse(
        all.ask(
            """
            SELECT to_char(max(send_by) AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
            FROM transfers.request\
            """));
  }

  // REOPEN

  /** Whatever it was before its end, it goes back to the last step before it was sent. */
  @ParameterizedTest
  @EnumSource(
      names = {"SENT", "OPENED", "CANNOT_UPLOAD", "REFUSED", "BEING_CHECKED", "NOT_COLLECTED"})
  void itGoesBackToTheStepBeforeItWasSent(Status from) {
    var which = from == Status.SENT ? all.sent() : all.opened();
    if (from == Status.NOT_COLLECTED) {
      all.move(which, Status.BEING_CHECKED);
      all.move(which, Status.RECEIVED);
    }
    if (from != Status.SENT && from != Status.OPENED) {
      all.move(which, from);
    }
    move(which, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertThat(says(which)).isEqualTo("READY_TO_SEND " + LAST_DAY + " false -");
    helper.asAdministrator("TRUNCATE core.outside_entry");
    var before = emailRows();
    assertThat(problems()).containsExactly("WAITING");

    clock.forward(Duration.ofDays(1));
    assertDone(all.reopen(which));
    // There is no problem any more.
    assertThat(problems()).isEmpty();
    assertThat(all.statusOf(which)).isEqualTo("READY_TO_SEND");
    assertThat(moment(which, "status_since")).isEqualTo("2026-12-25 01:00:10+00");
    assertThat(moment(which, "closed_reason")).isEqualTo("none");
    assertThat(emailRows()).isEqualTo(before);
    assertThat(outside()).containsExactly("REQUEST_REOPENED");
    // The page shows when, and by whom.
    var page = all.page(which);
    assertThat(page.getString("since")).isEqualTo("2026-12-25T01:00:10Z");
    // Beside it, at the same moment, stands that the email about the problem isn't needed.
    var opening = "history[0..1].find { it.from == 'CLOSED' }";
    assertThat(page.getString(opening + ".at")).isEqualTo("2026-12-25T01:00:10Z");
    assertThat(page.getString(opening + ".to")).isEqualTo("READY_TO_SEND");
    assertThat(statuses(which).getLast())
        .isEqualTo(
            "PERSON %s CLOSED READY_TO_SEND".formatted(practices.person(all.one(), "STAFF").id()));
    assertThat(all.page(which).getString("reopening")).isNull();
    assertThat(
            all.ask(
                """
                SELECT count(*) FROM core.access_grant WHERE purpose = 'UPLOAD'
                  AND subject_id = '%s' AND ended_at IS NULL\
                """
                    .formatted(which.request())))
        .isEqualTo("0");
    // Nothing is sent by itself later, and no reminder comes.
    assertThat(all.daysOfReminders("2026-12-26", "2027-01-05")).isEmpty();
    assertThat(emailRows()).hasSameSizeAs(before);
    assertThat(all.statusOf(which)).isEqualTo("READY_TO_SEND");
  }

  /** Expired, and ended by a button before. Both are open in the lists again. */
  @Test
  void theListsShowItWhereItIsNow() {
    var which = all.opened();
    expire(which);
    assertThat(all.listed(which, "status")).isNull();
    var mark = mark();
    assertDone(all.reopen(which));
    assertThat(all.listed(which, "status")).isEqualTo("READY_TO_SEND");
    assertThat(mark()).isNotEqualTo(mark);
  }

  private String mark() {
    var staff = practices.person(all.one(), "STAFF");
    return SignInHelper.getIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/open/mark".formatted(all.one().id()))
        .jsonPath()
        .getString("mark");
  }

  // NOT_ALLOWED

  /** No other end can be undone, neither with the button nor behind it. */
  @ParameterizedTest
  @CsvSource({
    "true, OPENED, WITHDRAWN",
    "true, READY_TO_SEND, NOT_SENT_IN_TIME",
    "true, NEW_FROM_WEBSITE, NOT_OUR_PATIENT",
    "false, WAITING_FOR_SIGNATURE, WITHDRAWN",
    "false, WAITING_FOR_SIGNATURE, NOT_SIGNED"
  })
  void noOtherEndCanBeUndone(boolean isSigned, Status from, ClosedReason reason) {
    var which = isSigned ? all.opened() : unsigned();
    if (from == Status.NEW_FROM_WEBSITE) {
      // No form on a website makes one yet.
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.request SET status = 'NEW_FROM_WEBSITE' WHERE id = '%s'\
          """
              .formatted(which.request()));
    }
    if (from == Status.READY_TO_SEND) {
      expire(which);
      assertDone(all.reopen(which));
    }
    move(which, Status.CLOSED, reason);
    assertThat(says(which)).startsWith("- ").endsWith(" " + reason);
    var press = all.toReopen(which, "STAFF");
    var before = everything();
    assertCannot(press.get(), reason.name());
    for (var to : Status.values()) {
      assertThatThrownBy(() -> move(which, to, null)).isInstanceOf(StatusRefusedException.class);
    }
    assertThat(everything()).isEqualTo(before);
  }

  /** The server says where it goes, whoever asks: also a job can't skip the sending. */
  @ParameterizedTest
  @EnumSource(names = {"EXPIRED", "CLOSED_BY_STAFF"})
  void nothingOpensItToAnotherStep(ClosedReason reason) {
    var which = all.opened();
    move(which, Status.CLOSED, reason);
    var before = everything();
    Arrays.stream(Status.values())
        .filter(to -> to != Status.READY_TO_SEND)
        .forEach(to ->
            assertThatThrownBy(() -> move(which, to, null))
                .isInstanceOf(StatusRefusedException.class));
    assertThat(everything()).isEqualTo(before);
  }

  // SIX_MONTHS

  /** By the calendar, also over both changes of the clocks, and to the last moment. */
  @ParameterizedTest
  @CsvSource({
    "Australia/Sydney, 2027-08-31T01:00:00Z, 2028-02-29T00:00:00Z",
    "Australia/Sydney, 2026-12-31T01:00:00Z, 2027-06-30T02:00:00Z",
    "Australia/Perth, 2027-08-31T01:00:00Z, 2028-02-29T01:00:00Z",
    "Australia/Perth, 2026-12-31T01:00:00Z, 2027-06-30T01:00:00Z",
    "Australia/Sydney, 2027-02-28T01:00:00Z, 2027-08-28T02:00:00Z",
    "Australia/Perth, 2028-02-29T01:00:00Z, 2028-08-29T01:00:00Z"
  })
  void sixMonthsAfterTheSignatureItIsTooLate(String zone, String signed, String end) {
    helper.asAdministrator("UPDATE core.practice SET time_zone = '%s'".formatted(zone));
    clock.stopAt(Instant.parse(signed));
    var which = all.sent();
    expire(which);

    clock.stopAt(Instant.parse(end));
    assertThat(says(which))
        .isEqualTo("- %s false SIGNATURE_TOO_OLD".formatted(end.substring(0, 10)));
    assertCannot(all.reopen(which), "SIGNATURE_TOO_OLD");
    assertThatThrownBy(() -> move(which, Status.READY_TO_SEND, null))
        .isInstanceOf(SignatureTooOldException.class);

    clock.stopAt(Instant.parse(end).minusMillis(1));
    assertThat(says(which)).startsWith("READY_TO_SEND " + end.substring(0, 10));
    assertDone(all.reopen(which));
    // It keeps the day that it had.
    assertThat(end()).isEqualTo(Instant.parse(end));
  }

  /** Without a stored day, as an older release left it, the same rule counts. */
  @Test
  void withoutAStoredDayTheSignatureStillCounts() {
    var which = all.sent();
    expire(which);
    helper.asAdministrator("UPDATE transfers.request SET send_by = NULL");
    clock.stopAt(Instant.parse("2027-06-24T02:00:00Z"));
    assertCannot(all.reopen(which), "SIGNATURE_TOO_OLD");
    clock.stopAt(Instant.parse("2027-06-24T01:59:59Z"));
    assertDone(all.reopen(which));
    assertThat(end()).isEqualTo(Instant.parse("2027-06-24T02:00:00Z"));
  }

  /** LATE: the usual warning comes, and then it closes for good. */
  @Test
  void openedShortlyBeforeTheEndItIsWarnedAboutAndCloses() {
    var which = all.sent();
    expire(which);
    helper.asAdministrator("DELETE FROM core.email");
    clock.stopAt(end().minus(Duration.ofDays(3)));
    assertDone(all.reopen(which));
    assertThat(emailRows()).isEmpty();

    SentEmails.clear();
    all.cleanUp();
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.subject()).isEqualTo("A signed request closes soon"));
    clock.stopAt(end());
    all.cleanUp();
    assertThat(all.statusOf(which)).isEqualTo("CLOSED NOT_SENT_IN_TIME");
    assertCannot(all.reopen(which), "NOT_SENT_IN_TIME");
  }

  // UNSIGNED

  /** It waits with the full time, over a change of the clocks, and isn't deleted. */
  @Test
  void oneThatNobodySignedWaitsForTheSignatureAgain() {
    clock.stopAt(Instant.parse("2027-03-24T01:00:00Z"));
    helper.asAdministrator("TRUNCATE core.outside_entry");
    var which = unsigned();
    all.close(which);
    assertThat(says(which)).isEqualTo("WAITING_FOR_SIGNATURE 2027-04-23 false -");
    var closing = moment(which, "delete_at");

    clock.stopAt(Instant.parse("2027-04-01T01:00:00Z"));
    var version = packVersion();
    var emailsBefore = emailRows();
    assertThat(problems()).containsExactly("WAITING");
    assertDone(all.reopen(which));
    assertThat(problems()).isEmpty();
    assertThat(emailRows()).isEqualTo(emailsBefore);
    assertThat(all.statusOf(which)).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(moment(which, "sign_by")).isEqualTo("2027-04-15 02:00:00+00");
    assertThat(moment(which, "delete_at")).isEqualTo("none");
    assertThat(moment(which, "closed_at")).isEqualTo("none");
    assertThat(packVersion()).isEqualTo(version + 1);
    assertThat(outside()).containsExactly("REQUEST_CLOSED", "REQUEST_REOPENED");

    clock.forward(Duration.ofDays(1));
    all.close(which);
    assertThat(moment(which, "delete_at")).isNotEqualTo(closing).startsWith("2027-05-02");
  }

  private int packVersion() {
    return Integer.parseInt(
        all.ask(
            "SELECT version FROM transfers.signing_pack WHERE id = '%s'"
                .formatted(all.one().signingPack())));
  }

  /** SIGNED_WITHOUT_IT: "Ready to send" would be a lie, because the form doesn't name it. */
  @Test
  void oneThatClosedBeforeTheOthersWereSignedStaysClosed() {
    var which = unsigned();
    all.close(which);
    var deleted = moment(which, "delete_at");
    // Somebody signs the form for another Old Practice.
    all.sent();

    assertThat(says(which)).isEqualTo("- 2027-01-23 false NOT_ON_FORM");
    assertCannot(all.reopen(which), "NOT_ON_FORM");
    for (var to : List.of(Status.WAITING_FOR_SIGNATURE, Status.READY_TO_SEND)) {
      assertThatThrownBy(() -> move(which, to, null)).isInstanceOf(StatusRefusedException.class);
    }
    assertThat(moment(which, "delete_at")).isEqualTo(deleted);
  }

  /** While others of the form wait, the page says that the signature ends the way back. */
  @Test
  void thePageSaysWhetherOthersOfTheFormWait() {
    var which = unsigned();
    helper.asAdministrator(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', status, status_since, created_at,
          practice_id FROM transfers.request WHERE id = '%s'\
        """
            .formatted(all.entry("NSW"), which.request()));
    assertThat(all.page(which).getString("stop.reopening.to")).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(all.page(which).getBoolean("stop.reopening.othersWait")).isTrue();
    all.close(which);
    assertThat(says(which)).isEqualTo("WAITING_FOR_SIGNATURE 2027-01-23 true -");
  }

  // NEWER

  /** What the Super Admin decided, behind the back of the trigger that wants it only once. */
  private static final String SAME =
      """
      SET LOCAL session_replication_role = replica;
      UPDATE transfers.directory_entry SET needs_approval = true, same_as = '%s' WHERE id = '%s'\
      """;

  /** Also when both are only the same Old Practice because somebody said so since. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void besideAnotherOneToTheSameOldPracticeItStaysClosed(boolean isMerged) {
    var which = all.sent();
    expire(which);
    var other = all.sent();
    if (isMerged) {
      helper.asAdministrator(SAME.formatted(other.entry(), which.entry()));
    } else {
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.request SET entry_id = '%s' WHERE id = '%s'\
          """
              .formatted(which.entry(), other.request()));
    }
    var page = all.page(which);
    assertThat(page.getString("reopening.why")).isEqualTo("NEWER_REQUEST");
    assertThat(page.getString("reopening.other")).isEqualTo(other.request());
    assertThat(page.getString("reopening.otherReference"))
        .isEqualTo(other.link().asked().reference());
    assertCannot(all.reopen(which), "NEWER_REQUEST");
    assertThatThrownBy(() -> move(which, Status.READY_TO_SEND, null))
        .isInstanceOf(NewerRequestException.class);

    move(other, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertDone(all.reopen(which));
    // And now the other one has to stay closed.
    assertCannot(all.reopen(other), "NEWER_REQUEST");
  }

  /** What came by post completed the newer one, so nobody asks the same Old Practice again. */
  @Test
  void besideANewerOneThatArrivedAnotherWayItStaysClosed() {
    var which = all.sent();
    expire(which);
    var other = all.sent();
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET entry_id = '%s' WHERE id = '%s'\
        """
            .formatted(which.entry(), other.request()));
    var staff = practices.person(other.practice(), "STAFF");
    var page = all.page(other);
    var telling = page.getString("arriving.telling");
    assertDone(
        postIn(
            practices.sessionOf(staff),
            RemindedRequests.path(other, "arrived"),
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
                telling)));
    assertThat(all.statusOf(other)).isEqualTo("COMPLETE");
    assertThat(all.page(which).getString("reopening.why")).isEqualTo("NEWER_REQUEST");
    assertCannot(all.reopen(which), "NEWER_REQUEST");
    // It isn't closed, so nobody opens it again either.
    assertRefused(all.reopen(other), 409, "request-changed");
  }

  // MISSING and ADDRESS

  /** From the website, and Staff haven't checked it: it was never ready to be sent. */
  @Test
  void oneFromTheWebsiteIsCheckedFirst() {
    var which = all.sent();
    move(which, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    isNotNamed(which);
    assertThat(says(which)).startsWith("NEW_FROM_WEBSITE ");
    assertThatThrownBy(() -> move(which, Status.READY_TO_SEND, null))
        .isInstanceOf(StatusRefusedException.class);
    assertDone(all.reopen(which));
    assertThat(all.statusOf(which)).isEqualTo("NEW_FROM_WEBSITE");
  }

  /** Staff accept what comes from a website, and only then the form names its Old Practice. */
  private void isNotNamed(Sent which) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        DELETE FROM transfers.signed_recipient WHERE entry_id = '%s'\
        """
            .formatted(which.entry()));
  }

  /**
   * What expired had been sent, so the form names it. When it doesn't, nobody knows what that is,
   * and the page and the button say so instead of failing.
   */
  @Test
  void anExpiredOneThatTheFormDoesNotNameStaysClosed() {
    var which = all.sent();
    expire(which);
    isNotNamed(which);
    assertThat(says(which)).endsWith(" UNKNOWN").startsWith("- ");
    var press = all.toReopen(which, "STAFF");
    var before = everything();
    assertCannot(press.get(), "UNKNOWN");
    assertThat(everything()).isEqualTo(before);
    assertThat(all.statusOf(which)).isEqualTo("CLOSED EXPIRED");
  }

  /** While two releases run, the older one meets a reason that only the newer one knows. */
  @Test
  void aReasonOfALaterReleaseStaysClosed() {
    var which = all.sent();
    expire(which);
    var rule =
        all.ask(
            "SELECT conname || ' ' || pg_get_constraintdef(oid) FROM pg_constraint"
                + " WHERE conrelid = 'transfers.request'::regclass"
                + " AND pg_get_constraintdef(oid) LIKE '%NOT_OUR_PATIENT%'");
    var name = rule.substring(0, rule.indexOf(' '));
    helper.asAdministrator("ALTER TABLE transfers.request DROP CONSTRAINT " + name);
    try {
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.request SET closed_reason = 'INVENTED' WHERE id = '%s'\
          """
              .formatted(which.request()));
      assertThat(says(which)).endsWith(" UNKNOWN").startsWith("- ");
      assertCannot(all.reopen(which), "UNKNOWN");
      assertThat(all.statusOf(which)).isEqualTo("CLOSED INVENTED");
    } finally {
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.request SET closed_reason = 'EXPIRED' WHERE closed_reason = 'INVENTED'\
          """);
      helper.asAdministrator("ALTER TABLE transfers.request ADD CONSTRAINT " + rule);
    }
  }

  /** What was missing is missing again, and "Send" says it. */
  @ParameterizedTest
  @CsvSource({
    "PATIENT_CHECK, 409, request-not-ready",
    "SIGNER_CHECK, 409, request-not-ready",
    "PRACTICE_NOT_CHECKED, 403, practice-not-checked",
    "ADDRESS, 409, request-not-ready",
    "SECOND_PERSON, 409, request-not-ready",
    "ADDRESS_STOPPED, 409, request-not-ready",
    "CHANGE_PROPOSED, 409, request-not-ready"
  })
  void whatIsMissingStopsTheSendingAndNotTheOpening(String what, int status, String code) {
    var which = all.opened();
    expire(which);
    switch (what) {
      case "PATIENT_CHECK" ->
          helper.asAdministrator("UPDATE transfers.patient_check SET state = 'NOT_BELIEVED'");
      case "SIGNER_CHECK" ->
          helper.asAdministrator(
              """
              ALTER TABLE transfers.signing_pack DISABLE TRIGGER keep_signed;
              UPDATE transfers.signing_pack SET someone_else_signs = true;
              ALTER TABLE transfers.signing_pack ENABLE TRIGGER keep_signed\
              """);
      case "PRACTICE_NOT_CHECKED" -> helper.asAdministrator("DELETE FROM core.practice_check");
      case "ADDRESS_STOPPED" ->
          helper.asAdministrator(
              """
              SET LOCAL session_replication_role = replica;
              UPDATE transfers.directory_address SET problem = 'RETURNED' WHERE entry_id = '%s'\
              """
                  .formatted(which.entry()));
      case "CHANGE_PROPOSED" ->
          practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
      case "SECOND_PERSON" ->
          // Somebody called again and heard another address. Nobody has looked at the web page yet.
          helper.asAdministrator(
              """
              DELETE FROM transfers.directory_address WHERE entry_id = '%1$s';
              INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
                called_by, called_at, needs_second, state, practice_id)
              SELECT gen_random_uuid(), entry_id, gen_random_uuid(), phone, listing,
                'new@middle.example', called_by, called_at, true, 'WAITING', practice_id
              FROM transfers.directory_call WHERE state = 'CONFIRMED' AND entry_id = '%1$s'\
              """
                  .formatted(which.entry()));
      default ->
          helper.asAdministrator(
              "DELETE FROM transfers.directory_address WHERE entry_id = '%s'"
                  .formatted(which.entry()));
    }
    assertDone(all.reopen(which));
    var page = all.page(which);
    assertThat(page.getString("status")).isEqualTo("READY_TO_SEND");
    assertThat(page.getList("sending.missing", String.class)).containsExactly(what);
    // Nobody reads an address there that isn't confirmed.
    assertThat(page.prettify()).doesNotContain("new@middle.example");
    var answer = all.press(which.practice(), which.request(), "send", which.address());
    assertRefused(answer, status, code);
    assertThat(all.statusOf(which)).isEqualTo("READY_TO_SEND");
  }

  /** ADDRESS: Staff see the present one, and it goes there. */
  @Test
  void itGoesToTheAddressThatIsConfirmedNow() {
    var which = all.opened();
    all.close(which);
    practices.replaceAddress(all.two(), which.entry(), remember("new@middle.example"));
    assertDone(all.reopen(which));
    var page = all.page(which);
    assertThat(page.getString("sending.address")).isEqualTo("new@middle.example");
    assertThat(page.getList("sending.missing")).isEmpty();
    assertRefused(
        all.press(which.practice(), which.request(), "send", which.address()),
        409,
        "address-changed");
    var again = all.sendReopened(which);
    assertThat(SentEmails.all().getFirst().to()).isEqualTo("new@middle.example");
    assertThat(again.address()).isEqualTo("new@middle.example");
  }

  // SEND and REMINDERS

  /** A new link with the whole time, the same Reference, and reminders from the first. */
  @Test
  void sentAgainItBeginsFromTheStart() {
    var which = all.opened();
    all.pause(which, "2027-01-15");
    helper.asAdministrator("UPDATE transfers.request SET is_urgent = true, sent_urgent = true");
    all.at("2027-01-05T11:00");
    all.close(which);
    all.at("2027-01-06T12:00");
    assertDone(all.reopen(which));

    var page = all.page(which);
    assertThat(page.getBoolean("sending.urgent")).isFalse();
    assertThat(page.getList("sent.earlier")).hasSize(1);
    assertThat(page.getString("sent.reminders")).isNull();

    var again = all.sendReopened(which);
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).contains(which.link().asked().reference());
          assertThat(email.to()).isEqualTo(RemindedRequests.MAILBOX);
        });
    assertThat(again.link().token()).isNotEqualTo(which.link().token());
    assertThat(again.link().link()).isNotEqualTo(which.link().link());
    assertThat(all.linkOf(again)).isEqualTo("0 2027-03-07 12:00");
    assertThat(all.stored(again)).isEqualTo("- - -");
    assertThat(all.shown(again, "sent", "pausedUntil")).isEqualTo("0 -");
    assertThat(all.daysOfReminders("2027-01-06", "2027-01-12")).containsExactly("2027-01-11");
    assertThat(all.page(again).getList("sent.earlier")).hasSize(1);
    assertThat(statuses(which))
        .extracting(line -> line.substring(line.indexOf(' ') + 1))
        .last()
        .asString()
        .endsWith("READY_TO_SEND SENT");
  }

  /**
   * The Old Practice chose a day, its reminder never left, and the Request expired. The day is said
   * once in the History, and belongs to the link that is over.
   */
  @Test
  void theDayOfTheOldLinkDoesNotComeBack() {
    var which = all.opened();
    all.endLinkAt(which, "2027-01-11T12:00");
    RemindedRequests.chosen(which, "8/1/2027");
    assertThat(all.stored(which)).isEqualTo("- - 2027-01-08");
    assertThat(all.daysOfReminders("2027-01-09", "2027-01-12")).isEmpty();
    deadlines.run(
        PracticeScope.of(which.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
    assertThat(all.statusOf(which)).isEqualTo("CLOSED EXPIRED");
    var said = all.historyOf(which);
    assertThat(said).last().asString().startsWith("REMINDER_NEVER_LEFT JOB");

    assertDone(all.reopen(which));
    assertThat(all.stored(which)).isEqualTo("- - -");
    all.cleanUp();
    clock.forward(Duration.ofMinutes(1));
    var again = all.sendReopened(which);
    all.openAgain(again);
    assertThat(all.stored(again)).isEqualTo("- - -");
    all.cleanUp();
    assertThat(all.historyOf(which)).isEqualTo(said);
    // Its first reminder comes after the full time, as for every link.
    assertThat(all.daysOfReminders("2027-01-13", "2027-01-18")).containsExactly("2027-01-18");
  }

  // MANY

  /** In three ways, and however often somebody presses and undoes it. */
  @Test
  void aFourthSendingWithinADayIsRefused() {
    var which = all.opened();
    practices.replaceAddress(all.two(), which.entry(), "second@middle.example");
    which = all.sendAgain(withAddress(which, "second@middle.example"));
    all.close(which);
    assertDone(all.reopen(which));
    for (var i = 0; i < 2; i++) {
      assertDone(press(which));
      assertDone(undo(which));
    }
    which = all.sendReopened(which);
    all.close(which);
    clock.forward(Duration.ofHours(1));
    assertDone(all.reopen(which));

    var before = everything();
    var answer = press(which);
    assertRefused(answer, 429, "sending-limit");
    // The first of the three left 10 seconds after the start.
    answer.then().body("nextAt", equalTo("2026-12-25T01:00:10Z"));
    assertThat(everything()).isEqualTo(before);
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(1)).plusSeconds(9));
    assertRefused(press(which), 429, "sending-limit");
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(1)).plusSeconds(10));
    assertDone(press(which));
  }

  private Response press(Sent which) {
    return all.press(which.practice(), which.request(), "send", which.address());
  }

  private Response undo(Sent which) {
    var staff = practices.person(which.practice(), "STAFF");
    return postIn(
        practices.sessionOf(staff),
        RemindedRequests.path(which, "undo"),
        Map.of(
            "pressedBy",
            staff.email(),
            "version",
            Integer.parseInt(moment(which, "sending_version"))));
  }

  private static Sent withAddress(Sent which, String address) {
    return new Sent(which.practice(), which.entry(), which.request(), address, which.link());
  }

  /** FilesAcross can allow fewer. */
  @Test
  void theLimitIsASetting() {
    all.set(Setting.SENT_PER_DAY, 1);
    var which = all.sent();
    all.close(which);
    assertDone(all.reopen(which));
    assertRefused(press(which), 429, "sending-limit");
  }

  // ENDED_AGAIN and NOTICE

  /** The same dead link is a reason for one email, however often Staff open and close it. */
  @Test
  void theOldPracticeHearsOfAnEndOnceForEachLink() {
    var which = all.opened();
    all.close(which);
    emails.sendDue();
    assertThat(notices()).containsExactly("SENT");
    for (var i = 0; i < 2; i++) {
      clock.forward(Duration.ofMinutes(1));
      assertDone(all.reopen(which));
      assertThat(all.page(which).getString("stop.telling")).isEqualTo("NOBODY");
      all.close(which);
      assertThat(all.page(which).getString("told")).isEqualTo("EMAILED");
    }
    emails.sendDue();
    assertThat(notices()).hasSize(1);

    // With the next link, its end is news again. What has left stays, because it can come back.
    clock.forward(Duration.ofMinutes(1));
    assertDone(all.reopen(which));
    var again = all.sendReopened(which);
    assertThat(notices()).containsExactly("SENT");
    assertThat(all.page(again).getString("stop.telling")).isEqualTo("EMAIL");
    all.close(again);
    assertThat(all.page(again).getString("told")).isEqualTo("WAITING");
    emails.sendDue();
    assertThat(notices()).containsExactly("SENT", "SENT");
  }

  /** Nobody has told it that the time was over, so it hears of the end by Staff. */
  @Test
  void afterItExpiredTheOldPracticeHearsOfTheEndByStaff() {
    var which = all.opened();
    expire(which);
    assertDone(all.reopen(which));
    var page = all.page(which);
    assertThat(page.getString("stop.telling")).isEqualTo("EMAIL");
    move(which, Status.CLOSED, ClosedReason.WITHDRAWN);
    SentEmails.clear();
    emails.sendDue();
    assertThat(notices()).containsExactly("SENT");
    // And the Patient, that it was withdrawn.
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(people.left()).hasSize(1);
    assertThat(people.others())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(RemindedRequests.MAILBOX));
  }

  /** An email about the end that still waits would call the new request back. */
  @Test
  void anEmailAboutTheEndDoesNotLeaveAfterTheNextSending() {
    var which = all.opened();
    all.close(which);
    assertThat(notices()).containsExactly("WAITING");
    assertDone(all.reopen(which));
    assertThat(notices()).containsExactly("WAITING");
    all.sendReopened(which);
    assertThat(SentEmails.all())
        .noneMatch(email -> email.subject().toLowerCase(Locale.ROOT).contains("ended"));
    assertThat(notices()).isEmpty();
  }

  /** At once, and not only when somebody would send it: until then, it counts as one that waits. */
  @Test
  void anEmailAboutTheEndGoesWithTheNextSending() {
    var which = all.opened();
    all.close(which);
    assertDone(all.reopen(which));
    assertDone(press(which));
    assertThat(notices()).containsExactly("WAITING");
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(all.statusOf(which)).isEqualTo("SENT");
    assertThat(notices()).isEmpty();
  }

  /** What was told about the first end says nothing about the second. */
  @Test
  void whatWasToldBelongsToItsOwnEnd() {
    var which = all.opened();
    all.close(which);
    emails.sendDue();
    assertDone(all.reopen(which));
    clock.forward(Duration.ofMinutes(1));
    var again = all.sendReopened(which);
    practices.replaceAddress(all.two(), which.entry(), "third@middle.example");
    assertThat(all.page(again).getString("stop.telling")).isEqualTo("PHONE");
    all.close(again);
    assertThat(all.page(again).getString("told")).isEqualTo("NOT_TOLD");
  }

  // The question before closing

  /** What it says about opening again is what the server then does. */
  @Test
  void theQuestionSaysWhatTheServerThenAllows() {
    var which = all.opened();
    var page = all.page(which);
    assertThat(page.getString("stop.reopening.to")).isEqualTo("READY_TO_SEND");
    assertThat(page.getString("stop.reopening.day")).isEqualTo(LAST_DAY);

    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.access_grant SET expires_at = '2027-12-24' WHERE purpose = 'UPLOAD'\
        """);
    clock.stopAt(end());
    assertThat(all.page(which).getString("stop.reopening.why")).isEqualTo("SIGNATURE_TOO_OLD");
    all.close(which);
    assertCannot(all.reopen(which), "SIGNATURE_TOO_OLD");
  }

  // STOPPED, TWICE, OLD_PAGE, DELETED

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void withoutNewRequestsItStaysClosed(boolean isSuspended) throws Exception {
    var which = all.opened();
    expire(which);
    var press = all.toReopen(which, "STAFF");
    // Also when that happens while it waits for its turn.
    var change =
        isSuspended
            ? "UPDATE core.practice SET status = 'SUSPENDED'"
            : "UPDATE core.practice_product SET switched_on = false";
    var code = isSuspended ? "practice-suspended" : "product-off";
    assertRefused(helper.whileItChanges(HOLD + ";" + change, press::get), 403, code);
    assertRefused(press.get(), 403, code);
    assertThat(all.statusOf(which)).isEqualTo("CLOSED EXPIRED");
    assertThat(outside()).doesNotContain("REQUEST_REOPENED");
  }

  @Test
  void twoPeopleAtOnceOpenItOnce() throws Exception {
    var which = all.opened();
    expire(which);
    var staff = all.toReopen(which, "STAFF");
    var admin = all.toReopen(which, "PRACTICE_ADMIN");
    helper.asAdministrator("TRUNCATE core.history, core.outside_entry");
    for (var answer : helper.<Response>whileLocked(HOLD, staff::get, admin::get)) {
      assertDone(answer.get());
    }
    // And once more, because the answer was lost.
    assertDone(staff.get());
    assertThat(statuses(which)).hasSize(1);
    assertThat(outside()).containsExactly("REQUEST_REOPENED");
  }

  /** It closed again since the page was loaded, or it went on. */
  @Test
  void anOldPageOpensNothing() {
    var which = all.opened();
    expire(which);
    var old = all.toReopen(which, "STAFF");
    clock.forward(Duration.ofSeconds(1));
    assertDone(all.reopen(which));
    clock.forward(Duration.ofSeconds(1));
    all.close(which);
    var before = everything();
    assertRefused(old.get(), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);

    assertDone(all.reopen(which));
    clock.forward(Duration.ofSeconds(1));
    all.sendReopened(which);
    assertRefused(old.get(), 409, "request-changed");
    assertThat(all.statusOf(which)).isEqualTo("SENT");
  }

  /** What was never closed isn't opened, and says nothing else. */
  @Test
  void oneThatIsOpenStaysAsItIs() {
    var which = all.opened();
    assertRefused(all.reopen(which), 409, "request-changed");
    assertThat(all.statusOf(which)).isEqualTo("OPENED");
  }

  @Test
  void whatIsGoneOrNotTheirsIsNotFound() {
    var which = unsigned();
    all.close(which);
    var press = all.toReopen(which, "STAFF");
    var theirs = all.two();
    var staff = practices.person(theirs, "STAFF");
    var since = all.page(which).getString("since");
    var path = "/api/staff/practices/%s/requests/%s/reopen";
    assertRefused(
        postIn(
            practices.sessionOf(staff),
            path.formatted(theirs.id(), which.request()),
            Map.of("pressedBy", staff.email(), "since", since)),
        404,
        "not-found");
    var body = new LinkedHashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("since", since);
    var own = practices.person(all.one(), "STAFF");
    // Somebody else has signed in on this computer since.
    assertRefused(
        postIn(practices.sessionOf(own), path.formatted(all.one().id(), which.request()), body),
        404,
        "not-found");
    body.remove("since");
    body.put("pressedBy", own.email());
    assertRefused(
        postIn(practices.sessionOf(own), path.formatted(all.one().id(), which.request()), body),
        400,
        "bad-request");

    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        DELETE FROM transfers.request WHERE id = '%s'\
        """
            .formatted(which.request()));
    assertRefused(press.get(), 404, "not-found");
  }

  /** The nightly deletion at the same moment. Whoever comes first to the form wins. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void oneThatIsBeingDeletedIsOpenedOrGone(boolean isDeletedFirst) throws Exception {
    var which = unsigned();
    all.close(which);
    clock.forward(Duration.ofDays(31));
    // The database notes that moment with its own clock, and deletes nothing that ended just now.
    helper.asAdministrator(
        "UPDATE transfers.request SET closed_at = now() - interval '144 hours' WHERE status = 'CLOSED'");
    var press = all.toReopen(which, "STAFF");
    var disposal =
        new Disposal(
            new Transactions(helper.disposalDatabase()), new Gate(), new History(clock), clock);
    var due =
        new Disposal.Due(UUID.fromString(which.request()), PracticeScope.of(which.practice().id()));
    Callable<Object> deleting = () -> disposal.delete(due);
    Callable<Object> opening = press::get;
    var hold =
        "SELECT 1 FROM transfers.signing_pack WHERE id = '%s' FOR UPDATE"
            .formatted(all.one().signingPack());
    var results =
        isDeletedFirst
            ? helper.whileLocked(hold, deleting, opening)
            : helper.whileLocked(hold, opening, deleting);
    if (isDeletedFirst) {
      assertThat(results.getFirst().get()).isEqualTo(Disposal.Result.DELETED);
      assertRefused((Response) results.getLast().get(), 404, "not-found");
    } else {
      assertDone((Response) results.getFirst().get());
      assertThat(results.getLast().get()).isEqualTo(Disposal.Result.NOT_DUE);
      assertThat(all.statusOf(which)).isEqualTo("WAITING_FOR_SIGNATURE");
    }
  }

  /**
   * Whoever has the form open signs only what it says. So it is never signed for more than that.
   */
  @Test
  void aFormThatIsOpenIsntSignedForOneThatWasOpenedAgain() {
    emailed.prepare();
    var practice = emailed.both().one();
    var which =
        new Sent(practice, practice.directoryEntry(), emailed.requests().getFirst(), null, null);
    move(which, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    var form = emailed.openCode(emailed.code("TABLET"));
    form.look().then().statusCode(200);
    var seen = form.drawn();
    clock.forward(Duration.ofSeconds(1));
    move(which, Status.WAITING_FOR_SIGNATURE, null);
    assertRefused(form.call("sign", seen), 409, "pack-changed");
    assertThat(all.statusOf(which)).isEqualTo("WAITING_FOR_SIGNATURE");
    // With the words that it has now, it is signed for both.
    form.sign().then().statusCode(204);
    assertThat(all.statusOf(which)).isEqualTo("READY_TO_SEND");
  }

  /** All of it or nothing. */
  @ParameterizedTest
  @ValueSource(strings = {"core.history", "core.outside_entry", "transfers.request"})
  void aFaultAtAnyStepKeepsItClosed(String table) {
    var which = all.opened();
    expire(which);
    var press = all.toReopen(which, "STAFF");
    var before = everything();
    helper.asAdministrator(
        """
        CREATE FUNCTION public.invented_fault() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_fault AFTER INSERT OR UPDATE ON %s
          FOR EACH ROW EXECUTE FUNCTION public.invented_fault()\
        """
            .formatted(table));
    try {
      assertThat(press.get().statusCode()).isGreaterThanOrEqualTo(500);
    } finally {
      helper.asAdministrator("DROP FUNCTION public.invented_fault() CASCADE");
    }
    assertThat(everything()).isEqualTo(before);
    assertDone(press.get());
  }

  /**
   * RESTORED: the steps that the log has, done in the order of their numbers to the copy from
   * before the end. This is what the guide for a restore says.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theLogBringsAnOlderCopyToWhereItWas(boolean isSigned) {
    var which = isSigned ? all.opened() : unsigned();
    var copy = copyOf(which);
    all.close(which);
    clock.forward(Duration.ofSeconds(1));
    assertDone(all.reopen(which));
    var after = all.statusOf(which);
    var steps =
        helper.asAdministrator(
            "SELECT kind FROM core.outside_entry WHERE subject_id = '%s' ORDER BY number"
                .formatted(which.request()));
    assertThat(steps).containsExactly("REQUEST_CLOSED", "REQUEST_REOPENED");

    bringBack(copy);
    assertThat(all.statusOf(which)).isEqualTo(isSigned ? "OPENED" : "WAITING_FOR_SIGNATURE");
    if (isSigned) {
      which.link().reopen().then().body("state", equalTo("WORKS"));
    }
    for (var step : steps) {
      replay(which, step);
    }
    assertThat(all.statusOf(which)).isEqualTo(after);
    assertThat(moment(which, "delete_at")).isEqualTo("none");
    if (isSigned) {
      which.link().reopen().then().body("state", equalTo("ENDED"));
    }
  }

  /** The signature got too old meanwhile, so the step is refused, and it stays closed. */
  @Test
  void aStepOfTheLogThatTheRuleRefusesLeavesItClosed() {
    var which = all.opened();
    var copy = copyOf(which);
    all.close(which);
    assertDone(all.reopen(which));
    bringBack(copy);
    clock.stopAt(end());
    replay(which, "REQUEST_CLOSED");
    assertThatThrownBy(() -> replay(which, "REQUEST_REOPENED"))
        .isInstanceOf(SignatureTooOldException.class);
    assertThat(all.statusOf(which)).isEqualTo("CLOSED CLOSED_BY_STAFF");
    // Staff closed it, so this is what it says for every link that it ever had.
    which.link().reopen().then().body("state", equalTo("STOPPED"));
  }

  private void replay(Sent which, String step) {
    transactions.run(
        PracticeScope.of(which.practice().id()),
        connection -> {
          var isEnd = step.equals("REQUEST_CLOSED");
          lifecycle.change(
              connection,
              Actor.JOB,
              UUID.fromString(which.request()),
              isEnd
                  ? Status.CLOSED
                  : which.link() == null ? Status.WAITING_FOR_SIGNATURE : Status.READY_TO_SEND,
              isEnd ? ClosedReason.CLOSED_BY_STAFF : null);
          return null;
        });
  }

  /** The rows of a Request and of its links, as a backup has them. */
  private List<String> copyOf(Sent which) {
    return List.of(
        which.request(),
        all.ask(
            "SELECT to_jsonb(r)::text FROM transfers.request r WHERE id = '%s'"
                .formatted(which.request())),
        all.ask(
            "SELECT coalesce(jsonb_agg(g), '[]')::text FROM core.access_grant g WHERE subject_id = '%s'"
                .formatted(which.request())));
  }

  /** Behind the back of the database, as a restored one has them. */
  private void bringBack(List<String> copy) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request r SET (status, status_since, closed_reason, closed_choice, closed_note,
            closed_at, delete_at, sign_by, send_by) = (SELECT b.status, b.status_since,
            b.closed_reason, b.closed_choice, b.closed_note, b.closed_at, b.delete_at, b.sign_by,
            b.send_by FROM jsonb_populate_record(NULL::transfers.request, '%2$s') b) WHERE id = '%1$s';
        UPDATE core.access_grant g SET ended_at = b.ended_at, end_reason = b.end_reason
          FROM jsonb_populate_recordset(NULL::core.access_grant, '%3$s') b WHERE b.id = g.id\
        """
            .formatted(copy.get(0), copy.get(1), copy.get(2)));
  }

  // What the page remembers, and the order of ends and openings

  /** What Staff press at the end of a Request, with what this page said. */
  private Callable<Response> toStop(Sent which, JsonPath page, String how, String choice) {
    var staff = practices.person(which.practice(), "STAFF");
    var body = new LinkedHashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("status", page.getString("status"));
    body.put("since", page.getString("since"));
    body.put("telling", page.getString("stop.telling"));
    if (choice != null) {
      body.put("choice", choice);
    }
    var session = practices.sessionOf(staff);
    return () -> postIn(session, RemindedRequests.path(which, how), body);
  }

  private Response stop(Sent which, String how, String choice) throws Exception {
    return toStop(which, all.page(which), how, choice).call();
  }

  /** The Patient changed their mind after somebody had closed it. Then nobody can send it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whoeverWithdrawsAClosedOneOpensItFirst(boolean isSigned) throws Exception {
    helper.asAdministrator("TRUNCATE core.outside_entry");
    var which = isSigned ? all.opened() : unsigned();
    var old = toStop(which, all.page(which), "withdraw", null);
    all.close(which);
    assertRefused(old.call(), 409, "request-ended");
    clock.forward(Duration.ofSeconds(1));
    assertDone(all.reopen(which));
    assertDone(stop(which, "withdraw", null));
    assertThat(all.statusOf(which)).isEqualTo("CLOSED WITHDRAWN");
    assertCannot(all.reopen(which), "WITHDRAWN");
    assertThat(outside())
        .containsExactly("REQUEST_CLOSED", "REQUEST_REOPENED", "REQUEST_WITHDRAWN");
  }

  /** A colleague closed it for another reason, and the check of the Patient still counted. */
  @Test
  void whoeverDoesNotBelieveThePatientOfAClosedOneOpensItFirst() throws Exception {
    var which = all.opened();
    var old = toStop(which, all.page(which), "close", "NOT_BELIEVED");
    all.close(which);
    assertRefused(old.call(), 409, "request-ended");
    assertThat(
            all.ask(
                "SELECT state FROM transfers.patient_check WHERE pack_id = '%s'"
                    .formatted(all.one().signingPack())))
        .isEqualTo("RECORDED");
    clock.forward(Duration.ofSeconds(1));
    assertDone(all.reopen(which));
    assertDone(stop(which, "close", "NOT_BELIEVED"));
    assertThat(
            all.ask(
                "SELECT state FROM transfers.patient_check WHERE pack_id = '%s'"
                    .formatted(all.one().signingPack())))
        .isEqualTo("NOT_BELIEVED");
    clock.forward(Duration.ofSeconds(1));
    assertDone(all.reopen(which));
    assertThat(all.page(which).getList("sending.missing", String.class))
        .containsExactly("PATIENT_CHECK");
  }

  /** The answer was lost, a colleague opened it again, and then somebody presses once more. */
  @ParameterizedTest
  @CsvSource({
    "withdraw, false, false",
    "close, false, false",
    "close, true, false",
    "withdraw, true, true",
    "close, true, true"
  })
  void aSecondPressDoesNotUndoWhatAColleagueOpened(String how, boolean wasSent, boolean isSentAgain)
      throws Exception {
    var which = all.opened();
    if (!wasSent) {
      all.close(which);
      clock.forward(Duration.ofSeconds(1));
      assertDone(all.reopen(which));
    }
    var choice = how.equals("close") ? "NOT_REACHED" : null;
    var press = toStop(which, all.page(which), how, choice);
    if (how.equals("withdraw")) {
      // A withdrawn one is never opened again, so here somebody closed it.
      all.close(which);
      assertRefused(press.call(), 409, "request-ended");
    } else {
      assertDone(press.call());
      // While nothing has happened since, the same press counts once.
      assertDone(press.call());
    }
    clock.forward(Duration.ofSeconds(1));
    assertDone(all.reopen(which));
    if (isSentAgain) {
      which = all.sendReopened(which);
      all.openAgain(which);
    }
    var status = all.statusOf(which);
    var before = everything();
    assertRefused(press.call(), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
    assertThat(all.statusOf(which)).isEqualTo(status);
  }

  /** What the Old Practice does after sending is no reason to ask again. */
  @Test
  void anAnswerOfTheOldPracticeStillStopsNoWithdrawal() throws Exception {
    var which = all.sent();
    all.close(which);
    clock.forward(Duration.ofSeconds(1));
    assertDone(all.reopen(which));
    var again = all.sendReopened(which);
    var press = toStop(again, all.page(again), "withdraw", null);
    clock.forward(Duration.ofSeconds(1));
    all.openAgain(again);
    all.move(again, Status.REFUSED);
    assertDone(press.call());
    assertThat(all.statusOf(again)).isEqualTo("CLOSED WITHDRAWN");
  }

  /** The answer was lost, and a colleague sent it meanwhile. It was opened all the same. */
  @Test
  void openingIsDoneAlsoWhenSomebodyHasSentItSince() {
    var which = all.opened();
    expire(which);
    var press = all.toReopen(which, "STAFF");
    clock.forward(Duration.ofSeconds(1));
    assertDone(press.get());
    all.sendReopened(which);
    var before = everything();
    assertDone(press.get());
    assertThat(everything()).isEqualTo(before);
    assertThat(all.statusOf(which)).isEqualTo("SENT");
  }

  /**
   * Pressing twice is told from a later end by the History. So the entry of an end is never earlier
   * than what the page shows as its moment, here with the real clock, which goes on in between.
   */
  @Test
  void theHistoryHasNoEndEarlierThanThePageSays() {
    // Not long ago, and then the clock runs, which nothing before the first end does here.
    clock.stopAt(Instant.now().truncatedTo(ChronoUnit.SECONDS).minus(Duration.ofHours(1)));
    var which = all.opened();
    clock.runNormally();
    for (var round = 0; round < 3; round++) {
      if (round == 0) {
        expire(which);
      } else {
        all.close(which);
      }
      assertNoEndEarlierThanShown(which);
      var press = all.toReopen(which, "STAFF");
      assertDone(press.get());
      // The one before it is no later end, and this one is no end that nobody saw.
      assertDone(press.get());
      if (round < 2) {
        all.close(which);
        assertRefused(press.get(), 409, "request-changed");
        assertDone(all.reopen(which));
      }
    }
  }

  private void assertNoEndEarlierThanShown(Sent which) {
    assertThat(
            all.ask(
                """
                SELECT count(*) || ' ' || bool_and(h.happened_at >= r.status_since)
                FROM transfers.request r JOIN LATERAL (SELECT happened_at FROM core.history
                  WHERE subject_id = r.id AND details #>> '{STATUS,NEW}' = 'CLOSED'
                  ORDER BY happened_at DESC LIMIT 1) h ON true WHERE r.id = '%s'\
                """
                    .formatted(which.request())))
        .isEqualTo("1 true");
  }

  /** Some clocks give parts of a microsecond, which the database rounds, up or down. */
  @ParameterizedTest
  @ValueSource(ints = {1, 499, 500, 999})
  void partsOfAMicrosecondMakeNoEndEarlier(int nanoseconds) {
    var which = all.opened();
    for (var round = 0; round < 2; round++) {
      clock.forward(Duration.ofSeconds(1));
      clock.stopAt(clock.instant().truncatedTo(ChronoUnit.SECONDS).plusNanos(nanoseconds));
      all.close(which);
      assertNoEndEarlierThanShown(which);
      var press = all.toReopen(which, "STAFF");
      assertDone(press.get());
      assertDone(press.get());
    }
  }

  /** The page begins anew with each opening. It knows them by the newest entry of this kind. */
  @Test
  void eachOpeningIsTheNewestOfItsKindOnThePage() {
    var which = all.opened();
    var found = new ArrayList<String>();
    for (var round = 0; round < 2; round++) {
      clock.forward(Duration.ofSeconds(1));
      all.close(which);
      clock.forward(Duration.ofSeconds(1));
      assertDone(all.reopen(which));
      var page = all.page(which);
      found.add(page.getString("history.find { it.from == 'CLOSED' }.id"));
      assertThat(page.getString("history.find { it.from == 'CLOSED' }.at"))
          .isEqualTo(page.getString("since"));
    }
    assertThat(found).doesNotContainNull().doesNotHaveDuplicates();
  }

  // The form for whoever signs

  /** It names one more, as when Staff add one. So the old words aren't signed by email. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anEmailedFormEndsWhenItNamesOneMore(boolean hasLeft) {
    emailed.prepare();
    var practice = emailed.both().one();
    var which =
        new Sent(practice, practice.directoryEntry(), emailed.requests().getFirst(), null, null);
    move(which, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    // The Patient hears of it, and that isn't the email with the form.
    emails.sendDue();
    assertThat(people.left()).hasSize(1);
    clock.forward(Duration.ofSeconds(1));
    if (hasLeft) {
      SentEmails.clear();
      var token = emailed.link();
      var form = emailed.open(token);
      move(which, Status.WAITING_FOR_SIGNATURE, null);
      form.look().then().statusCode(401);
      assertRefused(EmailedForm.give(null, token, EmailedForm.RIGHT), 403, "link-refused");
    } else {
      emailed.send(EmailedForm.SIGNER).then().statusCode(204);
      assertThat(emailed.waiting()).isEqualTo("1");
      move(which, Status.WAITING_FOR_SIGNATURE, null);
      assertThat(emailed.waiting()).isEqualTo("0");
      SentEmails.clear();
      emails.sendDue();
      assertThat(SentEmails.all()).isEmpty();
    }
    assertThat(emailed.grants()).last().asString().endsWith("CHANGED");
    // Staff see that it must be emailed again, and the next one is signed for both.
    assertThat(emailed.state()).isEqualTo("CHANGED");
    emailed.open(emailed.link()).sign().then().statusCode(204);
    assertThat(all.statusOf(which)).isEqualTo("READY_TO_SEND");
  }

  /** Closed before the signature, opened, signed, and then closed and opened once more. */
  @Test
  void onceItIsSignedItGoesBackToReady() {
    emailed.prepare();
    var practice = emailed.both().one();
    var which =
        new Sent(practice, practice.directoryEntry(), emailed.requests().getFirst(), null, null);
    move(which, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    clock.forward(Duration.ofSeconds(1));
    move(which, Status.WAITING_FOR_SIGNATURE, null);
    emailed.openCode(emailed.code("TABLET")).sign().then().statusCode(204);
    clock.forward(Duration.ofSeconds(1));
    move(which, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertThat(moment(which, "delete_at")).isEqualTo("none");
    clock.forward(Duration.ofSeconds(1));
    move(which, Status.READY_TO_SEND, null);
    assertThat(all.statusOf(which)).isEqualTo("READY_TO_SEND");
  }

  // More about the email of the end

  /** Somebody opened it before the email left. It still tells what is true: that link is over. */
  @Test
  void anEmailAboutTheEndLeavesWhenItWasOnlyOpenedAgain() {
    var which = all.opened();
    all.close(which);
    assertDone(all.reopen(which));
    emails.sendDue();
    assertThat(notices()).containsExactly("SENT");
  }

  /** A worker had it at the moment when somebody sent the Request again. */
  @Test
  void anEmailAboutTheEndThatIsBeingSentIsNotTriedAgainAfterTheNextSending() {
    var which = all.opened();
    all.close(which);
    helper.asAdministrator(
        "UPDATE core.email SET tries = 1, due_at = '%s' WHERE template = 'REQUEST_ENDED'"
            .formatted(clock.instant().plusSeconds(60)));
    assertDone(all.reopen(which));
    all.sendReopened(which);
    assertThat(notices()).containsExactly("WAITING");
    clock.forward(Duration.ofMinutes(5));
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(all.page(which).getList("history.event", String.class))
        .doesNotContain("ENDED_EMAIL_NOT_DELIVERED");
    assertThat(notices()).doesNotContain("WAITING");
  }

  /**
   * After the first end somebody was asked to phone. They aren't asked again, nor is it emailed.
   */
  @Test
  void afterACallTheOldPracticeIsToldNothingMore() {
    var which = all.opened();
    practices.replaceAddress(all.two(), which.entry(), remember("third@middle.example"));
    assertThat(all.page(which).getString("stop.telling")).isEqualTo("PHONE");
    all.close(which);
    clock.forward(Duration.ofSeconds(1));
    assertDone(all.reopen(which));
    assertThat(all.page(which).getString("stop.telling")).isEqualTo("NOBODY");
    all.close(which);
    assertThat(all.page(which).getString("told")).isEqualTo("NOT_TOLD");
    assertThat(notices()).isEmpty();
  }

  /** A suspension keeps the email, and the opening and the next end don't make a second one. */
  @Test
  void anEmailThatWaitsForTheEndOfASuspensionLeavesOnce() {
    var which = all.opened();
    all.close(which);
    helper.asAdministrator("UPDATE core.practice SET status = 'SUSPENDED'");
    emails.sendDue();
    assertThat(notices()).containsExactly("WAITING");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    assertDone(all.reopen(which));
    all.close(which);
    clock.forward(Duration.ofHours(1));
    emails.sendDue();
    assertThat(notices()).containsExactly("SENT");
  }

  // More about the limit and about what was chosen for the sending

  /** Only what can have arrived counts. Nobody knows that better than the outbox. */
  @ParameterizedTest
  @CsvSource({
    "removed, true",
    "NOT_TRIED, true",
    "FAILED, false",
    "WAITING, false",
    "SENT, false",
    "RETURNED, false"
  })
  void whatNeverLeftIsNoSending(String what, boolean isAllowed) {
    all.set(Setting.SENT_PER_DAY, 1);
    var which = all.sent();
    all.close(which);
    assertDone(all.reopen(which));
    var email = " WHERE template = 'REQUEST'";
    helper.asAdministrator(
        switch (what) {
          case "removed" -> "DELETE FROM core.email" + email;
          case "NOT_TRIED", "RETURNED" ->
              "UPDATE core.email SET report = '%s'".formatted(what) + email;
          case "FAILED" -> "UPDATE core.email SET state = 'FAILED', message_id = NULL" + email;
          case "WAITING" ->
              "UPDATE core.email SET state = 'WAITING', message_id = NULL, recipient = 'a@old.example',"
                  + " subject = 'A', body = 'A', sender_name = 'A', reply_to = 'a@clinic.example'"
                  + email;
          default -> "SELECT 1";
        });
    if (isAllowed) {
      assertDone(press(which));
    } else {
      assertRefused(press(which), 429, "sending-limit");
    }
  }

  /** Both limits are reached, and only after the later one it can be sent. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theLaterOfBothLimitsCounts(boolean isOfPressingLater) {
    // The smallest that there is. The first one and four that somebody undid.
    all.set(Setting.SENDINGS_PER_DAY, 5);
    var which = all.sent();
    all.close(which);
    assertDone(all.reopen(which));
    for (var time = 0; time < 4; time++) {
      assertDone(press(which));
      assertDone(undo(which));
    }
    all.set(Setting.SENT_PER_DAY, 1);
    var later = clock.instant().plus(Duration.ofHours(2));
    // One of both is two hours later than the other.
    helper.asAdministrator(
        isOfPressingLater
            ? "UPDATE core.history SET happened_at = '%s' WHERE type = 'SENDING_STARTED'"
                .formatted(later)
            : "UPDATE transfers.request_sending SET sent_at = '%s'".formatted(later));
    clock.stopAt(later.plusSeconds(1));
    var answer = press(which);
    assertRefused(answer, 429, "sending-limit");
    answer.then().body("nextAt", equalTo(later.plus(Duration.ofDays(1)).toString()));
  }

  /** "Urgent" was for the time before. Whoever ticks it now has it also after "Undo". */
  @Test
  void urgentIsChosenAnew() {
    var which = all.opened();
    helper.asAdministrator("UPDATE transfers.request SET is_urgent = true, sent_urgent = true");
    all.close(which);
    assertDone(all.reopen(which));
    assertThat(moment(which, "is_urgent")).isEqualTo("false");
    var staff = practices.person(which.practice(), "STAFF");
    assertDone(
        postIn(
            practices.sessionOf(staff),
            RemindedRequests.path(which, "send"),
            Map.of(
                "pressedBy",
                staff.email(),
                "address",
                which.address(),
                "urgent",
                true,
                "version",
                Integer.parseInt(moment(which, "sending_version")))));
    assertDone(undo(which));
    assertThat(all.page(which).getBoolean("sending.urgent")).isTrue();
    assertThat(moment(which, "is_urgent")).isEqualTo("true");
  }

  /** The setting changed while it was closed. It keeps the day that Staff read. */
  @ParameterizedTest
  @ValueSource(ints = {1, 12})
  void aNewTimeForSendingChangesNoStoredDay(int months) {
    var which = all.sent();
    var before = moment(which, "send_by");
    all.close(which);
    all.set(Setting.REQUEST_TO_SEND, months);
    assertThat(says(which)).isEqualTo("READY_TO_SEND " + LAST_DAY + " false -");
    assertDone(all.reopen(which));
    assertThat(moment(which, "send_by")).isEqualTo(before);
  }

  /** What an Old Practice sent in an earlier round is the practice's, with its own time. */
  @Test
  void anEarlierRoundStaysOverAllOfIt() {
    var which = all.opened();
    helper.asAdministrator(
        """
        INSERT INTO transfers.delivery (id, request_id, round, state, made_at, kind, sender_name,
          press, sent_at, practice_id)
        SELECT gen_random_uuid(), id, 1, 'SENT', '%1$s', 'FULL', 'Rita Receptionist',
          gen_random_uuid(), '%1$s', practice_id FROM transfers.request WHERE id = '%2$s'\
        """
            .formatted(clock.instant(), which.request()));
    var rows = "SELECT d::text FROM transfers.delivery d";
    var before = helper.asAdministrator(rows);
    all.close(which);
    clock.forward(Duration.ofDays(1));
    assertDone(all.reopen(which));
    all.sendReopened(which);
    assertThat(helper.asAdministrator(rows)).isEqualTo(before);
  }

  // More about lists, other Requests and the form that takes its place

  @Test
  void everyListShowsWhereItIsNow() {
    var which = all.opened();
    all.close(which);
    assertThat(lists(which)).isEqualTo("- CLOSED CLOSED -");
    assertDone(all.reopen(which));
    assertThat(lists(which)).isEqualTo("READY_TO_SEND - READY_TO_SEND READY_TO_SEND");
  }

  /** The open list, the finished one, the search and the Map. */
  private String lists(Sent which) {
    var staff = practices.person(which.practice(), "STAFF");
    var session = practices.sessionOf(staff);
    var base = "/api/staff/practices/%s/requests/".formatted(which.practice().id());
    var find = "requests.find { it.id == '%s' }.status".formatted(which.request());
    var reference = which.link().asked().reference();
    return Stream.of(
            postIn(session, base + "list", Map.of("list", "OPEN")).jsonPath().getString(find),
            postIn(session, base + "list", Map.of("list", "FINISHED")).jsonPath().getString(find),
            postIn(session, base + "search", Map.of("text", reference, "statuses", List.of()))
                .jsonPath()
                .getString(
                    "found.request.find { it.id == '%s' }.status".formatted(which.request())),
            SignInHelper.getIn(session, base + "open").jsonPath().getString(find))
        .map(status -> status == null ? "-" : status)
        .reduce((before, next) -> before + " " + next)
        .orElseThrow();
  }

  /** Before Staff close it, they read that another one to the same Old Practice is in the way. */
  @Test
  void theQuestionKnowsTheNewerRequest() {
    var which = all.sent();
    var other = all.sent();
    // The form has it once for each, so only a decision since then makes them the same.
    helper.asAdministrator(SAME.formatted(other.entry(), which.entry()));
    var page = all.page(which);
    assertThat(page.getString("stop.reopening.why")).isEqualTo("NEWER_REQUEST");
    assertThat(page.getString("stop.reopening.otherReference"))
        .isEqualTo(other.link().asked().reference());
    all.close(which);
    assertCannot(all.reopen(which), "NEWER_REQUEST");
  }

  private JsonPath pack(Practice practice) {
    var staff = practices.person(practice, "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/signing-packs/%s/open"
                .formatted(practice.id(), practice.signingPack()),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /**
   * A corrected form takes the place of those that are ready to be sent, so only these have what
   * the question needs. Others of the form wait, were sent or are closed.
   */
  @Test
  void theFormSaysItOnlyForThoseThatAreReady() {
    var ready = all.sent();
    all.close(ready);
    assertDone(all.reopen(ready));
    // So that the next email is the one of the next Request.
    emails.sendDue();
    var sent = all.sent();
    var closed = all.sent();
    all.close(closed);
    var waiting = unsigned();

    var page = pack(all.one());
    var closing = "requests.find { it.id == '%s' }.closing";
    for (var other : List.of(sent, closed, waiting)) {
      assertThat(page.getString("requests.find { it.id == '%s' }.id".formatted(other.request())))
          .isEqualTo(other.request());
      assertThat(page.getString(closing.formatted(other.request()))).isNull();
    }
    var said = closing.formatted(ready.request());
    assertThat(page.getString(said + ".since")).isEqualTo(all.page(ready).getString("since"));
    assertThat(page.getString(said + ".reopening.to")).isEqualTo("READY_TO_SEND");
    assertThat(page.getString(said + ".reopening.day")).isEqualTo(LAST_DAY);
  }

  /** The press with what the form said, after what changed between both. */
  private Response closeAsTheFormSaid(Sent which, JsonPath form) {
    var staff = practices.person(which.practice(), "STAFF");
    return postIn(
        practices.sessionOf(staff),
        RemindedRequests.path(which, "close"),
        Map.of(
            "pressedBy",
            staff.email(),
            "status",
            "READY_TO_SEND",
            "since",
            form.getString(
                "requests.find { it.id == '%s' }.closing.since".formatted(which.request())),
            "telling",
            all.page(which).getString("stop.telling"),
            "choice",
            "WRONG_DETAILS"));
  }

  /**
   * Whether it can be opened again changed between the page and the press. Closing it is right all
   * the same, and the page of the closed one says what is so now.
   */
  @Test
  void aLaterRuleDoesNotStopTheClosingAndIsSaidAfterwards() {
    var which = all.sent();
    all.close(which);
    assertDone(all.reopen(which));
    var form = pack(all.one());
    clock.stopAt(end());
    assertDone(closeAsTheFormSaid(which, form));
    assertThat(says(which)).isEqualTo("- " + LAST_DAY + " false SIGNATURE_TOO_OLD");
    assertCannot(all.reopen(which), "SIGNATURE_TOO_OLD");
  }

  /** But one that was sent, or closed and opened, since then isn't the one that the form showed. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatHappenedSinceTheFormWasShownStopsTheClosing(boolean isSent) {
    var which = all.sent();
    all.close(which);
    assertDone(all.reopen(which));
    var form = pack(all.one());
    clock.forward(Duration.ofSeconds(1));
    if (isSent) {
      all.sendReopened(which);
    } else {
      all.close(which);
      clock.forward(Duration.ofSeconds(1));
      assertDone(all.reopen(which));
    }
    var status = all.statusOf(which);
    assertRefused(closeAsTheFormSaid(which, form), 409, "request-changed");
    assertThat(all.statusOf(which)).isEqualTo(status);
  }

  // More at the same moment

  private static String held(Sent which) {
    return "SELECT 1 FROM transfers.request WHERE id = '%s' FOR UPDATE".formatted(which.request());
  }

  /** The gate had let it in, and the session ended while it waited for the Request. */
  @Test
  void whoIsSignedOutWhileWaitingOpensNothing() throws Exception {
    var which = all.opened();
    expire(which);
    var press = all.toReopen(which, "STAFF");
    var before = everything();
    var answer =
        helper.whileOneWaits(
            held(which), press::get, () -> helper.asAdministrator("DELETE FROM core.session"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(everything()).isEqualTo(before);
  }

  /** The time that counts is the one after the wait. */
  @Test
  void whoWaitsUntilTheSignatureIsTooOldOpensNothing() throws Exception {
    var which = all.opened();
    expire(which);
    clock.stopAt(end().minusSeconds(1));
    var press = all.toReopen(which, "STAFF");
    assertCannot(
        helper.whileOneWaits(HOLD, press::get, () -> clock.stopAt(end())), "SIGNATURE_TOO_OLD");
    assertThat(all.statusOf(which)).isEqualTo("CLOSED EXPIRED");
  }

  /** The other order of {@link #withoutNewRequestsItStaysClosed}. */
  @Test
  void whoeverOpensItBeforeNewRequestsAreStoppedHasOpenedIt() throws Exception {
    var which = all.opened();
    expire(which);
    var press = all.toReopen(which, "STAFF");
    Callable<Object> opening = press::get;
    Callable<Object> stopping =
        () -> {
          // With its own connection, because the helper needs its one to see who waits.
          try (var connection = helper.administratorDatabase().getConnection();
              var statement = connection.createStatement()) {
            return statement.executeUpdate(
                "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
                    .formatted(which.practice().id()));
          }
        };
    var results = helper.whileLocked(HOLD, opening, stopping);
    assertDone((Response) results.getFirst().get());
    assertThat(results.getLast().get()).isEqualTo(1);
    assertThat(all.statusOf(which)).isEqualTo("READY_TO_SEND");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
  }

  /**
   * Somebody signs for the others of the form at the moment when Staff open this one. It is never
   * ready to be sent without its name on the form.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void openingBesideTheSignatureOfTheOthers(boolean isSignedFirst) throws Exception {
    emailed.prepare();
    var practice = emailed.both().one();
    var which =
        new Sent(practice, practice.directoryEntry(), emailed.requests().getFirst(), null, null);
    var second =
        new Sent(
            practice,
            emailed.both().other().directoryEntry(),
            emailed.requests().getLast(),
            null,
            null);
    move(which, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    clock.forward(Duration.ofSeconds(1));
    var form = emailed.openCode(emailed.code("TABLET"));
    var seen = form.drawn();
    var staff = emailed.staff();
    var session = emailed.session();
    var since = helper.sinceOf(which.request());
    Callable<Response> opening =
        () ->
            postIn(
                session,
                RemindedRequests.path(which, "reopen"),
                Map.of("pressedBy", staff.email(), "since", since));
    Callable<Response> signing = () -> form.call("sign", seen);
    // Signing lets go once, to store the file. So it waits at its end, when it already has the
    // form.
    var results =
        isSignedFirst
            ? helper.whileLocked(
                "SELECT 1 FROM transfers.request WHERE id = '%s' FOR UPDATE"
                    .formatted(second.request()),
                signing,
                opening)
            : helper.whileLocked(HOLD, opening, signing);
    var signed = isSignedFirst ? results.getFirst().get() : results.getLast().get();
    var opened = isSignedFirst ? results.getLast().get() : results.getFirst().get();
    if (isSignedFirst) {
      assertDone(signed);
      assertCannot(opened, "NOT_ON_FORM");
      assertThat(all.statusOf(which)).isEqualTo("CLOSED CLOSED_BY_STAFF");
      assertThat(all.statusOf(second)).isEqualTo("READY_TO_SEND");
    } else {
      assertDone(opened);
      assertRefused(signed, 409, "pack-changed");
      assertThat(all.statusOf(which)).isEqualTo("WAITING_FOR_SIGNATURE");
      assertThat(all.statusOf(second)).isEqualTo("WAITING_FOR_SIGNATURE");
    }
    assertThat(
            all.ask(
                """
                SELECT count(*) FROM transfers.request r WHERE status = 'READY_TO_SEND'
                  AND NOT EXISTS (SELECT FROM transfers.signed_recipient n
                    WHERE (n.pack_id, n.entry_id) = (r.pack_id, r.entry_id))\
                """))
        .isEqualTo("0");
  }
}
