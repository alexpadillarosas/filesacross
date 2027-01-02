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
import com.filesacross.transfers.requests.FormEmailProblem;
import com.filesacross.transfers.requests.FormEmailResult;
import com.filesacross.transfers.requests.FormEmails;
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
import java.time.LocalDate;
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
   * @param typedBy as above
   * @param address where the form goes, as typed. It isn't kept with the Patient
   * @param seen the last email that the page showed, by its form. Left out when it showed none
   */
  @Schema(requiredProperties = {"typedBy", "address"})
  public record EmailFormRequest(String typedBy, String address, UUID seen) {}

  /**
   * The last email with a link to this form. Where it went, only the opened Request says.
   *
   * @param form names the link, and is no secret
   * @param by who sent it. Left out when that person has no name
   * @param until the last whole day on which the link works, or today when none is left
   * @param endsSoon whether it still works, but not for long
   * @param problem what went wrong with the email. Left out when nothing is known, and when it
   *     doesn't matter any more
   */
  @Schema(
      name = "EmailedForm",
      requiredProperties = {"form", "at", "until", "endsSoon", "state"})
  public record EmailedFormAnswer(
      UUID form,
      Instant at,
      String by,
      LocalDate until,
      boolean endsSoon,
      FormProgress.FormLinkState state,
      FormEmailProblem problem) {

    private static EmailedFormAnswer of(FormProgress.Emailed one) {
      return one == null
          ? null
          : new EmailedFormAnswer(
              one.form(),
              one.at(),
              one.by(),
              one.until(),
              one.endsSoon(),
              one.state(),
              one.problem());
    }
  }

  /**
   * @param form that this is about, as the answer with the code named it. Left out when there was
   *     none
   * @param device that its code was shown for. As above
   * @param secondsLeft until the code stops working. Left out when none works
   * @param correction what the Patient said is wrong, until somebody corrects it or shows another
   *     code. Left out when nothing is
   * @param canEmail whether a form can be emailed here at all
   * @param emailed left out when it never was
   */
  @Schema(
      name = "FormProgress",
      requiredProperties = {"stage", "canEmail"})
  public record FormProgressAnswer(
      UUID form,
      SigningDevice device,
      FormProgress.Stage stage,
      Long secondsLeft,
      FormProblem correction,
      boolean canEmail,
      EmailedFormAnswer emailed) {}

  private final SigningForms forms;
  private final FormEmails emails;
  private final FormByEmail byEmail;
  private final CurrentCaller caller;
  private final Clock clock;
  private final String visitorOrigin;

  SigningFormResource(
      SigningForms forms,
      FormEmails emails,
      FormByEmail byEmail,
      CurrentCaller caller,
      Clock clock,
      @ConfigProperty(name = "filesacross.visitor-origin") String visitorOrigin) {
    this.forms = forms;
    this.emails = emails;
    this.byEmail = byEmail;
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
      description = "bad-request, also for a device of their own, which no code is for",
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
    onlyTypedBy(ProblemException.unlessPresent(request).typedBy());
    var device = ProblemException.unlessPresent(request.device());
    if (device == SigningDevice.EMAIL || device == SigningDevice.PUBLIC_PAGE) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    return switch (forms.showCode(caller.scope(), caller.signedIn(), pack, device)) {
      case CodeResult.Shown(var code) ->
          // After the "#", so that no browser sends it anywhere by itself.
          Response.ok(
                  new FormCodeAnswer(
                      code.grant(),
                      visitorOrigin + "/#form=" + code.token(),
                      secondsUntil(code.until())))
              .build();
      case CodeResult.Limit(var nextAt) -> limit(ProblemCode.CODE_LIMIT, nextAt);
      case CodeResult refused -> throw new ProblemException(problemOf(refused));
    };
  }

  private static ProblemCode problemOf(CodeResult refused) {
    return switch (refused) {
      case CodeResult.NotFound() -> ProblemCode.NOT_FOUND;
      case CodeResult.Signed() -> ProblemCode.PACK_SIGNED;
      case CodeResult.Ended() -> ProblemCode.PACK_ENDED;
      case CodeResult.Rejected _ -> ProblemCode.ENTRY_REJECTED;
      case CodeResult.SameTwice _ -> ProblemCode.ENTRY_TWICE;
      case CodeResult.Shown _, CodeResult.Limit _ ->
          throw new IllegalStateException("This is no refusal");
    };
  }

  private static Response limit(ProblemCode problem, Instant nextAt) {
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(new RequestLimitProblem("about:blank", problem.status(), problem.code(), nextAt))
        .build();
  }

  /**
   * Emails a link to the form, in the name of the practice. The link that was emailed before stops
   * at once. A code on a screen goes on.
   */
  @POST
  @Path("email")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.EMAIL_FORM, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "The email is about to leave")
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
      description =
          "not-found, also for something of another practice, and while no form can be emailed at all",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "form-email-changed, when it was emailed since the page was loaded. Or form-email-refused, when an email of the practice was marked as spam there. Otherwise as for a code: pack-signed, pack-ended, entry-rejected or entry-twice. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "email-wrong. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "form-email-limit, when the same form, the same address or the practice had too many emails. Nothing was changed",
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
  public Response emailForm(
      @PathParam("practice") UUID practice,
      @PathParam("pack") UUID pack,
      EmailFormRequest request) {
    onlyOwn(practice);
    if (!byEmail.isOn()) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    onlyTypedBy(ProblemException.unlessPresent(request).typedBy());
    var address = ProblemException.unlessPresent(request.address());
    return switch (emails.send(caller.scope(), caller.signedIn(), pack, address, request.seen())) {
      case FormEmailResult.Sent() -> Response.noContent().build();
      case FormEmailResult.NotPossible(var why) -> throw new ProblemException(problemOf(why));
      case FormEmailResult.EmailedMeanwhile() ->
          throw new ProblemException(ProblemCode.FORM_EMAIL_CHANGED);
      case FormEmailResult.WrongAddress() -> throw new ProblemException(ProblemCode.EMAIL_WRONG);
      case FormEmailResult.Refused() -> throw new ProblemException(ProblemCode.FORM_EMAIL_REFUSED);
      case FormEmailResult.Limit(var nextAt) -> limit(ProblemCode.FORM_EMAIL_LIMIT, nextAt);
    };
  }

  /**
   * It says nothing about the Patient, not even where the form was emailed to, so nobody is
   * recorded as having opened the Request.
   */
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "How far the form got on the tablet, on the phone and by email",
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
        progress.correction(),
        byEmail.isOn(),
        EmailedFormAnswer.of(progress.emailed()));
  }

  private long secondsUntil(Instant moment) {
    return Math.max(0, Duration.between(clock.instant(), moment).toSeconds());
  }

  /** An old page can belong to somebody else. */
  private void onlyTypedBy(String email) {
    if (!caller.session().email().equals(ProblemException.unlessPresent(email))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
