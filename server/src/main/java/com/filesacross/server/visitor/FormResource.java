package com.filesacross.server.visitor;

import com.filesacross.core.access.Grants.TimeLeft;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentVisitor;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.requests.FormAnswer;
import com.filesacross.transfers.requests.FormProblem;
import com.filesacross.transfers.requests.SignerForm;
import com.filesacross.transfers.requests.SigningForms;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * A form that a visitor opened with the code on a Staff screen. Every call names the form, and only
 * the browser that opened it can reach it. The code and everything typed travel in a body, never in
 * an address.
 */
@Path("/api/visitor/forms")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class FormResource {

  /**
   * @param code what stands in the address after "#form="
   */
  @Schema(requiredProperties = "code")
  public record OpenFormRequest(String code) {}

  /**
   * @param form names this opening of the form in every other call
   * @param secondsLeft until the form closes, unless the visitor does something
   * @param secondsUntilWarning until the page must say so
   * @param canStay false when it closes then whatever the visitor does
   */
  @Schema(
      name = "OpenedForm",
      requiredProperties = {"form", "secondsLeft", "secondsUntilWarning", "canStay"})
  public record OpenedFormAnswer(
      UUID form, long secondsLeft, long secondsUntilWarning, boolean canStay) {}

  /**
   * @param form that the page had open, so that it never closes a newer one. Without it, whatever
   *     this browser has open is closed
   */
  public record LeaveFormRequest(UUID form) {}

  /** An Old Practice that is asked for the records. */
  @Schema(
      name = "NamedOldPractice",
      requiredProperties = {"name", "suburb", "state"})
  public record NamedOldPracticeAnswer(String name, String suburb, AustralianState state) {

    static NamedOldPracticeAnswer of(DirectoryEntry entry) {
      return new NamedOldPracticeAnswer(entry.name(), entry.suburb(), entry.state());
    }
  }

  /**
   * What the form says.
   *
   * @param version of these details, to send with an answer to them
   * @param practice the name of the New Practice, as it was checked
   * @param practicePhone as it is dialled within Australia
   */
  @Schema(
      name = "SignerForm",
      requiredProperties = {
        "version",
        "name",
        "dateOfBirth",
        "someoneElseSigns",
        "practice",
        "practicePhone",
        "oldPractices"
      })
  public record SignerFormAnswer(
      int version,
      String name,
      LocalDate dateOfBirth,
      String previousName,
      String email,
      String phone,
      boolean someoneElseSigns,
      String practice,
      String practicePhone,
      List<NamedOldPracticeAnswer> oldPractices) {

    static SignerFormAnswer of(SignerForm form) {
      if (form == null) {
        return null;
      }
      var patient = form.patient();
      return new SignerFormAnswer(
          form.version(),
          patient.name(),
          patient.dateOfBirth(),
          patient.previousName(),
          patient.email(),
          patient.phone(),
          patient.someoneElseSigns(),
          form.practice(),
          form.phone(),
          form.oldPractices().stream().map(NamedOldPracticeAnswer::of).toList());
    }
  }

  /**
   * @param canStay as above
   * @param says left out until the right date of birth was given
   */
  @Schema(
      name = "FormNow",
      requiredProperties = {"secondsLeft", "secondsUntilWarning", "canStay"})
  public record FormNowAnswer(
      long secondsLeft, long secondsUntilWarning, boolean canStay, SignerFormAnswer says) {}

  /**
   * @param dateOfBirth as typed: day, month and year, or 1961-04-23
   */
  @Schema(requiredProperties = "dateOfBirth")
  public record DateOfBirthRequest(String dateOfBirth) {}

  /**
   * @param version of the details that the visitor saw
   */
  @Schema(requiredProperties = {"version", "problem"})
  public record ReturnedFormRequest(Integer version, FormProblem problem) {}

  private final SigningForms forms;
  private final CurrentVisitor visitor;

  FormResource(SigningForms forms, CurrentVisitor visitor) {
    this.forms = forms;
    this.visitor = visitor;
  }

  /** Uses the code up. Whatever this browser had open before is closed. */
  @POST
  @Path("open")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_SIGNING_CODE, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "The form is open in this browser, and nothing else is. It asks for the date of birth, also when this browser had it open already",
      content = @Content(schema = @Schema(implementation = OpenedFormAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "link-refused, the same for every code that opens nothing, whatever the reason",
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
  public Response openForm(@Context HttpHeaders headers, OpenFormRequest request) {
    var code = ProblemException.unlessPresent(ProblemException.unlessPresent(request).code());
    var opened =
        forms
            .open(code, TokenCookie.VISITOR.tokenIn(headers.getCookies()))
            .orElseThrow(() -> new ProblemException(ProblemCode.LINK_REFUSED));
    var time = opened.time();
    return Response.ok(
            new OpenedFormAnswer(
                opened.form(), secondsLeft(time), untilWarning(time), time.canStay()))
        .header(HttpHeaders.SET_COOKIE, TokenCookie.VISITOR.holding(opened.session()))
        .build();
  }

  /** For a page that shows no form any more. A new one doesn't know of any, and names none. */
  @POST
  @Path("leave")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.LEAVE_SIGNING, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "204",
      description = "The one that was named isn't open now, or else none is")
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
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
  public void leaveForm(@Context HttpHeaders headers, LeaveFormRequest request) {
    var form = ProblemException.unlessPresent(request).form();
    forms.leave(TokenCookie.VISITOR.tokenIn(headers.getCookies()), form);
  }

  /** The page asks by itself, so it doesn't keep the form open. */
  @GET
  @Path("{form}")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.GO_ON_SIGNING, signIn = SignIn.SIGNER)
  @APIResponse(
      responseCode = "200",
      description = "What the form says now, and the time that is left",
      content = @Content(schema = @Schema(implementation = FormNowAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in, when no form is open any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "not-possible-now before the right date of birth, and then practice-suspended or practice-not-checked. The form can't go on for now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, when this browser opened another one since then, also of the same form, or for one that doesn't exist",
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
  public FormNowAnswer seeForm(@PathParam("form") UUID form) {
    onlyOpened(form);
    return answer(forms.look(visitor.visit(), visitor.token(), false));
  }

  /** The visitor did something, or needs more time. The time begins again. */
  @POST
  @Path("{form}/active")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.GO_ON_SIGNING, signIn = SignIn.SIGNER)
  @APIResponse(
      responseCode = "200",
      description = "As above, with the new time",
      content = @Content(schema = @Schema(implementation = FormNowAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in, when no form is open any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "not-possible-now before the right date of birth, and then practice-suspended or practice-not-checked. The form can't go on for now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, when this browser opened another one since then, also of the same form, or for one that doesn't exist",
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
  public FormNowAnswer keepFormOpen(@PathParam("form") UUID form) {
    onlyOpened(form);
    return answer(forms.look(visitor.visit(), visitor.token(), true));
  }

  /** Nothing about the Patient is shown before. */
  @POST
  @Path("{form}/date-of-birth")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.GO_ON_SIGNING, signIn = SignIn.SIGNER)
  @APIResponse(
      responseCode = "200",
      description = "It is the right one, and this is the form",
      content = @Content(schema = @Schema(implementation = FormNowAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in, when no form is open any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "not-possible-now before the right date of birth, and then practice-suspended or practice-not-checked. The form can't go on for now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, when this browser opened another one since then, also of the same form, or for one that doesn't exist",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "form-locked, after too many wrong ones. The form is closed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "birth-date-wrong, or not-a-date, which isn't counted",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. The try can be counted all the same",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public FormNowAnswer giveDateOfBirth(@PathParam("form") UUID form, DateOfBirthRequest request) {
    onlyOpened(form);
    var typed =
        ProblemException.unlessPresent(ProblemException.unlessPresent(request).dateOfBirth());
    return answer(forms.giveDateOfBirth(visitor.visit(), visitor.token(), typed));
  }

  /** Nothing is signed. The practice sees what is wrong. */
  @POST
  @Path("{form}/return")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.RETURN_UNSIGNED, signIn = SignIn.CONFIRMED_SIGNER)
  @APIResponse(responseCode = "204", description = "The form is closed")
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in, when no form is open any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "not-allowed before the right date of birth, practice-suspended or practice-not-checked",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, when this browser opened another one since then, also of the same form, or for one that doesn't exist",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "pack-changed, when the details aren't those that the visitor saw. Nothing was changed",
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
  public void returnForm(@PathParam("form") UUID form, ReturnedFormRequest request) {
    onlyOpened(form);
    var sent = ProblemException.unlessPresent(request);
    var answer =
        forms.giveBack(
            visitor.visit(),
            visitor.token(),
            ProblemException.unlessPresent(sent.version()),
            ProblemException.unlessPresent(sent.problem()));
    if (!(answer instanceof FormAnswer.Returned)) {
      throw new ProblemException(problemOf(answer));
    }
  }

  private void onlyOpened(UUID form) {
    if (!visitor.visit().caller().grant().equals(form)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private static FormNowAnswer answer(FormAnswer answer) {
    if (answer instanceof FormAnswer.Open(var time, var form)) {
      return new FormNowAnswer(
          secondsLeft(time), untilWarning(time), time.canStay(), SignerFormAnswer.of(form));
    }
    throw new ProblemException(problemOf(answer));
  }

  private static ProblemCode problemOf(FormAnswer answer) {
    return switch (answer) {
      case FormAnswer.Closed() -> ProblemCode.NOT_SIGNED_IN;
      case FormAnswer.NotADate() -> ProblemCode.NOT_A_DATE;
      case FormAnswer.WrongDate() -> ProblemCode.BIRTH_DATE_WRONG;
      case FormAnswer.Locked() -> ProblemCode.FORM_LOCKED;
      case FormAnswer.ChangedMeanwhile() -> ProblemCode.PACK_CHANGED;
      case FormAnswer.Open _, FormAnswer.Returned _ ->
          throw new IllegalArgumentException("This is no problem");
    };
  }

  /** Rounded up, so that no page closes a form that the server still keeps open. */
  private static long secondsLeft(TimeLeft time) {
    return time.untilEnd().plusMillis(999).toSeconds();
  }

  private static long untilWarning(TimeLeft time) {
    return time.untilWarning().toSeconds();
  }
}
