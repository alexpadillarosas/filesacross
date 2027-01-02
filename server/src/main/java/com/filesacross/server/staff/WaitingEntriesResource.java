package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.DirectoryResource.OldPracticeAnswer;
import com.filesacross.server.staff.DirectoryResource.OldPracticeSearch;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.DecisionResult;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.directory.EntryDecision;
import com.filesacross.transfers.directory.EntryDecisions;
import com.filesacross.transfers.directory.LookAlike;
import com.filesacross.transfers.directory.WaitingEntry;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The entries of the Directory that look like an earlier one, and what the Super Admin decides
 * about each. Only here does anybody learn which practice added one. Nothing here says whether
 * there are Requests for it.
 */
@Path("/api/staff/directory/waiting")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class WaitingEntriesResource {

  private static final String ABOUT = "about:blank";

  /** More than any person looks at. A page also names those that it showed before, or found. */
  private static final int LONGEST_LIST = 1000;

  /**
   * @param practice that added it
   * @param addedBy missing for somebody without a name
   * @param typedEmail what that person typed, if anything. Nobody confirmed it
   * @param unusual whether its name or suburb has unusual letters or words
   * @param tooManyWords whether they are too long to compare
   */
  @Schema(
      name = "WaitingEntry",
      requiredProperties = {
        "oldPractice",
        "practice",
        "practiceName",
        "addedAt",
        "unusual",
        "tooManyWords"
      })
  public record WaitingEntryAnswer(
      OldPracticeAnswer oldPractice,
      UUID practice,
      String practiceName,
      String addedBy,
      Instant addedAt,
      String typedEmail,
      boolean unusual,
      boolean tooManyWords) {

    static WaitingEntryAnswer of(WaitingEntry one) {
      return one == null
          ? null
          : new WaitingEntryAnswer(
              OldPracticeAnswer.of(one.entry()),
              one.practice(),
              one.practiceName(),
              one.addedBy(),
              one.addedAt(),
              one.typedEmail(),
              one.isUnusual(),
              one.hasTooManyWords());
    }
  }

  /**
   * @param entries the oldest first, at most 50
   * @param more whether others came later
   */
  @Schema(
      name = "WaitingEntries",
      requiredProperties = {"entries", "more"})
  public record WaitingEntriesAnswer(List<WaitingEntryAnswer> entries, boolean more) {}

  /**
   * Another entry beside the one that waits.
   *
   * @param similarName whether both have a name like the other's in a suburb like the other's
   * @param waiting whether it waits too, so that it can't be the one that stays
   * @param addedBy the name of the practice that added it. Left out when it can't be the one that
   *     stays, or when nothing says it
   * @param confirmedBy the name of the practice that confirmed its address. As above, and without
   *     an address
   * @param onePractice whether that is one and the same. Left out otherwise
   * @param checkedByUs whether the Super Admin was the second person for that address. Left out
   *     otherwise
   */
  @Schema(
      name = "LookAlike",
      requiredProperties = {"oldPractice", "samePhone", "similarName", "waiting"})
  public record LookAlikeAnswer(
      OldPracticeAnswer oldPractice,
      boolean samePhone,
      boolean similarName,
      boolean waiting,
      String addedBy,
      String confirmedBy,
      Boolean onePractice,
      Boolean checkedByUs) {

    static List<LookAlikeAnswer> all(List<LookAlike> found) {
      return found.stream().map(LookAlikeAnswer::of).toList();
    }

    private static LookAlikeAnswer of(LookAlike one) {
      var behind = one.behind();
      return new LookAlikeAnswer(
          OldPracticeAnswer.of(one.entry()),
          one.isSamePhone(),
          one.isSimilarName(),
          one.isWaiting(),
          behind == null ? null : behind.addedBy(),
          behind == null ? null : behind.confirmedBy(),
          behind != null && behind.isOnePractice() ? true : null,
          behind != null && behind.isSeenByPlatform() ? true : null);
    }
  }

  /**
   * One that waits, or how it was decided.
   *
   * @param entry left out when it was decided
   * @param similar those that look like it, at most 50. First those that could stay, then those
   *     that wait, then those that were rejected, and of each the most similar ones first
   * @param more whether others look like it too
   * @param decision left out while it waits
   * @param staying the entry that stays, only when both are the same
   */
  @Schema(
      name = "OpenedWaitingEntry",
      requiredProperties = {"similar", "more"})
  public record OpenedEntryAnswer(
      WaitingEntryAnswer entry,
      List<LookAlikeAnswer> similar,
      boolean more,
      EntryDecision decision,
      OldPracticeAnswer staying) {}

  /** As {@link DirectoryResource.FoundAnswer}, compared with the one that waits. */
  @Schema(
      name = "FoundLookAlikes",
      requiredProperties = {"entries", "more", "tooShort", "tooLong"})
  public record FoundLookAlikesAnswer(
      List<LookAlikeAnswer> entries, boolean more, boolean tooShort, boolean tooLong) {}

  /**
   * @param pressedBy the email of whoever decides, as the session said it. An old page can belong
   *     to somebody else
   * @param staying the entry that stays, only for SAME
   * @param onePlace for SAME: whether the person says that the web pages of both belong to one Old
   *     Practice. That is D-88, open, and this is the only place that asks for it
   * @param shown the entries that look like it and that the person has seen, also through a search
   */
  @Schema(requiredProperties = {"pressedBy", "decision", "shown"})
  public record EntryDecisionRequest(
      String pressedBy, EntryDecision decision, UUID staying, Boolean onePlace, List<UUID> shown) {}

  /**
   * A {@link Problem} that says what is different from what the page showed.
   *
   * @param similar those that look like it now, when one of them wasn't shown yet, at most 50 and
   *     the new ones first. Empty otherwise
   * @param more whether others look like it too
   * @param decision that counts, when it was decided before
   * @param staying the entry that stays, when that decision was SAME
   */
  @Schema(requiredProperties = {"type", "status", "code", "similar", "more"})
  public record EntryDecisionProblem(
      String type,
      int status,
      String code,
      List<LookAlikeAnswer> similar,
      boolean more,
      EntryDecision decision,
      OldPracticeAnswer staying) {}

  private final EntryDecisions decisions;
  private final CurrentCaller caller;

  WaitingEntriesResource(EntryDecisions decisions, CurrentCaller caller) {
    this.decisions = decisions;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WAITING_ENTRIES, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "The entries that wait, of every practice. With the ID of one in after, those that came later",
      content = @Content(schema = @Schema(implementation = WaitingEntriesAnswer.class)))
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
  public WaitingEntriesAnswer listWaitingEntries(@QueryParam("after") UUID after) {
    var found = decisions.waiting(after);
    return new WaitingEntriesAnswer(
        found.entries().stream().map(WaitingEntryAnswer::of).toList(), found.more());
  }

  @GET
  @Path("{entry}")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WAITING_ENTRIES, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "The entry with those that look like it, or how it was decided",
      content = @Content(schema = @Schema(implementation = OpenedEntryAnswer.class)))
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
      description = "not-found, also for an entry that never waited",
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
  public OpenedEntryAnswer openWaitingEntry(@PathParam("entry") UUID entry) {
    var found =
        decisions.open(entry).orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
    return new OpenedEntryAnswer(
        WaitingEntryAnswer.of(found.waiting()),
        LookAlikeAnswer.all(found.similar()),
        found.more(),
        found.decision(),
        orNull(found.staying()));
  }

  /** What is typed travels in the body, never in an address, because addresses end up in logs. */
  @POST
  @Path("{entry}/search")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WAITING_ENTRIES, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Other entries that fit, compared with this one, the best first",
      content = @Content(schema = @Schema(implementation = FoundLookAlikesAnswer.class)))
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
      description = "not-found, also for an entry that does not wait any more",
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
  public FoundLookAlikesAnswer searchLookAlikes(
      @PathParam("entry") UUID entry, OldPracticeSearch search) {
    var found =
        decisions
            .search(entry, ProblemException.unlessPresent(search).text())
            .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
    return new FoundLookAlikesAnswer(
        LookAlikeAnswer.all(found.entries()), found.more(), found.tooShort(), found.tooLong());
  }

  /** Once for each entry, and nobody can take it back. */
  @POST
  @Path("{entry}/decision")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.DECIDE_WAITING_ENTRY, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "204",
      description = "It is decided. Also when the same was decided before")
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
      description =
          "not-found, also for an entry that never waited, and when somebody else is signed in now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "entry-similar when an entry looks like it that this request does not name as shown, entry-decided when it was decided in another way, entry-waits when the entry that should stay waits itself, entry-gone when that one was merged or rejected itself, or entry-in-use when both were used. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = EntryDecisionProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response decideWaitingEntry(@PathParam("entry") UUID entry, EntryDecisionRequest request) {
    var asked = ProblemException.unlessPresent(request);
    if (!caller.session().email().equals(ProblemException.unlessPresent(asked.pressedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var decision = ProblemException.unlessPresent(asked.decision());
    var isSame = decision == EntryDecision.SAME;
    var shown = ProblemException.unlessPresent(asked.shown());
    shown.forEach(ProblemException::unlessPresent);
    if (shown.size() > LONGEST_LIST
        || isSame != (asked.staying() != null)
        || isSame && !Boolean.TRUE.equals(asked.onePlace())) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    return switch (decisions.decide(
        caller.signedIn(), entry, decision, asked.staying(), Set.copyOf(shown))) {
      case DecisionResult.Done() -> Response.noContent().build();
      case DecisionResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case DecisionResult.DecidedBefore(var before, var staying) ->
          problem(ProblemCode.ENTRY_DECIDED, List.of(), false, before, orNull(staying));
      case DecisionResult.NewSimilar(var similar, var more) ->
          problem(ProblemCode.ENTRY_SIMILAR, LookAlikeAnswer.all(similar), more, null, null);
      case DecisionResult.StayingWaits() ->
          problem(ProblemCode.ENTRY_WAITS, List.of(), false, null, null);
      case DecisionResult.StayingGone() ->
          problem(ProblemCode.ENTRY_GONE, List.of(), false, null, null);
      case DecisionResult.InUse() ->
          problem(ProblemCode.ENTRY_IN_USE, List.of(), false, null, null);
    };
  }

  private static OldPracticeAnswer orNull(DirectoryEntry entry) {
    return entry == null ? null : OldPracticeAnswer.of(entry);
  }

  private static Response problem(
      ProblemCode problem,
      List<LookAlikeAnswer> similar,
      boolean more,
      EntryDecision decision,
      OldPracticeAnswer staying) {
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(
            new EntryDecisionProblem(
                ABOUT, problem.status(), problem.code(), similar, more, decision, staying))
        .build();
  }
}
