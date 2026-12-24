package com.filesacross.server.web;

import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.server.testing.ServerTest;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.Test;

@ServerTest
class StatusTest {

  @Test
  void bothAppsHearThatTheSystemIsRunning() {
    assertRunning(STAFF_HOST, "/api/staff/status");
    assertRunning(VISITOR_HOST, "/api/visitor/status");
  }

  private static void assertRunning(String host, String path) {
    var body =
        on(host)
            .get(path)
            .then()
            .statusCode(200)
            .contentType(ContentType.JSON)
            .extract()
            .asString();
    assertThat(body).isEqualTo("{\"status\":\"running\",\"version\":\"development\"}");
  }

  @Test
  void withoutTheDatabaseThereIsNoStatusOnlyAProblem() {
    assertThatThrownBy(() -> SystemStatus.when(false, "any"))
        .isInstanceOfSatisfying(
            ProblemException.class,
            error -> assertThat(error.problem()).isEqualTo(ProblemCode.DATABASE_UNAVAILABLE));
  }
}
