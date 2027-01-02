package com.filesacross.server.access;

import com.filesacross.core.gate.RefusedException;
import com.filesacross.server.web.Problem;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

/** The same answers as {@link AccessFilter}, when the gate says no only during the work. */
public class RefusedAnswer {

  @ServerExceptionMapper
  Response refused(RefusedException error) {
    var problem = Problem.of(AccessFilter.problemOf(error.decision()));
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(problem).build();
  }
}
