package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.details.TimeZones;
import com.filesacross.server.testing.OwnFolder;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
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
import org.junit.jupiter.params.provider.ValueSource;

/** What a practice says about itself. The Reply Inbox is in ReplyInboxTest. */
@ServerTest
class PracticeDetailsTest {

  private static final String NAME = remember("Invented Renamed Practice");
  private static final String PHONE = remember("0255501234");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;

  private Both both;
  private String admin;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator("TRUNCATE core.reply_inbox, core.access_code, core.email");
    admin = practices.sessionOf(both.one(), "PRACTICE_ADMIN", null);
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private static String path(UUID practice) {
    return "/api/staff/practices/%s/details".formatted(practice);
  }

  /** As the page shows them now. */
  private JsonPath details() {
    var answer = getIn(admin, path(both.one().id()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** A form with everything, as on a page that showed this version. */
  private Map<String, Object> form(int version) {
    var form = new HashMap<String, Object>();
    form.put("version", version);
    form.put("name", NAME);
    form.put("phone", "(02) 5550 1234");
    form.put("software", "Invented Software");
    form.put("colour", "#5B3CC4");
    form.put("state", "NSW");
    form.put("timeZone", "Australia/Sydney");
    return form;
  }

  private Map<String, Object> formWith(String what, Object value) {
    var form = form(1);
    form.put(what, value);
    return form;
  }

  private Response save(Map<String, Object> form) {
    return postIn(admin, path(both.one().id()), form);
  }

  private void assertRefused(Map<String, Object> form, int status, String code) {
    save(form).then().statusCode(status).body("code", equalTo(code));
    assertNothingChanged();
  }

  private void assertNothingChanged() {
    var now = details();
    assertThat(now.getInt("version")).isEqualTo(1);
    assertThat(now.getString("name")).isEqualTo(both.one().name());
    assertThat(now.getString("phone")).isNull();
    assertThat(helper.history()).isEmpty();
  }

  /** UNFINISHED: what is there is kept, and the checklist names the rest. */
  @Test
  void unfinishedWorkIsKept() {
    var first = details();
    assertThat(first.getString("name")).isEqualTo(both.one().name());
    assertThat(first.getString("abn")).isEqualTo(TwoPractices.ABN);
    assertThat(first.getList("missing", String.class))
        .containsExactly("PHONE", "REPLY_INBOX", "SOFTWARE", "STATE", "TIME_ZONE", "COLOUR");

    save(Map.of("version", 1, "name", both.one().name(), "phone", PHONE, "software", " "))
        .then()
        .statusCode(200)
        .body("version", equalTo(2))
        .body("phone", equalTo(PHONE))
        .body("software", nullValue());

    var later = details();
    assertThat(later.getString("phone")).isEqualTo(PHONE);
    assertThat(later.getList("missing", String.class))
        .containsExactly("REPLY_INBOX", "SOFTWARE", "STATE", "TIME_ZONE", "COLOUR");

    save(form(2)).then().statusCode(200).body("missing", contains("REPLY_INBOX"));
  }

  @Test
  void everythingIsStoredInOneWay() {
    save(form(1))
        .then()
        .statusCode(200)
        .body("name", equalTo(NAME))
        .body("phone", equalTo(PHONE))
        .body("software", equalTo("Invented Software"))
        .body("colour", equalTo("#5b3cc4"))
        .body("state", equalTo("NSW"))
        .body("timeZone", equalTo("Australia/Sydney"));
    getIn(admin, "/api/staff/session").then().body("timeZone", equalTo("Australia/Sydney"));
    // The recovery codes have a date on them, before the sign-in is complete.
    var colleague = practices.sessionOf(both.one(), "STAFF", "SAVE_CODES");
    getIn(colleague, "/api/staff/session")
        .then()
        .body("timeZone", equalTo("Australia/Sydney"))
        .body("practice", nullValue());
    var other = practices.sessionOf(both.other(), "STAFF", null);
    // It has chosen none, but its people see times by the zone in which the server counts days.
    getIn(other, "/api/staff/session").then().body("timeZone", equalTo("Australia/Sydney"));
    var otherAdmin = practices.sessionOf(both.other(), "PRACTICE_ADMIN", null);
    getIn(otherAdmin, "/api/staff/practices/%s/details".formatted(both.other().id()))
        .then()
        .statusCode(200)
        .body("timeZone", nullValue());
    getIn(helper.signedIn(helper.account()), "/api/staff/session")
        .then()
        .body("timeZone", nullValue());
  }

  /** Copied text often has characters that nobody can see, and wide digits. */
  @Test
  void pastedTextIsCleaned() {
    var form = form(1);
    form.put("name", "\u200b " + NAME + "\u00a0");
    form.put("phone", "\u202a\uff0b61\u00a02\u20115550\u20091234\u202c");
    form.put("software", "\u2060Invented\u00a0 Software\ufeff");
    form.put("colour", " \uff03\uff15b3cc4\u200b");
    save(form)
        .then()
        .statusCode(200)
        .body("name", equalTo(NAME))
        .body("phone", equalTo(PHONE))
        .body("software", equalTo("Invented Software"))
        .body("colour", equalTo("#5b3cc4"));

    // Only such characters is the same as nothing.
    var empty = form(2);
    empty.put("phone", "\u200b\u00a0");
    empty.put("software", "\u200b");
    empty.put("colour", "\ufeff");
    save(empty)
        .then()
        .statusCode(200)
        .body("missing", contains("PHONE", "REPLY_INBOX", "SOFTWARE", "COLOUR"));
  }

  /** STATE_ZONE. */
  @ParameterizedTest
  @CsvSource({
    "NSW, Australia/Sydney",
    "VIC, Australia/Melbourne",
    "QLD, Australia/Brisbane",
    "SA, Australia/Adelaide",
    "WA, Australia/Perth",
    "TAS, Australia/Hobart",
    "ACT, Australia/Sydney",
    "NT, Australia/Darwin"
  })
  void aStateBringsItsUsualTimeZone(String state, String zone) {
    var form = formWith("state", state);
    form.remove("timeZone");
    save(form).then().statusCode(200).body("timeZone", equalTo(zone));
  }

  @Test
  void anotherTimeZoneThanTheUsualOneStays() {
    var form = formWith("timeZone", "Australia/Broken_Hill");
    save(form).then().statusCode(200).body("timeZone", equalTo("Australia/Broken_Hill"));
  }

  /** The lists of the database and of the API document are copies, so they are compared. */
  @Test
  void everyListOfTimeZonesAndStatesIsTheSame() throws IOException {
    var states = Arrays.stream(AustralianState.values()).map(Enum::name).toList();
    assertThat(allowedInDatabase("time_zone")).containsExactlyInAnyOrderElementsOf(TimeZones.ALL);
    assertThat(allowedInDatabase("state")).containsExactlyInAnyOrderElementsOf(states);

    var schemas =
        JsonPath.from(Files.readString(OwnFolder.openApi("staff")))
            .setRootPath("components.schemas");
    for (var name : List.of("PracticeDetails", "DetailsRequest")) {
      assertThat(schemas.getList(name + ".properties.timeZone.enum", String.class))
          .containsExactlyElementsOf(TimeZones.ALL);
    }
  }

  private List<String> allowedInDatabase(String column) {
    return helper.asAdministrator(
        """
        SELECT (regexp_matches(pg_get_constraintdef(oid), $$'([^']+)'::text$$, 'g'))[1]
        FROM pg_constraint WHERE conname = 'practice_%s_check'\
        """
            .formatted(column));
  }

  @Test
  void everyTimeZoneCanBeStored() {
    var version = 1;
    for (var zone : TimeZones.ALL) {
      var form = form(version++);
      form.put("timeZone", zone);
      save(form).then().statusCode(200).body("timeZone", equalTo(zone));
    }
  }

  @ParameterizedTest
  @CsvSource({
    "phone, 02 5550 123, PHONE_WRONG",
    "phone, 5550 1234, PHONE_WRONG",
    "phone, reception, PHONE_WRONG",
    "colour, #12345, COLOUR_WRONG",
    "colour, purple, COLOUR_WRONG",
    "colour, 'red;background:url(x)', COLOUR_WRONG",
    "name, ' ', NAME_MISSING"
  })
  void whatIsWrongIsNotSaved(String field, String value, String detail) {
    assertWrong(formWith(field, value), detail);
  }

  private void assertWrong(Map<String, Object> form, String... details) {
    save(form)
        .then()
        .statusCode(422)
        .body("code", equalTo("details-wrong"))
        .body("wrong", contains(details));
    assertNothingChanged();
  }

  /** So that nobody corrects one field only to hear about the next. */
  @Test
  void everythingWrongIsNamedTogether() {
    var form = form(1);
    form.put("name", "");
    form.put("phone", "5550");
    form.put("software", "a".repeat(201));
    form.put("colour", "blue");
    assertWrong(form, "NAME_MISSING", "PHONE_WRONG", "SOFTWARE_TOO_LONG", "COLOUR_WRONG");
  }

  @Test
  void whatIsTooLongIsNotSaved() {
    assertWrong(formWith("name", "a".repeat(201)), "NAME_TOO_LONG");
    assertWrong(formWith("software", "a".repeat(201)), "SOFTWARE_TOO_LONG");
    assertWrong(formWith("phone", "1".repeat(5000)), "PHONE_WRONG");
  }

  @Test
  void whatNoPageSendsIsABadRequest() {
    assertRefused(formWith("timeZone", "Europe/Paris"), 400, "bad-request");
    assertRefused(formWith("version", null), 400, "bad-request");
    save(formWith("state", "XYZ")).then().statusCode(400);
    assertNothingChanged();
  }

  /** The History has who, when, and each old and new value. */
  @Test
  void eachChangeIsInTheHistory() {
    save(form(1)).then().statusCode(200);
    var person = practices.person(both.one(), "PRACTICE_ADMIN").id();
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_kind, actor_id, subject_id, practice_id,
                  happened_at = '%s') FROM core.history\
                """
                    .formatted(clock.instant())))
        .containsExactly(
            "PRACTICE_DETAILS_CHANGED PERSON %s %s %s t"
                .formatted(person, both.one().id(), both.one().id()));
    assertThat(change("NAME")).isEqualTo(both.one().name() + " -> " + NAME);
    assertThat(change("PHONE")).isEqualTo("- -> " + PHONE);
    assertThat(change("SOFTWARE")).isEqualTo("- -> Invented Software");
    assertThat(change("COLOUR")).isEqualTo("- -> #5b3cc4");
    assertThat(change("STATE")).isEqualTo("- -> NSW");
    assertThat(change("TIME_ZONE")).isEqualTo("- -> Australia/Sydney");

    // Only what changed, also with signs that JSON needs to escape.
    clock.forward(java.time.Duration.ofMinutes(1));
    var form = form(2);
    form.put("software", "Quote \" and \\ slash");
    save(form).then().statusCode(200);
    assertThat(change("SOFTWARE")).isEqualTo("Invented Software -> Quote \" and \\ slash");
    assertThat(change("NAME")).isEqualTo("- -> -");
  }

  /** In the newest entry. */
  private String change(String what) {
    return helper
        .asAdministrator(
            """
            SELECT coalesce(details #>> '{%1$s,OLD}', '-') || ' -> '
              || coalesce(details #>> '{%1$s,NEW}', '-')
            FROM core.history ORDER BY happened_at DESC LIMIT 1\
            """
                .formatted(what))
        .getFirst();
  }

  /** The answer was lost, so the same page sends the same again. */
  @Test
  void theSameAgainChangesNothingMore() {
    save(form(1)).then().statusCode(200).body("version", equalTo(2));
    save(form(1)).then().statusCode(200).body("version", equalTo(2));
    assertThat(helper.history()).hasSize(1);
  }

  /** TWO_EDITORS. */
  @Test
  void whoSavesSecondIsToldAndOverwritesNothing() {
    save(form(1)).then().statusCode(200);
    save(formWith("software", "Another Software"))
        .then()
        .statusCode(409)
        .body("code", equalTo("details-changed"));
    assertThat(details().getString("software")).isEqualTo("Invented Software");
    assertThat(helper.history()).hasSize(1);
  }

  /** TWO_EDITORS, at the same moment. */
  @Test
  void ofTwoAtTheSameMomentOneIsTold() throws Exception {
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> save(form(1)).statusCode(),
            () -> save(formWith("software", "Another Software")).statusCode());
    assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactly(200, 409);
    assertThat(details().getString("software")).isEqualTo("Invented Software");
    assertThat(helper.history()).hasSize(1);
  }

  @Test
  void theSamePressTwiceAtTheSameMomentIsOneChange() throws Exception {
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> save(form(1)).statusCode(),
            () -> save(form(1)).statusCode());
    assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactly(200, 200);
    assertThat(details().getInt("version")).isEqualTo(2);
    assertThat(helper.history()).hasSize(1);
  }

  /** The gate refuses Staff, and another practice doesn't exist. */
  @Test
  void onlyTheOwnPracticeAdminSeesAndChangesThem() {
    var staff = practices.sessionOf(both.one(), "STAFF", null);
    getIn(staff, path(both.one().id())).then().statusCode(403).body("code", equalTo("not-allowed"));
    postIn(staff, path(both.one().id()), form(1))
        .then()
        .statusCode(403)
        .body("code", equalTo("not-allowed"));

    var other = practices.sessionOf(both.other(), "PRACTICE_ADMIN", null);
    getIn(other, path(both.one().id())).then().statusCode(404);
    postIn(other, path(both.one().id()), form(1)).then().statusCode(404);
    assertNothingChanged();
  }

  /** Not even its own details: everybody of the practice sees one page (Story 6.2). */
  @Test
  void aSuspendedPracticeSeesNothingAndChangesNothing() {
    practices.suspend(both.one());
    getIn(admin, path(both.one().id()))
        .then()
        .statusCode(403)
        .body("code", equalTo("practice-suspended"));
    save(form(1)).then().statusCode(403).body("code", equalTo("practice-suspended"));
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    assertNothingChanged();
  }

  @ParameterizedTest
  @ValueSource(strings = {"PRACTICE_ADMIN", "STAFF"})
  void untilATimeZoneIsChosenTheSessionNamesTheUsualOne(String role) {
    getIn(practices.sessionOf(both.one(), role, null), "/api/staff/session")
        .then()
        .statusCode(200)
        .body("timeZone", equalTo("Australia/Sydney"));
  }
}
