package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.ArrivalResult;
import com.filesacross.transfers.requests.Arrivals;
import com.filesacross.transfers.requests.CloseChoice;
import com.filesacross.transfers.requests.EndNotices.Telling;
import com.filesacross.transfers.requests.NotReopened;
import com.filesacross.transfers.requests.ReopenResult;
import com.filesacross.transfers.requests.Reopenings;
import com.filesacross.transfers.requests.RequestStops;
import com.filesacross.transfers.requests.Route;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StopResult;
import com.filesacross.transfers.requests.WrongClosing;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Ends a Request until its Record has arrived: the Patient changed their mind, or the practice has
 * a reason. When it was sent, its link stops at once and the Old Practice is told. One that closed
 * too early can be opened again here. And what arrived another way completes a Request.
 */
@Path("/api/staff/practices/{practice}/requests/{request}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestStopResource {

  /**
   * @param status that the page showed
   * @param since when it got that status, as the page showed it
   * @param telling as the page showed it
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   */
  @Schema(requiredProperties = {"status", "since", "telling", "pressedBy"})
  public record RequestWithdrawal(
      Status status, Instant since, Telling telling, String pressedBy) {}

  /**
   * As above.
   *
   * @param choice left out when nobody chose one
   * @param note only counts for "OTHER". It goes into no History and no email
   */
  @Schema(requiredProperties = {"status", "since", "telling", "pressedBy"})
  public record RequestClosing(
      Status status,
      Instant since,
      Telling telling,
      String pressedBy,
      CloseChoice choice,
      String note) {}

  /** A {@link Problem} that says what is wrong with the reason, and never repeats it. */
  @Schema(requiredProperties = {"type", "status", "code", "why"})
  public record ClosingProblem(String type, int status, String code, WrongClosing why) {}

  /**
   * @param pressedBy as above
   * @param since when it closed, as the page showed it
   */
  @Schema(requiredProperties = {"pressedBy", "since"})
  public record RequestReopening(String pressedBy, Instant since) {}

  /**
   * A {@link Problem} that says why it can't be opened again.
   *
   * @param why left out with every other code than "cannot-reopen"
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record ReopeningProblem(String type, int status, String code, NotReopened why) {}

  /**
   * @param route how the Record arrived
   * @param asked the newest entry of "askedFiles" that the page showed. Left out when there was
   *     none
   */
  @Schema(requiredProperties = {"route", "status", "since", "telling", "pressedBy"})
  public record RequestArrival(
      Route route, Status status, Instant since, Telling telling, UUID asked, String pressedBy) {}

  private final RequestStops stops;
  private final Arrivals arrivals;
  private final Reopenings reopenings;
  private final CurrentCaller caller;

  RequestStopResource(
      RequestStops stops, Arrivals arrivals, Reopenings reopenings, CurrentCaller caller) {
    this.stops = stops;
    this.arrivals = arrivals;
    this.reopenings = reopenings;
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
          "request-changed, when what it is now means something else than what the page showed, or somebody opened it again since, request-ended, when it ended in another way or for another reason, or request-received, when the Record has arrived. Nothing was changed",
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
            shown(asked.status(), asked.since(), asked.telling())));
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
          "request-changed, when what it is now means something else than what the page showed, or somebody opened it again since, request-ended, when it ended in another way or for another reason, or request-received, when the Record has arrived. Nothing was changed",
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
            shown(asked.status(), asked.since(), asked.telling()),
            asked.choice(),
            asked.note()));
  }

  /**
   * It goes back to the step before it was sent, and nothing is sent. Its old link never works
   * again. Pressed twice, it counts once.
   */
  @POST
  @Path("reopen")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.REOPEN_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It is open again, now or since a moment ago")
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
          "not-allowed, practice-suspended, or product-off when the practice gets no new requests",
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
          "request-changed when it isn't the end that the page showed, or it ended again since. cannot-reopen with the reason. Nothing was changed by this",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = ReopeningProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response reopenRequest(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RequestReopening question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.pressedBy());
    var since = ProblemException.unlessPresent(asked.since());
    return switch (reopenings.reopen(caller.scope(), caller.signedIn(), request, since)) {
      case ReopenResult.Done() -> Response.noContent().build();
      case ReopenResult.Refused(var why) -> {
        var problem = ProblemCode.CANNOT_REOPEN;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new ReopeningProblem("about:blank", problem.status(), problem.code(), why))
            .build();
      }
      case ReopenResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case ReopenResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
    };
  }

  /**
   * The Record arrived another way, so the Request is Complete, and its link stops. Files that are
   * still being checked are deleted. The Old Practice hears only that nothing more is needed.
   * Nobody can undo it. Pressed twice, it counts once.
   */
  @POST
  @Path("arrived")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.RECORD_ARRIVED_ANOTHER_WAY, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It is recorded like this, now or before")
  @APIResponse(
      responseCode = "400",
      description = "bad-request, also without a route",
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
          "request-changed, when what it is now means something else than what the page showed, or it ended in another way, request-received, when its files are here, or files-held, when the practice has files from before that nobody has confirmed. Nothing was changed",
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
  public Response recordArrival(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RequestArrival question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.pressedBy());
    var shown =
        new Arrivals.Shown(
            ProblemException.unlessPresent(asked.status()),
            ProblemException.unlessPresent(asked.since()),
            ProblemException.unlessPresent(asked.telling()),
            asked.asked());
    var route = ProblemException.unlessPresent(asked.route());
    return switch (arrivals.record(caller.scope(), caller.signedIn(), request, shown, route)) {
      case ArrivalResult.Done() -> Response.noContent().build();
      case ArrivalResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case ArrivalResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case ArrivalResult.Received() -> throw new ProblemException(ProblemCode.REQUEST_RECEIVED);
      case ArrivalResult.FilesHeld() -> throw new ProblemException(ProblemCode.FILES_HELD);
    };
  }

  private static RequestStops.Shown shown(Status status, Instant since, Telling telling) {
    return new RequestStops.Shown(
        ProblemException.unlessPresent(status),
        ProblemException.unlessPresent(since),
        ProblemException.unlessPresent(telling));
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
      case StopResult.Received() -> throw new ProblemException(ProblemCode.REQUEST_RECEIVED);
    };
  }

  private void onlyBy(UUID practice, String pressedBy) {
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(pressedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
