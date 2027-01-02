package com.filesacross.server.staff;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.practices.PracticeStopKind;
import com.filesacross.core.practices.StopResult;
import com.filesacross.core.practices.StopsOverview;
import com.filesacross.core.practices.Suspensions;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.ArrivalNumbers;
import com.filesacross.transfers.requests.Route;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The Super Admin suspends a practice, or stops only its new Requests, and lets it go on. The
 * answer is always what the practice is like now.
 */
@Path("/api/staff/practices/{practice}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PracticeStopsResource {

  /**
   * @param reason as it was typed. No practice sees it
   * @param startedBy the name of the Super Admin. Missing when nobody knows this one any more
   * @param endedAt missing while it goes on
   * @param endedBy missing while it goes on, or as above
   */
  @Schema(
      name = "PracticeStop",
      requiredProperties = {"id", "kind", "reason", "startedAt"})
  public record StopAnswer(
      UUID id,
      PracticeStopKind kind,
      String reason,
      Instant startedAt,
      String startedBy,
      Instant endedAt,
      String endedBy) {}

  /**
   * @param abn its 11 digits
   * @param state where it is. Missing until the practice said so
   * @param openRequests how many aren't finished
   * @param people how many belong to it
   * @param stops all there ever were, the newest first
   * @param isNew whether this press did it, or it was so already. Missing when nobody pressed
   */
  @Schema(
      name = "PracticeStops",
      requiredProperties = {"id", "name", "abn", "openRequests", "people", "stops"})
  public record StopsAnswer(
      UUID id,
      String name,
      String abn,
      AustralianState state,
      int openRequests,
      int people,
      List<StopAnswer> stops,
      Boolean isNew) {
    private static StopsAnswer of(StopsOverview practice, Boolean isNew) {
      return new StopsAnswer(
          practice.practice(),
          practice.name(),
          practice.abn().digits(),
          practice.state(),
          practice.openWork(),
          practice.people(),
          practice.stops().stream()
              .map(stop ->
                  new StopAnswer(
                      stop.id(),
                      stop.kind(),
                      stop.reason(),
                      stop.startedAt(),
                      stop.startedBy(),
                      stop.endedAt(),
                      stop.endedBy()))
              .toList(),
          isNew);
    }
  }

  /**
   * @param reason up to 500 characters, only for the Super Admin
   * @param seen the newest one of this kind that the page showed, also when it was over. Left out
   *     when there was none
   */
  @Schema(requiredProperties = "reason")
  public record StopRequest(String reason, UUID seen) {}

  /**
   * @param stop the one that the page showed
   * @param resetsDone whether every sign-in that must be reset was reset, or none must be
   */
  @Schema(requiredProperties = {"stop", "resetsDone"})
  public record EndSuspensionRequest(UUID stop, Boolean resetsDone) {}

  /**
   * @param stop as above
   */
  @Schema(requiredProperties = "stop")
  public record AllowNewRequestsRequest(UUID stop) {}

  /**
   * For how many Requests of the practice that still exist somebody recorded that the Record
   * arrived this way. Each counts once, with the last way, also when more files came later by
   * upload. It says nothing about which they were.
   */
  @Schema(
      name = "ArrivalCount",
      requiredProperties = {"route", "count"})
  public record ArrivalCountAnswer(Route route, long count) {}

  private final Suspensions suspensions;
  private final ArrivalNumbers numbers;
  private final CurrentCaller caller;

  PracticeStopsResource(Suspensions suspensions, ArrivalNumbers numbers, CurrentCaller caller) {
    this.suspensions = suspensions;
    this.numbers = numbers;
    this.caller = caller;
  }

  @GET
  @Path("stops")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_PRACTICE_STOPS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "What is stopped, and what is open",
      content = @Content(schema = @Schema(implementation = StopsAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, also while acting in a practice",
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
  public StopsAnswer seeStops(@PathParam("practice") UUID practice) {
    return suspensions
        .find(practice)
        .map(practiceNow -> StopsAnswer.of(practiceNow, null))
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  /** Here until the page with the numbers of every month exists (6.5). */
  @GET
  @Path("arrivals")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_ARRIVALS_OF_PRACTICE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "Every route once, also with 0. Each Request that still exists counts once, with the last way in which its Record arrived, also when more files came later by upload",
      content =
          @Content(
              schema = @Schema(type = SchemaType.ARRAY, implementation = ArrivalCountAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, also while acting in a practice",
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
  public List<ArrivalCountAnswer> seeArrivals(@PathParam("practice") UUID practice) {
    if (suspensions.find(practice).isEmpty()) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return numbers.of(practice).entrySet().stream()
        .map(one -> new ArrivalCountAnswer(one.getKey(), one.getValue()))
        .toList();
  }

  @POST
  @Path("suspend")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SUSPEND_PRACTICE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "It is suspended, also when it was before. Then the first reason stays",
      content = @Content(schema = @Schema(implementation = StopsAnswer.class)))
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
      description = "not-allowed, also while acting in a practice",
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
      description = "stop-changed, because another one began and ended since. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "reason-missing or reason-too-long",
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
  public StopsAnswer suspend(@PathParam("practice") UUID practice, StopRequest request) {
    var asked = ProblemException.unlessPresent(request);
    return answer(suspensions.suspend(caller.signedIn(), practice, asked.seen(), asked.reason()));
  }

  @POST
  @Path("suspend/end")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.END_SUSPENSION, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "That one is over, also when it was before",
      content = @Content(schema = @Schema(implementation = StopsAnswer.class)))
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
      description = "not-allowed, also while acting in a practice",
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
      description = "stop-changed, because the page showed another one. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "resets-not-confirmed",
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
  public StopsAnswer endSuspension(
      @PathParam("practice") UUID practice, EndSuspensionRequest request) {
    var asked = ProblemException.unlessPresent(request);
    return answer(
        suspensions.end(
            caller.signedIn(),
            practice,
            ProblemException.unlessPresent(asked.stop()),
            Boolean.TRUE.equals(asked.resetsDone())));
  }

  @POST
  @Path("stop-new-requests")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.STOP_NEW_REQUESTS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "It can start no new ones, also when it was so before. Then the first reason stays",
      content = @Content(schema = @Schema(implementation = StopsAnswer.class)))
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
      description = "not-allowed, also while acting in a practice",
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
      description = "stop-changed, because another one began and ended since. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "reason-missing or reason-too-long",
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
  public StopsAnswer stopNewRequests(@PathParam("practice") UUID practice, StopRequest request) {
    var asked = ProblemException.unlessPresent(request);
    return answer(suspensions.stopNew(caller.signedIn(), practice, asked.seen(), asked.reason()));
  }

  @POST
  @Path("stop-new-requests/end")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ALLOW_NEW_REQUESTS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "That one is over, also when it was before",
      content = @Content(schema = @Schema(implementation = StopsAnswer.class)))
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
      description = "not-allowed, also while acting in a practice",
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
      description = "stop-changed, because the page showed another one. Nothing was changed",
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
  public StopsAnswer allowNewRequests(
      @PathParam("practice") UUID practice, AllowNewRequestsRequest request) {
    var asked = ProblemException.unlessPresent(request);
    return answer(
        suspensions.allowNew(
            caller.signedIn(), practice, ProblemException.unlessPresent(asked.stop())));
  }

  private static StopsAnswer answer(StopResult result) {
    return switch (result) {
      case StopResult.Done(var practice, var isNew) -> StopsAnswer.of(practice, isNew);
      case StopResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case StopResult.ReasonMissing() -> throw new ProblemException(ProblemCode.REASON_MISSING);
      case StopResult.ReasonTooLong() -> throw new ProblemException(ProblemCode.REASON_TOO_LONG);
      case StopResult.ResetsNotConfirmed() ->
          throw new ProblemException(ProblemCode.RESETS_NOT_CONFIRMED);
      case StopResult.ChangedMeanwhile() -> throw new ProblemException(ProblemCode.STOP_CHANGED);
    };
  }
}
