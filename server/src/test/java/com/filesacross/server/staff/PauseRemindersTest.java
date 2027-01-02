package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RemindedRequests.choose;
import static com.filesacross.server.testing.RemindedRequests.chosen;
import static com.filesacross.server.testing.RemindedRequests.days;
import static com.filesacross.server.testing.RemindedRequests.made;
import static com.filesacross.server.testing.RemindedRequests.path;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.staff.RequestPauseResource.PauseRequest;
import com.filesacross.server.staff.RequestResource.RemindersAnswer;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Staff pause the reminders of a Request until a day (Story 5.2, FR-20). Everything is sent at noon
 * on Thursday 24 December 2026, with a link that ends at noon on Monday 22 February 2027 and can
 * work until 22 June at most.
 */
@ServerTest
class PauseRemindersTest {

  private static final String REASON = remember("Invented words about the holidays of Dr Quill");
  private static final String PAUSED = "REMINDERS_PAUSED PERSON";
  private static final String ENDED = "PAUSE_ENDED PERSON";
  private static final String EXTENDED = "LINK_EXTENDED PERSON";
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject EmailWorker emails;
  @Inject Transactions transactions;
  @Inject UploadLinks links;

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
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain(REASON, "holidays");
  }

  private String counted(Sent which) {
    return all.ask(
        """
        SELECT count(*) FROM transfers.request_reminder
        WHERE request_id = '%s' AND never_left_at IS NULL\
        """
            .formatted(which.request()));
  }

  private JsonPath listed(Sent which) {
    var staff = practices.person(which.practice(), "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/list".formatted(which.practice().id()),
            Map.of("list", "OPEN"));
    answer.then().statusCode(200);
    assertThat(answer.asString()).doesNotContain(REASON);
    return answer.jsonPath();
  }

  private String listed(Sent which, String name) {
    return listed(which)
        .getString("requests.find { it.id == '%s' }.%s".formatted(which.request(), name));
  }

  // PAUSE, ENDS

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void noReminderComesBeforeTheDay(boolean hasReason) {
    var which = all.sent();
    assertDone(all.pause(which, "8/1/2027", hasReason ? "  " + REASON + "\n" : " ", null, null));

    assertThat(all.shown(which, "sent", "most", "nextOn", "why", "pausedUntil", "pauseReason"))
        .isEqualTo("0 4 2027-01-08 - 2027-01-08 " + (hasReason ? REASON : "-"));
    assertThat(all.shown(which, "firstDay", "lastDay")).isEqualTo("2026-12-25 2027-06-07");
    assertThat(listed(which, "pausedUntil")).isEqualTo("2027-01-08");
    assertThat(listed(which, "status")).isEqualTo("SENT");
    assertThat(all.historyOf(which)).containsExactly(days(PAUSED, null, "2027-01-08"));

    // From then on as always, and all four of them.
    assertThat(all.daysOfReminders("2026-12-25", "2027-01-31"))
        .containsExactly("2027-01-08", "2027-01-13", "2027-01-18", "2027-01-25");
    assertThat(all.shown(which, "pausedUntil", "pauseReason")).isEqualTo("- -");
    assertThat(listed(which, "pausedUntil")).isNull();
    assertThat(all.linkOf(which)).isEqualTo("0 2027-02-22 12:00");
  }

  /** The day is a Saturday, so the next weekday is a Monday. */
  @Test
  void aDayAtAWeekendEndsItOnMonday() {
    var which = all.sent();
    all.pause(which, "2027-01-09");
    assertThat(all.shown(which, "nextOn", "pausedUntil")).isEqualTo("2027-01-11 2027-01-09");
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-15")).containsExactly("2027-01-11");
  }

  /** Those that were sent before count, so only two are left of the four. */
  @Test
  void whatWasSentBeforeStillCounts() {
    var which = all.sent();
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-04"))
        .containsExactly("2026-12-29", "2027-01-04");
    all.pause(which, "20/1/2027");
    assertThat(all.shown(which, "sent", "nextOn")).isEqualTo("2 2027-01-20");
    assertThat(all.daysOfReminders("2027-01-05", "2027-02-10"))
        .containsExactly("2027-01-20", "2027-01-25");
    assertThat(all.shown(which, "sent", "why")).isEqualTo("4 RAN_OUT");
  }

  @Test
  void endedOnAFridayAfternoonTheNextOneComesOnMonday() {
    var which = all.sent();
    all.pause(which, "29/1/2027");
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-08")).isEmpty();
    all.at("2027-01-08T15:00");
    assertDone(all.endPause(which, "2027-01-29"));
    assertThat(all.shown(which, "nextOn", "why", "pausedUntil", "pauseReason"))
        .isEqualTo("2027-01-11 - - -");
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.daysOfReminders("2027-01-09", "2027-01-12")).containsExactly("2027-01-11");
    assertThat(all.historyOf(which))
        .containsExactly(
            days(PAUSED, null, "2027-01-29"), days(ENDED, "2027-01-29", null), made(1));
  }

  /**
   * The job looked at it a moment before and found it paused. It must not remember that for the
   * whole day, because the morning isn't over.
   */
  @Test
  void endedInTheMorningOneComesOnTheSameMorning() {
    var which = all.sent();
    all.pause(which, "29/1/2027");
    assertThat(all.remindedAt("2027-01-05T09:00")).isEmpty();
    assertThat(all.remindedAt("2027-01-05T09:29")).isEmpty();
    all.at("2027-01-05T09:30");
    assertDone(all.endPause(which, "2027-01-29"));
    assertThat(all.shown(which, "nextOn")).isEqualTo("2027-01-05");
    assertThat(all.remindedAt("2027-01-05T11:00")).hasSize(1);
  }

  /** The same for a pause that somebody makes shorter. */
  @Test
  void aShorterPauseCountsOnItsMorning() {
    var which = all.sent();
    all.pause(which, "29/1/2027");
    assertThat(all.remindedAt("2027-01-05T11:00")).isEmpty();
    assertDone(all.pause(which, "6/1/2027", null, "2027-01-29", null));
    assertThat(all.remindedAt("2027-01-05T11:10")).isEmpty();
    assertThat(all.remindedAt("2027-01-06T11:00")).hasSize(1);
  }

  /** Otherwise a pause of one day would be a way to send at once. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPauseNeverBringsAReminderSooner(boolean isEnded) {
    var which = all.sent();
    assertThat(all.remindedAt("2026-12-29T11:00")).hasSize(1);
    all.at("2026-12-30T10:00");
    all.pause(which, "31/12/2026");
    if (isEnded) {
      assertDone(all.endPause(which, "2026-12-31"));
    }
    assertThat(all.shown(which, "nextOn")).isEqualTo("2027-01-04");
    assertThat(all.daysOfReminders("2026-12-30", "2027-01-05")).containsExactly("2027-01-04");
  }

  /** What was over stays over, so nothing is said twice. Before that, a pause holds it back. */
  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void whenNoneIsLeftAPauseHoldsBackTheEnd(int most) {
    all.set(Setting.REMINDERS, most);
    var which = all.sent();
    assertThat(all.daysOfReminders("2026-12-28", "2026-12-29")).hasSize(most);
    var ranOut = most == 0 ? "ANSWER_TIME_OVER JOB {}" : "REMINDERS_RAN_OUT JOB {}";
    var over = (most == 0 ? "TIME_OVER" : "RAN_OUT") + " false";
    if (most == 1) {
      all.at("2026-12-29T15:00");
      all.pause(which, "20/1/2027");
      assertThat(all.shown(which, "why", "goOn")).isEqualTo("LAST_SENT false");
      assertThat(all.daysOfReminders("2026-12-30", "2027-01-19")).isEmpty();
      assertThat(all.historyOf(which)).endsWith(days(PAUSED, null, "2027-01-20"));
      assertThat(all.remindedAt("2027-01-20T11:00")).isEmpty();
    }
    assertThat(all.historyOf(which)).endsWith(ranOut);
    assertThat(all.shown(which, "why", "goOn")).isEqualTo(over);

    all.at("2027-01-21T12:00");
    all.pause(which, "29/1/2027");
    assertThat(all.shown(which, "why", "goOn")).isEqualTo(over);
    assertThat(all.daysOfReminders("2027-01-22", "2027-02-12")).isEmpty();
    assertThat(all.historyOf(which)).endsWith(ranOut, days(PAUSED, null, "2027-01-29"));
    assertThat(all.shown(which, "why")).isEqualTo(over.split(" ")[0]);
  }

  /** The settings say so, whatever somebody pauses, and however long the link gets. */
  @ParameterizedTest
  @CsvSource({"29/1/2027,", "1/3/2027, 2027-03-15"})
  void whoseTimeIsOverGetsNoneLater(String until, String extendTo) {
    all.set(Setting.REMINDERS, 0);
    var which = all.sent();
    all.remindedAt("2026-12-29T11:00");
    assertThat(all.shown(which, "why")).isEqualTo("TIME_OVER");
    all.set(Setting.REMINDERS, 4);
    if (extendTo != null) {
      // Too late for any reminder with the link as it is.
      all.at("2027-02-20T12:00");
    }
    assertThat(all.shown(which, "goOn")).isEqualTo("false");
    assertDone(all.pause(which, until, null, null, extendTo));
    assertDone(all.endPause(which, extendTo == null ? "2027-01-29" : "2027-03-01"));
    assertThat(all.daysOfReminders("2027-02-22", "2027-03-12")).isEmpty();
    assertThat(all.historyOf(which)).doesNotContain(made(1));
  }

  /** They had run out only because the link was too short. */
  @Test
  void aLongerLinkBringsBackWhatIsLeft() {
    var which = all.sent();
    all.endLinkAt(which, "2027-01-05T12:00");
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-04")).containsExactly("2026-12-29");
    assertThat(all.historyOf(which)).endsWith("REMINDERS_RAN_OUT JOB {}");
    assertThat(all.shown(which, "why", "goOn")).isEqualTo("RAN_OUT true");
    all.at("2027-01-04T12:00");
    assertDone(all.pause(which, "15/1/2027", null, null, "2027-01-29"));
    assertThat(all.shown(which, "why", "nextOn", "goOn")).isEqualTo("- 2027-01-15 true");
    assertThat(all.daysOfReminders("2027-01-05", "2027-01-29"))
        .containsExactly("2027-01-15", "2027-01-20", "2027-01-25");
  }

  /** More are wanted now, but the link was always long enough. So what was over stays over. */
  @Test
  void aPauseWithinTheLinkBringsNothingBack() {
    all.set(Setting.REMINDERS, 1);
    var which = all.sent();
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-05")).containsExactly("2026-12-29");
    assertThat(all.historyOf(which)).endsWith("REMINDERS_RAN_OUT JOB {}");
    all.set(Setting.REMINDERS, 4);
    all.at("2027-01-06T12:00");
    assertThat(all.shown(which, "why", "goOn")).isEqualTo("RAN_OUT false");
    all.pause(which, "15/1/2027");
    assertThat(all.shown(which, "why", "goOn")).isEqualTo("RAN_OUT false");
    assertThat(all.daysOfReminders("2027-01-07", "2027-01-29")).isEmpty();
  }

  // NO_DATE

  @ParameterizedTest
  @CsvSource({
    ", MISSING",
    "' ', MISSING",
    "tomorrow, NO_SUCH_DAY",
    "31/2/2027, NO_SUCH_DAY",
    "24/12/2026, TOO_EARLY",
    "1/1/2020, TOO_EARLY",
    "8/6/2027, TOO_LATE",
    "31/12/9999, TOO_LATE"
  })
  void aPauseHasADayThatIsPossible(String until, String why) {
    var which = all.sent();
    assertRefused(all.pause(which, until, REASON, null, "2027-06-22"), 422, "day-wrong");
    all.pause(which, until, REASON, null, null)
        .then()
        .body("why", equalTo(why))
        .body("first", equalTo("2026-12-25"))
        .body("last", equalTo("2027-06-07"));
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.linkOf(which)).startsWith("0 ");
    assertThat(all.historyOf(which)).isEmpty();
  }

  /** Otherwise looking through it would take time while the practice is held. */
  @Test
  void aLongTextIsNoDay() {
    var which = all.sent();
    all.pause(which, " ".repeat(101), null, null, null)
        .then()
        .statusCode(422)
        .body("why", equalTo("NO_SUCH_DAY"));
  }

  @Test
  void theReasonHasTwoHundredCharacters() {
    var which = all.sent();
    var longest = "\uD83D\uDC4B".repeat(200);
    assertRefused(all.pause(which, "8/1/2027", longest + "a", null, null), 422, "reason-too-long");
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertDone(all.pause(which, "8/1/2027", longest, null, null));
    assertThat(all.shown(which, "pauseReason")).isEqualTo(longest);
  }

  // CHANGED_PAUSE, TWICE

  @Test
  void anotherDayOrReasonCountsAndAnOldPageHears() {
    var which = all.sent();
    all.pause(which, "8/1/2027");
    assertRefused(all.pause(which, "15/1/2027", null, null, null), 409, "request-changed");
    assertDone(all.pause(which, "15/1/2027", REASON, "2027-01-08", null));
    assertRefused(all.pause(which, "20/1/2027", null, "2027-01-08", null), 409, "request-changed");
    assertRefused(all.endPause(which, "2027-01-08"), 409, "request-changed");
    assertThat(all.stored(which)).isEqualTo("2027-01-15 " + REASON + " -");
    assertDone(all.pause(which, "15/1/2027", null, "2027-01-15", null));
    assertThat(all.historyOf(which))
        .containsExactly(
            days(PAUSED, null, "2027-01-08"),
            days(PAUSED, "2027-01-08", "2027-01-15"),
            days(PAUSED, "2027-01-15", "2027-01-15"));
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-16")).containsExactly("2027-01-15");
  }

  /** One that is over is no pause any more, so nothing is changed by the next one. */
  @Test
  void afterItsDayANewOneBegins() {
    var which = all.sent();
    all.pause(which, "8/1/2027");
    all.at("2027-01-08T08:00");
    assertDone(all.endPause(which, "2027-01-08"));
    all.pause(which, "15/1/2027");
    assertThat(all.historyOf(which))
        .containsExactly(days(PAUSED, null, "2027-01-08"), days(PAUSED, null, "2027-01-15"));
  }

  @Test
  void theSamePressAgainChangesNothing() {
    var which = all.sent();
    for (var press = 0; press < 3; press++) {
      assertDone(all.pause(which, "15/3/2027", REASON, null, "2027-03-29"));
    }
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-29 23:59");
    assertThat(all.historyOf(which))
        .containsExactly(
            days(PAUSED, null, "2027-03-15"), days(EXTENDED, "2027-02-22", "2027-03-29"));
    for (var press = 0; press < 3; press++) {
      assertDone(all.endPause(which, "2027-03-15"));
    }
    assertThat(all.historyOf(which)).hasSize(3);
    // Nobody makes a link shorter because of that.
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-29 23:59");
  }

  // PAST_THE_LINK, WEEKEND_END, PAST_180, HELD, LINK_OVER

  /** Friday 19 February still leaves two days after noon. The weekend after it ends on the 22nd. */
  @ParameterizedTest
  @CsvSource({
    "2027-02-20, 2027-03-06, 2027-02-22",
    "2027-02-22, 2027-03-08, 2027-02-22",
    "2027-06-07, 2027-06-21, 2027-06-07"
  })
  void aDayForWhichTheLinkIsTooShortNeedsAYes(String until, String extendTo, String comesOn) {
    var which = all.sent();
    for (var wrong : new String[] {null, "2027-02-22", "2027-06-22"}) {
      assertRefused(all.pause(which, until, REASON, null, wrong), 409, "link-too-short");
    }
    all.pause(which, until, null, null, null)
        .then()
        .body("linkEnds", equalTo("2027-02-22"))
        .body("extendTo", equalTo(extendTo));
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.historyOf(which)).isEmpty();
    assertThat(all.linkOf(which)).isEqualTo("0 2027-02-22 12:00");

    assertDone(all.pause(which, until, null, null, extendTo));
    assertThat(all.linkOf(which)).isEqualTo("1 " + extendTo + " 23:59");
    assertThat(all.historyOf(which))
        .containsExactly(days(PAUSED, null, until), days(EXTENDED, "2027-02-22", extendTo));
    assertThat(all.daysOfReminders("2027-02-15", comesOn)).containsExactly(comesOn);
  }

  @Test
  void aDayThatFitsExtendsNothing() {
    var which = all.sent();
    assertDone(all.pause(which, "19/2/2027", null, null, "2027-03-05"));
    assertThat(all.linkOf(which)).isEqualTo("0 2027-02-22 12:00");
    assertThat(all.remindedAt("2027-02-19T11:00")).hasSize(1);
  }

  /** The link of the first email, in the same browser and in a new one. */
  @Test
  void theSameLinkWorksAfterItsFirstEnd() {
    var which = all.opened();
    assertDone(all.pause(which, "15/3/2027", null, null, "2027-03-29"));
    all.at("2027-03-29T23:58");
    var works = which.link().reopen();
    works.then().statusCode(200);
    all.at("2027-03-30T00:00");
    var isOver = which.link().reopen();
    assertThat(isOver.asString()).isNotEqualTo(works.asString());
    assertRefused(all.pause(which, "15/4/2027", null, null, "2027-04-29"), 409, "link-ended");
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-29 23:59");
  }

  @Test
  void aLinkThatEndedNeverWorksAgain() {
    var which = all.sent();
    all.at("2027-02-22T13:00");
    assertThat(all.shown(which, "firstDay", "lastDay")).isEqualTo("- -");
    assertRefused(all.pause(which, "15/3/2027", null, null, "2027-03-29"), 409, "link-ended");
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.linkOf(which)).startsWith("0 ");
  }

  @Test
  void aReplacedAddressEndsIt() {
    var which = all.sent();
    practices.replaceAddress(all.two(), which.entry(), remember("new.desk@middle.example"));
    assertThat(all.shown(which, "firstDay")).isEqualTo("-");
    assertRefused(all.pause(which, "8/1/2027", null, null, null), 409, "link-ended");
  }

  /** The longest life moves by the time in which nobody could use the link, and overlaps once. */
  @Test
  void whatWasHeldUpIsAddedToTheLongestLife() {
    var which = all.sent();
    all.held(which.entry(), "2026-12-25T12:00", "2026-12-28T12:00");
    all.suspended("2026-12-27T12:00", "2026-12-29T12:00");
    all.at("2026-12-30T12:00");
    assertThat(all.linkOf(which)).isEqualTo("0 2027-02-26 12:00");
    assertThat(all.shown(which, "lastDay")).isEqualTo("2027-06-11");
    assertRefused(all.pause(which, "12/6/2027", null, null, "2027-06-26"), 422, "day-wrong");
    assertDone(all.pause(which, "11/6/2027", null, null, "2027-06-25"));
    assertThat(all.linkOf(which)).isEqualTo("1 2027-06-25 23:59");
    // Another one afterwards moves the new end too.
    all.held(which.entry(), "2027-01-10T12:00", "2027-01-12T12:00");
    assertThat(all.linkOf(which)).isEqualTo("1 2027-06-27 23:59");
  }

  /** What the Super Admin sets counts for the next extension, and never shortens a link. */
  @Test
  void theLongestLifeIsASetting() {
    all.set(Setting.LONGEST_LINK, 90);
    all.set(Setting.LINK_AFTER_PAUSE, 7);
    var which = all.sent();
    assertThat(all.shown(which, "lastDay")).isEqualTo("2027-03-16");
    assertDone(all.pause(which, "16/3/2027", null, null, "2027-03-23"));
    all.set(Setting.LONGEST_LINK, 60);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-23 23:59");
    assertThat(all.shown(which, "lastDay")).isEqualTo("2027-03-19");
  }

  /** A new one is never longer than any may be. */
  @Test
  void aNewLinkIsNoLongerThanTheLongestLife() {
    all.set(Setting.UPLOAD_LINK, 120);
    all.set(Setting.LONGEST_LINK, 60);
    assertThat(all.linkOf(all.sent())).isEqualTo("0 2027-02-22 12:00");
  }

  /** The new link would begin without the pause, so nobody hears "saved" for nothing. */
  @Test
  void whileItIsAboutToBeSentAgainNothingIsPaused() {
    var which = all.sent();
    var before = all.stored(which);
    all.isAboutToBeSentAgain(which);
    assertRefused(all.pause(which, "8/1/2027", null, null, null), 409, "request-changed");
    assertThat(all.stored(which)).isEqualTo(before);
  }

  /** One that is locked can be unlocked, and a hold ends. So neither is over. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aLinkThatCannotBeUsedNowGetsLongerToo(boolean isLocked) {
    var which = all.sent();
    if (isLocked) {
      helper.asAdministrator(
          "UPDATE core.access_grant SET locked_at = made_at WHERE id = '%s'"
              .formatted(which.link().link()));
    } else {
      practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
    }
    assertDone(all.pause(which, "15/3/2027", null, null, "2027-03-29"));
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-29 23:59");
    assertThat(all.shown(which, "why", "pausedUntil", "linkWorks"))
        .isEqualTo((isLocked ? "LOCKED" : "ON_HOLD") + " 2027-03-15 false");
    assertThat(
            all.ask(
                "SELECT locked_at IS NOT NULL FROM core.access_grant WHERE id = '%s'"
                    .formatted(which.link().link())))
        .isEqualTo(isLocked ? "t" : "f");
  }

  /** Whoever extends one that is over hears it, also without the checks before. */
  @Test
  void nothingExtendsALinkThatIsOver() {
    var which = all.sent();
    all.at("2027-02-22T13:00");
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.of(which.practice().id()),
                connection -> {
                  var link = links.current(connection, UUID.fromString(which.request()));
                  links.moveEnd(connection, link.orElseThrow(), clock.instant().plusSeconds(60));
                  return null;
                }))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(all.linkOf(which)).startsWith("0 ");
  }

  // The link while it is paused

  @Test
  void theLinkWorksAsUsual() {
    var which = all.sent();
    var before = which.link().reopen().jsonPath().getMap("");
    assertDone(all.pause(which, "15/1/2027", REASON, null, null));
    var paused = which.link().reopen();
    assertThat(paused.jsonPath().getMap("")).isEqualTo(before);
    assertThat(paused.asString()).doesNotContain(REASON, "2027-01-15");
  }

  // STATUS_CHANGES

  @ParameterizedTest
  @CsvSource({
    "CANNOT_UPLOAD, true",
    "BEING_CHECKED, true",
    "REFUSED, false",
    "CLOSED, false",
    "COMPLETE, false"
  })
  void aPauseStaysUntilTheLinkEnds(Status to, boolean stays) {
    var which = all.opened();
    assertDone(all.pause(which, "29/1/2027", REASON, null, null));
    chosen(which, "18/1/2027");
    assertThat(all.stored(which)).isEqualTo("2027-01-29 " + REASON + " 2027-01-18");
    all.move(
        which.practice(),
        which.request(),
        to,
        to == Status.CLOSED ? ClosedReason.CLOSED_BY_STAFF : null);
    assertThat(all.stored(which)).isEqualTo(stays ? "2027-01-29 " + REASON + " -" : "- - -");
    var isFinished = to == Status.CLOSED || to == Status.COMPLETE;
    // Nobody is reminded now, so the list names no day.
    if (!isFinished) {
      assertThat(listed(which, "pausedUntil")).isNull();
      assertThat(listed(which, "askedOn")).isNull();
    }
    assertRefused(
        all.pause(which, "20/1/2027", null, "2027-01-29", null),
        409,
        isFinished ? "request-ended" : "request-changed");
    if (stays) {
      // It goes on afterwards, so the page still shows it.
      assertThat(
              all.shown(which, "pausedUntil", "pauseReason", "askedOn", "firstDay", "why", "goOn"))
          .isEqualTo("2027-01-29 " + REASON + " - - - -");
      all.move(which, Status.OPENED);
      assertThat(all.shown(which, "pausedUntil", "pauseReason", "askedOn"))
          .isEqualTo("2027-01-29 " + REASON + " -");
    }
  }

  /** Otherwise Staff would hear that it has ended, and it would go on. */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"CANNOT_UPLOAD", "BEING_CHECKED"})
  void aPauseEndsAlsoWhileNobodyIsReminded(Status now) {
    var which = all.opened();
    assertDone(all.pause(which, "29/1/2027", REASON, null, null));
    all.move(which, now);
    assertRefused(all.endPause(which, "2027-01-28"), 409, "request-changed");
    assertThat(all.stored(which)).isEqualTo("2027-01-29 " + REASON + " -");
    assertDone(all.endPause(which, "2027-01-29"));
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.page(which).getMap("sent.reminders")).isNull();
    assertThat(all.historyOf(which)).endsWith(days(ENDED, "2027-01-29", null));
    all.move(which, Status.OPENED);
    assertThat(all.shown(which, "pausedUntil")).isEqualTo("-");
  }

  /** The next link begins without the pause and the day of the one before. */
  @Test
  void sentAgainNeitherIsThere() {
    var which = all.opened();
    assertDone(all.pause(which, "29/1/2027", REASON, null, null));
    chosen(which, "18/1/2027");
    var next = remember("new.desk@middle.example");
    practices.replaceAddress(all.two(), which.entry(), next);
    all.sendAgain(new Sent(which.practice(), which.entry(), which.request(), next, which.link()));
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.shown(which, "pausedUntil", "askedOn", "nextOn")).isEqualTo("- - 2026-12-29");
  }

  // The end of the day

  /** In every status, and while the practice is suspended. */
  @ParameterizedTest
  @ValueSource(strings = {"SENT", "CANNOT_UPLOAD", "BEING_CHECKED", "suspended"})
  void theReasonGoesWithItsPause(String what) {
    var which = all.opened("WA");
    assertDone(all.pause(which, "8/1/2027", REASON, null, null));
    switch (what) {
      case "SENT" -> {}
      case "suspended" -> practices.suspend(all.one());
      default -> all.move(which, Status.valueOf(what));
    }
    // In Perth, the 8th begins three hours later.
    all.at("2027-01-08T02:59");
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("2027-01-08 " + REASON + " -");
    all.at("2027-01-08T03:01");
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.historyOf(which)).containsExactly(days(PAUSED, null, "2027-01-08"));
  }

  /** With its link over, the Request closes before the pause is, and the reason goes at once. */
  @Test
  void theReasonGoesWithTheEndOfTheLink() {
    var which = all.opened("WA");
    assertDone(all.pause(which, "8/1/2027", REASON, null, null));
    all.endLinkAt(which, "2027-01-02T12:00");
    all.at("2027-01-02T11:59");
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("2027-01-08 " + REASON + " -");
    all.at("2027-01-02T12:01");
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.historyOf(which)).startsWith(days(PAUSED, null, "2027-01-08"));
  }

  @Test
  void endingAPauseThatIsOverDeletesItsReason() {
    var which = all.sent();
    assertDone(all.pause(which, "8/1/2027", REASON, null, null));
    all.at("2027-01-08T00:00");
    assertThat(all.stored(which)).contains(REASON);
    assertDone(all.endPause(which, "2027-01-08"));
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.historyOf(which)).containsExactly(days(PAUSED, null, "2027-01-08"));
  }

  @Test
  void theFirstOpeningKeepsThePause() {
    var which = all.sent();
    all.pause(which, "15/1/2027");
    all.move(which, Status.OPENED);
    assertThat(all.shown(which, "pausedUntil", "nextOn")).isEqualTo("2027-01-15 2027-01-15");
  }

  /** The release before knows neither, and changes only the status. */
  @Test
  void whatTheReleaseBeforeLeavesBehindDoesNoHarm() {
    var which = all.opened();
    assertDone(all.pause(which, "29/1/2027", REASON, null, null));
    chosen(which, "18/1/2027");
    helper.asAdministrator(
        "UPDATE transfers.request SET status = 'CANNOT_UPLOAD' WHERE id = '%s'"
            .formatted(which.request()));
    assertThat(all.daysOfReminders("2027-01-15", "2027-02-02")).isEmpty();
    assertThat(listed(which, "pausedUntil")).isNull();
    assertThat(listed(which, "askedOn")).isNull();
  }

  // ZONES

  /** At 2 am in Sydney it is 11 pm of the day before in Perth. */
  @Test
  void theDayIsTheOneOfTheOldPractice() {
    var which = all.sent("WA");
    all.at("2027-01-05T02:00");
    all.pause(which, "3/1/2027", null, null, null).then().body("first", equalTo("2027-01-05"));
    all.pause(which, "5/1/2027");
    all.at("2027-01-05T02:59");
    assertThat(all.shown(which, "pausedUntil")).isEqualTo("2027-01-05");
    assertThat(listed(which, "pausedUntil")).isEqualTo("2027-01-05");
    all.at("2027-01-05T03:00");
    assertThat(all.shown(which, "pausedUntil")).isEqualTo("-");
    assertThat(listed(which, "pausedUntil")).isNull();
    // 11 am in Sydney is 8 am in Perth.
    assertThat(all.remindedAt("2027-01-05T11:00")).isEmpty();
    assertThat(all.remindedAt("2027-01-05T14:00")).hasSize(1);
  }

  /** In Perth it is the evening before. */
  @Test
  void theDayIsNotTheOneOfThePractice() {
    helper.asAdministrator("UPDATE core.practice SET time_zone = 'Australia/Perth'");
    var which = all.sent();
    all.at("2027-01-05T00:30");
    all.pause(which, "5/1/2027", null, null, null).then().body("first", equalTo("2027-01-06"));
    all.pause(which, "6/1/2027");
    assertThat(all.remindedAt("2027-01-05T11:00")).isEmpty();
    all.at("2027-01-05T23:59");
    assertThat(all.shown(which, "pausedUntil")).isEqualTo("2027-01-06");
    all.at("2027-01-06T00:00");
    assertThat(all.shown(which, "pausedUntil")).isEqualTo("-");
    assertThat(all.remindedAt("2027-01-06T11:00")).hasSize(1);
  }

  /** The clocks go forward on Sunday 3 October. */
  @Test
  void inOctoberTheMorningIsTheOneOfTheNewTime() {
    all.at("2027-08-20T12:00");
    var which = all.sent();
    assertDone(all.pause(which, "20/10/2027", null, null, "2027-11-03"));
    assertThat(all.linkOf(which)).isEqualTo("1 2027-11-03 23:59");
    assertDone(all.pause(which, "4/10/2027", null, "2027-10-20", null));
    assertThat(all.remindedAt("2027-10-04T08:59")).isEmpty();
    assertThat(all.remindedAt("2027-10-04T11:00")).hasSize(1);
  }

  /** The clocks go back on 4 April in Sydney, and never change in Brisbane and in Perth. */
  @ParameterizedTest
  @CsvSource({
    "NSW, 2027-04-19 23:59, 08:59, 11:00",
    "QLD, 2027-04-19 23:59, 08:59, 11:00",
    "WA, 2027-04-20 01:59, 10:59, 13:00"
  })
  void theWholeLastDayCountsWhateverTheClocksDo(
      String state, String end, String before, String comesAt) {
    var which = all.sent(state);
    assertDone(all.pause(which, "5/4/2027", null, null, "2027-04-19"));
    assertThat(all.linkOf(which)).isEqualTo("1 " + end);
    assertThat(all.remindedAt("2027-04-05T" + before)).isEmpty();
    assertThat(all.remindedAt("2027-04-05T" + comesAt)).hasSize(1);
  }

  // TOO_OFTEN

  @Test
  void afterTenChangesInADayItSaysWhenTheNextOneIsPossible() {
    var which = all.opened();
    String shown = null;
    var first = clock.instant();
    for (var day = 10; day < 20; day++) {
      var until = "2027-01-" + day;
      assertDone(all.pause(which, until, null, shown, null));
      shown = until;
      clock.forward(Duration.ofMinutes(1));
    }
    var limited = all.pause(which, "25/1/2027", null, shown, null);
    assertRefused(limited, 429, "date-limit");
    limited.then().body("nextAt", equalTo(first.plus(Duration.ofDays(1)).toString()));
    // The same day again is no change, the other side has its own ten, and an end always works.
    assertDone(all.pause(which, shown, null, shown, null));
    chosen(which, "2027-01-12");
    assertDone(all.endPause(which, shown));
    assertRefused(all.pause(which, "25/1/2027", null, null, null), 429, "date-limit");
    clock.stopAt(first.plus(Duration.ofDays(1)));
    all.pause(which, "25/1/2027");
  }

  @Test
  void howOftenIsASetting() {
    all.set(Setting.DATE_CHANGES_PER_DAY, 5);
    var which = all.opened();
    String shown = null;
    for (var day = 10; day < 15; day++) {
      assertDone(all.pause(which, "2027-01-" + day, null, shown, null));
      chosen(which, "2027-01-" + day);
      shown = "2027-01-" + day;
    }
    assertRefused(all.pause(which, "20/1/2027", null, shown, null), 429, "date-limit");
    assertRefused(choose(which, "20/1/2027"), 429, "date-limit");
  }

  // AT_ONCE

  /** The gate had let it in, and the session ended while it waited for the Request. */
  @Test
  void whoIsSignedOutWhileWaitingPausesNothing() throws Exception {
    var which = all.sent();
    var press = all.toPause(which, "8/1/2027", null, null, null);
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM transfers.request WHERE id = '%s' FOR UPDATE".formatted(which.request()),
            press::get,
            () -> helper.asAdministrator("DELETE FROM core.session"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(all.stored(which)).isEqualTo("- - -");
  }

  private Void run() {
    all.another().runDue();
    return null;
  }

  /** So many that are paused never keep the job from the others. */
  @Test
  void noneThatIsPausedIsEvenLookedAt() {
    var which = all.sent();
    assertThat(all.isAnyFoundOn("2027-01-05")).isTrue();
    all.pause(which, "8/1/2027");
    assertThat(all.isAnyFoundOn("2027-01-05")).isFalse();
    assertThat(all.isAnyFoundOn("2027-01-07")).isFalse();
    assertThat(all.isAnyFoundOn("2027-01-08")).isTrue();
  }

  @Test
  void aPauseThatComesBeforeTheJobStopsIt() throws Exception {
    var which = all.sent();
    all.at("2026-12-29T11:00");
    var press = all.toPause(which, "8/1/2027", null, null, null);
    Callable<Void> pause =
        () -> {
          assertDone(press.get());
          return null;
        };
    for (var done : helper.whileLocked(HOLD, pause, this::run)) {
      done.get();
    }
    assertThat(all.historyOf(which)).containsExactly(days(PAUSED, null, "2027-01-08"));
  }

  /**
   * The job had found it before the pause, and looked closer after it. What it remembers for the
   * rest of the day must not outlast the pause.
   */
  @Test
  void whatTheJobSawOfAPauseIsForgottenWithIt() throws Exception {
    var which = all.sent();
    all.at("2026-12-29T11:00");
    var press = all.toPause(which, "8/1/2027", null, null, null);
    var server = all.another();
    Callable<Void> pause =
        () -> {
          assertDone(press.get());
          return null;
        };
    Callable<Void> job =
        () -> {
          server.runDue();
          return null;
        };
    for (var done : helper.whileLocked(HOLD, pause, job)) {
      done.get();
    }
    assertThat(all.historyOf(which)).containsExactly(days(PAUSED, null, "2027-01-08"));
    all.at("2026-12-29T11:10");
    assertDone(all.endPause(which, "2027-01-08"));
    all.at("2026-12-29T11:20");
    server.runDue();
    assertThat(all.historyOf(which)).endsWith(days(ENDED, "2027-01-08", null), made(1));
  }

  @Test
  void aPauseRemovesWhatTheJobHasJustMade() throws Exception {
    var which = all.sent();
    all.at("2026-12-29T11:00");
    var press = all.toPause(which, "8/1/2027", null, null, null);
    Callable<Void> pause =
        () -> {
          assertDone(press.get());
          return null;
        };
    for (var done : helper.whileLocked(HOLD, this::run, pause)) {
      done.get();
    }
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(counted(which)).isEqualTo("0");
    assertThat(all.shown(which, "sent", "nextOn")).isEqualTo("0 2027-01-08");
    assertThat(all.historyOf(which))
        .containsExactly(
            made(1), "REMINDER_NEVER_LEFT JOB {\"NUMBER\": 1}", days(PAUSED, null, "2027-01-08"));
  }

  /** Whoever pauses removes what waits. Should one slip through, it is asked about as it leaves. */
  @ParameterizedTest
  @CsvSource({
    "paused_until = '2026-12-30', 0",
    "paused_until = '2026-12-29', 1",
    "remind_on = '2027-01-08', 0"
  })
  void whatWaitsIsAskedAboutOnceMoreAsItLeaves(String change, int left) {
    var which = all.opened();
    all.at("2026-12-29T11:00");
    all.another().runDue();
    assertThat(all.shown(which, "why")).isEqualTo("LEAVING");
    helper.asAdministrator(
        "UPDATE transfers.request SET %s WHERE id = '%s'".formatted(change, which.request()));
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(left);
  }

  @Test
  void ofTwoWhoPauseTheSecondHears() throws Exception {
    var which = all.sent();
    var first = all.toPause(which, "8/1/2027", null, null, null);
    var second = all.toPause(which, "9/1/2027", null, null, null);
    var answers = helper.whileLocked(HOLD, first::get, second::get);
    assertDone(answers.getFirst().get());
    assertRefused(answers.getLast().get(), 409, "request-changed");
    assertThat(all.stored(which)).startsWith("2027-01-08 ");
  }

  @Test
  void aPauseAndAChosenDayBothStay() throws Exception {
    var which = all.opened();
    var pause = all.toPause(which, "29/1/2027", null, null, null);
    var answers = helper.whileLocked(HOLD, pause::get, () -> choose(which, "18/1/2027"));
    assertDone(answers.getFirst().get());
    answers.getLast().get().then().statusCode(200);
    assertThat(all.stored(which)).isEqualTo("2027-01-29 - 2027-01-18");
    assertThat(listed(which, "pausedUntil")).isEqualTo("2027-01-29");
    assertThat(listed(which, "askedOn")).isEqualTo("2027-01-18");
  }

  /**
   * Practice, SigningPack, Request, link: as everybody else, so nobody ever waits in a circle. For
   * a visitor, finding the visit holds the link for a moment before that and lets it go again, so
   * only the first three can be tried.
   */
  @ParameterizedTest
  @CsvSource({
    "core.practice, true",
    "transfers.signing_pack, true",
    "transfers.request, true",
    "core.access_grant, true",
    "core.practice, false",
    "transfers.signing_pack, false",
    "transfers.request, false"
  })
  void bothTakeTheLocksInTheOrderOfEverybody(String waitsFor, boolean isPause) throws Exception {
    var which = all.opened();
    var press = all.toPause(which, "15/3/2027", null, null, "2027-03-29");
    var rows = new LinkedHashMap<String, String>();
    rows.put("core.practice", which.practice().id().toString());
    rows.put(
        "transfers.signing_pack",
        all.ask(
            "SELECT pack_id FROM transfers.request WHERE id = '%s'".formatted(which.request())));
    rows.put("transfers.request", which.request());
    rows.put("core.access_grant", which.link().link());
    var tables = List.copyOf(rows.keySet());
    var lock = "SELECT 1 FROM %s WHERE id = '%s' FOR UPDATE";
    var answer =
        helper.whileOneWaits(
            lock.formatted(waitsFor, rows.get(waitsFor)),
            () -> isPause ? press.get() : choose(which, "18/1/2027"),
            () -> {
              var free =
                  tables.stream()
                      .filter(table ->
                          !helper
                              .asAdministrator(
                                  lock.formatted(table, rows.get(table)) + " SKIP LOCKED")
                              .isEmpty())
                      .toList();
              assertThat(free)
                  .isEqualTo(tables.subList(tables.indexOf(waitsFor) + 1, tables.size()));
              assertThat(all.stored(which)).isEqualTo("- - -");
            });
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(isPause ? 204 : 200);
  }

  /** Nothing that ended while somebody waited gets longer. */
  @Test
  void aWithdrawalAtTheSameMomentComesFirst() throws Exception {
    var which = all.sent();
    var pause = all.toPause(which, "15/3/2027", null, null, "2027-03-29");
    var answer =
        helper.whileItChanges(
            """
            SELECT 1 FROM core.practice FOR UPDATE;
            UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN',
              status_since = now() WHERE id = '%s';
            UPDATE core.access_grant SET ended_at = now(), end_reason = 'NOT_POSSIBLE' WHERE id = '%s'\
            """
                .formatted(which.request(), which.link().link()),
            pause::get);
    assertRefused(answer, 409, "request-ended");
    assertThat(all.linkOf(which)).startsWith("0 ");
  }

  // Who sees the reason, and who may do it

  /** Everything that is stored, but for the one place, and what leaves. */
  @Test
  void theReasonStandsOnlyInTheRequest() {
    var which = all.opened();
    assertDone(all.pause(which, "15/3/2027", REASON, null, "2027-03-29"));
    chosen(which, "18/1/2027");
    assertThat(all.shown(which, "pauseReason")).isEqualTo(REASON);
    var tables =
        helper.asAdministrator(
            """
            SELECT quote_ident(table_schema) || '.' || quote_ident(table_name)
            FROM information_schema.tables
            WHERE table_type = 'BASE TABLE' AND table_schema IN ('core', 'transfers')\
            """);
    assertThat(tables).contains("transfers.request", "core.history", "core.email");
    var found =
        tables.stream()
            .filter(table ->
                !all.ask(
                        "SELECT count(*) FROM %s t WHERE strpos(t::text, 'Dr Quill') > 0"
                            .formatted(table))
                    .equals("0"))
            .toList();
    assertThat(found).containsExactly("transfers.request");
    var visitor = which.link().post("/request", null);
    visitor.then().statusCode(200).body("reminder.chosen", equalTo("2027-01-18"));
    assertThat(visitor.asString()).doesNotContain("Dr Quill", "2027-03-15", "aused");
    var left = all.remindedAt("2027-01-18T11:00");
    assertThat(left).hasSize(1);
    assertThat(left.getFirst().text()).doesNotContain("Dr Quill", "aused");
    assertDone(all.endPause(which, "2027-03-15"));
    assertThat(all.stored(which)).doesNotContain("Dr Quill");
  }

  @Test
  void whatCanGetIntoALogNeverSaysWhy() {
    var day = LocalDate.parse("2027-01-08");
    assertThat(new PauseRequest("a@b.example", "8/1/2027", REASON, day, null).toString())
        .doesNotContain("Dr Quill");
    assertThat(
            new RemindersAnswer(1, 4, null, null, null, day, REASON, null, null, null, true, true)
                .toString())
        .doesNotContain("Dr Quill");
  }

  @Test
  void onlyThePeopleOfThePracticeCanDoIt() {
    var which = all.sent();
    all.pause(which, "8/1/2027");
    var staff = practices.person(all.two(), "STAFF");
    var session = practices.sessionOf(staff);
    for (var practice : List.of(all.one(), all.two())) {
      var there = "/api/staff/practices/%s/requests/%s/".formatted(practice.id(), which.request());
      var pause = new HashMap<String, Object>();
      pause.putAll(
          Map.of("pressedBy", staff.email(), "until", "9/1/2027", "shownUntil", "2027-01-08"));
      assertRefused(postIn(session, there + "pause", pause), 404, "not-found");
      pause.remove("until");
      assertRefused(postIn(session, there + "pause/end", pause), 404, "not-found");
    }
    // An old page that belongs to somebody else.
    var own = practices.sessionOf(practices.person(all.one(), "STAFF"));
    assertRefused(
        postIn(
            own,
            path(which, "pause/end"),
            Map.of("pressedBy", "somebody@else.example", "shownUntil", "2027-01-08")),
        404,
        "not-found");
    assertThat(all.stored(which)).isEqualTo("2027-01-08 - -");
    practices.suspend(all.one());
    all.pause(which, "9/1/2027", null, "2027-01-08", null).then().statusCode(403);
    all.endPause(which, "2027-01-08").then().statusCode(403);
    assertThat(all.stored(which)).isEqualTo("2027-01-08 - -");
  }

  @Test
  void whatIsNotThereIsNotFound() {
    var which = all.sent();
    var staff = practices.person(all.one(), "STAFF");
    postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/pause"
                .formatted(all.one().id(), UUID.randomUUID()),
            Map.of("pressedBy", staff.email(), "until", "8/1/2027"))
        .then()
        .statusCode(404)
        .body("why", nullValue());
    assertThat(all.stored(which)).isEqualTo("- - -");
  }
}
