package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.CloseChoice;
import com.filesacross.transfers.requests.RequestStops;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StopResult;
import com.filesacross.transfers.requests.WrongClosing;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Ends a Request that wasn't sent: the Patient changed their mind, or the practice has a reason.
 */
@Path("/api/staff/practices/{practice}/requests/{request}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestStopResource {

  /**
   * @param status that the page showed
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   */
  @Schema(requiredProperties = {"status", "pressedBy"})
  public record RequestWithdrawal(Status status, String pressedBy) {}

  /**
   * As above.
   *
   * @param choice left out when nobody chose one
   * @param note only counts for "OTHER". It goes into no History and no email
   */
  @Schema(requiredProperties = {"status", "pressedBy"})
  public record RequestClosing(Status status, String pressedBy, CloseChoice choice, String note) {}

  /** A {@link Problem} that says what is wrong with the reason, and never repeats it. */
  @Schema(requiredProperties = {"type", "status", "code", "why"})
  public record ClosingProblem(String type, int status, String code, WrongClosing why) {}

  private final RequestStops stops;
  private final CurrentCaller caller;

  RequestStopResource(RequestStops stops, CurrentCaller caller) {
    this.stops = stops;
    this.caller = caller;
  }

  /** Nobody can open it again. */
  @POST
  @Path("withdraw")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.WITHDRAW_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It ended like this, now or before")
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
          "request-changed, when it has another status than the page showed, request-ended, when it ended in another way or for another reason, or request-sent. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response withdrawRequest(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RequestWithdrawal question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.pressedBy());
    return answer(
        stops.withdraw(
            caller.scope(),
            caller.signedIn(),
            request,
            ProblemException.unlessPresent(asked.status())));
  }

  @POST
  @Path("close")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.CLOSE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It ended like this, now or before")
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
          "request-changed, when it has another status than the page showed, request-ended, when it ended in another way or for another reason, or request-sent. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "closing-wrong. Nothing was changed, and what was typed is written nowhere",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = ClosingProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response closeRequest(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RequestClosing question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.pressedBy());
    return answer(
        stops.close(
            caller.scope(),
            caller.signedIn(),
            request,
            ProblemException.unlessPresent(asked.status()),
            asked.choice(),
            asked.note()));
  }

  private static Response answer(StopResult result) {
    return switch (result) {
      case StopResult.Done() -> Response.noContent().build();
      case StopResult.Wrong(var why) -> {
        var problem = ProblemCode.CLOSING_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new ClosingProblem("about:blank", problem.status(), problem.code(), why))
            .build();
      }
      case StopResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case StopResult.ChangedMeanwhile() -> throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case StopResult.Ended() -> throw new ProblemException(ProblemCode.REQUEST_ENDED);
      case StopResult.Sent() -> throw new ProblemException(ProblemCode.REQUEST_SENT);
    };
  }

  private void onlyBy(UUID practice, String pressedBy) {
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(pressedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
