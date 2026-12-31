package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.DirectoryCallResource.CallAnswer;
import com.filesacross.server.staff.DirectoryCallResource.OldPracticeCallDecision;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.CallResult;
import com.filesacross.transfers.directory.Calls;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Which practice called which Old Practice, and what still waits for a second person. Only for the
 * Super Admin, who can be that person but never records a call.
 */
@Path("/api/staff/directory/calls")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class DirectoryCallsOfPracticesResource {

  /**
   * @param practice whose person called
   */
  @Schema(
      name = "CallOfPractice",
      requiredProperties = {"practice", "practiceName", "call"})
  public record CallOfPracticeAnswer(UUID practice, String practiceName, CallAnswer call) {
    static CallOfPracticeAnswer of(Calls.OfPractice found) {
      return new CallOfPracticeAnswer(
          found.practice(), found.practiceName(), CallAnswer.of(found.call()));
    }
  }

  /**
   * @param calls at most 50. Those that wait with the oldest first, all others with the newest
   *     first
   * @param more whether there are others after these
   */
  @Schema(
      name = "CallsOfPractices",
      requiredProperties = {"calls", "more"})
  public record CallsAnswer(List<CallOfPracticeAnswer> calls, boolean more) {
    static CallsAnswer of(Calls.OfEveryPractice found) {
      return new CallsAnswer(
          found.calls().stream().map(CallOfPracticeAnswer::of).toList(), found.more());
    }
  }

  private final Calls calls;
  private final CurrentCaller caller;

  DirectoryCallsOfPracticesResource(Calls calls, CurrentCaller caller) {
    this.calls = calls;
    this.caller = caller;
  }

  /** What waits for a second person. */
  @GET
  @Path("waiting")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SHARED_ENTRY_CALLS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "The calls that wait, of every practice. With the ID of one in before, those that came later",
      content = @Content(schema = @Schema(implementation = CallsAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed",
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
  public CallsAnswer listWaitingCallsOfPractices(@QueryParam("before") UUID before) {
    return CallsAnswer.of(calls.waitingOfEveryPractice(before));
  }

  /** All others: what was confirmed, dropped or overtaken. */
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SHARED_ENTRY_CALLS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "The calls that wait no more, of every practice. With the ID of one in before, those that are older",
      content = @Content(schema = @Schema(implementation = CallsAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed",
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
  public CallsAnswer listCallsOfPractices(@QueryParam("before") UUID before) {
    return CallsAnswer.of(calls.endedOfEveryPractice(before));
  }

  @POST
  @Path("{practice}/{call}/decide")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.DECIDE_SHARED_ENTRY_CALL_OF_PRACTICE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "It is decided, also when the Super Admin decided the same before. What became of the address, the answer says",
      content = @Content(schema = @Schema(implementation = CallAnswer.class)))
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
          "not-allowed. When the number is listed also practice-not-checked, product-off or practice-suspended, about the practice of the call. Nothing was saved",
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
          "entry-call-decided when it was decided in another way, entry-doubtful, entry-address-stopped, entry-email-stopped, or entry-change-waits. Nothing was saved",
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
  public Response decideCallOfPractice(
      @PathParam("practice") UUID practice,
      @PathParam("call") UUID call,
      OldPracticeCallDecision request) {
    var decision = ProblemException.unlessPresent(request);
    if (!caller.session().email().equals(ProblemException.unlessPresent(decision.pressedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var result =
        calls.decideAsSuperAdmin(
            caller.signedIn(), practice, call, ProblemException.unlessPresent(decision.listed()));
    return result instanceof CallResult.Done(var _, var decided)
        ? Response.ok(CallAnswer.of(decided)).build()
        : DirectoryCallResource.refused(result);
  }
}
