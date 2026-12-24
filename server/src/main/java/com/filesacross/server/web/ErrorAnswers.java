package com.filesacross.server.web;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.util.Arrays;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

/** Turns every error into the same kind of answer, without details. */
public class ErrorAnswers {

  private final UnexpectedErrors unexpectedErrors;

  ErrorAnswers(UnexpectedErrors unexpectedErrors) {
    this.unexpectedErrors = unexpectedErrors;
  }

  @ServerExceptionMapper
  Response known(ProblemException error) {
    return answer(error.problem().status(), error.problem().code());
  }

  @ServerExceptionMapper
  Response fromFramework(WebApplicationException error) {
    var status = error.getResponse().getStatus();
    if (status >= 500) {
      return unexpected(error);
    }
    return Arrays.stream(ProblemCode.values())
        .filter(problem -> problem.status() == status && problem != ProblemCode.ORIGIN_NOT_ALLOWED)
        .findFirst()
        .map(problem -> answer(status, problem.code()))
        .orElseGet(() -> answer(status, ProblemCode.BAD_REQUEST.code()));
  }

  @ServerExceptionMapper
  Response unexpected(Throwable error) {
    unexpectedErrors.record(error);
    return answer(ProblemCode.INTERNAL_ERROR.status(), ProblemCode.INTERNAL_ERROR.code());
  }

  private static Response answer(int status, String code) {
    return Response.status(status)
        .type(Problem.MEDIA_TYPE)
        .entity(Problem.of(status, code))
        .build();
  }
}
