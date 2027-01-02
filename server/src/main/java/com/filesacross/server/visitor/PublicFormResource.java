package com.filesacross.server.visitor;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentPageVisitor;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.visitor.FormResource.FormDetailAnswer;
import com.filesacross.server.visitor.FormResource.TypedSignerRequest;
import com.filesacross.server.visitor.FormResource.WhoAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.server.web.VisitorAddress;
import com.filesacross.transfers.directory.PublicDirectory;
import com.filesacross.transfers.directory.PublicEntry;
import com.filesacross.transfers.requests.FormText;
import com.filesacross.transfers.requests.PublicForms;
import com.filesacross.transfers.requests.PublicForms.TakenAs;
import com.filesacross.transfers.requests.WrongPublicForm;
import com.filesacross.transfers.requests.WrongPublicForm.FormFault;
import com.filesacross.transfers.requests.WrongPublicForm.FormField;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The form on the public page of a practice (AD-15). What somebody types travels in the body, so
 * that it stands in no log, and nothing of it is stored. Nothing here says whether the practice
 * knows anybody.
 */
@Path("/api/visitor/public-pages/{page}")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class PublicFormResource {

  /**
   * @param text a part of the name, suburb or state
   */
  @Schema(requiredProperties = "text")
  public record PublicSearchRequest(String text) {}

  /** All that is said about an Old Practice. */
  @Schema(
      name = "PublicOldPractice",
      requiredProperties = {"name", "suburb", "state"})
  public record PublicOldPracticeAnswer(String name, String suburb, AustralianState state) {

    private static PublicOldPracticeAnswer of(PublicEntry entry) {
      return new PublicOldPracticeAnswer(entry.name(), entry.suburb(), entry.state());
    }
  }

  /**
   * @param oldPractices at most 10. Empty also when no word has 3 letters
   * @param hasMore whether others fit too. These fit best
   */
  @Schema(
      name = "PublicSearch",
      requiredProperties = {"oldPractices", "hasMore"})
  public record PublicSearchAnswer(List<PublicOldPracticeAnswer> oldPractices, boolean hasMore) {}

  /**
   * @param state exactly as the search gave it, with the other two. Left out for one that somebody
   *     typed, which is then never compared with what the search gives
   */
  public record NamedOldPracticeRequest(String name, String suburb, AustralianState state) {}

  /**
   * Everything as it was typed.
   *
   * @param form an ID that the page makes up when somebody begins. The same details with the same
   *     ID always give the same fingerprint
   * @param name of the Patient, as the next four
   * @param email needed when the Patient signs
   * @param helper the name of whoever helps the Patient, who signs all the same
   * @param signer whoever signs for the Patient, whose email address is needed then. Never with a
   *     helper
   */
  @Schema(requiredProperties = {"form", "oldPractices"})
  public record PublicFormRequest(
      UUID form,
      String name,
      String dateOfBirth,
      String previousName,
      String email,
      String phone,
      String helper,
      TypedSignerRequest signer,
      List<NamedOldPracticeRequest> oldPractices) {}

  /**
   * What the form says, word for word, as for every other form.
   *
   * @param isUnder18 whether the Patient is, on this day at the practice
   * @param takenAs for each Old Practice in the order that was sent. Also one that was chosen in
   *     the search can only be taken as typed
   * @param fingerprint of all of these words
   */
  @Schema(
      name = "PublicForm",
      requiredProperties = {
        "isUnder18",
        "takenAs",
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
  public record PublicFormAnswer(
      boolean isUnder18,
      List<TakenAs> takenAs,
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

    private static PublicFormAnswer of(PublicForms.Answer.Ready ready) {
      var text = ready.text();
      return new PublicFormAnswer(
          ready.isUnder18(),
          ready.takenAs(),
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
   * @param place of the Old Practice in the list that was sent, from 0. Left out for everything
   *     else
   */
  @Schema(
      name = "WrongInPublicForm",
      requiredProperties = {"field", "fault"})
  public record WrongAnswer(FormField field, FormFault fault, Integer place) {

    private static WrongAnswer of(WrongPublicForm wrong) {
      return new WrongAnswer(wrong.field(), wrong.fault(), wrong.place());
    }
  }

  /** As RFC 9457 allows, with everything that must be corrected, in the order of the page. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record PublicFormProblem(String type, int status, String code, List<WrongAnswer> wrong) {}

  private final PublicDirectory directory;
  private final PublicForms forms;
  private final CurrentPageVisitor visitor;

  PublicFormResource(PublicDirectory directory, PublicForms forms, CurrentPageVisitor visitor) {
    this.directory = directory;
    this.forms = forms;
    this.visitor = visitor;
  }

  /** Old Practices that anybody may find, with nothing but what everybody knows about them. */
  @POST
  @Path("search")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEARCH_FROM_PUBLIC_PAGE, signIn = SignIn.PAGE_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "Those that fit",
      content = @Content(schema = @Schema(implementation = PublicSearchAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "page-not-available, also when it isn't open in this browser",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "page-search-limit, for this browser or this internet connection within an hour",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or too many ask at once",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public PublicSearchAnswer searchFromPublicPage(
      @PathParam("page") UUID page, @Context HttpServerRequest http, PublicSearchRequest request) {
    var text = ProblemException.unlessPresent(ProblemException.unlessPresent(request).text());
    var answer =
        directory
            .search(visitor.visit(), visitor.token(), text, VisitorAddress.of(http))
            .orElseThrow(() -> new ProblemException(ProblemCode.PAGE_NOT_AVAILABLE));
    return switch (answer) {
      case PublicDirectory.Answer.Found(var entries, var hasMore) ->
          new PublicSearchAnswer(
              entries.stream().map(PublicOldPracticeAnswer::of).toList(), hasMore);
      case PublicDirectory.Answer.TooMany() ->
          throw new ProblemException(ProblemCode.PAGE_SEARCH_LIMIT);
    };
  }

  /**
   * Checks everything and says the form with it. Nothing is stored, and the answer is the same
   * whoever it is about.
   */
  @POST
  @Path("form")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHECK_PUBLIC_FORM, signIn = SignIn.PAGE_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "What the form says with these details",
      content = @Content(schema = @Schema(implementation = PublicFormAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "page-not-available, also when it isn't open in this browser",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "public-form-wrong, with everything that must be corrected",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PublicFormProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or too many ask at once",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response checkPublicForm(
      @PathParam("page") UUID page, @Context HttpServerRequest http, PublicFormRequest request) {
    var sent = ProblemException.unlessPresent(request);
    var typed =
        new PublicForms.Typed(
            ProblemException.unlessPresent(sent.form()),
            sent.name(),
            sent.dateOfBirth(),
            sent.previousName(),
            sent.email(),
            sent.phone(),
            FormResource.who(sent.helper(), sent.signer()),
            ProblemException.unlessPresent(sent.oldPractices()).stream()
                .map(ProblemException::unlessPresent)
                .map(one -> new PublicForms.TypedPractice(one.name(), one.suburb(), one.state()))
                .toList());
    var answer =
        forms
            .check(visitor.visit(), visitor.token(), typed, VisitorAddress.of(http))
            .orElseThrow(() -> new ProblemException(ProblemCode.PAGE_NOT_AVAILABLE));
    return switch (answer) {
      case PublicForms.Answer.Ready ready -> Response.ok(PublicFormAnswer.of(ready)).build();
      case PublicForms.Answer.Wrong(var wrong) -> {
        var problem = ProblemCode.PUBLIC_FORM_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new PublicFormProblem(
                    "about:blank",
                    problem.status(),
                    problem.code(),
                    wrong.stream().map(WrongAnswer::of).toList()))
            .build();
      }
    };
  }
}
