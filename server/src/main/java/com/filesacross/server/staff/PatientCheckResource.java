package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.PatientCheck;
import com.filesacross.transfers.requests.PatientCheckKind;
import com.filesacross.transfers.requests.PatientCheckResult;
import com.filesacross.transfers.requests.PatientCheckState;
import com.filesacross.transfers.requests.PatientChecks;
import com.filesacross.transfers.requests.WrongPatientCheck;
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

/**
 * That Staff checked who a Patient is. There is no place here for the number or a copy of a
 * document, or for any words.
 */
@Path("/api/staff/practices/{practice}/signing-packs/{pack}/patient-check")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PatientCheckResource {

  /**
   * @param version to send with a change, so that nobody overwrites what somebody else recorded
   * @param state whether it counts, or why it doesn't any more
   * @param by the name of whoever recorded it, also of one who left, and also when somebody else
   *     withdrew or ended it since then. Left out without one
   * @param at when it was recorded, also when it was withdrawn or ended since then
   */
  @Schema(
      name = "PatientCheck",
      requiredProperties = {"version", "state", "kind", "at"})
  public record PatientCheckAnswer(
      int version, PatientCheckState state, PatientCheckKind kind, String by, Instant at) {

    static PatientCheckAnswer of(PatientCheck check) {
      return check == null
          ? null
          : new PatientCheckAnswer(
              check.version(), check.state(), check.kind(), check.byName(), check.at());
    }
  }

  /**
   * @param packVersion of the details that the page showed, because those were compared
   * @param version of the check that the page showed, or 0 for none
   * @param recordedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param kind left out when nobody chose one
   * @param knownBefore whether the practice knew the Patient before this Request. Only counts for
   *     "MATCHED", which needs a yes
   */
  @Schema(requiredProperties = {"packVersion", "version", "recordedBy"})
  public record PatientCheckRequest(
      Integer packVersion,
      Integer version,
      String recordedBy,
      PatientCheckKind kind,
      Boolean knownBefore) {}

  /**
   * @param version of the check that the page showed
   * @param withdrawnBy as above
   */
  @Schema(requiredProperties = {"version", "withdrawnBy"})
  public record PatientCheckWithdrawal(Integer version, String withdrawnBy) {}

  /** A {@link Problem} that says what is missing. */
  @Schema(requiredProperties = {"type", "status", "code", "why"})
  public record PatientCheckProblem(String type, int status, String code, WrongPatientCheck why) {}

  private final PatientChecks checks;
  private final CurrentCaller caller;

  PatientCheckResource(PatientChecks checks, CurrentCaller caller) {
    this.checks = checks;
    this.caller = caller;
  }

  /**
   * For the first time, or in the place of another one. Once something was sent, only when none
   * counts any more.
   */
  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHECK_PRIVATE_PERSON, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It is recorded. Also when the same person said the same before",
      content = @Content(schema = @Schema(implementation = PatientCheckAnswer.class)))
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
      description = "not-found, also for something of another practice, and for the Super Admin",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "pack-changed, when the details can be others than the page showed, patient-check-changed, when a check was recorded, withdrawn or ended since then, pack-sent or pack-ended. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "patient-check-wrong. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PatientCheckProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "patient-check-limit, and nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response recordPatientCheck(
      @PathParam("practice") UUID practice,
      @PathParam("pack") UUID pack,
      PatientCheckRequest request) {
    var asked = ProblemException.unlessPresent(request);
    onlyBy(practice, asked.recordedBy());
    return answer(
        checks.record(
            caller.scope(),
            caller.signedIn(),
            pack,
            ProblemException.unlessPresent(asked.packVersion()),
            ProblemException.unlessPresent(asked.version()),
            asked.kind(),
            asked.knownBefore()));
  }

  /** Because it was a mistake, as long as nothing was sent. It can be recorded again. */
  @POST
  @Path("withdraw")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHECK_PRIVATE_PERSON, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It doesn't count any more. Also when it was withdrawn before",
      content = @Content(schema = @Schema(implementation = PatientCheckAnswer.class)))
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
      description = "not-found, also for something of another practice, and for the Super Admin",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "patient-check-changed, when it is another one than the page showed, pack-sent or pack-ended. Nothing was saved",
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
  public Response withdrawPatientCheck(
      @PathParam("practice") UUID practice,
      @PathParam("pack") UUID pack,
      PatientCheckWithdrawal request) {
    var asked = ProblemException.unlessPresent(request);
    onlyBy(practice, asked.withdrawnBy());
    return answer(
        checks.withdraw(
            caller.scope(),
            caller.signedIn(),
            pack,
            ProblemException.unlessPresent(asked.version())));
  }

  private static Response answer(PatientCheckResult result) {
    return switch (result) {
      case PatientCheckResult.Done(var check) -> Response.ok(PatientCheckAnswer.of(check)).build();
      case PatientCheckResult.Wrong(var why) -> {
        var problem = ProblemCode.PATIENT_CHECK_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new PatientCheckProblem("about:blank", problem.status(), problem.code(), why))
            .build();
      }
      case PatientCheckResult.Limit(var nextAt) -> {
        var problem = ProblemCode.PATIENT_CHECK_LIMIT;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new RequestLimitProblem("about:blank", problem.status(), problem.code(), nextAt))
            .build();
      }
      case PatientCheckResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case PatientCheckResult.DetailsChanged() ->
          throw new ProblemException(ProblemCode.PACK_CHANGED);
      case PatientCheckResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.PATIENT_CHECK_CHANGED);
      case PatientCheckResult.Sent() -> throw new ProblemException(ProblemCode.PACK_SENT);
      case PatientCheckResult.Ended() -> throw new ProblemException(ProblemCode.PACK_ENDED);
    };
  }

  private void onlyBy(UUID practice, String pressedBy) {
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(pressedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
