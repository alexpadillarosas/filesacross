package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.people.ResetCallResult;
import com.filesacross.core.people.ResetCallResult.WrongCall;
import com.filesacross.core.people.ResetOverview;
import com.filesacross.core.people.SignInResets;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.PracticeResource.PersonAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Resetting a Practice Admin, after a call to the checked number of the practice. Only for the
 * Super Admin, who can act in the practice meanwhile.
 */
@Path("/api/staff/practices/{practice}/people/{person}/reset")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PracticeAdminResetResource {

  /**
   * @param checkedPhone the number to call, as it was last checked. Missing when there is none, and
   *     then nobody can be reset
   * @param phoneChanged whether the practice has another number now, which nobody has checked
   * @param callCountsUntil missing without a recorded call that counts now
   */
  @Schema(
      name = "PracticeAdminReset",
      requiredProperties = {"practiceName", "person", "phoneChanged"})
  public record OverviewAnswer(
      String practiceName,
      PersonAnswer person,
      String checkedPhone,
      boolean phoneChanged,
      Instant callCountsUntil) {
    static OverviewAnswer of(ResetOverview now) {
      return new OverviewAnswer(
          now.practiceName(),
          PersonAnswer.of(now.person()),
          now.checkedPhone(),
          now.phoneChanged(),
          now.callCountsUntil());
    }
  }

  /**
   * @param numberCalled the one that was called
   * @param confirmed somebody at the practice said that this person needs the reset
   */
  @Schema(requiredProperties = {"numberCalled", "confirmed"})
  public record ResetCallRequest(String numberCalled, boolean confirmed) {}

  /** A {@link Problem} that names everything to correct. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record WrongCallProblem(String type, int status, String code, List<WrongCall> wrong) {}

  private final SignInResets resets;
  private final CurrentCaller caller;

  PracticeAdminResetResource(SignInResets resets, CurrentCaller caller) {
    this.resets = resets;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_RESET_OF_PRACTICE_ADMIN, signIn = SignIn.SUPER_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "Which number to call, and whether a call was recorded",
      content = @Content(schema = @Schema(implementation = OverviewAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "not-allowed, also when the person is Staff, and was no Practice Admin within the last 7 days",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public OverviewAnswer getPracticeAdminReset(
      @PathParam("practice") UUID practice, @PathParam("person") UUID person) {
    return resets
        .find(caller.signedIn(), practice, person)
        .map(OverviewAnswer::of)
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  /** It serves one reset of this person, for a short time. */
  @POST
  @Path("call")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.RECORD_RESET_CALL, signIn = SignIn.SUPER_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "Recorded now, or before when that call still counts",
      content = @Content(schema = @Schema(implementation = OverviewAnswer.class)))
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
      description =
          "not-allowed, also when the person is Staff, and was no Practice Admin within the last 7 days",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "number-not-checked. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "call-wrong, with everything that must be corrected. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongCallProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response recordResetCall(
      @PathParam("practice") UUID practice,
      @PathParam("person") UUID person,
      ResetCallRequest request) {
    var typed = ProblemException.unlessPresent(request);
    return switch (resets.recordCall(
        caller.signedIn(), practice, person, typed.numberCalled(), typed.confirmed())) {
      case ResetCallResult.Done(var now) -> Response.ok(OverviewAnswer.of(now)).build();
      case ResetCallResult.NotFound _ -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case ResetCallResult.NumberNotChecked _ ->
          throw new ProblemException(ProblemCode.NUMBER_NOT_CHECKED);
      case ResetCallResult.Wrong(var fields) -> {
        var problem = ProblemCode.CALL_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new WrongCallProblem("about:blank", problem.status(), problem.code(), fields))
            .build();
      }
    };
  }

  /** The account holder gets the link, and nobody else. */
  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.RESET_PRACTICE_ADMIN, signIn = SignIn.SUPER_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description =
          "Everything that the person could sign in with has ended, and the email with the link waits to be sent. Also when somebody did the same since the page was shown",
      content = @Content(schema = @Schema(implementation = PersonAnswer.class)))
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
      description =
          "not-allowed, also when the person is Staff, and was no Practice Admin within the last 7 days",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "number-not-checked, call-needed, when no call for this reset counts any more, or address-hopeless, when the last email of this reset found no mailbox or was marked as spam. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "reset-limit, and nothing was sent or changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = ResetAnswer.ResetLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable, when this request changed nothing",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response resetPracticeAdmin(
      @PathParam("practice") UUID practice,
      @PathParam("person") UUID person,
      ResetAnswer.ResetRequest request) {
    return ResetAnswer.of(
        resets.reset(caller.signedIn(), practice, person, ResetAnswer.seen(request)));
  }
}
