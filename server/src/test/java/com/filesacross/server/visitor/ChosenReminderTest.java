package com.filesacross.server.visitor;

import static com.filesacross.server.testing.RemindedRequests.choose;
import static com.filesacross.server.testing.RemindedRequests.chosen;
import static com.filesacross.server.testing.RemindedRequests.days;
import static com.filesacross.server.testing.RemindedRequests.made;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.Reminders;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * An Old Practice chooses the day on which it is reminded (Story 5.2, FR-20). Everything is sent
 * and opened at noon on Thursday 24 December 2026, with a link that ends at noon on Monday 22
 * February.
 */
@ServerTest
class ChosenReminderTest {

  private static final String CHOSEN = "REMINDER_CHOSEN VISITOR";
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";

  /** No number, because it isn't one of those that the practice wants. */
  private static final String ASKED = days("REMINDER_MADE JOB", null, "%s");

  private static final String MORE_TIME =
      "If you need more time, open the link and choose \"Remind me on\".";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject RemindedRequests all;
  @Inject Reminders reminders;
  @Inject LinkDeadlines deadlines;
  @Inject EmailWorker emails;

  @BeforeEach
  void twoPracticesWithSignedForms() {
    all.begin();
  }

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** What the page of the Old Practice says about it. */
  private static JsonPath seen(Sent which) {
    var answer = which.link().post("/request", null);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private String statusOf(Sent which) {
    return all.ask(
        "SELECT status FROM transfers.request WHERE id = '%s'".formatted(which.request()));
  }

  // REMIND_ME, REMIND_ME_THEN

  @Test
  void theOthersWaitAndOneComesOnThatDay() {
    var which = all.opened();
    assertThat(seen(which).getMap("reminder"))
        .containsOnlyKeys("first", "last", "chosen", "comesOn")
        .containsEntry("first", "2026-12-25")
        .containsEntry("last", "2027-01-23")
        .containsEntry("chosen", null)
        .containsEntry("comesOn", null);
    var answer = chosen(which, "16/1/2027");
    // A Saturday, so it comes on the Monday after it.
    assertThat(answer.getMap(""))
        .isEqualTo(
            Map.of(
                "first",
                "2026-12-25",
                "last",
                "2027-01-23",
                "chosen",
                "2027-01-16",
                "comesOn",
                "2027-01-18"));
    assertThat(seen(which).getMap("reminder")).isEqualTo(answer.getMap(""));
    assertThat(all.shown(which, "sent", "most", "nextOn", "why", "askedOn"))
        .isEqualTo("0 4 2027-01-18 - 2027-01-16");
    // Staff see it on the page and in the list, without an email.
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();

    assertThat(all.daysOfReminders("2026-12-25", "2027-01-17")).isEmpty();
    var left = all.remindedAt("2027-01-18T11:00");
    assertThat(left).hasSize(1);
    assertThat(SentEmails.tokenIn(left.getFirst())).isEqualTo(which.link().token());
    assertThat(left.getFirst().text())
        .contains(
            "You asked us to remind you of our signed request for a patient's records. You can"
                + " upload the record with this link, and you can wait until any fee is paid. "
                + MORE_TIME)
        .doesNotContain("You have opened", "it hasn't been opened");
    assertThat(statusOf(which)).isEqualTo("OPENED");
    all.openAgain(which);
    assertThat(seen(which).getString("reminder.chosen")).isNull();
    // The next one comes after the whole interval, and all four of them.
    assertThat(all.shown(which, "sent", "most", "nextOn", "askedOn")).isEqualTo("0 4 2027-01-25 -");
    assertThat(all.daysOfReminders("2027-01-19", "2027-02-20"))
        .containsExactly("2027-01-25", "2027-02-01", "2027-02-08", "2027-02-15");
    assertThat(all.historyOf(which))
        .startsWith(days(CHOSEN, null, "2027-01-16"), ASKED.formatted("2027-01-16"), made(1));
  }

  /**
   * Also when all the usual ones were sent and they have run out, and when there are none. It
   * brings none of those back, also when the practice wants more of them by now.
   */
  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void oneComesEvenIfNoneIsLeft(int most) {
    all.set(Setting.REMINDERS, most);
    var which = all.opened();
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-05")).hasSize(most);
    var ranOut = most == 0 ? "ANSWER_TIME_OVER JOB {}" : "REMINDERS_RAN_OUT JOB {}";
    assertThat(all.historyOf(which)).endsWith(ranOut);
    all.at("2027-01-05T15:00");
    all.openAgain(which);
    chosen(which, "2027-01-12");
    all.set(Setting.REMINDERS, 4);
    assertThat(all.shown(which, "nextOn", "why")).isEqualTo("2027-01-12 -");
    assertThat(all.daysOfReminders("2027-01-06", "2027-01-12")).containsExactly("2027-01-12");
    assertThat(all.shown(which, "why")).isEqualTo("RAN_OUT");
    assertThat(all.daysOfReminders("2027-01-13", "2027-01-30")).isEmpty();
    assertThat(all.historyOf(which))
        .endsWith(ranOut, days(CHOSEN, null, "2027-01-12"), ASKED.formatted("2027-01-12"));
  }

  /** The day after the last one, for which the interval doesn't matter. */
  @Test
  void itComesOnTheDayAfterTheLastOne() {
    var which = all.opened();
    assertThat(all.remindedAt("2026-12-29T11:00")).hasSize(1);
    all.at("2026-12-29T13:00");
    all.openAgain(which);
    chosen(which, "30/12/2026");
    assertThat(all.remindedAt("2026-12-30T11:00")).hasSize(1);
    assertThat(all.shown(which, "sent", "nextOn")).isEqualTo("1 2027-01-04");
  }

  /** It was refused until noon, so it never left and is still to do. */
  @Test
  void oneThatNeverLeftComesOnTheNextWeekday() {
    var which = all.opened();
    chosen(which, "8/1/2027");
    all.at("2027-01-08T11:00");
    reminders.runDue();
    assertThat(all.shown(which, "why")).isEqualTo("LEAVING");
    all.at("2027-01-08T12:00");
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(all.shown(which, "nextOn", "askedOn")).isEqualTo("2027-01-11 2027-01-08");
    all.openAgain(which);
    assertThat(seen(which).getString("reminder.comesOn")).isEqualTo("2027-01-11");
    assertThat(all.daysOfReminders("2027-01-09", "2027-01-13")).containsExactly("2027-01-11");
    assertThat(all.historyOf(which))
        .containsExactly(
            days(CHOSEN, null, "2027-01-08"),
            ASKED.formatted("2027-01-08"),
            days("REMINDER_NEVER_LEFT JOB", null, "2027-01-08"),
            ASKED.formatted("2027-01-08"));
  }

  /** Whoever asked for a day isn't pushed to the next one by others. */
  @Test
  void itIsAmongThoseThatAMailboxGets() {
    all.set(Setting.REMINDERS_PER_MORNING, 1);
    var which = all.opened();
    var entry = all.entry("NSW");
    practices.confirmAddress(all.one(), entry, RemindedRequests.MAILBOX);
    var urgent = all.send(all.one(), entry);
    helper.asAdministrator(
        "UPDATE transfers.request SET is_urgent = true, sent_urgent = true WHERE id = '%s'"
            .formatted(urgent.request()));
    chosen(which, "29/12/2026");
    assertThat(all.remindedAt("2026-12-29T11:00")).hasSize(1);
    assertThat(all.shown(which, "askedOn")).isEqualTo("-");
    assertThat(all.historyOf(urgent)).isEmpty();
  }

  // One that can't come any more

  /**
   * It was for the last possible day, and nothing left then: the link was locked, or the server was
   * off. The page says it at once, and the list after the next clean-up.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void oneThatComesTooLateIsGone(boolean isLocked) {
    var which = all.opened();
    all.at("2027-02-10T15:00");
    all.openAgain(which);
    chosen(which, "19/2/2027");
    if (isLocked) {
      helper.asAdministrator(
          "UPDATE core.access_grant SET locked_at = made_at WHERE id = '%s'"
              .formatted(which.link().link()));
    }
    all.at("2027-02-19T11:29");
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("- - 2027-02-19");
    all.at("2027-02-19T11:30");
    assertThat(all.shown(which, "askedOn", "nextOn", "why")).isEqualTo("- - NOT_POSSIBLE");
    all.cleanUp();
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.shown(which, "askedOn", "nextOn", "why")).isEqualTo("- - NOT_POSSIBLE");
    assertThat(all.daysOfReminders("2027-02-20", "2027-02-23")).isEmpty();
    // None of the usual ones was ever sent, so nobody hears that they have run out.
    assertThat(all.historyOf(which)).containsExactly(days(CHOSEN, null, "2027-02-19"), missed());
  }

  private static String missed() {
    return days("REMINDER_NEVER_LEFT JOB", null, "2027-02-19");
  }

  /**
   * The job finds it in the morning too, before any clean-up. By then the time of the link is over,
   * so the same clean-up closes the Request, before or after it looks at the day.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theJobNeverSaysThatItRanOut(boolean isClosedFirst) {
    var which = all.opened();
    all.endLinkAt(which, "2027-01-11T12:00");
    chosen(which, "8/1/2027");
    assertThat(all.daysOfReminders("2027-01-09", "2027-01-12")).isEmpty();
    assertThat(all.historyOf(which)).containsExactly(days(CHOSEN, null, "2027-01-08"));
    if (isClosedFirst) {
      deadlines.run(
          PracticeScope.of(which.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
      assertThat(all.statusOf(which)).isEqualTo("CLOSED EXPIRED");
    }
    all.cleanUp();
    assertThat(all.statusOf(which)).isEqualTo("CLOSED EXPIRED");
    assertThat(all.historyOf(which))
        .hasSize(2)
        .endsWith(days("REMINDER_NEVER_LEFT JOB", null, "2027-01-08"));
  }

  /** With none wanted, the time for an answer is over then, as it is without it. */
  @Test
  void withNoneWantedTheTimeIsOver() {
    all.set(Setting.REMINDERS, 0);
    var which = all.opened();
    all.at("2027-02-10T15:00");
    all.openAgain(which);
    chosen(which, "19/2/2027");
    all.at("2027-02-19T15:00");
    all.cleanUp();
    assertThat(all.shown(which, "why")).isEqualTo("TIME_OVER");
    assertThat(all.historyOf(which))
        .containsExactly(days(CHOSEN, null, "2027-02-19"), missed(), "ANSWER_TIME_OVER JOB {}");
  }

  /** It was made and never left, which the History says already. */
  @Test
  void oneThatNeverLeftIsSaidOnce() {
    var which = all.opened();
    all.at("2027-02-10T15:00");
    all.openAgain(which);
    chosen(which, "19/2/2027");
    all.at("2027-02-19T11:00");
    reminders.runDue();
    all.at("2027-02-19T12:00");
    emails.sendDue();
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.historyOf(which))
        .containsExactly(days(CHOSEN, null, "2027-02-19"), ASKED.formatted("2027-02-19"), missed());
  }

  /** The link gets longer, but the day is over. Only the usual ones come back. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aLaterPauseSendsNothingForAnOldDay(boolean isCleanedUp) {
    var which = all.opened();
    all.at("2027-02-10T15:00");
    all.openAgain(which);
    chosen(which, "19/2/2027");
    all.at("2027-02-19T15:00");
    if (isCleanedUp) {
      all.cleanUp();
    }
    all.pause(which, "15/3/2027", null, null, "2027-03-29").then().statusCode(204);
    assertThat(all.stored(which)).isEqualTo("2027-03-15 - -");
    assertThat(all.daysOfReminders("2027-02-20", "2027-03-15")).containsExactly("2027-03-15");
    assertThat(all.historyOf(which)).contains(missed()).endsWith(made(1));
  }

  /** While the address is held up, the link gets longer, so nobody knows yet. */
  @Test
  void duringAHoldADayIsNotGivenUp() {
    var which = all.opened();
    all.at("2027-02-10T15:00");
    all.openAgain(which);
    chosen(which, "19/2/2027");
    all.at("2027-02-18T12:00");
    practices.proposeAddress(all.two(), which.entry(), "other@middle.example");
    all.at("2027-02-21T11:59");
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("- - 2027-02-19");
    practices.takeBackAddress(which.entry());
    assertThat(all.daysOfReminders("2027-02-22", "2027-02-24")).containsExactly("2027-02-22");
  }

  /** The page says why no reminder comes, and the day lay ahead, so the History says nothing. */
  @Test
  void withAnotherAddressTheDayIsGone() {
    var which = all.opened();
    chosen(which, "8/1/2027");
    practices.replaceAddress(all.two(), which.entry(), "new.desk@middle.example");
    assertThat(all.shown(which, "askedOn", "why")).isEqualTo("- ADDRESS");
    all.cleanUp();
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.shown(which, "askedOn", "why")).isEqualTo("- ADDRESS");
    assertThat(all.historyOf(which)).containsExactly(days(CHOSEN, null, "2027-01-08"));
  }

  // REMIND_ME_NOT

  @ParameterizedTest
  @CsvSource({
    ", MISSING",
    "soon, NO_SUCH_DAY",
    "30/2/2027, NO_SUCH_DAY",
    "23/12/2026, TOO_EARLY",
    "24/12/2026, TOO_EARLY",
    "24/1/2027, TOO_LATE"
  })
  void aDayIsWithinThirtyDays(String day, String why) {
    var which = all.opened();
    var answer = choose(which, day);
    assertRefused(answer, 422, "day-wrong");
    answer
        .then()
        .body("why", equalTo(why))
        .body("first", equalTo("2026-12-25"))
        .body("last", equalTo("2027-01-23"));
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.historyOf(which)).isEmpty();
    chosen(which, "23/1/2027");
  }

  @Test
  void aLongTextIsNoDay() {
    var which = all.opened();
    choose(which, " ".repeat(101)).then().statusCode(422).body("why", equalTo("NO_SUCH_DAY"));
  }

  @Test
  void howFarAheadIsASetting() {
    all.set(Setting.LATEST_CHOSEN_REMINDER, 7);
    assertThat(seen(all.opened()).getString("reminder.last")).isEqualTo("2026-12-31");
  }

  /** The first morning from the 20th is on the day on which the link ends. */
  @Test
  void aDayHasAMorningBeforeTheLinkEnds() {
    var which = all.opened();
    all.at("2027-02-10T15:00");
    all.openAgain(which);
    assertThat(seen(which).getString("reminder.last")).isEqualTo("2027-02-19");
    assertRefused(choose(which, "20/2/2027"), 422, "day-wrong");
    chosen(which, "19/2/2027");
    assertThat(all.remindedAt("2027-02-19T11:00"))
        .hasSize(1)
        .allSatisfy(email ->
            // No other day is possible after this one.
            assertThat(email.text()).contains("You asked us").doesNotContain("more time"));
    assertThat(all.linkOf(which)).isEqualTo("0 2027-02-22 12:00");
  }

  @ParameterizedTest
  @ValueSource(strings = {"the end of the link", "the key", "the status", "another sending"})
  void whereNoneCouldComeNoneIsOffered(String missing) {
    var which = all.opened();
    switch (missing) {
      case "the end of the link" -> all.endLinkAt(which, "2026-12-27T11:59");
      case "the key" ->
          helper.asAdministrator(
              """
              SET LOCAL session_replication_role = replica;
              UPDATE core.access_grant SET key_version = 9 WHERE id = '%s'\
              """
                  .formatted(which.link().link()));
      case "another sending" -> all.isAboutToBeSentAgain(which);
      default -> all.move(which, Status.CANNOT_UPLOAD);
    }
    assertThat(seen(which).getMap("reminder")).isNull();
    assertRefused(choose(which, "25/12/2026"), 409, "request-changed");
    assertThat(all.stored(which)).isEqualTo("- - -");
  }

  // ANOTHER_DAY

  @Test
  void theLastChoiceCounts() {
    var which = all.opened();
    var other = new LinkedHashMap<String, String>();
    var link = which.link();
    var window =
        new Sent(
            which.practice(),
            which.entry(),
            which.request(),
            which.address(),
            new Opened(link.asked(), link.request(), link.token(), link.link(), other));
    clock.forward(Duration.ofMinutes(5));
    requests.enter(window.link());
    chosen(which, "12/1/2027");
    chosen(window, "8/1/2027");
    chosen(which, "14/1/2027");
    chosen(window, "2027-01-14");
    assertThat(all.historyOf(which))
        .containsExactly(
            days(CHOSEN, null, "2027-01-12"),
            days(CHOSEN, "2027-01-12", "2027-01-08"),
            days(CHOSEN, "2027-01-08", "2027-01-14"));
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-15")).containsExactly("2027-01-14");
  }

  @Test
  void theSameDayIsNoChangeAndTenOthersAreTheMost() {
    var which = all.opened();
    var first = clock.instant();
    for (var day = 10; day < 20; day++) {
      chosen(which, "2027-01-" + day);
      chosen(which, "2027-01-" + day);
      clock.forward(Duration.ofMinutes(1));
    }
    assertThat(all.historyOf(which)).hasSize(10);
    var limited = choose(which, "2027-01-20");
    assertRefused(limited, 429, "date-limit");
    limited
        .then()
        .body("nextAt", equalTo(first.plus(Duration.ofDays(1)).toString()))
        .body("triesLeft", nullValue());
    chosen(which, "2027-01-19");
    // Staff have ten of their own.
    all.pause(which, "20/1/2027");
  }

  /** A usual one is being sent and can't be stopped. The day is saved all the same, and once. */
  @Test
  void whileOneIsBeingSentTheDayIsSavedOnce() {
    var which = all.opened();
    all.at("2026-12-29T11:00");
    all.openAgain(which);
    reminders.runDue();
    all.isBeingSent();
    for (var press = 0; press < 2; press++) {
      var answer = chosen(which, "8/1/2027");
      assertThat(answer.getString("chosen")).isEqualTo("2027-01-08");
      assertThat(answer.getString("comesOn")).isEqualTo("2027-01-08");
    }
    assertThat(all.shown(which, "why", "askedOn")).isEqualTo("LEAVING 2027-01-08");
    assertThat(seen(which).getString("reminder.comesOn")).isEqualTo("2027-01-08");
    assertThat(all.historyOf(which)).containsExactly(made(1), days(CHOSEN, null, "2027-01-08"));
  }

  /** The only possible day ends being one at midnight, whenever that comes while it is saved. */
  @Test
  void midnightNeverMakesAnError() {
    var which = all.opened();
    all.at("2027-02-18T23:00");
    all.openAgain(which);
    var answers = new ArrayList<Integer>();
    for (var questions = 0; questions < 40; questions++) {
      helper.asAdministrator("UPDATE transfers.request SET remind_on = NULL");
      helper.asAdministrator("TRUNCATE core.history");
      clock.stopAt(
          RemindedRequests.moment("2027-02-18T23:59:59"),
          questions,
          RemindedRequests.moment("2027-02-19T00:00:01"));
      var answer = choose(which, "19/2/2027");
      answers.add(answer.statusCode());
    }
    assertThat(answers).contains(200, 409).doesNotContain(500);
  }

  // BOTH

  @ParameterizedTest
  @CsvSource({"2027-01-08, 2027-01-13", "2027-01-13, 2027-01-18", "2027-01-19, 2027-01-25"})
  void aPauseDoesNotHoldBackTheChosenDay(String day, String next) {
    var which = all.opened();
    chosen(which, day);
    all.pause(which, "13/1/2027");
    assertThat(all.shown(which, "nextOn", "pausedUntil", "askedOn"))
        .isEqualTo(day + " 2027-01-13 " + day);
    // The next one is a usual one, after the interval.
    assertThat(all.daysOfReminders("2026-12-28", next)).containsExactly(day, next);
  }

  /** One that was made for that day this morning leaves, whatever Staff do meanwhile. */
  @Test
  void aPauseLeavesTheOneThatWasAskedFor() {
    var which = all.opened();
    chosen(which, "8/1/2027");
    all.at("2027-01-08T11:00");
    reminders.runDue();
    all.pause(which, "20/1/2027");
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertThat(all.historyOf(which))
        .containsExactly(
            days(CHOSEN, null, "2027-01-08"),
            ASKED.formatted("2027-01-08"),
            days("REMINDERS_PAUSED PERSON", null, "2027-01-20"));
  }

  @Test
  void aPauseChangesNothingThatAVisitorSees() {
    var which = all.opened();
    var before = which.link().post("/request", null).asString();
    all.pause(which, "20/1/2027", "Invented holidays", null, null).then().statusCode(204);
    assertThat(which.link().post("/request", null).asString()).isEqualTo(before);
    var chosen = chosen(which, "12/1/2027").getMap("");
    assertThat(chosen).containsOnlyKeys("first", "last", "chosen", "comesOn");
  }

  // The words of the usual one

  @Test
  void onceItIsOpenedAReminderSaysHowToGetMoreTime() {
    var which = all.opened();
    assertThat(all.remindedAt("2026-12-29T11:00").getFirst().text())
        .contains("You have opened our signed request", "any fee is paid. " + MORE_TIME);
    all.endLinkAt(which, "2027-01-06T12:00");
    // On the 4th, no other day is left.
    assertThat(all.remindedAt("2027-01-04T11:00").getFirst().text())
        .contains("You have opened our signed request")
        .doesNotContain("more time");
  }

  @Test
  void beforeItIsOpenedNothingIsSaidAboutIt() {
    all.sent();
    assertThat(all.remindedAt("2026-12-29T11:00").getFirst().text())
        .contains("it hasn't been opened yet")
        .doesNotContain("more time");
  }

  /** Whoever sent files that came back hears that, also on the day that it chose afterwards. */
  @Test
  void afterFilesCameBackItSaysSo() {
    var which = all.opened();
    chosen(which, "8/1/2027");
    all.pause(which, "15/1/2027");
    all.move(which, Status.BEING_CHECKED);
    helper.asAdministrator(
        """
        INSERT INTO transfers.delivery (id, practice_id, request_id, round, made_at, returned_at,
          returned_why)
        VALUES (gen_random_uuid(), '%1$s', '%2$s', 1, '%3$s', '%3$s', 'ALL_REFUSED')\
        """
            .formatted(which.practice().id(), which.request(), clock.instant()));
    all.move(which, Status.OPENED);
    // The pause goes on, and the day is gone.
    assertThat(all.shown(which, "pausedUntil", "askedOn", "nextOn"))
        .isEqualTo("2027-01-15 - 2027-01-15");
    chosen(which, "12/1/2027");
    var left = all.remindedAt("2027-01-12T11:00");
    assertThat(left).hasSize(1);
    assertThat(left.getFirst().text())
        .contains("You sent files for our signed request", "Please send them again. " + MORE_TIME)
        .doesNotContain("You asked us", "You have opened");
  }

  // STATUS_CHANGES

  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"CANNOT_UPLOAD", "BEING_CHECKED", "REFUSED"})
  void everyAnswerEndsTheChoice(Status to) {
    var which = all.opened();
    chosen(which, "8/1/2027");
    all.move(which, to);
    assertThat(all.stored(which)).isEqualTo("- - -");
    assertThat(all.daysOfReminders("2027-01-07", "2027-01-20")).isEmpty();
    if (to != Status.REFUSED) {
      all.move(which, Status.OPENED);
      assertThat(all.shown(which, "askedOn")).isEqualTo("-");
    }
  }

  // Who may do it

  /** Whatever the reason, it is the same answer as for every other call. */
  @ParameterizedTest
  @ValueSource(strings = {"no browser", "unknown", "ended", "locked", "held", "suspended"})
  void withoutAnOpenLinkEverythingIsTheSame(String why) {
    var which = all.opened();
    var link = which.link();
    var cookies = why.equals("no browser") ? Map.<String, String>of() : link.cookies();
    var id = why.equals("unknown") ? "0197e000-0000-7000-8000-00000000dead" : link.link();
    var asked = new Opened(link.asked(), link.request(), link.token(), id, cookies);
    switch (why) {
      case "ended" -> {
        all.endLinkAt(which, "2026-12-24T12:00:11");
        all.at("2026-12-24T12:00:12");
      }
      case "locked" ->
          helper.asAdministrator(
              "UPDATE core.access_grant SET locked_at = made_at WHERE id = '%s'".formatted(id));
      case "held" -> practices.proposeAddress(all.two(), which.entry(), "other@middle.example");
      case "suspended" -> practices.suspend(all.one());
      default -> {}
    }
    var answer = asked.post("/reminder", Map.of("day", "8/1/2027"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(answer.asString())
        .isEqualTo(
            asked
                .post(
                    "/answer",
                    Map.of("kind", "NEEDS_HELP", "press", "0197e000-0000-7000-8000-00000000beef"))
                .asString());
    assertThat(all.stored(which)).isEqualTo("- - -");
  }

  // AT_ONCE

  @Test
  void ofTwoWindowsTheLaterPressCounts() throws Exception {
    var which = all.opened();
    var answers =
        helper.whileLocked(HOLD, () -> choose(which, "12/1/2027"), () -> choose(which, "8/1/2027"));
    for (var answer : answers) {
      answer.get().then().statusCode(200);
    }
    assertThat(all.stored(which)).isEqualTo("- - 2027-01-08");
    assertThat(all.historyOf(which)).hasSize(2);
  }

  @Test
  void afterAnAnswerAtTheSameMomentNothingIsChosen() throws Exception {
    var which = all.opened();
    var answers =
        helper.whileLocked(
            HOLD,
            () ->
                which
                    .link()
                    .post(
                        "/answer",
                        Map.of(
                            "kind", "NEEDS_HELP", "press", "0197e000-0000-7000-8000-00000000beef")),
            () -> choose(which, "8/1/2027"));
    answers.getFirst().get().then().statusCode(200);
    assertRefused(answers.getLast().get(), 409, "request-changed");
    assertThat(all.stored(which)).isEqualTo("- - -");
  }

  /** Two on one day never leave: the usual one is removed, and the chosen day is a later one. */
  @Test
  void aChosenDayRemovesTheOneThatWaits() throws Exception {
    var which = all.opened();
    all.at("2026-12-29T11:00");
    all.openAgain(which);
    Callable<Integer> job =
        () -> {
          all.another().runDue();
          return 200;
        };
    for (var done : helper.whileLocked(HOLD, job, () -> choose(which, "30/12/2026").statusCode())) {
      assertThat(done.get()).isEqualTo(200);
    }
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(all.remindedAt("2026-12-29T11:20")).isEmpty();
    assertThat(all.remindedAt("2026-12-30T11:00")).hasSize(1);
    assertThat(all.shown(which, "sent", "nextOn")).isEqualTo("0 2027-01-04");
  }

  /** As with a pause: only the one for the day that counts now leaves. */
  @ParameterizedTest
  @CsvSource({
    "remind_on = '2027-01-12', 0",
    "remind_on = NULL, 0",
    "paused_until = '2027-01-15', 1"
  })
  void oneForAnotherDayNeverLeaves(String change, int left) {
    var which = all.opened();
    chosen(which, "8/1/2027");
    all.at("2027-01-08T11:00");
    reminders.runDue();
    assertThat(all.shown(which, "why")).isEqualTo("LEAVING");
    helper.asAdministrator(
        "UPDATE transfers.request SET %s WHERE id = '%s'".formatted(change, which.request()));
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(left);
  }

  /** Neither before its day, nor is it held back by a pause. */
  @Test
  void itIsOnlyLookedAtFromItsDay() {
    var which = all.opened();
    chosen(which, "8/1/2027");
    assertThat(all.isAnyFoundOn("2027-01-07")).isFalse();
    assertThat(all.isAnyFoundOn("2027-01-08")).isTrue();
    all.pause(which, "15/1/2027");
    assertThat(all.isAnyFoundOn("2027-01-08")).isTrue();
  }

  @Test
  void twoServersMakeOneOfIt() throws Exception {
    var which = all.opened();
    chosen(which, "8/1/2027");
    all.at("2027-01-08T11:00");
    Callable<Void> run =
        () -> {
          all.another().runDue();
          return null;
        };
    for (var done : helper.whileLocked(HOLD, run, run)) {
      done.get();
    }
    assertThat(all.historyOf(which))
        .containsExactly(days(CHOSEN, null, "2027-01-08"), ASKED.formatted("2027-01-08"));
  }

  // ZONES

  /** At 2 am in Sydney it is 11 pm of the day before in Perth. */
  @Test
  void theDayIsTheOneOfTheOldPractice() {
    var which = all.opened("WA");
    all.at("2026-12-29T02:00");
    all.openAgain(which);
    assertThat(seen(which).getString("reminder.first")).isEqualTo("2026-12-29");
    assertThat(seen(which).getString("reminder.last")).isEqualTo("2027-01-27");
    chosen(which, "29/12/2026");
    assertThat(all.remindedAt("2026-12-29T11:00")).isEmpty();
    assertThat(all.remindedAt("2026-12-29T14:00")).hasSize(1);
  }

  /** A hold moves the end of the link, and never the day. */
  @Test
  void aHoldNeverMovesTheDay() {
    var which = all.opened();
    chosen(which, "8/1/2027");
    all.held(which.entry(), "2026-12-28T12:00", "2026-12-31T12:00");
    assertThat(all.shown(which, "nextOn", "askedOn")).isEqualTo("2027-01-08 2027-01-08");
    assertThat(all.daysOfReminders("2026-12-31", "2027-01-08")).containsExactly("2027-01-08");
  }
}
