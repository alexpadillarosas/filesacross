package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.practices.Suspensions;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ReferenceWork;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The Super Admin suspends a practice, or stops its new Requests, and lets it go on (Story 6.2).
 */
@ServerTest
class SuspensionTest {

  private static final String REASON = "An invented reason";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Suspensions suspensions;
  @Inject CleanUp cleanUp;
  @Inject EmailWorker emails;
  @Inject ReferenceWork references;

  private AuthenticatorApp app;
  private String superAdmin;
  private Both both;

  @BeforeEach
  void twoPractices() {
    helper.startEmptyLater();
    app = helper.account();
    both = practices.add();
    practices.nothingIsSigned();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    superAdmin = helper.signedIn(app);
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  // What the pages send

  private static String path(Practice practice, String what) {
    return "/api/staff/practices/" + practice.id() + "/" + what;
  }

  private Response suspend(Practice practice) {
    return postIn(superAdmin, path(practice, "suspend"), reason(practice, "SUSPENDED", REASON));
  }

  private Response stopNew(Practice practice) {
    return postIn(
        superAdmin,
        path(practice, "stop-new-requests"),
        reason(practice, "NO_NEW_REQUESTS", REASON));
  }

  /** From a page that shows everything as it is now. */
  private Map<String, Object> reason(Practice practice, String kind, String reason) {
    var form = new HashMap<String, Object>();
    form.put("reason", reason);
    helper
        .asAdministrator(
            """
            SELECT id FROM core.practice_stop WHERE practice_id = '%s' AND kind = '%s'
            ORDER BY started_at DESC, id DESC LIMIT 1\
            """
                .formatted(practice.id(), kind))
        .forEach(id -> form.put("seen", id));
    return form;
  }

  private Response end(Practice practice, String stop) {
    return postIn(
        superAdmin, path(practice, "suspend/end"), Map.of("stop", stop, "resetsDone", true));
  }

  private Response allowNew(Practice practice, String stop) {
    return postIn(superAdmin, path(practice, "stop-new-requests/end"), Map.of("stop", stop));
  }

  private static String newestIn(Response answer) {
    answer.then().statusCode(200);
    return answer.jsonPath().getString("stops[0].id");
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String stateOf(Practice practice) {
    return one(
        """
        SELECT concat_ws(' ', p.status, o.switched_on::text) FROM core.practice p
          JOIN core.practice_product o ON o.practice_id = p.id WHERE p.id = '%s'\
        """
            .formatted(practice.id()));
  }

  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE type LIKE 'PRACTICE_SUSP%' OR type LIKE 'NEW_REQUESTS%'
        ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  /** Everything that lets somebody in, or shows them something. */
  private String openOf(Practice practice) {
    return one(
        """
        SELECT concat_ws(' ',
          (SELECT count(*) FROM core.session WHERE practice_id = p.id),
          (SELECT count(*) FROM core.remembered_computer WHERE practice_id = p.id),
          (SELECT count(*) FROM core.link_visit WHERE practice_id = p.id),
          (SELECT count(*) FROM core.remembered_browser WHERE practice_id = p.id),
          (SELECT count(*) FROM core.access_code WHERE practice_id = p.id AND purpose = 'OPEN_LINK'
            AND ended_at IS NULL),
          (SELECT count(*) FROM core.access_grant WHERE practice_id = p.id
            AND purpose <> 'UPLOAD' AND ended_at IS NULL),
          (SELECT count(*) FROM core.visitor_session WHERE practice_id = p.id))
        FROM core.practice p WHERE p.id = '%s'\
        """
            .formatted(practice.id()));
  }

  private Response visitor(String path, Map<String, ?> body) {
    return onPage("/links" + path, body);
  }

  private Response onPage(String path, Map<String, ?> body) {
    return Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("X-Forwarded-For", helper.otherAddress())
        .header("Cookie", SignInHelper.LINK_BROWSER + "=" + "b".repeat(43))
        .contentType("application/json")
        .body(body)
        .post("/api/visitor" + path);
  }

  private Response openLink(Practice practice) {
    return visitor("/open", Map.of("token", practices.linkTokenOf(practice), "reopen", true));
  }

  private Response askForCode(Practice practice) {
    return visitor(
        "/" + practice.link() + "/code",
        Map.of("token", practices.linkTokenOf(practice), "codesSent", 0));
  }

  private record Opened(String session, String visitor, String linkCookie) {}

  /**
   * Staff signed in, the link of a sent Request open, a code on its way, and a form on a tablet.
   */
  private Opened everythingOpen(Practice practice) {
    var link = practices.openLink(practice);
    askForCode(practice).then().statusCode(200);
    var visitor = practices.openForm(practice);
    return new Opened(practices.sessionOf(practice, "PRACTICE_ADMIN", null), visitor, link);
  }

  // SUSPEND

  @Test
  void fromTheNextActionNothingWorks() {
    var opened = everythingOpen(both.one());
    var theirs = everythingOpen(both.other());
    var before = openOf(both.other());
    assertThat(openOf(both.one())).isEqualTo("3 2 2 1 2 1 1").isEqualTo(before);
    helper.asAdministrator("TRUNCATE core.history");
    emails.sendDue();
    SentEmails.clear();

    suspend(both.one())
        .then()
        .statusCode(200)
        .body("name", equalTo(both.one().name()))
        .body("openRequests", equalTo(1))
        .body("people", equalTo(2))
        .body("stops[0].kind", equalTo("SUSPENDED"))
        .body("stops[0].reason", equalTo(REASON))
        .body("stops[0].endedAt", nullValue());

    assertThat(openOf(both.one())).isEqualTo("0 0 0 0 0 0 0");
    getIn(opened.session(), "/api/staff/session").then().statusCode(401);
    Sites.on(VISITOR_HOST)
        .header("Cookie", opened.linkCookie())
        .get("/api/visitor/links/" + both.one().link())
        .then()
        .statusCode(401);
    // It says that it is on hold, and not even who asked.
    openLink(both.one())
        .then()
        .statusCode(200)
        .body("state", equalTo("ON_HOLD"))
        .body("practice", nullValue());
    askForCode(both.one()).then().statusCode(409);
    // Typing its Reference says less, only what it says for an invented one.
    var reference =
        one(
            "SELECT reference FROM transfers.request WHERE id = '%s'"
                .formatted(both.one().request()));
    for (var typed : List.of(reference, "WWW-222")) {
      onPage("/references/ask", Map.of("reference", typed, "press", UUID.randomUUID()))
          .then()
          .statusCode(200)
          .body("link", nullValue());
      onPage("/references/enter", Map.of("reference", typed, "code", "000000", "remember", false))
          .then()
          .statusCode(422)
          .body("code", equalTo("wrong-code"));
    }
    references.runDue();
    Sites.on(VISITOR_HOST)
        .header("Cookie", SignInHelper.VISITOR + "=" + opened.visitor())
        .get("/api/visitor/forms/" + both.one().openForm())
        .then()
        .statusCode(401);
    // Nobody is told by email, and nothing is deleted or closed (D-40).
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(one("SELECT count(*) FROM transfers.request WHERE status = 'SENT'")).isEqualTo("2");
    assertThat(entries())
        .containsExactly("PRACTICE_SUSPENDED PERSON {\"SESSIONS\": 3, \"COMPUTERS\": 2}");

    // OTHERS
    assertThat(openOf(both.other())).isEqualTo(before);
    getIn(theirs.session(), path(both.other(), "team")).then().statusCode(200);
    openLink(both.other()).then().body("state", equalTo("WORKS"));
    assertThat(stateOf(both.other())).isEqualTo("ACTIVE true");
    getIn(superAdmin, "/api/staff/session").then().statusCode(200);
  }

  /** The History is kept for years, so the typed reason is only beside the practice. */
  @Test
  void theHistorySaysWhoAndWhenAndNotWhy() {
    end(both.one(), newestIn(suspend(both.one()))).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    allowNew(both.one(), newestIn(stopNew(both.one()))).then().statusCode(200);
    assertThat(
            helper.asAdministrator(
                """
                SELECT type || ' ' || (subject_id = practice_id) || ' ' || (actor_id = (
                  SELECT id FROM core.person WHERE role = 'SUPER_ADMIN')) FROM core.history
                WHERE practice_id = '%s' AND type <> 'SIGNING_ENDED' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
                """
                    .formatted(both.one().id())))
        .containsExactly(
            "PRACTICE_SUSPENDED true true",
            "PRACTICE_SUSPENSION_ENDED true true",
            "NEW_REQUESTS_STOPPED true true",
            "NEW_REQUESTS_ALLOWED true true");
    assertThat(one("SELECT count(*) FROM core.history WHERE details::text LIKE '%invented%'"))
        .isEqualTo("0");
    assertThat(
            one(
                "SELECT count(*) FROM core.practice_stop WHERE reason = '"
                    + REASON
                    + "' AND ended_at IS NOT NULL AND started_at > '%s'"
                        .formatted(clock.instant().minus(Duration.ofDays(1)))))
        .isEqualTo("2");
  }

  /** What the Super Admin reads before pressing: only what is open, and only who belongs to it. */
  @Test
  void theNumbersLeaveOutWhatIsOver() {
    var stops = path(both.one(), "stops");
    getIn(superAdmin, stops)
        .then()
        .statusCode(200)
        .body("openRequests", equalTo(1))
        .body("people", equalTo(2));
    helper.asAdministrator(
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN' WHERE id = '%s'"
            .formatted(both.one().request()));
    getIn(superAdmin, stops).then().body("openRequests", equalTo(0)).body("people", equalTo(2));
    helper.asAdministrator(
        "UPDATE core.person SET removed_at = '%s' WHERE id = '%s'"
            .formatted(clock.instant(), practices.person(both.one(), "STAFF").id()));
    getIn(superAdmin, stops).then().body("people", equalTo(1));
    getIn(superAdmin, path(both.other(), "stops"))
        .then()
        .body("openRequests", equalTo(1))
        .body("people", equalTo(2));
  }

  // STAFF

  /** Signing in works, and shows only that. No reason, no date and no number. */
  @Test
  void staffLearnThatItIsSuspendedAndNothingElse() {
    suspend(both.one());
    for (var role : List.of("PRACTICE_ADMIN", "STAFF")) {
      var session = practices.sessionOf(both.one(), role, null);
      var answer = getIn(session, "/api/staff/session");
      answer
          .then()
          .statusCode(200)
          .body("suspended", equalTo(true))
          .body("newRequestsStopped", equalTo(false));
      assertThat(answer.asString()).doesNotContain(REASON);
      for (var what : List.of("", "/details", "/details/history", "/team", "/team/history")) {
        if (what.isEmpty() || role.equals("PRACTICE_ADMIN")) {
          getIn(session, "/api/staff/practices/" + both.one().id() + what)
              .then()
              .statusCode(403)
              .body("code", equalTo("practice-suspended"));
        }
      }
    }
    getIn(practices.sessionOf(both.other(), "STAFF", null), "/api/staff/session")
        .then()
        .body("suspended", equalTo(false))
        .body("newRequestsStopped", equalTo(false));
    getIn(superAdmin, "/api/staff/session").then().body("suspended", equalTo(false));
    // Somebody who still misses a step sees the step first.
    getIn(practices.sessionOf(both.one(), "STAFF", "SAVE_CODES"), "/api/staff/session")
        .then()
        .body("suspended", equalTo(false));
  }

  // Who may do it

  @Test
  void nobodyElseStopsAPracticeOrLiftsThat() {
    var stop = newestIn(suspend(both.one()));
    var helping = SignInHelper.startHelping(superAdmin, both.one().id());
    var calls =
        Map.of(
            "suspend", Map.of("reason", REASON),
            "stop-new-requests", Map.of("reason", REASON),
            "suspend/end", Map.of("stop", stop, "resetsDone", true),
            "stop-new-requests/end", Map.of("stop", stop));
    calls.forEach((what, body) -> {
      for (var role : List.of("PRACTICE_ADMIN", "STAFF")) {
        for (var practice : List.of(both.one(), both.other())) {
          postIn(practices.sessionOf(practice, role, null), path(both.one(), what), body)
              .then()
              .statusCode(403)
              .body("code", equalTo("not-allowed"));
        }
      }
      SignInHelper.callHelping(superAdmin, helping, "POST", path(both.one(), what), body)
          .then()
          .statusCode(403)
          .body("code", equalTo("not-allowed"));
      postIn("invented", path(both.one(), what), body).then().statusCode(401);
      var nowhere = "/api/staff/practices/" + UUID.randomUUID() + "/" + what;
      postIn(superAdmin, nowhere, body).then().statusCode(404);
    });
    getIn(practices.sessionOf(both.one(), "PRACTICE_ADMIN", null), path(both.one(), "stops"))
        .then()
        .statusCode(403);
    getIn(superAdmin, "/api/staff/practices/" + UUID.randomUUID() + "/stops")
        .then()
        .statusCode(404);
    assertThat(stateOf(both.one())).isEqualTo("SUSPENDED true");
    assertThat(entries()).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"suspend", "stop-new-requests"})
  void theReasonIsNeededAndCleaned(String what) {
    for (var missing : List.of("", "   ", "\u200b\u00ad", ". . .")) {
      postIn(superAdmin, path(both.one(), what), Map.of("reason", missing))
          .then()
          .statusCode(422)
          .body("code", equalTo("reason-missing"));
    }
    postIn(superAdmin, path(both.one(), what), Map.of())
        .then()
        .statusCode(422)
        .body("code", equalTo("reason-missing"));
    postIn(superAdmin, path(both.one(), what), Map.of("reason", "a".repeat(501)))
        .then()
        .statusCode(422)
        .body("code", equalTo("reason-too-long"));
    assertThat(stateOf(both.one())).isEqualTo("ACTIVE true");
    assertThat(entries()).isEmpty();
    // Counted as people count, also outside the usual characters.
    var longest = "\ud83d\udc4b".repeat(499) + "a";
    var kind = what.equals("suspend") ? "SUSPENDED" : "NO_NEW_REQUESTS";
    postIn(superAdmin, path(both.one(), what), reason(both.one(), kind, " " + longest + "\u200b\n"))
        .then()
        .statusCode(200)
        .body("stops[0].reason", equalTo(longest));
  }

  // Pressed twice, lost answers and old pages

  @Test
  void theSamePressAgainChangesNothing() {
    var first = suspend(both.one());
    clock.forward(Duration.ofMinutes(5));
    practices.sessionOf(both.one(), "STAFF", null);
    var again =
        postIn(superAdmin, path(both.one(), "suspend"), Map.of("reason", "Another invention"));
    again
        .then()
        .statusCode(200)
        .body("isNew", equalTo(false))
        .body("stops", hasSize(2))
        .body("stops[0].reason", equalTo(REASON))
        .body("stops[0].startedBy", equalTo(SignInHelper.EMAIL))
        // Whoever stopped it a year ago isn't known.
        .body("stops[1].startedBy", nullValue())
        .body("stops[1].endedBy", nullValue())
        .body("stops[0].startedAt", equalTo(first.jsonPath().getString("stops[0].startedAt")));
    // Who signed in meanwhile sees the page about it, and isn't thrown out again.
    assertThat(openOf(both.one())).startsWith("1 ");

    var stop = newestIn(first);
    first.then().body("isNew", equalTo(true));
    getIn(superAdmin, path(both.one(), "stops")).then().body("isNew", nullValue());
    end(both.one(), stop).then().statusCode(200).body("isNew", equalTo(true));
    end(both.one(), stop)
        .then()
        .statusCode(200)
        .body("isNew", equalTo(false))
        .body("stops[0].id", equalTo(stop));
    assertThat(entries())
        .containsExactly(
            "PRACTICE_SUSPENDED PERSON {\"SESSIONS\": 2, \"COMPUTERS\": 2}",
            "PRACTICE_SUSPENSION_ENDED PERSON {\"DAYS\": 0}");
  }

  /** The page shows the first suspension. Meanwhile it ended, and there is another one. */
  @Test
  void anOldPageDoesNotEndAnotherSuspension() {
    var old = newestIn(suspend(both.one()));
    end(both.one(), old).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    suspend(both.one()).then().statusCode(200);
    for (var stop : List.of(old, UUID.randomUUID().toString(), both.one().stop().toString())) {
      end(both.one(), stop).then().statusCode(409).body("code", equalTo("stop-changed"));
    }
    assertThat(stateOf(both.one())).isEqualTo("SUSPENDED true");
  }

  /**
   * The answer to the first press was lost. The suspension ended meanwhile, and the same page
   * presses again: that would suspend it a second time.
   */
  @ParameterizedTest
  @ValueSource(strings = {"SUSPENDED", "NO_NEW_REQUESTS"})
  void aPressThatWaitedTooLongStopsNothing(String kind) {
    var isSuspension = kind.equals("SUSPENDED");
    var what = path(both.one(), isSuspension ? "suspend" : "stop-new-requests");
    // With one before, and without any.
    for (var round = 0; round < 2; round++) {
      var body = reason(both.one(), kind, REASON);
      var stop = newestIn(postIn(superAdmin, what, body));
      postIn(superAdmin, what, body).then().statusCode(200).body("isNew", equalTo(false));
      clock.forward(Duration.ofMinutes(1));
      (isSuspension ? end(both.one(), stop) : allowNew(both.one(), stop)).then().statusCode(200);
      postIn(superAdmin, what, body).then().statusCode(409).body("code", equalTo("stop-changed"));
      // Nor does one that was never there.
      postIn(superAdmin, what, Map.of("reason", REASON, "seen", UUID.randomUUID()))
          .then()
          .statusCode(409);
      assertThat(stateOf(both.one())).isEqualTo("ACTIVE true");
      assertThat(entries()).hasSize(2 * round + 2);
      clock.forward(Duration.ofMinutes(1));
    }
  }

  /** One of another kind or practice was never the one that the page showed. */
  @Test
  void onlyWhatWasThereIsOver() {
    end(both.one(), both.one().stop().toString()).then().statusCode(409);
    allowNew(both.one(), both.other().stop().toString()).then().statusCode(409);
    allowNew(both.one(), both.one().stop().toString()).then().statusCode(200);
    assertThat(entries()).isEmpty();
  }

  /** G-3. */
  @Test
  void itEndsOnlyWhenSomebodySaidWhatIsWithTheSignIns() {
    var stop = newestIn(suspend(both.one()));
    for (var body : List.of(Map.of("stop", stop), Map.of("stop", stop, "resetsDone", false))) {
      postIn(superAdmin, path(both.one(), "suspend/end"), body)
          .then()
          .statusCode(422)
          .body("code", equalTo("resets-not-confirmed"));
    }
    postIn(superAdmin, path(both.one(), "suspend/end"), Map.of("resetsDone", true))
        .then()
        .statusCode(400);
    assertThat(stateOf(both.one())).isEqualTo("SUSPENDED true");
  }

  /** Signing in and asking for a code don't wait for the suspension, so both can be left. */
  @Test
  void whatWasLeftOpenBesideASuspensionEndsWithIt() {
    everythingOpen(both.one());
    var stop = newestIn(suspend(both.one()));
    var session = practices.sessionOf(both.one(), "STAFF", null);
    helper.asAdministrator(
        """
        INSERT INTO core.remembered_computer (id, person_id, token_hash, made_at, ends_at, practice_id)
        VALUES (gen_random_uuid(), '%1$s', sha256('left'), now(), now() + interval '1 day', '%2$s');
        INSERT INTO core.link_visit (id, grant_id, token_hash, basis, started_at, ends_at, practice_id)
        VALUES (gen_random_uuid(), '%3$s', sha256('left'), gen_random_uuid(), now(),
          now() + interval '1 day', '%2$s');
        INSERT INTO core.access_code (id, purpose, grant_id, code_hash, key_version, made_at,
          expires_at, practice_id)
        VALUES (gen_random_uuid(), 'OPEN_LINK', '%3$s', sha256('left'), 1, now(),
          now() + interval '20 minutes', '%2$s')\
        """
            .formatted(both.one().practiceAdmin(), both.one().id(), both.one().link()));
    assertThat(openOf(both.one())).isEqualTo("1 1 1 0 1 0 0");
    end(both.one(), stop).then().statusCode(200);
    assertThat(openOf(both.one())).isEqualTo("0 0 0 0 0 0 0");
    getIn(session, "/api/staff/session").then().statusCode(401);
    openLink(both.one()).then().body("state", equalTo("WORKS"));
    getIn(practices.sessionOf(both.one(), "STAFF", null), "/api/staff/practices/" + both.one().id())
        .then()
        .statusCode(200);
  }

  // STOP_NEW and BOTH

  @Test
  void whenNewRequestsAreStoppedEverythingElseGoesOn() {
    var opened = everythingOpen(both.one());
    var before = openOf(both.one());
    stopNew(both.one())
        .then()
        .statusCode(200)
        .body("stops[0].kind", equalTo("NO_NEW_REQUESTS"))
        .body("stops[0].reason", equalTo(REASON));
    assertThat(openOf(both.one())).isEqualTo(before);
    getIn(opened.session(), "/api/staff/session")
        .then()
        .body("suspended", equalTo(false))
        .body("newRequestsStopped", equalTo(true));
    postIn(
            opened.session(),
            path(both.one(), "directory/search"),
            Map.of("text", "invented", "state", "NSW"))
        .then()
        .statusCode(403)
        .body("code", equalTo("product-off"));
    openLink(both.one()).then().body("state", equalTo("WORKS"));
    getIn(opened.session(), "/api/staff/practices/" + both.one().id()).then().statusCode(200);
    assertThat(entries()).containsExactly("NEW_REQUESTS_STOPPED PERSON {}");
    assertThat(stateOf(both.other())).isEqualTo("ACTIVE true");
  }

  /** Which one begins and which one ends first makes no difference. */
  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void theTwoAreIndependent(boolean suspensionStartsFirst, boolean suspensionEndsFirst) {
    String suspension;
    String noNew;
    if (suspensionStartsFirst) {
      suspension = newestIn(suspend(both.one()));
      clock.forward(Duration.ofMinutes(1));
      noNew = newestIn(stopNew(both.one()));
    } else {
      noNew = newestIn(stopNew(both.one()));
      assertThat(stateOf(both.one())).isEqualTo("ACTIVE false");
      clock.forward(Duration.ofMinutes(1));
      suspension = newestIn(suspend(both.one()));
    }
    assertThat(stateOf(both.one())).isEqualTo("SUSPENDED false");
    // The ID of one never ends the other.
    allowNew(both.one(), suspension).then().statusCode(409);
    end(both.one(), noNew).then().statusCode(409);
    if (suspensionEndsFirst) {
      end(both.one(), suspension).then().statusCode(200);
      assertThat(stateOf(both.one())).isEqualTo("ACTIVE false");
      allowNew(both.one(), noNew).then().statusCode(200);
    } else {
      allowNew(both.one(), noNew).then().statusCode(200);
      assertThat(stateOf(both.one())).isEqualTo("SUSPENDED true");
      end(both.one(), suspension).then().statusCode(200);
    }
    assertThat(stateOf(both.one())).isEqualTo("ACTIVE true");
    assertThat(entries()).hasSize(4);
  }

  @Test
  void theListSaysSinceWhen() {
    var suspended = suspend(both.one()).jsonPath().getString("stops[0].startedAt");
    var stopped = stopNew(both.other()).jsonPath().getString("stops[0].startedAt");
    getIn(superAdmin, "/api/staff/practices")
        .then()
        .statusCode(200)
        .body("practices[0].suspendedSince", equalTo(suspended))
        .body("practices[0].newRequestsStoppedSince", nullValue())
        .body("practices[1].suspendedSince", nullValue())
        .body("practices[1].newRequestsStoppedSince", equalTo(stopped));
  }

  // WEEKLY

  /** The Super Admin signs in again, because a session doesn't last for days. */
  private void days(int days) {
    clock.forward(Duration.ofDays(days));
    superAdmin = helper.signedIn(app);
  }

  private void cleanUp() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  private List<String> remindersSent() {
    SentEmails.clear();
    cleanUp();
    emails.sendDue();
    return SentEmails.all().stream().map(Email::text).toList();
  }

  @Test
  void theSuperAdminIsRemindedEvery7Days() {
    suspend(both.one());
    stopNew(both.other());
    clock.forward(Duration.ofDays(7).minusSeconds(1));
    assertThat(remindersSent()).isEmpty();
    clock.forward(Duration.ofSeconds(1));
    assertThat(remindersSent())
        .singleElement()
        .asString()
        .contains(both.one().name(), "7 days ago")
        .doesNotContain(REASON, "Invented Patient", "http");
    assertThat(remindersSent()).isEmpty();
    clock.forward(Duration.ofDays(6));
    assertThat(remindersSent()).isEmpty();
    clock.forward(Duration.ofDays(1));
    assertThat(remindersSent()).singleElement().asString().contains("14 days ago");
    // The server was off. One is enough for what was missed.
    clock.forward(Duration.ofDays(20));
    assertThat(remindersSent()).singleElement().asString().contains("34 days ago");
    assertThat(remindersSent()).isEmpty();
  }

  @Test
  void aReminderThatWaitsIsNotSentAfterTheEnd() {
    var stop = newestIn(suspend(both.one()));
    days(7);
    cleanUp();
    assertThat(
            one("SELECT template || ' ' || state FROM core.email WHERE about_id = '" + stop + "'"))
        .isEqualTo("PRACTICE_STILL_SUSPENDED WAITING");
    end(both.one(), stop).then().statusCode(200);
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(entries().getLast()).isEqualTo("PRACTICE_SUSPENSION_ENDED PERSON {\"DAYS\": 7}");
    clock.forward(Duration.ofDays(30));
    assertThat(remindersSent()).isEmpty();
  }

  private String remindersWaiting() {
    return one("SELECT count(*) FROM core.email WHERE state = 'WAITING'");
  }

  /** The provider refused it for good, so the next one doesn't wait for a week. */
  @Test
  void aReminderThatFailedIsMadeAgainAfterADay() {
    suspend(both.one());
    clock.forward(Duration.ofDays(7));
    cleanUp();
    helper.asAdministrator("UPDATE core.email SET state = 'FAILED', subject = NULL, body = NULL");
    clock.forward(Duration.ofDays(1).minusSeconds(1));
    assertThat(remindersSent()).isEmpty();
    clock.forward(Duration.ofSeconds(1));
    assertThat(remindersSent()).singleElement().asString().contains("8 days ago");
    // It left, so the usual time counts again.
    clock.forward(Duration.ofDays(6));
    assertThat(remindersSent()).isEmpty();
    clock.forward(Duration.ofDays(1));
    assertThat(remindersSent()).singleElement().asString().contains("15 days ago");
  }

  /** The program that sends was off for so long that the email was too old when it came back. */
  @Test
  void aReminderThatWasGivenUpIsMadeAgain() {
    suspend(both.one());
    clock.forward(Duration.ofDays(7));
    cleanUp();
    clock.forward(Duration.ofDays(2));
    // While it waits, there is no second one.
    cleanUp();
    assertThat(remindersWaiting()).isEqualTo("1");
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(remindersWaiting()).isEqualTo("0");
    assertThat(remindersSent()).singleElement().asString().contains("9 days ago");
    assertThat(remindersSent()).isEmpty();
  }

  /** The other practice is reminded all the same, and what is due in the clean-up is done. */
  @Test
  void oneReminderThatFailsStopsNothingElse() {
    practices.nothingIsSigned();
    helper.asAdministrator(
        "UPDATE transfers.request SET sign_by = '%s'"
            .formatted(clock.instant().plus(Duration.ofDays(9))));
    suspend(both.one());
    var theirs = newestIn(suspend(both.other()));
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'An invented fault'; END $$;
        CREATE TRIGGER fail BEFORE INSERT ON core.email FOR EACH ROW
          WHEN (NEW.practice_id = '%s') EXECUTE FUNCTION public.fail()\
        """
            .formatted(both.one().id()));
    try {
      clock.forward(Duration.ofDays(7));
      assertThat(remindersSent()).singleElement().asString().contains(both.other().name());
      superAdmin = helper.signedIn(app);
      end(both.other(), theirs).then().statusCode(200);
      clock.forward(Duration.ofDays(9));
      assertThat(remindersSent()).isEmpty();
    } finally {
      helper.asAdministrator("DROP FUNCTION public.fail CASCADE");
    }
    assertThat(
            one(
                "SELECT string_agg(status, ' ' ORDER BY practice_id = '%s') FROM transfers.request"
                    .formatted(both.one().id())))
        .isEqualTo("CLOSED WAITING_FOR_SIGNATURE");
    // Nothing says that it was reminded, so it comes as soon as it can.
    assertThat(remindersSent()).singleElement().asString().contains(both.one().name());
  }

  @Test
  void twoWorkersRemindOnce() throws Exception {
    suspend(both.one());
    clock.forward(Duration.ofDays(8));
    var scope = PracticeScope.of(both.one().id());
    var works =
        helper.whileLocked(
            "SELECT 1 FROM core.practice_stop FOR UPDATE",
            () -> suspensions.remind(scope),
            () -> suspensions.remind(scope));
    // Each one deletes the email before its own, so the number of emails would prove nothing.
    assertThat(List.of(works.getFirst().get(), works.getLast().get()))
        .containsExactlyInAnyOrder(true, false);
    assertThat(one("SELECT count(*) FROM core.email")).isEqualTo("1");
  }

  @Test
  void anotherIntervalCountsAtOnce() {
    suspend(both.one());
    helper.asAdministrator("INSERT INTO core.setting VALUES ('suspension.reminder', 2)");
    clock.forward(Duration.ofDays(2));
    assertThat(remindersSent()).hasSize(1);
  }

  // Races

  /** Both press at once, in either order: one suspension, or none that is left. */
  @Test
  void twoSuperAdminWindowsAtOnce() throws Exception {
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> suspend(both.one()),
            () -> suspend(both.one()));
    var stops = new ArrayList<String>();
    for (var answer : answers) {
      stops.add(newestIn(answer.get()));
    }
    assertThat(stops.getFirst()).isEqualTo(stops.getLast());
    assertThat(entries()).hasSize(1);
    var ends =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> end(both.one(), stops.getFirst()),
            () -> suspend(both.one()));
    ends.getFirst().get().then().statusCode(200);
    ends.getLast().get().then().statusCode(200);
    assertThat(stateOf(both.one())).isEqualTo("SUSPENDED true");
    assertThat(entries()).hasSize(3);

    // The other way round, the second suspension is the one that is there, and it ends.
    var stop = one("SELECT id FROM core.practice_stop WHERE ended_at IS NULL");
    var others =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> suspend(both.one()),
            () -> end(both.one(), stop));
    others.getFirst().get().then().statusCode(200).body("isNew", equalTo(false));
    others.getLast().get().then().statusCode(200).body("isNew", equalTo(true));
    assertThat(stateOf(both.one())).isEqualTo("ACTIVE true");
    assertThat(entries()).hasSize(4);
  }

  @Test
  void twoWindowsEndItOnce() throws Exception {
    var stop = newestIn(suspend(both.one()));
    clock.forward(Duration.ofMinutes(1));
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> end(both.one(), stop),
            () -> end(both.one(), stop));
    answers.getFirst().get().then().statusCode(200).body("isNew", equalTo(true));
    answers.getLast().get().then().statusCode(200).body("isNew", equalTo(false));
    assertThat(stateOf(both.one())).isEqualTo("ACTIVE true");
    assertThat(entries()).hasSize(2);
  }

  /**
   * The clean-up ends sessions and then visits, and a suspension the other way round. Without the
   * lock of the practice each would hold what the other one needs.
   */
  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void aCleanUpBesideASuspensionOrItsEnd(boolean isEnd, boolean cleanUpFirst) throws Exception {
    practices.openLink(both.one());
    var stop = isEnd ? newestIn(suspend(both.one())) : null;
    var id = both.one().id();
    helper.asAdministrator(
        """
        INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at, practice_id)
        VALUES (gen_random_uuid(), sha256('over'), '%1$s', '%4$s'::timestamptz - interval '2 days',
          '%4$s'::timestamptz - interval '1 day', '%2$s');
        INSERT INTO core.link_visit (id, grant_id, token_hash, basis, started_at, ends_at, practice_id)
        VALUES (gen_random_uuid(), '%3$s', sha256('over'), gen_random_uuid(),
          '%4$s'::timestamptz - interval '2 days', '%4$s'::timestamptz - interval '1 day', '%2$s');
        UPDATE core.job SET due_at = '%4$s', done_at = NULL WHERE practice_id = '%2$s'\
        """
            .formatted(both.one().practiceAdmin(), id, both.one().link(), clock.instant()));
    Callable<Integer> cleans =
        () -> {
          cleanUp.runDue();
          return 200;
        };
    Callable<Integer> presses =
        () -> (isEnd ? end(both.one(), stop) : suspend(both.one())).statusCode();
    // Whoever comes first already has the lock of the practice, and waits for this row.
    var held = "SELECT 1 FROM core.%s WHERE token_hash = sha256('over') FOR UPDATE";
    var answers =
        cleanUpFirst
            ? helper.whileLocked(held.formatted("session"), cleans, presses)
            : helper.whileLocked(held.formatted("link_visit"), presses, cleans);
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
    // The clean-up only logs its faults.
    assertThat(one("SELECT done_at IS NOT NULL FROM core.job WHERE practice_id = '" + id + "'"))
        .isEqualTo("t");
    assertThat(stateOf(both.one())).isEqualTo(isEnd ? "ACTIVE true" : "SUSPENDED true");
    assertThat(openOf(both.one())).startsWith("0 0 0 0 0 ");
  }

  /**
   * Two visits with this link. The database can find them by their end, or by their hash, and then
   * in the other order.
   */
  private void twoVisits(Practice practice) {
    helper.asAdministrator("DELETE FROM core.link_visit");
    helper.asAdministrator(
        """
        INSERT INTO core.link_visit (id, grant_id, token_hash, basis, started_at, ends_at, practice_id)
        SELECT gen_random_uuid(), '%1$s', decode(repeat(hash, 32), 'hex'), gen_random_uuid(), '%3$s',
          '%3$s'::timestamptz + length, '%2$s'
        FROM (VALUES ('ff', interval '3 hours'), ('00', interval '4 hours')) v (hash, length)\
        """
            .formatted(practice.link(), practice.id(), clock.instant()));
  }

  private static final String FIRST_TO_END =
      "SELECT 1 FROM core.link_visit WHERE token_hash = decode(repeat('ff', 32), 'hex') FOR UPDATE";

  /** Who makes the visits of the practice shorter while it is suspended, or while that ends. */
  private enum Meanwhile {
    CLEAN_UP,
    /** The Super Admin has changed the time, and that counts at once. */
    NEW_VALUE
  }

  private int doIt(Meanwhile what, String session) {
    return switch (what) {
      case CLEAN_UP -> {
        cleanUp.runDue();
        yield 200;
      }
      case NEW_VALUE ->
          postIn(
                  session,
                  "/api/staff/settings",
                  Map.of(
                      "setting",
                      "LINK_IDLE",
                      "value",
                      15,
                      "seenValue",
                      60,
                      "seenSource",
                      "STARTING_VALUE",
                      "pressedBy",
                      SignInHelper.EMAIL))
              .statusCode();
    };
  }

  /**
   * The suspension holds the practice, and waits for the visit that ends first. Whoever comes
   * meanwhile must wait for the practice before the first change. With the other visit in their
   * hands, the two would wait for each other, and the database would stop one.
   */
  @ParameterizedTest
  @CsvSource({"CLEAN_UP, false", "NEW_VALUE, false", "CLEAN_UP, true", "NEW_VALUE, true"})
  void whoeverCutsTheSameVisitsWaitsForThePractice(Meanwhile what, boolean isEnd) throws Exception {
    practices.openLink(both.one());
    var stop = isEnd ? newestIn(suspend(both.one())) : null;
    twoVisits(both.one());
    helper.asAdministrator("UPDATE core.job SET due_at = '%s'".formatted(clock.instant()));
    var session = superAdmin;
    var answers =
        helper.whileAllWait(
            FIRST_TO_END,
            List.<Callable<Integer>>of(
                () -> (isEnd ? end(both.one(), stop) : suspend(both.one())).statusCode(),
                () -> doIt(what, session)),
            () ->
                assertThat(
                        one(
                            """
                            SELECT count(*) FROM pg_stat_activity
                            WHERE wait_event_type = 'Lock' AND query = 'SELECT id FROM core.practice FOR NO KEY UPDATE'\
                            """))
                    .isEqualTo("1"));
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
    assertThat(stateOf(both.one())).isEqualTo(isEnd ? "ACTIVE true" : "SUSPENDED true");
    assertThat(openOf(both.one())).startsWith("0 0 0 0 0 ");
  }

  /** Nobody was signed out meanwhile, but whoever suspends has lost the right to. */
  @Test
  void theGateIsAskedAgainUnderTheLock() throws Exception {
    var answer =
        helper.whileOneWaits(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> suspend(both.one()),
            () -> helper.asAdministrator("DELETE FROM core.session WHERE practice_id IS NULL"));
    answer.then().statusCode(401);
    assertThat(stateOf(both.one())).isEqualTo("ACTIVE true");
    assertThat(one("SELECT count(*) FROM core.practice_stop WHERE kind = 'SUSPENDED'"))
        .isEqualTo("0");
  }

  /** Set up with password and app, and signed out. */
  private AuthenticatorApp accountOf(Person person) {
    return helper.accountWithCodes(person.link()).app();
  }

  private Response signIn(Person person, AuthenticatorApp its) {
    return helper.signIn(person.email(), SignInHelper.PASSWORD, its.codeAt(clock.instant()));
  }

  /** STAFF: with password and app, as they do it, and not only with a session that is there. */
  @Test
  void staffReallySignInWhileItIsSuspended() {
    var person = practices.person(both.one(), "STAFF");
    var its = accountOf(person);
    superAdmin = helper.signedIn(app);
    suspend(both.one()).then().statusCode(200);
    var session = SignInHelper.sessionIn(signIn(person, its));
    getIn(session, "/api/staff/session")
        .then()
        .statusCode(200)
        .body("state", equalTo("SIGNED_IN"))
        .body("suspended", equalTo(true));
    getIn(session, "/api/staff/practices/" + both.one().id())
        .then()
        .statusCode(403)
        .body("code", equalTo("practice-suspended"));
  }

  /**
   * Both need the row of the person. A session that was there before is over, and one that comes
   * after it says only that the practice is suspended.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSuspensionBesideSigningIn(boolean suspensionFirst) throws Exception {
    var person = practices.person(both.one(), "STAFF");
    var its = accountOf(person);
    superAdmin = helper.signedIn(app);
    Callable<Response> signs = () -> signIn(person, its);
    Callable<Response> suspends = () -> suspend(both.one());
    // Only this row. The suspension takes them in the order of their IDs, so with all of them held
    // it
    // could wait for another one, and then be first here.
    var held = "SELECT 1 FROM core.person WHERE id = '%s' FOR UPDATE".formatted(person.id());
    var answers =
        suspensionFirst
            ? helper.whileLocked(held, suspends, signs)
            : helper.whileLocked(held, signs, suspends);
    answers.get(suspensionFirst ? 0 : 1).get().then().statusCode(200);
    var session = SignInHelper.sessionIn(answers.get(suspensionFirst ? 1 : 0).get());
    assertThat(stateOf(both.one())).isEqualTo("SUSPENDED true");
    var now = getIn(session, "/api/staff/session");
    if (suspensionFirst) {
      now.then().statusCode(200).body("suspended", equalTo(true));
    } else {
      now.then().statusCode(401);
      assertThat(openOf(both.one())).startsWith("0 0 ");
    }
  }

  /** This holds its person too, and the suspension waits instead of the other way round. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSuspensionBesideForgettingComputers(boolean suspensionFirst) throws Exception {
    var token = practices.sessionOf(both.one(), "PRACTICE_ADMIN", null);
    // It holds the person first, then forgets the computers.
    var forgets =
        (Callable<Response>) () -> SignInHelper.deleteIn(token, "/api/staff/remembered-computers");
    var suspends = (Callable<Response>) () -> suspend(both.one());
    var held = "SELECT 1 FROM core.person WHERE practice_id IS NOT NULL FOR UPDATE";
    var answers =
        suspensionFirst
            ? helper.whileLocked(held, suspends, forgets)
            : helper.whileLocked(held, forgets, suspends);
    for (var answer : answers) {
      assertThat(answer.get().statusCode()).isIn(200, 204, 401);
    }
    assertThat(stateOf(both.one())).isEqualTo("SUSPENDED true");
    assertThat(openOf(both.one())).startsWith("0 0 ");
  }
}
