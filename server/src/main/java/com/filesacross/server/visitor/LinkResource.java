package com.filesacross.server.visitor;

import com.filesacross.core.access.Grants.TimeLeft;
import com.filesacross.core.access.LinkVisitor;
import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.SecretToken;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentLinkVisitor;
import com.filesacross.server.access.LinkCookies;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.server.web.VisitorAddress;
import com.filesacross.transfers.requests.LinkAnswer;
import com.filesacross.transfers.requests.RequestLinks;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * An Upload Link, which an Old Practice has from an email. Every call names it by its ID, which is
 * no secret, because one browser can have several open. The token of the link and the code travel
 * in a body, never in an address. Nothing here says anything about the Patient: only {@link
 * SentRequestResource} does.
 */
@Path("/api/visitor/links")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class LinkResource {

  private static final Pattern OURS = Pattern.compile("[A-Za-z0-9_-]{43}");

  /** Long enough for every count of wrong codes. */
  private static final Duration FOR_COUNTING = Duration.ofDays(1);

  /**
   * @param token what stands in the address after "#"
   * @param reopen whether a browser that is remembered has the link open then. Only when somebody
   *     wants that, and not when the page asks by itself
   */
  @Schema(requiredProperties = {"token", "reopen"})
  public record OpenLinkRequest(String token, Boolean reopen) {}

  /**
   * @param reopen as above
   */
  @Schema(requiredProperties = "reopen")
  public record ResumeLinkRequest(Boolean reopen) {}

  /**
   * @param codesSent as the page shows it, so that a repeat sends nothing more while one works
   */
  @Schema(requiredProperties = {"token", "codesSent"})
  public record LinkCodeRequest(String token, Integer codesSent) {}

  /**
   * @param code as typed or pasted
   * @param remember whether this browser shall need no code for this link next time
   */
  @Schema(requiredProperties = {"token", "code", "remember"})
  public record EnterLinkCodeRequest(String token, String code, Boolean remember) {}

  /**
   * @param name of the practice that asks for the Record
   * @param phone as people write it
   */
  @Schema(
      name = "AskingPractice",
      requiredProperties = {"name", "phone"})
  public record AskingPracticeAnswer(String name, String phone) {}

  /**
   * @param secondsLeft until the link closes in this browser, unless the visitor does something
   * @param secondsUntilWarning until the page must say so
   */
  @Schema(
      name = "LinkTime",
      requiredProperties = {"secondsLeft", "secondsUntilWarning"})
  public record LinkTimeAnswer(long secondsLeft, long secondsUntilWarning) {

    private static LinkTimeAnswer of(TimeLeft time) {
      return new LinkTimeAnswer(
          time.untilEnd().plusMillis(999).toSeconds(), time.untilWarning().toSeconds());
    }
  }

  /**
   * What a link is good for. The page of the Request says itself when its time is over, and that is
   * open only after the code. So whoever has nothing but the link hears that it works as long as a
   * code opens it. The same holds for a link that is only for adding a missing file by now: this is
   * said only while it is open in this browser.
   */
  @Schema(name = "ShownLinkState")
  public enum ShownState {
    WORKS,
    FOR_MISSING_FILE,
    ON_HOLD,
    ENDED,
    STOPPED,
    LOCKED,
    EXPIRED;

    private static ShownState of(LinkAnswer.Shown shown) {
      if (shown.isForMissingFile()) {
        return FOR_MISSING_FILE;
      }
      return switch (shown.state()) {
        case WORKS, FINISHING, ADDING -> WORKS;
        case ON_HOLD -> ON_HOLD;
        case ENDED -> ENDED;
        case STOPPED -> STOPPED;
        case LOCKED -> LOCKED;
        case EXPIRED -> EXPIRED;
      };
    }
  }

  /**
   * @param link names it in every other call
   * @param practice left out while nobody may know it
   * @param codesSent to send back with the next press for a code
   * @param codeOpen whether a code that was sent before still works
   * @param rememberDays for how long a browser can be remembered, or 0 when none is
   * @param codeSent whether this call sent a code
   * @param visit left out unless the link is open in this browser
   */
  @Schema(
      name = "ShownLink",
      requiredProperties = {"link", "state", "codesSent", "codeOpen", "rememberDays", "codeSent"})
  public record ShownLinkAnswer(
      UUID link,
      ShownState state,
      AskingPracticeAnswer practice,
      int codesSent,
      boolean codeOpen,
      int rememberDays,
      boolean codeSent,
      LinkTimeAnswer visit) {}

  /**
   * A {@link Problem} with what the page says about it.
   *
   * @param triesLeft by this visitor, only for a wrong code
   * @param nextAt when it is possible again, only when there were too many
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record LinkProblem(
      String type, int status, String code, Integer triesLeft, Instant nextAt) {}

  private final RequestLinks links;
  private final CurrentLinkVisitor visitor;
  private final Clock clock;

  LinkResource(RequestLinks links, CurrentLinkVisitor visitor, Clock clock) {
    this.links = links;
    this.visitor = visitor;
    this.clock = clock;
  }

  /** Shows who asks. It sends nothing, because email security software opens links by itself. */
  @POST
  @Path("open")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_LINK, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "What the link is good for now. It is open already in a browser that has it open or is remembered",
      content = @Content(schema = @Schema(implementation = ShownLinkAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "link-refused, the same for whatever opens nothing, and for a link that this call doesn't name",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response openLink(@Context HttpHeaders headers, OpenLinkRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var token = ProblemException.unlessPresent(asked.token());
    var reopens = ProblemException.unlessPresent(asked.reopen());
    var cookies = new Cookies(headers);
    return answer(links.open(token, reopens, cookies.links()), cookies);
  }

  /** The same for a page that was loaded again, and doesn't have the link any more. */
  @POST
  @Path("{link}/resume")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_LINK, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "As above",
      content = @Content(schema = @Schema(implementation = ShownLinkAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "link-refused, for whatever this browser has neither open nor remembered",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response resumeLink(
      @Context HttpHeaders headers, @PathParam("link") UUID link, ResumeLinkRequest request) {
    var reopens = ProblemException.unlessPresent(ProblemException.unlessPresent(request).reopen());
    var cookies = new Cookies(headers);
    return answer(links.resume(link, reopens, cookies.links()), cookies);
  }

  /** Sends a code to the address that the link went to, and nowhere else. */
  @POST
  @Path("{link}/code")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_LINK, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "It is on its way, or an earlier one was already when the page didn't know that",
      content = @Content(schema = @Schema(implementation = ShownLinkAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "link-refused, the same for whatever opens nothing, and for a link that this call doesn't name",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "link-changed, when it doesn't work now. Opening it again says why",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "code-limit. Nothing was sent",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response sendLinkCode(
      @Context HttpHeaders headers, @PathParam("link") UUID link, LinkCodeRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var cookies = new Cookies(headers);
    return answer(
        links.sendCode(
            link,
            ProblemException.unlessPresent(asked.token()),
            ProblemException.unlessPresent(asked.codesSent()),
            cookies.links()),
        cookies);
  }

  /** Opens the link in this browser. */
  @POST
  @Path("{link}/enter")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_LINK, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "It is open in this browser",
      content = @Content(schema = @Schema(implementation = ShownLinkAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "link-refused, the same for whatever opens nothing, and for a link that this call doesn't name",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "link-changed, when it doesn't work now, or was locked by this try. Opening it again says why",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description =
          "not-a-code or cookies-needed, which aren't counted, wrong-code, or code-too-old when no code works any more or this one was used. After cookies-needed, the page tries once more with the cookie that came with it",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "too-many-tries. Only this visitor must wait",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. The try can be counted all the same",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response enterLinkCode(
      @Context HttpHeaders headers,
      @Context HttpServerRequest http,
      @PathParam("link") UUID link,
      EnterLinkCodeRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var token = ProblemException.unlessPresent(asked.token());
    var code = ProblemException.unlessPresent(asked.code());
    var isRemembered = ProblemException.unlessPresent(asked.remember());
    var cookies = new Cookies(headers);
    var lasting = cookies.lasting();
    if (lasting == null) {
      // Either it got too old, or the browser keeps none. Then the visit would be lost at once,
      // with
      // a code used up. It gets another one, and the next try shows which it is.
      return cookies.withLasting(problemOf(ProblemCode.COOKIES_NEEDED, null, null)).build();
    }
    var answer =
        links.enter(
            link,
            token,
            code,
            isRemembered,
            cookies.links(),
            new LinkVisitor(lasting, VisitorAddress.of(http)));
    return answer instanceof LinkAnswer.Shown shown
        ? withIssued(Response.ok(body(shown)), shown, cookies, clock.instant()).build()
        : answer(answer, cookies);
  }

  /** The page asks by itself, so it doesn't keep the link open. */
  @GET
  @Path("{link}")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.GO_ON_WITH_LINK, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "The time that is left",
      content = @Content(schema = @Schema(implementation = LinkTimeAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description =
          "not-signed-in, when the link isn't open in this browser any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, for what is no ID",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public LinkTimeAnswer seeLink(@PathParam("link") UUID link) {
    return time(false);
  }

  /** The visitor did something, or needs more time. The time begins again. */
  @POST
  @Path("{link}/active")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.GO_ON_WITH_LINK, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "The new time",
      content = @Content(schema = @Schema(implementation = LinkTimeAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description =
          "not-signed-in, when the link isn't open in this browser any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, for what is no ID",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public LinkTimeAnswer keepLinkOpen(@PathParam("link") UUID link) {
    return time(true);
  }

  private LinkTimeAnswer time(boolean isActivity) {
    return links
        .look(visitor.visit(), visitor.token(), isActivity)
        .map(LinkTimeAnswer::of)
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_SIGNED_IN));
  }

  /** Closes this one link in this browser. A browser that is remembered stays so. */
  @POST
  @Path("{link}/leave")
  @Access(action = Action.LEAVE_LINK, signIn = SignIn.NONE)
  @APIResponse(responseCode = "204", description = "It isn't open in this browser")
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public void leaveLink(@Context HttpHeaders headers, @PathParam("link") UUID link) {
    links.leave(link, new LinkCookies(headers.getCookies()).visit(link));
  }

  private Response answer(LinkAnswer answer, Cookies cookies) {
    return switch (answer) {
      case LinkAnswer.Shown shown ->
          cookies
              .withLasting(withIssued(Response.ok(body(shown)), shown, cookies, clock.instant()))
              .build();
      case LinkAnswer.Unknown() -> throw new ProblemException(ProblemCode.LINK_REFUSED);
      case LinkAnswer.Changed() -> throw new ProblemException(ProblemCode.LINK_CHANGED);
      case LinkAnswer.NotACode() -> throw new ProblemException(ProblemCode.NOT_A_CODE);
      case LinkAnswer.CodeTooOld() -> throw new ProblemException(ProblemCode.CODE_TOO_OLD);
      case LinkAnswer.WrongCode(var left) -> problem(ProblemCode.WRONG_CODE, left, null);
      case LinkAnswer.CodeLimit(var nextAt) -> problem(ProblemCode.CODE_LIMIT, null, nextAt);
      case LinkAnswer.Blocked(var until) -> problem(ProblemCode.TOO_MANY_TRIES, null, until);
    };
  }

  static Response.ResponseBuilder withIssued(
      Response.ResponseBuilder answer, LinkAnswer.Shown shown, Cookies cookies, Instant now) {
    for (var cookie : cookies.links().keeping(shown.link(), shown.issued(), now)) {
      answer.header(HttpHeaders.SET_COOKIE, cookie);
    }
    return answer;
  }

  static ShownLinkAnswer body(LinkAnswer.Shown shown) {
    return new ShownLinkAnswer(
        shown.link(),
        ShownState.of(shown),
        shown.practiceName() == null
            ? null
            : new AskingPracticeAnswer(shown.practiceName(), shown.practicePhone()),
        shown.codesSent(),
        shown.isCodeOpen(),
        shown.rememberDays(),
        shown.isSent(),
        shown.visit() == null ? null : LinkTimeAnswer.of(shown.visit()));
  }

  private static Response problem(ProblemCode problem, Integer triesLeft, Instant nextAt) {
    return problemOf(problem, triesLeft, nextAt).build();
  }

  static Response.ResponseBuilder problemOf(
      ProblemCode problem, Integer triesLeft, Instant nextAt) {
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(
            new LinkProblem("about:blank", problem.status(), problem.code(), triesLeft, nextAt));
  }

  /**
   * What the browser holds.
   *
   * @param lasting only tells it from others when wrong codes are counted. Null when it has none
   */
  record Cookies(LinkCookies links, String lasting) {

    Cookies(HttpHeaders headers) {
      this(
          new LinkCookies(headers.getCookies()),
          ours(TokenCookie.LINK_BROWSER.tokenIn(headers.getCookies())));
    }

    /** It goes back to the browser, so it must at least look like one of ours. */
    private static String ours(String token) {
      return token != null && OURS.matcher(token).matches() ? token : null;
    }

    /** Its day begins again. The token stays, because an answer can be late. */
    Response.ResponseBuilder withLasting(Response.ResponseBuilder answer) {
      return answer.header(
          HttpHeaders.SET_COOKIE,
          TokenCookie.LINK_BROWSER.holding(
              lasting == null ? SecretToken.next() : lasting, FOR_COUNTING));
    }
  }
}
