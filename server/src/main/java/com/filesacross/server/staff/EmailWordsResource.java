package com.filesacross.server.staff;

import com.filesacross.core.email.Audience;
import com.filesacross.core.email.EarlierWords;
import com.filesacross.core.email.EmailPart;
import com.filesacross.core.email.EmailText;
import com.filesacross.core.email.EmailWords;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.ShownWords;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.WordsProblem;
import com.filesacross.core.email.WordsResult;
import com.filesacross.core.email.WrongWords;
import com.filesacross.core.gate.Action;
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
import java.util.List;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** The words of the emails, by the Super Admin. No page, form or notice changes here (G-25). */
@Path("/api/staff/email-wordings")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class EmailWordsResource {

  /**
   * @param version of the newest words, or 0 when nobody ever changed them
   * @param standard whether these are the words that FilesAcross came with
   * @param fits false when the newest version can't be used any more, so the standard words are
   * @param sentences that must stay in the text as they are
   */
  @Schema(
      name = "EmailWording",
      requiredProperties = {
        "template",
        "audience",
        "version",
        "subject",
        "body",
        "standard",
        "fits",
        "standardSubject",
        "standardBody",
        "fields",
        "sentences"
      })
  public record WordingAnswer(
      Template template,
      Audience audience,
      int version,
      String subject,
      String body,
      boolean standard,
      boolean fits,
      String standardSubject,
      String standardBody,
      List<Field> fields,
      List<String> sentences) {

    static WordingAnswer of(ShownWords shown) {
      return new WordingAnswer(
          shown.template(),
          shown.template().audience(),
          shown.version(),
          shown.now().subject(),
          shown.now().body(),
          shown.isStandard(),
          shown.doesFit(),
          shown.standard().subject(),
          shown.standard().body(),
          shown.fields(),
          shown.sentences());
    }
  }

  @Schema(
      name = "EmailWordings",
      requiredProperties = {"emails"})
  public record AllAnswer(List<WordingAnswer> emails) {}

  @Schema(requiredProperties = {"template", "subject", "body"})
  public record EmailPreviewRequest(Template template, String subject, String body) {}

  /** As somebody would read it, with invented names and a link that opens nothing. */
  @Schema(requiredProperties = {"subject", "body"})
  public record EmailPreview(String subject, String body) {}

  /**
   * @param subject with the body the wanted words. Both are missing for the standard ones
   * @param standard whether the standard words are wanted
   * @param seenVersion that the page showed, so that nothing newer is overwritten
   * @param pressedBy the email of whoever pressed, as the session said it. An old page can belong
   *     to somebody else
   */
  @Schema(requiredProperties = {"template", "seenVersion", "pressedBy"})
  public record EmailWordingRequest(
      Template template,
      String subject,
      String body,
      Boolean standard,
      Integer seenVersion,
      String pressedBy) {

    EmailWords.Wanted wanted() {
      var isStandard = Boolean.TRUE.equals(standard);
      if (isStandard != (subject == null) || isStandard != (body == null)) {
        throw new ProblemException(ProblemCode.BAD_REQUEST);
      }
      return new EmailWords.Wanted(
          ProblemException.unlessPresent(template),
          isStandard ? null : new EmailText(subject, body),
          ProblemException.unlessPresent(seenVersion));
    }
  }

  @Schema(requiredProperties = {"template"})
  public record EmailHistoryRequest(Template template) {}

  /**
   * @param by the name of whoever saved it, or the email of somebody without one. Missing when
   *     nobody is known
   * @param subject missing, with the body, when the standard words count since then
   */
  @Schema(
      name = "EarlierEmailWording",
      requiredProperties = {"version", "at"})
  public record EarlierAnswer(int version, Instant at, String by, String subject, String body) {

    static EarlierAnswer of(EarlierWords earlier) {
      var text = earlier.text();
      return new EarlierAnswer(
          earlier.version(),
          earlier.at(),
          earlier.by(),
          text == null ? null : text.subject(),
          text == null ? null : text.body());
    }
  }

  /**
   * @param versions the newest first, at most 50
   * @param more whether there are older ones, which stay stored
   */
  @Schema(requiredProperties = {"versions", "more"})
  public record EmailWordingHistory(List<EarlierAnswer> versions, boolean more) {}

  /**
   * @param part where it is. Missing when something is in no part
   * @param what the field, sentence or word that it is about
   */
  @Schema(
      name = "WrongEmailWords",
      requiredProperties = {"problem"})
  public record WrongAnswer(WordsProblem problem, EmailPart part, String what) {

    static WrongAnswer of(WrongWords wrong) {
      return new WrongAnswer(wrong.problem(), wrong.part(), wrong.what());
    }
  }

  /** A {@link Problem} that names everything that must be corrected. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record EmailWordsProblem(String type, int status, String code, List<WrongAnswer> wrong) {}

  private final EmailWords words;
  private final CurrentCaller caller;

  EmailWordsResource(EmailWords words, CurrentCaller caller) {
    this.words = words;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_EMAIL_WORDS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "The words of every kind of email that there is",
      content = @Content(schema = @Schema(implementation = AllAnswer.class)))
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
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public AllAnswer listEmailWordings() {
    return new AllAnswer(words.all().stream().map(WordingAnswer::of).toList());
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_EMAIL_WORDS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "They count for every email that is made from now on",
      content = @Content(schema = @Schema(implementation = WordingAnswer.class)))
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
      responseCode = "404",
      description = "not-found, when somebody else is signed in than pressed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "email-words-changed, when there is a newer version than the page showed. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "email-words-wrong, with everything that must be corrected. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = EmailWordsProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response saveEmailWording(EmailWordingRequest request) {
    var typed = ProblemException.unlessPresent(request);
    var wanted = typed.wanted();
    if (!caller.session().email().equals(ProblemException.unlessPresent(typed.pressedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return answer(words.save(caller.signedIn(), wanted));
  }

  /** It saves nothing. */
  @POST
  @Path("preview")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_EMAIL_WORDS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "The email with invented values. Nothing was saved",
      content = @Content(schema = @Schema(implementation = EmailPreview.class)))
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
      responseCode = "422",
      description = "email-words-wrong, with everything that must be corrected. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = EmailWordsProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response previewEmail(EmailPreviewRequest request) {
    var typed = ProblemException.unlessPresent(request);
    return answer(
        words.preview(
            ProblemException.unlessPresent(typed.template()),
            ProblemException.unlessPresent(typed.subject()),
            ProblemException.unlessPresent(typed.body())));
  }

  /** A body, because the kind of email is no ID. */
  @POST
  @Path("history")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_EMAIL_WORDS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "The newest 50 versions, with who saved each and when",
      content = @Content(schema = @Schema(implementation = EmailWordingHistory.class)))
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
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public EmailWordingHistory listEarlierEmailWordings(EmailHistoryRequest request) {
    var template =
        ProblemException.unlessPresent(ProblemException.unlessPresent(request).template());
    var earlier = words.earlier(template);
    return new EmailWordingHistory(
        earlier.versions().stream().map(EarlierAnswer::of).toList(), earlier.isMoreLeft());
  }

  private static Response answer(WordsResult result) {
    return switch (result) {
      case WordsResult.Saved(var now) -> Response.ok(WordingAnswer.of(now)).build();
      case WordsResult.Preview(var subject, var body) ->
          Response.ok(new EmailPreview(subject, body)).build();
      case WordsResult.Wrong(var wrong) -> {
        var problem = ProblemCode.EMAIL_WORDS_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new EmailWordsProblem(
                    "about:blank",
                    problem.status(),
                    problem.code(),
                    wrong.stream().map(WrongAnswer::of).toList()))
            .build();
      }
      case WordsResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.EMAIL_WORDS_CHANGED);
    };
  }
}
