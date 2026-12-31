package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.CodeResult;
import com.filesacross.transfers.requests.FormProblem;
import com.filesacross.transfers.requests.FormProgress;
import com.filesacross.transfers.requests.SigningForms;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** The form on a tablet or a phone, as the people of the practice see it. */
@Path("/api/staff/practices/{practice}/signing-packs/{pack}/form")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SigningFormResource {

  /**
   * @param typedBy the email of whoever pressed, as the session said it. An old page can belong to
   *     somebody else
   * @param device that the form is signed on
   */
  @Schema(requiredProperties = {"typedBy", "device"})
  public record FormCodeRequest(String typedBy, SigningDevice device) {}

  /**
   * @param form names what the code opens, and is no secret
   * @param address what the QR code says. It opens the form once, for whoever scans it first
   * @param secondsLeft until the code stops working
   */
  @Schema(
      name = "FormCode",
      requiredProperties = {"form", "address", "secondsLeft"})
  public record FormCodeAnswer(UUID form, String address, long secondsLeft) {}

  /**
   * @param form that this is about, as the answer with the code named it. Left out when there was
   *     none
   * @param device that its code was shown for. As above
   * @param secondsLeft until the code stops working. Left out when none works
   * @param correction what the Patient said is wrong, until somebody corrects it or shows another
   *     code. Left out when nothing is
   */
  @Schema(name = "FormProgress", requiredProperties = "stage")
  public record FormProgressAnswer(
      UUID form,
      SigningDevice device,
      FormProgress.Stage stage,
      Long secondsLeft,
      FormProblem correction) {}

  private final SigningForms forms;
  private final CurrentCaller caller;
  private final Clock clock;
  private final String visitorOrigin;

  SigningFormResource(
      SigningForms forms,
      CurrentCaller caller,
      Clock clock,
      @ConfigProperty(name = "filesacross.visitor-origin") String visitorOrigin) {
    this.forms = forms;
    this.caller = caller;
    this.clock = clock;
    this.visitorOrigin = visitorOrigin;
  }

  /** The last code, and the form that it opened, stop at once, also on the other device. */
  @POST
  @Path("code")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SHOW_SIGNING_CODE, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "A new code for this device. It is shown only here",
      content = @Content(schema = @Schema(implementation = FormCodeAnswer.class)))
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
          "not-allowed, practice-suspended, or practice-not-checked when nobody ever checked the practice",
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
          "pack-signed or pack-ended. Or entry-rejected or entry-twice, when Staff must correct an Old Practice first. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "code-limit, when the same form had too many codes. Nothing was changed",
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
  public Response showFormCode(
      @PathParam("practice") UUID practice, @PathParam("pack") UUID pack, FormCodeRequest request) {
    onlyOwn(practice);
    var typedBy = ProblemException.unlessPresent(request).typedBy();
    if (!caller.session().email().equals(ProblemException.unlessPresent(typedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var device = ProblemException.unlessPresent(request.device());
    return switch (forms.showCode(caller.scope(), caller.signedIn(), pack, device)) {
      case CodeResult.Shown(var code) ->
          // After the "#", so that no browser sends it anywhere by itself.
          Response.ok(
                  new FormCodeAnswer(
                      code.grant(),
                      visitorOrigin + "/#form=" + code.token(),
                      secondsUntil(code.until())))
              .build();
      case CodeResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case CodeResult.Signed() -> throw new ProblemException(ProblemCode.PACK_SIGNED);
      case CodeResult.Ended() -> throw new ProblemException(ProblemCode.PACK_ENDED);
      case CodeResult.Rejected _ -> throw new ProblemException(ProblemCode.ENTRY_REJECTED);
      case CodeResult.SameTwice _ -> throw new ProblemException(ProblemCode.ENTRY_TWICE);
      case CodeResult.Limit(var nextAt) -> {
        var problem = ProblemCode.CODE_LIMIT;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new RequestLimitProblem("about:blank", problem.status(), problem.code(), nextAt))
            .build();
      }
    };
  }

  /** It says nothing about the Patient, so nobody is recorded as having opened the Request. */
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "How far the form got on the tablet or the phone",
      content = @Content(schema = @Schema(implementation = FormProgressAnswer.class)))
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
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public FormProgressAnswer seeFormProgress(
      @PathParam("practice") UUID practice, @PathParam("pack") UUID pack) {
    onlyOwn(practice);
    var progress =
        forms
            .progress(caller.scope(), caller.signedIn(), pack)
            .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
    var until = progress.codeUntil();
    return new FormProgressAnswer(
        progress.form(),
        progress.device(),
        progress.stage(),
        until == null ? null : secondsUntil(until),
        progress.correction());
  }

  private long secondsUntil(Instant moment) {
    return Math.max(0, Duration.between(clock.instant(), moment).toSeconds());
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
