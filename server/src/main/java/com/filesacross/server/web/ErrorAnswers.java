package com.filesacross.server.web;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.DatabaseException;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import java.util.Set;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.exc.MismatchedInputException;

/** Turns every error into the same kind of answer, without details. */
public class ErrorAnswers {

  /** Who isn't the Super Admin must not learn that there is anything at such an address. */
  private static final String SUPPORT = "/api/staff/support/";

  /** What the framework says about an address that exists, before anybody asks who calls it. */
  private static final Set<Integer> SAYS_THAT_IT_EXISTS = Set.of(405, 406, 415);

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
   * A body that isn't the JSON we expect. The error itself can repeat what was in it. Quarkus
   * answers a body that is nested too deep, or has a number that is too long, in the same way by
   * itself.
   */
  @ServerExceptionMapper({StreamReadException.class, MismatchedInputException.class})
  Response unreadable() {
    return answer(Problem.of(ProblemCode.BAD_REQUEST)).build();
  }

  /** The framework would answer this by itself, with the methods that there are. */
  @ServerRequestFilter(preMatching = true)
  void hideWhatIsThere(ContainerRequestContext request) {
    if (request.getMethod().equals(HttpMethod.OPTIONS)
        && request.getUriInfo().getPath().startsWith(SUPPORT)) {
      throw new NotFoundException();
    }
  }

  @ServerExceptionMapper
  Response fromFramework(WebApplicationException error, UriInfo address) {
    return fromFramework(error, address.getPath());
  }

  Response fromFramework(WebApplicationException error, String path) {
    var original = error.getResponse();
    var status = original.getStatus();
    if (SAYS_THAT_IT_EXISTS.contains(status) && path.startsWith(SUPPORT)) {
      return answer(Problem.ofStatus(404)).build();
    }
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
