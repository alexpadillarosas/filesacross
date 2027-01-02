package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.SignerCheckResource.SignerCheckAnswer;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.Authority;
import com.filesacross.transfers.requests.SignedFormResult;
import com.filesacross.transfers.requests.SignedForms;
import com.filesacross.transfers.requests.SigningMethod;
import com.filesacross.transfers.requests.SigningPack;
import com.filesacross.transfers.requests.WhoSigns;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** What a Patient signed, for the people of the practice. */
@Path("/api/staff/practices/{practice}/signing-packs/{pack}/signed-form")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SignedFormResource {

  /**
   * Who signed for the Patient.
   *
   * @param email left out when there is only a phone number
   * @param phone left out when there is only an email address
   * @param words only when the authority is another one
   * @param isNamedLikePatient whether it is the Patient's name too, compared as a typed signature
   */
  @Schema(
      name = "Signer",
      requiredProperties = {"name", "authority", "isNamedLikePatient"})
  public record SignerAnswer(
      String name,
      String email,
      String phone,
      Authority authority,
      String words,
      boolean isNamedLikePatient) {

    /** Null when the Patient signed, or nothing says who did. */
    static SignerAnswer of(WhoSigns who, boolean isNamedLikePatient) {
      return who instanceof WhoSigns.SomeoneElse one
          ? new SignerAnswer(
              one.name(),
              one.email(),
              one.phone(),
              one.authority(),
              one.words(),
              isNamedLikePatient)
          : null;
    }
  }

  /**
   * That there is one, how and where it was signed, and by whom.
   *
   * @param helper the name of whoever helped the Patient. Left out when nobody did
   * @param signer left out when the Patient signed, and when nothing says who else did
   * @param check of that person. Left out until somebody recorded it
   * @param canCheck whether it can be recorded or corrected now
   * @param emailedTo where the link went with which it was signed. Left out when it was no link
   */
  @Schema(
      name = "SignedForm",
      requiredProperties = {"at", "method", "device", "canCheck"})
  public record SignedFormAnswer(
      Instant at,
      SigningMethod method,
      SigningDevice device,
      String helper,
      SignerAnswer signer,
      SignerCheckAnswer check,
      boolean canCheck,
      EmailedToAnswer emailedTo) {

    static SignedFormAnswer of(SigningPack pack) {
      var form = pack.signedForm();
      return form == null
          ? null
          : new SignedFormAnswer(
              form.at(),
              form.method(),
              form.device(),
              form.who() instanceof WhoSigns.Patient(var helper) ? helper : null,
              SignerAnswer.of(form.who(), form.isNamedLikePatient()),
              SignerCheckAnswer.of(form.check()),
              pack.canCheckSigner(),
              EmailedToAnswer.of(form.emailedTo()));
    }
  }

  /**
   * @param by who sent it. Left out when that person has no name
   */
  @Schema(
      name = "EmailedTo",
      requiredProperties = {"address", "at"})
  public record EmailedToAnswer(String address, Instant at, String by) {

    private static EmailedToAnswer of(SigningPack.EmailedTo one) {
      return one == null ? null : new EmailedToAnswer(one.address(), one.at(), one.by());
    }
  }

  /**
   * @param openedBy the email of whoever pressed, as the session said it. An old page can belong to
   *     somebody else
   */
  @Schema(requiredProperties = "openedBy")
  public record OpenSignedFormRequest(String openedBy) {}

  private final SignedForms forms;
  private final CurrentCaller caller;

  SignedFormResource(SignedForms forms, CurrentCaller caller) {
    this.forms = forms;
    this.caller = caller;
  }

  /**
   * Records who opened it, so it is no GET. The file is a web page, but only ever to be saved: no
   * browser may show it at our own address.
   */
  @POST
  @Path("open")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_OCTET_STREAM)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "Exactly what was signed. Each time counts as an opening of each Request of the same signature",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_OCTET_STREAM,
              schema = @Schema(type = SchemaType.STRING, format = "binary")))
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
          "not-found, also for something of another practice, and when nobody signed it here",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "signed-form-changed, when what is stored isn't what was signed. The Super Admin knows",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "opening-limit, when the person opened too many. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response openSignedForm(
      @PathParam("practice") UUID practice,
      @PathParam("pack") UUID pack,
      OpenSignedFormRequest request) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var openedBy = ProblemException.unlessPresent(request).openedBy();
    if (!caller.session().email().equals(ProblemException.unlessPresent(openedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return switch (forms.open(caller.scope(), caller.signedIn(), pack)) {
      case SignedFormResult.Opened(var content) ->
          Response.ok(content, MediaType.APPLICATION_OCTET_STREAM)
              .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"signed-form.html\"")
              .build();
      case SignedFormResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case SignedFormResult.Changed() ->
          throw new ProblemException(ProblemCode.SIGNED_FORM_CHANGED);
      case SignedFormResult.Limit(var nextAt) -> SigningPackResource.openingLimit(nextAt);
    };
  }
}
