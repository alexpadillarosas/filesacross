package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.DirectoryChangeResource.ChangeAnswer;
import com.filesacross.server.staff.DirectoryResource.EntryLimitProblem;
import com.filesacross.server.staff.DirectoryResource.OldPracticeAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.CallResult;
import com.filesacross.transfers.directory.Calls;
import com.filesacross.transfers.directory.NewCall;
import com.filesacross.transfers.directory.OldPractice;
import com.filesacross.transfers.directory.RecordedCall;
import com.filesacross.transfers.directory.SendingAddress;
import com.filesacross.transfers.directory.WrongEntryCall;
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
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The calls that confirm the email addresses of Old Practices, for the people of a practice. Only
 * what the own practice did is in any answer: of the others, only that an address is confirmed.
 */
@Path("/api/staff/practices/{practice}/directory")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class DirectoryCallResource {

  private static final String ABOUT = "about:blank";

  /** Whether a Request may go to an Old Practice, or why not. */
  public enum OldPracticeAddress {
    CONFIRMED,
    NOT_CONFIRMED,
    WAITS_FOR_SECOND_PERSON,
    POSSIBLE_DUPLICATE,
    /** FilesAcross found that it is the same Old Practice as another entry. */
    MERGED,
    /** FilesAcross didn't accept it. */
    REJECTED,
    /**
     * Emails to it came back, or somebody there marked one as spam. Nobody learns which, or whose.
     */
    STOPPED,
    /**
     * Somebody wants to replace it, so everything to it is on hold. Whose proposal that is, nobody
     * learns unless it is their own.
     */
    CHANGE_PROPOSED;

    static OldPracticeAddress of(SendingAddress address) {
      return switch (address) {
        case SendingAddress.Confirmed _ -> CONFIRMED;
        case SendingAddress.None.NOT_CONFIRMED -> NOT_CONFIRMED;
        case SendingAddress.None.WAITS_FOR_SECOND_PERSON -> WAITS_FOR_SECOND_PERSON;
        case SendingAddress.None.POSSIBLE_DUPLICATE -> POSSIBLE_DUPLICATE;
        case SendingAddress.None.MERGED -> MERGED;
        case SendingAddress.None.REJECTED -> REJECTED;
        case SendingAddress.None.RETURNED, SendingAddress.None.COMPLAINT -> STOPPED;
        case SendingAddress.None.CHANGE_PROPOSED -> CHANGE_PROPOSED;
      };
    }
  }

  /**
   * A call of the own practice, or of any practice for the Super Admin.
   *
   * @param phone the number that was called
   * @param listing the web page where the caller found it. Only a link for a person
   * @param email the address that the caller was given
   * @param calledBy missing for somebody without a name
   * @param own whether whoever asks made the call
   * @param possibleDuplicate whether the Old Practice can be in the list twice, so that this call
   *     can only be dropped now
   * @param endedAt missing while it waits, and also when another practice was faster and nobody has
   *     decided since
   * @param decidedBy the second person, if there was one of the practice
   * @param decidedBySuperAdmin whether the Super Admin was the second person
   */
  @Schema(
      name = "OldPracticeCall",
      requiredProperties = {
        "id",
        "oldPractice",
        "phone",
        "listing",
        "email",
        "calledAt",
        "own",
        "state",
        "possibleDuplicate",
        "decidedBySuperAdmin"
      })
  public record CallAnswer(
      UUID id,
      OldPracticeAnswer oldPractice,
      String phone,
      String listing,
      String email,
      String calledBy,
      Instant calledAt,
      boolean own,
      RecordedCall.CallState state,
      boolean possibleDuplicate,
      Instant endedAt,
      String decidedBy,
      boolean decidedBySuperAdmin) {

    static CallAnswer of(RecordedCall call) {
      return new CallAnswer(
          call.id(),
          OldPracticeAnswer.of(call.entry()),
          call.phone(),
          call.listing(),
          call.email(),
          call.calledBy(),
          call.calledAt(),
          call.isOfAsker(),
          call.state(),
          call.isDoubtful(),
          call.endedAt(),
          call.decidedBy(),
          call.isDecidedBySuperAdmin());
    }
  }

  /**
   * @param staying the entry to use instead, when FilesAcross found that both are the same Old
   *     Practice. Left out otherwise
   * @param changeProposed whether somebody wants to replace the address, in whatever practice. The
   *     address says that only when nothing worse is to say about it
   * @param missingChecks why the own practice can't confirm an address now
   * @param typedEmail what somebody of the own practice typed when they added the entry. Nobody
   *     confirmed it
   * @param needsSecond whether a call of whoever asks would wait for a second person, because they
   *     added the number
   * @param onlyFilesAcross whether every call waits until the Super Admin has decided about it
   * @param call of the own practice, if there is one. After recording or deciding, exactly that
   *     call
   * @param change of the own practice, if it proposed one: the one that waits, or else the newest.
   *     After proposing or deciding, exactly that one
   */
  @Schema(
      name = "OldPracticeOverview",
      requiredProperties = {
        "oldPractice",
        "address",
        "changeProposed",
        "missingChecks",
        "needsSecond",
        "onlyFilesAcross"
      })
  public record OverviewAnswer(
      OldPracticeAnswer oldPractice,
      OldPracticeAnswer staying,
      OldPracticeAddress address,
      boolean changeProposed,
      List<PracticeCheck> missingChecks,
      String typedEmail,
      boolean needsSecond,
      boolean onlyFilesAcross,
      CallAnswer call,
      ChangeAnswer change) {

    static OverviewAnswer of(OldPractice found) {
      return new OverviewAnswer(
          OldPracticeAnswer.of(found.entry()),
          found.staying() == null ? null : OldPracticeAnswer.of(found.staying()),
          OldPracticeAddress.of(found.address()),
          found.isChangeProposed(),
          found.missingChecks().stream().sorted().toList(),
          found.typedEmail(),
          found.needsSecond(),
          found.onlySuperAdmin(),
          found.call() == null ? null : CallAnswer.of(found.call()),
          found.change() == null ? null : ChangeAnswer.of(found.change()));
    }
  }

  /**
   * @param calls the oldest first, at most 50
   * @param more whether others wait too
   * @param onlyFilesAcross whether only the Super Admin can decide about them now
   */
  @Schema(
      name = "WaitingCalls",
      requiredProperties = {"calls", "more", "onlyFilesAcross"})
  public record WaitingAnswer(List<CallAnswer> calls, boolean more, boolean onlyFilesAcross) {}

  /**
   * @param called whether the person says that they called the number of the entry
   * @param listing the web page where they found the number
   * @param email the address that they were given
   */
  @Schema(
      name = "OldPracticeCallDetails",
      requiredProperties = {"called", "listing", "email"})
  public record CallDetails(Boolean called, String listing, String email) {

    NewCall.Typed typed() {
      return new NewCall.Typed(Boolean.TRUE.equals(called), listing, email);
    }
  }

  /** As it would be saved. */
  @Schema(
      name = "CheckedOldPracticeCall",
      requiredProperties = {"listing", "email"})
  public record CheckedCallAnswer(String listing, String email) {}

  /**
   * @param form made once for each form that is opened, so that sending it again records nothing
   *     twice
   * @param typedBy the email of whoever typed it, as the session said it. An old page can belong to
   *     somebody else
   */
  @Schema(requiredProperties = {"form", "typedBy", "details"})
  public record NewOldPracticeCallRequest(UUID form, String typedBy, CallDetails details) {}

  /**
   * @param listed whether the web page of the call shows the number
   * @param pressedBy the email of whoever pressed, as the session said it
   */
  @Schema(requiredProperties = {"listed", "pressedBy"})
  public record OldPracticeCallDecision(Boolean listed, String pressedBy) {}

  /** A {@link Problem} that names everything that is missing. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record WrongEntryCallProblem(
      String type, int status, String code, List<WrongEntryCall> wrong) {}

  private final Calls calls;
  private final CurrentCaller caller;

  DirectoryCallResource(Calls calls, CurrentCaller caller) {
    this.calls = calls;
    this.caller = caller;
  }

  /** One Old Practice as it is now, with what the own practice did about its address. */
  @GET
  @Path("entries/{entry}")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SHARED_ENTRY, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "The Old Practice",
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
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public OverviewAnswer seeOldPractice(
      @PathParam("practice") UUID practice, @PathParam("entry") UUID entry) {
    onlyOwn(practice);
    return calls
        .find(caller.scope(), caller.id(), entry)
        .map(OverviewAnswer::of)
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  /** What waits for a second person in the own practice. */
  @GET
  @Path("calls/waiting")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.FIND_SHARED_ENTRY, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "The calls that wait, also those of whoever asks. With the ID of one in before, those that came later",
      content = @Content(schema = @Schema(implementation = WaitingAnswer.class)))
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
  public WaitingAnswer listWaitingCalls(
      @PathParam("practice") UUID practice, @QueryParam("before") UUID before) {
    onlyOwn(practice);
    var waiting = calls.waiting(caller.scope(), caller.id(), before);
    return new WaitingAnswer(
        waiting.calls().stream().map(CallAnswer::of).toList(),
        waiting.more(),
        waiting.onlySuperAdmin());
  }

  /** So that the page can show which address will be confirmed, before it is. */
  @POST
  @Path("entries/{entry}/calls/check")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONFIRM_ADDRESS_AGAIN, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It can be recorded like this. Nothing was saved yet",
      content = @Content(schema = @Schema(implementation = CheckedCallAnswer.class)))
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
          "not-allowed, practice-suspended, practice-not-checked, or product-off unless it is about an address that is stopped",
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
          "entry-doubtful, entry-merged, entry-rejected, entry-address-stopped when it isn't the address that is stopped, entry-email-stopped, or entry-change-waits when it is and somebody wants to replace it. Nothing was saved",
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
  public Response checkOldPracticeCall(
      @PathParam("practice") UUID practice, @PathParam("entry") UUID entry, CallDetails request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request).typed();
    return answer(calls.check(caller.scope(), caller.signedIn(), entry, typed));
  }

  @POST
  @Path("entries/{entry}/calls")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONFIRM_ADDRESS_AGAIN, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "The call is recorded, also when the same form was sent before. What became of its address, the answer says",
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
          "not-allowed, practice-suspended, practice-not-checked, or product-off unless it is about an address that is stopped",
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
          "entry-doubtful, entry-merged, entry-rejected, entry-address-stopped, entry-email-stopped, entry-change-waits, or form-used when this form recorded a call with other details before. Nothing was saved",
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
      description = "entry-call-limit, and nothing was saved",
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
  public Response recordOldPracticeCall(
      @PathParam("practice") UUID practice,
      @PathParam("entry") UUID entry,
      NewOldPracticeCallRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    onlyFrom(typed.typedBy());
    return answer(
        calls.record(
            caller.scope(),
            caller.signedIn(),
            ProblemException.unlessPresent(typed.form()),
            entry,
            ProblemException.unlessPresent(typed.details()).typed()));
  }

  /** By a second person, who opened the web page. */
  @POST
  @Path("calls/{call}/decide")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.DECIDE_ADDRESS_AGAIN, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "It is decided, also when the same person decided the same before. What became of the address, the answer says",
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
          "not-allowed, practice-suspended, practice-not-checked, or product-off unless it is about an address that is stopped",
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
          "second-person-needed when whoever decides made the call, only-filesacross-confirms when only the Super Admin decides now, entry-call-decided when it was decided in another way, entry-doubtful, entry-merged, entry-rejected, entry-address-stopped, entry-email-stopped, or entry-change-waits. Nothing was saved",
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
  public Response decideOldPracticeCall(
      @PathParam("practice") UUID practice,
      @PathParam("call") UUID call,
      OldPracticeCallDecision request) {
    onlyOwn(practice);
    var decision = ProblemException.unlessPresent(request);
    onlyFrom(decision.pressedBy());
    return answer(
        calls.decide(
            caller.scope(),
            caller.signedIn(),
            call,
            ProblemException.unlessPresent(decision.listed())));
  }

  private static Response answer(CallResult result) {
    return switch (result) {
      case CallResult.Done(var found, var _) -> Response.ok(OverviewAnswer.of(found)).build();
      case CallResult.CanBeRecorded(var call) ->
          Response.ok(new CheckedCallAnswer(call.listing(), call.email())).build();
      default -> refused(result);
    };
  }

  /** Everything that saved nothing. Also for the Super Admin. */
  static Response refused(CallResult result) {
    return switch (result) {
      case CallResult.Wrong(var fields) -> {
        var problem = ProblemCode.ENTRY_CALL_WRONG;
        yield problem(
            problem, new WrongEntryCallProblem(ABOUT, problem.status(), problem.code(), fields));
      }
      case CallResult.Limit(var nextAt) -> {
        var problem = ProblemCode.ENTRY_CALL_LIMIT;
        yield problem(
            problem, new EntryLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
      }
      case CallResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case CallResult.Doubtful() -> throw new ProblemException(ProblemCode.ENTRY_DOUBTFUL);
      case CallResult.Merged() -> throw new ProblemException(ProblemCode.ENTRY_MERGED);
      case CallResult.Rejected() -> throw new ProblemException(ProblemCode.ENTRY_REJECTED);
      case CallResult.AddressStopped() ->
          throw new ProblemException(ProblemCode.ENTRY_ADDRESS_STOPPED);
      case CallResult.ChangeProposed() ->
          throw new ProblemException(ProblemCode.ENTRY_CHANGE_WAITS);
      case CallResult.EmailStopped() -> throw new ProblemException(ProblemCode.ENTRY_EMAIL_STOPPED);
      case CallResult.FormUsed() -> throw new ProblemException(ProblemCode.FORM_USED);
      case CallResult.SecondPersonNeeded() ->
          throw new ProblemException(ProblemCode.SECOND_PERSON_NEEDED);
      case CallResult.OnlySuperAdmin() ->
          throw new ProblemException(ProblemCode.ONLY_FILESACROSS_CONFIRMS);
      case CallResult.DecidedBefore() -> throw new ProblemException(ProblemCode.ENTRY_CALL_DECIDED);
      case CallResult.Done _, CallResult.CanBeRecorded _ ->
          throw new IllegalArgumentException("This wasn't refused");
    };
  }

  private static Response problem(ProblemCode problem, Object body) {
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(body).build();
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
