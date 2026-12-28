package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.help.PracticeHelps;
import com.filesacross.core.history.Visit;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The Super Admin acts in a practice to help with its settings and accounts. {@link
 * PracticeHelpStartResource} begins it. Every later request of that tab names the entry in the
 * header {@link com.filesacross.server.access.AccessFilter#HELP}.
 */
@Path("/api/staff/practice-help")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PracticeHelpResource {

  public enum VisitKind {
    PRACTICE_HELP_STARTED,
    PRACTICE_HELP_LEFT,
    PRACTICE_HELP_ENDED,
    PRACTICE_PAGE_SEEN
  }

  /**
   * @param practiceName as it is now
   * @param page only for one that was looked at
   */
  @Schema(
      name = "PracticeVisit",
      requiredProperties = {"id", "kind", "at", "practiceName"})
  public record VisitAnswer(
      UUID id, VisitKind kind, Instant at, String practiceName, PracticeHelps.Page page) {

    static VisitAnswer of(Visit visit) {
      return new VisitAnswer(
          visit.id(),
          VisitKind.valueOf(visit.type()),
          visit.at(),
          visit.practiceName(),
          visit.page() == null ? null : PracticeHelps.Page.valueOf(visit.page()));
    }
  }

  /**
   * @param visits the newest first, at most 100
   * @param more whether there are older ones, which stay stored
   */
  @Schema(
      name = "PracticeVisits",
      requiredProperties = {"visits", "more"})
  public record VisitsAnswer(List<VisitAnswer> visits, boolean more) {}

  private final PracticeHelps helps;
  private final CurrentCaller caller;

  PracticeHelpResource(PracticeHelps helps, CurrentCaller caller) {
    this.helps = helps;
    this.caller = caller;
  }

  /** "Leave". */
  @DELETE
  @Access(action = Action.STOP_HELPING, signIn = SignIn.SUPPORT)
  @APIResponse(
      responseCode = "204",
      description = "Nothing that names this entry goes through any more")
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "help-ended, when it had ended before, or not-allowed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when a change that is under way takes too long. Then the tab still acts in the practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public void stopHelping() {
    helps.stop(caller.signedIn());
  }

  /** The person did something on the page. The filter has begun the time again. */
  @POST
  @Path("active")
  @Access(action = Action.GO_ON_HELPING, signIn = SignIn.SUPPORT)
  @APIResponse(responseCode = "204", description = "The time without activity begins again")
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "help-ended or not-allowed",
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
  public void goOnHelping() {
    // As for every change: see AccessFilter.
  }

  @GET
  @Path("history")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_HELP_HISTORY, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Where the Super Admin acted, when, and which pages were looked at",
      content = @Content(schema = @Schema(implementation = VisitsAnswer.class)))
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
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public VisitsAnswer listHelpHistory() {
    var newest = helps.visits();
    return new VisitsAnswer(
        newest.visits().stream().map(VisitAnswer::of).toList(), newest.isMoreLeft());
  }
}
