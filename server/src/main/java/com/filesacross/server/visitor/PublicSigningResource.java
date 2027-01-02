package com.filesacross.server.visitor;

import com.filesacross.core.gate.Action;
import com.filesacross.core.pages.PageCodes;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentPageVisitor;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.visitor.FormResource.SignFormRequest;
import com.filesacross.server.visitor.FormResource.SignatureProblem;
import com.filesacross.server.visitor.PublicFormResource.PublicFormAnswer;
import com.filesacross.server.visitor.PublicFormResource.PublicFormProblem;
import com.filesacross.server.visitor.PublicFormResource.PublicFormRequest;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.server.web.VisitorAddress;
import com.filesacross.transfers.requests.PublicSigning;
import com.filesacross.transfers.requests.SigningMethod;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Confirms the email address on the form of a public page with a code, and signs that form (AD-12,
 * AD-15). Nothing here says whether anybody knows the address or the person.
 */
@Path("/api/visitor/public-pages/{page}")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class PublicSigningResource {

  /**
   * @param form its own ID, as in the details of the form
   * @param email of whoever signs
   */
  @Schema(requiredProperties = {"form", "email"})
  public record PageCodeRequest(UUID form, String email) {}

  /**
   * The same whether an email leaves or not.
   *
   * @param minutes how long a code works
   * @param codesPerHour how many one address can get
   */
  @Schema(
      name = "PageCodeAsked",
      requiredProperties = {"minutes", "codesPerHour"})
  public record PageCodeAnswer(long minutes, int codesPerHour) {}

  /**
   * @param email as it was when the code was asked for
   * @param code as it was typed
   */
  @Schema(requiredProperties = {"form", "email", "code"})
  public record EnterPageCodeRequest(UUID form, String email, String code) {}

  /**
   * As RFC 9457 allows.
   *
   * @param minutes until another one can be typed
   */
  @Schema(requiredProperties = {"type", "status", "code", "minutes"})
  public record PageCodeBlockedProblem(String type, int status, String code, long minutes) {}

  /**
   * Everything that the form says is made anew from the details.
   *
   * @param details exactly as they were sent for the form that was read
   * @param fingerprint of that form
   * @param confirmed whether "Is this right?" was answered with yes
   * @param strokes only of a drawn one: each is x, y, x, y and so on, in a field that is 1000 wide
   *     and 400 high
   * @param typedName only of a typed one
   * @param ticked whether the typed name is said to be the signature. As above
   */
  @Schema(requiredProperties = {"details", "fingerprint", "confirmed", "method"})
  public record SignPublicFormRequest(
      PublicFormRequest details,
      String fingerprint,
      Boolean confirmed,
      SigningMethod method,
      List<List<Integer>> strokes,
      String typedName,
      Boolean ticked) {}

  /**
   * As RFC 9457 allows.
   *
   * @param form what it says now. Null for every other reason
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record PublicFormConflict(String type, int status, String code, PublicFormAnswer form) {}

  private final PageCodes codes;
  private final PublicSigning signing;
  private final CurrentPageVisitor visitor;

  PublicSigningResource(PageCodes codes, PublicSigning signing, CurrentPageVisitor visitor) {
    this.codes = codes;
    this.signing = signing;
    this.visitor = visitor;
  }

  /** Emails a code to the address. Whoever asks never hears whether it got one. */
  @POST
  @Path("codes")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ASK_FOR_PAGE_CODE, signIn = SignIn.PAGE_VISITOR)
  @APIResponse(
      responseCode = "200",
      description =
          "If the address is right and hasn't had too many, a code is on its way. It is the same answer otherwise",
      content = @Content(schema = @Schema(implementation = PageCodeAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "page-not-available, also when it isn't open in this browser",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "email-wrong, because it can't be an address",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "page-codes-limit, for this browser, this internet connection, this page or all pages within an hour",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or too many ask at once",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public PageCodeAnswer askForPageCode(
      @PathParam("page") UUID page, @Context HttpServerRequest http, PageCodeRequest request) {
    var sent = ProblemException.unlessPresent(request);
    var answer =
        codes
            .ask(
                visitor.visit(),
                visitor.token(),
                ProblemException.unlessPresent(sent.form()),
                ProblemException.unlessPresent(sent.email()),
                VisitorAddress.of(http))
            .orElseThrow(() -> new ProblemException(ProblemCode.PAGE_NOT_AVAILABLE));
    return switch (answer) {
      case PageCodes.Asked.Done(var life, var mostPerHour) ->
          new PageCodeAnswer(life.toMinutes(), mostPerHour);
      case PageCodes.Asked.WrongAddress() -> throw new ProblemException(ProblemCode.EMAIL_WRONG);
      case PageCodes.Asked.TooMany() -> throw new ProblemException(ProblemCode.PAGE_CODES_LIMIT);
    };
  }

  /** Confirms the address for this one form, in this browser. */
  @POST
  @Path("codes/enter")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.ENTER_PAGE_CODE, signIn = SignIn.PAGE_VISITOR)
  @APIResponse(
      responseCode = "204",
      description = "It was right, and is used up. The form can be signed with this address")
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "page-not-available, also when it isn't open in this browser",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "wrong-code, for every code that confirms nothing, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "page-code-blocked, after too many wrong ones from this browser or this internet connection",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PageCodeBlockedProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or too many ask at once. The code can count as a wrong one all the same",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response enterPageCode(
      @PathParam("page") UUID page, @Context HttpServerRequest http, EnterPageCodeRequest request) {
    var sent = ProblemException.unlessPresent(request);
    var answer =
        codes
            .enter(
                visitor.visit(),
                visitor.token(),
                ProblemException.unlessPresent(sent.form()),
                ProblemException.unlessPresent(sent.email()),
                ProblemException.unlessPresent(sent.code()),
                VisitorAddress.of(http))
            .orElseThrow(() -> new ProblemException(ProblemCode.PAGE_NOT_AVAILABLE));
    return switch (answer) {
      case PageCodes.Entered.Right() -> Response.noContent().build();
      case PageCodes.Entered.Wrong() -> throw new ProblemException(ProblemCode.WRONG_CODE);
      case PageCodes.Entered.Blocked(var left) -> {
        var problem = ProblemCode.PAGE_CODE_BLOCKED;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new PageCodeBlockedProblem(
                    "about:blank", problem.status(), problem.code(), minutesOf(left)))
            .build();
      }
    };
  }

  /** Once for each form, however often it is sent. */
  @POST
  @Path("signature")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_PUBLIC_PAGE, signIn = SignIn.PAGE_VISITOR)
  @APIResponse(
      responseCode = "204",
      description =
          "It is signed, now or exactly like this before. The practice has it, and nothing was sent")
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "page-not-available, also when it isn't open in this browser",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "page-code-needed, because the address on the form isn't confirmed for it. Or public-form-changed, with what the form says now. Or public-form-signed-before, when this form was signed already and said something else then. Nothing was signed now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PublicFormConflict.class)))
  @APIResponse(
      responseCode = "422",
      description =
          "public-form-wrong, with everything that must be corrected, or signature-wrong, with everything that is missing. Nothing was signed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(oneOf = {PublicFormProblem.class, SignatureProblem.class})))
  @APIResponse(
      responseCode = "429",
      description = "too-many-tries, when too many were begun and not finished",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable. It can be sent again, and is never signed twice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response signPublicForm(
      @PathParam("page") UUID page,
      @Context HttpServerRequest http,
      SignPublicFormRequest request) {
    var sent = ProblemException.unlessPresent(request);
    var details = ProblemException.unlessPresent(sent.details());
    var given =
        new SignFormRequest(
                sent.fingerprint(),
                details.helper(),
                details.signer(),
                sent.confirmed(),
                sent.method(),
                sent.strokes(),
                sent.typedName(),
                sent.ticked())
            .signature();
    var answer =
        signing
            .sign(visitor.visit(), visitor.token(), details.typed(), given, VisitorAddress.of(http))
            .orElseThrow(() -> new ProblemException(ProblemCode.PAGE_NOT_AVAILABLE));
    return switch (answer) {
      case PublicSigning.Answer.Signed() -> Response.noContent().build();
      case PublicSigning.Answer.SignedBefore() ->
          conflict(ProblemCode.PUBLIC_FORM_SIGNED_BEFORE, null);
      case PublicSigning.Answer.NeedsCode() -> conflict(ProblemCode.PAGE_CODE_NEEDED, null);
      case PublicSigning.Answer.Changed(var now) ->
          conflict(ProblemCode.PUBLIC_FORM_CHANGED, PublicFormAnswer.of(now));
      case PublicSigning.Answer.WrongDetails(var wrong) -> PublicFormResource.wrong(wrong);
      case PublicSigning.Answer.NotSignedYet(var wrong) -> {
        var problem = ProblemCode.SIGNATURE_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new SignatureProblem("about:blank", problem.status(), problem.code(), wrong))
            .build();
      }
      case PublicSigning.Answer.TooManyTries() ->
          throw new ProblemException(ProblemCode.TOO_MANY_TRIES);
    };
  }

  /** Rounded up, so that whoever waits for so long can go on. */
  private static long minutesOf(Duration left) {
    return Math.max(1, left.plusMinutes(1).minusNanos(1).toMinutes());
  }

  private static Response conflict(ProblemCode problem, PublicFormAnswer form) {
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(new PublicFormConflict("about:blank", problem.status(), problem.code(), form))
        .build();
  }
}
