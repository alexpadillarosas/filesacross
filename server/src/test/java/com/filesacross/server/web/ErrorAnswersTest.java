package com.filesacross.server.web;

import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.server.testing.ServerTest;
import io.vertx.ext.web.Router;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@ServerTest
class ErrorAnswersTest {

  private static final String PRIVATE = "Invented Person 1980-02-03";

  @Inject ErrorAnswers answers;

  private final List<LogRecord> logged = new ArrayList<>();
  private final Handler recorder =
      new Handler() {
        @Override
        public void publish(LogRecord logRecord) {
          logged.add(logRecord);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  /** Routes that exist only in this test, for errors outside the endpoints. */
  void addRoutes(@Observes Router router) {
    router
        .route("/api/staff/test-failure")
        .order(1)
        .handler(context -> {
          throw new IllegalStateException(PRIVATE);
        });
    router.route("/api/staff/test-refusal").order(1).handler(context -> context.fail(413));
  }

  @BeforeEach
  void record() {
    Logger.getLogger("").addHandler(recorder);
  }

  @AfterEach
  void stopRecording() {
    Logger.getLogger("").removeHandler(recorder);
  }

  @Test
  void anUnexpectedErrorIsLoggedWithoutItsMessage() {
    var error = new IllegalStateException(PRIVATE, new IllegalArgumentException(PRIVATE));

    var answer = answers.unexpected(error);

    assertThat(answer.getStatus()).isEqualTo(500);
    assertThat(answer.getEntity()).isEqualTo(Problem.of(500, "internal-error"));
    assertThat(logged).hasSize(1);
    var thrown = logged.getFirst().getThrown();
    assertThat(thrown.getStackTrace()).isEqualTo(error.getStackTrace());
    assertThat(thrown).hasMessage(IllegalStateException.class.getName());
    assertThat(thrown).cause().hasMessage(IllegalArgumentException.class.getName());
  }

  @Test
  void frameworkErrorsBecomeStableCodes() {
    assertThat(codeOf(new NotFoundException(PRIVATE))).isEqualTo("not-found");
    assertThat(codeOf(new BadRequestException(PRIVATE))).isEqualTo("bad-request");
    assertThat(codeOf(new ClientErrorException(PRIVATE, 415))).isEqualTo("bad-request");
    assertThat(codeOf(new InternalServerErrorException(PRIVATE))).isEqualTo("internal-error");
  }

  @Test
  void errorsOutsideTheEndpointsTellNothing() {
    on(STAFF_HOST)
        .get("/api/staff/test-failure?name=Invented")
        .then()
        .statusCode(500)
        .contentType(Problem.MEDIA_TYPE);
    on(STAFF_HOST)
        .get("/api/staff/test-refusal")
        .then()
        .statusCode(413)
        .contentType(Problem.MEDIA_TYPE);

    assertThat(logged).isNotEmpty();
    for (var entry : logged) {
      assertThat(String.valueOf(entry.getMessage())).doesNotContain("Invented", "test-failure");
      assertThat(String.valueOf(entry.getThrown())).doesNotContain("Invented");
    }
  }

  private String codeOf(WebApplicationException error) {
    return ((Problem) answers.fromFramework(error).getEntity()).code();
  }
}
