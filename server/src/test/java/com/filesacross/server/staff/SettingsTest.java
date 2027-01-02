package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.settings.Running;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.Setting.ChangedBy;
import com.filesacross.core.settings.SettingGroup;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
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

/** Settings that people change on the screen (Story 6.1, FR-30). */
@ServerTest
class SettingsTest {

  private static final String ALL = "/api/staff/settings";
  private static final String HOLD =
      "SELECT pg_advisory_xact_lock(hashtext('filesacross settings'))";
  private static final String FIRST = "STARTING_VALUE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject CleanUp cleanUp;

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
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String own() {
    return "/api/staff/practices/%s/settings".formatted(both.one().id());
  }

  /**
   * @param value or null for the standard one
   */
  private static Map<String, Object> form(
      Setting setting, Object value, int seen, String seenSource, String by) {
    var form = new HashMap<String, Object>();
    form.put("setting", setting.name());
    if (value == null) {
      form.put("standard", true);
      form.put("seenStandard", setting.startingValue());
    } else {
      form.put("value", value);
    }
    form.put("seenValue", seen);
    form.put("seenSource", seenSource);
    form.put("pressedBy", by);
    return form;
  }

  private Response change(Setting setting, Object value, int seen, String seenSource) {
    return postIn(superAdmin, ALL, form(setting, value, seen, seenSource, SignInHelper.EMAIL));
  }

  /** From the starting value. */
  private Response change(Setting setting, Object value) {
    return change(setting, value, setting.startingValue(), FIRST);
  }

  private Response changeOwn(Setting setting, Object value, int seen, String seenSource) {
    return postIn(admin, own(), form(setting, value, seen, seenSource, person.email()));
  }

  private Response changeOwn(Setting setting, Object value) {
    return changeOwn(setting, value, setting.startingValue(), FIRST);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private List<String> stored() {
    return helper.asAdministrator(
        """
        SELECT key || ' ' || value FROM core.setting
        UNION ALL SELECT 'own ' || key || ' ' || value FROM core.practice_setting ORDER BY 1\
        """);
  }

  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT type || ' ' || (actor_id IS NOT NULL) || ' ' || (subject_id IS NOT NULL) || ' '
          || details::text
        FROM core.history WHERE type LIKE 'SETTING%' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private Map<String, Object> shown(String session, String path, Setting setting) {
    var answer = getIn(session, path);
    answer.then().statusCode(200);
    return answer.jsonPath().getMap("settings.find { it.setting == '%s' }".formatted(setting));
  }

  /** ALL: every registered one is there, as the registry says it. */
  @Test
  void theSuperAdminSeesEverySetting() {
    var answer = getIn(superAdmin, ALL);
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getList("settings.setting", String.class))
        .containsExactlyElementsOf(Arrays.stream(Setting.values()).map(Enum::name).toList());
    for (var setting : Setting.values()) {
      var one = shown(superAdmin, ALL, setting);
      assertThat(one)
          .containsEntry("group", SettingGroup.of(setting).name())
          .containsEntry("unit", setting.type().name())
          .containsEntry("running", Running.of(setting).name())
          .containsEntry("value", setting.startingValue())
          .containsEntry("source", FIRST)
          .containsEntry("standard", setting.startingValue())
          .containsEntry("lowest", setting.lowest())
          .containsEntry("highest", setting.highest())
          .containsEntry("ofPractices", setting.changedBy() == ChangedBy.PRACTICE_ADMIN);
      assertThat(one).containsEntry("openWork", Running.canCountForOpenWork(setting));
    }
  }

  /** ADMIN. */
  @Test
  void aPracticeSeesOnlyWhatItMayChoose() {
    change(Setting.UPLOAD_LINK, 90).then().statusCode(200);
    var answer = getIn(admin, own());
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getList("settings.setting", String.class))
        .containsExactlyInAnyOrder(
            "SIGNING_CODE",
            "REQUEST_TO_SIGN",
            "TIME_TO_UNDO",
            "UPLOAD_LINK",
            "NO_USB_STICKS",
            "REMINDER_INTERVAL",
            "REMINDERS",
            "LATEST_CHOSEN_REMINDER",
            "LINK_AFTER_PAUSE",
            "EMAILED_FORM",
            "UPLOAD_LINK_EXTENSION",
            "UPLOAD_LINK_WARNING",
            "UNCONFIRMED_RECORD",
            "UNCONFIRMED_WARNING",
            "UNCONFIRMED_LAST_WARNING",
            "INCOMPLETE_LINK",
            "NOT_OPENED_CALL",
            "LATEST_CALL_AGAIN");
    assertThat(shown(admin, own(), Setting.UPLOAD_LINK))
        .containsEntry("value", 90)
        .containsEntry("source", "PLATFORM")
        .containsEntry("standard", 90)
        .containsEntry("standardSource", "PLATFORM");
  }

  /** The answer is the one for a setting that doesn't exist, without a hint of its value. */
  @ParameterizedTest
  @EnumSource(Setting.class)
  void aPracticeCannotReachTheOthers(Setting setting) {
    if (setting.changedBy() == ChangedBy.PRACTICE_ADMIN) {
      return;
    }
    var form = form(setting, setting.lowest(), setting.startingValue(), FIRST, person.email());
    var missing = new HashMap<>(form);
    missing.put("setting", "INVENTED");
    var answer = postIn(admin, own(), form);
    assertRefused(answer, 400, "bad-request");
    assertThat(answer.asString()).isEqualTo(postIn(admin, own(), missing).asString());
    var history = postIn(admin, own() + "/history", Map.of("setting", setting));
    assertThat(history.statusCode()).isEqualTo(400);
    assertThat(history.asString())
        .isEqualTo(postIn(admin, own() + "/history", Map.of("setting", "INVENTED")).asString());
    assertThat(stored()).isEmpty();
  }

  /** WRONG and PROTECTED: each at both ends, and one beyond. None can be switched off (Q-18). */
  @ParameterizedTest
  @EnumSource(Setting.class)
  void onlyValuesInTheRangeAreSaved(Setting setting) {
    // So that no other setting contradicts.
    helper.asAdministrator(
        """
        INSERT INTO core.setting VALUES ('signing.tablet-idle', 15), ('signing.longest', 240),
          ('reset-link.per-practice-per-day', 200), ('signing.phone-idle', 10),
          ('request.warning', 1), ('reset-link.per-person-per-day', 2),
          ('shared-entry-change.length', 14), ('upload.files', 50), ('upload.files-per-day', 500)\
        """);
    if (setting == Setting.PAGE_CODES_PER_NETWORK) {
      helper.asAdministrator(
          "INSERT INTO core.setting VALUES ('page.codes-per-wide-network-per-hour', 200)");
    }
    var without = setting == Setting.PAGE_CODE ? Setting.PHONE_IDLE : setting;
    helper.asAdministrator("DELETE FROM core.setting WHERE key = '%s'".formatted(without.key()));
    var before = stored();
    for (var value : new int[] {setting.lowest() - 1, setting.highest() + 1, -1, 1_000_000}) {
      change(setting, value)
          .then()
          .statusCode(422)
          .body("code", equalTo("setting-out-of-range"))
          .body("lowest", equalTo(setting.lowest()))
          .body("highest", equalTo(setting.highest()));
      if (setting.changedBy() == ChangedBy.PRACTICE_ADMIN) {
        assertRefused(changeOwn(setting, value), 422, "setting-out-of-range");
      }
    }
    assertThat(stored()).isEqualTo(before);
    assertThat(entries()).isEmpty();

    var seen = setting.startingValue();
    var source = FIRST;
    for (var value : new int[] {setting.lowest(), setting.highest()}) {
      if (value == 0) {
        // The Super Admin stays signed in, also without remembered computers. And an Old Practice
        // needs a code each time then. The question about its files leaves at once. Without
        // reminders
        // nothing is protected less.
        assertThat(setting.name())
            .matches(name ->
                name.startsWith("REMEMBERED_COMPUTER")
                    || List.of("REMEMBERED_BROWSER", "QUESTION_EMAIL", "REMINDERS").contains(name));
      }
      change(setting, value, seen, source)
          .then()
          .statusCode(200)
          .body("now.value", equalTo(value))
          .body("now.source", equalTo("PLATFORM"))
          .body("everywhere", equalTo(true));
      seen = value;
      source = "PLATFORM";
    }
    change(setting, null, seen, source)
        .then()
        .statusCode(200)
        .body("now.value", equalTo(setting.startingValue()))
        .body("now.source", equalTo(FIRST));
    assertThat(stored()).isEqualTo(before);
  }

  @ParameterizedTest
  @ValueSource(strings = {"\"5\"", "5.5", "true", "\"\"", "[5]", "{}", "99999999999", "\"off\""})
  void aValueOfTheWrongTypeIsRefused(String value) {
    var body =
        """
        {"setting": "WRONG_SIGN_IN_TRIES", "value": %s, "seenValue": 5,
          "seenSource": "STARTING_VALUE", "pressedBy": "%s"}\
        """
            .formatted(value, SignInHelper.EMAIL);
    assertRefused(postIn(superAdmin, ALL, body), 400, "bad-request");
    assertThat(stored()).isEmpty();
  }

  @Test
  void aBodyThatSaysTooLittleOrTooMuchIsRefused() {
    var both = form(Setting.SESSION_LENGTH, 2, 8, FIRST, SignInHelper.EMAIL);
    both.put("standard", true);
    assertRefused(postIn(superAdmin, ALL, both), 400, "bad-request");
    for (var field : List.of("setting", "value", "seenValue", "seenSource", "pressedBy")) {
      var less = form(Setting.SESSION_LENGTH, 2, 8, FIRST, SignInHelper.EMAIL);
      less.remove(field);
      assertRefused(postIn(superAdmin, ALL, less), 400, "bad-request");
    }
    var standard = form(Setting.SESSION_LENGTH, null, 8, FIRST, SignInHelper.EMAIL);
    standard.remove("seenStandard");
    assertRefused(postIn(superAdmin, ALL, standard), 400, "bad-request");
    // Only two settings give open Requests their deadline.
    for (var setting : List.of(Setting.SESSION_LENGTH, Setting.UNSIGNED_REQUEST_KEPT)) {
      var form = form(setting, 9, setting.startingValue(), FIRST, SignInHelper.EMAIL);
      form.put("openWork", true);
      assertRefused(postIn(superAdmin, ALL, form), 400, "bad-request");
    }
    assertThat(stored()).isEmpty();
  }

  /** An old tab belongs to whoever pressed. */
  @Test
  void whoeverElseIsSignedInNowDoesNotChangeIt() {
    assertRefused(
        postIn(superAdmin, ALL, form(Setting.SESSION_LENGTH, 2, 8, FIRST, person.email())),
        404,
        "not-found");
    assertRefused(
        postIn(admin, own(), form(Setting.SIGNING_CODE, 5, 10, FIRST, SignInHelper.EMAIL)),
        404,
        "not-found");
    assertThat(stored()).isEmpty();
  }

  /** WRONG: contradicts another one (G-34). */
  @Test
  void whatContradictsAnotherSettingIsRefusedWithTheNumbers() {
    change(Setting.SIGNING_WARNING, 3)
        .then()
        .statusCode(422)
        .body("code", equalTo("setting-contradicts"))
        .body("other", equalTo("TABLET_IDLE"))
        .body("otherValue", equalTo(5))
        .body("lowest", equalTo(1))
        .body("highest", equalTo(2));
    change(Setting.SIGNING_LONGEST, 29)
        .then()
        .statusCode(422)
        .body("other", equalTo("PHONE_IDLE"))
        .body("lowest", equalTo(30))
        .body("highest", equalTo(240));
    assertThat(stored()).isEmpty();
    assertThat(entries()).isEmpty();
    change(Setting.TABLET_IDLE, 6).then().statusCode(200);
    change(Setting.SIGNING_WARNING, 3).then().statusCode(200);
    // The standard value can contradict too.
    change(Setting.TABLET_IDLE, null, 6, "PLATFORM")
        .then()
        .statusCode(422)
        .body("lowest", equalTo(6));
  }

  /** The practice's own value, then the one of the platform, then the standard one. */
  @Test
  void eachValueSaysWhereItComesFrom() {
    changeOwn(Setting.SIGNING_CODE, 5)
        .then()
        .statusCode(200)
        .body("now.value", equalTo(5))
        .body("now.source", equalTo("PRACTICE"))
        .body("now.standard", equalTo(10));
    assertThat(codeLength()).isEqualTo(5);
    change(Setting.SIGNING_CODE, 7).then().statusCode(200);
    assertThat(shown(admin, own(), Setting.SIGNING_CODE))
        .containsEntry("value", 5)
        .containsEntry("standard", 7);
    var back = form(Setting.SIGNING_CODE, null, 5, "PRACTICE", person.email());
    // The page still showed the standard value of before.
    assertRefused(postIn(admin, own(), back), 409, "setting-changed");
    assertThat(stored()).hasSize(2);
    back.put("seenStandard", 7);
    postIn(admin, own(), back)
        .then()
        .statusCode(200)
        .body("now.value", equalTo(7))
        .body("now.source", equalTo("PLATFORM"));
    // Without a restart.
    assertThat(codeLength()).isEqualTo(7);
    assertThat(stored()).containsExactly("signing-code.length 7");
    var other = practices.sessionOf(both.other(), "PRACTICE_ADMIN", null);
    assertThat(
            shown(
                other,
                "/api/staff/practices/%s/settings".formatted(both.other().id()),
                Setting.SIGNING_CODE))
        .containsEntry("value", 7);
  }

  /** Of a new code on the screen, in minutes. */
  private long codeLength() {
    practices.nothingIsSigned();
    practices.checkCompletely(both.one(), "0255501199");
    postIn(
            admin,
            "/api/staff/practices/%s/signing-packs/%s/form/code"
                .formatted(both.one().id(), both.one().signingPack()),
            Map.of("device", "TABLET", "typedBy", person.email()))
        .then()
        .statusCode(200);
    helper.asAdministrator("DELETE FROM core.practice_check");
    helper.asAdministrator("DELETE FROM core.practice_identity");
    helper.asAdministrator("DELETE FROM core.reply_inbox WHERE state = 'CONFIRMED'");
    return Long.parseLong(
        helper
            .asAdministrator(
                """
                SELECT (extract(epoch FROM expires_at - made_at) / 60)::int FROM core.access_grant
                WHERE ended_at IS NULL AND subject_id = '%s'\
                """
                    .formatted(both.one().signingPack()))
            .getFirst());
  }

  /** BACK, and what the History keeps. */
  @Test
  void everyChangeIsKeptAndAnEarlierValueComesBack() {
    change(Setting.SESSION_LENGTH, 4).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    change(Setting.SESSION_LENGTH, 6, 4, "PLATFORM").then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    change(Setting.SESSION_LENGTH, 4, 6, "PLATFORM").then().statusCode(200);
    postIn(superAdmin, ALL + "/history", Map.of("setting", "SESSION_LENGTH"))
        .then()
        .statusCode(200)
        .body("changes", hasSize(3))
        .body("changes[0].oldValue", equalTo(6))
        .body("changes[0].newValue", equalTo(4))
        .body("changes[2].oldValue", equalTo(8))
        .body("changes[2].oldSource", equalTo(FIRST))
        .body("changes[2].newSource", equalTo("PLATFORM"))
        .body("changes[2].at", equalTo(SignInHelper.START.plusSeconds(30).toString()))
        .body("changes[2].openWork", equalTo(false))
        // The Super Admin has no name.
        .body("changes.by", everyItem(equalTo(SignInHelper.EMAIL)))
        .body("more", equalTo(false));
    assertThat(entries().getFirst())
        .isEqualTo(
            "SETTING_CHANGED true false {\"VALUE\": {\"NEW\": 4, \"OLD\": 8}, \"SOURCE\":"
                + " {\"NEW\": \"PLATFORM\", \"OLD\": \"STARTING_VALUE\"}, \"SETTING\":"
                + " \"SESSION_LENGTH\"}");

    changeOwn(Setting.TIME_TO_UNDO, 20).then().statusCode(200);
    postIn(admin, own() + "/history", Map.of("setting", "TIME_TO_UNDO"))
        .then()
        .statusCode(200)
        .body("changes", hasSize(1))
        .body("changes[0].by", equalTo("Invented Person " + person.id()));
    // Neither sees what the other changed.
    postIn(superAdmin, ALL + "/history", Map.of("setting", "TIME_TO_UNDO"))
        .then()
        .statusCode(200)
        .body("changes", hasSize(0));
  }

  /** The answer of the first was lost. */
  @Test
  void aRepeatIsNoSecondChange() {
    change(Setting.SESSION_LENGTH, 4).then().statusCode(200);
    change(Setting.SESSION_LENGTH, 4).then().statusCode(200).body("now.value", equalTo(4));
    change(Setting.PASSWORD_CHANGES_PER_DAY, null).then().statusCode(200);
    assertThat(entries()).hasSize(1);
  }

  /** TWO, one after the other. */
  @Test
  void whoSawAnOlderValueIsTold() {
    change(Setting.SESSION_LENGTH, 4).then().statusCode(200);
    assertRefused(change(Setting.SESSION_LENGTH, 6), 409, "setting-changed");
    // The same number, but nobody had chosen it then.
    change(Setting.INVITATION, 7).then().statusCode(200);
    assertRefused(change(Setting.INVITATION, 5), 409, "setting-changed");
    assertThat(stored()).containsExactly("invitation.length 7", "session.length 4");
  }

  @Test
  void ofTwoAtOnceTheSecondIsTold() throws Exception {
    var answers =
        helper.whileLocked(
            HOLD, () -> change(Setting.SESSION_LENGTH, 4), () -> change(Setting.SESSION_LENGTH, 6));
    assertThat(answers.get(0).get().statusCode()).isEqualTo(200);
    assertRefused(answers.get(1).get(), 409, "setting-changed");
    assertThat(stored()).containsExactly("session.length 4");

    var second = practices.sessionOf(person);
    var own =
        helper.whileLocked(
            "SELECT id FROM core.practice FOR UPDATE",
            () -> changeOwn(Setting.TIME_TO_UNDO, 20),
            () -> postIn(second, own(), form(Setting.TIME_TO_UNDO, 30, 10, FIRST, person.email())));
    assertThat(own.get(0).get().statusCode()).isEqualTo(200);
    assertRefused(own.get(1).get(), 409, "setting-changed");
  }

  /** Two that fit alone, and not together. */
  @Test
  void twoAtOnceCannotContradictEachOther() throws Exception {
    var answers =
        helper.whileLocked(
            HOLD, () -> change(Setting.SIGNING_WARNING, 2), () -> change(Setting.TABLET_IDLE, 3));
    assertThat(answers.get(0).get().statusCode()).isEqualTo(200);
    assertRefused(answers.get(1).get(), 422, "setting-contradicts");
  }

  @Test
  void aSuperAdminWhoIsResetWhileWaitingChangesNothing() throws Exception {
    var answer =
        helper.whileOneWaits(
            HOLD,
            () -> change(Setting.SESSION_LENGTH, 4),
            () -> helper.asAdministrator("DELETE FROM core.session"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(stored()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  @Test
  void aPracticeCannotFillTheHistory() {
    var seen = 10;
    var source = FIRST;
    for (var count = 0; count < 100; count++) {
      var next = count % 2 == 0 ? 11 : 12;
      changeOwn(Setting.TIME_TO_UNDO, next, seen, source).then().statusCode(200);
      seen = next;
      source = "PRACTICE";
    }
    changeOwn(Setting.SIGNING_CODE, 5)
        .then()
        .statusCode(429)
        .body("code", equalTo("setting-limit"))
        .body("nextAt", equalTo(clock.instant().plus(Duration.ofDays(1)).toString()));
    postIn(admin, own() + "/history", Map.of("setting", "TIME_TO_UNDO"))
        .then()
        .statusCode(200)
        .body("changes", hasSize(50))
        .body("more", equalTo(true));
    // What changes nothing still works, and so does the other practice.
    changeOwn(Setting.TIME_TO_UNDO, seen, seen, source).then().statusCode(200);
    clock.forward(Duration.ofDays(1));
    admin = practices.sessionOf(person);
    changeOwn(Setting.SIGNING_CODE, 5).then().statusCode(200);
  }

  /** A value that somebody put into the database by hand. */
  @Test
  void aStoredValueOutsideTheRangeIsNeitherUsedNorShown() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('session.length', 500)");
    assertThat(shown(superAdmin, ALL, Setting.SESSION_LENGTH))
        .containsEntry("value", 8)
        .containsEntry("source", FIRST);
    // The standard value counts already, and choosing it removes the other one.
    change(Setting.SESSION_LENGTH, null).then().statusCode(200).body("now.value", equalTo(8));
    assertThat(stored()).isEmpty();
    helper.asAdministrator("INSERT INTO core.setting VALUES ('session.length', 500)");
    change(Setting.SESSION_LENGTH, 4).then().statusCode(200);
    assertThat(stored()).containsExactly("session.length 4");

    helper.asAdministrator(
        "INSERT INTO core.practice_setting (practice_id, key, value) VALUES ('%s', '%s', 9999)"
            .formatted(both.one().id(), Setting.TIME_TO_UNDO.key()));
    changeOwn(Setting.TIME_TO_UNDO, null).then().statusCode(200).body("now.source", equalTo(FIRST));
    assertThat(stored()).containsExactly("session.length 4");
  }

  // Shorter times (G-16)

  /**
   * One row of each kind that began a moment ago with a long time, and what is left of it.
   *
   * @param end of the row, from now
   */
  private String leftOf(String table, String end, String where) {
    return helper
        .asAdministrator(
            "SELECT coalesce(string_agg(DISTINCT extract(epoch FROM %s - '%s')::int::text, ','), '-')"
                    .formatted(end, clock.instant())
                + " FROM %s WHERE %s".formatted(table, where))
        .getFirst();
  }

  /** SHORTER. All of it began 10 minutes ago. In seconds from now. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "SESSION_LENGTH | 1 | core.session | expires_at | true | 3000",
        "REMEMBERED_COMPUTER | 1 | core.remembered_computer | ends_at | practice_id IS NOT NULL | 85800",
        "REMEMBERED_COMPUTER | 0 | core.remembered_computer | ends_at | practice_id IS NOT NULL | -",
        "REMEMBERED_COMPUTER_OF_SUPER_ADMIN | 1 | core.remembered_computer | ends_at | practice_id IS NULL | 85800",
        "REMEMBERED_COMPUTER_OF_SUPER_ADMIN | 0 | core.remembered_computer | ends_at | practice_id IS NULL | -",
        "PASSKEY_CHALLENGE | 2 | core.passkey_challenge | expires_at | true | 120",
        "SET_UP_LINK | 15 | core.set_up_link | expires_at | practice_id IS NULL | 300",
        "RESET_LINK | 1 | core.set_up_link | expires_at | person_id IS NOT NULL AND practice_id IS NOT NULL | 3000",
        "INVITATION | 1 | core.set_up_link | expires_at | invitation_id IS NOT NULL | 85800",
        "INVITATION | 1 | core.invitation | expires_at | true | 85800",
        "RESET_CALL | 15 | core.reset_call | expires_at | true | 300",
        "EMAILED_CODE | 15 | core.access_code | expires_at | true | 300",
        "SIGNING_CODE | 15 | core.access_grant | expires_at | purpose NOT IN ('UPLOAD', 'SIGN_BY_EMAIL') AND opened_at IS NULL | 300",
        "TABLET_IDLE | 2 | core.visitor_session | ends_at | true | 120",
        "SIGNING_LONGEST | 30 | core.visitor_session | ends_at | true | 1200",
        "LINK_IDLE | 15 | core.link_visit | ends_at | true | 900",
        "SIGNING_LONGEST | 30 | core.page_visit | ends_at | true | 1200",
        "PHONE_IDLE | 10 | core.page_visit | ends_at | true | 600",
        "PAGE_CODE | 15 | core.page_code | ends_at | true | 300",
        "HELP_IDLE | 5 | core.practice_help | ends_at | true | 300",
        "REMEMBERED_BROWSER | 1 | core.remembered_browser | ends_at | true | 85800",
        "REMEMBERED_BROWSER | 0 | core.remembered_browser | ends_at | true | -"
      })
  void aShorterTimeCountsAtOnceForWhatRuns(
      Setting setting, int value, String table, String end, String where, String left) {
    everythingRuns();
    var before = rows(table, where);
    assertThat(before).isNotEmpty();
    // An invitation and its link end together, and a visit lasts no longer than a form.
    var changed =
        switch (setting) {
          case INVITATION ->
              Map.of("core.set_up_link", "invitation_id IS NOT NULL", "core.invitation", "true");
          case SIGNING_LONGEST -> Map.of("core.visitor_session", "true", "core.page_visit", "true");
          default -> Map.of(table, where);
        };
    var others = everythingExcept(changed);

    change(setting, value).then().statusCode(200).body("everywhere", equalTo(true));
    assertThat(leftOf(table, end, where)).isEqualTo(left);
    assertThat(everythingExcept(changed)).isEqualTo(others);

    // Longer again: nothing gets longer, and nothing comes back.
    superAdminAgain();
    var shorter = rows(table, where);
    change(setting, setting.highest(), value, "PLATFORM").then().statusCode(200);
    assertThat(rows(table, where)).isEqualTo(shorter);
  }

  private UUID newest = UUID.randomUUID();

  /** The change of the length of a session can have ended the one that made it. */
  private void superAdminAgain() {
    newest = UUID.randomUUID();
    superAdmin = "invented-session-" + newest;
    helper.asAdministrator(
        """
        INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at)
        SELECT '%s', sha256('%s'), id, '%s', '%s' FROM core.person WHERE role = 'SUPER_ADMIN'\
        """
            .formatted(
                newest, superAdmin, clock.instant(), clock.instant().plus(Duration.ofMinutes(1))));
  }

  private List<String> rows(String table, String where) {
    return helper.asAdministrator(
        "SELECT t::text FROM %s t WHERE %s AND t::text NOT LIKE '%%%s%%' ORDER BY 1"
            .formatted(table, where, newest));
  }

  /**
   * @param changed which rows of which tables
   */
  private List<String> everythingExcept(Map<String, String> changed) {
    return List.of(
            "core.session",
            "core.remembered_computer",
            "core.passkey_challenge",
            "core.set_up_link",
            "core.invitation",
            "core.reset_call",
            "core.access_code",
            "core.access_grant",
            "core.visitor_session",
            "core.link_visit",
            "core.page_visit",
            "core.page_code",
            "core.practice_help",
            "core.remembered_browser")
        .stream()
        .flatMap(one ->
            rows(one, "(%s) IS NOT TRUE".formatted(changed.getOrDefault(one, "false"))).stream())
        .toList();
  }

  /** Something of each kind with the longest time that its setting allows, 10 minutes old. */
  private void everythingRuns() {
    var now = clock.instant();
    var forms = practices.openForm(both.one());
    assertThat(forms).isNotNull();
    for (var statement :
        List.of(
            "UPDATE core.session SET started_at = NOW - AGO, expires_at = NOW - AGO + interval '12 h'",
            """
            INSERT INTO core.remembered_computer (id, person_id, token_hash, made_at, ends_at)
            SELECT gen_random_uuid(), id, sha256('invented'), NOW - AGO, NOW
            FROM core.person WHERE role = 'SUPER_ADMIN' ON CONFLICT DO NOTHING\
            """
                .replace("NOW - AGO, NOW\n", "NOW - AGO, NOW + interval '1 day'\n"),
            """
            UPDATE core.remembered_computer SET made_at = NOW - AGO,
              ends_at = NOW - AGO + interval '720 h'\
            """,
            """
            INSERT INTO core.passkey_challenge (holder_hash, purpose, challenge, address_hash,
              expires_at)
            VALUES (sha256('a'), 'SIGN_IN', sha256('b'), sha256('c'), NOW + interval '9 min')\
            """,
            "DELETE FROM core.set_up_link WHERE practice_id IS NULL",
            """
            INSERT INTO core.set_up_link (id, person_id, token_hash, made_at, expires_at)
            SELECT gen_random_uuid(), id, sha256('d'), NOW, NOW + interval '1 min'
            FROM core.person WHERE role = 'SUPER_ADMIN'\
            """,
            """
            INSERT INTO core.set_up_link (id, invitation_id, practice_id, token_hash, made_at,
              expires_at)
            SELECT gen_random_uuid(), id, practice_id, sha256(id::text::bytea), NOW,
              NOW + interval '1 min' FROM core.invitation\
            """,
            """
            UPDATE core.set_up_link SET made_at = NOW - AGO, expires_at = NOW - AGO + CASE
              WHEN invitation_id IS NOT NULL THEN interval '720 h'
              WHEN practice_id IS NULL THEN interval '1 h' ELSE interval '72 h' END\
            """,
            "UPDATE core.invitation SET sent_at = NOW - AGO, expires_at = NOW - AGO + interval '720 h'",
            """
            UPDATE core.reset_call SET called_at = NOW - AGO, used_at = NULL,
              expires_at = NOW - AGO + interval '240 min'\
            """,
            """
            UPDATE core.access_code SET made_at = NOW - AGO, ended_at = NULL,
              expires_at = NOW - AGO + interval '30 min'\
            """,
            """
            INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at,
              expires_at, practice_id)
            SELECT gen_random_uuid(), purpose, gen_random_uuid(),
              sha256((practice_id || purpose)::bytea), id, NOW - AGO, NOW - AGO + interval '30 min',
              practice_id
            FROM core.person, unnest(ARRAY['SIGN_ON_TABLET', 'SIGN_ON_PHONE']) purpose
            WHERE role = 'PRACTICE_ADMIN'\
            """,
            // Nobody has opened it, and it keeps the 14 days that its email promised.
            """
            INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at,
              expires_at, practice_id)
            SELECT gen_random_uuid(), 'SIGN_BY_EMAIL', gen_random_uuid(),
              sha256((id || 'email')::bytea), id, NOW - AGO, NOW - AGO + interval '14 days',
              practice_id
            FROM core.person WHERE role = 'PRACTICE_ADMIN'\
            """,
            """
            INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at,
              expires_at, key_version, practice_id, basis)
            SELECT gen_random_uuid(), 'UPLOAD', gen_random_uuid(), sha256((id || 'upload')::bytea),
              id, NOW - AGO, NOW + interval '60 days', 1, practice_id, gen_random_uuid()
            FROM core.person WHERE role = 'PRACTICE_ADMIN'\
            """,
            "UPDATE core.link_visit SET started_at = NOW - AGO, ends_at = NOW + interval '110 min'",
            "UPDATE core.page_visit SET started_at = NOW - AGO, ends_at = NOW + interval '50 min'",
            """
            UPDATE core.page_code SET made_at = NOW - AGO, ends_at = NOW - AGO + interval '30 min'\
            """,
            """
            INSERT INTO core.practice_help (id, session_id, helped_practice_id, started_at, ends_at)
            SELECT gen_random_uuid(), s.id, p.id, NOW - AGO, NOW + interval '50 min'
            FROM core.session s, core.practice p WHERE s.practice_id IS NULL\
            """,
            """
            UPDATE core.remembered_browser SET made_at = NOW - AGO,
              ends_at = NOW - AGO + interval '720 h'\
            """,
            """
            UPDATE core.visitor_session SET started_at = NOW - AGO, ends_at = NOW + interval '45 min'
            WHERE grant_id IN (SELECT id FROM core.access_grant WHERE ended_at IS NULL)\
            """)) {
      withoutTriggers(
          statement
              .replace("NOW", "'%s'::timestamptz".formatted(now))
              .replace("AGO", "interval '10 min'"));
    }
    helper.asAdministrator(
        "DELETE FROM core.visitor_session WHERE grant_id NOT IN"
            + " (SELECT id FROM core.access_grant WHERE ended_at IS NULL)");
  }

  /** The application could never do this. */
  private void withoutTriggers(String statement) {
    helper.asAdministrator(
        "SET session_replication_role = replica; %s; SET session_replication_role = DEFAULT"
            .formatted(statement));
  }

  private void cleanUpNow() {
    helper.asAdministrator(
        "UPDATE core.job SET due_at = '%s' WHERE type = 'CLEAN_UP'".formatted(clock.instant()));
    cleanUp.runDue();
  }

  /** The phone has its own time, which is that of an emailed form too. The tablet stays. */
  @ParameterizedTest
  @ValueSource(strings = {"SIGN_ON_PHONE", "SIGN_BY_EMAIL"})
  void theTimeOnThePhoneDoesNotTouchTheTablet(String purpose) {
    everythingRuns();
    var tablet = rows("core.visitor_session", "true");
    change(Setting.PHONE_IDLE, 10).then().statusCode(200);
    assertThat(rows("core.visitor_session", "true")).isEqualTo(tablet);
    withoutTriggers(
        "UPDATE core.access_grant SET purpose = '%s' WHERE purpose = 'SIGN_ON_TABLET'"
            .formatted(purpose));
    change(Setting.PHONE_IDLE, 11, 10, "PLATFORM").then().statusCode(200);
    assertThat(leftOf("core.visitor_session", "ends_at", "true")).isEqualTo("660");
  }

  /** A form that was open for too long ends now, and not before what was done in it. */
  @Test
  void aFormThatIsOpenForTooLongEndsNow() {
    everythingRuns();
    helper.asAdministrator(
        "UPDATE core.visitor_session SET started_at = '%s'"
            .formatted(clock.instant().minus(Duration.ofMinutes(50))));
    change(Setting.SIGNING_LONGEST, 30).then().statusCode(200);
    assertThat(leftOf("core.visitor_session", "ends_at", "true")).isEqualTo("0");
  }

  /** The Super Admin who shortens it can be signed out by it. */
  @Test
  void whoeverSignedInTooLongAgoIsSignedOut() {
    clock.forward(Duration.ofHours(2));
    change(Setting.SESSION_LENGTH, 1).then().statusCode(200);
    getIn(superAdmin, ALL).then().statusCode(401);
    getIn(admin, own()).then().statusCode(401);
  }

  /** The page to sign in offers it only when it can do something for somebody. */
  @Test
  void rememberingIsOfferedUnlessItIsPossibleForNobody() {
    assertThat(isRememberingPossible()).isTrue();
    change(Setting.REMEMBERED_COMPUTER, 0).then().statusCode(200);
    assertThat(isRememberingPossible()).isTrue();
    change(Setting.REMEMBERED_COMPUTER_OF_SUPER_ADMIN, 0).then().statusCode(200);
    assertThat(isRememberingPossible()).isFalse();
  }

  private boolean isRememberingPossible() {
    return getIn(superAdmin, "/api/staff/remembered-computers").jsonPath().getBoolean("possible");
  }

  /** A crash after the value was saved, and before anything else. */
  @Test
  void theCleanUpFinishesWhatACrashLeft() {
    everythingRuns();
    cleanUp.runDue();
    helper.asAdministrator(
        """
        INSERT INTO core.setting VALUES ('session.length', 1), ('invitation.length', 1),
          ('remembered-computer.length', 0), ('remembered-computer.length-super-admin', 1)\
        """);
    clock.forward(Duration.ofMinutes(10));
    cleanUp.runDue();
    // The platform at once, and the practices with their next clean-up.
    assertThat(leftOf("core.session", "expires_at", "practice_id IS NULL")).isEqualTo("2400");
    assertThat(leftOf("core.remembered_computer", "ends_at", "practice_id IS NULL"))
        .isEqualTo("85200");
    clock.forward(Duration.ofMinutes(20));
    cleanUpNow();
    assertThat(leftOf("core.session", "expires_at", "true")).isEqualTo("1200");
    assertThat(leftOf("core.invitation", "expires_at", "true")).isEqualTo("84000");
    assertThat(rows("core.remembered_computer", "practice_id IS NOT NULL")).isEmpty();
  }

  /** The first try saved it, and stopped before anything else. */
  @Test
  void aRepeatFinishesWhatACrashLeft() {
    everythingRuns();
    helper.asAdministrator("INSERT INTO core.setting VALUES ('session.length', 1)");
    change(Setting.SESSION_LENGTH, 1).then().statusCode(200).body("everywhere", equalTo(true));
    assertThat(leftOf("core.session", "expires_at", "true")).isEqualTo("3000");
    assertThat(entries()).isEmpty();
  }

  /** It is saved, so nobody may read that nothing was. */
  @Test
  void whatFailsAfterwardsDoesNotSayThatNothingWasSaved() {
    everythingRuns();
    helper.asAdministrator("REVOKE EXECUTE ON FUNCTION core.list_practices FROM filesacross_app");
    try {
      change(Setting.SESSION_LENGTH, 1)
          .then()
          .statusCode(200)
          .body("now.value", equalTo(1))
          .body("now.source", equalTo("PLATFORM"))
          .body("everywhere", equalTo(false));
    } finally {
      helper.asAdministrator("GRANT EXECUTE ON FUNCTION core.list_practices TO filesacross_app");
    }
    assertThat(stored()).containsExactly("session.length 1");
    superAdminAgain();
    cleanUpNow();
    assertThat(leftOf("core.session", "expires_at", "practice_id IS NOT NULL")).isEqualTo("3000");
  }

  /** One practice is held by somebody, so the others don't wait for it, and the page says so. */
  @Test
  void whatCannotBeShortenedNowIsSaidAndDoneLater() throws Exception {
    everythingRuns();
    helper.whileHeld(
        "SELECT id FROM core.invitation WHERE practice_id = '%s' FOR UPDATE"
            .formatted(both.one().id()),
        () ->
            change(Setting.INVITATION, 1)
                .then()
                .statusCode(200)
                .body("now.value", equalTo(1))
                .body("everywhere", equalTo(false)));
    assertThat(leftOf("core.invitation", "expires_at", "true")).isEqualTo("2591400,85800");
    cleanUpNow();
    assertThat(leftOf("core.invitation", "expires_at", "true")).isEqualTo("85800");
  }

  /** A visitor uses the page at this moment, and gets the next end with the new value anyway. */
  @Test
  void noPracticeWaitsForAVisitorOfItsPage() throws Exception {
    everythingRuns();
    for (var setting : List.of(Setting.PHONE_IDLE, Setting.SIGNING_LONGEST)) {
      helper.whileHeld(
          "SELECT id FROM core.page_visit WHERE practice_id = '%s' FOR UPDATE"
              .formatted(both.one().id()),
          () ->
              change(setting, setting == Setting.PHONE_IDLE ? 20 : 25)
                  .then()
                  .statusCode(200)
                  .body("everywhere", equalTo(true)));
      assertThat(leftOf("core.page_visit", "ends_at", "true"))
          .isEqualTo(setting == Setting.PHONE_IDLE ? "1200,3000" : "3000,900");
    }
    cleanUpNow();
    assertThat(leftOf("core.page_visit", "ends_at", "true")).isEqualTo("900");
  }

  /** The one of a practice shortens only what is its own. */
  @Test
  void aPracticeShortensOnlyItsOwnCodes() {
    everythingRuns();
    changeOwn(Setting.SIGNING_CODE, 15).then().statusCode(200);
    var left = "purpose = 'SIGN_ON_TABLET' AND opened_at IS NULL AND practice_id = '%s'";
    assertThat(leftOf("core.access_grant", "expires_at", left.formatted(both.one().id())))
        .isEqualTo("300");
    assertThat(leftOf("core.access_grant", "expires_at", left.formatted(both.other().id())))
        .isEqualTo("1200");
    // And then the one of the platform leaves it alone.
    helper.asAdministrator("DELETE FROM core.practice_setting");
    changeOwn(Setting.SIGNING_CODE, 20).then().statusCode(200);
    change(Setting.SIGNING_CODE, 12).then().statusCode(200);
    assertThat(leftOf("core.access_grant", "expires_at", left.formatted(both.one().id())))
        .isEqualTo("300");
    assertThat(leftOf("core.access_grant", "expires_at", left.formatted(both.other().id())))
        .isEqualTo("120");
  }

  /** It protects, so nobody opens it by making it shorter. */
  @Test
  void aRunningLockStays() {
    for (var tries = 0; tries < 5; tries++) {
      helper.signIn(SignInHelper.EMAIL, SignInHelper.WRONG_PASSWORD, "000000");
    }
    var before = helper.asAdministrator("SELECT locked_until FROM core.sign_in_try");
    change(Setting.SIGN_IN_LOCK, 5).then().statusCode(200);
    cleanUpNow();
    assertThat(helper.asAdministrator("SELECT locked_until FROM core.sign_in_try"))
        .isEqualTo(before);
  }
}
