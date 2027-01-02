package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RemindedRequests.days;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.Status;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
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
 * Staff give a link more time (Story 5.3, FR-20). Without that, it works from 24 December to 22
 * February at noon.
 */
@ServerTest
class ExtendLinkTest {

  private static final String EXTENDED = "LINK_EXTENDED PERSON";
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";
  private static final String FIRST = "2027-03-24";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject EmailWorker emails;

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

  /** And nothing was changed. */
  private void assertRefused(Sent which, Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(all.historyOf(which)).noneMatch(line -> line.startsWith("LINK_EXTENDED"));
  }

  /** What the page says about the time, with a line for what it leaves out. */
  private String time(Sent which) {
    var page = all.page(which);
    return Stream.of("untilDay", "moves", "extendedTo", "last", "onHold", "why")
        .map(name -> page.getString("linkTime." + name))
        .map(value -> value == null ? "-" : value)
        .reduce((before, next) -> before + " " + next)
        .orElseThrow();
  }

  // EXTEND

  /** The same link and the same browser, for everybody who has it. */
  @Test
  void theSameLinkWorksThirtyDaysLonger() {
    var which = all.opened();
    var end = all.endOf(which);
    assertThat(time(which)).isEqualTo("2027-02-22 0 2027-03-24 false false -");
    all.at("2027-02-20T12:00");
    all.openAgain(which);
    clock.stopAt(end.minusSeconds(60));
    assertDone(all.extend(which, 0, FIRST));
    assertThat(time(which)).isEqualTo("2027-03-24 1 2027-04-23 false false -");
    assertThat(all.historyOf(which)).containsExactly(days(EXTENDED, "2027-02-22", FIRST));
    assertThat(
            helper.asAdministrator(
                "SELECT actor_id FROM core.history WHERE type = 'LINK_EXTENDED'"))
        .containsExactly(practices.person(all.one(), "STAFF").id().toString());

    clock.stopAt(end.plus(Duration.ofDays(3)));
    // The browser is still remembered, and the link is the one of the first email.
    which.link().reopen().then().body("state", equalTo("WORKS"));
    all.openAgain(which);
    which.link().post("/request", null).then().statusCode(200);
    clock.stopAt(all.endOf(which).minusMillis(1));
    which.link().reopen().then().body("state", equalTo("WORKS"));
    clock.stopAt(all.endOf(which));
    which.link().reopen().then().body("state", equalTo("EXPIRED"));
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.access_grant WHERE subject_id = '%s'"
                    .formatted(which.request())))
        .containsExactly("1");
  }

  /** LIMIT: four times, and then only closing and sending again helps. */
  @Test
  void afterOneHundredAndEightyDaysNobodyExtendsIt() {
    var which = all.sent();
    var offered = List.of(FIRST, "2027-04-23", "2027-05-23", "2027-06-22");
    for (var i = 0; i < 4; i++) {
      assertThat(time(which)).contains(" %s %s %s ".formatted(i, offered.get(i), i == 3));
      assertDone(all.extend(which, i, offered.get(i)));
    }
    assertThat(all.linkOf(which)).isEqualTo("4 2027-06-22 12:00");
    assertThat(time(which)).isEqualTo("2027-06-22 4 - false false LONGEST");
    all.extend(which, 4, "2027-07-22").then().statusCode(409).body("code", equalTo("link-longest"));
    assertThat(all.historyOf(which)).hasSize(4);
    // Also not behind the back of the server.
    assertThatThrownBy(() ->
            helper.asAdministrator(
                """
                UPDATE core.access_grant SET times_extended = 5,
                  expires_at = expires_at + interval '2 days' WHERE id = '%s'\
                """
                    .formatted(which.link().link())))
        .hasMessageContaining("longer");
  }

  /** REST: what is left is given, and the page says so before. */
  @Test
  void whatIsLeftIsGiven() {
    all.set(Setting.LONGEST_LINK, 75);
    var which = all.sent();
    assertThat(time(which)).isEqualTo("2027-02-22 0 2027-03-09 true false -");
    assertDone(all.extend(which, 0, "2027-03-09"));
    assertThat(time(which)).endsWith("LONGEST");
  }

  /** An hour would be left, which isn't worth a press, so the page says it now. */
  @Test
  void theLastTimeIsSaidAlsoWhenALittleIsLeft() {
    all.set(Setting.LONGEST_LINK, 90);
    var which = all.sent();
    all.endLinkAt(which, "2027-02-22T11:00");
    assertThat(time(which)).isEqualTo("2027-02-22 0 2027-03-24 true false -");
    assertDone(all.extend(which, 0, FIRST));
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-24 11:00");
    assertThat(time(which)).endsWith("LONGEST");
  }

  /** Its day moves on also when nobody can give it more time. */
  @Test
  void aHoldIsSaidOfTheLongestLinkToo() {
    all.set(Setting.LONGEST_LINK, 60);
    var which = all.sent();
    assertThat(time(which)).isEqualTo("2027-02-22 0 - false false LONGEST");
    practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
    assertThat(time(which)).isEqualTo("2027-02-22 0 - false true LONGEST");
  }

  @Test
  void anotherLengthOfTheSetting() {
    all.set(Setting.UPLOAD_LINK_EXTENSION, 14);
    var which = all.sent();
    assertThat(time(which)).contains("2027-03-08");
    // Somebody changes it while the page is open.
    all.set(Setting.UPLOAD_LINK_EXTENSION, 21);
    assertRefused(which, all.extend(which, 0, "2027-03-08"), 409, "request-changed");
    assertDone(all.extend(which, 0, "2027-03-15"));
  }

  /** CLOCKS: the page gives the day at the New Practice, and the time of day stays. */
  @ParameterizedTest
  @CsvSource({
    "Australia/Perth, 2027-02-22T09:00, 2027-04-23T09:00",
    "Australia/Adelaide, 2027-02-22T11:30, 2027-04-23T11:30",
    "Australia/Brisbane, 2027-02-22T11:00, 2027-04-23T11:00"
  })
  void theTimeOfDayStaysAlsoWhenTheClocksChange(ZoneId zone, String first, String last) {
    helper.asAdministrator("UPDATE core.practice SET time_zone = '%s'".formatted(zone));
    var which = all.sent();
    assertThat(all.endOf(which).atZone(zone).toLocalDateTime().toString()).startsWith(first);
    for (var moves = 0; moves < 2; moves++) {
      var to = all.page(which).getString("linkTime.extendedTo");
      assertDone(all.extend(which, moves, to));
    }
    assertThat(all.endOf(which).atZone(zone).toLocalDateTime().toString()).startsWith(last);
  }

  /** It ends half an hour before midnight in Perth, when it is the next day in Dubbo. */
  @Test
  void everyDayIsOneAtTheNewPractice() {
    helper.asAdministrator("UPDATE core.practice SET time_zone = 'Australia/Perth'");
    clock.stopAt(Instant.parse("2027-01-10T15:30:00Z"));
    helper.asAdministrator(
        "UPDATE transfers.signing_pack SET signed_at = '%s' WHERE signed_at IS NOT NULL"
            .formatted(clock.instant().minus(Duration.ofDays(1))));
    var which = all.sent();
    assertThat(time(which)).isEqualTo("2027-03-11 0 2027-04-10 false false -");
    assertDone(all.extend(which, 0, "2027-04-10"));
    assertThat(all.historyOf(which)).containsExactly(days(EXTENDED, "2027-03-11", "2027-04-10"));
    clock.stopAt(all.endOf(which).minus(Duration.ofDays(7)));
    assertThat(all.listed(which, "linkEndsOn")).isEqualTo("2027-04-10");
  }

  /** They had run out only because the link was too short. */
  @Test
  void aLongerLinkBringsBackTheRemindersThatAreLeft() {
    var which = all.sent();
    all.endLinkAt(which, "2027-01-05T12:00");
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-04")).containsExactly("2026-12-29");
    assertThat(all.shown(which, "why")).isEqualTo("RAN_OUT");
    all.at("2027-01-04T12:00");
    assertDone(all.extend(which, 0, "2027-02-04"));
    assertThat(all.shown(which, "why")).isEqualTo("-");
    assertThat(all.daysOfReminders("2027-01-05", "2027-01-20")).isNotEmpty();
  }

  // TWICE

  @Test
  void pressedTwiceItCountsOnce() {
    var which = all.sent();
    assertDone(all.extend(which, 0, FIRST));
    assertDone(all.extend(which, 0, FIRST));
    // A colleague whose page is older, and saw another day.
    all.extend(which, 0, "2027-04-23")
        .then()
        .statusCode(409)
        .body("code", equalTo("request-changed"));
    all.extend(which, 2, "2027-04-23")
        .then()
        .statusCode(409)
        .body("code", equalTo("request-changed"));
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-24 12:00");
    assertThat(all.historyOf(which)).hasSize(1);
  }

  @Test
  void twoAtTheSameMomentExtendItOnce() throws Exception {
    var which = all.sent();
    var one = all.toExtend(which, 0, FIRST);
    var other = all.toExtend(which, 0, FIRST);
    Callable<Integer> first = () -> one.get().statusCode();
    Callable<Integer> second = () -> other.get().statusCode();
    for (var answer : helper.whileAllWait(HOLD, List.of(first, second), () -> {})) {
      assertThat(answer.get()).isEqualTo(204);
    }
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-24 12:00");
    assertThat(all.historyOf(which)).hasSize(1);
  }

  // Refused

  /** At once over by the clock, also before the job has run. */
  @Test
  void nobodyExtendsOneThatIsOver() {
    var which = all.sent();
    clock.stopAt(all.endOf(which));
    assertThat(time(which)).isEqualTo("2027-02-22 0 - false false OVER");
    assertRefused(which, all.extend(which, 0, FIRST), 409, "link-ended");
    all.cleanUp();
    assertRefused(which, all.extend(which, 0, FIRST), 409, "request-ended");
    assertThat(all.linkOf(which)).startsWith("0 ");
  }

  /** The press waits for the lock, and the end passes meanwhile. */
  @Test
  void theEndPassesWhileThePressWaits() throws Exception {
    var which = all.sent();
    var end = all.endOf(which);
    clock.stopAt(end.minusSeconds(1));
    var press = all.toExtend(which, 0, FIRST);
    var answer = helper.whileOneWaits(HOLD, press::get, () -> clock.stopAt(end));
    assertRefused(which, answer, 409, "link-ended");
  }

  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"BEING_CHECKED", "REFUSED"})
  void onlyWhatWaitsForThemIsExtended(Status status) {
    var which = all.opened();
    all.move(which, status);
    assertThat(all.page(which).getString("linkTime")).isNull();
    assertRefused(which, all.extend(which, 0, FIRST), 409, "request-changed");
  }

  @ParameterizedTest
  @EnumSource(names = {"CLOSED_BY_STAFF", "WITHDRAWN"})
  void aClosedOneIsNotExtended(ClosedReason reason) {
    var which = all.sent();
    all.move(which.practice(), which.request(), Status.CLOSED, reason);
    assertRefused(which, all.extend(which, 0, FIRST), 409, "request-ended");
  }

  @Test
  void oneThatIsAboutToBeSentAgainIsNotExtended() {
    var which = all.sent();
    all.isAboutToBeSentAgain(which);
    assertRefused(which, all.extend(which, 0, FIRST), 409, "request-changed");
  }

  /** AT_ONCE: whatever ends the link first, nothing that ended gets longer. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void closedAtTheSameMoment(boolean closedFirst) throws Exception {
    var which = all.sent();
    var press = all.toExtend(which, 0, FIRST);
    Callable<Object> extend = () -> press.get().statusCode();
    Callable<Object> close =
        () -> {
          all.move(which.practice(), which.request(), Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
          return null;
        };
    var lock = "SELECT 1 FROM transfers.request FOR UPDATE";
    var answers =
        helper.whileLocked(lock, closedFirst ? close : extend, closedFirst ? extend : close);
    for (var one : answers) {
      one.get();
    }
    assertThat(all.statusOf(which)).isEqualTo("CLOSED CLOSED_BY_STAFF");
    var extended = all.historyOf(which).size();
    assertThat(all.linkOf(which)).startsWith(extended + " ");
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.access_grant WHERE purpose = 'UPLOAD' AND ended_at IS"
                    + " NULL"))
        .containsExactly("0");
  }

  /** While it is on hold its day moves on, so what an older page offered doesn't count. */
  @Test
  void onHoldItCanBeExtendedFromThePageOfToday() {
    var which = all.sent();
    practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
    assertThat(time(which)).isEqualTo("2027-02-22 0 2027-03-24 false true -");
    clock.forward(Duration.ofDays(2));
    assertRefused(which, all.extend(which, 0, FIRST), 409, "request-changed");
    assertDone(all.extend(which, 0, "2027-03-26"));
    practices.takeBackAddress(which.entry());
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-26 12:00");
  }

  @Test
  void onlyStaffOfThePracticeExtendIt() {
    var which = all.sent();
    var other = practices.person(all.two(), "PRACTICE_ADMIN");
    var body = Map.of("pressedBy", other.email(), "moves", 0, "until", FIRST);
    var theirs =
        "/api/staff/practices/%s/requests/%s/extend".formatted(all.two().id(), which.request());
    for (var path : List.of(RemindedRequests.path(which, "extend"), theirs)) {
      assertRefused(which, postIn(practices.sessionOf(other), path, body), 404, "not-found");
    }
    // The browser belongs to somebody else since the page was opened.
    var staff = practices.person(all.one(), "STAFF");
    assertRefused(
        which,
        postIn(practices.sessionOf(staff), RemindedRequests.path(which, "extend"), body),
        404,
        "not-found");
    for (var bad : List.of(Map.of("pressedBy", staff.email()), Map.of("moves", 0))) {
      assertRefused(
          which,
          postIn(practices.sessionOf(staff), RemindedRequests.path(which, "extend"), bad),
          400,
          "bad-request");
    }
    assertThat(all.linkOf(which)).startsWith("0 ");
  }

  /** A day that the Old Practice chose and that was missed brings no reminder later. */
  @Test
  void aMissedDayIsNotMadeUpFor() {
    var which = all.opened();
    RemindedRequests.chosen(which, "2027-01-12");
    all.endLinkAt(which, "2027-01-13T12:00");
    all.at("2027-01-13T10:00");
    var to = all.page(which).getString("linkTime.extendedTo");
    assertDone(all.extend(which, 0, to));
    emails.sendDue();
    assertThat(all.shown(which, "askedOn")).isEqualTo("-");
    // Only the usual one is still to come.
    all.remindedAt("2027-01-13T11:00");
    assertThat(all.ask("SELECT count(asked_on) FROM transfers.request_reminder")).isEqualTo("0");
  }
}
