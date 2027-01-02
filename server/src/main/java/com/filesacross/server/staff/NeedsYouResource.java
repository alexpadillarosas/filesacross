package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.DirectoryResource.OldPracticeAnswer;
import com.filesacross.server.staff.RequestPauseResource.PauseDayProblem;
import com.filesacross.server.staff.RequestResource.ListedOldPracticeAnswer;
import com.filesacross.server.staff.RequestResource.OpenMarkAnswer;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.CallAbout;
import com.filesacross.transfers.requests.CallAgainResult;
import com.filesacross.transfers.requests.CallsAgain;
import com.filesacross.transfers.requests.Need;
import com.filesacross.transfers.requests.NeedsYou;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.Task;
import com.filesacross.transfers.requests.TaskReason;
import com.filesacross.transfers.requests.TaskStep;
import com.filesacross.transfers.requests.TasksNow;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * What waits for whoever asks, and the two things that Staff can say about a call. As in {@link
 * RequestResource}, no address says anything about a Patient.
 */
@Path("/api/staff/practices/{practice}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class NeedsYouResource {

  /** So many calls one Request can't have. Each of the four messages is open once. */
  private static final int MOST_CALLS = 20;

  /**
   * One reason, as a fixed word. It never holds a name or a number of anybody.
   *
   * @param about whom to phone because of it. Left out when it is no call
   * @param day left out when the words of the reason need none
   * @param message what somebody must tell the Patient. Left out for every other reason, and when
   *     this version doesn't know it
   */
  @Schema(
      name = "Need",
      requiredProperties = {"reason"})
  public record NeedAnswer(
      TaskReason reason, CallAbout about, LocalDate day, PatientMessage message) {

    static NeedAnswer of(Need need) {
      return new NeedAnswer(need.reason(), need.reason().call(), need.day(), need.message());
    }
  }

  /**
   * One task. Only "patient", "callName" and "phone" can be about a Patient or Signer.
   *
   * @param id the same as long as it is the same task
   * @param call whether somebody must phone
   * @param request left out when it is about an address, and so are the next three
   * @param oldPractice left out when it is about an address
   * @param entry the Old Practice whose address it is about. Left out otherwise
   * @param callName the Patient, or whoever signed. Left out when it is another call or none, and
   *     when nobody knows who signed
   * @param signer whether the call is to whoever signed for the Patient. Left out otherwise
   * @param stillToSign whether somebody else was going to sign and nobody has, so the call is for
   *     that person, whose name nobody knows. Left out otherwise
   * @param phone left out when it is no call, or when no number is known
   * @param reasons what comes first gives the step
   */
  @Schema(
      name = "Task",
      requiredProperties = {"id", "step", "call", "reasons", "urgent"})
  public record TaskAnswer(
      String id,
      TaskStep step,
      boolean call,
      UUID request,
      UUID pack,
      String reference,
      String patient,
      ListedOldPracticeAnswer oldPractice,
      OldPracticeAnswer entry,
      String callName,
      Boolean signer,
      Boolean stillToSign,
      String phone,
      List<NeedAnswer> reasons,
      boolean urgent,
      LocalDate appointment) {

    /** Never a name or a number, because this can get into a log. */
    @Override
    public String toString() {
      return "TaskAnswer " + id;
    }

    static TaskAnswer of(Task task) {
      var isAddress = task.isAboutAddress();
      return new TaskAnswer(
          task.id(),
          task.step(),
          task.isCall(),
          task.request(),
          task.pack(),
          task.reference(),
          task.patient(),
          isAddress ? null : ListedOldPracticeAnswer.of(task.oldPractice()),
          isAddress ? OldPracticeAnswer.of(task.oldPractice()) : null,
          task.callName(),
          task.isSigner() ? true : null,
          task.isStillToSign() ? true : null,
          task.phone(),
          task.reasons().stream().map(NeedAnswer::of).toList(),
          task.isUrgent(),
          task.appointment());
    }
  }

  /**
   * @param tasks in the order in which to do them
   * @param today by the calendar of the practice
   * @param now always with a mark, however many there are
   */
  @Schema(
      name = "NeedsYou",
      requiredProperties = {"tasks", "today", "now"})
  public record NeedsYouAnswer(List<TaskAnswer> tasks, LocalDate today, OpenMarkAnswer now) {

    static NeedsYouAnswer of(TasksNow found) {
      return new NeedsYouAnswer(
          found.tasks().stream().map(TaskAnswer::of).toList(),
          found.today(),
          OpenMarkAnswer.of(found.mark()));
    }
  }

  /**
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param about whom to phone
   * @param day on which the call comes back, as it was typed
   * @param version of the calls that the page showed
   */
  @Schema(
      name = "CallToPutOff",
      requiredProperties = {"pressedBy", "about", "day", "version"})
  public record CallAgainRequest(String pressedBy, CallAbout about, String day, String version) {

    /** Never what was typed, because this can get into a log. */
    @Override
    public String toString() {
      return "CallAgainRequest " + about;
    }
  }

  /**
   * @param pressedBy as above
   * @param calls those that the page showed
   */
  @Schema(
      name = "CallsMade",
      requiredProperties = {"pressedBy", "calls"})
  public record ToldRequest(String pressedBy, List<UUID> calls) {}

  private static final String ABOUT = "about:blank";

  private final NeedsYou needs;
  private final CallsAgain calls;
  private final CurrentCaller caller;

  NeedsYouResource(NeedsYou needs, CallsAgain calls, CurrentCaller caller) {
    this.needs = needs;
    this.calls = calls;
    this.caller = caller;
  }

  @GET
  @Path("needs-you")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "What this person can do now, each thing once. Urgent ones first, then the nearest coming appointment, then the oldest",
      content = @Content(schema = @Schema(implementation = NeedsYouAnswer.class)))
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
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public NeedsYouAnswer needsYou(@PathParam("practice") UUID practice) {
    onlyOwn(practice);
    return NeedsYouAnswer.of(needs.of(caller.scope(), caller.signedIn()));
  }

  /** Whether anything of it changed. It leaves the end of the session as it is. */
  @GET
  @Path("needs-you/mark")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "What stands for all tasks of this person now",
      content = @Content(schema = @Schema(implementation = OpenMarkAnswer.class)))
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
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public OpenMarkAnswer needsYouMark(@PathParam("practice") UUID practice) {
    onlyOwn(practice);
    return OpenMarkAnswer.of(needs.of(caller.scope(), caller.signedIn()).mark());
  }

  /** For everybody of the practice. Any other call brings it back at once. */
  @POST
  @Path("requests/{request}/call-again")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHOOSE_CALL_AGAIN, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It is put off until then, now or since before")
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
          "request-changed, when other calls wait than the page showed, or none. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "day-wrong. Nothing was changed",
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
  public Response callAgain(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      CallAgainRequest question) {
    var asked = ProblemException.unlessPresent(question);
    onlyOwn(practice, asked.pressedBy());
    return answer(
        calls.putOff(
            caller.scope(),
            caller.signedIn(),
            request,
            ProblemException.unlessPresent(asked.about()),
            asked.day(),
            ProblemException.unlessPresent(asked.version())));
  }

  /** "Done, I told them". */
  @POST
  @Path("requests/{request}/told")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.END_CALL_TO_PERSON, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description = "These calls are made, now or since before. Who was first stays")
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
      description =
          "not-found, also for something of another practice or a call about another Request, and for the Super Admin",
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
  public Response told(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      ToldRequest question) {
    var asked = ProblemException.unlessPresent(question);
    onlyOwn(practice, asked.pressedBy());
    var made = ProblemException.unlessPresent(asked.calls());
    if (made.isEmpty() || made.size() > MOST_CALLS || made.stream().anyMatch(Objects::isNull)) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    return answer(calls.told(caller.scope(), caller.signedIn(), request, made));
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private void onlyOwn(UUID practice, String pressedBy) {
    onlyOwn(practice);
    if (!caller.session().email().equals(ProblemException.unlessPresent(pressedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private static Response answer(CallAgainResult result) {
    return switch (result) {
      case CallAgainResult.Done() -> Response.noContent().build();
      case CallAgainResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case CallAgainResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case CallAgainResult.DayWrong(var why, var first, var last) -> {
        var problem = ProblemCode.DAY_WRONG;
        yield problem(
            problem,
            new PauseDayProblem(ABOUT, problem.status(), problem.code(), why, first, last));
      }
      case CallAgainResult.Limit(var nextAt) -> {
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
