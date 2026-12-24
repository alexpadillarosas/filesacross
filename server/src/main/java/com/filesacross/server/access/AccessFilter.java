package com.filesacross.server.access;

import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.signin.Sessions;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ResourceInfo;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;

/** Asks the gate before every endpoint, and refuses the ones that don't declare their access. */
public class AccessFilter {

  private static final Logger LOG = Logger.getLogger(AccessFilter.class);

  private final Gate gate;
  private final Sessions sessions;
  private final CurrentCaller current;

  AccessFilter(Gate gate, Sessions sessions, CurrentCaller current) {
    this.gate = gate;
    this.sessions = sessions;
    this.current = current;
  }

  @ServerRequestFilter
  void check(ContainerRequestContext request, ResourceInfo endpoint) {
    var access = endpoint.getResourceMethod().getAnnotation(Access.class);
    if (access == null) {
      LOG.errorf(
          "%s.%s doesn't declare its access, so it is refused",
          endpoint.getResourceClass().getName(), endpoint.getResourceMethod().getName());
      throw new ProblemException(ProblemCode.NOT_ALLOWED);
    }
    // An open endpoint doesn't need to know who asks, and works while the database is down.
    var token =
        access.signIn() == SignIn.NONE ? null : TokenCookie.SESSION.tokenIn(request.getCookies());
    var session = sessions.find(token);
    var caller = session.map(Sessions.Found::caller).orElseGet(Caller.Visitor::new);
    var decision = gate.decide(caller, access.action());
    if (decision != Decision.ALLOWED) {
      throw new ProblemException(problemOf(decision));
    }
    session.ifPresent(found -> current.set(found, token));
  }

  static ProblemCode problemOf(Decision refusal) {
    return switch (refusal) {
      case NOT_SIGNED_IN -> ProblemCode.NOT_SIGNED_IN;
      case PRACTICE_SUSPENDED -> ProblemCode.PRACTICE_SUSPENDED;
      case PRODUCT_OFF -> ProblemCode.PRODUCT_OFF;
      case PRACTICE_NOT_CHECKED -> ProblemCode.PRACTICE_NOT_CHECKED;
      case NOT_ALLOWED -> ProblemCode.NOT_ALLOWED;
      case ALLOWED -> throw new IllegalArgumentException("This is no refusal");
    };
  }
}
