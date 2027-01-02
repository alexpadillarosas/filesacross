package com.filesacross.server.web;

import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.STAFF_ORIGIN;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.TestClock;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@ServerTest
class RequestGuardTest {

  @Inject TestClock clock;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/staff/status",
        "/api/visitor/../staff/status",
        "/api/visitor/%2e%2e/staff/status",
        "/api/visitor/..%2fstaff/status",
        "/api/visitor/..;/staff/status",
        "/api/%73taff/status",
        "//api/staff/status",
        "/api/staff;a=b/status",
        "/api/visitor",
        "/",
        "/q/openapi",
        "/q/openapi-staff",
        "/q/health",
        "/api/visitor/unknown"
      })
  void theVisitorAddressReachesNothingElse(String path) {
    assertProblem(on(VISITOR_HOST).get(path), 404, "not-found");
  }

  @Test
  void theHostIsComparedWithoutCapitals() {
    on(STAFF_HOST.toUpperCase(java.util.Locale.ROOT))
        .get("/api/staff/status")
        .then()
        .statusCode(200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE", "TRACE", "INVENTED"})
  void aChangeNeedsItsOwnOrigin(String method) {
    assertProblem(on(STAFF_HOST).request(method, "/api/staff/status"), 403, "origin-not-allowed");

    for (var origin :
        List.of(VISITOR_ORIGIN, "null", "https://elsewhere.example", STAFF_ORIGIN + ".example")) {
      assertProblem(
          on(STAFF_HOST).header("Origin", origin).request(method, "/api/staff/status"),
          403,
          "origin-not-allowed");
    }
  }

  @ParameterizedTest
  @CsvSource({"POST", "DELETE"})
  void aChangeFromItsOwnOriginReachesTheEndpoints(String method) {
    var answer = on(STAFF_HOST).header("Origin", STAFF_ORIGIN).request(method, "/api/staff/status");

    assertProblem(answer, 405, "method-not-allowed");
  }

  @Test
  void everyAnswerHasTheSecurityHeaders() {
    for (var answer :
        List.of(
            on(STAFF_HOST).get("/api/staff/status"),
            on(STAFF_HOST).get("/api/staff/unknown"),
            on(VISITOR_HOST).get("/api/staff/status"),
            on(STAFF_HOST).post("/api/staff/status"))) {
      answer
          .then()
          .header("Cache-Control", "no-store")
          .header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
          .header("Cross-Origin-Resource-Policy", "same-origin")
          .header("Referrer-Policy", "no-referrer")
          .header("Strict-Transport-Security", "max-age=31536000")
          .header("X-Content-Type-Options", "nosniff")
          .header("X-Frame-Options", "DENY")
          .header("FilesAcross-Version", "development");
      assertThat(answer.getHeader("Server")).isNull();
    }
  }

  /**
   * From Story 2.4: a flood of visitors takes nothing from Staff, and nothing from the database.
   */
  @Test
  void visitorsFromOneAddressCannotCallWithoutEnd() {
    try {
      clock.stopAt(Instant.parse("2026-12-24T01:00:15Z"));
      // Another site can't use them up for everybody at that address.
      for (var other : List.of("cross-site", "same-site")) {
        for (var call = 0; call < 5; call++) {
          assertProblem(visitorFrom("192.0.2.77", other), 403, "origin-not-allowed");
        }
      }
      for (var call = 0; call < CallLimit.CALLS_PER_MINUTE; call++) {
        visitorFrom("192.0.2.77", call % 2 == 0 ? null : "same-origin").then().statusCode(200);
      }
      var refused = visitorFrom("192.0.2.77");
      assertProblem(refused, 429, "too-many-calls");
      refused.then().header("Cache-Control", "no-store").header("Retry-After", "45");
      on(STAFF_HOST)
          .header("X-Forwarded-For", "192.0.2.77")
          .get("/api/staff/status")
          .then()
          .statusCode(200);
      clock.forward(Duration.ofMinutes(1));
      visitorFrom("192.0.2.77").then().statusCode(200);
    } finally {
      clock.runNormally();
    }
  }

  private static Response visitorFrom(String address) {
    return visitorFrom(address, null);
  }

  /**
   * @param site what the browser says about where the call comes from, or null
   */
  private static Response visitorFrom(String address, String site) {
    var request = on(VISITOR_HOST).header("X-Forwarded-For", address);
    if (site != null) {
      request.header("Sec-Fetch-Site", site);
    }
    return request.get("/api/visitor/status");
  }

  private static void assertProblem(Response answer, int status, String code) {
    answer
        .then()
        .statusCode(status)
        .contentType(Problem.MEDIA_TYPE)
        .body("type", equalTo("about:blank"))
        .body("status", equalTo(status))
        .body("code", equalTo(code))
        .body("size()", equalTo(3));
  }
}
