package com.filesacross.server.visitor;

import com.filesacross.core.access.LinkVisitor;
import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.SecretToken;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.visitor.LinkResource.Cookies;
import com.filesacross.server.visitor.LinkResource.LinkProblem;
import com.filesacross.server.visitor.LinkResource.ShownLinkAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.server.web.VisitorAddress;
import com.filesacross.transfers.requests.ReferenceAnswer;
import com.filesacross.transfers.requests.TypedReferences;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * For an Old Practice that types the Reference instead of using the link. No answer before the
 * right code says whether there is such a Request, so each has the same cookie too (AD-12). The
 * Reference travels in a body, never in an address.
 */
@Path("/api/visitor/references")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class ReferenceResource {

  /**
   * @param reference as typed or pasted
   * @param press made by the page for each press, so that a repeat after a lost answer is no other
   */
  @Schema(requiredProperties = {"reference", "press"})
  public record ReferenceCodeRequest(String reference, UUID press) {}

  /**
   * @param reference as typed or pasted
   * @param code the same
   * @param remember whether this browser shall need no code for this Request next time
   */
  @Schema(requiredProperties = {"reference", "code", "remember"})
  public record EnterReferenceCodeRequest(String reference, String code, Boolean remember) {}

  /**
   * @param rememberDays for how long a browser can be remembered, or 0 when none is
   * @param link only in a browser that was remembered. It is open there now
   */
  @Schema(name = "ReferenceCode", requiredProperties = "rememberDays")
  public record ReferenceCodeAnswer(int rememberDays, ShownLinkAnswer link) {}

  private final TypedReferences references;
  private final Clock clock;

  ReferenceResource(TypedReferences references, Clock clock) {
    this.references = references;
    this.clock = clock;
  }

  /** Has a code sent, if there is such a Request and it can be opened. It never says so. */
  @POST
  @Path("ask")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_REFERENCE, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "If the Reference is right, a code is on its way. The same for one that doesn't exist or can't be opened",
      content = @Content(schema = @Schema(implementation = ReferenceCodeAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request, also when the ID of the press belongs to something else",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "not-a-reference, for what can't be one. It isn't counted",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "code-limit or too-many-tries, which count only what this visitor did and say nothing about the Reference",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response askWithReference(
      @Context HttpHeaders headers, @Context HttpServerRequest http, ReferenceCodeRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var reference = ProblemException.unlessPresent(asked.reference());
    var press = ProblemException.unlessPresent(asked.press());
    var cookies = withToken(new Cookies(headers));
    return answer(
        references.ask(
            reference,
            press,
            cookies.links().isEmpty() ? null : cookies.links(),
            new LinkVisitor(cookies.lasting(), VisitorAddress.of(http))),
        cookies,
        true);
  }

  /** Opens the Request in this browser, as its link does. */
  @POST
  @Path("enter")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_REFERENCE, signIn = SignIn.NONE)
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
      responseCode = "422",
      description =
          "not-a-reference, not-a-code or cookies-needed, which aren't counted, or wrong-code, also for a code that was used or can't open anything any more. After cookies-needed, the page tries once more with the cookie that came with it",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "too-many-tries, which counts only what this visitor did and says nothing about the Reference",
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
  public Response enterReferenceCode(
      @Context HttpHeaders headers,
      @Context HttpServerRequest http,
      EnterReferenceCodeRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var reference = ProblemException.unlessPresent(asked.reference());
    var code = ProblemException.unlessPresent(asked.code());
    var isRemembered = ProblemException.unlessPresent(asked.remember());
    var held = new Cookies(headers);
    if (held.lasting() == null) {
      // As for a link: the visit would be lost at once, with a code used up.
      return held.withLasting(LinkResource.problemOf(ProblemCode.COOKIES_NEEDED, null, null))
          .build();
    }
    return answer(
        references.enter(
            reference,
            code,
            isRemembered,
            held.links(),
            new LinkVisitor(held.lasting(), VisitorAddress.of(http))),
        held,
        false);
  }

  /** What is counted now belongs to the cookie that the answer brings. */
  private static Cookies withToken(Cookies held) {
    return held.lasting() == null ? new Cookies(held.links(), SecretToken.next()) : held;
  }

  private Response answer(ReferenceAnswer answer, Cookies cookies, boolean isAsked) {
    var built =
        switch (answer) {
          case ReferenceAnswer.Asked(var days) -> Response.ok(new ReferenceCodeAnswer(days, null));
          case ReferenceAnswer.Opened(var link) -> {
            var body = LinkResource.body(link);
            yield LinkResource.withIssued(
                Response.ok(isAsked ? new ReferenceCodeAnswer(link.rememberDays(), body) : body),
                link,
                cookies,
                clock.instant());
          }
          case ReferenceAnswer.NotAReference() ->
              LinkResource.problemOf(ProblemCode.NOT_A_REFERENCE, null, null);
          case ReferenceAnswer.NoPress() ->
              LinkResource.problemOf(ProblemCode.BAD_REQUEST, null, null);
          case ReferenceAnswer.NotACode() ->
              LinkResource.problemOf(ProblemCode.NOT_A_CODE, null, null);
          case ReferenceAnswer.WrongCode(var left) ->
              LinkResource.problemOf(ProblemCode.WRONG_CODE, left, null);
          case ReferenceAnswer.Blocked(var until) ->
              LinkResource.problemOf(ProblemCode.TOO_MANY_TRIES, null, until);
          case ReferenceAnswer.PressLimit(var nextAt) ->
              LinkResource.problemOf(ProblemCode.CODE_LIMIT, null, nextAt);
        };
    return cookies.withLasting(built).build();
  }
}
