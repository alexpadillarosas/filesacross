package com.filesacross.server.web;

import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.on;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.server.testing.ServerTest;
import io.vertx.ext.web.Router;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.RedirectionException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.net.SocketException;
import java.net.URI;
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

  /** Any address that isn't hidden. */
  private static final String ELSEWHERE = "/api/staff/session";

  @Inject ErrorAnswers answers;
  @Inject Transactions transactions;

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
    router.route("/api/staff/test-silent-failure").order(1).handler(context -> context.fail(502));
    router
        .route("/api/staff/test-half-answer")
        .order(1)
        .handler(context ->
            context
                .response()
                .setChunked(true)
                .write("half")
                .onComplete(written -> context.fail(new IllegalStateException(PRIVATE))));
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
    assertThat(answer.getEntity()).isEqualTo(new Problem("about:blank", 500, "internal-error"));
    assertThat(logged).hasSize(1);
    var thrown = logged.getFirst().getThrown();
    assertThat(thrown.getStackTrace()).isEqualTo(error.getStackTrace());
    assertThat(thrown).hasMessage(IllegalStateException.class.getName());
    assertThat(thrown).cause().hasMessage(IllegalArgumentException.class.getName());
  }

  @Test
  void whatIsUnavailableIsOneLineInTheLog() {
    var silent = new SocketException(PRIVATE);

    var service = answers.unavailable(new TemporarilyUnavailableException("No answer", silent));

    assertThat(service.getEntity())
        .isEqualTo(new Problem("about:blank", 503, "temporarily-unavailable"));
    assertThat(logged).hasSize(1);
    assertThat(logged.getFirst().getThrown()).isNull();
    assertThat(logged.getFirst().getMessage()).contains("No answer").doesNotContain(PRIVATE, "\n");
  }

  @Test
  void aStatementThatTheDatabaseRefusesIsOurOwnMistake() {
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.NONE,
                connection -> connection.prepareStatement("DROP TABLE core.person").execute()))
        .isInstanceOfSatisfying(
            DatabaseException.class,
            error -> assertThat(answers.database(error).getStatus()).isEqualTo(500));
  }

  @Test
  void frameworkErrorsBecomeStableCodes() {
    assertThat(codeOf(new NotFoundException(PRIVATE))).isEqualTo("not-found");
    assertThat(codeOf(new BadRequestException(PRIVATE))).isEqualTo("bad-request");
    assertThat(codeOf(new ClientErrorException(PRIVATE, 415))).isEqualTo("unsupported-media-type");
    assertThat(codeOf(new ClientErrorException(PRIVATE, 413))).isEqualTo("too-large");
    for (var status : List.of(401, 403, 406, 409, 429)) {
      assertThat(codeOf(new ClientErrorException(PRIVATE, status))).isEqualTo("request-refused");
      assertThat(answers.fromFramework(new ClientErrorException(status), ELSEWHERE).getStatus())
          .isEqualTo(status);
    }
    assertThat(codeOf(new InternalServerErrorException(PRIVATE))).isEqualTo("internal-error");
  }

  @Test
  void errorsOutsideTheEndpointsTellNothing() {
    assertProblem("/api/staff/test-failure?name=Invented", 500, "internal-error");
    assertProblem("/api/staff/test-refusal", 413, "too-large");
    assertProblem("/api/staff/test-silent-failure", 500, "internal-error");

    assertThat(logged).isNotEmpty();
    for (var entry : logged) {
      assertThat(String.valueOf(entry.getMessage())).doesNotContain("Invented", "test-failure");
      assertThat(String.valueOf(entry.getThrown())).doesNotContain("Invented");
    }
  }

  private static void assertProblem(String path, int status, String code) {
    on(STAFF_HOST)
        .get(path)
        .then()
        .statusCode(status)
        .contentType(Problem.MEDIA_TYPE)
        .body("type", equalTo("about:blank"))
        .body("status", equalTo(status))
        .body("code", equalTo(code))
        .body("size()", equalTo(3));
  }

  @Test
  void aFailureWithoutAnErrorIsLoggedWithItsStatus() {
    on(STAFF_HOST).get("/api/staff/test-silent-failure").then().statusCode(500);

    assertThat(logged)
        .extracting(LogRecord::getMessage)
        .containsExactly("Unexpected failure with status 502");
  }

  @Test
  void anAnswerThatFailsHalfwayIsBrokenOffAndNotCompleted() {
    assertThatThrownBy(() -> on(STAFF_HOST).get("/api/staff/test-half-answer").asString())
        .hasStackTraceContaining("org.apache.http");

    assertThat(logged).hasSize(1);
    assertThat(logged.getFirst().getThrown()).hasMessage(IllegalStateException.class.getName());
  }

  @Test
  void aRedirectKeepsItsAddressAndARefusedMethodTheAllowedOnes() {
    var redirect =
        answers.fromFramework(new RedirectionException(303, URI.create("/elsewhere")), ELSEWHERE);
    assertThat(redirect.getStatus()).isEqualTo(303);
    assertThat(redirect.getHeaderString("Location")).isEqualTo("/elsewhere");
    assertThat(redirect.getEntity()).isNull();

    var refused =
        answers.fromFramework(
            new NotAllowedException(Response.status(405).allow("GET", "HEAD").build()), ELSEWHERE);
    assertThat(refused.getHeaderString("Allow")).contains("GET", "HEAD");
    assertThat(refused.getEntity()).isInstanceOf(Problem.class);
  }

  private String codeOf(WebApplicationException error) {
    return ((Problem) answers.fromFramework(error, ELSEWHERE).getEntity()).code();
  }
}
