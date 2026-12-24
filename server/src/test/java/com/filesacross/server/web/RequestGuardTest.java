package com.filesacross.server.web;

import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.STAFF_ORIGIN;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.server.testing.ServerTest;
import io.restassured.response.Response;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@ServerTest
class RequestGuardTest {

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
