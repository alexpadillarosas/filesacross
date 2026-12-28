package com.filesacross.server.access;

import com.filesacross.core.access.Grants;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.Role;
import com.filesacross.core.signin.Sessions;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.RequestLinks;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ResourceInfo;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;

/** Asks the gate before every endpoint, and refuses the ones that don't declare their access. */
public class AccessFilter {

  private static final Logger LOG = Logger.getLogger(AccessFilter.class);

  /**
   * What a practice has of these, the Super Admin can see only in the support view (FR-31).
   * Everywhere else they are "not found", as for another practice.
   */
  private static final Set<Action> HIDDEN_FROM_SUPER_ADMIN =
      EnumSet.of(
          Action.SEE_REQUEST,
          Action.CHANGE_REQUEST,
          Action.WITHDRAW_REQUEST,
          Action.CLOSE_REQUEST,
          Action.CHECK_PRIVATE_PERSON,
          Action.CHECK_SIGNER,
          Action.SEE_WHO_OPENED_REQUEST,
          Action.SHOW_SIGNING_CODE,
          Action.SEND_REQUEST,
          Action.UNDO_SENDING,
          Action.UNLOCK_LINK);

  /** What the path of an endpoint calls the ID of an Upload Link. */
  public static final String LINK = "link";

  private final Gate gate;
  private final Sessions sessions;
  private final CurrentCaller current;
  private final Grants grants;
  private final CurrentVisitor visitor;
  private final RequestLinks links;
  private final CurrentLinkVisitor linkVisitor;

  AccessFilter(
      Gate gate,
      Sessions sessions,
      CurrentCaller current,
      Grants grants,
      CurrentVisitor visitor,
      RequestLinks links,
      CurrentLinkVisitor linkVisitor) {
    this.gate = gate;
    this.sessions = sessions;
    this.current = current;
    this.grants = grants;
    this.visitor = visitor;
    this.links = links;
    this.linkVisitor = linkVisitor;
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
    if (access.signIn().isOfVisitors()) {
      checkVisitor(request, access.action());
      return;
    }
    if (access.signIn() == SignIn.LINK_VISITOR) {
      checkLinkVisitor(request, access.action());
      return;
    }
    // An open endpoint doesn't need to know who asks, and works while the database is down.
    var token =
        access.signIn() == SignIn.NONE ? null : TokenCookie.SESSION.tokenIn(request.getCookies());
    var session = sessions.find(token);
    var caller = session.map(Sessions.Found::caller).orElseGet(Caller.Visitor::new);
    var decision = gate.decide(caller, access.action());
    if (decision != Decision.ALLOWED) {
      throw new ProblemException(
          isHidden(caller, access.action()) ? ProblemCode.NOT_FOUND : problemOf(decision));
    }
    session.ifPresent(found -> current.set(found, token));
  }

  /** The session of a person means nothing here, and the one of a visitor nothing above. */
  private void checkVisitor(ContainerRequestContext request, Action action) {
    var token = TokenCookie.VISITOR.tokenIn(request.getCookies());
    var visit = grants.find(token);
    var caller = visit.<Caller>map(Grants.Visit::caller).orElseGet(Caller.Visitor::new);
    var decision = gate.decide(caller, action);
    if (decision != Decision.ALLOWED) {
      throw new ProblemException(problemOf(decision));
    }
    visit.ifPresent(found -> visitor.set(found, token));
  }

  /** Only for the link that this call names, whatever else the browser has open (Q-50). */
  private void checkLinkVisitor(ContainerRequestContext request, Action action) {
    var link = idIn(request.getUriInfo().getPathParameters().getFirst(LINK));
    var token = new LinkCookies(request.getCookies()).visit(link);
    var visit = links.find(link, token);
    var caller = visit.<Caller>map(RequestLinks.OpenVisit::caller).orElseGet(Caller.Visitor::new);
    var decision = gate.decide(caller, action);
    if (decision != Decision.ALLOWED) {
      throw new ProblemException(problemOf(decision));
    }
    visit.ifPresent(found -> linkVisitor.set(found, token));
  }

  private static UUID idIn(String path) {
    try {
      return UUID.fromString(path);
    } catch (IllegalArgumentException _) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private static boolean isHidden(Caller caller, Action action) {
    return caller instanceof Caller.Person person
        && person.role() == Role.SUPER_ADMIN
        && HIDDEN_FROM_SUPER_ADMIN.contains(action);
  }

  static ProblemCode problemOf(Decision refusal) {
    return switch (refusal) {
      case NOT_SIGNED_IN -> ProblemCode.NOT_SIGNED_IN;
      case PRACTICE_SUSPENDED -> ProblemCode.PRACTICE_SUSPENDED;
      case PRODUCT_OFF -> ProblemCode.PRODUCT_OFF;
      case PRACTICE_NOT_CHECKED -> ProblemCode.PRACTICE_NOT_CHECKED;
      case NOT_POSSIBLE_NOW -> ProblemCode.NOT_POSSIBLE_NOW;
      case NOT_ALLOWED -> ProblemCode.NOT_ALLOWED;
      case ALLOWED -> throw new IllegalArgumentException("This is no refusal");
    };
  }
}
