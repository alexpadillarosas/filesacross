package com.filesacross.server.access;

import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.hostOf;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Work;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Q-2: every endpoint is tried without a sign-in, with each role that exists, and with the practice
 * suspended or its product switched off.
 */
@ServerTest
class AccessTest {

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;

  static Stream<Endpoints.Endpoint> endpoints() {
    return Endpoints.all().stream();
  }

  @BeforeEach
  void startEmpty() {
    helper.startEmpty();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void theDeclaredSignInIsTheOneOfTheGate(Endpoints.Endpoint endpoint) {
    var access = endpoint.access().orElseThrow();
    assertThat(access.action().who())
        .isEqualTo(
            switch (access.signIn()) {
              case NONE, RELEASED_LINK_VISITOR -> Action.Who.ANYONE;
              case ANY_SESSION -> Action.Who.ANY_SESSION;
              case CONNECTING_APP -> Action.Who.CONNECTING_APP;
              case SAVING_CODES -> Action.Who.SAVING_CODES;
              case SAVING_CODES_OR_SIGNED_IN -> Action.Who.SAVING_CODES_OR_SIGNED_IN;
              case SIGNED_IN -> Action.Who.SIGNED_IN;
              case PERSON_OF_PRACTICE -> Action.Who.PERSON_OF_PRACTICE;
              case PRACTICE_ADMIN -> Action.Who.PRACTICE_ADMIN;
              case SUPER_ADMIN -> Action.Who.SUPER_ADMIN;
              case PRACTICE_ADMIN_OR_SUPPORT -> Action.Who.PRACTICE_ADMIN_OR_SUPPORT;
              case SUPER_ADMIN_OR_SUPPORT -> Action.Who.SUPER_ADMIN_OR_SUPPORT;
              case SUPPORT -> Action.Who.SUPPORT;
              case SIGNER -> Action.Who.SIGNER;
              case CONFIRMED_SIGNER -> Action.Who.CONFIRMED_SIGNER;
              case LINK_VISITOR -> Action.Who.CONFIRMED_LINK_HOLDER;
              case PAGE_VISITOR -> Action.Who.PAGE_VISITOR;
            });
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void withoutASignInOnlyTheOpenOnesAnswer(Endpoints.Endpoint endpoint) {
    var answer = call(endpoint, "invented");
    if (isOpen(endpoint)) {
      assertThat(answer.statusCode()).isNotEqualTo(401);
    } else {
      assertNothingOpen(endpoint, answer);
    }
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void theSuperAdminReachesEveryOneExceptTheStepsOfASignInAndThePageOfAPractice(
      Endpoints.Endpoint endpoint) {
    var token = helper.signedIn(helper.account());
    if (isHiddenFromSuperAdmin(endpoint)) {
      call(endpoint, token).then().statusCode(404).body("code", equalTo("not-found"));
      return;
    }
    assertReaches(
        endpoint,
        token,
        Set.of(
            SignIn.NONE,
            SignIn.ANY_SESSION,
            SignIn.SAVING_CODES_OR_SIGNED_IN,
            SignIn.SIGNED_IN,
            SignIn.SUPER_ADMIN,
            SignIn.SUPER_ADMIN_OR_SUPPORT));
  }

  /** FORBIDDEN and SUSPENDED: whoever acts in a practice reaches its settings and accounts. */
  @ParameterizedTest
  @MethodSource("endpoints")
  void whoeverHelpsAPracticeReachesOnlyItsSettingsAndAccountsInEachCondition(
      Endpoints.Endpoint endpoint) {
    if (isOfVisitors(endpoint)) {
      return;
    }
    var token = helper.signedIn(helper.account());
    var practice = practices.add().one();
    for (Consumer<TwoPractices.Practice> condition :
        List.<Consumer<TwoPractices.Practice>>of(
            _ -> {},
            one -> practices.checkCompletely(one, "0255501199"),
            practices::switchOff,
            practices::suspend)) {
      condition.accept(practice);
      var session = endpoint.method().equals("DELETE") ? helpingSession(token) : token;
      var answer =
          SignInHelper.callHelping(
              session,
              SignInHelper.startHelping(session, practice.id()),
              endpoint.method(),
              pathIn(endpoint, practice),
              null);
      var signIn = endpoint.access().orElseThrow().signIn();
      if (EndpointRegistry.isReachedWhileHelping(endpoint)) {
        // An empty body, or an ID that nothing has.
        assertThat(answer.statusCode()).isIn(200, 204, 400, 404);
      } else if (isHiddenFromSuperAdmin(endpoint)) {
        answer.then().statusCode(404).body("code", equalTo("not-found"));
      } else if (isOfTheSupportView(endpoint)) {
        assertNoSuchAddress(answer);
      } else if (!isOpen(endpoint)) {
        answer.then().statusCode(403).body("code", equalTo("not-allowed"));
      }
    }
  }

  /**
   * What is read is recorded once and is no activity. What changes something is one, also when it
   * is refused. Which of both an endpoint does, only its kind of work says.
   */
  @ParameterizedTest
  @MethodSource("endpoints")
  void whoeverHelpsIsSeenLookingAndGoesOnWithAChange(Endpoints.Endpoint endpoint) {
    if (!EndpointRegistry.isReachedWhileHelping(endpoint)
        || endpoint.path().equals("/api/staff/session")
        || endpoint.path().equals("/api/staff/practice-help")) {
      return;
    }
    var token = helper.signedIn(helper.account());
    var practice = practices.add().one();
    var entry = SignInHelper.startHelping(token, practice.id());
    var ends = "SELECT ends_at FROM core.practice_help";
    var before = helper.asAdministrator(ends);
    clock.forward(Duration.ofMinutes(10));
    for (var time = 0; time < 2; time++) {
      SignInHelper.callHelping(
          token, entry, endpoint.method(), pathIn(endpoint, practice), Map.of());
    }
    var isReading =
        endpoint.method().equals("GET")
            // It has a body only because of what it asks for.
            || endpoint.path().equals("/api/staff/practices/{practice}/settings/history");
    var seen =
        helper.asAdministrator(
            "SELECT details ->> 'PAGE' FROM core.history WHERE type = 'PRACTICE_PAGE_SEEN'");
    assertThat(seen).hasSize(isReading ? 1 : 0).doesNotContainNull();
    if (isReading) {
      assertThat(helper.asAdministrator(ends)).isEqualTo(before);
    } else {
      assertThat(helper.asAdministrator(ends)).isNotEqualTo(before);
    }
  }

  /** Also those that need no practice, such as signing out. */
  @ParameterizedTest
  @MethodSource("endpoints")
  void anEntryThatIsOverNeverBreaksAnything(Endpoints.Endpoint endpoint) {
    var token = helper.signedIn(helper.account());
    var practice = practices.add().one();
    var entry = SignInHelper.startHelping(token, practice.id());
    helper.asAdministrator("DELETE FROM core.practice_help");
    for (var session :
        List.of(
            practices.sessionOf(practice, "STAFF", null),
            practices.sessionOf(practice, "PRACTICE_ADMIN", "SAVE_CODES"),
            "invented",
            token)) {
      var answer =
          SignInHelper.callHelping(
              session, entry, endpoint.method(), pathIn(endpoint, practice), null);
      assertThat(answer.statusCode()).as(answer.asString()).isLessThan(500);
      if (endpoint.method().equals("DELETE") && endpoint.path().equals("/api/staff/session")) {
        assertThat(answer.statusCode()).isEqualTo(session.equals("invented") ? 401 : 204);
        assertNotSignedIn(SignInHelper.getIn(session, "/api/staff/session"));
      }
    }
  }

  /** What an entry that doesn't count can do, whoever names it: nothing, instead of more. */
  @ParameterizedTest
  @MethodSource("endpoints")
  void anEntryThatDoesNotCountNeverMeansThatThereIsNone(Endpoints.Endpoint endpoint) {
    var signIn = endpoint.access().orElseThrow().signIn();
    if (isOpen(endpoint) || signIn == SignIn.ANY_SESSION || isOfVisitors(endpoint)) {
      return;
    }
    var token = helper.signedIn(helper.account());
    var practice = practices.add().one();
    var path = pathIn(endpoint, practice);
    var left = SignInHelper.startHelping(token, practice.id());
    SignInHelper.callHelping(token, left, "DELETE", "/api/staff/practice-help", null)
        .then()
        .statusCode(204);
    var ofAnotherSession = SignInHelper.startHelping(helpingSession(token), practice.id());
    for (var entry :
        List.of(left, ofAnotherSession, UUID.randomUUID().toString(), "invented", "")) {
      assertHelpEnded(
          endpoint, SignInHelper.callHelping(token, entry, endpoint.method(), path, null));
    }
    var valid = SignInHelper.startHelping(token, practice.id());
    for (var role : List.of("PRACTICE_ADMIN", "STAFF")) {
      assertHelpEnded(
          endpoint,
          SignInHelper.callHelping(
              practices.sessionOf(practice, role, null), valid, endpoint.method(), path, null));
    }
    assertNothingOpen(
        endpoint, SignInHelper.callHelping("invented", valid, endpoint.method(), path, null));
  }

  private static void assertHelpEnded(Endpoints.Endpoint endpoint, Response answer) {
    if (isOfTheSupportView(endpoint)) {
      assertNoSuchAddress(answer);
    } else {
      answer.then().statusCode(403).body("code", equalTo("help-ended"));
    }
  }

  /** A second one of the same Super Admin, who is signed in with the first one. */
  private String helpingSession(String token) {
    var other = "invented-second-session-" + UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at)
        SELECT gen_random_uuid(), sha256('%s'), person_id, started_at, expires_at
        FROM core.session WHERE token_hash = sha256('%s')\
        """
            .formatted(other, token));
    return other;
  }

  /** In this practice, and an ID that nothing has for everything else. */
  private static String pathIn(Endpoints.Endpoint endpoint, TwoPractices.Practice practice) {
    return endpoint
        .path()
        .replace("{practice}", practice.id().toString())
        .replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void whoMustConnectANewAppReachesNothingElse(Endpoints.Endpoint endpoint) {
    var token = SignInHelper.sessionIn(helper.recover(recoveryCode()));
    assertReaches(endpoint, token, Set.of(SignIn.NONE, SignIn.ANY_SESSION, SignIn.CONNECTING_APP));
  }

  private String recoveryCode() {
    return helper.accountWithCodes().recoveryCodes().getFirst();
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void whoMustSaveRecoveryCodesReachesNothingElse(Endpoints.Endpoint endpoint) {
    var app = helper.finishSetUp(helper.newLink());
    clock.forward(Duration.ofSeconds(30));
    assertReaches(
        endpoint,
        helper.signedIn(app),
        Set.of(
            SignIn.NONE,
            SignIn.ANY_SESSION,
            SignIn.SAVING_CODES,
            SignIn.SAVING_CODES_OR_SIGNED_IN));
  }

  /** The conditions are set in the database, because no screen can do it yet. */
  @ParameterizedTest
  @MethodSource("endpoints")
  void thePeopleOfAPracticeReachOnlyTheirOwnInEachCondition(Endpoints.Endpoint endpoint) {
    var entry = EndpointRegistry.of(endpoint);
    var ofEverybody =
        EnumSet.of(
            SignIn.NONE,
            SignIn.ANY_SESSION,
            SignIn.SAVING_CODES_OR_SIGNED_IN,
            SignIn.SIGNED_IN,
            SignIn.PERSON_OF_PRACTICE);
    for (var role : List.of("PRACTICE_ADMIN", "STAFF")) {
      var reachable = EnumSet.copyOf(ofEverybody);
      if (role.equals("PRACTICE_ADMIN")) {
        reachable.add(SignIn.PRACTICE_ADMIN);
        reachable.add(SignIn.PRACTICE_ADMIN_OR_SUPPORT);
      }
      helper.startEmpty();
      var practice = practices.add().one();
      if (entry.work() == Work.SHOWN_TO_VISITORS && reachable.contains(entry.signIn())) {
        call(endpoint, practices.sessionOf(practice, role, null))
            .then()
            .statusCode(403)
            .body("code", equalTo("practice-not-checked"));
      }
      practices.check(practice, "0255501199");
      if (Set.of(Work.SENDING, Work.SENDING_AGAIN).contains(entry.work())
          && reachable.contains(entry.signIn())) {
        // It isn't enough that all checks counted once.
        call(endpoint, practices.sessionOf(practice, role, null))
            .then()
            .statusCode(403)
            .body("code", equalTo("practice-not-checked"));
        practices.checkCompletely(practice, "0255501199");
      }
      assertReaches(endpoint, practices.sessionOf(practice, role, null), reachable);

      practices.switchOff(practice);
      var token = practices.sessionOf(practice, role, null);
      if (reachable.contains(entry.signIn())
          && Set.of(Work.NEW, Work.SENDING).contains(entry.work())) {
        call(endpoint, token).then().statusCode(403).body("code", equalTo("product-off"));
      } else {
        assertReaches(endpoint, token, reachable);
      }

      practices.suspend(practice);
      token = practices.sessionOf(practice, role, null);
      if (reachable.contains(entry.signIn())
          && Set.of(Work.NEW, Work.SENDING, Work.SENDING_AGAIN, Work.OPEN, Work.SHOWN_TO_VISITORS)
              .contains(entry.work())) {
        call(endpoint, token).then().statusCode(403).body("code", equalTo("practice-suspended"));
      } else {
        assertReaches(endpoint, token, reachable);
      }
    }
  }

  @Test
  void eachRefusalHasItsOwnCode() {
    assertThat(
            Stream.of(Decision.values())
                .filter(decision -> decision != Decision.ALLOWED)
                .map(decision -> AccessFilter.problemOf(decision).code()))
        .containsExactly(
            "not-signed-in",
            "not-allowed",
            "help-ended",
            "practice-suspended",
            "product-off",
            "practice-not-checked",
            "not-possible-now");
    assertThatIllegalArgumentException().isThrownBy(() -> AccessFilter.problemOf(Decision.ALLOWED));
  }

  /** A visitor has something open in a session of its own, which is no session of Staff. */
  @ParameterizedTest
  @MethodSource("endpoints")
  void aVisitorReachesOnlyTheOpenFormInEachCondition(Endpoints.Endpoint endpoint) {
    var signIn = endpoint.access().orElseThrow().signIn();
    if (isOpen(endpoint)) {
      return;
    }
    var practice = practices.add().one();
    var cookie = SignInHelper.VISITOR + "=";
    if (!signIn.isOfVisitors()) {
      practices.check(practice, "0255501199");
      assertNothingOpen(endpoint, callWith(endpoint, cookie + practices.openForm(practice)));
      // Nor does it help to call it by the name of the other one.
      assertNothingOpen(endpoint, call(endpoint, practices.openForm(practice)));
      return;
    }
    callWith(endpoint, cookie + practices.openForm(practice))
        .then()
        .statusCode(403)
        .body("code", equalTo("practice-not-checked"));
    practices.check(practice, "0255501199");
    assertThat(callWith(endpoint, cookie + practices.openForm(practice)).statusCode())
        .isEqualTo(404); // an ID that nothing has
    practices.switchOff(practice);
    assertThat(callWith(endpoint, cookie + practices.openForm(practice)).statusCode())
        .isEqualTo(404);
    var token = practices.openForm(practice);
    helper.asAdministrator("UPDATE core.access_grant SET confirmed_at = NULL");
    if (signIn == SignIn.CONFIRMED_SIGNER) {
      callWith(endpoint, cookie + token)
          .then()
          .statusCode(403)
          .body("code", equalTo("not-allowed"));
    } else {
      assertThat(callWith(endpoint, cookie + token).statusCode()).isEqualTo(404);
    }
    practices.suspend(practice);
    callWith(endpoint, cookie + practices.openForm(practice))
        .then()
        .statusCode(403)
        .body("code", equalTo("practice-suspended"));
    // Whoever hasn't given the right date of birth isn't told what is the matter.
    token = practices.openForm(practice);
    helper.asAdministrator("UPDATE core.access_grant SET confirmed_at = NULL");
    callWith(endpoint, cookie + token)
        .then()
        .statusCode(403)
        .body(
            "code",
            equalTo(signIn == SignIn.CONFIRMED_SIGNER ? "not-allowed" : "not-possible-now"));
  }

  /**
   * The browser that has an Upload Link open reaches that link, and nothing else. Whatever is the
   * matter with the practice, nothing is open then, and only opening the link again says why.
   */
  @ParameterizedTest
  @MethodSource("endpoints")
  void whoeverHasALinkOpenReachesOnlyThatOne(Endpoints.Endpoint endpoint) {
    var signIn = endpoint.access().orElseThrow().signIn();
    if (isOpen(endpoint)) {
      return;
    }
    var practice = practices.add().one();
    practices.checkCompletely(practice, "0255501199");
    var cookie = practices.openLink(practice);
    var token = cookie.split("=1\\.")[1];
    // An ID that nothing has, for every one that names any.
    assertNothingOpen(endpoint, callWith(endpoint, cookie));
    if (signIn != SignIn.LINK_VISITOR) {
      assertNothingOpen(endpoint, call(endpoint, token));
      assertNothingOpen(endpoint, callWith(endpoint, SignInHelper.VISITOR + "=" + token));
      return;
    }
    var own =
        endpoint
            .path()
            .replace("{link}", practice.link().toString())
            .replace("{file}", practice.upload().toString());
    var reached = reachedWithoutBody(endpoint.path());
    assertThat(callWith(endpoint, own, cookie).statusCode()).isEqualTo(reached);
    // Nor by the name of another cookie, also when that is the one of another link.
    assertNotSignedIn(callWith(endpoint, own, SignInHelper.VISITOR + "=" + token));
    assertNotSignedIn(
        callWith(endpoint, own, SignInHelper.LINK_VISIT + UUID.randomUUID() + "=1." + token));
    practices.switchOff(practice);
    assertThat(callWith(endpoint, own, cookie).statusCode()).isEqualTo(reached);
    practices.suspend(practice);
    assertNotSignedIn(callWith(endpoint, own, cookie));
  }

  /**
   * The browser that has a public page open reaches that page, and nothing else. Every reason why
   * it can't be used has the same answer.
   */
  @ParameterizedTest
  @MethodSource("endpoints")
  void whoeverHasAPublicPageOpenReachesOnlyThatOne(Endpoints.Endpoint endpoint) {
    var signIn = endpoint.access().orElseThrow().signIn();
    if (isOpen(endpoint)) {
      return;
    }
    var practice = practices.add().one();
    practices.check(practice, "0255501199");
    var cookie = practices.openPage(practice);
    var token = cookie.split("=1\\.")[1];
    // An ID that nothing has, for every one that names any.
    assertNothingOpen(endpoint, callWith(endpoint, cookie));
    if (signIn != SignIn.PAGE_VISITOR) {
      assertNothingOpen(endpoint, call(endpoint, token));
      assertNothingOpen(endpoint, callWith(endpoint, SignInHelper.VISITOR + "=" + token));
      return;
    }
    var own = endpoint.path().replace("{page}", practice.publicPage().toString());
    // What needs a body is reached too, and then says that it is a bad request.
    assertThat(callWith(endpoint, own, cookie).statusCode())
        .isEqualTo(own.endsWith("/continue") ? 200 : 400);
    assertNothingOpen(endpoint, callWith(endpoint, own, SignInHelper.VISITOR + "=" + token));
    // Nor under the name of another page.
    var another = SignInHelper.PAGE_VISIT + UUID.randomUUID() + "=1." + token;
    assertNothingOpen(endpoint, callWith(endpoint, own, another));
    practices.switchOff(practice);
    assertNothingOpen(endpoint, callWith(endpoint, own, cookie));
    practices.suspend(practice);
    assertNothingOpen(endpoint, callWith(endpoint, own, cookie));
  }

  /** What an endpoint of a link says that was reached without a body. */
  private static int reachedWithoutBody(String path) {
    return switch (path.substring(path.lastIndexOf('/') + 1)) {
      case "answer", "reminder", "add", "part", "continue", "send", "confirm", "cancel" -> 400;
      // Its files can't be changed yet, none was refused or confirmed, and nothing was sent. And
      // nobody signed it on paper.
      case "paper-form", "finish", "remove", "leave-out", "take-back", "ask-again" -> 409;
      default -> 200;
    };
  }

  /**
   * What somebody hears who has nothing open there. A public page has one answer for everything.
   */
  private static void assertNothingOpen(Endpoints.Endpoint endpoint, Response answer) {
    if (endpoint.access().orElseThrow().signIn() == SignIn.PAGE_VISITOR) {
      answer.then().statusCode(404).body("code", equalTo("page-not-available"));
    } else if (isOfTheSupportView(endpoint)) {
      assertNoSuchAddress(answer);
    } else {
      assertNotSignedIn(answer);
    }
  }

  private static void assertNotSignedIn(Response answer) {
    answer.then().statusCode(401).body("code", equalTo("not-signed-in"));
  }

  private static void assertReaches(
      Endpoints.Endpoint endpoint, String token, Set<SignIn> reachable) {
    var answer = call(endpoint, token);
    var signIn = endpoint.access().orElseThrow().signIn();
    if (signIn == SignIn.RELEASED_LINK_VISITOR) {
      // It answers everybody, and says "no" to whoever is signed in to the staff app, too.
      assertThat(answer.statusCode()).isIn(200, 400);
      return;
    }
    if (isOfVisitors(endpoint)) {
      // Whoever is signed in to the staff app is nobody there.
      assertNothingOpen(endpoint, answer);
      return;
    }
    if (reachable.contains(endpoint.access().orElseThrow().signIn())) {
      // An empty body reaches the endpoint too, which then says that it is a bad request.
      if (signIn == SignIn.NONE && answer.statusCode() == 403) {
        // The same for every Upload Link that opens nothing.
        answer.then().body("code", equalTo("link-refused"));
      } else if (endpoint.path().contains("{")) {
        assertThat(answer.statusCode()).isIn(200, 204, 400, 404); // an ID that nothing has
      } else {
        assertThat(answer.statusCode()).isIn(200, 204, 400);
      }
    } else if (isOfTheSupportView(endpoint)) {
      assertNoSuchAddress(answer);
    } else {
      answer.then().statusCode(403).body("code", equalTo("not-allowed"));
    }
  }

  /** Exactly what anybody hears about an address that was never there. */
  private static void assertNoSuchAddress(Response answer) {
    var never = on(STAFF_HOST).get("/api/staff/never-there");
    assertThat(answer.statusCode()).isEqualTo(404).isEqualTo(never.statusCode());
    assertThat(answer.contentType()).isEqualTo(never.contentType());
    assertThat(answer.asString()).contains("not-found").isEqualTo(never.asString());
  }

  /** Nobody but the Super Admin learns that it is there, and not while helping either. */
  static boolean isOfTheSupportView(Endpoints.Endpoint endpoint) {
    return endpoint.path().startsWith("/api/staff/support/");
  }

  /**
   * Nobody is refused. The ones about a release look at the link and the browser themselves,
   * because the link has ended by then, and ReleaseNewsTest has the tests.
   */
  private static boolean isOpen(Endpoints.Endpoint endpoint) {
    var signIn = endpoint.access().orElseThrow().signIn();
    return signIn == SignIn.NONE || signIn == SignIn.RELEASED_LINK_VISITOR;
  }

  /** On the other host, where the session of a person and the header mean nothing. */
  private static boolean isOfVisitors(Endpoints.Endpoint endpoint) {
    var signIn = endpoint.access().orElseThrow().signIn();
    return signIn.isOfVisitors() || signIn == SignIn.LINK_VISITOR || signIn == SignIn.PAGE_VISITOR;
  }

  /** What the Super Admin sees only in the support view (FR-31): Requests, and who opened them. */
  private static boolean isHiddenFromSuperAdmin(Endpoints.Endpoint endpoint) {
    var path = endpoint.path();
    return path.contains("/{practice}/requests/")
        || path.contains("/{practice}/signing-packs/")
        || path.contains("/{practice}/needs-you");
  }

  private static Response call(Endpoints.Endpoint endpoint, String token) {
    return callWith(endpoint, SignInHelper.COOKIE + "=" + token);
  }

  private static int calls;

  private static Response callWith(Endpoints.Endpoint endpoint, String cookie) {
    return callWith(endpoint, endpoint.anyPath(), cookie);
  }

  private static Response callWith(Endpoints.Endpoint endpoint, String path, String cookie) {
    var host = hostOf(endpoint.path());
    return on(host)
        .header("Origin", "http://" + host)
        // So many calls from one address in one minute are refused, also to the tests after it.
        .header("X-Forwarded-For", "198.19.%d.%d".formatted(calls / 250 % 250, calls++ % 250))
        .header("Cookie", cookie)
        .contentType("application/json")
        .request(endpoint.method(), path);
  }

  @Test
  void anEndpointWithoutAccessIsRefusedAlsoForTheSuperAdmin() {
    var token = helper.signedIn(helper.account());
    for (var cookie : new String[] {"invented", token}) {
      on(STAFF_HOST)
          .header("Cookie", SignInHelper.COOKIE + "=" + cookie)
          .get("/api/staff/undeclared")
          .then()
          .statusCode(403)
          .body("code", equalTo("not-allowed"));
    }
    assertThat(UndeclaredResource.reached).isFalse();
  }
}
