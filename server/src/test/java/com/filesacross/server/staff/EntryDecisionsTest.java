package com.filesacross.server.staff;

import static com.filesacross.server.testing.DoubleEntries.PHONE;
import static com.filesacross.server.testing.DoubleEntries.decide;
import static com.filesacross.server.testing.DoubleEntries.holding;
import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.server.testing.DoubleEntries;
import com.filesacross.server.testing.DoubleEntries.Use;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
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

/** The Super Admin decides about entries of the Directory that look alike (Story 3.11). */
@ServerTest
class EntryDecisionsTest {

  private static final String WAITING = "/api/staff/directory/waiting";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject DoubleEntries entries;

  private Both both;
  private String superAdmin;

  /** The first practice added it, long before. */
  private UUID earlier;

  /** The second practice added it, and it looks like the earlier one. */
  private UUID later;

  @BeforeEach
  void oneThatLooksLikeAnother() {
    helper.startEmpty();
    superAdmin = helper.signedIn(helper.account());
    both = practices.add();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    earlier = entries.add(both.one(), "Middle Street Clinic", false);
    clock.forward(Duration.ofMinutes(1));
    later = entries.add(both.other(), "Middle St Medical", true);
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private Response open(UUID entry) {
    return getIn(superAdmin, WAITING + "/" + entry);
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, subject_id, details, practice_id)
        FROM core.history WHERE type LIKE 'SHARED%' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private static String path(Practice practice, String what) {
    return "/api/staff/practices/%s/directory/%s".formatted(practice.id(), what);
  }

  private String staffOf(Practice practice) {
    return practices.sessionOf(practices.person(practice, "STAFF"));
  }

  // The list

  @Test
  void theOldestOneThatWaitsIsFirst() {
    clock.forward(Duration.ofMinutes(1));
    var newest = entries.add(both.one(), "Middle Str33t \u041alinik", true);
    var answer = getIn(superAdmin, WAITING);
    answer
        .then()
        .statusCode(200)
        .body("more", equalTo(false))
        .body("entries.oldPractice.id", contains(later.toString(), newest.toString()))
        .body("entries.oldPractice.phone", contains(PHONE, PHONE))
        .body(
            "entries.practice", contains(both.other().id().toString(), both.one().id().toString()))
        .body("entries.practiceName", contains(both.other().name(), both.one().name()))
        .body(
            "entries.addedBy",
            contains(
                "Invented Person " + both.other().practiceAdmin(),
                "Invented Person " + both.one().practiceAdmin()))
        .body("entries.typedEmail", contains(later + "@typed.example", newest + "@typed.example"))
        .body("entries.unusual", contains(false, true))
        .body("entries.tooManyWords", contains(false, false));
    getIn(superAdmin, WAITING + "?after=" + later)
        .then()
        .body("entries.oldPractice.id", contains(newest.toString()));

    // Also after one that somebody decided meanwhile.
    decide(superAdmin, later, "REJECTED", null, earlier, newest).then().statusCode(204);
    getIn(superAdmin, WAITING + "?after=" + later)
        .then()
        .body("entries.oldPractice.id", contains(newest.toString()));
    getIn(superAdmin, WAITING).then().body("entries.oldPractice.id", contains(newest.toString()));
  }

  @Test
  void aLongListComesInParts() {
    for (var number = 0; number < 50; number++) {
      entries.add(both.one(), "Invented Hill " + number, "Kiama", "02555020" + (10 + number), true);
    }
    var first = getIn(superAdmin, WAITING);
    first.then().statusCode(200).body("entries", hasSize(50)).body("more", equalTo(true));
    var last = first.jsonPath().getString("entries[49].oldPractice.id");
    var rest = getIn(superAdmin, WAITING + "?after=" + last);
    rest.then().body("entries", hasSize(1)).body("more", equalTo(false));
    assertThat(first.jsonPath().getList("entries.oldPractice.id"))
        .doesNotContain(rest.jsonPath().getString("entries[0].oldPractice.id"))
        .doesNotHaveDuplicates();
  }

  // One entry

  @Test
  void itIsShownBesideThoseThatLookLikeIt() {
    var alsoWaits = entries.add(both.one(), "Middle Street Clinic", "Dubbo", "0255509876", true);
    entries.add(both.one(), "Zebra Surgery", "Lithgow", "0255505050", false);
    open(later)
        .then()
        .statusCode(200)
        .body("entry.oldPractice.id", equalTo(later.toString()))
        .body("entry.practiceName", equalTo(both.other().name()))
        .body("decision", nullValue())
        .body("staying", nullValue())
        .body("more", equalTo(false))
        .body("similar.oldPractice.id", contains(earlier.toString(), alsoWaits.toString()))
        .body("similar.samePhone", contains(true, false))
        .body("similar.waiting", contains(false, true));
    open(alsoWaits)
        .then()
        .body("similar.oldPractice.id", contains(earlier.toString(), later.toString()))
        .body("similar.samePhone", contains(false, false))
        .body("similar.similarName", contains(true, true));
    assertThat(history()).isEmpty();
  }

  /** One that never waited says so to nobody, and neither does one that isn't there. */
  @Test
  void onlyOneThatWaitedCanBeOpened() {
    for (var entry : List.of(earlier, UUID.randomUUID())) {
      assertRefused(open(entry), 404, "not-found");
      assertRefused(decide(superAdmin, entry, "DIFFERENT", null, later), 404, "not-found");
      assertRefused(
          postIn(superAdmin, WAITING + "/" + entry + "/search", Map.of("text", "street")),
          404,
          "not-found");
    }
    assertThat(history()).isEmpty();
  }

  /** One with unusual letters looks like none, so the Super Admin searches. */
  @Test
  void theOtherOneIsFoundByItsWords() {
    var unusual =
        entries.add(both.other(), "\u041c\u0456ddle \u0405treet", "Dubbo", "0255507777", true);
    open(unusual).then().statusCode(200).body("similar", empty());
    postIn(superAdmin, WAITING + "/" + unusual + "/search", Map.of("text", "middle dubbo"))
        .then()
        .statusCode(200)
        .body("tooShort", equalTo(false))
        .body("more", equalTo(false))
        .body("entries.oldPractice.id", containsInAnyOrder(earlier.toString(), later.toString()))
        .body("entries.find { it.oldPractice.id == '%s' }.waiting".formatted(later), equalTo(true));
    decide(superAdmin, unusual, "SAME", earlier).then().statusCode(204);
    assertThat(entries.stateOf(unusual)).isEqualTo("SAME " + earlier);
  }

  // DIFFERENT, SAME and REJECTED

  @ParameterizedTest
  @CsvSource({
    "DIFFERENT, NORMAL, SHARED_ENTRY_APPROVED",
    "SAME, SAME, SHARED_ENTRY_MERGED",
    "REJECTED, REJECTED, SHARED_ENTRY_REJECTED"
  })
  void aDecisionCountsOnceAndForAll(String decision, String state, String event) {
    var staying = decision.equals("SAME") ? earlier : null;
    // DECIDED_TWICE: the second one is an answer that was lost.
    for (var time = 0; time < 2; time++) {
      decide(superAdmin, later, decision, staying, earlier).then().statusCode(204);
    }
    var after = staying == null ? state : state + " " + staying;
    assertThat(entries.stateOf(later)).isEqualTo(after);
    assertThat(entries.stateOf(earlier)).isEqualTo("NORMAL");
    assertThat(history())
        .singleElement()
        .satisfies(entry -> assertThat(entry).isEqualTo(event + " PERSON " + later + " {}"));
    getIn(superAdmin, WAITING).then().body("entries", empty());
    open(later)
        .then()
        .statusCode(200)
        .body("entry", nullValue())
        .body("similar", empty())
        .body("decision", equalTo(decision))
        .body("staying.id", equalTo(staying == null ? null : staying.toString()));

    var another = new HashMap<>(Map.of("DIFFERENT", "REJECTED", "REJECTED", "DIFFERENT"));
    var refused = decide(superAdmin, later, another.getOrDefault(decision, "REJECTED"), null);
    assertRefused(refused, 409, "entry-decided");
    refused
        .then()
        .body("decision", equalTo(decision))
        .body("staying.id", equalTo(staying == null ? null : staying.toString()));
    if (staying != null) {
      // The same answer, but for another entry.
      var other = entries.add(both.one(), "Middle Street Rooms", false);
      refused = decide(superAdmin, later, "SAME", other, earlier, other);
      assertRefused(refused, 409, "entry-decided");
      refused.then().body("staying.id", equalTo(staying.toString()));
    }
    assertThat(entries.stateOf(later)).isEqualTo(after);
    assertThat(history()).hasSize(1);
  }

  /** An own entry like any other, so its number is called before anything is sent there. */
  @Test
  void aDifferentOneIsUsedLikeAnyOther() {
    var staff = practices.person(both.one(), "STAFF");
    var call =
        Map.of(
            "form",
            UUID.randomUUID(),
            "typedBy",
            staff.email(),
            "details",
            Map.of(
                "called",
                true,
                "listing",
                "https://listing.example/m",
                "email",
                remember("records@middle.example")));
    var session = practices.sessionOf(staff);
    var calls = path(both.one(), "entries/%s/calls".formatted(later));
    assertThat(postIn(session, calls, call).statusCode()).isEqualTo(409);
    decide(superAdmin, later, "DIFFERENT", null, earlier).then().statusCode(204);
    getIn(session, path(both.one(), "entries/" + later))
        .then()
        .body("address", equalTo("NOT_CONFIRMED"));
    postIn(session, calls, call).then().statusCode(200).body("address", equalTo("CONFIRMED"));
  }

  /** D-88: without the word of the Super Admin about both web pages, nothing is merged. */
  @Test
  void theSameOneNeedsEverythingThatThePageAsks() {
    var body = new HashMap<String, Object>();
    body.put("pressedBy", SignInHelper.EMAIL);
    body.put("decision", "SAME");
    body.put("shown", List.of(earlier));
    var path = WAITING + "/" + later + "/decision";
    assertRefused(postIn(superAdmin, path, body), 400, "bad-request");
    body.put("staying", earlier);
    assertRefused(postIn(superAdmin, path, body), 400, "bad-request");
    body.put("onePlace", false);
    assertRefused(postIn(superAdmin, path, body), 400, "bad-request");
    // An old tab of somebody else.
    body.put("onePlace", true);
    body.put("pressedBy", "somebody.else@clinic.example");
    assertRefused(postIn(superAdmin, path, body), 404, "not-found");
    // An entry that stays means nothing for another decision.
    body.put("pressedBy", SignInHelper.EMAIL);
    body.put("decision", "DIFFERENT");
    assertRefused(postIn(superAdmin, path, body), 400, "bad-request");
    assertThat(entries.stateOf(later)).isEqualTo("WAITS");
    assertThat(history()).isEmpty();
  }

  @Test
  void oneThatWasntShownIsShownFirst() {
    var answer = decide(superAdmin, later, "DIFFERENT", null);
    assertRefused(answer, 409, "entry-similar");
    answer.then().body("similar.oldPractice.id", contains(earlier.toString()));
    var newest = entries.add(both.one(), "Quite another name", "Kiama", PHONE, false);
    answer = decide(superAdmin, later, "SAME", earlier, earlier);
    assertRefused(answer, 409, "entry-similar");
    answer
        .then()
        .body("similar.oldPractice.id", containsInAnyOrder(earlier.toString(), newest.toString()));
    assertThat(entries.stateOf(later)).isEqualTo("WAITS");
    assertThat(history()).isEmpty();
    decide(superAdmin, later, "SAME", earlier, earlier, newest).then().statusCode(204);
  }

  // CHAIN

  @Test
  void onlyAnEntryThatEverybodyCanUseStays() {
    var waits = entries.add(both.one(), "Hill Clinic", "Kiama", "0255502001", true);
    var merged = entries.add(both.one(), "Dune Clinic", "Bega", "0255502002", true);
    var rejected = entries.add(both.one(), "Coral Clinic", "Eden", "0255502003", true);
    decide(superAdmin, merged, "SAME", earlier).then().statusCode(204);
    decide(superAdmin, rejected, "REJECTED", null).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    for (var staying : List.of(waits, merged, rejected, later, UUID.randomUUID())) {
      assertRefused(
          decide(superAdmin, later, "SAME", staying, earlier, waits, merged, rejected),
          409,
          List.of(waits, later).contains(staying) ? "entry-waits" : "entry-gone");
    }
    assertThat(entries.stateOf(later)).isEqualTo("WAITS");
    assertThat(history()).isEmpty();
  }

  /** Each is to be merged into the other at the same time. Neither is, because both wait. */
  @Test
  void twoThatWaitNeverGoToEachOther() throws Exception {
    var other = entries.add(both.one(), "Middle Street Rooms", true);
    var shown = new UUID[] {earlier, later, other};
    Callable<Integer> one = () -> decide(superAdmin, later, "SAME", other, shown).statusCode();
    Callable<Integer> two = () -> decide(superAdmin, other, "SAME", later, shown).statusCode();
    var answers = helper.whileLocked(holding(later), one, two);
    assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactly(409, 409);
    assertThat(List.of(entries.stateOf(later), entries.stateOf(other)))
        .containsExactly("WAITS", "WAITS");
  }

  /** The other one is found to be different, or not accepted, in the same moment. */
  @ParameterizedTest
  @CsvSource({"DIFFERENT, 204", "REJECTED, 409"})
  void whatStaysIsAskedAgainUnderTheLock(String decision, int expected) throws Exception {
    var other = entries.add(both.one(), "Middle Street Rooms", true);
    var shown = new UUID[] {earlier, later, other};
    var answers =
        helper.whileLocked(
            holding(other),
            () -> decide(superAdmin, other, decision, null, shown).statusCode(),
            () -> decide(superAdmin, later, "SAME", other, shown).statusCode());
    assertThat(answers.get(0).get()).isEqualTo(204);
    assertThat(answers.get(1).get()).isEqualTo(expected);
    if (expected == 409) {
      // It waited when somebody chose it, and is gone now. That isn't the same as "it waits".
      assertRefused(decide(superAdmin, later, "SAME", other, shown), 409, "entry-gone");
    }
    assertThat(entries.stateOf(later)).isEqualTo(expected == 204 ? "SAME " + other : "WAITS");
  }

  // DECIDED_TWICE

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void twoWindowsAtOnceDecideOnce(boolean isSame) throws Exception {
    var answers =
        helper.whileLocked(
            holding(later),
            () -> decide(superAdmin, later, "SAME", earlier, earlier).statusCode(),
            () ->
                decide(
                        superAdmin,
                        later,
                        isSame ? "SAME" : "REJECTED",
                        isSame ? earlier : null,
                        earlier)
                    .statusCode());
    assertThat(answers.get(0).get()).isEqualTo(204);
    assertThat(answers.get(1).get()).isEqualTo(isSame ? 204 : 409);
    assertThat(entries.stateOf(later)).isEqualTo("SAME " + earlier);
    assertThat(history()).hasSize(1);
  }

  /** The session ends while the decision waits. */
  @Test
  void whoMayDecideIsAskedAgainUnderTheLock() throws Exception {
    var answer =
        helper.whileOneWaits(
            holding(later),
            () -> decide(superAdmin, later, "SAME", earlier, earlier).statusCode(),
            () -> helper.signOut(superAdmin).then().statusCode(204));
    assertThat(answer).isEqualTo(401);
    assertThat(entries.stateOf(later)).isEqualTo("WAITS");
    assertThat(history()).isEmpty();
  }

  /** It never happens through the server. If it did, what was sent would move. */
  @ParameterizedTest
  @EnumSource(Use.class)
  void twoThatWereBothUsedAreNeverMerged(Use use) {
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.request SET entry_id = '%s' WHERE id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(later, both.one().request()));
    entries.use(use, later, both.one().request());
    assertRefused(decide(superAdmin, later, "SAME", earlier, earlier), 409, "entry-in-use");
    assertThat(entries.stateOf(later)).isEqualTo("WAITS");
    decide(superAdmin, later, "DIFFERENT", null, earlier).then().statusCode(204);
  }

  /** Somebody saves another one that looks like it, while the decision waits for them. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void oneThatIsSavedMeanwhileIsShownFirst(boolean isWaiting) throws Exception {
    var added =
        """
        SELECT pg_advisory_xact_lock(hashtext('filesacross new directory entry'));
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
            needs_approval)
          VALUES (gen_random_uuid(), 'Quite another name', 'Kiama', 'NSW', '%s',
            'https://listing.example/new', %s)\
        """
            .formatted(PHONE, isWaiting);
    var answer =
        helper.whileItChanges(added, () -> decide(superAdmin, later, "DIFFERENT", null, earlier));
    assertRefused(answer, 409, "entry-similar");
    answer
        .then()
        .body("similar", hasSize(2))
        .body(
            "similar[0].oldPractice.name",
            equalTo(isWaiting ? "Middle Street Clinic" : "Quite another name"));
    assertThat(entries.stateOf(later)).isEqualTo("WAITS");
    assertThat(history()).isEmpty();
  }

  // Many that look like it

  private List<UUID> fillers(int count, boolean wait) {
    var added = new ArrayList<UUID>();
    for (var number = 0; number < count; number++) {
      added.add(entries.add(both.other(), "Invented Filler " + number, "Kiama", PHONE, wait));
    }
    return added;
  }

  private static UUID[] shownIn(Response answer) {
    return answer.jsonPath().getList("similar.oldPractice.id", String.class).stream()
        .map(UUID::fromString)
        .toArray(UUID[]::new);
  }

  /**
   * Somebody adds a copy with another phone number, and then ten with that number. Those have more
   * in common with it than the real clinic, and wait themselves.
   */
  @Test
  void nobodyHidesTheRightOneBehindOthersThatWait() {
    var copy = entries.add(both.other(), "Middle Street Clinic", "Dubbo", "0255507001", true);
    for (var number = 0; number < 10; number++) {
      entries.add(both.other(), "Invented Filler " + number, "Kiama", "0255507001", true);
    }
    var seen = open(copy);
    seen.then()
        .body("similar", hasSize(12))
        .body("more", equalTo(false))
        .body("similar[0].oldPractice.id", equalTo(earlier.toString()))
        .body("similar[0].waiting", equalTo(false))
        .body("similar[0].samePhone", equalTo(false));
    // Whoever says that they saw only the others is told.
    var others = Arrays.stream(shownIn(seen)).filter(id -> !id.equals(earlier));
    var refused = decide(superAdmin, copy, "DIFFERENT", null, others.toArray(UUID[]::new));
    assertRefused(refused, 409, "entry-similar");
    refused.then().body("similar[0].oldPractice.id", equalTo(earlier.toString()));
    decide(superAdmin, copy, "SAME", earlier, shownIn(seen)).then().statusCode(204);
  }

  /** Those that could stay are all seen, also past the 50th. The others aren't in the way. */
  @Test
  void eachThatCouldStayIsSeenHoweverManyThereAre() {
    fillers(60, false);
    fillers(5, true);
    var first = open(later);
    first
        .then()
        .body("similar", hasSize(50))
        .body("more", equalTo(true))
        .body("similar.findAll { it.waiting }", empty());
    var seen = new HashSet<>(List.of(shownIn(first)));
    for (var decision : List.of("DIFFERENT", "SAME")) {
      var refused =
          decide(
              superAdmin,
              later,
              decision,
              decision.equals("SAME") ? earlier : null,
              seen.toArray(UUID[]::new));
      assertRefused(refused, 409, "entry-similar");
      // Those that weren't seen come first, so nobody has to find them by a search.
      assertThat(refused.jsonPath().getList("similar")).hasSize(50);
      assertThat(List.of(shownIn(refused)).subList(0, 11)).doesNotContainAnyElementsOf(seen);
    }
    // Or one after the other, by a search.
    helper
        .asAdministrator(
            """
            SELECT id FROM transfers.directory_entry
            WHERE phone = '%s' AND NOT needs_approval ORDER BY id\
            """
                .formatted(PHONE))
        .forEach(id -> seen.add(UUID.fromString(id)));
    decide(superAdmin, later, "DIFFERENT", null, seen.toArray(UUID[]::new)).then().statusCode(204);
  }

  /** To reject one makes no second entry for a clinic, so what the page shows is enough. */
  @Test
  void aRejectionNeedsOnlyWhatIsShown() {
    fillers(60, false);
    decide(superAdmin, later, "REJECTED", null, shownIn(open(later))).then().statusCode(204);
  }

  // Who stands behind the entry that stays

  @Test
  void theSuperAdminSeesWhoIsBehindTheEntryThatStays() {
    entries.add(both.one(), "Middle Street Rooms", true);
    open(later)
        .then()
        .body("similar[0].addedBy", equalTo(both.one().name()))
        .body("similar[0].confirmedBy", nullValue())
        .body("similar[0].onePractice", nullValue())
        // Nothing about one that can't stay.
        .body("similar[1].waiting", equalTo(true))
        .body("similar[1].addedBy", nullValue());

    practices.confirmAddress(both.one(), earlier);
    var search = WAITING + "/" + later + "/search";
    for (var answer :
        List.of(
            open(later).jsonPath().getMap("similar[0]"),
            decide(superAdmin, later, "DIFFERENT", null).jsonPath().getMap("similar[0]"),
            postIn(superAdmin, search, Map.of("text", "middle clinic"))
                .jsonPath()
                .getMap("entries[0]"))) {
      assertThat(answer.get("addedBy")).isEqualTo(both.one().name());
      assertThat(answer.get("confirmedBy")).isEqualTo(both.one().name());
      assertThat(answer.get("onePractice")).isEqualTo(true);
      assertThat(answer.get("checkedByUs")).isNull();
    }

    // The Super Admin was the second person for this one.
    practices.replaceAddress(both.one(), earlier, "new@middle.example");
    open(later)
        .then()
        .body("similar[0].onePractice", equalTo(true))
        .body("similar[0].checkedByUs", equalTo(true));
    practices.replaceAddress(both.other(), earlier, "newer@middle.example");
    open(later)
        .then()
        .body("similar[0].addedBy", equalTo(both.one().name()))
        .body("similar[0].confirmedBy", equalTo(both.other().name()))
        .body("similar[0].onePractice", nullValue());
    // D-88, open: it is only said.
    decide(superAdmin, later, "SAME", earlier, shownIn(open(later))).then().statusCode(204);
  }

  // The page of one that was decided

  /** An entry that nobody can use says why, and what to use instead. */
  @ParameterizedTest
  @CsvSource({"SAME, MERGED, entry-merged", "REJECTED, REJECTED, entry-rejected"})
  void aCallToOneThatIsGoneIsRefused(String decision, String state, String code) {
    var staying = decision.equals("SAME") ? earlier : null;
    decide(superAdmin, later, decision, staying, earlier).then().statusCode(204);
    var staff = practices.person(both.one(), "STAFF");
    var session = practices.sessionOf(staff);
    getIn(session, path(both.one(), "entries/" + later))
        .then()
        .statusCode(200)
        .body("address", equalTo(state))
        .body("staying.id", equalTo(staying == null ? null : staying.toString()))
        .body("staying.name", equalTo(staying == null ? null : "Middle Street Clinic"));
    var call =
        Map.of(
            "form", UUID.randomUUID(),
            "typedBy", staff.email(),
            "details",
                Map.of(
                    "called",
                    true,
                    "listing",
                    "https://listing.example/m",
                    "email",
                    remember("records@middle.example")));
    assertRefused(
        postIn(session, path(both.one(), "entries/%s/calls".formatted(later)), call), 409, code);
  }

  // SEPARATION

  /** Everything that shows the entry, for one practice. */
  private List<String> seenBy(Practice practice) {
    var session = staffOf(practice);
    var answers = new ArrayList<String>();
    var one = getIn(session, path(practice, "entries/" + later));
    one.then().statusCode(200);
    // Whoever added it also sees the address that it typed, as before (Story 3.2).
    answers.add(one.asString().replaceAll("\"typedEmail\":\"[^\"]*\",", ""));
    var found = postIn(session, path(practice, "search"), Map.of("text", "middle dubbo"));
    found.then().statusCode(200);
    answers.add(found.asString());
    var alike =
        postIn(
            session,
            path(practice, "entries/check"),
            Map.of(
                "name", "Middle Street",
                "suburb", "Dubbo",
                "state", "NSW",
                "phone", PHONE,
                "listing", "https://listing.example/new"));
    alike.then().statusCode(200);
    answers.add(alike.asString());
    return answers;
  }

  /** Neither who added it nor when it was decided, before and after. */
  @ParameterizedTest
  @ValueSource(strings = {"DIFFERENT", "SAME", "REJECTED"})
  void everyPracticeSeesTheSame(String decision) {
    assertThat(seenBy(both.one())).isEqualTo(seenBy(both.other()));
    decide(superAdmin, later, decision, decision.equals("SAME") ? earlier : null, earlier)
        .then()
        .statusCode(204);
    var after = seenBy(both.one());
    assertThat(after).isEqualTo(seenBy(both.other()));
    assertThat(after)
        .allSatisfy(answer -> {
          assertThat(answer)
              .doesNotContain(both.other().id().toString(), both.other().name(), "typed.example");
          assertThat(withoutIds(answer)).doesNotContain("2026-");
        });
  }

  /** LOOKS_LIKE: one like a merged one is shown as the one that stays. */
  @Test
  void onlyTheOneThatStaysIsOfferedAndFound() {
    decide(superAdmin, later, "SAME", earlier, earlier).then().statusCode(204);
    var session = staffOf(both.one());
    var found = postIn(session, path(both.one(), "search"), Map.of("text", "middle dubbo"));
    found.then().body("entries.id", contains(earlier.toString()));
    // By the words that both names have in common.
    postIn(session, path(both.one(), "search"), Map.of("text", "middle st medical"))
        .then()
        .body("entries.id", contains(earlier.toString()));
    postIn(
            session,
            path(both.one(), "entries/check"),
            Map.of(
                "name", "Middle St Medical",
                "suburb", "Dubbo",
                "state", "NSW",
                "phone", "0255508888",
                "listing", "https://listing.example/new"))
        .then()
        .statusCode(200)
        .body("similar.id", contains(earlier.toString()));
    // The Super Admin too sees the one that stays instead of the merged one.
    var another = entries.add(both.one(), "Middle Str Medical", "Dubbo", "0255508888", true);
    open(another).then().body("similar.oldPractice.id", contains(earlier.toString()));
  }

  /**
   * The search doesn't lead from the old name to the one that stays. But whoever adds the clinic
   * again with that name, and its number, is shown the one that stays.
   */
  @Test
  void whoeverAddsTheMergedOneAgainIsShownTheOneThatStays() {
    var other = entries.add(both.other(), "Coral Rooms", "Eden", "0255503003", true);
    decide(superAdmin, other, "SAME", earlier).then().statusCode(204);
    var session = staffOf(both.one());
    postIn(session, path(both.one(), "search"), Map.of("text", "coral eden"))
        .then()
        .body("entries", empty());
    postIn(
            session,
            path(both.one(), "entries/check"),
            Map.of(
                "name", "Coral Rooms",
                "suburb", "Eden",
                "state", "NSW",
                "phone", "0255503003",
                "listing", "https://listing.example/new"))
        .then()
        .statusCode(200)
        .body("similar.id", contains(earlier.toString()));
  }

  /** LOOKS_LIKE: like a rejected one, it waits again, and nobody hears that there is another. */
  @Test
  void oneLikeARejectedOneWaitsWithoutShowingIt() {
    var bad = entries.add(both.other(), "Hill Rooms", "Kiama", "0255502001", true);
    decide(superAdmin, bad, "REJECTED", null).then().statusCode(204);
    var staff = practices.person(both.one(), "STAFF");
    var session = practices.sessionOf(staff);
    postIn(session, path(both.one(), "search"), Map.of("text", "hill kiama"))
        .then()
        .body("entries", empty());
    var details =
        Map.of(
            "name", "Hill Rooms",
            "suburb", "Kiama",
            "state", "NSW",
            "phone", "0255502001",
            "listing", "https://listing.example/new");
    var added =
        postIn(
            session,
            path(both.one(), "entries"),
            Map.of(
                "form", UUID.randomUUID(),
                "typedBy", staff.email(),
                "details", details,
                "shown", List.of()));
    added.then().statusCode(200);
    var again = UUID.fromString(added.jsonPath().getString("id"));
    assertThat(entries.stateOf(again)).isEqualTo("WAITS");
    // Only the Super Admin sees why.
    open(again)
        .then()
        .body("similar.oldPractice.id", contains(bad.toString()))
        .body("similar.oldPractice.rejected", contains(true));
  }
}
