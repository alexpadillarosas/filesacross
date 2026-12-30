package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.DirectoryCallResource.CallDetails;
import com.filesacross.server.staff.DirectoryCallResource.OverviewAnswer;
import com.filesacross.server.staff.DirectoryCallResource.WrongEntryCallProblem;
import com.filesacross.server.staff.DirectoryResource.EntryLimitProblem;
import com.filesacross.server.staff.DirectoryResource.OldPracticeAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.CallResult;
import com.filesacross.transfers.directory.ChangeResult;
import com.filesacross.transfers.directory.Changes;
import com.filesacross.transfers.directory.ProposedChange;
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
 * The proposals to replace the email address of an Old Practice, for the people of a practice. Only
 * the own ones are in any answer. That another practice proposed one, only the state of the address
 * says.
 */
@Path("/api/staff/practices/{practice}/directory")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class DirectoryChangeResource {

  /**
   * A proposal of the own practice, or of any practice for the Super Admin.
   *
   * @param phone the number that was called
   * @param listing the web page where the caller found it. Only a link for a person
   * @param oldEmail the address that it replaces
   * @param newEmail the address that the caller was given
   * @param proposedBy missing for somebody without a name
   * @param own whether whoever asks proposed it, and so can't approve it
   * @param possibleDuplicate whether the Old Practice can be in the list twice, so that nobody can
   *     approve it now
   * @param decideBy when it ends if nobody decides
   * @param secondBy the second person, if there was one of the practice
   * @param decidedBySuperAdmin whether the Super Admin decided, alone or after the second person
   * @param endedAt missing while nobody has decided
   */
  @Schema(
      name = "OldPracticeChange",
      requiredProperties = {
        "id",
        "oldPractice",
        "phone",
        "listing",
        "oldEmail",
        "newEmail",
        "proposedAt",
        "own",
        "state",
        "possibleDuplicate",
        "decideBy",
        "decidedBySuperAdmin"
      })
  public record ChangeAnswer(
      UUID id,
      OldPracticeAnswer oldPractice,
      String phone,
      String listing,
      String oldEmail,
      String newEmail,
      String proposedBy,
      Instant proposedAt,
      boolean own,
      ProposedChange.ChangeState state,
      boolean possibleDuplicate,
      Instant decideBy,
      String secondBy,
      boolean decidedBySuperAdmin,
      Instant endedAt) {

    static ChangeAnswer of(ProposedChange change) {
      return new ChangeAnswer(
          change.id(),
          OldPracticeAnswer.of(change.entry()),
          change.phone(),
          change.listing(),
          change.oldEmail(),
          change.newEmail(),
          change.proposedBy(),
          change.proposedAt(),
          change.isOfAsker(),
          change.state(),
          change.isDoubtful(),
          change.decideBy(),
          change.secondBy(),
          change.isDecidedBySuperAdmin(),
          change.endedAt());
    }
  }

  /**
   * @param changes the oldest first
   */
  @Schema(
      name = "WaitingChanges",
      requiredProperties = {"changes"})
  public record WaitingChangesAnswer(List<ChangeAnswer> changes) {}

  /** As it would be saved, with the address that it would replace. */
  @Schema(
      name = "CheckedOldPracticeChange",
      requiredProperties = {"oldEmail", "listing", "newEmail"})
  public record CheckedChangeAnswer(String oldEmail, String listing, String newEmail) {}

  /**
   * @param form made once for each form that is opened, so that sending it again proposes nothing
   *     twice
   * @param typedBy the email of whoever typed it, as the session said it
   * @param oldEmail the address that the page showed as the one that is replaced
   * @param details of the call. Its email is the new address
   */
  @Schema(requiredProperties = {"form", "typedBy", "oldEmail", "details"})
  public record NewOldPracticeChangeRequest(
      UUID form, String typedBy, String oldEmail, CallDetails details) {}

  /**
   * @param approved whether the new address takes the place of the old one
   * @param pressedBy the email of whoever pressed, as the session said it
   */
  @Schema(requiredProperties = {"approved", "pressedBy"})
  public record OldPracticeChangeDecision(Boolean approved, String pressedBy) {}

  /**
   * @param pressedBy the email of whoever pressed, as the session said it
   */
  @Schema(requiredProperties = {"pressedBy"})
  public record OldPracticeChangePress(String pressedBy) {}

  private final Changes changes;
  private final CurrentCaller caller;

  DirectoryChangeResource(Changes changes, CurrentCaller caller) {
    this.changes = changes;
    this.caller = caller;
  }

  /** What nobody of the own practice has decided yet, also what waits for the Super Admin. */
  @GET
  @Path("changes/waiting")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.FIND_SHARED_ENTRY, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "The proposals that wait, also those of whoever asks",
      content = @Content(schema = @Schema(implementation = WaitingChangesAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, product-off or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for another practice",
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
  public WaitingChangesAnswer listWaitingChanges(@PathParam("practice") UUID practice) {
    onlyOwn(practice);
    return new WaitingChangesAnswer(
        changes.waiting(caller.scope(), caller.id()).stream().map(ChangeAnswer::of).toList());
  }

  /** So that the page can show both addresses, before anything is put on hold. */
  @POST
  @Path("entries/{entry}/changes/check")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.PROPOSE_SHARED_ENTRY_CHANGE, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It can be proposed like this. Nothing was saved yet",
      content = @Content(schema = @Schema(implementation = CheckedChangeAnswer.class)))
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
      description = "not-allowed, product-off or practice-suspended, or practice-not-checked",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "entry-change-waits when one waits already, of whichever practice, entry-same-address, entry-no-address, entry-own-email, entry-email-stopped, or entry-doubtful. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "entry-call-wrong, with everything that is missing. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongEntryCallProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response checkOldPracticeChange(
      @PathParam("practice") UUID practice, @PathParam("entry") UUID entry, CallDetails request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request).typed();
    return answer(changes.check(caller.scope(), entry, typed));
  }

  /** From then on, everything that was sent to the old address is on hold, in every practice. */
  @POST
  @Path("entries/{entry}/changes")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.PROPOSE_SHARED_ENTRY_CHANGE, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "It is proposed, also when the same form was sent before. What became of it, the answer says",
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
      description = "not-allowed, product-off or practice-suspended, or practice-not-checked",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "entry-change-waits when one waits already, of whichever practice, entry-same-address, entry-no-address, entry-own-email, entry-email-stopped, entry-doubtful, address-changed when the Old Practice has another address by now than the page showed, or form-used when this form proposed something else before. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "entry-call-wrong, with everything that is missing. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongEntryCallProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "entry-call-limit, because a proposal counts as a call. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = EntryLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response proposeOldPracticeChange(
      @PathParam("practice") UUID practice,
      @PathParam("entry") UUID entry,
      NewOldPracticeChangeRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    onlyFrom(typed.typedBy());
    return answer(
        changes.propose(
            caller.scope(),
            caller.signedIn(),
            ProblemException.unlessPresent(typed.form()),
            entry,
            ProblemException.unlessPresent(typed.oldEmail()),
            ProblemException.unlessPresent(typed.details()).typed()));
  }

  /** By a second person. */
  @POST
  @Path("changes/{change}/decide")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.DECIDE_SHARED_ENTRY_CHANGE, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "It is decided, also when the same person decided the same before. Whether the Super Admin must approve it too, its state says",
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
          "not-allowed, product-off or practice-suspended. For an approval also practice-not-checked",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "second-person-needed when whoever decides proposed it, only-filesacross-confirms when only the Super Admin decides now, entry-change-decided when it was decided in another way or the time is over, entry-doubtful, entry-own-email, or entry-email-stopped. Nothing was saved",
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
  public Response decideOldPracticeChange(
      @PathParam("practice") UUID practice,
      @PathParam("change") UUID change,
      OldPracticeChangeDecision request) {
    onlyOwn(practice);
    var decision = ProblemException.unlessPresent(request);
    onlyFrom(decision.pressedBy());
    return answer(
        changes.decide(
            caller.scope(),
            caller.signedIn(),
            change,
            ProblemException.unlessPresent(decision.approved())));
  }

  /** By whoever proposed it. */
  @POST
  @Path("changes/{change}/take-back")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.TAKE_BACK_SHARED_ENTRY_CHANGE, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It is taken back, also when it was before",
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
      description = "not-allowed or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "not-the-proposer, or entry-change-decided. Nothing was saved",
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
  public Response takeBackOldPracticeChange(
      @PathParam("practice") UUID practice,
      @PathParam("change") UUID change,
      OldPracticeChangePress request) {
    onlyOwn(practice);
    onlyFrom(ProblemException.unlessPresent(request).pressedBy());
    return answer(changes.takeBack(caller.scope(), caller.signedIn(), change));
  }

  private static Response answer(ChangeResult result) {
    return switch (result) {
      case ChangeResult.Done(var found, var _) -> Response.ok(OverviewAnswer.of(found)).build();
      case ChangeResult.CanBeProposed(var oldEmail, var call) ->
          Response.ok(new CheckedChangeAnswer(oldEmail, call.listing(), call.email())).build();
      default -> refused(result);
    };
  }

  /** Everything that saved nothing. Also for the Super Admin. */
  static Response refused(ChangeResult result) {
    return switch (result) {
      case ChangeResult.Wrong(var fields) ->
          DirectoryCallResource.refused(new CallResult.Wrong(fields));
      case ChangeResult.Limit(var nextAt) ->
          DirectoryCallResource.refused(new CallResult.Limit(nextAt));
      case ChangeResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case ChangeResult.NothingToReplace() ->
          throw new ProblemException(ProblemCode.ENTRY_NO_ADDRESS);
      case ChangeResult.SameAddress() -> throw new ProblemException(ProblemCode.ENTRY_SAME_ADDRESS);
      case ChangeResult.AddressChanged() -> throw new ProblemException(ProblemCode.ADDRESS_CHANGED);
      case ChangeResult.Doubtful() -> throw new ProblemException(ProblemCode.ENTRY_DOUBTFUL);
      case ChangeResult.OneWaits() -> throw new ProblemException(ProblemCode.ENTRY_CHANGE_WAITS);
      case ChangeResult.EmailStopped() ->
          throw new ProblemException(ProblemCode.ENTRY_EMAIL_STOPPED);
      case ChangeResult.OwnEmail() -> throw new ProblemException(ProblemCode.ENTRY_OWN_EMAIL);
      case ChangeResult.FormUsed() -> throw new ProblemException(ProblemCode.FORM_USED);
      case ChangeResult.SecondPersonNeeded() ->
          throw new ProblemException(ProblemCode.SECOND_PERSON_NEEDED);
      case ChangeResult.NotTheProposer() ->
          throw new ProblemException(ProblemCode.NOT_THE_PROPOSER);
      case ChangeResult.OnlySuperAdmin() ->
          throw new ProblemException(ProblemCode.ONLY_FILESACROSS_CONFIRMS);
      case ChangeResult.DecidedBefore() ->
          throw new ProblemException(ProblemCode.ENTRY_CHANGE_DECIDED);
      case ChangeResult.NotTheLast() ->
          throw new ProblemException(ProblemCode.ENTRY_CHANGE_NOT_LAST);
      case ChangeResult.Done _, ChangeResult.CanBeProposed _ ->
          throw new IllegalArgumentException("This wasn't refused");
    };
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  /** Whoever is signed in now may not be the one whose page this was. */
  private void onlyFrom(String email) {
    if (!caller.session().email().equals(ProblemException.unlessPresent(email))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
