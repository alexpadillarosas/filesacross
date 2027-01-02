package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.DraftEnd;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.ReminderPlans;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The practice is told before the time of a link is over, and afterwards its Request closes (Story
 * 5.3, AD-10). Without anything else, a link works from 24 December to 22 February.
 */
@ServerTest
class LinkDeadlinesTest {

  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";
  private static final String WARNED =
      "LINK_END_WARNED JOB {\"DEADLINE\": {\"NEW\": \"%s\", \"OLD\": null}}";
  private static final String EXPIRED = "CLOSED EXPIRED";
  private static final Duration SECOND = Duration.ofSeconds(1);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject EmailWorker emails;
  @Inject Transactions transactions;
  @Inject LinkDeadlines deadlines;
  @Inject RequestLifecycle lifecycle;
  @Inject UploadLinks links;
  @Inject ReminderPlans plans;
  @Inject Outbox outbox;
  @Inject DraftEnd drafts;
  @Inject Gate gate;

  @BeforeEach
  void twoPracticesWithSignedForms() {
    all.begin();
  }

  @AfterEach
  void asBefore() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS public.fail CASCADE");
    clock.runNormally();
  }

  private Sent sent(Status status) {
    if (status == Status.SENT) {
      return all.sent();
    }
    var which = all.opened();
    if (status != Status.OPENED) {
      all.move(which, status);
    }
    return which;
  }

  /** The hourly job, and then the emails. Gives those that left. */
  private List<Email> runAt(Instant moment) {
    clock.stopAt(moment);
    SentEmails.clear();
    all.cleanUp();
    emails.sendDue();
    return List.copyOf(SentEmails.all());
  }

  /** So many days before the end, at the same time of day in Sydney. */
  private Instant before(Sent which, int days) {
    return all.endOf(which).atZone(RemindedRequests.SYDNEY).minus(Period.ofDays(days)).toInstant();
  }

  private String inbox() {
    return all.ask(
        "SELECT address FROM core.reply_inbox WHERE practice_id = '%s' AND state = 'CONFIRMED'"
            .formatted(all.one().id()));
  }

  private List<String> waiting() {
    return helper.asAdministrator(
        """
        SELECT template || ' ' || state FROM core.email WHERE state IN ('WAITING', 'FAILED')
        ORDER BY template\
        """);
  }

  private List<String> warnings(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' AND type = 'LINK_END_WARNED' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(which.request()));
  }

  private Void onlyThisJob() {
    deadlines.run(PracticeScope.of(all.one().id()), clock.instant().plus(Duration.ofMinutes(1)));
    return null;
  }

  // WARN

  @ParameterizedTest
  @EnumSource(names = {"SENT", "OPENED", "CANNOT_UPLOAD"})
  void theInboxIsToldOnceSevenDaysBefore(Status status) {
    var which = sent(status);
    assertThat(runAt(before(which, 7).minus(SECOND))).isEmpty();
    assertThat(warnings(which)).isEmpty();

    assertThat(runAt(before(which, 7)))
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(inbox());
          assertThat(email.subject()).isEqualTo("A request ends soon");
          assertThat(email.text())
              .contains(which.link().asked().reference() + " ends on 22 February 2027.")
              .doesNotContain(
                  "Middle Clinic",
                  "Dubbo",
                  which.address(),
                  "Invented",
                  "patient",
                  "http",
                  which.link().token(),
                  all.one().name());
        });
    // Another server, and the next hours and days.
    assertThat(runAt(before(which, 7))).isEmpty();
    assertThat(runAt(before(which, 7).plus(Duration.ofHours(1)))).isEmpty();
    assertThat(runAt(before(which, 2))).isEmpty();
    assertThat(warnings(which)).containsExactly(WARNED.formatted("2027-02-22"));
    assertThat(all.statusOf(which)).isEqualTo(status.name());
  }

  /** Each is told of its own, and nobody of those of another practice. */
  @Test
  void anotherPracticeIsToldOfItsOwn() {
    var which = all.sent();
    // Both have the same one at first.
    helper.asAdministrator(
        "DELETE FROM core.reply_inbox WHERE practice_id = '%s'".formatted(all.two().id()));
    practices.checkInbox(all.two(), "other.inbox@clinic.example");
    var entry = all.entry("NSW");
    practices.confirmAddress(all.two(), entry, "desk@other.example");
    var other = all.send(all.two(), entry);
    var left = runAt(before(other, 7));
    assertThat(left).hasSize(2);
    assertThat(left)
        .filteredOn(email -> email.to().equals(inbox()))
        .singleElement()
        .satisfies(email ->
            assertThat(email.text())
                .contains(which.link().asked().reference())
                .doesNotContain(other.link().asked().reference()));
  }

  @ParameterizedTest
  @EnumSource(names = {"REFUSED", "BEING_CHECKED"})
  void whatDoesNotWaitForThemNeitherWarnsNorEnds(Status status) {
    var which = all.opened();
    all.move(which, status);
    assertThat(runAt(Instant.parse("2027-02-16T00:00:00Z"))).isEmpty();
    assertThat(runAt(Instant.parse("2027-06-16T00:00:00Z"))).isEmpty();
    assertThat(all.statusOf(which)).isEqualTo(status.name());
    assertThat(warnings(which)).isEmpty();
  }

  /** SHORT_LIFE: a warning time that is longer than half of the life. */
  @Test
  void aShortLifeIsWarnedAboutHalfway() {
    all.set(Setting.UPLOAD_LINK, 14);
    all.set(Setting.UPLOAD_LINK_WARNING, 30);
    var which = all.sent();
    assertThat(runAt(before(which, 14).plus(Duration.ofHours(1)))).isEmpty();
    assertThat(runAt(before(which, 7).minus(SECOND))).isEmpty();
    assertThat(runAt(before(which, 7))).hasSize(1);
    // From then on, the life begins with the extension.
    all.extend(which, 0, "2027-02-06").then().statusCode(204);
    assertThat(runAt(before(which, 20))).isEmpty();
    assertThat(runAt(before(which, 18))).hasSize(1);
    assertThat(warnings(which)).hasSize(2);
  }

  /** WARNED_AGAIN: for the new end, and once. */
  @Test
  void anExtendedLinkIsWarnedAboutAgain() {
    var which = all.sent();
    clock.stopAt(before(which, 7));
    all.cleanUp();
    assertThat(waiting()).containsExactly("LINK_ENDS_SOON WAITING");
    // It waits, and names a day that isn't true any more.
    all.extend(which, 0, "2027-03-24").then().statusCode(204);
    assertThat(waiting()).isEmpty();
    assertThat(runAt(before(which, 30))).isEmpty();
    assertThat(runAt(before(which, 7).minus(SECOND))).isEmpty();
    assertThat(runAt(before(which, 7)))
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains("24 March 2027"));
    assertThat(runAt(before(which, 6))).isEmpty();
    assertThat(warnings(which))
        .containsExactly(WARNED.formatted("2027-02-22"), WARNED.formatted("2027-03-24"));
  }

  @Test
  void aLinkThatIsSentAgainIsWarnedAboutAgain() {
    var first = all.sent();
    var end = all.endOf(first);
    clock.stopAt(before(first, 7));
    all.cleanUp();
    assertThat(waiting()).containsExactly("LINK_ENDS_SOON WAITING");
    var which = sentAgain(first);
    assertThat(helper.asAdministrator("SELECT 1 FROM core.email WHERE template = 'LINK_ENDS_SOON'"))
        .isEmpty();
    assertThat(runAt(end.plus(SECOND))).isEmpty();
    assertThat(all.statusOf(which)).isEqualTo("SENT");
    assertThat(runAt(before(which, 7))).hasSize(1);
  }

  /** To the new address of the same Old Practice. */
  private Sent sentAgain(Sent first) {
    var next = remember("new.desk@middle.example");
    practices.replaceAddress(all.two(), first.entry(), next);
    return all.sendAgain(
        new Sent(first.practice(), first.entry(), first.request(), next, first.link()));
  }

  /** Whatever happens in between, a warning that waits isn't sent when it isn't true any more. */
  @ParameterizedTest
  @EnumSource(names = {"REFUSED", "CLOSED", "BEING_CHECKED"})
  void aWarningThatIsNotTrueAnyMoreIsNotSent(Status status) {
    var which = all.opened();
    clock.stopAt(before(which, 7));
    all.cleanUp();
    assertThat(waiting()).containsExactly("LINK_ENDS_SOON WAITING");
    all.move(
        which.practice(),
        which.request(),
        status,
        status == Status.CLOSED ? ClosedReason.CLOSED_BY_STAFF : null);
    assertThat(waiting()).noneMatch(line -> line.startsWith("LINK_ENDS_SOON"));
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> email.subject().equals("A request ends soon"));
  }

  /** The files weren't accepted, and nobody has told the practice of the day yet. */
  @Test
  void filesThatComeBackBringTheWarningThatWaited() {
    var which = all.opened();
    clock.stopAt(before(which, 7));
    all.cleanUp();
    all.move(which, Status.BEING_CHECKED);
    assertThat(runAt(before(which, 6))).isEmpty();
    all.move(which, Status.OPENED);
    assertThat(runAt(before(which, 5))).hasSize(1);
    assertThat(runAt(before(which, 3))).isEmpty();
  }

  @Test
  void filesThatComeBackBringNoSecondWarning() {
    var which = all.opened();
    assertThat(runAt(before(which, 7))).hasSize(1);
    all.move(which, Status.BEING_CHECKED);
    all.move(which, Status.OPENED);
    assertThat(runAt(before(which, 5))).isEmpty();
    assertThat(warnings(which)).hasSize(1);
  }

  /** It comes after the suspension, and names the day that moved by it. */
  @Test
  void afterASuspensionTheWarningNamesTheRightDay() {
    var which = all.sent();
    clock.stopAt(before(which, 7));
    all.cleanUp();
    practices.suspend(all.one());
    emails.sendDue();
    assertThat(waiting()).containsExactly("LINK_ENDS_SOON FAILED");
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        DELETE FROM core.practice_stop;
        UPDATE core.practice SET status = 'ACTIVE'\
        """);
    all.suspended("2027-02-15T12:00", "2027-02-17T12:00");
    assertThat(runAt(RemindedRequests.moment("2027-02-17T12:30")))
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains(" ends on 24 February 2027."));
  }

  /** WARNING_LOST: the next one a day later, as long as none went out. */
  @ParameterizedTest
  @ValueSource(strings = {"SUSPENDED", "NEVER_CHECKED", "TOO_MANY_TRIES"})
  void aWarningThatNeverWentOutIsRepeated(String why) {
    var which = all.sent();
    var first = before(which, 7);
    clock.stopAt(first);
    all.cleanUp();
    switch (why) {
      case "SUSPENDED" -> practices.suspend(all.one());
      case "NEVER_CHECKED" -> helper.asAdministrator("DELETE FROM core.practice_check");
      default -> helper.asAdministrator("UPDATE core.email SET tries = 6 WHERE state = 'WAITING'");
    }
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(waiting()).containsExactly("LINK_ENDS_SOON FAILED");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    practices.check(all.one(), "0255501199");

    assertThat(runAt(first.plus(Duration.ofDays(1)).minus(SECOND))).isEmpty();
    assertThat(runAt(first.plus(Duration.ofDays(1)))).hasSize(1);
    assertThat(runAt(first.plus(Duration.ofDays(3)))).isEmpty();
    assertThat(waiting()).isEmpty();
  }

  /** Nobody can be told, and the time goes on. Somebody who can be told later still is. */
  @Test
  void withoutACheckedInboxNobodyIsTold() {
    var which = all.sent();
    helper.asAdministrator("DELETE FROM core.practice_check");
    helper.asAdministrator("DELETE FROM core.reply_inbox");
    assertThat(runAt(before(which, 7))).isEmpty();
    assertThat(warnings(which)).isEmpty();
    practices.checkInbox(all.one(), "later.inbox@clinic.example");
    assertThat(runAt(before(which, 3)))
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo("later.inbox@clinic.example"));
    helper.asAdministrator("DELETE FROM core.practice_check");
    runAt(all.endOf(which));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
  }

  // EXPIRE

  @ParameterizedTest
  @EnumSource(names = {"SENT", "OPENED", "CANNOT_UPLOAD"})
  void nobodyExtendsItAndItEnds(Status status) {
    var which = sent(status);
    runAt(all.endOf(which).minus(SECOND));
    assertThat(all.statusOf(which)).isEqualTo(status.name());

    helper.asAdministrator("TRUNCATE core.history, core.outside_entry");
    assertOnlyThePatientHears(which, runAt(all.endOf(which)));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', type, actor_kind, details) FROM core.history WHERE"
                    + " subject_id = '%s'".formatted(which.request())))
        .containsExactly(
            "REQUEST_STATUS_CHANGED JOB {\"REASON\": \"EXPIRED\", \"STATUS\": {\"NEW\":"
                + " \"CLOSED\", \"OLD\": \"%s\"}}".formatted(status),
            "PERSON_EMAILED JOB {\"CHOICE\": \"PROBLEM\", \"SIGNER\": \"PATIENT\"}");
    // Nothing of the link works, and the copy outside the database knows it.
    assertThat(
            helper.asAdministrator(
                """
                SELECT (SELECT count(*) FROM core.access_grant WHERE purpose = 'UPLOAD'
                    AND ended_at IS NULL)
                  || ' ' || (SELECT count(*) FROM core.link_visit)
                  || ' ' || (SELECT count(*) FROM core.access_code WHERE purpose = 'OPEN_LINK'
                    AND ended_at IS NULL)
                  || ' ' || (SELECT count(*) FROM core.email WHERE state = 'WAITING')\
                """))
        .containsExactly("0 0 0 0");
    assertThat(helper.asAdministrator("SELECT kind || ' ' || subject_id FROM core.outside_entry"))
        .containsExactly("REQUEST_EXPIRED " + which.request());
    assertThat(all.page(which).getString("closedReason")).isEqualTo("EXPIRED");
    assertThat(all.page(which).getString("linkTime")).isNull();
    runAt(clock.instant().plus(Duration.ofHours(1)));
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.outside_entry"))
        .containsExactly("1");
  }

  /** What was open or on its way until then: a browser, a code and two emails. */
  @Test
  void whatTheLinkOpenedEndsWithIt() {
    var which = all.opened();
    all.at("2026-12-29T11:00");
    all.openAgain(which);
    var code = which.link().reopen().jsonPath().getInt("codesSent");
    which
        .link()
        .post("/code", Map.of("token", which.link().token(), "codesSent", code))
        .then()
        .statusCode(200);
    all.another().runDue();
    assertThat(alive()).doesNotContain("0").hasSize(4);
    all.endLinkAt(which, "2026-12-29T11:10");
    all.at("2026-12-29T11:10");
    onlyThisJob();
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
    // The only email that waits says to the Patient that there is a problem.
    assertThat(waiting()).containsExactly("PERSON_PROBLEM WAITING");
    assertThat(alive()).containsExactly("0", "0", "0", "1");
  }

  /** Not the Old Practice, and not the practice, which can see it. */
  private void assertOnlyThePatientHears(Sent which, List<Email> emails) {
    assertThat(emails)
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to())
              .isEqualTo(
                  all.ask(
                      "SELECT patient_email FROM transfers.signing_pack WHERE id = '%s'"
                          .formatted(which.practice().signingPack())));
          assertThat(email.text()).contains("There is a problem with one of your requests.");
        });
  }

  /** Links, visits, codes and emails that wait. */
  private List<String> alive() {
    return List.of(
        all.ask(
            "SELECT count(*) FROM core.access_grant WHERE purpose = 'UPLOAD' AND ended_at IS NULL"),
        all.ask("SELECT count(*) FROM core.link_visit"),
        all.ask(
            "SELECT count(*) FROM core.access_code WHERE purpose = 'OPEN_LINK' AND ended_at IS"
                + " NULL"),
        all.ask("SELECT count(*) FROM core.email WHERE state = 'WAITING'"));
  }

  /** SERVER_OFF: the clock ends the link, and the page says the same before the job and after. */
  @Test
  void theLinkStopsAtItsMomentHoweverLateTheJobIs() {
    var which = all.opened();
    var end = all.endOf(which);
    clock.stopAt(end.minus(Duration.ofMillis(1)));
    which.link().reopen().then().statusCode(200).body("state", equalTo("WORKS"));
    clock.stopAt(end);
    var before = which.link().reopen();
    before
        .then()
        .statusCode(200)
        .body("state", equalTo("EXPIRED"))
        .body("practice.phone", equalTo("(02) 5550 1199"))
        .body("visit", nullValue());
    assertThat(which.link().post("/request", null).statusCode()).isEqualTo(401);
    assertThat(which.link().post("/files", null).statusCode()).isEqualTo(401);
    assertThat(which.link().post("/code", null).asString()).doesNotContain("WORKS");
    assertThat(all.statusOf(which)).isEqualTo("OPENED");

    assertOnlyThePatientHears(which, runAt(end.plus(Duration.ofDays(5))));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
    assertThat(warnings(which)).isEmpty();
    assertThat(which.link().reopen().asString()).isEqualTo(before.asString());
  }

  /** NO_LINK: its address was replaced, and nobody sent it again. */
  @Test
  void withoutALinkItEndsOnTheSameDay() {
    var which = all.sent();
    practices.replaceAddress(all.one(), which.entry(), "new.desk@middle.example");
    assertThat(all.page(which).getString("linkTime.why")).isEqualTo("NO_LINK");
    all.extend(which, 0, "2027-03-24").then().statusCode(409).body("code", equalTo("link-ended"));
    assertThat(runAt(before(which, 7))).hasSize(1);
    runAt(all.endOf(which).minus(SECOND));
    assertThat(all.statusOf(which)).isEqualTo("SENT");
    runAt(all.endOf(which));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
    // That was another reason, and whoever has the link learns of the later one only.
    which.link().reopen().then().body("state", equalTo("EXPIRED"));
  }

  /** SENDING: it leaves with a new link, or the next run ends it. */
  @Test
  void whatIsAboutToLeaveWaits() {
    var which = all.sent();
    var end = all.endOf(which);
    all.isAboutToBeSentAgain(which);
    assertThat(all.page(which).getString("linkTime")).isNull();
    onlyAt(end);
    assertThat(all.statusOf(which)).isEqualTo("SENT");
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET sending_at = NULL, sending_next = NULL, sending_to = NULL,
          sending_by = NULL WHERE id = '%s'\
        """
            .formatted(which.request()));
    onlyAt(end.plus(Duration.ofHours(1)));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
  }

  private void onlyAt(Instant moment) {
    clock.stopAt(moment);
    onlyThisJob();
  }

  /** LOCKED: warned about, longer and still locked, and then over. */
  @Test
  void aLockedLinkIsTreatedLikeTheOthers() {
    var which = all.opened();
    helper.asAdministrator(
        "UPDATE core.access_grant SET locked_at = '%s' WHERE id = '%s'"
            .formatted(clock.instant(), which.link().link()));
    assertThat(runAt(before(which, 7))).hasSize(1);
    all.extend(which, 0, "2027-03-24").then().statusCode(204);
    which.link().reopen().then().body("state", equalTo("LOCKED"));
    assertThat(runAt(before(which, 7))).hasSize(1);
    runAt(all.endOf(which));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
    which.link().reopen().then().body("state", equalTo("EXPIRED"));
  }

  // HELD

  /** From 5 to 8 January there was a hold, and from 7 to 20 a suspension: 15 days together. */
  @Test
  void aHoldAndASuspensionMoveItOnceByTheTimeTogether() {
    var which = all.sent();
    var end = all.endOf(which);
    all.held(which.entry(), "2027-01-05T12:00", "2027-01-08T12:00");
    all.suspended("2027-01-07T12:00", "2027-01-20T12:00");
    all.at("2027-01-21T12:00");
    assertThat(all.endOf(which)).isEqualTo(end.plus(Duration.ofDays(15)));
    assertThat(runAt(before(which, 7).minus(SECOND))).isEmpty();
    assertThat(runAt(before(which, 7)))
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains("9 March 2027"));
    runAt(all.endOf(which).minus(SECOND));
    assertThat(all.statusOf(which)).isEqualTo("SENT");
    runAt(all.endOf(which));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
  }

  /** While it stands still, nobody is told of a day that moves, and nothing ends. */
  @Test
  void onHoldNothingHappensAndOneDayIsOneWarning() {
    var which = all.sent();
    var end = all.endOf(which);
    clock.stopAt(before(which, 8));
    practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
    assertThat(all.page(which).getBoolean("linkTime.onHold")).isTrue();
    assertThat(runAt(end.minus(Duration.ofDays(6)))).isEmpty();
    practices.takeBackAddress(which.entry());
    var moved = end.plus(Duration.ofDays(2));
    assertThat(all.endOf(which)).isEqualTo(moved);
    assertThat(runAt(before(which, 7))).hasSize(1);

    // Another hold just before the end moves it again, and asks for no other email.
    clock.stopAt(moved.minus(Duration.ofHours(1)));
    practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
    assertThat(runAt(moved.plus(Duration.ofHours(23)))).isEmpty();
    assertThat(all.statusOf(which)).isEqualTo("SENT");
    practices.takeBackAddress(which.entry());
    assertThat(all.endOf(which)).isEqualTo(moved.plus(Duration.ofDays(1)));
    assertThat(runAt(clock.instant())).isEmpty();
    runAt(all.endOf(which).minus(SECOND));
    assertThat(all.statusOf(which)).isEqualTo("SENT");
    runAt(all.endOf(which));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
  }

  /** One that begins after the end moves nothing. It only waits for the job. */
  @Test
  void whatBeginsAfterTheEndDoesNotMoveIt() {
    var which = all.opened();
    var end = all.endOf(which);
    clock.stopAt(end.plusSeconds(60));
    practices.suspend(all.one());
    which.link().reopen().then().body("state", equalTo("ON_HOLD"));
    runAt(end.plus(Duration.ofDays(3)));
    assertThat(all.statusOf(which)).isEqualTo("OPENED");
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%s'\
        """
            .formatted(all.one().id()));
    all.suspended(LocalDate.ofInstant(end, RemindedRequests.SYDNEY) + "T12:05", "2027-02-25T12:00");
    assertThat(all.endOf(which)).isEqualTo(end);
    which.link().reopen().then().body("state", equalTo("EXPIRED"));
    runAt(clock.instant());
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
  }

  /** It was suspended after the job looked, and before it acted. */
  @Test
  void aPracticeThatIsSuspendedMeanwhileWaits() throws Exception {
    var which = all.sent();
    clock.stopAt(all.endOf(which));
    helper.whileItChanges(
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'".formatted(all.one().id()),
        this::onlyThisJob);
    assertThat(all.statusOf(which)).isEqualTo("SENT");
  }

  // CLOCKS

  /**
   * At the New Practice's own clock, and calendar days: in Sydney and Adelaide the clocks change on
   * 4 April and 3 October, and in Perth never. The Old Practice is in Sydney.
   */
  @ParameterizedTest
  @CsvSource({
    "Australia/Sydney, 2027-02-10, 2027-04-04",
    "Australia/Adelaide, 2027-02-10, 2027-04-04",
    "Australia/Perth, 2027-02-10, 2027-04-04",
    "Australia/Sydney, 2027-08-09, 2027-10-01",
    "Australia/Adelaide, 2027-08-09, 2027-10-01",
    "Australia/Perth, 2027-08-09, 2027-10-01"
  })
  void theDaysAreThoseOfTheNewPractice(ZoneId zone, LocalDate sentOn, LocalDate warnedOn) {
    helper.asAdministrator("UPDATE core.practice SET time_zone = '%s'".formatted(zone));
    clock.stopAt(sentOn.atTime(23, 30).atZone(zone).toInstant());
    helper.asAdministrator(
        "UPDATE transfers.signing_pack SET signed_at = '%s' WHERE signed_at IS NOT NULL"
            .formatted(clock.instant().minus(Duration.ofDays(1))));
    var which = all.sent();
    var made = clock.instant().atZone(zone);
    assertThat(all.endOf(which).atZone(zone).toLocalDateTime())
        .isEqualToIgnoringNanos(made.toLocalDateTime().plusDays(60));
    var warned = made.toLocalDateTime().plusDays(53).atZone(zone).toInstant();
    assertThat(LocalDate.ofInstant(warned, zone)).isEqualTo(warnedOn);
    assertThat(runAt(warned.minus(Duration.ofMinutes(1)))).isEmpty();
    assertThat(runAt(warned)).hasSize(1);
    assertThat(warnings(which)).containsExactly(WARNED.formatted(warnedOn.plusDays(7)));
    runAt(all.endOf(which));
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
  }

  // AT_ONCE

  @Test
  void twoServersWarnOnceAndCloseOnce() throws Exception {
    var which = all.sent();
    for (var moment : List.of(before(which, 7), all.endOf(which))) {
      clock.stopAt(moment);
      Callable<Void> run = this::onlyThisJob;
      for (var one : helper.whileAllWait(HOLD, List.of(run, run), () -> {})) {
        one.get();
      }
    }
    assertThat(warnings(which)).hasSize(1);
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.history WHERE details ->> 'REASON' = 'EXPIRED'"))
        .containsExactly("1");
  }

  /** Before the end the extension wins, whichever comes first, and the warning never lies. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theWarningAndAnExtensionAtTheSameMoment(boolean warningFirst) throws Exception {
    var which = all.sent();
    clock.stopAt(before(which, 7));
    var press = all.toExtend(which, 0, "2027-03-24");
    Callable<Object> extend = () -> press.get().statusCode();
    Callable<Object> warn = this::onlyThisJob;
    var answers =
        helper.whileLocked(HOLD, warningFirst ? warn : extend, warningFirst ? extend : warn);
    for (var one : answers) {
      one.get();
    }
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-24 12:00");
    assertThat(waiting()).isEmpty();
  }

  /** Both wait for the practice, and the moment at which they get it counts for both. */
  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void anExtensionAndTheEndAtTheSameMoment(boolean isExtendFirst, boolean isInTime)
      throws Exception {
    var which = all.sent();
    var end = all.endOf(which);
    var inTime = end.minus(SECOND);
    clock.stopAt(inTime);
    var press = all.toExtend(which, 0, "2027-03-24");
    Callable<Object> extend =
        () -> {
          clock.stopAt(inTime);
          return press.get().statusCode();
        };
    Callable<Object> expire =
        () -> {
          clock.stopAt(end);
          return onlyThisJob();
        };
    var answers =
        helper.whileAllWait(
            HOLD,
            isExtendFirst ? List.of(extend, expire) : List.of(expire, extend),
            () -> clock.stopAt(isInTime ? inTime : end));
    assertThat(answers.get(isExtendFirst ? 0 : 1).get()).isEqualTo(isInTime ? 204 : 409);
    answers.get(isExtendFirst ? 1 : 0).get();
    assertThat(all.statusOf(which)).isEqualTo(isInTime ? "SENT" : EXPIRED);
    assertThat(all.linkOf(which)).startsWith(isInTime ? "1 2027-03-24" : "0 ");
  }

  /** A hold began just before the end, and wasn't there yet when the job looked. */
  @Test
  void theJobSeesAHoldThatBeganJustBeforeTheEnd() throws Exception {
    var which = all.sent();
    var end = all.endOf(which);
    clock.stopAt(end);
    helper.whileOneWaits(
        "SELECT pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0))"
            .formatted(which.entry()),
        this::onlyThisJob,
        () -> {
          clock.stopAt(end.minus(SECOND));
          practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
          clock.stopAt(end);
        });
    assertThat(all.statusOf(which)).isEqualTo("SENT");
  }

  /** The job looked before the end moved, and asks again before it ends anything. */
  @Test
  void theJobAsksAgainUnderTheLock() throws Exception {
    var which = all.sent();
    var end = all.endOf(which);
    clock.stopAt(end);
    helper.whileItChanges(
        """
        SET LOCAL session_replication_role = replica;
        SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE;
        UPDATE core.access_grant SET expires_at = '%s' WHERE id = '%s'\
        """
            .formatted(all.one().id(), end.plus(Duration.ofDays(30)), which.link().link()),
        this::onlyThisJob);
    assertThat(all.statusOf(which)).isEqualTo("SENT");
  }

  // The job itself

  private void failFor(Sent which) {
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER fail BEFORE UPDATE ON transfers.request FOR EACH ROW
          WHEN (OLD.id = '%s') EXECUTE FUNCTION public.fail()\
        """
            .formatted(which.request()));
  }

  @Test
  void oneThatFailsStopsNoOther() {
    var stuck = all.sent();
    var younger = all.sent();
    failFor(stuck);
    runAt(all.endOf(younger));
    assertThat(all.statusOf(stuck)).isEqualTo("SENT");
    assertThat(all.statusOf(younger)).isEqualTo(EXPIRED);
    helper.asAdministrator("DROP FUNCTION public.fail CASCADE");
    runAt(clock.instant());
    assertThat(all.statusOf(stuck)).isEqualTo(EXPIRED);
  }

  /** The other practices need their part of the time too. */
  @Test
  void aRunStopsAtItsEndAndTheRestStaysDue() {
    var first = all.sent();
    var second = all.sent();
    var now = all.endOf(second);
    clock.stopAt(now);
    var end = now.plusSeconds(60);
    var passing =
        new Clock() {
          @Override
          public Instant instant() {
            return all.statusOf(first).equals("SENT") ? now : end;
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
    new LinkDeadlines(transactions, lifecycle, links, plans, outbox, drafts, gate, passing)
        .run(PracticeScope.of(all.one().id()), end);
    assertThat(all.statusOf(first)).isEqualTo(EXPIRED);
    assertThat(all.statusOf(second)).isEqualTo("SENT");
  }

  /** What the lists say about the day, once the time of the warning has begun. */
  @Test
  void theListNamesTheDayOnlyWhenItIsNear() {
    var which = all.sent();
    clock.stopAt(before(which, 7).minus(SECOND));
    assertThat(all.listed(which, "linkEndsOn")).isNull();
    clock.stopAt(before(which, 7));
    assertThat(all.listed(which, "linkEndsOn")).isEqualTo("2027-02-22");
    assertThat(all.listed(which, "linkOver")).isNull();
    clock.stopAt(all.endOf(which));
    assertThat(all.listed(which, "linkOver")).isEqualTo("true");
    all.cleanUp();
    assertThat(all.statusOf(which)).isEqualTo(EXPIRED);
  }

  /** As the email: halfway at the soonest. */
  @Test
  void theListNamesTheDayOfAShortLinkHalfway() {
    all.set(Setting.UPLOAD_LINK, 14);
    all.set(Setting.UPLOAD_LINK_WARNING, 30);
    var which = all.sent();
    assertThat(all.listed(which, "linkEndsOn")).isNull();
    clock.stopAt(before(which, 7).minus(SECOND));
    assertThat(all.listed(which, "linkEndsOn")).isNull();
    clock.stopAt(before(which, 7));
    assertThat(all.listed(which, "linkEndsOn")).isEqualTo("2027-01-07");
    // From then on, the life begins with the extension.
    all.extend(which, 0, "2027-02-06").then().statusCode(204);
    assertThat(all.listed(which, "linkEndsOn")).isNull();
  }

  /** A day that still moves isn't named, and afterwards it is the one that moved. */
  @Test
  void theListNamesNoDayThatMoves() {
    var which = all.sent();
    clock.stopAt(before(which, 7));
    practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
    assertThat(all.listed(which, "linkEndsOn")).isNull();
    clock.forward(Duration.ofDays(2));
    assertThat(all.listed(which, "linkEndsOn")).isNull();
    practices.takeBackAddress(which.entry());
    assertThat(all.listed(which, "linkEndsOn")).isEqualTo("2027-02-24");
  }

  /** 7 days before the day on which it would have ended without a hold that is over. */
  @Test
  void theListKnowsWhatAHoldAdded() {
    var which = all.sent();
    var first = before(which, 7);
    all.held(which.entry(), "2027-01-05T12:00", "2027-01-08T12:00");
    clock.stopAt(first);
    assertThat(all.listed(which, "linkEndsOn")).isNull();
    clock.forward(Duration.ofDays(3));
    assertThat(all.listed(which, "linkEndsOn")).isEqualTo("2027-02-25");
    all.isAboutToBeSentAgain(which);
    assertThat(all.listed(which, "linkEndsOn")).isNull();
  }

  /** FR-5: nothing of the Patient is in what the practice gets, and nothing private elsewhere. */
  @Test
  void nothingPrivateIsKeptAboutIt() {
    var which = all.opened();
    runAt(before(which, 7));
    runAt(all.endOf(which));
    var kept =
        helper.asAdministrator("SELECT h::text FROM core.history h").toString()
            + helper.asAdministrator("SELECT e::text FROM core.email e");
    assertThat(kept).doesNotContain(OpenedRequests.PATIENT, which.address(), "Middle Clinic");
  }
}
