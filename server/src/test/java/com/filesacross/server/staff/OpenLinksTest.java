package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RemindedRequests.days;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.Status;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Another length for links, and what it does to those that were sent already (Story 5.3, AD-11).
 * Without it, they work from 24 December to 22 February at noon.
 */
@ServerTest
class OpenLinksTest {

  private static final String ALL = "/api/staff/settings";
  private static final String CHANGED = "REQUEST_DEADLINE_CHANGED PERSON";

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

  private String own() {
    return "/api/staff/practices/%s/settings".formatted(all.one().id());
  }

  private static HashMap<String, Object> form(int value, int seen, String source, String by) {
    var form = new HashMap<String, Object>();
    form.put("setting", Setting.UPLOAD_LINK.name());
    form.put("value", value);
    form.put("seenValue", seen);
    form.put("seenSource", source);
    form.put("openWork", true);
    form.put("pressedBy", by);
    return form;
  }

  /** The practice chooses this length, also for what is open. */
  private Response change(int value) {
    return change(value, 60, "STARTING_VALUE", true);
  }

  private Response change(int value, int seen, String source, boolean isForOpen) {
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    var form = form(value, seen, source, admin.email());
    form.put("openWork", isForOpen);
    var answer = postIn(practices.sessionOf(admin), own(), form);
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(200);
    return answer;
  }

  private List<String> history(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' AND type = 'REQUEST_DEADLINE_CHANGED' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(which.request()));
  }

  private int warningsAt(String local) {
    all.at(local);
    SentEmails.clear();
    all.cleanUp();
    emails.sendDue();
    return (int)
        SentEmails.all().stream()
            .filter(email -> email.subject().equals("A request ends soon"))
            .count();
  }

  /** Nobody chose it, so they keep their day. */
  @Test
  void linksKeepTheirDay() {
    var which = all.sent();
    change(90, 60, "STARTING_VALUE", false);
    change(14, 90, "PRACTICE", false);
    all.cleanUp();
    assertThat(all.linkOf(which)).isEqualTo("0 2027-02-22 12:00");
    // The next one has the new length.
    assertThat(all.linkOf(all.sent())).isEqualTo("0 2027-01-07 12:00");
  }

  @Test
  void theSameLinkWorksLonger() {
    var which = all.opened();
    change(90).then().body("everywhere", equalTo(true));
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-24 12:00");
    assertThat(history(which)).containsExactly(days(CHANGED, "2027-02-22", "2027-03-24"));
    which.link().reopen().then().body("state", equalTo("WORKS"));
    // Once. A page from before gets what it offered, and nothing on top of it.
    change(90, 90, "PRACTICE", true);
    assertThat(history(which)).hasSize(1);
    all.extend(which, 0, "2027-03-24").then().statusCode(204);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-24 12:00");
    all.extend(which, 0, "2027-04-23").then().statusCode(409);
    all.extend(which, 1, "2027-04-23").then().statusCode(204);
  }

  /** No link works longer than any may, also not because of this. */
  @Test
  void itStaysBelowTheLongestLife() {
    var which = all.sent();
    all.set(Setting.LONGEST_LINK, 70);
    change(90);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-04 12:00");
  }

  /** SHORTER: it would be over already, and has the time of its warning and a day all the same. */
  @Test
  void aShorterLengthEndsNoneWithoutAWarning() {
    var which = all.sent();
    all.at("2027-01-10T12:00");
    change(14);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-01-18 12:00");
    assertThat(history(which)).containsExactly(days(CHANGED, "2027-02-22", "2027-01-18"));
    assertThat(warningsAt("2027-01-11T11:59")).isZero();
    assertThat(warningsAt("2027-01-11T12:30")).isEqualTo(1);
    all.at("2027-01-18T11:59");
    which.link().reopen().then().body("state", equalTo("WORKS"));
    warningsAt("2027-01-18T12:30");
    assertThat(all.statusOf(which)).isEqualTo("CLOSED EXPIRED");
  }

  /** The same with the longest time of a warning, which comes halfway then. */
  @Test
  void aShorterLengthLeavesTheTimeOfTheWarning() {
    all.set(Setting.UPLOAD_LINK_WARNING, 30);
    var which = all.sent();
    all.at("2027-01-10T12:00");
    change(14);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-02-10 12:00");
    assertThat(warningsAt("2027-01-17T11:59")).isZero();
    assertThat(warningsAt("2027-01-17T12:30")).isEqualTo(1);
  }

  /** They had run out only because the link was too short, as when somebody extends it. */
  @Test
  void aLongerLengthBringsBackTheRemindersThatAreLeft() {
    var which = all.sent();
    all.endLinkAt(which, "2027-01-05T12:00");
    assertThat(all.daysOfReminders("2026-12-28", "2027-01-04")).containsExactly("2026-12-29");
    assertThat(all.shown(which, "why")).isEqualTo("RAN_OUT");
    all.at("2027-01-04T12:00");
    change(90);
    assertThat(all.linkOf(which)).startsWith("1 2027-03-24");
    assertThat(all.shown(which, "why")).isEqualTo("-");
    assertThat(all.daysOfReminders("2027-01-05", "2027-01-20")).isNotEmpty();
  }

  /** A day that the Old Practice chose and that was missed brings no reminder later. */
  @Test
  void aLongerLengthDoesNotMakeUpForAMissedDay() {
    var which = all.opened();
    RemindedRequests.chosen(which, "2027-01-12");
    all.endLinkAt(which, "2027-01-13T12:00");
    all.at("2027-01-13T10:00");
    change(90);
    emails.sendDue();
    assertThat(all.linkOf(which)).startsWith("1 2027-03-24");
    assertThat(all.shown(which, "askedOn")).isEqualTo("-");
    // Only the usual one is still to come.
    all.remindedAt("2027-01-13T11:00");
    assertThat(all.ask("SELECT count(asked_on) FROM transfers.request_reminder")).isEqualTo("0");
  }

  /** One that is long enough ends by the new length itself. */
  @Test
  void aShorterLengthCountsFromTheDayItWasSent() {
    var which = all.sent();
    change(30);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-01-23 12:00");
    // What ends soon anyway gets no more time by a shorter length.
    all.at("2027-01-20T12:00");
    change(20, 30, "PRACTICE", true);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-01-23 12:00");
  }

  /** A person gave it that time, so only more counts. */
  @Test
  void whatAPersonExtendedStays() {
    var which = all.sent();
    all.extend(which, 0, "2027-03-24").then().statusCode(204);
    change(30);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-24 12:00");
    assertThat(history(which)).isEmpty();
    change(120, 30, "PRACTICE", true);
    assertThat(all.linkOf(which)).isEqualTo("2 2027-04-23 12:00");
  }

  /** Once it is sent again, that is another link, which nobody extended. */
  @Test
  void anExtensionOfTheLinkBeforeDoesNotCount() {
    var first = all.sent();
    all.extend(first, 0, "2027-03-24").then().statusCode(204);
    clock.forward(Duration.ofHours(1));
    var next = remember("new.desk@middle.example");
    practices.replaceAddress(all.two(), first.entry(), next);
    var which =
        all.sendAgain(
            new Sent(first.practice(), first.entry(), first.request(), next, first.link()));
    change(30);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-01-23 13:00");
  }

  @Test
  void aPauseKeepsTheTimeAfterIt() {
    var which = all.sent();
    all.pause(which, "2027-01-29");
    change(14);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-02-12 23:59");
  }

  /** So the reminder that the Old Practice asked for still comes, on Wednesday 20 January. */
  @Test
  void aChosenDayKeepsTheTimeAfterIt() {
    var which = all.opened();
    RemindedRequests.chosen(which, "2027-01-20");
    change(14);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-01-22 12:00");
    assertThat(all.remindedAt("2027-01-20T11:00")).hasSize(1);
  }

  /** The warning names the new day, and the one that waits goes. */
  @Test
  void itIsWarnedAboutAgain() {
    var which = all.sent();
    assertThat(warningsAt("2027-02-15T12:30")).isEqualTo(1);
    change(90);
    assertThat(warningsAt("2027-03-17T11:59")).isZero();
    all.at("2027-03-17T12:30");
    all.cleanUp();
    change(120, 90, "PRACTICE", true);
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> email.text().contains("24 March"));
    assertThat(all.linkOf(which)).isEqualTo("2 2027-04-23 12:00");
  }

  /** Longer, and then back to the same day: the practice had heard that it ends later. */
  @Test
  void theSameDayIsWarnedAboutAgainAfterAnotherOne() {
    all.set(Setting.UPLOAD_LINK_WARNING, 30);
    var which = all.sent();
    assertThat(warningsAt("2027-01-24T12:30")).isEqualTo(1);
    change(90);
    all.set(Setting.UPLOAD_LINK_WARNING, 1);
    change(60, 90, "PRACTICE", true);
    assertThat(all.linkOf(which)).isEqualTo("2 2027-02-22 12:00");
    all.set(Setting.UPLOAD_LINK_WARNING, 30);
    assertThat(warningsAt("2027-01-24T13:30")).isEqualTo(1);
    assertThat(warningsAt("2027-01-25T13:30")).isZero();
  }

  /** What is over stays over, and what doesn't wait for anybody keeps its link. */
  @ParameterizedTest
  @EnumSource(names = {"SENT", "BEING_CHECKED", "REFUSED"})
  void othersAreNotTouched(Status status) {
    var which = all.opened();
    if (status == Status.SENT) {
      clock.stopAt(all.endOf(which));
    } else {
      all.move(which, status);
    }
    change(120);
    all.cleanUp();
    assertThat(all.linkOf(which)).startsWith("0 ");
    assertThat(history(which)).isEmpty();
  }

  @Test
  void whatIsAboutToBeSentAgainIsLeftAlone() {
    var which = all.sent();
    all.isAboutToBeSentAgain(which);
    change(90);
    assertThat(all.linkOf(which)).startsWith("0 ");
  }

  /** An hour of a hold that goes on passes while the change waits, and the link gets it too. */
  @Test
  void aHoldThatGoesOnLosesNoTime() throws Exception {
    var which = all.sent();
    all.at("2027-01-05T12:00");
    practices.proposeAddress(all.two(), which.entry(), remember("other@middle.example"));
    all.at("2027-01-07T12:00");
    helper.whileOneWaits(
        "SELECT 1 FROM transfers.signing_pack FOR UPDATE",
        () -> change(90),
        () -> all.at("2027-01-07T13:00"));
    practices.takeBackAddress(which.entry());
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-26 13:00");
  }

  /** What a hold added before is counted once. */
  @Test
  void aHoldIsCountedOnce() {
    var which = all.sent();
    all.held(which.entry(), "2027-01-05T12:00", "2027-01-08T12:00");
    change(90);
    assertThat(all.linkOf(which)).isEqualTo("1 2027-03-27 12:00");
  }

  /** The Super Admin reaches the practices that chose nothing. */
  @Test
  void theSuperAdminReachesThoseWithoutAnOwnLength() {
    var which = all.sent();
    var entry = all.entry("NSW");
    practices.confirmAddress(all.two(), entry, "desk@other.example");
    var other = all.send(all.two(), entry);
    change(60, 60, "STARTING_VALUE", false);
    var form = form(90, 60, "STARTING_VALUE", SignInHelper.EMAIL);
    var superAdmin = helper.signedIn(helper.account());
    postIn(superAdmin, ALL + "/open-work", Map.of("setting", "UPLOAD_LINK"))
        .then()
        .statusCode(200)
        .body("count", equalTo(1));
    postIn(superAdmin, ALL, form).then().statusCode(200);
    assertThat(all.linkOf(which)).startsWith("0 ");
    assertThat(all.linkOf(other)).startsWith("1 2027-03-24 ");
    assertThat(helper.asAdministrator("SELECT type FROM core.job WHERE type = 'UPLOAD_LINK'"))
        .isNotEmpty();
  }

  /** In parts of 50. The press does the first one, and the clean-up the others, each link once. */
  @Test
  void manyLinksAreMovedInParts() {
    var which = all.sent();
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        CREATE TEMPORARY TABLE invented AS
          SELECT gen_random_uuid() AS id, n FROM generate_series(1, 130) n;
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
          needs_approval)
        SELECT id, 'Many Clinic ' || n, 'Dubbo', 'NSW', '02555' || (30000 + n),
          'https://listing.example/' || id, false FROM invented;
        INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,
          status_since, created_at, sent_to, sent_mark)
        SELECT i.id, r.practice_id, r.pack_id, i.id,
          'QQQ-' || substr(a, n / 625 + 1, 1) || substr(a, n / 25 %% 25 + 1, 1)
            || substr(a, n %% 25 + 1, 1),
          r.status, r.status_since, r.created_at, r.sent_to, gen_random_uuid()
        FROM invented i, transfers.request r, (VALUES ('23456789CDFGHJKMNPQRTVWXY')) letters (a)
        WHERE r.id = '%1$s';
        INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, made_by,
          made_at, expires_at, key_version, basis)
        SELECT gen_random_uuid(), g.practice_id, g.purpose, i.id, sha256(i.id::text::bytea),
          g.made_by, g.made_at, g.expires_at, g.key_version, g.basis
        FROM invented i, core.access_grant g WHERE g.subject_id = '%1$s';
        DROP TABLE invented\
        """
            .formatted(which.request()));
    change(90).then().body("everywhere", equalTo(false));
    assertThat(moved()).isEqualTo("50");
    all.cleanUp();
    assertThat(moved()).isEqualTo("131");
    assertThat(
            helper.asAdministrator(
                """
                SELECT count(*) || ' ' || count(DISTINCT subject_id) FROM core.history
                WHERE type = 'REQUEST_DEADLINE_CHANGED'\
                """))
        .containsExactly("131 131");
    assertThat(
            helper.asAdministrator(
                """
                SELECT details ->> 'OPEN_WORK' FROM core.history
                WHERE type = 'SETTING_APPLIED' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
                """))
        .containsExactly("50", "50", "31");
    all.cleanUp();
    assertThat(moved()).isEqualTo("131");
  }

  private String moved() {
    return all.ask("SELECT count(*) FROM core.access_grant WHERE times_extended = 1");
  }
}
