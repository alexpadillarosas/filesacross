package com.filesacross.server.access;

import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.hostOf;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.gate.Action;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Q-2: every endpoint is tried without a sign-in and with each role that exists. */
@ServerTest
class AccessTest {

  @Inject SignInHelper helper;
  @Inject TestClock clock;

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
              case SUPER_ADMIN -> Action.Who.SUPER_ADMIN;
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
  void theSuperAdminReachesEveryOne(Endpoints.Endpoint endpoint) {
    var token = helper.signedIn(helper.account());
    // An empty body reaches the endpoint too, which then says that it is a bad request.
    assertThat(call(endpoint, token).statusCode()).isIn(200, 204, 400);
  }

  private static Response call(Endpoints.Endpoint endpoint, String token) {
    var host = hostOf(endpoint.path());
    return on(host)
        .header("Origin", "http://" + host)
        .header("Cookie", SignInHelper.COOKIE + "=" + token)
        .contentType("application/json")
        .request(endpoint.method(), endpoint.path());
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
