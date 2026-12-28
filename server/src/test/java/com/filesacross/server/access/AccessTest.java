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
import java.util.Set;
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
              case NONE -> Action.Who.ANYONE;
              case ANY_SESSION -> Action.Who.ANY_SESSION;
              case CONNECTING_APP -> Action.Who.CONNECTING_APP;
              case SAVING_CODES -> Action.Who.SAVING_CODES;
              case SAVING_CODES_OR_SIGNED_IN -> Action.Who.SAVING_CODES_OR_SIGNED_IN;
              case SIGNED_IN -> Action.Who.SIGNED_IN;
              case PERSON_OF_PRACTICE -> Action.Who.PERSON_OF_PRACTICE;
              case PRACTICE_ADMIN -> Action.Who.PRACTICE_ADMIN;
              case SUPER_ADMIN -> Action.Who.SUPER_ADMIN;
              case SIGNER -> Action.Who.SIGNER;
              case CONFIRMED_SIGNER -> Action.Who.CONFIRMED_SIGNER;
              case LINK_VISITOR -> Action.Who.CONFIRMED_LINK_HOLDER;
            });
  }

  @ParameterizedTest
  @MethodSource("endpoints")
  void withoutASignInOnlyTheOpenOnesAnswer(Endpoints.Endpoint endpoint) {
    var answer = call(endpoint, "invented");
    if (endpoint.access().orElseThrow().signIn() == SignIn.NONE) {
      assertThat(answer.statusCode()).isNotEqualTo(401);
    } else {
      answer.then().statusCode(401).body("code", equalTo("not-signed-in"));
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
            SignIn.SUPER_ADMIN));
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
      if (entry.work() == Work.SENDING && reachable.contains(entry.signIn())) {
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
          && Set.of(Work.NEW, Work.SENDING, Work.OPEN, Work.SHOWN_TO_VISITORS)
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
    if (signIn == SignIn.NONE) {
      return;
    }
    var practice = practices.add().one();
    var cookie = SignInHelper.VISITOR + "=";
    if (!signIn.isOfVisitors()) {
      practices.check(practice, "0255501199");
      assertNotSignedIn(callWith(endpoint, cookie + practices.openForm(practice)));
      // Nor does it help to call it by the name of the other one.
      assertNotSignedIn(call(endpoint, practices.openForm(practice)));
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
    if (signIn == SignIn.NONE) {
      return;
    }
    var practice = practices.add().one();
    practices.checkCompletely(practice, "0255501199");
    var cookie = practices.openLink(practice);
    var token = cookie.split("=1\\.")[1];
    // An ID that nothing has, for every one that names any.
    assertNotSignedIn(callWith(endpoint, cookie));
    if (signIn != SignIn.LINK_VISITOR) {
      assertNotSignedIn(call(endpoint, token));
      assertNotSignedIn(callWith(endpoint, SignInHelper.VISITOR + "=" + token));
      return;
    }
    var own = endpoint.path().replace("{link}", practice.link().toString());
    assertThat(callWith(endpoint, own, cookie).statusCode()).isEqualTo(200);
    // Nor by the name of another cookie, also when that is the one of another link.
    assertNotSignedIn(callWith(endpoint, own, SignInHelper.VISITOR + "=" + token));
    assertNotSignedIn(
        callWith(
            endpoint, own, SignInHelper.LINK_VISIT + java.util.UUID.randomUUID() + "=1." + token));
    practices.switchOff(practice);
    assertThat(callWith(endpoint, own, cookie).statusCode()).isEqualTo(200);
    practices.suspend(practice);
    assertNotSignedIn(callWith(endpoint, own, cookie));
  }

  private static void assertNotSignedIn(Response answer) {
    answer.then().statusCode(401).body("code", equalTo("not-signed-in"));
  }

  private static void assertReaches(
      Endpoints.Endpoint endpoint, String token, Set<SignIn> reachable) {
    var answer = call(endpoint, token);
    var signIn = endpoint.access().orElseThrow().signIn();
    if (signIn.isOfVisitors() || signIn == SignIn.LINK_VISITOR) {
      // Whoever is signed in to the staff app is nobody there.
      assertNotSignedIn(answer);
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
    } else {
      answer.then().statusCode(403).body("code", equalTo("not-allowed"));
    }
  }

  /** What the Super Admin sees only in the support view (FR-31): Requests, and who opened them. */
  private static boolean isHiddenFromSuperAdmin(Endpoints.Endpoint endpoint) {
    var path = endpoint.path();
    return path.contains("/{practice}/requests/") || path.contains("/{practice}/signing-packs/");
  }

  private static Response call(Endpoints.Endpoint endpoint, String token) {
    return callWith(endpoint, SignInHelper.COOKIE + "=" + token);
  }

  private static Response callWith(Endpoints.Endpoint endpoint, String cookie) {
    return callWith(endpoint, endpoint.anyPath(), cookie);
  }

  private static Response callWith(Endpoints.Endpoint endpoint, String path, String cookie) {
    var host = hostOf(endpoint.path());
    return on(host)
        .header("Origin", "http://" + host)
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
