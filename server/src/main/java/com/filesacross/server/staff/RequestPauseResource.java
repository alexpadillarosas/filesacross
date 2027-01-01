package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.PauseResult;
import com.filesacross.transfers.requests.ReminderDates;
import com.filesacross.transfers.requests.WrongDay;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.LocalDate;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Staff pause the reminders of a Request until a day, and end that early. All days are days at the
 * Old Practice. No answer ever repeats the reason.
 */
@Path("/api/staff/practices/{practice}/requests/{request}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestPauseResource {

  /**
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param until the day on which reminders go on, as it was typed
   * @param reason why, for the people of the practice only. Left out without one
   * @param shownUntil the day of the pause that the page showed. Left out when it showed none
   * @param extendTo the last day of the longer link, when somebody said yes to that. Left out
   *     otherwise
   */
  @Schema(
      name = "PauseToStart",
      requiredProperties = {"pressedBy", "until"})
  public record PauseRequest(
      String pressedBy, String until, String reason, LocalDate shownUntil, LocalDate extendTo) {

    /** Never the reason, because this can get into a log. */
    @Override
    public String toString() {
      return "PauseRequest " + shownUntil;
    }
  }

  /**
   * @param pressedBy as above
   * @param shownUntil as above
   */
  @Schema(
      name = "PauseToEnd",
      requiredProperties = {"pressedBy", "shownUntil"})
  public record EndPauseRequest(String pressedBy, LocalDate shownUntil) {}

  /** A {@link Problem} that says which days are possible, and never repeats what was typed. */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record PauseDayProblem(
      String type, int status, String code, WrongDay why, LocalDate first, LocalDate last) {}

  /**
   * A {@link Problem} that says for how long the link works.
   *
   * @param linkEnds its last day as it is. As the next one, only for "link-too-short"
   * @param extendTo its last day when it is extended for this pause
   * @param latest the last day of a pause for which it can stay as it is. Left out when there is
   *     none
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record PauseLinkProblem(
      String type,
      int status,
      String code,
      LocalDate linkEnds,
      LocalDate extendTo,
      LocalDate latest) {}

  private static final String ABOUT = "about:blank";

  private final ReminderDates dates;
  private final CurrentCaller caller;

  RequestPauseResource(ReminderDates dates, CurrentCaller caller) {
    this.dates = dates;
    this.caller = caller;
  }

  @POST
  @Path("pause")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.PAUSE_REMINDERS, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "They are paused like this, now or since before")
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
          "request-changed when there is another pause than the page showed or the Request went on, link-ended, request-ended, or link-too-short when the link must be extended to the day that the answer names. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PauseLinkProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "day-wrong, or reason-too-long, which names no days. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PauseDayProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "date-limit. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response pauseReminders(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      PauseRequest question) {
    var asked = ProblemException.unlessPresent(question);
    onlyOwn(practice, asked.pressedBy());
    return answer(
        dates.pause(
            caller.scope(),
            caller.signedIn(),
            request,
            new ReminderDates.Wish(
                asked.until(), asked.reason(), asked.shownUntil(), asked.extendTo())));
  }

  /**
   * Also when a limit says that nobody can pause them now. In the morning, a reminder that is due
   * can leave the same morning.
   */
  @POST
  @Path("pause/end")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.PAUSE_REMINDERS, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "They aren't paused, now or since before")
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
          "request-changed, when there is another pause than the page showed. Nothing was changed",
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
  public Response endPause(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      EndPauseRequest question) {
    var asked = ProblemException.unlessPresent(question);
    onlyOwn(practice, asked.pressedBy());
    return answer(
        dates.end(
            caller.scope(),
            caller.signedIn(),
            request,
            ProblemException.unlessPresent(asked.shownUntil())));
  }

  private void onlyOwn(UUID practice, String pressedBy) {
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(pressedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private static Response answer(PauseResult result) {
    return switch (result) {
      case PauseResult.Done() -> Response.noContent().build();
      case PauseResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case PauseResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case PauseResult.Ended() -> throw new ProblemException(ProblemCode.REQUEST_ENDED);
      case PauseResult.LinkEnded() -> throw new ProblemException(ProblemCode.LINK_ENDED);
      case PauseResult.TooLong() -> throw new ProblemException(ProblemCode.REASON_TOO_LONG);
      case PauseResult.DayWrong(var why, var first, var last) -> {
        var problem = ProblemCode.DAY_WRONG;
        yield problem(
            problem,
            new PauseDayProblem(ABOUT, problem.status(), problem.code(), why, first, last));
      }
      case PauseResult.LinkTooShort(var end, var newEnd, var latest) -> {
        var problem = ProblemCode.LINK_TOO_SHORT;
        yield problem(
            problem,
            new PauseLinkProblem(ABOUT, problem.status(), problem.code(), end, newEnd, latest));
      }
      case PauseResult.Limit(var nextAt) -> {
        var problem = ProblemCode.DATE_LIMIT;
        yield problem(
            problem, new RequestLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
      }
    };
  }

  private static Response problem(ProblemCode code, Object entity) {
    return Response.status(code.status()).type(Problem.MEDIA_TYPE).entity(entity).build();
  }
}
