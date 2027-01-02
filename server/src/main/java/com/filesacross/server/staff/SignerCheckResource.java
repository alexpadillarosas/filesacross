package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.SignerCheck;
import com.filesacross.transfers.requests.SignerCheckResult;
import com.filesacross.transfers.requests.SignerChecks;
import com.filesacross.transfers.requests.WrongSignerCheck;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** That Staff checked who signed for a Patient, and what they saw. */
@Path("/api/staff/practices/{practice}/signing-packs/{pack}/signer-check")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SignerCheckResource {

  /**
   * @param version to send with a correction, so that nobody overwrites what somebody else recorded
   * @param seen in words
   * @param by the name of whoever recorded it last, also of one who left. Left out without one
   */
  @Schema(
      name = "SignerCheck",
      requiredProperties = {"version", "seen", "at"})
  public record SignerCheckAnswer(int version, String seen, String by, Instant at) {

    static SignerCheckAnswer of(SignerCheck check) {
      return check == null
          ? null
          : new SignerCheckAnswer(check.version(), check.seen(), check.byName(), check.at());
    }
  }

  /**
   * @param version of the check that the page showed, or 0 for none
   * @param typedBy the email of whoever typed it, as the session said it. An old page can belong to
   *     somebody else
   */
  @Schema(requiredProperties = {"version", "typedBy", "seen"})
  public record SignerCheckRequest(Integer version, String typedBy, String seen) {}

  /** A {@link Problem} that says what is wrong with it, and never repeats it. */
  @Schema(requiredProperties = {"type", "status", "code", "why"})
  public record SignerCheckProblem(String type, int status, String code, WrongSignerCheck why) {}

  private final SignerChecks checks;
  private final CurrentCaller caller;

  SignerCheckResource(SignerChecks checks, CurrentCaller caller) {
    this.checks = checks;
    this.caller = caller;
  }

  /** For the first time, or corrected, as long as nothing was sent. */
  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHECK_SIGNER, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It is recorded. Also when the same person said the same before",
      content = @Content(schema = @Schema(implementation = SignerCheckAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, also for something of another practice, and when nobody signed it for the Patient",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "signer-check-changed, when somebody recorded something since the page was loaded, pack-sent or pack-ended. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "signer-check-wrong. Nothing was saved, and what was typed is written nowhere",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = SignerCheckProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response recordSignerCheck(
      @PathParam("practice") UUID practice,
      @PathParam("pack") UUID pack,
      SignerCheckRequest request) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var typed = ProblemException.unlessPresent(request);
    if (!caller.session().email().equals(ProblemException.unlessPresent(typed.typedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return answer(
        checks.record(
            caller.scope(),
            caller.signedIn(),
            pack,
            ProblemException.unlessPresent(typed.version()),
            ProblemException.unlessPresent(typed.seen())));
  }

  static Response answer(SignerCheckResult result) {
    return switch (result) {
      case SignerCheckResult.Done(var check) -> Response.ok(SignerCheckAnswer.of(check)).build();
      case SignerCheckResult.Wrong(var why) -> {
        var problem = ProblemCode.SIGNER_CHECK_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new SignerCheckProblem("about:blank", problem.status(), problem.code(), why))
            .build();
      }
      case SignerCheckResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case SignerCheckResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.SIGNER_CHECK_CHANGED);
      case SignerCheckResult.Sent() -> throw new ProblemException(ProblemCode.PACK_SENT);
      case SignerCheckResult.Ended() -> throw new ProblemException(ProblemCode.PACK_ENDED);
    };
  }
}
