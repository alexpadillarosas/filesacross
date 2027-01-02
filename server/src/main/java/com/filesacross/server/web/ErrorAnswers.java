package com.filesacross.server.web;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.DatabaseException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import java.util.List;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.exc.MismatchedInputException;

/** Turns every error into the same kind of answer, without details. */
public class ErrorAnswers {

  private final UnexpectedErrors unexpectedErrors;

  ErrorAnswers(UnexpectedErrors unexpectedErrors) {
    this.unexpectedErrors = unexpectedErrors;
  }

  @ServerExceptionMapper
  Response known(ProblemException error) {
    return answer(Problem.of(error.problem())).build();
  }

  @ServerExceptionMapper
  Response unavailable(TemporarilyUnavailableException error) {
    unexpectedErrors.recordUnavailable(error);
    return answer(Problem.of(ProblemCode.TEMPORARILY_UNAVAILABLE)).build();
  }

  @ServerExceptionMapper
  Response database(DatabaseException error) {
    if (!error.isUnavailable()) {
      return unexpected(error);
    }
    unexpectedErrors.recordUnavailable(error);
    return answer(Problem.of(ProblemCode.DATABASE_UNAVAILABLE)).build();
  }

  /**
   * A body that isn't the JSON we expect, or is nested too deep, or has a number that is too long.
   * The error itself can repeat what was in it.
   */
  @ServerExceptionMapper({
    StreamReadException.class,
    StreamConstraintsException.class,
    MismatchedInputException.class
  })
  Response unreadable() {
    return answer(Problem.of(ProblemCode.BAD_REQUEST)).build();
  }

  @ServerExceptionMapper
  Response fromFramework(WebApplicationException error) {
    var original = error.getResponse();
    var status = original.getStatus();
    if (status >= 500) {
      return unexpected(error);
    }
    var answer = status < 400 ? Response.status(status) : answer(Problem.ofStatus(status));
    for (var header : List.of(HttpHeaders.LOCATION, HttpHeaders.ALLOW)) {
      answer.header(header, original.getHeaderString(header));
    }
    return answer.build();
  }

  @ServerExceptionMapper
  Response unexpected(Throwable error) {
    unexpectedErrors.record(error);
    return answer(Problem.of(ProblemCode.INTERNAL_ERROR)).build();
  }

  private static ResponseBuilder answer(Problem problem) {
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(problem);
  }
}
