package com.filesacross.server.visitor;

import com.filesacross.core.access.Grants.TimeLeft;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentVisitor;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.Authority;
import com.filesacross.transfers.requests.DrawnSignature;
import com.filesacross.transfers.requests.EmailedAnswer;
import com.filesacross.transfers.requests.EmailedForms;
import com.filesacross.transfers.requests.FormAnswer;
import com.filesacross.transfers.requests.FormProblem;
import com.filesacross.transfers.requests.FormText;
import com.filesacross.transfers.requests.GivenSignature;
import com.filesacross.transfers.requests.ShownForm;
import com.filesacross.transfers.requests.SigningForms;
import com.filesacross.transfers.requests.SigningMethod;
import com.filesacross.transfers.requests.WhoSigns;
import com.filesacross.transfers.requests.WrongSignature;
import com.filesacross.transfers.requests.WrongSigner;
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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * A form that a visitor opened with the code on a Staff screen, or with a link that was emailed.
 * Every call names the form, and only the browser that opened it can reach it. The code, the token
 * of the link and everything typed travel in a body, never in an address.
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
   * @param device that it is signed on, because some words of the page depend on it
   * @param secondsLeft until the form closes, unless the visitor does something
   * @param secondsUntilWarning until the page must say so
   * @param canStay false when it closes then whatever the visitor does
   */
  @Schema(
      name = "OpenedForm",
      requiredProperties = {"form", "device", "secondsLeft", "secondsUntilWarning", "canStay"})
  public record OpenedFormAnswer(
      UUID form,
      SigningDevice device,
      long secondsLeft,
      long secondsUntilWarning,
      boolean canStay) {}

  /**
   * @param form that the page had open, so that it never closes a newer one. Without it, whatever
   *     this browser has open is closed
   */
  public record LeaveFormRequest(UUID form) {}

  /** One of the details, each with its name. */
  @Schema(
      name = "FormDetail",
      requiredProperties = {"label", "value"})
  public record FormDetailAnswer(String label, String value) {

    static List<FormDetailAnswer> of(List<FormText.Detail> details) {
      return details.stream()
          .map(detail -> new FormDetailAnswer(detail.label(), detail.value()))
          .toList();
    }
  }

  /**
   * Whoever isn't the Patient.
   *
   * @param text says who signs, and for whom
   */
  @Schema(
      name = "FormWho",
      requiredProperties = {"heading", "details", "text"})
  public record WhoAnswer(String heading, List<FormDetailAnswer> details, String text) {

    /** Null for nobody. */
    static WhoAnswer of(FormText.WhoPart who) {
      return who == null
          ? null
          : new WhoAnswer(who.heading(), FormDetailAnswer.of(who.details()), who.text());
    }
  }

  /**
   * What the form says, word for word. The page only shows it, because exactly this is signed.
   *
   * @param version of these details, to send with an answer to them
   * @param fingerprint of all of these words, to send with a signature
   * @param name of the Patient
   * @param born the date of birth, as people write it
   * @param who signs for the Patient, or helps. Left out when the Patient signs without help
   * @param oldPractices one paragraph for each
   * @param question before the signature, with the answer that it needs
   * @param agreement what the signature says
   * @param ownSignature what is ticked beside a typed name
   */
  @Schema(
      name = "SignerForm",
      requiredProperties = {
        "version",
        "fingerprint",
        "name",
        "born",
        "intro",
        "detailsHeading",
        "details",
        "agreeHeading",
        "oldPractices",
        "knowHeading",
        "know",
        "question",
        "yes",
        "agreement",
        "ownSignature"
      })
  public record SignerFormAnswer(
      int version,
      String fingerprint,
      String name,
      String born,
      String intro,
      String detailsHeading,
      List<FormDetailAnswer> details,
      WhoAnswer who,
      String agreeHeading,
      List<String> oldPractices,
      String knowHeading,
      List<String> know,
      String question,
      String yes,
      String agreement,
      String ownSignature) {

    static SignerFormAnswer of(ShownForm form) {
      if (form == null || form.text() == null) {
        return null;
      }
      var text = form.text();
      return new SignerFormAnswer(
          form.version(),
          text.fingerprint(),
          text.name(),
          text.born(),
          text.intro(),
          text.detailsHeading(),
          FormDetailAnswer.of(text.details()),
          WhoAnswer.of(text.who()),
          text.agreeHeading(),
          text.oldPractices().stream().map(FormText.Paragraph::text).toList(),
          text.knowHeading(),
          text.know(),
          text.question(),
          text.yes(),
          text.agreement(),
          text.ownSignature());
    }
  }

  /**
   * For whom somebody else signs. It is enough to say who that is.
   *
   * @param version of the details, to send with an answer to them
   */
  @Schema(
      name = "SignsFor",
      requiredProperties = {"version", "name", "born"})
  public record SignsForAnswer(int version, String name, String born) {

    static SignsForAnswer of(ShownForm form) {
      return form == null || !form.isForSomeoneElse()
          ? null
          : new SignsForAnswer(form.version(), form.patient(), form.born());
    }
  }

  /**
   * @param canStay as above
   * @param basis left out until the right date of birth was given, as the next two. Another one
   *     whenever something changed that wasn't typed here
   * @param says also left out until whoever signs for the Patient has said who that is
   * @param signsFor also left out when the Patient signs
   */
  @Schema(
      name = "FormNow",
      requiredProperties = {"secondsLeft", "secondsUntilWarning", "canStay"})
  public record FormNowAnswer(
      long secondsLeft,
      long secondsUntilWarning,
      boolean canStay,
      String basis,
      SignerFormAnswer says,
      SignsForAnswer signsFor) {}

  /**
   * @param token what stands in the address after "#sign="
   * @param dateOfBirth as below. Nothing happens without one
   */
  @Schema(requiredProperties = {"token", "dateOfBirth"})
  public record FormFromEmailRequest(String token, String dateOfBirth) {}

  /**
   * @param form names this opening of the form in every other call. With the same link, the next
   *     one has another name
   * @param device never another one than {@code EMAIL}
   */
  @Schema(
      name = "FormFromEmail",
      requiredProperties = {"form", "device", "now"})
  public record FormFromEmailAnswer(UUID form, SigningDevice device, FormNowAnswer now) {}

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

  /**
   * Whoever signs for the Patient, as typed.
   *
   * @param email can be left out when there is a phone number
   * @param phone can be left out when there is an email address
   * @param words only when the authority is another one
   */
  public record TypedSignerRequest(
      String name, String email, String phone, Authority authority, String words) {}

  /**
   * Only one of the two.
   *
   * @param helper the name of whoever helps the Patient, who signs all the same
   */
  public record WhoSignsRequest(String helper, TypedSignerRequest signer) {}

  /** As RFC 9457 allows, with everything that must be corrected. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record SignerProblem(String type, int status, String code, Set<WrongSigner> wrong) {}

  /**
   * A signature, and nothing else about the form.
   *
   * @param fingerprint of the words that were on the screen
   * @param helper as it was sent for those words, as the next one
   * @param confirmed whether "Is this right?" was answered with yes
   * @param strokes only of a drawn one: each is x, y, x, y and so on, in a field that is 1000 wide
   *     and 400 high
   * @param typedName only of a typed one
   * @param ticked whether the typed name is said to be the signature. As above
   */
  @Schema(requiredProperties = {"fingerprint", "confirmed", "method"})
  public record SignFormRequest(
      String fingerprint,
      String helper,
      TypedSignerRequest signer,
      Boolean confirmed,
      SigningMethod method,
      List<List<Integer>> strokes,
      String typedName,
      Boolean ticked) {

    private GivenSignature signature() {
      var isDrawn = ProblemException.unlessPresent(method) == SigningMethod.DRAWN;
      try {
        return new GivenSignature(
            who(helper, signer),
            ProblemException.unlessPresent(fingerprint),
            ProblemException.unlessPresent(confirmed),
            method,
            isDrawn ? new DrawnSignature(ProblemException.unlessPresent(strokes)) : null,
            isDrawn ? null : ProblemException.unlessPresent(typedName),
            !isDrawn && ProblemException.unlessPresent(ticked));
      } catch (IllegalArgumentException _) {
        // Our own page never sends such a drawing.
        throw new ProblemException(ProblemCode.BAD_REQUEST);
      }
    }
  }

  /** As RFC 9457 allows, with everything that is missing. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record SignatureProblem(String type, int status, String code, Set<WrongSignature> wrong) {}

  /**
   * @param form that the page had open
   */
  @Schema(requiredProperties = "form")
  public record WasSignedRequest(UUID form) {}

  @Schema(name = "WasSigned", requiredProperties = "signed")
  public record WasSignedAnswer(boolean signed) {}

  private final SigningForms forms;
  private final EmailedForms emailed;
  private final CurrentVisitor visitor;

  FormResource(SigningForms forms, EmailedForms emailed, CurrentVisitor visitor) {
    this.forms = forms;
    this.emailed = emailed;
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
                opened.form(),
                opened.device(),
                secondsLeft(time),
                untilWarning(time),
                time.canStay()))
        .header(HttpHeaders.SET_COOKIE, TokenCookie.VISITOR.holding(opened.session()))
        .build();
  }

  /**
   * Opens the form with the link that was emailed and the right date of birth. The page asks only
   * once somebody typed one, so opening the link does nothing. It can be opened again until it is
   * signed. Whatever this browser had open before is closed, and so is this form in every other
   * one.
   */
  @POST
  @Path("from-email")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.OPEN_EMAILED_FORM, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "The date of birth is right, and the form is open in this browser only",
      content = @Content(schema = @Schema(implementation = FormFromEmailAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description =
          "link-refused, for every link that opens nothing, whatever the reason and whatever was typed. Or not-possible-now, when it may work again later",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "form-locked, after too many wrong dates of birth, whatever is typed now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "birth-date-wrong, or not-a-date, which is no try",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. The date can count as a try all the same",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response openFromEmail(@Context HttpHeaders headers, FormFromEmailRequest request) {
    var sent = ProblemException.unlessPresent(request);
    var earlier = TokenCookie.VISITOR.tokenIn(headers.getCookies());
    var token = ProblemException.unlessPresent(sent.token());
    var typed = ProblemException.unlessPresent(sent.dateOfBirth());
    return switch (emailed.open(token, typed, earlier)) {
      case EmailedAnswer.Opened(var session, var form, var shown) ->
          Response.ok(new FormFromEmailAnswer(form, SigningDevice.EMAIL, answer(shown)))
              .header(HttpHeaders.SET_COOKIE, TokenCookie.VISITOR.holding(session))
              .build();
      case EmailedAnswer.NotADate() -> throw new ProblemException(ProblemCode.NOT_A_DATE);
      case EmailedAnswer.WrongDate() -> throw new ProblemException(ProblemCode.BIRTH_DATE_WRONG);
      case EmailedAnswer.Locked() -> throw new ProblemException(ProblemCode.FORM_LOCKED);
      case EmailedAnswer.Over() -> throw new ProblemException(ProblemCode.LINK_REFUSED);
    };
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

  /**
   * The form with whoever helps the Patient, or signs for the Patient. Nothing of that is stored
   * here. It is sent again with the signature.
   */
  @POST
  @Path("{form}/who")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WHAT_IS_SIGNED, signIn = SignIn.CONFIRMED_SIGNER)
  @APIResponse(
      responseCode = "200",
      description = "What the form says with it, and the new time",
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
          "pack-changed, when the practice says now that the Patient signs, or that somebody else does",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "signer-wrong, with everything that must be corrected",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = SignerProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response sayWhoSigns(@PathParam("form") UUID form, WhoSignsRequest request) {
    onlyOpened(form);
    var sent = ProblemException.unlessPresent(request);
    if (sent.helper() == null && sent.signer() == null) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    var typed = who(sent.helper(), sent.signer());
    return switch (forms.sayWho(visitor.visit(), visitor.token(), typed)) {
      case FormAnswer.WrongDetails(var wrong) -> {
        var problem = ProblemCode.SIGNER_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new SignerProblem("about:blank", problem.status(), problem.code(), wrong))
            .build();
      }
      case FormAnswer answer -> Response.ok(answer(answer)).build();
    };
  }

  static WhoSigns.Typed who(String helper, TypedSignerRequest signer) {
    // Our own page never says both.
    if (helper != null && signer != null) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    return new WhoSigns.Typed(
        helper,
        signer == null
            ? null
            : new WhoSigns.TypedSigner(
                signer.name(), signer.email(), signer.phone(), signer.authority(), signer.words()));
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

  /**
   * Signs the form. The words that are stored come from the server. When the answer is lost, the
   * same can be sent again, and then asked with the next one.
   */
  @POST
  @Path("{form}/sign")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.SIGN, signIn = SignIn.CONFIRMED_SIGNER)
  @APIResponse(responseCode = "204", description = "It is signed and stored, and closed")
  @APIResponse(
      responseCode = "400",
      description = "bad-request, also for a drawing that is no drawing",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description =
          "not-signed-in, when no form is open any more, whatever the reason. Perhaps it is signed",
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
          "pack-changed, when the words aren't those that the visitor saw. Nothing was signed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "signature-wrong. Nothing was signed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = SignatureProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "too-many-tries, when it couldn't be stored too often. Nothing was signed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "temporarily-unavailable, when nothing was signed, or database-unavailable, when nobody knows yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response signForm(@PathParam("form") UUID form, SignFormRequest request) {
    onlyOpened(form);
    var given = ProblemException.unlessPresent(request).signature();
    return switch (forms.sign(visitor.visit(), visitor.token(), given)) {
      case FormAnswer.Signed() -> Response.noContent().build();
      case FormAnswer.NotSignedYet(var wrong) -> {
        var problem = ProblemCode.SIGNATURE_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new SignatureProblem("about:blank", problem.status(), problem.code(), wrong))
            .build();
      }
      case FormAnswer answer -> throw new ProblemException(problemOf(answer));
    };
  }

  /**
   * For a page whose form is closed, and that doesn't know whether it was signed before. It says
   * nothing else, also not whether there was such a form.
   */
  @POST
  @Path("signed")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WHETHER_SIGNED, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "True when this browser signed it. False means that it didn't, or that this isn't known"
              + " here any more, for example because it opened another form since then",
      content = @Content(schema = @Schema(implementation = WasSignedAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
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
  public WasSignedAnswer wasFormSigned(@Context HttpHeaders headers, WasSignedRequest request) {
    var form = ProblemException.unlessPresent(ProblemException.unlessPresent(request).form());
    return new WasSignedAnswer(
        forms.wasSigned(TokenCookie.VISITOR.tokenIn(headers.getCookies()), form));
  }

  private void onlyOpened(UUID form) {
    if (!visitor.visit().opening().equals(form)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private static FormNowAnswer answer(FormAnswer answer) {
    if (answer instanceof FormAnswer.Open(var time, var form)) {
      return new FormNowAnswer(
          secondsLeft(time),
          untilWarning(time),
          time.canStay(),
          form == null ? null : form.basis(),
          SignerFormAnswer.of(form),
          SignsForAnswer.of(form));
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
      case FormAnswer.TooManyTries() -> ProblemCode.TOO_MANY_TRIES;
      case FormAnswer.Open _,
          FormAnswer.Returned _,
          FormAnswer.NotSignedYet _,
          FormAnswer.WrongDetails _,
          FormAnswer.Signed _ ->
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
