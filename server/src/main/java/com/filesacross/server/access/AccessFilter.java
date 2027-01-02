package com.filesacross.server.access;

import com.filesacross.core.access.Grants;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.Role;
import com.filesacross.core.help.PracticeHelps;
import com.filesacross.core.help.PracticeHelps.Page;
import com.filesacross.core.pages.PublicPages;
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
   *
   * <p>Only what an endpoint declares is looked up here. {@link
   * Action#ASK_FOR_FILES_AFTER_COMPLETE} is none of these yet: its endpoint declares {@link
   * Action#SEND_REQUEST_AGAIN}, and the other one is asked once the status is known. It stands here
   * so that an endpoint of its own is hidden too.
   */
  private static final Set<Action> HIDDEN_FROM_SUPER_ADMIN =
      EnumSet.of(
          Action.SEE_REQUEST,
          Action.CHANGE_REQUEST,
          Action.WITHDRAW_REQUEST,
          Action.CLOSE_REQUEST,
          Action.REOPEN_REQUEST,
          Action.CHECK_PRIVATE_PERSON,
          Action.CHECK_SIGNER,
          Action.SEE_WHO_OPENED_REQUEST,
          Action.SHOW_SIGNING_CODE,
          Action.EMAIL_FORM,
          Action.PRINT_FORM,
          Action.ATTACH_PAPER_FORM,
          Action.SEND_REQUEST,
          Action.SEND_REQUEST_AGAIN,
          Action.UNDO_SENDING,
          Action.RESUME_REQUEST,
          Action.ADD_NOTE,
          Action.DELETE_NOTE,
          Action.UNLOCK_LINK,
          Action.PAUSE_REMINDERS,
          Action.EXTEND_LINK,
          Action.DOWNLOAD_RECORD,
          Action.CONFIRM_FILES,
          Action.CHOOSE_CALL_AGAIN,
          Action.END_CALL_TO_PERSON,
          Action.ASK_FOR_FILES_AFTER_COMPLETE);

  /**
   * Nobody but the Super Admin learns that there is a support view: no practice, no visitor and
   * nobody without a session, and not the Super Admin who acts in a practice. For all of them it is
   * an address that doesn't exist.
   */
  private static final Set<Action> HIDDEN_FROM_PRACTICES =
      EnumSet.of(
          Action.SEARCH_FOR_SUPPORT,
          Action.OPEN_FOR_SUPPORT,
          Action.SEE_SUPPORT_PROBLEMS,
          Action.SEE_SUPPORT_LOG);

  /**
   * The header with which one tab says that the Super Admin acts in a practice. It holds the ID of
   * an entry, which counts only with the session that made it. Which practice that is, the entry
   * says and never the request.
   */
  public static final String HELP = "FilesAcross-Help";

  /** What the path of an endpoint calls the ID of a practice. */
  private static final String PRACTICE = "practice";

  /** What the path of an endpoint calls the ID of an Upload Link. */
  public static final String LINK = "link";

  /** What the path of an endpoint calls the ID of a public page. */
  public static final String PAGE = "page";

  private final Gate gate;
  private final Sessions sessions;
  private final CurrentCaller current;
  private final Grants grants;
  private final CurrentVisitor visitor;
  private final RequestLinks links;
  private final CurrentLinkVisitor linkVisitor;
  private final PublicPages pages;
  private final CurrentPageVisitor pageVisitor;
  private final PracticeHelps helps;

  AccessFilter(
      Gate gate,
      Sessions sessions,
      CurrentCaller current,
      Grants grants,
      CurrentVisitor visitor,
      RequestLinks links,
      CurrentLinkVisitor linkVisitor,
      PublicPages pages,
      CurrentPageVisitor pageVisitor,
      PracticeHelps helps) {
    this.gate = gate;
    this.sessions = sessions;
    this.current = current;
    this.grants = grants;
    this.visitor = visitor;
    this.links = links;
    this.linkVisitor = linkVisitor;
    this.pages = pages;
    this.pageVisitor = pageVisitor;
    this.helps = helps;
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
    if (access.signIn() == SignIn.PAGE_VISITOR) {
      checkPageVisitor(request, access.action());
      return;
    }
    // An open endpoint doesn't need to know who asks, and works while the database is down.
    var token =
        access.signIn() == SignIn.NONE || access.signIn() == SignIn.RELEASED_LINK_VISITOR
            ? null
            : TokenCookie.SESSION.tokenIn(request.getCookies());
    var help = request.getHeaderString(HELP);
    var session = help == null ? sessions.find(token) : sessions.findHelping(token, entryIn(help));
    var caller = session.map(Sessions.Found::caller).orElseGet(Caller.Visitor::new);
    var decision = gate.decide(caller, access.action());
    if (decision != Decision.ALLOWED) {
      throw new ProblemException(
          isHidden(caller, access.action()) ? ProblemCode.NOT_FOUND : problemOf(decision));
    }
    session.ifPresent(found -> current.set(found, token));
    if (caller instanceof Caller.Helper helper) {
      checkHelper(request, access.action(), helper);
    }
  }

  /** What was looked at is recorded before it is given, and a change begins the time again. */
  private void checkHelper(ContainerRequestContext request, Action action, Caller.Helper helper) {
    var practice = request.getUriInfo().getPathParameters().getFirst(PRACTICE);
    if (practice != null && !helper.practice().id().equals(idIn(practice))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var page = Page.of(action);
    if (page.isPresent()) {
      helps.look(current.signedIn(), page.get());
    } else if (action.who() != Action.Who.ANY_SESSION && action != Action.STOP_HELPING) {
      helps.goOn(current.signedIn());
    }
  }

  /** Null for something that no entry can have. That is no reason to leave it out. */
  private static UUID entryIn(String header) {
    try {
      return UUID.fromString(header);
    } catch (IllegalArgumentException _) {
      return null;
    }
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

  /** Only for the page that this call names. Every refusal is the same, whatever the reason. */
  private void checkPageVisitor(ContainerRequestContext request, Action action) {
    var page = pageIn(request.getUriInfo().getPathParameters().getFirst(PAGE));
    var token = new PageCookies(request.getCookies()).token(page);
    var visit = pages.find(page, token);
    var caller = visit.<Caller>map(PublicPages.Visit::caller).orElseGet(Caller.Visitor::new);
    if (gate.decide(caller, action) != Decision.ALLOWED) {
      throw new ProblemException(ProblemCode.PAGE_NOT_AVAILABLE);
    }
    visit.ifPresent(found -> pageVisitor.set(found, token));
  }

  /** Null for something that no page can have. */
  private static UUID pageIn(String path) {
    try {
      return UUID.fromString(path);
    } catch (IllegalArgumentException _) {
      return null;
    }
  }

  private static UUID idIn(String path) {
    try {
      return UUID.fromString(path);
    } catch (IllegalArgumentException _) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private static boolean isHidden(Caller caller, Action action) {
    return HIDDEN_FROM_PRACTICES.contains(action) || isHiddenFromSuperAdmin(caller, action);
  }

  private static boolean isHiddenFromSuperAdmin(Caller caller, Action action) {
    return (caller instanceof Caller.Helper
            || caller instanceof Caller.Person person && person.role() == Role.SUPER_ADMIN)
        && HIDDEN_FROM_SUPER_ADMIN.contains(action);
  }

  static ProblemCode problemOf(Decision refusal) {
    return switch (refusal) {
      case NOT_SIGNED_IN -> ProblemCode.NOT_SIGNED_IN;
      case HELP_ENDED -> ProblemCode.HELP_ENDED;
      case PRACTICE_SUSPENDED -> ProblemCode.PRACTICE_SUSPENDED;
      case PRODUCT_OFF -> ProblemCode.PRODUCT_OFF;
      case PRACTICE_NOT_CHECKED -> ProblemCode.PRACTICE_NOT_CHECKED;
      case NOT_POSSIBLE_NOW -> ProblemCode.NOT_POSSIBLE_NOW;
      case NOT_ALLOWED -> ProblemCode.NOT_ALLOWED;
      case ALLOWED -> throw new IllegalArgumentException("This is no refusal");
    };
  }
}
