package com.filesacross.server.staff;

import com.filesacross.core.email.EmailState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.gate.Product;
import com.filesacross.core.identity.CheckState;
import com.filesacross.core.practices.NewPracticeResult;
import com.filesacross.core.practices.Practices;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** The list of practices, and new ones. Only for the Super Admin. */
@Path("/api/staff/practices")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PracticesResource {

  /**
   * @param by the name of the Super Admin
   */
  @Schema(requiredProperties = {"kind", "by", "at"})
  public record RecordedCheck(PracticeCheck kind, String by, Instant at) {}

  /**
   * @param abn its 11 digits
   * @param checks those that count for the details as they are now
   * @param changedSinceCheck it was checked, and can't send until it is checked again
   * @param emailState of the email that told the Super Admin so. Missing when nothing is left of it
   * @param switchedOn the products that this practice can use
   * @param suspendedSince missing while it isn't suspended
   * @param newRequestsStoppedSince missing while it may start new ones
   */
  @Schema(
      name = "Practice",
      requiredProperties = {
        "id",
        "name",
        "abn",
        "check",
        "checks",
        "changedSinceCheck",
        "switchedOn",
        "createdAt"
      })
  public record PracticeAnswer(
      UUID id,
      String name,
      String abn,
      CheckState check,
      List<RecordedCheck> checks,
      boolean changedSinceCheck,
      EmailState emailState,
      List<Product> switchedOn,
      Instant createdAt,
      Instant suspendedSince,
      Instant newRequestsStoppedSince) {
    private static PracticeAnswer of(Practices.Practice practice) {
      return new PracticeAnswer(
          practice.id(),
          practice.name(),
          practice.abn().digits(),
          practice.check(),
          practice.checks().stream()
              .map(check -> new RecordedCheck(check.kind(), check.by(), check.at()))
              .toList(),
          practice.changedSinceCheck(),
          practice.emailState(),
          practice.switchedOn(),
          practice.createdAt(),
          practice.suspendedSince(),
          practice.newRequestsStoppedSince());
    }
  }

  @Schema(name = "PracticeList", requiredProperties = "practices")
  public record PracticeList(List<PracticeAnswer> practices) {}

  /**
   * @param form made once for each form that is opened, so that sending it again creates nothing
   *     more
   * @param sharesAbnWith the practices with this ABN that the person was told about. Another one
   *     gives a new warning
   */
  @Schema(requiredProperties = {"form", "name", "abn", "sharesAbnWith"})
  public record NewPracticeRequest(UUID form, String name, String abn, List<UUID> sharesAbnWith) {}

  @Schema(requiredProperties = {"id", "name"})
  public record NamedPractice(UUID id, String name) {}

  /** A {@link Problem} that names the practices it is about. */
  @Schema(requiredProperties = {"type", "status", "code", "practices"})
  public record PracticeProblem(
      String type, int status, String code, List<NamedPractice> practices) {}

  private final Practices practices;
  private final CurrentCaller caller;

  PracticesResource(Practices practices, CurrentCaller caller) {
    this.practices = practices;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.LIST_PRACTICES, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Every practice, by name",
      content = @Content(schema = @Schema(implementation = PracticeList.class)))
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
  public PracticeList listPractices() {
    return new PracticeList(practices.list().stream().map(PracticeAnswer::of).toList());
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CREATE_PRACTICE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "201",
      description = "The practice of this form, also when the form was sent before",
      content = @Content(schema = @Schema(implementation = PracticeAnswer.class)))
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
      responseCode = "409",
      description =
          "abn-in-use, until sharesAbnWith names all of these, or form-used, when this form created"
              + " a practice with other details. Nothing was created now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PracticeProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "name-missing, name-too-long, abn-not-11-digits or abn-wrong",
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
  public Response createPractice(NewPracticeRequest request) {
    var typed = ProblemException.unlessPresent(request);
    var form = ProblemException.unlessPresent(typed.form());
    var shown = new HashSet<>(ProblemException.unlessPresent(typed.sharesAbnWith()));
    var result =
        practices.create(
            caller.signedIn(), new Practices.NewPractice(form, typed.name(), typed.abn(), shown));
    return switch (result) {
      case NewPracticeResult.Created(var practice) ->
          Response.status(Response.Status.CREATED).entity(PracticeAnswer.of(practice)).build();
      case NewPracticeResult.AbnInUse(var found) -> refusal(ProblemCode.ABN_IN_USE, found);
      case NewPracticeResult.FormUsed(var found) -> refusal(ProblemCode.FORM_USED, List.of(found));
      case NewPracticeResult.NameMissing() -> throw new ProblemException(ProblemCode.NAME_MISSING);
      case NewPracticeResult.NameTooLong() -> throw new ProblemException(ProblemCode.NAME_TOO_LONG);
      case NewPracticeResult.AbnWrong(var fault) ->
          throw new ProblemException(
              switch (fault) {
                case NOT_11_DIGITS -> ProblemCode.ABN_NOT_11_DIGITS;
                case WRONG_CHECK_DIGITS -> ProblemCode.ABN_WRONG;
              });
    };
  }

  private static Response refusal(ProblemCode problem, List<Practices.Practice> found) {
    var named = found.stream().map(one -> new NamedPractice(one.id(), one.name())).toList();
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(new PracticeProblem("about:blank", problem.status(), problem.code(), named))
        .build();
  }
}
