package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.pages.PageSearches;
import com.filesacross.core.pages.PublicBodies;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.server.testing.KnownSecrets;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.transfers.directory.PublicDirectory;
import com.filesacross.transfers.requests.Authority;
import com.filesacross.transfers.requests.FormText;
import com.filesacross.transfers.requests.FormWords;
import com.filesacross.transfers.requests.PublicForms;
import com.filesacross.transfers.requests.WhoSigns;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The form that a stranger fills in on the public page of a practice (Story 7.3). */
@ServerTest
class PublicFormTest {

  private static final String FORM = "0190c1a0-0000-4000-8000-0000000000f1";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject DataSource dataSource;
  @Inject PublicPages pages;
  @Inject PublicBodies bodies;
  @Inject LinkKeys keys;
  @Inject CleanUp cleanUp;

  private Both both;
  private String cookie;
  private String network;

  @BeforeEach
  void oneIsOpen() {
    helper.startEmpty();
    both = practices.add();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    cookie = practices.openPage(both.one());
    network = helper.otherAddress();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  // Old Practices

  private int phones;

  private UUID entry(String name, String suburb) {
    var id = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
          needs_approval)
        VALUES ('%s', '%s', '%s', 'NSW', '02555077%02d', 'https://listing.example/x', false)\
        """
            .formatted(id, name, suburb, phones++));
    return id;
  }

  private UUID confirmed(String name, String suburb) {
    var id = entry(name, suburb);
    practices.confirmAddress(both.one(), id);
    return id;
  }

  /** As no trigger would allow it, so that each condition is tried alone. */
  private void set(UUID entry, String what) {
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.directory_entry SET %s WHERE id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(what, entry));
  }

  private static Map<String, Object> shown(String name, String suburb) {
    return Map.of("name", name, "suburb", suburb, "state", "NSW");
  }

  // What a browser sends

  private Response send(Object page, String what, String with, Object body) {
    var request =
        on(VISITOR_HOST)
            .header("Origin", VISITOR_ORIGIN)
            .header("X-Forwarded-For", network)
            .contentType("application/json")
            .body(body);
    return (with == null ? request : request.header("Cookie", with))
        .post("/api/visitor/public-pages/%s/%s".formatted(page, what));
  }

  private Response search(String text) {
    return send(both.one().publicPage(), "search", cookie, Map.of("text", text));
  }

  private Response check(Map<String, ?> form) {
    return send(both.one().publicPage(), "form", cookie, form);
  }

  private List<Map<String, Object>> found(String text) {
    var answer = search(text);
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getMap("$")).containsOnlyKeys("oldPractices", "hasMore");
    return answer.jsonPath().getList("oldPractices");
  }

  private static Map<String, Object> practice(String name, String suburb, String state) {
    var one = new HashMap<String, Object>(Map.of("name", name, "suburb", suburb));
    if (state != null) {
      one.put("state", state);
    }
    return one;
  }

  private static Map<String, Object> form() {
    return new HashMap<>(
        Map.of(
            "form", FORM,
            "name", "Zo\u00eb Invented",
            "dateOfBirth", "23/4/1961",
            "email", "zoe@patient.example",
            "oldPractices", List.of(practice("Typed Rooms", "Parkes", null))));
  }

  private static Map<String, Object> with(Map<String, Object> form, String field, Object value) {
    var changed = new HashMap<>(form);
    if (value == null) {
      changed.remove(field);
    } else {
      changed.put(field, value);
    }
    return changed;
  }

  private static Map<String, Object> forSomeoneElse() {
    return with(
        form(),
        "signer",
        new HashMap<String, Object>(
            Map.of(
                "name",
                "Kim Signer",
                "email",
                "kim@signer.example",
                "phone",
                "0491 570 157",
                "authority",
                "PARENT")));
  }

  @SafeVarargs
  @SuppressWarnings("varargs")
  private static Map<String, Object> asking(Map<String, Object>... oldPractices) {
    return with(form(), "oldPractices", List.of(oldPractices));
  }

  private static List<String> wrongIn(Response answer) {
    answer
        .then()
        .statusCode(422)
        .contentType("application/problem+json")
        .body("code", equalTo("public-form-wrong"));
    return answer.jsonPath().<Map<String, Object>>getList("wrong").stream()
        .map(one ->
            one.get("field")
                + " "
                + one.get("fault")
                + (one.get("place") != null ? " " + one.get("place") : ""))
        .toList();
  }

  private static Response ready(Response answer) {
    answer.then().statusCode(200);
    return answer;
  }

  private static List<String> practicesIn(Response answer) {
    return ready(answer).jsonPath().<String>getList("oldPractices").stream()
        .map(text -> text.substring(text.indexOf(" will ask ") + 10, text.indexOf(" for a copy")))
        .toList();
  }

  private static List<String> takenAs(Response answer) {
    return ready(answer).jsonPath().getList("takenAs");
  }

  /** Everything that a browser gets, byte for byte. */
  private static String everythingIn(Response answer) {
    var all = new StringBuilder(answer.statusLine()).append('\n');
    answer.getHeaders().asList().stream()
        .filter(header -> !header.getName().equalsIgnoreCase("Date"))
        .forEach(header -> all.append(header).append('\n'));
    return all.append(answer.asString()).toString();
  }

  // SEARCH

  @Test
  void onlyThoseWithAConfirmedAddressAndWithoutADecisionAreFound() {
    confirmed("Kingfisher Medical", "Dubbo");
    entry("Kingfisher Unconfirmed", "Dubbo");
    set(confirmed("Kingfisher Waiting", "Dubbo"), "needs_approval = true");
    set(confirmed("Kingfisher Rejected", "Dubbo"), "needs_approval = true, is_rejected = true");
    set(
        confirmed("Kingfisher Merged", "Dubbo"),
        "needs_approval = true, same_as = '%s'".formatted(both.one().directoryEntry()));
    // All there is: no ID, phone number, address, and nothing that says who knows it.
    assertThat(found("kingfisher")).containsExactly(shown("Kingfisher Medical", "Dubbo"));
    assertThat(search("kingfisher").getHeader("Cache-Control")).contains("no-store");
  }

  /** An address that came back was confirmed once all the same. */
  @Test
  void anAddressWithAProblemStaysConfirmedOnce() {
    var id = confirmed("Kingfisher Medical", "Dubbo");
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.directory_address SET problem = 'RETURNED' WHERE entry_id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(id));
    assertThat(found("kingfisher")).hasSize(1);
  }

  /** SEARCH_LESS: nothing, no error, and it doesn't count. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "  ",
        "Ki",
        "K i",
        "ki 2000",
        "a b c",
        "a a a",
        "k i n g",
        "Ki fi-sh me",
        "0255507700",
        "(02) 5550 7700",
        "+61 2 5550 7700",
        "77 00",
        "%%%",
        "___"
      })
  void noWordWithThreeLettersFindsNothing(String typed) {
    confirmed("Kingfisher 2000", "Dubbo");
    assertThat(found(typed)).isEmpty();
    assertThat(helper.asAdministrator("SELECT 1 FROM core.page_search_count")).isEmpty();
  }

  @Test
  void aTextThatIsTooLongFindsNothingAndDoesNotCount() {
    confirmed("Kingfisher Medical", "Dubbo");
    assertThat(found("kingfisher" + "s".repeat(200))).isEmpty();
    assertThat(helper.asAdministrator("SELECT 1 FROM core.page_search_count")).isEmpty();
    assertThat(found("' OR true --")).isEmpty();
  }

  /** O'Brien and Zoë are one word each, as they are for the page. */
  @ParameterizedTest
  @ValueSource(strings = {"o'b rëd", "rëd", "rëd", "r3d1e"})
  void anAccentOrAnApostropheEndsNoWord(String typed) {
    found(typed);
    assertThat(searches("BROWSER")).isEqualTo("1");
  }

  /** They only say what comes first, because they fit nearly everything. */
  @Test
  void shorterWordsBesideALongerOneOnlyOrderTheAnswer() {
    for (var number = 0; number < 11; number++) {
      confirmed("Aa Kingfisher " + (char) ('a' + number), "Dubbo");
    }
    confirmed("Zz Kingfisher", "Dubbo");
    assertThat(found("zz kingfisher")).hasSize(10).contains(shown("Zz Kingfisher", "Dubbo"));
    assertThat(found("qq kingfisher")).hasSize(10);
    // However many there are, the longer one is never left out.
    assertThat(found("a b c d e f g h i j kookaburra")).isEmpty();
    // So the index has the same work as without them.
    assertThat(conditionsOf("zz x kingfisher")).isEqualTo(conditionsOf("kingfisher"));
  }

  /** What the database is asked to compare with each entry. */
  private String conditionsOf(String text) {
    var statements = new ArrayList<String>();
    var token = token();
    var visit = pages.find(both.one().publicPage(), token).orElseThrow();
    asked(recordingIn(statements), true)
        .directory()
        .search(visit, token, text, InetAddress.getLoopbackAddress())
        .orElseThrow();
    var search = statements.stream().filter(one -> one.contains("word_similarity(")).toList();
    assertThat(search).hasSize(1);
    return search.getFirst().substring(search.getFirst().indexOf(" WHERE "));
  }

  private String token() {
    return cookie.substring(cookie.lastIndexOf('.') + 1);
  }

  @Test
  void aPhoneNumberNeverFindsAnything() {
    confirmed("Kingfisher Medical", "Dubbo");
    var phone =
        helper
            .asAdministrator(
                "SELECT phone FROM transfers.directory_entry WHERE name = 'Kingfisher Medical'")
            .getFirst();
    for (var typed : List.of(phone, "tel " + phone, "medical " + phone, "abc " + phone)) {
      assertThat(found(typed)).as(typed).isEmpty();
    }
  }

  @Test
  void theSuburbTheStateAndASmallMistakeFindItToo() {
    confirmed("Kingfisher Medical", "Dubbo");
    for (var typed :
        List.of("kin", "DUBBO", "dubbo nsw", "kingfihser", "Kingfisher medical dubbo")) {
      assertThat(found(typed)).as(typed).contains(shown("Kingfisher Medical", "Dubbo"));
    }
    assertThat(found("kookaburra")).isEmpty();
  }

  @Test
  void atMostTenByNameAndThenBySuburb() {
    for (var number = 11; number > 0; number--) {
      confirmed("Kingfisher Practice " + (char) ('a' + number), "Dubbo");
    }
    confirmed("Kingfisher Practice b", "Cobar");
    assertThat(search("kingfisher").jsonPath().getBoolean("hasMore")).isTrue();
    assertThat(search("cobar").jsonPath().getBoolean("hasMore")).isFalse();
    var found = found("kingfisher");
    assertThat(found).hasSize(10);
    assertThat(found.subList(0, 3))
        .containsExactly(
            shown("Kingfisher Practice b", "Cobar"),
            shown("Kingfisher Practice b", "Dubbo"),
            shown("Kingfisher Practice c", "Dubbo"));
  }

  /** The better ones aren't pushed out by those that only look a little like it. */
  @Test
  void whatFitsBestIsAmongTheTen() {
    for (var number = 0; number < 12; number++) {
      confirmed("Aa Kingfishes " + (char) ('a' + number), "Dubbo");
    }
    confirmed("Zz Kingfisher", "Dubbo");
    assertThat(found("kingfisher")).hasSize(10).last().isEqualTo(shown("Zz Kingfisher", "Dubbo"));
  }

  @Test
  void twoWithTheSameWordsAreOneLine() {
    confirmed("Kingfisher Medical", "Dubbo");
    confirmed("Kingfisher Medical", "Dubbo");
    assertThat(found("kingfisher")).containsExactly(shown("Kingfisher Medical", "Dubbo"));
  }

  // COPYING, SEARCH_LIMIT

  private void alreadySearched(String counted, int times) {
    assertThat(
            helper.asAdministrator(
                "UPDATE core.page_search_count SET searches = %d WHERE counted = '%s' RETURNING 1"
                    .formatted(times, counted)))
        .hasSize(1);
  }

  private String searches(String counted) {
    return String.join(
        " ",
        helper.asAdministrator(
            "SELECT searches FROM core.page_search_count WHERE counted = '%s' ORDER BY 1"
                .formatted(counted)));
  }

  private static void assertLimit(Response answer) {
    answer.then().statusCode(429).body("code", equalTo("page-search-limit"));
  }

  @Test
  void theHundredAndFirstSearchOfABrowserIsRefusedForTheRestOfTheHour() {
    confirmed("Kingfisher Medical", "Dubbo");
    found("kingfisher");
    clock.forward(Duration.ofMinutes(10));
    alreadySearched("BROWSER", 99);
    assertThat(found("kingfisher")).hasSize(1);
    assertLimit(search("kingfisher"));
    assertLimit(search("nothing like it"));
    // It didn't count for the others on the same connection, and not for the browser either.
    assertThat(searches("BROWSER") + " " + searches("NETWORK")).isEqualTo("100 2");
    // The form goes on.
    ready(check(form()));
    // Another browser on the same connection, too.
    var mine = cookie;
    cookie = practices.openPage(both.one());
    assertThat(found("kingfisher")).hasSize(1);
    cookie = mine;
    clock.forward(Duration.ofMinutes(20));
    ready(check(form()));
    clock.forward(Duration.ofMinutes(20));
    assertLimit(search("kingfisher"));
  }

  @Test
  void theNextHourBeginsAgain() {
    found("kingfisher");
    alreadySearched("BROWSER", 500);
    alreadySearched("NETWORK", 5000);
    clock.forward(Duration.ofMinutes(25));
    ready(check(form()));
    clock.forward(Duration.ofMinutes(25));
    assertLimit(search("kingfisher"));
    clock.forward(Duration.ofMinutes(10));
    // By then it is another visit in any case, so the browser is another one.
    cookie = practices.openPage(both.one());
    assertThat(found("kingfisher")).isEmpty();
    assertThat(searches("NETWORK")).isEqualTo("1");
  }

  /** Whoever throws the cookie away for each search is still on the same connection. */
  @Test
  void aConnectionHasALimitOfItsOwnOverAllPages() {
    found("kingfisher");
    alreadySearched("NETWORK", 1000);
    cookie = practices.openPage(both.one());
    assertLimit(search("kingfisher"));
    var other = practices.openPage(both.other());
    assertLimit(send(both.other().publicPage(), "search", other, Map.of("text", "kingfisher")));
    // None of these browsers used up anything.
    assertThat(searches("BROWSER") + " " + searches("NETWORK")).isEqualTo("1 1000");
    ready(check(form()));
    network = helper.otherAddress();
    assertThat(found("kingfisher")).isEmpty();
    assertThat(searches("WIDE_NETWORK")).isEmpty();
  }

  /** One customer can have all the networks of IPv6 that begin with the same 48 bits. */
  @Test
  void aWideNetworkHasALimitOfItsOwn() {
    network = "2001:db8:1:1::1";
    found("kingfisher");
    network = "2001:db8:1:2::1";
    found("kingfisher");
    assertThat(searches("NETWORK") + " | " + searches("WIDE_NETWORK")).isEqualTo("1 1 | 2");
    alreadySearched("WIDE_NETWORK", 4999);
    network = "2001:db8:1:3::1";
    found("kingfisher");
    for (var number = 4; number < 8; number++) {
      network = "2001:db8:1:%d::1".formatted(number);
      cookie = practices.openPage(both.one());
      assertLimit(search("kingfisher"));
    }
    // What was refused used up none of the three.
    assertThat(searches("BROWSER") + " | " + searches("NETWORK") + " | " + searches("WIDE_NETWORK"))
        .isEqualTo("3 | 1 1 1 | 5000");
    network = "2001:db8:2:1::1";
    assertThat(found("kingfisher")).isEmpty();
  }

  /** Comparing says whether the Directory has it, so it counts as the search does. */
  @Test
  void eachChosenOneInAFormCountsAsASearch() {
    confirmed("Kingfisher Medical", "Dubbo");
    var chosen = practice("Kingfisher Medical", "Dubbo", "NSW");
    var invented = practice("Invented Medical", "Dubbo", "NSW");
    var form = asking(chosen, invented, practice("Hill Rooms", "Dubbo", null));
    assertThat(takenAs(check(form))).containsExactly("LISTED", "TYPED", "TYPED");
    assertThat(searches("BROWSER") + " " + searches("NETWORK")).isEqualTo("2 2");
    alreadySearched("BROWSER", 98);
    assertThat(takenAs(check(form))).containsExactly("LISTED", "TYPED", "TYPED");
    // Nobody loses the form. But nothing is compared any more, so nothing can be learnt.
    var after = check(form);
    assertThat(takenAs(after)).containsExactly("TYPED", "TYPED", "TYPED");
    assertThat(practicesIn(after))
        .containsExactly(
            "Kingfisher Medical in Dubbo", "Invented Medical in Dubbo", "Hill Rooms in Dubbo");
    assertThat(searches("BROWSER")).isEqualTo("100");
    // One that is only typed is never compared.
    ready(check(form()));
    assertThat(searches("BROWSER")).isEqualTo("100");
  }

  /** So a search that takes too long isn't free, and can't be tried without end. */
  @Test
  void aSearchThatTakesTooLongCounts() throws SQLException {
    helper.whileHeld(
        "LOCK TABLE transfers.directory_entry IN ACCESS EXCLUSIVE MODE",
        () ->
            search("kingfisher")
                .then()
                .statusCode(503)
                .body("code", equalTo("temporarily-unavailable")));
    assertThat(searches("BROWSER") + " " + searches("NETWORK")).isEqualTo("1 1");
    assertThat(found("kingfisher")).isEmpty();
  }

  /** Strangers with slow searches never take the connections of everybody else. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void manySlowSearchesLeaveTheDatabaseToTheOthers(boolean isOneBrowser) throws Exception {
    var session = practices.sessionOf(practices.person(both.one(), "PRACTICE_ADMIN"));
    var mine = cookie;
    var cookies = new ArrayList<String>();
    for (var number = 0; number < 30; number++) {
      cookies.add(isOneBrowser ? mine : practices.openPage(both.one()));
    }
    var running = new ArrayList<Future<Integer>>();
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      helper.whileHeld(
          "LOCK TABLE transfers.directory_entry IN ACCESS EXCLUSIVE MODE",
          () -> {
            for (var one : cookies) {
              running.add(
                  callers.submit(() ->
                      send(both.one().publicPage(), "search", one, Map.of("text", "kingfisher"))
                          .statusCode()));
            }
            waitUntil(() -> waiting() == PublicPages.AT_ONCE);
            getIn(session, "/api/staff/practices/%s/public-page".formatted(both.one().id()))
                .then()
                .statusCode(200);
            // All the others were told to try again, and still no more than these four wait.
            waitUntil(
                () -> running.stream().filter(Future::isDone).count() >= 30 - PublicPages.AT_ONCE);
            assertThat(waiting()).isLessThanOrEqualTo(PublicPages.AT_ONCE);
          });
    }
    var answers = new ArrayList<Integer>();
    for (var one : running) {
      answers.add(one.get());
    }
    assertThat(answers).containsOnly(200, 503);
    assertThat(answers.stream().filter(status -> status == 503).count())
        .isGreaterThanOrEqualTo(30 - PublicPages.AT_ONCE);
    // Only those that had a place were counted.
    assertThat(searches("NETWORK")).isEqualTo("" + PublicPages.AT_ONCE);
    // And each place was given back.
    for (var number = 0; number <= PublicPages.AT_ONCE; number++) {
      assertThat(found("kingfisher")).isEmpty();
    }
  }

  /** Whoever had no place can try again, and it costs them nothing. */
  @Test
  void withoutAPlaceNothingIsCounted() throws Exception {
    confirmed("Kingfisher Medical", "Dubbo");
    var form = asking(practice("Kingfisher Medical", "Dubbo", "NSW"));
    var taken = new CountDownLatch(PublicPages.AT_ONCE);
    var end = new CountDownLatch(1);
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      try {
        for (var number = 0; number < PublicPages.AT_ONCE; number++) {
          callers.submit(() ->
              pages.withPlace(() -> {
                taken.countDown();
                try {
                  return end.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                  throw new IllegalStateException(e);
                }
              }));
        }
        assertThat(taken.await(20, TimeUnit.SECONDS)).isTrue();
        for (var answer : List.of(search("kingfisher"), check(form))) {
          answer.then().statusCode(503).body("code", equalTo("temporarily-unavailable"));
        }
      } finally {
        end.countDown();
      }
    }
    assertThat(helper.asAdministrator("SELECT 1 FROM core.page_search_count")).isEmpty();
    assertThat(takenAs(check(form))).containsExactly("LISTED");
  }

  private int waiting() {
    return Integer.parseInt(
        helper.asAdministrator("SELECT count(*) FROM pg_locks WHERE NOT granted").getFirst());
  }

  private static void waitUntil(BooleanSupplier isSo) {
    var end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (!isSo.getAsBoolean()) {
      assertThat(System.nanoTime()).as("Nothing happened for 20 seconds").isLessThan(end);
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  @Test
  void aPlaceIsGivenBackAfterEachError() {
    for (var number = 0; number <= PublicPages.AT_ONCE; number++) {
      assertThatThrownBy(() ->
              pages.withPlace(() -> {
                throw new IllegalStateException("Invented");
              }))
          .hasMessage("Invented");
    }
    assertThat(pages.withPlace(() -> "free")).isEqualTo("free");
  }

  @Test
  void theSuperAdminChangesBothLimits() {
    helper.asAdministrator(
        """
        INSERT INTO core.setting VALUES ('page.searches-per-browser-per-hour', 30),
          ('page.searches-per-network-per-hour', 300)\
        """);
    found("kingfisher");
    alreadySearched("BROWSER", 30);
    assertLimit(search("kingfisher"));
    alreadySearched("BROWSER", 1);
    alreadySearched("NETWORK", 300);
    assertLimit(search("kingfisher"));
  }

  /** Both wait for the same row, and only one of them gets what is left. */
  @Test
  void twoAtOnceNeverGetMoreThanTheLimit() throws Exception {
    found("kingfisher");
    alreadySearched("BROWSER", 99);
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.page_search_count WHERE counted = 'BROWSER' FOR UPDATE",
            () -> search("kingfisher").statusCode(),
            () -> search("kingfisher").statusCode());
    assertThat(List.of(answers.get(0).get(), answers.get(1).get()))
        .containsExactlyInAnyOrder(200, 429);
  }

  /** A new secret for the same visit, such as in a second window, is no way round the limit. */
  @Test
  void openingThePageAgainCountsForTheSameBrowser() {
    found("kingfisher");
    alreadySearched("BROWSER", 100);
    var again =
        on(VISITOR_HOST)
            .header("Origin", VISITOR_ORIGIN)
            .header("Cookie", cookie)
            .contentType("application/json")
            .body(Map.of("address", TwoPractices.pageAddressOf(both.one())))
            .post("/api/visitor/public-pages/open");
    var set = again.getHeader("Set-Cookie");
    assertThat(set).isNotNull();
    cookie = set.substring(0, set.indexOf(';'));
    remember(cookie.substring(cookie.lastIndexOf('.') + 1));
    assertLimit(search("kingfisher"));
  }

  @Test
  void onlyHashesAreCountedAndTheCleanUpTakesThemAway() throws SQLException {
    found("kingfisher");
    assertThat(
            helper.asAdministrator(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_name = 'page_search_count' ORDER BY 1\
                """))
        .containsExactly("counted", "key_hash", "searches", "started_at");
    for (var text : List.of(network, "kingfisher")) {
      assertThat(helper.placesOf(text)).as(text).isEmpty();
    }
    clock.forward(Duration.ofMinutes(59));
    cleanUpNow();
    assertThat(searches("BROWSER") + searches("NETWORK")).isEqualTo("11");
    clock.forward(Duration.ofMinutes(1));
    // It waits for nobody who searches at this moment.
    helper.whileHeld(
        "SELECT 1 FROM core.page_search_count WHERE counted = 'NETWORK' FOR UPDATE",
        this::cleanUpNow);
    assertThat(searches("BROWSER") + searches("NETWORK")).isEqualTo("1");
    cleanUpNow();
    assertThat(searches("BROWSER") + searches("NETWORK")).isEmpty();
  }

  private void cleanUpNow() {
    helper.asAdministrator(
        "UPDATE core.job SET done_at = NULL, due_at = '%s' WHERE type = 'CLEAN_UP'"
            .formatted(clock.instant()));
    cleanUp.runDue();
  }

  // SELF, OTHER, CHILD

  @Test
  void forOneselfTheFormSaysWhatWasTyped() {
    var typed = with(with(form(), "phone", "0491 570 006"), "previousName", " Zo\u00eb   Before ");
    var answer = ready(check(typed));
    answer
        .then()
        .body("isUnder18", equalTo(false))
        .body("name", equalTo("Zo\u00eb Invented"))
        .body("born", equalTo("23 April 1961"))
        .body("details.label", equalTo(labels("Name", "Previous name", "Date of birth")))
        .body("details[1].value", equalTo("Zo\u00eb Before"))
        .body("details[3].value", equalTo("0491 570 006"))
        .body("details[4].value", equalTo("zoe@patient.example"))
        .body("who", nullValue())
        .body("know.size()", equalTo(3))
        // What the practice learns, what it may cost, and who else has the records.
        .body("oldPractices[0]", containsString("will see the details on this form"))
        .body("oldPractices[0]", containsString("also the contact details"))
        .body("oldPractices[0]", containsString("may charge a fee for the copy"))
        .body("know[0]", startsWith("The records are sent through FilesAcross."))
        .body("know[1]", equalTo("FilesAcross never asks you for money."))
        .body("know[2]", startsWith("You can change your mind until the records have been sent."));
    assertThat(answer.jsonPath().getMap("$"))
        .doesNotContainKeys("form", "version", "visit")
        .containsKeys("fingerprint", "agreement", "question", "yes", "ownSignature");
    assertThat(answer.jsonPath().getString("intro"))
        .startsWith(both.one().name() + " would like to have a copy");
    // The name that was checked last, whatever the practice calls itself now.
    helper.asAdministrator("UPDATE core.practice SET name = 'Renamed Practice'");
    assertThat(ready(check(typed)).asString()).isEqualTo(answer.asString());
  }

  private static List<String> labels(String... first) {
    return Stream.concat(Stream.of(first), Stream.of("Phone", "Email")).toList();
  }

  @Test
  void aHelperIsOnTheForm() {
    ready(check(with(form(), "helper", "Kim Helper")))
        .then()
        .body(
            "who.text",
            equalTo(
                "Kim Helper is helping Zo\u00eb Invented with this form. Zo\u00eb Invented signs it."));
    assertThat(wrongIn(check(with(form(), "helper", "")))).containsExactly("HELPER MISSING");
    check(with(forSomeoneElse(), "helper", "Kim Helper")).then().statusCode(400);
  }

  @Test
  void forSomeoneElseBothAreOnTheForm() {
    ready(check(forSomeoneElse()))
        .then()
        .body("who.text", equalTo("Kim Signer signs this form for Zo\u00eb Invented, as a parent."))
        .body("who.details.value", equalTo(signer("Parent")));
    var other = new HashMap<>(signerOf(forSomeoneElse()));
    other.put("authority", "OTHER");
    other.put("words", "Aunt who cares for her");
    ready(check(with(forSomeoneElse(), "signer", other)))
        .then()
        .body(
            "who.details.value",
            equalTo(signer("Other, in their own words: Aunt who cares for her")));
    // One of the two is enough for the Patient, but whoever is at the page needs an email address.
    ready(check(with(with(forSomeoneElse(), "email", null), "phone", "0491570006")));
  }

  /** Whoever is at the page gets the code there later, so a phone number isn't enough. */
  @Test
  void whoeverSignsForSomebodyNeedsAnEmailAddress() {
    for (var email : new String[] {null, "", "  "}) {
      assertThat(wrongIn(check(withSigner("email", email))))
          .containsExactly("SIGNER_EMAIL MISSING");
    }
  }

  private static Map<String, Object> withSigner(String field, Object value) {
    return with(forSomeoneElse(), "signer", with(signerOf(forSomeoneElse()), field, value));
  }

  /** Others read these words too, as if they came from the practice. */
  @ParameterizedTest
  @CsvSource({
    "'', MISSING",
    "'-', MISSING",
    "Card 4912 3456 78, LIKE_NUMBER",
    "See invented.example, LIKE_ADDRESS",
    "Aunt: call me, OTHER_SIGNS",
    "Please pay today. Then call us, LIKE_SENTENCE"
  })
  void theWordsForAnotherReasonAreCheckedLikeAName(String words, String fault) {
    var form = withSigner("authority", "OTHER");
    form = with(form, "signer", with(signerOf(form), "words", words));
    assertThat(wrongIn(check(form))).containsExactly("AUTHORITY_WORDS " + fault);
  }

  @Test
  void aReasonIsNeededAndNeverTooLong() {
    assertThat(wrongIn(check(withSigner("authority", null)))).containsExactly("AUTHORITY MISSING");
    var form = withSigner("authority", "OTHER");
    for (var length : List.of(200, 201)) {
      var answer = check(with(form, "signer", with(signerOf(form), "words", "x".repeat(length))));
      if (length == 200) {
        ready(answer);
      } else {
        assertThat(wrongIn(answer)).containsExactly("AUTHORITY_WORDS TOO_LONG");
      }
    }
  }

  private static List<String> signer(String authority) {
    return List.of("Kim Signer", authority, "0491 570 157", "kim@signer.example");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> signerOf(Map<String, Object> form) {
    return (Map<String, Object>) form.get("signer");
  }

  /** Nobody is stopped. Staff see it later. */
  @Test
  void aChildCanFillItInAlone() {
    ready(check(with(form(), "dateOfBirth", "1/2/2015")))
        .then()
        .body("isUnder18", equalTo(true))
        .body("know.size()", equalTo(4));
  }

  // WRONG, NAME_IS_TEXT

  @Test
  void everythingThatIsWrongIsSaidAtOnceInTheOrderOfThePage() {
    assertThat(wrongIn(check(Map.of("form", FORM, "oldPractices", List.of()))))
        .containsExactly(
            "NAME MISSING", "DATE_OF_BIRTH MISSING", "EMAIL MISSING", "OLD_PRACTICES MISSING");
    var signer = Map.of("name", "kim@signer", "email", "kim", "phone", "12", "authority", "OTHER");
    var all =
        Map.of(
            "form",
            FORM,
            "name",
            "See invented.example",
            "dateOfBirth",
            "31/2/1961",
            "previousName",
            "Number 4912 3456",
            "signer",
            signer,
            "oldPractices",
            List.of(
                practice("", "Dubbo", null),
                practice("Good Rooms", "https://x", null),
                practice("good  ROOMS", "Dubbo", null),
                practice("Good rooms", "dubbo", null)));
    var answer = check(all);
    assertThat(wrongIn(answer))
        .containsExactly(
            "NAME LIKE_ADDRESS",
            "DATE_OF_BIRTH WRONG",
            "PREVIOUS_NAME LIKE_NUMBER",
            "CONTACT MISSING",
            "SIGNER_NAME OTHER_SIGNS",
            "SIGNER_EMAIL WRONG",
            "SIGNER_PHONE WRONG",
            "AUTHORITY_WORDS MISSING",
            "OLD_PRACTICE TWICE 3",
            "OLD_PRACTICE_NAME MISSING 0",
            "OLD_PRACTICE_SUBURB OTHER_SIGNS 1");
    // Never with what was typed.
    for (var typed : List.of("invented", "4912", "1961", "kim", "Dubbo", "Good")) {
      assertThat(answer.asString()).doesNotContainIgnoringCase(typed);
    }
  }

  @ParameterizedTest
  @CsvSource({
    "dateOfBirth, 1/1/2150, DATE_OF_BIRTH IN_FUTURE",
    "dateOfBirth, 1/1/1850, DATE_OF_BIRTH WRONG",
    "email, zoe, EMAIL WRONG",
    "email, '  ', EMAIL MISSING",
    "phone, 12345, PHONE WRONG",
    "name, '-', NAME MISSING",
    "name, 'Please pay today. Then call us', NAME LIKE_SENTENCE",
    "previousName, 'a@b', PREVIOUS_NAME OTHER_SIGNS"
  })
  void eachMistakeHasItsField(String field, String typed, String wrong) {
    assertThat(wrongIn(check(with(form(), field, typed)))).containsExactly(wrong);
  }

  @Test
  void aNameThatIsTooLongIsRefusedEverywhere() {
    var name = "x".repeat(201);
    var signer = new HashMap<>(signerOf(forSomeoneElse()));
    signer.put("name", name);
    var all =
        with(with(with(forSomeoneElse(), "name", name), "previousName", name), "signer", signer);
    assertThat(wrongIn(check(with(all, "oldPractices", List.of(practice(name, name, "NSW"))))))
        .containsExactly(
            "NAME TOO_LONG",
            "PREVIOUS_NAME TOO_LONG",
            "SIGNER_NAME TOO_LONG",
            "OLD_PRACTICE_NAME TOO_LONG 0",
            "OLD_PRACTICE_SUBURB TOO_LONG 0");
  }

  /** Only signs say that there is no previous name, but not as many as that. */
  @Test
  void aPreviousNameOfSignsOnlyCanBeTooLongToo() {
    ready(check(with(form(), "previousName", "-".repeat(200))));
    assertThat(wrongIn(check(with(form(), "previousName", "-".repeat(201)))))
        .containsExactly("PREVIOUS_NAME TOO_LONG");
  }

  /** What can't be read is refused without a word of it. */
  @Test
  void whatCanNotBeReadIsNeverRepeated() {
    for (var body :
        List.of(
            "{\"form\": \"Secretname\"}",
            "{\"name\": \"Secretname\", ",
            "{\"form\": \"%s\", \"oldPractices\": [null], \"name\": \"Secretname\"}"
                .formatted(FORM),
            "{\"form\": \"%s\", \"oldPractices\": [{\"state\": \"Secretname\"}]}".formatted(FORM),
            "{\"oldPractices\": [], \"name\": \"Secretname\"}",
            "{\"form\": \"%s\", \"name\": \"Secretname\"}".formatted(FORM),
            // Nested too deep, and a number that is too long. Quarkus answers both by itself. A
            // field that we know would be refused at its first bracket, before it is too deep.
            "{\"name\": \"Secretname\", \"more\": " + "[".repeat(2_000) + "]".repeat(2_000) + "}",
            "{\"name\": \"Secretname\", \"phone\": " + "1".repeat(2_000) + "}")) {
      var logged = new Logged();
      var answer = logged.during(() -> send(both.one().publicPage(), "form", cookie, body));
      answer.then().statusCode(400).body("code", equalTo("bad-request"));
      // Nobody has to look at it, so there is no trace either.
      assertThat(logged.lines()).noneMatch(line -> line.contains("\tat "));
      assertThat(answer.asString()).doesNotContain("Secretname");
    }
    send(both.one().publicPage(), "search", cookie, "{}").then().statusCode(400);
  }

  // NOT_LISTED, ALIKE_TYPED, SAME_TWICE, TEN

  @Test
  void aChosenOneHasItsStateAndATypedOneStaysAsItWasTyped() {
    var id = confirmed("Kingfisher Medical", "Dubbo");
    var answer =
        check(
            asking(
                practice("Kingfisher Medical", "Dubbo", "NSW"),
                // The same words, but nobody chose it, so nothing connects the two.
                practice("Kingfisher Medical", "Dubbo", null),
                practice("  mY   old  ROOMS ", "the  Hill", null)));
    assertThat(practicesIn(answer))
        .containsExactly(
            "Kingfisher Medical in Dubbo, NSW,",
            "Kingfisher Medical in Dubbo",
            "mY old ROOMS in the Hill");
    assertThat(takenAs(answer)).containsExactly("LISTED", "TYPED", "TYPED");
    assertThat(answer.asString()).doesNotContain(id.toString());
  }

  /** The file of the form names each Old Practice by an ID, so no two can have the same one. */
  @Test
  void onlyAChosenOneHasTheIdOfTheEntry() {
    var id = confirmed("Kingfisher Medical", "Dubbo");
    var person =
        typed(
            "Zoe",
            "zoe@patient.example",
            WhoSigns.Typed.NOTHING,
            new PublicForms.TypedPractice("Kingfisher Medical", "Dubbo", AustralianState.NSW),
            new PublicForms.TypedPractice("Kingfisher Medical", "Dubbo", null),
            new PublicForms.TypedPractice("Hill Rooms", "Orange", null));
    var ids = idsIn(person);
    assertThat(ids).hasSize(3).doesNotHaveDuplicates().startsWith(id);
    assertThat(idsIn(person)).isEqualTo(ids);
  }

  private List<UUID> idsIn(PublicForms.Typed person) {
    var visit = pages.find(both.one().publicPage(), token()).orElseThrow();
    var answer =
        asked(dataSource, true)
            .forms()
            .check(visit, token(), person, InetAddress.getLoopbackAddress())
            .orElseThrow();
    return ((PublicForms.Answer.Ready) answer)
        .text().oldPractices().stream().map(FormText.Paragraph::entry).toList();
  }

  /** An entry that strangers can't find doesn't exist for them, whatever they send. */
  @Test
  void threeWordsThatTheSearchNeverGaveAreOnlyTyped() {
    entry("Kingfisher Unconfirmed", "Dubbo");
    confirmed("Kingfisher Medical", "Dubbo");
    assertThat(
            practicesIn(
                check(
                    asking(
                        practice("Kingfisher Unconfirmed", "Dubbo", "NSW"),
                        practice("Kingfisher Medical", "Dubbo", "VIC")))))
        .containsExactly("Kingfisher Unconfirmed in Dubbo", "Kingfisher Medical in Dubbo");
    assertThat(practicesIn(check(asking(practice("kingfisher medical", "Dubbo", "NSW")))))
        .containsExactly("kingfisher medical in Dubbo");
  }

  /** Nobody can tell which one is meant, so they stay words. */
  @Test
  void twoEntriesWithTheSameWordsGoOnAsTyped() {
    confirmed("Kingfisher/Hill: Rooms", "Dubbo");
    confirmed("Kingfisher/Hill: Rooms", "Dubbo");
    assertThat(practicesIn(check(asking(practice("Kingfisher/Hill: Rooms", "Dubbo", "NSW")))))
        .containsExactly("Kingfisher/Hill: Rooms in Dubbo");
    // With one of them, it is the entry, whose name Staff typed.
    confirmed("Heron/Hill: Rooms", "Dubbo");
    assertThat(practicesIn(check(asking(practice("Heron/Hill: Rooms", "Dubbo", "NSW")))))
        .containsExactly("Heron/Hill: Rooms in Dubbo, NSW,");
    // But nobody types such a name.
    assertThat(wrongIn(check(asking(practice("Heron/Hill: Rooms", "Dubbo", null)))))
        .containsExactly("OLD_PRACTICE_NAME OTHER_SIGNS 0");
  }

  @Test
  void theSameOneTwiceIsSaidAtTheSecondOne() {
    confirmed("Kingfisher Medical", "Dubbo");
    var chosen = practice("Kingfisher Medical", "Dubbo", "NSW");
    assertThat(wrongIn(check(asking(chosen, practice("Hill Rooms", "Dubbo", null), chosen))))
        .containsExactly("OLD_PRACTICE TWICE 2");
    assertThat(
            wrongIn(
                check(
                    asking(
                        practice("Hill Rooms", "Orange", null),
                        practice("hill  rooms", "ORANGE", null)))))
        .containsExactly("OLD_PRACTICE TWICE 1");
  }

  @Test
  void anEleventhIsRefusedBeforeAnythingIsCompared() {
    var many = new ArrayList<Map<String, Object>>();
    for (var number = 0; number < 10; number++) {
      many.add(practice("Rooms " + (char) ('a' + number), "Dubbo", null));
    }
    assertThat(practicesIn(check(with(form(), "oldPractices", many)))).hasSize(10);
    many.add(practice("", "", null));
    assertThat(wrongIn(check(with(form(), "oldPractices", many))))
        .containsExactly("OLD_PRACTICES TOO_MANY");
    for (var number = 0; number < 1_000; number++) {
      many.add(practice("x", "x", "NSW"));
    }
    assertThat(wrongIn(check(with(form(), "oldPractices", many))))
        .containsExactly("OLD_PRACTICES TOO_MANY");
  }

  // The fingerprint

  @Test
  void theSameDetailsAlwaysHaveTheSameFingerprint() {
    confirmed("Kingfisher Medical", "Dubbo");
    var typed =
        asking(
            practice("Hill Rooms", "Orange", null), practice("Kingfisher Medical", "Dubbo", "NSW"));
    var first = fingerprintOf(typed);
    assertThat(fingerprintOf(typed)).isEqualTo(first);
    // In another browser, too.
    cookie = practices.openPage(both.one());
    assertThat(fingerprintOf(typed)).isEqualTo(first);
    // Nothing else is the same form.
    assertThat(
            Stream.of(
                    typed,
                    with(typed, "form", UUID.randomUUID().toString()),
                    with(typed, "name", "Zoe Invented"),
                    with(typed, "phone", "0491570006"),
                    with(typed, "helper", "Kim Helper"),
                    with(
                        typed,
                        "oldPractices",
                        List.of(
                            practice("Kingfisher Medical", "Dubbo", "NSW"),
                            practice("Hill Rooms", "Orange", null))))
                .map(this::fingerprintOf)
                .toList())
        .doesNotHaveDuplicates();
  }

  private String fingerprintOf(Map<String, Object> typed) {
    return ready(check(typed)).jsonPath().getString("fingerprint");
  }

  // ROBOT_FORM, OFF_MEANWHILE

  /** Why it isn't available. */
  enum Reason {
    NO_COOKIE,
    OTHER_PAGE,
    INVENTED_PAGE,
    OFF,
    SUSPENDED,
    NO_NEW_REQUESTS,
    NEVER_CHECKED,
    OVER,
    /** Only by the longest time of a visit, whatever its own end says. */
    OPEN_FOR_TOO_LONG
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void bothAnswerLikeAnInventedAddress(Reason reason) {
    var invented =
        everythingIn(
            on(VISITOR_HOST)
                .header("Origin", VISITOR_ORIGIN)
                .contentType("application/json")
                .body(Map.of("address", "nobody-has-this-one"))
                .post("/api/visitor/public-pages/open"));
    var page = both.one().publicPage();
    var with = cookie;
    switch (reason) {
      case NO_COOKIE -> with = null;
      case OTHER_PAGE -> with = practices.openPage(both.other());
      case INVENTED_PAGE -> page = UUID.randomUUID();
      default -> end(reason);
    }
    for (var body : List.of(Map.of("text", "kingfisher"), Map.of("text", "ki"))) {
      assertThat(everythingIn(send(page, "search", with, body))).isEqualTo(invented);
    }
    for (var body : List.of(form(), Map.of("form", FORM, "oldPractices", List.of()))) {
      assertThat(everythingIn(send(page, "form", with, body))).isEqualTo(invented);
    }
    // Nothing was compared, so nothing was counted either.
    assertThat(helper.asAdministrator("SELECT 1 FROM core.page_search_count")).isEmpty();
  }

  /** What happens to a page that is open. */
  private void end(Reason reason) {
    switch (reason) {
      case OFF -> helper.asAdministrator("UPDATE core.public_page SET is_on = false");
      case SUSPENDED -> practices.suspend(both.one());
      case NO_NEW_REQUESTS -> practices.switchOff(both.one());
      case NEVER_CHECKED -> helper.asAdministrator("DELETE FROM core.practice_check");
      case OVER -> clock.forward(Duration.ofHours(25));
      case OPEN_FOR_TOO_LONG -> clock.forward(Duration.ofHours(2));
      default -> throw new IllegalArgumentException(reason.name());
    }
  }

  private record Asked(PublicPages pages, PublicDirectory directory, PublicForms forms) {}

  private Asked asked(DataSource source, boolean isOpen) {
    var transactions = new Transactions(source);
    var its =
        new PublicPages(transactions, new Gate(), () -> isOpen, bodies, new History(clock), clock);
    return new Asked(
        its,
        new PublicDirectory(its, new PageSearches(transactions, keys, clock)),
        new PublicForms(its, new PageSearches(transactions, keys, clock), new FormWords(), clock));
  }

  private static PublicForms.Typed typed(String name, String email) {
    return typed(
        name,
        email,
        WhoSigns.Typed.NOTHING,
        new PublicForms.TypedPractice("Hill Rooms", "Orange", null));
  }

  private static PublicForms.Typed typed(
      String name, String email, WhoSigns.Typed who, PublicForms.TypedPractice... oldPractices) {
    return new PublicForms.Typed(
        UUID.fromString(FORM), name, "23/4/1961", null, email, null, who, List.of(oldPractices));
  }

  /** As in production: a visit that was open when the server closed its pages gets nothing. */
  @Test
  void aServerWithoutPublicPagesChecksAndSearchesNothing() {
    var visit = pages.find(both.one().publicPage(), token()).orElseThrow();
    var closed = asked(dataSource, false);
    assertThat(closed.pages().find(both.one().publicPage(), token())).isEmpty();
    assertNothingFrom(closed, visit);
  }

  private void assertNothingFrom(Asked asked, PublicPages.Visit visit) {
    var here = InetAddress.getLoopbackAddress();
    var person = typed("Zoe", "zoe@patient.example");
    assertThat(asked.forms().check(visit, token(), person, here)).isEmpty();
    for (var text : List.of("kingfisher", "ki")) {
      assertThat(asked.directory().search(visit, token(), text, here)).as(text).isEmpty();
    }
  }

  /** The first question let it through, and the second one is asked with the work. */
  @ParameterizedTest
  @EnumSource(
      value = Reason.class,
      names = {"OFF", "SUSPENDED", "NO_NEW_REQUESTS", "NEVER_CHECKED", "OVER", "OPEN_FOR_TOO_LONG"})
  void whatEndsBetweenTheTwoQuestionsGetsNothing(Reason reason) {
    var visit = pages.find(both.one().publicPage(), token()).orElseThrow();
    end(reason);
    assertNothingFrom(asked(dataSource, true), visit);
  }

  /** Slow work never holds the visit, and nobody gets its answer when the visit ended meanwhile. */
  @Test
  void aVisitIsFreeDuringTheWorkAndAskedAgainAfterIt() {
    var visit = pages.find(both.one().publicPage(), token()).orElseThrow();
    var hold = "SELECT id FROM core.page_visit WHERE id = '%s' FOR UPDATE NOWAIT";
    assertThat(
            pages.use(
                visit,
                token(),
                Action.SEARCH_FROM_PUBLIC_PAGE,
                _ -> helper.asAdministrator(hold.formatted(visit.id()))))
        .hasValue(List.of(visit.id().toString()));
    // A second window gives the browser another token, and the visit goes on.
    assertThat(
            pages.use(
                visit,
                token(),
                Action.SEARCH_FROM_PUBLIC_PAGE,
                _ ->
                    helper.asAdministrator(
                        "UPDATE core.page_visit SET token_hash = sha256('other') WHERE id = '%s'"
                            .formatted(visit.id()))))
        .isPresent();
    cookie = practices.openPage(both.one());
    var next = pages.find(both.one().publicPage(), token()).orElseThrow();
    assertThat(
            pages.use(
                next,
                token(),
                Action.SEARCH_FROM_PUBLIC_PAGE,
                _ -> {
                  clock.forward(Duration.ofHours(2));
                  return "late";
                }))
        .isEmpty();
  }

  // KNOWN

  private record Known(String name, String email) {}

  private Known known(String sql) {
    var words = helper.asAdministrator(sql.formatted(both.one().id())).getFirst().split("\\|");
    return new Known(words[0], words[1]);
  }

  /** The Patient of a Request at this practice, whom the page must not recognise. */
  private Known patientHere() {
    helper.asAdministrator("UPDATE transfers.signing_pack SET patient_name = 'Invented Known'");
    return known(
        """
        SELECT patient_name || '|' || patient_email FROM transfers.signing_pack
        WHERE practice_id = '%s'\
        """);
  }

  private Known signerHere() {
    helper.asAdministrator("UPDATE transfers.signer SET name = 'Invented Signer'");
    return known("SELECT name || '|' || email FROM transfers.signer WHERE practice_id = '%s'");
  }

  /**
   * What is asked of the database, in this order, is the same for people with a Request here and
   * for anybody else. So the server doesn't even look.
   */
  @Test
  void nothingIsAskedAboutThePerson() {
    var patient = patientHere();
    var signer = signerHere();
    var visit = pages.find(both.one().publicPage(), token()).orElseThrow();
    var rooms = new PublicForms.TypedPractice("Hill Rooms", "Orange", null);
    var nobody = new Known("Zoe", "zoe@patient.example");
    for (var who : List.of("alone", "helper", "signer")) {
      var lists = new ArrayList<List<String>>();
      for (var isKnown : List.of(true, false)) {
        var other = isKnown ? signer : new Known("Kim Nobody", "kim@nobody.example");
        var typed =
            switch (who) {
              case "helper" -> new WhoSigns.Typed(other.name(), null);
              case "signer" ->
                  new WhoSigns.Typed(
                      null,
                      new WhoSigns.TypedSigner(
                          other.name(), other.email(), null, Authority.PARENT, null));
              default -> WhoSigns.Typed.NOTHING;
            };
        var person = isKnown ? patient : nobody;
        var statements = new ArrayList<String>();
        var answer =
            asked(recordingIn(statements), true)
                .forms()
                .check(
                    visit,
                    token(),
                    typed(person.name(), person.email(), typed, rooms),
                    InetAddress.getLoopbackAddress());
        assertThat(answer.orElseThrow()).isInstanceOf(PublicForms.Answer.Ready.class);
        lists.add(statements);
      }
      assertThat(lists.getFirst()).as(who).hasSizeGreaterThan(5).isEqualTo(lists.getLast());
      assertThat(String.join("\n", lists.getFirst()))
          .contains("core.page_visit")
          .doesNotContain(
              "signing_pack",
              "transfers.request",
              "transfers.signer",
              "core.person",
              "core.email",
              "INSERT",
              "DELETE");
    }
  }

  /** The same form, byte for byte, before and after the practice forgets these people. */
  @Test
  void nobodyLearnsFromTheAnswerThatSomebodyIsKnown() {
    var patient = patientHere();
    var signer = signerHere();
    var alone = with(with(form(), "name", patient.name()), "email", patient.email());
    var signs =
        with(
            alone,
            "signer",
            Map.of("name", signer.name(), "email", signer.email(), "authority", "PARENT"));
    var wrong = with(alone, "dateOfBirth", "31/2/1961");
    var forms = List.of(alone, with(alone, "helper", signer.name()), signs, wrong);
    var known = forms.stream().map(one -> everythingIn(check(one))).toList();
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack
          SET patient_name = 'Somebody Else', patient_email = id || '@other.example';
        UPDATE transfers.signer SET name = 'Another One', email = pack_id || '@another.example'\
        """);
    assertThat(forms.stream().map(one -> everythingIn(check(one))).toList()).isEqualTo(known);
  }

  /** So nobody adds such a question later without noticing it here. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "requests/PublicForms",
        "requests/StrangersName",
        "requests/NamedPractice",
        "directory/PublicDirectory",
        "directory/PublicEntry"
      })
  void theCodeOfStrangersReachesNoRequest(String file) throws IOException {
    assertThat(
            Files.readString(
                Path.of("../transfers/src/main/java/com/filesacross/transfers", file + ".java")))
        .doesNotContain(
            "PackRows", "RequestRows", "SigningPack", "SignerRows", "History", "prepareStatement");
  }

  private DataSource recordingIn(List<String> statements) {
    return wrapping(
        DataSource.class,
        dataSource,
        (_, result) ->
            result instanceof Connection connection
                ? wrapping(
                    Connection.class,
                    connection,
                    (call, answer) -> {
                      if (call.startsWith("prepare")) {
                        statements.add(call);
                      }
                      return answer instanceof Statement statement
                              && call.startsWith("createStatement")
                          ? wrapping(
                              Statement.class,
                              statement,
                              (inside, its) -> {
                                if (inside.startsWith("execute") || inside.startsWith("addBatch")) {
                                  statements.add(inside);
                                }
                                return its;
                              })
                          : answer;
                    })
                : result);
  }

  private static <T> T wrapping(
      Class<T> type, T real, java.util.function.BiFunction<String, Object, Object> after) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> {
              try {
                var first = arguments == null || arguments.length == 0 ? "" : arguments[0];
                return after.apply(method.getName() + " " + first, method.invoke(real, arguments));
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
            }));
  }

  // Nothing is kept

  /** Everything that the server logs, with each whole stack trace. */
  private static final class Logged extends Handler {
    private final List<String> lines = new ArrayList<>();

    @Override
    public synchronized void publish(LogRecord one) {
      var all = new StringWriter();
      all.append(one.getMessage());
      if (one.getParameters() != null) {
        all.append(' ').append(List.of(one.getParameters()).toString());
      }
      if (one.getThrown() != null) {
        one.getThrown().printStackTrace(new PrintWriter(all, true));
      }
      lines.add(all.toString());
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}

    <T> T during(Supplier<T> work) {
      Logger.getLogger("").addHandler(this);
      try {
        return work.get();
      } finally {
        Logger.getLogger("").removeHandler(this);
      }
    }

    synchronized List<String> lines() {
      return List.copyOf(lines);
    }
  }

  @Test
  void nothingThatWasTypedStandsAnywhereAfterTheWholeForm() {
    confirmed("Kingfisher Medical", "Dubbo");
    var typed =
        List.of(
            "Quillon",
            "Farrowby",
            "17/9/1938",
            "1938-09-17",
            "17 September 1938",
            "quillon@patient.example",
            "0491570313",
            "0491 570 313",
            "Wexcombe",
            "wexcombe@signer.example",
            "0491570737",
            "0491 570 737",
            "Auntlike",
            "Brindlewick",
            "Tarnmoor",
            "Searchedfor");
    typed.forEach(KnownSecrets::remember);
    var history = helper.history();
    var before = rows();
    var logged = new Logged();
    var answers =
        logged.during(() -> {
          // So it is sure that it hears what is logged, and the cause of an error too.
          Logger.getLogger("com.filesacross.invented")
              .log(Level.WARNING, "Marker", new IOException(new IOException("Its cause")));
          var form =
              Map.of(
                  "form", FORM,
                  "name", "Quillon Invented",
                  "dateOfBirth", "17/9/1938",
                  "previousName", "Farrowby",
                  "email", "quillon@patient.example",
                  "phone", "0491 570 313",
                  "signer",
                      Map.of(
                          "name", "Wexcombe Invented",
                          "email", "wexcombe@signer.example",
                          "phone", "0491570737",
                          "authority", "OTHER",
                          "words", "Auntlike"),
                  "oldPractices",
                      List.of(
                          practice("Brindlewick Rooms", "Tarnmoor", null),
                          practice("Kingfisher Medical", "Dubbo", "NSW")));
          var wrong = check(with(new HashMap<>(form), "email", "quillon@"));
          wrongIn(wrong);
          var unreadable = send(both.one().publicPage(), "form", cookie, "{\"name\": \"Quillon");
          unreadable.then().statusCode(400);
          return List.of(search("Searchedfor"), ready(check(form)), wrong, unreadable);
        });
    assertThat(logged.lines())
        .anyMatch(line -> line.contains("Marker") && line.contains("Its cause"));
    for (var word : typed) {
      assertThat(helper.placesOf(word)).as(word).isEmpty();
      assertThat(logged.lines()).as(word).noneMatch(line -> line.contains(word));
      for (var answer : answers) {
        assertThat(answer.getHeaders().asList())
            .as(word)
            .noneMatch(header -> header.toString().contains(word));
      }
    }
    for (var answer : answers) {
      assertThat(answer.getHeaders().hasHeaderWithName("Set-Cookie")).isFalse();
    }
    assertThat(helper.placesOf(FORM)).isEmpty();
    assertThat(helper.history()).isEqualTo(history);
    // The two rows that count the searches are all that is new.
    assertThat(rows()).isEqualTo(before + 2);
  }

  /** In all tables together. */
  private int rows() {
    return helper
        .asAdministrator(
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace
            WHERE relkind = 'r' AND nspname IN ('core', 'transfers')\
            """)
        .stream()
        .mapToInt(table ->
            Integer.parseInt(helper.asAdministrator("SELECT count(*) FROM " + table).getFirst()))
        .sum();
  }

  // Locks

  /** Neither waits for the other while the practice changes its settings. */
  @Test
  void aStrangerNeverWaitsForThePractice() throws SQLException {
    confirmed("Kingfisher Medical", "Dubbo");
    helper.whileHeld(
        "SELECT 1 FROM core.practice FOR NO KEY UPDATE",
        () -> {
          assertThat(found("kingfisher")).hasSize(1);
          ready(check(asking(practice("Kingfisher Medical", "Dubbo", "NSW"))));
        });
    helper.whileHeld(
        "LOCK TABLE transfers.signing_pack, transfers.request, core.person, core.history IN ACCESS"
            + " EXCLUSIVE MODE",
        () -> {
          assertThat(found("kingfisher")).hasSize(1);
          ready(check(asking(practice("Kingfisher Medical", "Dubbo", "NSW"))));
        });
  }

  /** Both count as doing something. */
  @Test
  void searchingAndCheckingKeepThePageOpen() {
    clock.forward(Duration.ofMinutes(20));
    found("kingfisher");
    clock.forward(Duration.ofMinutes(20));
    ready(check(form()));
    clock.forward(Duration.ofMinutes(15));
    found("ki");
    // But never for longer than a visit lasts.
    clock.forward(Duration.ofMinutes(5));
    search("kingfisher").then().statusCode(404);
  }
}
