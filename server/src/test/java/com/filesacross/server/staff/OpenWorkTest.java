package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a new value of a setting does to Requests that are open (Story 6.1, AD-11). */
@ServerTest
class OpenWorkTest {

  private static final String ALL = "/api/staff/settings";
  private static final String FIRST = "STARTING_VALUE";
  private static final String PLATFORM = "PLATFORM";
  private static final String PRACTICE = "PRACTICE";
  private static final Setting TO_SIGN = Setting.REQUEST_TO_SIGN;
  private static final Setting TO_SEND = Setting.REQUEST_TO_SEND;

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject CleanUp cleanUp;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;

  private Both both;
  private Person person;
  private String superAdmin;
  private String admin;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    superAdmin = helper.signedIn(helper.account());
    both = practices.add();
    person = practices.person(both.one(), "PRACTICE_ADMIN");
    admin = practices.sessionOf(person);
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator("DELETE FROM core.practice_setting");
    practices.nothingIsSigned();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String own() {
    return "/api/staff/practices/%s/settings".formatted(both.one().id());
  }

  private static Map<String, Object> form(
      Setting setting, int value, int seen, String source, boolean isForOpen, String by) {
    var form = new HashMap<String, Object>();
    form.put("setting", setting.name());
    form.put("value", value);
    form.put("seenValue", seen);
    form.put("seenSource", source);
    form.put("openWork", isForOpen);
    form.put("pressedBy", by);
    return form;
  }

  private Response change(Setting setting, int value, int seen, String source, boolean isForOpen) {
    return postIn(
        superAdmin, ALL, form(setting, value, seen, source, isForOpen, SignInHelper.EMAIL));
  }

  private Response changeOwn(int value, int seen, String source, boolean isForOpen) {
    return postIn(admin, own(), form(TO_SIGN, value, seen, source, isForOpen, person.email()));
  }

  /** Later than whatever was changed before. */
  private void later() {
    clock.forward(Duration.ofMinutes(1));
  }

  private List<String> applied() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', actor_kind, actor_id, details ->> 'VALUE', details ->> 'OPEN_WORK')
        FROM core.history WHERE type = 'SETTING_APPLIED' ORDER BY happened_at, ctid\
        """);
  }

  /** One of each practice waits for its signature since then, with this deadline. */
  private void waiting(int daysAgo, int deadline) {
    helper.asAdministrator(
        "UPDATE transfers.request SET status_since = '%s', sign_by = '%s'"
            .formatted(
                clock.instant().minus(Duration.ofDays(daysAgo)),
                clock.instant().plus(Duration.ofDays(deadline))));
  }

  /** For each practice, in the order of their names. In days from now. */
  private List<String> daysToSign() {
    return helper.asAdministrator(
        """
        SELECT string_agg(DISTINCT round(extract(epoch FROM sign_by - '%s') / 86400)::text, ',')
        FROM transfers.request r JOIN core.practice p ON p.id = r.practice_id
        GROUP BY p.name ORDER BY p.name\
        """
            .formatted(clock.instant()));
  }

  private void cleanUpNow() {
    helper.asAdministrator(
        "UPDATE core.job SET due_at = '%s' WHERE type = 'CLEAN_UP'".formatted(clock.instant()));
    cleanUp.runDue();
  }

  private static String lockOf(Practice practice) {
    return "SELECT id FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id());
  }

  private Response count(String session, String path, Setting setting) {
    return postIn(session, path + "/open-work", Map.of("setting", setting));
  }

  /** VALID: a deadline that was given stays. */
  @Test
  void openRequestsKeepTheirDeadline() {
    waiting(1, 13);
    changeOwn(40, 14, FIRST, false).then().statusCode(200);
    change(TO_SIGN, 30, 14, FIRST, false).then().statusCode(200);
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("13", "13");
  }

  @Test
  void aPracticeCanGiveItsOpenRequestsTheNewTime() {
    waiting(1, 13);
    changeOwn(40, 14, FIRST, true).then().statusCode(200).body("everywhere", equalTo(true));
    assertThat(daysToSign()).containsExactly("39", "13");
    assertThat(applied()).containsExactly("PERSON " + person.id() + " 40 1");

    // Repeated because the answer was lost.
    changeOwn(40, 14, FIRST, true).then().statusCode(200);
    assertThat(applied()).hasSize(1);

    // Shorter, but never sooner than in 7 days.
    changeOwn(2, 40, PRACTICE, true).then().statusCode(200);
    assertThat(daysToSign()).containsExactly("7", "13");
  }

  /**
   * Somebody saved the same value a moment ago, but left the open ones as they were. Whoever saw
   * that can still want it for them.
   */
  @Test
  void aValueThatCountsAlreadyCanCountForOpenRequestsToo() {
    waiting(1, 13);
    changeOwn(40, 14, FIRST, false).then().statusCode(200);
    changeOwn(40, 14, FIRST, true).then().statusCode(409).body("code", equalTo("setting-changed"));
    assertThat(daysToSign()).containsExactly("13", "13");
    changeOwn(40, 40, PRACTICE, true).then().statusCode(200);
    assertThat(daysToSign()).containsExactly("39", "13");

    change(TO_SIGN, 30, 14, FIRST, false).then().statusCode(200);
    change(TO_SIGN, 30, 30, PLATFORM, true).then().statusCode(200);
    assertThat(daysToSign()).containsExactly("39", "29");
  }

  @Test
  void theSuperAdminReachesThePracticesThatChoseNothing() {
    waiting(1, 13);
    changeOwn(14, 14, FIRST, false).then().statusCode(200);
    count(superAdmin, ALL, TO_SIGN).then().statusCode(200).body("count", equalTo(1));
    change(TO_SIGN, 30, 14, FIRST, true).then().statusCode(200).body("everywhere", equalTo(true));
    assertThat(daysToSign()).containsExactly("13", "29");
    // The practice doesn't learn who the Super Admin is.
    assertThat(applied()).containsExactly("JOB 30 1");

    // Once: what the practice does later isn't undone by the clean-up.
    helper.asAdministrator("DELETE FROM core.practice_setting");
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("13", "29");
  }

  /** As if the server had stopped after the change was saved. */
  @Test
  void theCleanUpFinishesTheOpenRequests() {
    waiting(1, 13);
    helper.asAdministrator("INSERT INTO core.setting VALUES ('request.sign-within', 30)");
    helper.asAdministrator(
        "INSERT INTO core.setting_for_open_work VALUES ('request.sign-within', 30, '%s')"
            .formatted(clock.instant()));
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("29", "29");
    assertThat(applied()).containsExactly("JOB 30 1", "JOB 30 1");
    clock.forward(Duration.ofHours(1));
    cleanUpNow();
    assertThat(applied()).hasSize(2);
  }

  /** What was wanted before for the open ones ends with the next change, whatever that one says. */
  @Test
  void aLaterChangeEndsAnUnfinishedWish() throws Exception {
    waiting(1, 13);
    helper.whileHeld(
        lockOf(both.other()),
        () ->
            change(TO_SIGN, 30, 14, FIRST, true)
                .then()
                .statusCode(200)
                .body("everywhere", equalTo(false)));
    assertThat(daysToSign()).containsExactly("29", "13");
    later();
    change(TO_SIGN, 14, 30, PLATFORM, false).then().statusCode(200);
    assertThat(helper.asAdministrator("SELECT key FROM core.setting_for_open_work")).isEmpty();
    cleanUpNow();
    assertThat(applied()).containsExactly("JOB 30 1");
    assertThat(daysToSign()).containsExactly("29", "13");
  }

  /** The same, and somebody starts one in between. */
  @Test
  void aRequestThatBeginsWithALaterValueKeepsIt() throws Exception {
    helper.asAdministrator("DELETE FROM transfers.request_opening");
    helper.asAdministrator("DELETE FROM transfers.request");
    helper.whileHeld(
        lockOf(both.one()),
        () -> change(TO_SIGN, 30, 14, FIRST, true).then().body("everywhere", equalTo(false)));
    later();
    // Still not reached, so only the change itself can end what was wanted before.
    helper.whileHeld(
        lockOf(both.one()), () -> change(TO_SIGN, 20, 30, PLATFORM, false).then().statusCode(200));
    later();
    start(both.one());
    assertThat(daysToSign()).containsExactly("20");
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("20");
    assertThat(applied()).isEmpty();
  }

  private void start(Practice practice) {
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          lifecycle.start(
              connection,
              Actor.person(practice.practiceAdmin()),
              practice.signingPack(),
              List.of(practice.directoryEntry()),
              Status.WAITING_FOR_SIGNATURE);
          return null;
        });
  }

  /** Somebody read the old value, and is ready only after the new one was saved. */
  @Test
  void aRequestThatBeginsAtTheSameMomentWithTheOldValueGetsTheNewOne() throws Exception {
    waiting(1, 13);
    var began = clock.instant().plusSeconds(1);
    var begin =
        """
        %s;
        INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,
          status_since, created_at, sign_by)
        SELECT gen_random_uuid(), practice_id, pack_id, '%s', 'QQQ-QQQ', 'WAITING_FOR_SIGNATURE',
          '%s', '%s', '%s' FROM transfers.request WHERE practice_id = '%s' LIMIT 1\
        """
            .formatted(
                lockOf(both.one()),
                both.other().directoryEntry(),
                began,
                began,
                began.plus(Duration.ofDays(14)),
                both.one().id());
    helper
        .whileItChanges(begin, () -> change(TO_SIGN, 40, 14, FIRST, true))
        .then()
        .statusCode(200)
        .body("everywhere", equalTo(true));
    assertThat(daysToSign()).containsExactly("39,40", "39");
  }

  /** Only the job closes it. Until then nobody can bring it back, and no page counts it. */
  @Test
  void whatIsOverStaysOver() {
    waiting(20, 0);
    count(admin, own(), TO_SIGN).then().statusCode(200).body("count", equalTo(0));
    count(superAdmin, ALL, TO_SIGN).then().statusCode(200).body("count", equalTo(0));
    change(TO_SIGN, 60, 14, FIRST, true).then().statusCode(200);
    changeOwn(50, 60, PLATFORM, true).then().statusCode(200);
    assertThat(daysToSign()).containsExactly("0", "0");
    assertThat(applied()).isEmpty();
    signed(200, 0, null);
    count(superAdmin, ALL, TO_SEND).then().statusCode(200).body("count", equalTo(0));
    change(TO_SEND, 12, 6, FIRST, true).then().statusCode(200);
    assertThat(applied()).isEmpty();
  }

  /** Nothing happens to it meanwhile, and afterwards the value that counts then does. */
  @Test
  void aSuspendedPracticeWaits() {
    waiting(1, 13);
    practices.suspend(both.other());
    change(TO_SIGN, 30, 14, FIRST, true).then().statusCode(200);
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("29", "13");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("29", "29");
  }

  /** 250 more in the first practice. Their other details don't matter here. */
  private void many() {
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,
          status_since, created_at, sign_by)
        SELECT gen_random_uuid(), r.practice_id, r.pack_id, gen_random_uuid(),
          'QQQ-' || substr(a, n / 625 + 1, 1) || substr(a, n / 25 %% 25 + 1, 1)
            || substr(a, n %% 25 + 1, 1),
          r.status, r.status_since, r.created_at, r.sign_by
        FROM transfers.request r, generate_series(1, 250) n, (VALUES ('%s')) letters (a)
        WHERE r.practice_id = '%s' AND r.id =
          (SELECT id FROM transfers.request WHERE practice_id = '%s' LIMIT 1);
        SET session_replication_role = DEFAULT\
        """
            .formatted("23456789CDFGHJKMNPQRTVWXY", both.one().id(), both.one().id()));
  }

  /** The practice is never held for all of them, and the page says that more follow. */
  @Test
  void manyRequestsAreChangedInParts() {
    waiting(1, 13);
    many();
    count(admin, own(), TO_SIGN).then().statusCode(200).body("count", equalTo(251));
    changeOwn(40, 14, FIRST, true)
        .then()
        .statusCode(200)
        .body("now.value", equalTo(40))
        .body("everywhere", equalTo(false));
    assertThat(applied()).containsExactly("PERSON " + person.id() + " 40 200");
    assertThat(daysToSign()).containsExactly("13,39", "13");
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("39", "13");
    // The rest is by the same person.
    assertThat(applied())
        .containsExactly("PERSON " + person.id() + " 40 200", "PERSON " + person.id() + " 40 51");
    assertThat(
            helper.asAdministrator(
                "SELECT key FROM core.practice_setting_for_open_work WHERE key LIKE 'request%'"))
        .isEmpty();
  }

  @Test
  void theRestOfAnOwnWishEndsWithTheNextChange() {
    waiting(1, 13);
    many();
    changeOwn(40, 14, FIRST, true).then().statusCode(200);
    changeOwn(30, 40, PRACTICE, false).then().statusCode(200).body("everywhere", equalTo(true));
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("13,39", "13");
  }

  private Response changeHelping(String help, Integer value, int seen, String source) {
    var form = form(TO_SIGN, 0, seen, source, false, SignInHelper.EMAIL);
    form.put("value", value);
    if (value == null) {
      form.put("standard", true);
      form.put("seenStandard", 30);
    }
    return SignInHelper.callHelping(superAdmin, help, "POST", own(), form);
  }

  /** Whoever acts in the practice for FilesAcross never touches what it wanted for open ones. */
  @Test
  void supportNeitherFinishesNorDropsAnOwnWish() {
    waiting(1, 13);
    many();
    changeOwn(40, 14, FIRST, true).then().statusCode(200);
    var wishes = "SELECT w::text FROM core.practice_setting_for_open_work w ORDER BY 1";
    var before = helper.asAdministrator(wishes);
    var help = SignInHelper.startHelping(superAdmin, both.one().id());
    changeHelping(help, 40, 40, PRACTICE)
        .then()
        .statusCode(200)
        .body("everywhere", equalTo(false))
        .body("now.openWork", equalTo(false));
    // Another value, and back. In between the wish doesn't count, but it is still there.
    changeHelping(help, 30, 40, PRACTICE).then().statusCode(200).body("everywhere", equalTo(true));
    changeHelping(help, 40, 30, PRACTICE).then().statusCode(200).body("everywhere", equalTo(false));
    assertThat(helper.asAdministrator(wishes)).isEqualTo(before);
    assertThat(daysToSign()).containsExactly("13,39", "13");
    assertThat(applied()).hasSize(1);
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("39", "13");
  }

  @Test
  void supportSaysWhenAWishOfThePlatformStillWaits() throws Exception {
    waiting(1, 13);
    changeOwn(50, 14, FIRST, false).then().statusCode(200);
    helper.whileHeld(
        lockOf(both.one()), () -> change(TO_SIGN, 30, 14, FIRST, true).then().statusCode(200));
    var help = SignInHelper.startHelping(superAdmin, both.one().id());
    changeHelping(help, null, 50, PRACTICE)
        .then()
        .statusCode(200)
        .body("now.value", equalTo(30))
        .body("everywhere", equalTo(false));
    assertThat(daysToSign()).containsExactly("13", "29");
    cleanUpNow();
    assertThat(daysToSign()).containsExactly("29", "29");
  }

  /** So the page has nothing to offer, before and after a change. */
  @Test
  void supportIsNeverOfferedToChangeOpenRequests() {
    var offered = "settings.findAll { it.openWork }.setting";
    getIn(admin, own()).then().statusCode(200).body(offered, hasItem("REQUEST_TO_SIGN"));
    var help = SignInHelper.startHelping(superAdmin, both.one().id());
    changeHelping(help, 40, 15, FIRST)
        .then()
        .statusCode(409)
        .body("code", equalTo("setting-changed"));
    SignInHelper.callHelping(superAdmin, help, "GET", own(), null)
        .then()
        .statusCode(200)
        .body(offered, hasSize(0));
    changeHelping(help, 40, 14, FIRST).then().statusCode(200).body("now.openWork", equalTo(false));
    changeOwn(41, 40, PRACTICE, false).then().statusCode(200).body("now.openWork", equalTo(true));
  }

  @Test
  void theSuperAdminReachesManyInOnePractice() {
    waiting(1, 13);
    many();
    change(TO_SIGN, 40, 14, FIRST, true).then().statusCode(200).body("everywhere", equalTo(true));
    assertThat(daysToSign()).containsExactly("39", "39");
    assertThat(applied()).containsExactlyInAnyOrder("JOB 40 200", "JOB 40 51", "JOB 40 1");
  }

  /** By the calendar, from the signature. The practice is warned again about another day. */
  @Test
  void signedRequestsGetTheNewTimeToo() {
    signed(30, 152, 30);
    change(TO_SEND, 3, 6, FIRST, true).then().statusCode(200);
    assertThat(
            helper.asAdministrator(
                """
                SELECT DISTINCT (send_by AT TIME ZONE 'Australia/Sydney')::date || ' '
                  || (warned_at IS NULL) FROM transfers.request\
                """))
        .containsExactly("2027-02-24 true");
  }

  /**
   * All of them wait to be sent.
   *
   * @param daysToSend from now
   * @param warnedDaysAgo or null
   */
  private void signed(int daysAgo, int daysToSend, Integer warnedDaysAgo) {
    var signed = clock.instant().minus(Duration.ofDays(daysAgo));
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.signing_pack SET signed_at = '%s';
        UPDATE transfers.request SET status = 'READY_TO_SEND', sign_by = NULL, send_by = '%s',
          warned_at = %s;
        SET session_replication_role = DEFAULT\
        """
            .formatted(
                signed,
                clock.instant().plus(Duration.ofDays(daysToSend)),
                warnedDaysAgo == null
                    ? "NULL"
                    : "'%s'".formatted(clock.instant().minus(Duration.ofDays(warnedDaysAgo)))));
  }

  private List<String> warnings() {
    return helper.asAdministrator(
        "SELECT state FROM core.email WHERE template = 'REQUEST_ENDS_SOON'");
  }

  private void confirmTheInbox() {
    helper.asAdministrator(
        """
        UPDATE core.reply_inbox SET state = 'CONFIRMED', confirmed_at = saved_at, address = '%s'
        WHERE practice_id = '%s'\
        """
            .formatted(remember("records.inbox@clinic.example"), both.one().id()));
  }

  /** It would name a day that isn't true any more. */
  @Test
  void aWaitingReminderGoesWithItsDay() {
    helper.asAdministrator("DELETE FROM core.email");
    confirmTheInbox();
    signed(178, 5, null);
    cleanUpNow();
    assertThat(warnings()).containsExactly("WAITING");
    change(TO_SEND, 12, 6, FIRST, true).then().statusCode(200);
    assertThat(warnings()).isEmpty();
  }

  /** The other value that counts for each Request, and not for one that runs. */
  @Test
  void theReminderComesAsLongBeforeAsTheSettingSays() {
    helper.asAdministrator("DELETE FROM core.email");
    confirmTheInbox();
    signed(163, 20, null);
    cleanUpNow();
    assertThat(warnings()).isEmpty();
    change(Setting.REQUEST_WARNING, 21, 7, FIRST, false).then().statusCode(200);
    cleanUpNow();
    assertThat(warnings()).containsExactly("WAITING");
  }

  @Test
  void aNewRequestGetsTheDeadlineOfTheSavedValue() {
    helper.asAdministrator("DELETE FROM transfers.request_opening");
    helper.asAdministrator("DELETE FROM transfers.request");
    changeOwn(33, 14, FIRST, false).then().statusCode(200);
    change(TO_SIGN, 21, 14, FIRST, false).then().statusCode(200);
    start(both.one());
    start(both.other());
    assertThat(daysToSign()).containsExactly("33", "21");
  }

  private Response open(String session, Person opener) {
    var request =
        helper
            .asAdministrator(
                "SELECT id FROM transfers.request WHERE practice_id = '%s'"
                    .formatted(both.one().id()))
            .getFirst();
    return postIn(
        session,
        "/api/staff/practices/%s/requests/%s/open".formatted(both.one().id(), request),
        Map.of("page", UUID.randomUUID(), "openedBy", opener.email()));
  }

  /** Each Request says why it ends on another day, and who wanted it. */
  @Test
  void theHistoryOfEachRequestSaysBothDays() {
    waiting(1, 13);
    changeOwn(40, 14, FIRST, true).then().statusCode(200);
    open(admin, person)
        .then()
        .statusCode(200)
        .body("history[0].event", equalTo("REQUEST_DEADLINE_CHANGED"))
        .body("history[0].dayBefore", equalTo("2027-01-06"))
        .body("history[0].dayAfter", equalTo("2027-02-01"))
        .body("history[0].name", equalTo("Invented Person " + person.id()));
    later();
    helper.asAdministrator("DELETE FROM core.practice_setting");
    var answer = change(TO_SIGN, 20, 14, FIRST, true);
    answer.then().statusCode(200);
    open(admin, person)
        .then()
        .body("history[0].event", equalTo("REQUEST_DEADLINE_CHANGED"))
        .body("history[0].dayBefore", equalTo("2027-02-01"))
        .body("history[0].dayAfter", equalTo("2027-01-12"))
        .body("history[0].actor", equalTo("JOB"))
        .body("history[0].name", nullValue());
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.history WHERE type = 'REQUEST_DEADLINE_CHANGED'"))
        .containsExactly("3");
  }

  /** The list never waits for this number, and nobody needs it to change the setting. */
  @Test
  void whenNobodyCanCountThePageStillWorks() throws Exception {
    helper.whileHeld(
        "LOCK TABLE transfers.request IN ACCESS EXCLUSIVE MODE",
        () -> {
          getIn(superAdmin, ALL).then().statusCode(200);
          getIn(admin, own()).then().statusCode(200);
          count(superAdmin, ALL, TO_SIGN).then().statusCode(200).body("count", nullValue());
          count(admin, own(), TO_SIGN).then().statusCode(200).body("count", nullValue());
        });
  }

  @Test
  void onlyWhatCanCountForOpenRequestsIsCounted() {
    waiting(1, 13);
    count(admin, own(), TO_SIGN).then().statusCode(200).body("count", equalTo(1));
    count(superAdmin, ALL, TO_SIGN).then().statusCode(200).body("count", equalTo(2));
    count(superAdmin, ALL, Setting.SESSION_LENGTH).then().statusCode(400);
    count(admin, own(), Setting.UPLOAD_LINK).then().statusCode(400);
    // As for a setting that doesn't exist.
    count(admin, own(), TO_SEND).then().statusCode(400).body("code", equalTo("bad-request"));
  }

  /** D-67: what was said to somebody about a closed one stays. */
  @Test
  void closedRequestsKeepTheDayOfTheirDeletion() {
    waiting(1, 13);
    helper.asAdministrator(
        """
        UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'NOT_SIGNED', sign_by = NULL,
          delete_at = '%s'\
        """
            .formatted(clock.instant().plus(Duration.ofDays(30))));
    var before = helper.asAdministrator("SELECT delete_at FROM transfers.request");
    change(Setting.UNSIGNED_REQUEST_KEPT, 7, 30, FIRST, false).then().statusCode(200);
    cleanUpNow();
    assertThat(helper.asAdministrator("SELECT delete_at FROM transfers.request")).isEqualTo(before);
  }
}
