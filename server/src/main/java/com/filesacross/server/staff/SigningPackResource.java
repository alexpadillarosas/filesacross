package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.DirectoryResource.AskedOldPracticeAnswer;
import com.filesacross.server.staff.DirectoryResource.OldPracticeAnswer;
import com.filesacross.server.staff.PaperFormResource.PaperFormAnswer;
import com.filesacross.server.staff.PatientCheckResource.PatientCheckAnswer;
import com.filesacross.server.staff.RequestResource.OpenRequest;
import com.filesacross.server.staff.SignedFormResource.SignedFormAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.ExistingRequest;
import com.filesacross.transfers.requests.MissingForSending;
import com.filesacross.transfers.requests.PackResult;
import com.filesacross.transfers.requests.PatientDetails;
import com.filesacross.transfers.requests.Requests;
import com.filesacross.transfers.requests.SigningPack;
import com.filesacross.transfers.requests.SigningPacks;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.WrongRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * What the people of a practice prepare for a signature. Everything about a Patient travels in a
 * body, never in an address, because addresses end up in logs.
 */
@Path("/api/staff/practices/{practice}/signing-packs")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SigningPackResource {

  private static final String ABOUT = "about:blank";

  /** Far more than any form may name, so that only a mistake or an attack reaches it. */
  private static final int LONGEST_LIST = 100;

  /**
   * One for each Old Practice.
   *
   * @param reference for people, such as 7KQ-4TX
   * @param status left out when this version doesn't know it
   * @param closedReason only of a closed one
   * @param closing only of one that is signed and not sent
   * @param paperForm left out unless this one was signed on paper
   */
  @Schema(
      name = "PreparedRequest",
      requiredProperties = {"id", "reference", "oldPractice"})
  public record RequestAnswer(
      UUID id,
      String reference,
      Status status,
      ClosedReason closedReason,
      AskedOldPracticeAnswer oldPractice,
      ClosingAnswer closing,
      PaperFormAnswer paperForm) {}

  /**
   * What to know before closing one because a corrected form takes its place.
   *
   * @param since when it got its status. It goes back with the button
   * @param reopening whether it can be opened again afterwards
   */
  @Schema(
      name = "RequestToClose",
      requiredProperties = {"since", "reopening"})
  public record ClosingAnswer(Instant since, RequestResource.ReopeningAnswer reopening) {

    static ClosingAnswer of(SigningPack.Closing one) {
      return one == null
          ? null
          : new ClosingAnswer(one.since(), RequestResource.ReopeningAnswer.of(one.reopening()));
    }
  }

  /**
   * Only for the practice itself.
   *
   * @param version to send with a change, so that nobody overwrites what somebody else saved
   * @param appointment on no form, in no email, and never for an Old Practice
   * @param patientCheck the last check of the Patient, also when it ended. Left out without one
   * @param canCheckPatient whether it can be recorded, changed or withdrawn now
   * @param notBelieved whether one of its Requests was closed because somebody of the practice
   *     doesn't believe that this person is the Patient
   * @param missing what must be done before anything of it can be sent, apart from the signature
   * @param signedForm left out when nobody signed it here
   */
  @Schema(
      name = "SigningPack",
      requiredProperties = {
        "id",
        "version",
        "state",
        "name",
        "dateOfBirth",
        "someoneElseSigns",
        "canCheckPatient",
        "notBelieved",
        "missing",
        "requests"
      })
  public record SigningPackAnswer(
      UUID id,
      int version,
      SigningPack.State state,
      String name,
      LocalDate dateOfBirth,
      String previousName,
      String email,
      String phone,
      boolean someoneElseSigns,
      LocalDate appointment,
      PatientCheckAnswer patientCheck,
      boolean canCheckPatient,
      boolean notBelieved,
      Set<MissingForSending> missing,
      SignedFormAnswer signedForm,
      List<RequestAnswer> requests) {

    static SigningPackAnswer of(SigningPack pack) {
      var patient = pack.patient();
      return new SigningPackAnswer(
          pack.id(),
          pack.version(),
          pack.state(),
          patient.name(),
          patient.dateOfBirth(),
          patient.previousName(),
          patient.email(),
          patient.phone(),
          patient.someoneElseSigns(),
          pack.appointment(),
          PatientCheckAnswer.of(pack.patientCheck()),
          pack.canCheckPatient(),
          pack.isNotBelieved(),
          pack.missing(),
          SignedFormAnswer.of(pack),
          pack.requests().stream()
              .map(request ->
                  new RequestAnswer(
                      request.id(),
                      request.reference(),
                      request.status(),
                      request.reason(),
                      AskedOldPracticeAnswer.of(request.oldPractice()),
                      ClosingAnswer.of(request.closing()),
                      PaperFormAnswer.of(pack, request)))
              .toList());
    }
  }

  /**
   * As typed. A date is day, month and year, or 2026-11-30.
   *
   * @param email can be left out when there is a phone number
   * @param phone can be left out when there is an email address
   */
  @Schema(requiredProperties = {"name", "dateOfBirth", "someoneElseSigns"})
  public record RequestDetails(
      String name,
      String dateOfBirth,
      String previousName,
      String email,
      String phone,
      Boolean someoneElseSigns,
      String appointment) {

    PatientDetails.Typed typed() {
      return new PatientDetails.Typed(
          name,
          dateOfBirth,
          previousName,
          email,
          phone,
          ProblemException.unlessPresent(someoneElseSigns),
          appointment);
    }
  }

  /**
   * @param form made once for each form that is opened, so that sending it again prepares nothing
   *     twice
   * @param typedBy the email of whoever typed it, as the session said it. An old page can belong to
   *     somebody else
   * @param oldPractices their entries in the Directory
   * @param shown the open Requests for the same Patient that the person has seen, and still goes on
   */
  @Schema(requiredProperties = {"form", "typedBy", "details", "oldPractices", "shown"})
  public record NewSigningPackRequest(
      UUID form,
      String typedBy,
      RequestDetails details,
      List<UUID> oldPractices,
      List<UUID> shown) {}

  /**
   * @param version as the page showed it
   * @param page as in {@link OpenRequest}, because the answer shows the Patient
   * @param oldPractices all that it is for now
   */
  @Schema(requiredProperties = {"version", "typedBy", "page", "details", "oldPractices", "shown"})
  public record ChangedSigningPackRequest(
      Integer version,
      String typedBy,
      String page,
      RequestDetails details,
      List<UUID> oldPractices,
      List<UUID> shown) {}

  /**
   * @param version as the page showed it
   * @param page as in {@link OpenRequest}, because the answer shows the Patient
   * @param appointment left out for none
   */
  @Schema(requiredProperties = {"version", "typedBy", "page"})
  public record AppointmentRequest(
      Integer version, String typedBy, String page, String appointment) {}

  /** One that was there before. It says nothing about the Patient. */
  @Schema(
      name = "ExistingRequest",
      requiredProperties = {"id", "pack", "reference", "oldPractice", "preparedAt"})
  public record ExistingRequestAnswer(
      UUID id,
      UUID pack,
      String reference,
      AskedOldPracticeAnswer oldPractice,
      Instant preparedAt) {

    static ExistingRequestAnswer of(ExistingRequest request) {
      return new ExistingRequestAnswer(
          request.id(),
          request.pack(),
          request.reference(),
          AskedOldPracticeAnswer.of(request.oldPractice()),
          request.preparedAt());
    }
  }

  /**
   * A {@link Problem} that names everything to correct.
   *
   * @param most how many Old Practices one form may name
   */
  @Schema(requiredProperties = {"type", "status", "code", "wrong", "most"})
  public record WrongRequestProblem(
      String type, int status, String code, List<WrongRequest> wrong, int most) {}

  /**
   * A {@link Problem} with the Requests that are the reason.
   *
   * @param requests empty when it is about the one that was to be changed, or about a chosen Old
   *     Practice
   * @param chosen the Old Practice that can't be chosen any more. Left out when it is about
   *     something else
   * @param staying the one to use instead, when both are the same. Left out without one
   */
  @Schema(requiredProperties = {"type", "status", "code", "requests"})
  public record RequestConflictProblem(
      String type,
      int status,
      String code,
      List<ExistingRequestAnswer> requests,
      OldPracticeAnswer chosen,
      OldPracticeAnswer staying) {}

  /** A {@link Problem} that says when the practice can start more Requests. */
  @Schema(requiredProperties = {"type", "status", "code", "nextAt"})
  public record RequestLimitProblem(String type, int status, String code, Instant nextAt) {}

  private final SigningPacks packs;
  private final Requests requests;
  private final CurrentCaller caller;

  SigningPackResource(SigningPacks packs, Requests requests, CurrentCaller caller) {
    this.packs = packs;
    this.requests = requests;
    this.caller = caller;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.PREPARE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "The Requests wait for the signature. Also when the same form was sent before",
      content = @Content(schema = @Schema(implementation = SigningPackAnswer.class)))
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
      description = "not-allowed, product-off or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for something of another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "request-exists, when an open Request for the same Patient and Old Practice isn't named as shown, or form-used, with what this form prepared before with other details. Or entry-merged with the entry to use instead, or entry-rejected, when FilesAcross decided about a chosen Old Practice. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestConflictProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "request-wrong, with everything that must be corrected. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongRequestProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "request-limit, and nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response prepareRequests(
      @PathParam("practice") UUID practice, NewSigningPackRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    onlyBy(typed.typedBy());
    return answer(
        packs.prepare(
            caller.scope(),
            caller.signedIn(),
            ProblemException.unlessPresent(typed.form()),
            ProblemException.unlessPresent(typed.details()).typed(),
            ids(typed.oldPractices()),
            Set.copyOf(ids(typed.shown()))));
  }

  /** Records who opened it, for each of its Requests, so it is no GET. */
  @POST
  @Path("{pack}/open")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "What it says now. The opening is recorded, once for each page",
      content = @Content(schema = @Schema(implementation = SigningPackAnswer.class)))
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
      description = "not-found, also for something of another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "opening-limit, when the person opened too many Requests. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response openSigningPack(
      @PathParam("practice") UUID practice, @PathParam("pack") UUID pack, OpenRequest question) {
    onlyOwn(practice);
    var asked = ProblemException.unlessPresent(question);
    onlyBy(asked.openedBy());
    return RequestResource.answer(
        requests.openPack(caller.scope(), caller.signedIn(), pack, asked.pageId()),
        SigningPackAnswer::of);
  }

  @POST
  @Path("{pack}")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It is saved. Also when it said the same before",
      content = @Content(schema = @Schema(implementation = SigningPackAnswer.class)))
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
      description = "not-allowed, product-off or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for something of another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "pack-changed, when somebody saved something since the page was loaded, pack-signed, pack-ended, or request-exists, entry-merged or entry-rejected as for a new one. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestConflictProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "request-wrong, with everything that must be corrected. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongRequestProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "request-limit, and nothing was saved. Or opening-limit as when it is opened",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response changeSigningPack(
      @PathParam("practice") UUID practice,
      @PathParam("pack") UUID pack,
      ChangedSigningPackRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    onlyBy(typed.typedBy());
    return answer(
        packs.change(
            caller.scope(),
            caller.signedIn(),
            pack,
            ProblemException.unlessPresent(typed.version()),
            ProblemException.unlessPresent(typed.details()).typed(),
            ids(typed.oldPractices()),
            Set.copyOf(ids(typed.shown())),
            OpenRequest.idOf(typed.page())));
  }

  /** Also after the signature, because no form says it. */
  @POST
  @Path("{pack}/appointment")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It is saved. Also when it was the same before",
      content = @Content(schema = @Schema(implementation = SigningPackAnswer.class)))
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
      description = "not-found, also for something of another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "pack-changed, when somebody saved something since the page was loaded, or pack-ended. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestConflictProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "request-wrong, with everything that must be corrected. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongRequestProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "opening-limit, as when it is opened",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response changeAppointment(
      @PathParam("practice") UUID practice,
      @PathParam("pack") UUID pack,
      AppointmentRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    onlyBy(typed.typedBy());
    return answer(
        packs.changeAppointment(
            caller.scope(),
            caller.signedIn(),
            pack,
            ProblemException.unlessPresent(typed.version()),
            typed.appointment(),
            OpenRequest.idOf(typed.page())));
  }

  private static Response answer(PackResult result) {
    return switch (result) {
      case PackResult.Done(var pack) -> Response.ok(SigningPackAnswer.of(pack)).build();
      case PackResult.Wrong(var fields, var most) -> {
        var problem = ProblemCode.REQUEST_WRONG;
        yield problem(
            problem,
            new WrongRequestProblem(
                ABOUT, problem.status(), problem.code(), List.copyOf(fields), most));
      }
      case PackResult.Exists(var requests) -> conflict(ProblemCode.REQUEST_EXISTS, requests);
      case PackResult.FormUsed(var requests) -> conflict(ProblemCode.FORM_USED, requests);
      case PackResult.Merged(var chosen, var staying) ->
          decided(ProblemCode.ENTRY_MERGED, chosen, OldPracticeAnswer.of(staying));
      case PackResult.Rejected(var chosen) -> decided(ProblemCode.ENTRY_REJECTED, chosen, null);
      case PackResult.ChangedMeanwhile() -> conflict(ProblemCode.PACK_CHANGED, List.of());
      case PackResult.Signed() -> conflict(ProblemCode.PACK_SIGNED, List.of());
      case PackResult.Ended() -> conflict(ProblemCode.PACK_ENDED, List.of());
      case PackResult.Limit(var nextAt) -> {
        var problem = ProblemCode.REQUEST_LIMIT;
        yield problem(
            problem, new RequestLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
      }
      case PackResult.OpeningLimit(var nextAt) -> openingLimit(nextAt);
      case PackResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      // Nobody can remove an entry, so no page ever sends this.
      case PackResult.NoSuchOldPractice() -> throw new ProblemException(ProblemCode.BAD_REQUEST);
    };
  }

  static Response openingLimit(Instant nextAt) {
    return limit(ProblemCode.OPENING_LIMIT, nextAt);
  }

  /** Something about a Request that is possible again only then. */
  static Response limit(ProblemCode problem, Instant nextAt) {
    return problem(
        problem, new RequestLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
  }

  private static Response conflict(ProblemCode problem, List<ExistingRequest> requests) {
    return problem(
        problem,
        new RequestConflictProblem(
            ABOUT,
            problem.status(),
            problem.code(),
            requests.stream().map(ExistingRequestAnswer::of).toList(),
            null,
            null));
  }

  private static Response decided(
      ProblemCode problem, DirectoryEntry chosen, OldPracticeAnswer staying) {
    return problem(
        problem,
        new RequestConflictProblem(
            ABOUT,
            problem.status(),
            problem.code(),
            List.of(),
            OldPracticeAnswer.of(chosen),
            staying));
  }

  private static Response problem(ProblemCode problem, Object body) {
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(body).build();
  }

  private static List<UUID> ids(List<UUID> sent) {
    var ids = ProblemException.unlessPresent(sent);
    ids.forEach(ProblemException::unlessPresent);
    if (ids.size() > LONGEST_LIST) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    return ids;
  }

  private void onlyBy(String typedBy) {
    if (!caller.session().email().equals(ProblemException.unlessPresent(typedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
