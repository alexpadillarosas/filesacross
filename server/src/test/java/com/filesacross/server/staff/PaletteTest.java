package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.signin.Palette;
import com.filesacross.server.testing.OwnFolder;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignInHelper.Account;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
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
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The colours of the screens, of a person and of a practice (Story 8.1). */
@ServerTest
class PaletteTest {

  /** While another transaction holds the person, a choice waits. */
  private static final String LOCK = "SELECT 1 FROM core.person FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;

  private Account account;
  private String session;

  @BeforeEach
  void signedIn() {
    helper.startEmpty();
    account = helper.accountWithCodes();
    session = helper.signedIn(account.app());
    clock.forward(Duration.ofSeconds(30));
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** On a page that knows who is signed in. */
  private Response choose(String by, Object palette, Object version) {
    return chooseAs(helper.session(by).jsonPath().getString("email"), by, palette, version);
  }

  private static Response chooseAs(Object email, String by, Object palette, Object version) {
    var body = new HashMap<String, Object>();
    body.put("email", email);
    body.put("palette", palette);
    body.put("version", version);
    return postIn(by, "/api/staff/palette", body);
  }

  /** As the settings page saves it, with everything else as it was. */
  private Response chooseForPractice(Practice practice, String by, String palette) {
    return postIn(by, detailsOf(practice), formOf(practice, palette));
  }

  private static String detailsOf(Practice practice) {
    return "/api/staff/practices/%s/details".formatted(practice.id());
  }

  private Map<String, Object> formOf(Practice practice, String palette) {
    var now =
        getIn(practices.sessionOf(practice, "PRACTICE_ADMIN", null), detailsOf(practice))
            .jsonPath();
    var form = new HashMap<String, Object>();
    form.put("version", now.getInt("version"));
    form.put("name", now.getString("name"));
    if (palette == null) {
      form.put("noPalette", true);
    } else {
      form.put("palette", palette);
    }
    return form;
  }

  private static void assertStored(Response answer, String own, String shown, int version) {
    answer
        .then()
        .statusCode(200)
        .body("ownPalette", equalTo(own))
        .body("palette", equalTo(shown))
        .body("version", equalTo(version));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** What a page of this session is told: what counts, the own one, the start, and the version. */
  private String seen(String by) {
    var answer = helper.session(by);
    answer.then().statusCode(200);
    var now = answer.jsonPath();
    return "%s %s %s %d"
        .formatted(
            now.getString("palette"),
            now.getString("ownPalette"),
            now.getString("startPalette"),
            now.getInt("paletteVersion"));
  }

  /** Every person with everything, so that a change of somebody else shows. */
  private List<String> everybody() {
    return helper.asAdministrator("SELECT p::text FROM core.person p ORDER BY id");
  }

  /** NONE, for the Super Admin, who has no practice, and for the people of a practice. */
  @Test
  void withoutAnyChoiceItIsLavender() {
    var one = practices.add().one();
    assertThat(seen(session)).isEqualTo("LAVENDER null LAVENDER 0");
    assertThat(seen(practices.sessionOf(one, "STAFF", null))).isEqualTo("LAVENDER null LAVENDER 0");
    assertThat(helper.asAdministrator("SELECT count(palette) FROM core.person"))
        .containsExactly("0");
    assertThat(helper.asAdministrator("SELECT count(palette) FROM core.practice"))
        .containsExactly("0");
  }

  /** CHOOSE: on every computer of this person, and for nobody else. */
  @ParameterizedTest
  @EnumSource(Palette.class)
  void aChoiceIsStoredForEveryComputerOfThisPersonAndForNobodyElse(Palette palette) {
    var both = practices.add();
    var staff = practices.person(both.one(), "STAFF");
    var theirs = practices.sessionOf(staff);
    var colleague = practices.sessionOf(both.one(), "PRACTICE_ADMIN", null);
    helper.asAdministrator("TRUNCATE core.history");
    var before = everybody();

    assertStored(choose(theirs, palette.name(), 0), palette.name(), palette.name(), 1);

    assertThat(seen(practices.sessionOf(staff)))
        .isEqualTo("%1$s %1$s LAVENDER 1".formatted(palette));
    assertThat(everybody()).hasSameSizeAs(before);
    assertThat(everybody().stream().filter(row -> !before.contains(row)))
        .singleElement()
        .satisfies(row -> assertThat(row).contains(staff.id().toString()));
    assertThat(seen(colleague)).isEqualTo("LAVENDER null LAVENDER 0");
    assertThat(seen(session)).isEqualTo("LAVENDER null LAVENDER 0");
    // No row stays, however often somebody presses.
    assertThat(helper.history()).isEmpty();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** PRACTICE and OWN: the person first, then the practice, then Lavender. */
  @Test
  void thePaletteOfThePracticeIsTheStartForWhoeverNeverChose() {
    var both = practices.add();
    var admin = practices.sessionOf(both.one(), "PRACTICE_ADMIN", null);
    var staff = practices.sessionOf(both.one(), "STAFF", null);
    choose(staff, "MANGO", 0);

    chooseForPractice(both.one(), admin, "SEA").then().statusCode(200);
    assertThat(seen(admin)).isEqualTo("SEA null SEA 0");
    assertThat(seen(staff)).isEqualTo("MANGO MANGO SEA 1");
    // Neither another practice nor the Super Admin has it.
    assertThat(seen(practices.sessionOf(both.other(), "STAFF", null)))
        .isEqualTo("LAVENDER null LAVENDER 0");
    assertThat(seen(session)).isEqualTo("LAVENDER null LAVENDER 0");

    // Back to the one of the practice, and it is as if nothing was ever chosen.
    assertStored(choose(staff, null, 1), null, "SEA", 2);
    chooseForPractice(both.one(), admin, "WHITE").then().statusCode(200);
    assertThat(seen(staff)).isEqualTo("WHITE null WHITE 2");

    // Lavender is a choice too, and differs from none.
    assertStored(choose(staff, "LAVENDER", 2), "LAVENDER", "LAVENDER", 3);
    assertThat(seen(staff)).isEqualTo("LAVENDER LAVENDER WHITE 3");
    chooseForPractice(both.one(), admin, null).then().statusCode(200);
    assertThat(seen(admin)).isEqualTo("LAVENDER null LAVENDER 0");
  }

  /** Whoever still has a step to do has shown the password, and sees the own colours already. */
  @Test
  void thePaletteIsThereBeforeTheSignInIsComplete() {
    assertStored(choose(session, "SEA", 0), "SEA", "SEA", 1);
    var half = sessionIn(helper.recover(account.recoveryCodes().getFirst()));
    assertThat(seen(half)).isEqualTo("SEA SEA LAVENDER 1");
    assertRefused(chooseAs(SignInHelper.EMAIL, half, "MANGO", 1), 403, "not-allowed");
    assertThat(seen(half)).isEqualTo("SEA SEA LAVENDER 1");
  }

  /** The own one doesn't depend on the practice. */
  @Test
  void inASuspendedPracticeEverybodyStillChooses() {
    var one = practices.add().one();
    var staff = practices.sessionOf(one, "STAFF", null);
    practices.suspend(one);
    practices.switchOff(one);
    assertStored(choose(staff, "BLUE", 0), "BLUE", "BLUE", 1);
  }

  /** The answer was lost, and the page sends the same press again. */
  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "SEA")
  void aRepeatIsNoOtherChoice(String palette) {
    choose(session, "MANGO", 0);
    var shown = palette == null ? "LAVENDER" : palette;
    assertStored(choose(session, palette, 1), palette, shown, 2);
    assertStored(choose(session, palette, 1), palette, shown, 2);
  }

  /** The first press gets lost on its way, and arrives after the second one. */
  @ParameterizedTest
  @CsvSource({"SEA,MANGO", "SEA,", ",SEA"})
  void aLatePressNeverReplacesANewerOne(String late, String newer) {
    choose(session, "BLUE", 0);
    choose(session, newer, 1).then().statusCode(200);
    var before = everybody();
    assertRefused(choose(session, late, 1), 409, "palette-changed");
    assertThat(everybody()).isEqualTo(before);
    // From another window, with what is stored now.
    choose(session, late, 2).then().statusCode(200).body("ownPalette", equalTo(late));
  }

  /** An old tab of the first person, and a second one who signed in meanwhile with this browser. */
  @Test
  void aChoiceOfSomebodyElseIsNeverStored() {
    var both = practices.add();
    var first = practices.person(both.one(), "STAFF");
    var second = practices.person(both.one(), "PRACTICE_ADMIN");
    var shared = practices.sessionOf(second);
    var before = everybody();
    for (var version : new int[] {0, 7}) {
      var answer = chooseAs(first.email(), shared, "SEA", version);
      assertRefused(answer, 409, "palette-changed");
      assertThat(answer.asString()).doesNotContain(first.email(), second.email());
    }
    // Not even when nothing would change.
    assertRefused(chooseAs(first.email(), shared, null, 0), 409, "palette-changed");
    assertThat(everybody()).isEqualTo(before);
  }

  /** Two windows at the same moment. */
  @Test
  void ofTwoAtOnceOneIsToldThatTheOtherWasFirst() throws Exception {
    var answers =
        helper.whileLocked(
            LOCK, () -> choose(session, "SEA", 0), () -> choose(session, "MANGO", 0));
    assertStored(answers.getFirst().get(), "SEA", "SEA", 1);
    assertRefused(answers.getLast().get(), 409, "palette-changed");
    assertThat(seen(session)).isEqualTo("SEA SEA LAVENDER 1");
  }

  /** The gate had let the request in. It waits for the person, and not for the practice. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.person SET removed_at = now() WHERE id = '%s'",
        "DELETE FROM core.session WHERE person_id = '%s'",
        "UPDATE core.session SET expires_at = '2026-12-24T01:00:01Z', started_at = '2026-12-24T01:00:00Z'"
            + " WHERE person_id = '%s'"
      })
  void whoIsRemovedResetOrSignedOutWhileWaitingChangesNothing(String end) throws Exception {
    var staff = practices.person(practices.add().one(), "STAFF");
    var theirs = practices.sessionOf(staff);
    var answer =
        helper.whileItChanges(
            LOCK + "; " + end.formatted(staff.id()), () -> choose(theirs, "SEA", 0));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(
            helper.asAdministrator("SELECT count(palette) + sum(palette_version) FROM core.person"))
        .containsExactly("0");
  }

  @Test
  void onlyARealPaletteIsStored() {
    var one = practices.add().one();
    var before = everybody();
    for (var wrong : new Object[] {"", "sea", "OTHER", true, List.of()}) {
      assertRefused(choose(session, wrong, 0), 400, "bad-request");
    }
    for (var wrong : new Object[] {null, "one", List.of()}) {
      assertRefused(choose(session, "SEA", wrong), 400, "bad-request");
    }
    assertRefused(choose(session, "SEA", -1), 409, "palette-changed");
    assertRefused(chooseAs(null, session, "SEA", 0), 400, "bad-request");
    assertRefused(chooseAs("a@b.example", "invented", "SEA", 0), 401, "not-signed-in");
    var admin = practices.sessionOf(one, "PRACTICE_ADMIN", null);
    assertRefused(chooseForPractice(one, admin, "sea"), 400, "bad-request");
    assertThat(everybody()).isEqualTo(before);
    assertThat(helper.asAdministrator("SELECT count(palette) FROM core.practice"))
        .containsExactly("0");
  }

  /** The one of the practice: only its Practice Admin, with an entry that has both values. */
  @Test
  void onlyThePracticeAdminChoosesForThePracticeAndItIsRecorded() {
    var both = practices.add();
    var person = practices.person(both.one(), "PRACTICE_ADMIN");
    var admin = practices.sessionOf(person);
    var staff = practices.sessionOf(both.one(), "STAFF", null);
    var other = practices.sessionOf(both.other(), "PRACTICE_ADMIN", null);
    helper.asAdministrator("TRUNCATE core.history");

    assertRefused(chooseForPractice(both.one(), staff, "SEA"), 403, "not-allowed");
    assertRefused(chooseForPractice(both.one(), session, "SEA"), 403, "not-allowed");
    assertRefused(chooseForPractice(both.one(), other, "SEA"), 404, "not-found");
    assertThat(helper.history()).isEmpty();
    assertThat(seen(staff)).isEqualTo("LAVENDER null LAVENDER 0");

    for (var palette : Arrays.asList("SEA", "MANGO", "MANGO", null)) {
      chooseForPractice(both.one(), admin, palette)
          .then()
          .statusCode(200)
          .body("palette", equalTo(palette));
      clock.forward(Duration.ofSeconds(1));
    }
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_id, subject_id, practice_id, details)
                FROM core.history ORDER BY happened_at\
                """))
        .containsExactly(
            entry(person.id(), both.one(), "null", "\"SEA\""),
            entry(person.id(), both.one(), "\"SEA\"", "\"MANGO\""),
            entry(person.id(), both.one(), "\"MANGO\"", "null"));
  }

  private static String entry(UUID actor, Practice practice, String before, String after) {
    return "PRACTICE_DETAILS_CHANGED %1$s %2$s %2$s {\"PALETTE\": {\"NEW\": %4$s, \"OLD\": %3$s}}"
        .formatted(actor, practice.id(), before, after);
  }

  /** Browsers send the copy for their next page along. Only the account counts. */
  @Test
  void theCopyInTheBrowserChangesNothing() {
    var admin = practices.sessionOf(practices.add().one(), "PRACTICE_ADMIN", null);
    assertThat(seen(admin + "; __Host-palette=mango.9999999999999"))
        .isEqualTo("LAVENDER null LAVENDER 0");
  }

  /** A page from before there were palettes sends everything else, also with another change. */
  @Test
  void anOldPageKeepsThePaletteOfThePractice() {
    var one = practices.add().one();
    var admin = practices.sessionOf(one, "PRACTICE_ADMIN", null);
    var path = "/api/staff/practices/" + one.id() + "/details";
    chooseForPractice(one, admin, "SEA").then().statusCode(200);
    for (var software : List.of("Invented Records", "Invented Records 2")) {
      var now = getIn(admin, path).jsonPath();
      var form = new HashMap<String, Object>();
      form.put("version", now.getInt("version"));
      form.put("name", now.getString("name"));
      form.put("software", software);
      postIn(admin, path, form)
          .then()
          .statusCode(200)
          .body("software", equalTo(software))
          .body("palette", equalTo("SEA"));
    }
    assertThat(seen(admin)).isEqualTo("SEA null SEA 0");
    chooseForPractice(one, admin, null).then().statusCode(200).body("palette", equalTo(null));
  }

  @Test
  void aSuspendedPracticeKeepsItsPalette() {
    var one = practices.add().one();
    var admin = practices.sessionOf(one, "PRACTICE_ADMIN", null);
    chooseForPractice(one, admin, "SEA").then().statusCode(200);
    // From a page that was opened before.
    var form = formOf(one, "MANGO");
    practices.suspend(one);
    assertRefused(postIn(admin, detailsOf(one), form), 403, "practice-suspended");
    assertThat(seen(admin)).isEqualTo("SEA null SEA 0");
  }

  /** The lists of the database are copies, so they are compared. The apps check theirs too. */
  @Test
  void everyListOfPalettesIsTheSame() throws IOException {
    var all = Arrays.stream(Palette.values()).map(Enum::name).toList();
    for (var table : List.of("person", "practice")) {
      assertThat(
              helper.asAdministrator(
                  """
                  SELECT (regexp_matches(pg_get_constraintdef(oid), $$'([^']+)'::text$$, 'g'))[1]
                  FROM pg_constraint WHERE conname = '%s_palette_check'\
                  """
                      .formatted(table)))
          .containsExactlyInAnyOrderElementsOf(all);
    }
    assertThat(
            JsonPath.from(Files.readString(OwnFolder.openApi("staff")))
                .getList("components.schemas.Palette.enum", String.class))
        .containsExactlyElementsOf(all);
  }
}
