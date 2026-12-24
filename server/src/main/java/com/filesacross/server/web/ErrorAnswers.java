package com.filesacross.server.web;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import java.util.List;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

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
