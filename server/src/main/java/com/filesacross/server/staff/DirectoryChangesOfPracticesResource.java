package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.DirectoryChangeResource.ChangeAnswer;
import com.filesacross.server.staff.DirectoryChangeResource.OldPracticeChangeDecision;
import com.filesacross.server.staff.DirectoryChangeResource.OldPracticeChangePress;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.ChangeResult;
import com.filesacross.transfers.directory.Changes;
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
 * Which practice wants to replace the address of which Old Practice. Only for the Super Admin in
 * their own work, and never while they help a practice: one person could otherwise propose and
 * approve through two doors.
 */
@Path("/api/staff/directory/changes")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class DirectoryChangesOfPracticesResource {

  /**
   * @param practice whose person proposed it
   * @param requests how many open Requests of all practices wait for it, or, once the address was
   *     replaced, how many went to the new one
   * @param practices of how many practices those are
   * @param sharedEmail whether another Old Practice has the new address too
   */
  @Schema(
      name = "ChangeOfPractice",
      requiredProperties = {
        "practice",
        "practiceName",
        "change",
        "requests",
        "practices",
        "sharedEmail"
      })
  public record ChangeOfPracticeAnswer(
      UUID practice,
      String practiceName,
      ChangeAnswer change,
      int requests,
      int practices,
      boolean sharedEmail) {

    static ChangeOfPracticeAnswer of(Changes.OfPractice found) {
      return new ChangeOfPracticeAnswer(
          found.practice(),
          found.practiceName(),
          ChangeAnswer.of(found.change()),
          found.requests(),
          found.practices(),
          found.isSharedAddress());
    }
  }

  /**
   * @param changes at most 50. Those that wait with the oldest first, all others with the newest
   *     first
   * @param more whether there are others after these
   */
  @Schema(
      name = "ChangesOfPractices",
      requiredProperties = {"changes", "more"})
  public record ChangesAnswer(List<ChangeOfPracticeAnswer> changes, boolean more) {
    static ChangesAnswer of(Changes.OfEveryPractice found) {
      return new ChangesAnswer(
          found.changes().stream().map(ChangeOfPracticeAnswer::of).toList(), found.more());
    }
  }

  private final Changes changes;
  private final CurrentCaller caller;

  DirectoryChangesOfPracticesResource(Changes changes, CurrentCaller caller) {
    this.changes = changes;
    this.caller = caller;
  }

  /** What nobody has decided yet. The Super Admin can decide about each of them. */
  @GET
  @Path("waiting")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SHARED_ENTRY_CHANGES, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "The proposals that wait, of every practice. With the ID of one in before, those that came later",
      content = @Content(schema = @Schema(implementation = ChangesAnswer.class)))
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
  public ChangesAnswer listWaitingChangesOfPractices(@QueryParam("before") UUID before) {
    return ChangesAnswer.of(changes.waitingOfEveryPractice(caller.signedIn(), before));
  }

  /** All others. */
  @GET
  @Path("ended")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SHARED_ENTRY_CHANGES, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "The proposals that wait no more, of every practice. With the ID of one in before, those that are older",
      content = @Content(schema = @Schema(implementation = ChangesAnswer.class)))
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
  public ChangesAnswer listChangesOfPractices(@QueryParam("before") UUID before) {
    return ChangesAnswer.of(changes.endedOfEveryPractice(caller.signedIn(), before));
  }

  /** Alone, or after the second person of the practice. */
  @POST
  @Path("{practice}/{change}/decide")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.DECIDE_SHARED_ENTRY_CHANGE_OF_PRACTICE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "It is decided, also when the Super Admin decided the same before",
      content = @Content(schema = @Schema(implementation = ChangeAnswer.class)))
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
          "not-allowed. For an approval also practice-not-checked, product-off or practice-suspended, about the practice of the proposal. Nothing was saved",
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
          "entry-change-decided when it was decided in another way or the time is over, second-person-needed when the Super Admin proposed it as somebody of that practice, entry-doubtful, entry-own-email when the new address is one of that practice, or entry-email-stopped. Nothing was saved",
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
  public Response decideChangeOfPractice(
      @PathParam("practice") UUID practice,
      @PathParam("change") UUID change,
      OldPracticeChangeDecision request) {
    var decision = ProblemException.unlessPresent(request);
    onlyFrom(decision.pressedBy());
    return answer(
        changes.decideAsSuperAdmin(
            caller.signedIn(),
            practice,
            change,
            ProblemException.unlessPresent(decision.approved())));
  }

  /** After an approval that was wrong. Nothing that was sent before comes back to life. */
  @POST
  @Path("{practice}/{change}/reverse")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.REVERSE_SHARED_ENTRY_CHANGE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "The earlier address is the one of the Old Practice again, also when it was before. Whatever waited for it is rejected, of whichever practice",
      content = @Content(schema = @Schema(implementation = ChangeAnswer.class)))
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
      description = "not-allowed",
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
          "entry-change-not-last when it wasn't approved, or when the Old Practice has another address since. Then that change must be reversed first. Nothing was saved",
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
  public Response reverseChangeOfPractice(
      @PathParam("practice") UUID practice,
      @PathParam("change") UUID change,
      OldPracticeChangePress request) {
    onlyFrom(ProblemException.unlessPresent(request).pressedBy());
    return answer(changes.reverse(caller.signedIn(), practice, change));
  }

  private static Response answer(ChangeResult result) {
    return result instanceof ChangeResult.Done(var _, var change)
        ? Response.ok(ChangeAnswer.of(change)).build()
        : DirectoryChangeResource.refused(result);
  }

  private void onlyFrom(String email) {
    if (!caller.session().email().equals(ProblemException.unlessPresent(email))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
