package com.filesacross.server.visitor;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentLinkVisitor;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.visitor.LinkResource.LinkProblem;
import com.filesacross.server.visitor.SentRequestResource.ReminderAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.AnswerKind;
import com.filesacross.transfers.requests.AnswerResult;
import com.filesacross.transfers.requests.ChosenDayResult;
import com.filesacross.transfers.requests.ReminderDates;
import com.filesacross.transfers.requests.RequestAnswers;
import com.filesacross.transfers.requests.WrongDay;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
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
 * What an Old Practice answers when it doesn't send the Record, or not yet. No answer of ours ever
 * holds the reason that somebody wrote: only the people of the practice that asked see it.
 */
@Path("/api/visitor/links")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class AnswerResource {

  /**
   * @param kind what is answered
   * @param reason in the words of whoever answers. Left out without one
   * @param press an ID made by the page before its first try, and sent again with each repeat
   */
  @Schema(requiredProperties = {"kind", "press"})
  public record AnswerToRequest(AnswerKind kind, String reason, UUID press) {

    /** Never the reason, because this can get into a log. */
    @Override
    public String toString() {
      return "AnswerToRequest " + kind;
    }
  }

  /**
   * As in the Request itself.
   *
   * @param answer what counts now. Left out when Staff let the Old Practice go on since then
   * @param answers what can be answered now
   */
  @Schema(requiredProperties = "answers")
  public record KeptAnswer(AnswerKind answer, List<AnswerKind> answers) {}

  @Schema(requiredProperties = "press")
  public record WasAnsweredRequest(UUID press) {}

  @Schema(name = "WasAnswered", requiredProperties = "answered")
  public record WasAnsweredAnswer(boolean answered) {}

  /**
   * A {@link Problem} with what the page says about it.
   *
   * @param kind the answer that counts. Only for "already-answered"
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record AnswerProblem(String type, int status, String code, AnswerKind kind) {}

  /**
   * @param day as it was typed
   */
  @Schema(requiredProperties = "day")
  public record ReminderToChoose(String day) {}

  /** A {@link Problem} that says which days are possible, and never repeats what was typed. */
  @Schema(requiredProperties = {"type", "status", "code", "why", "first", "last"})
  public record ReminderDayProblem(
      String type, int status, String code, WrongDay why, LocalDate first, LocalDate last) {}

  private final RequestAnswers answers;
  private final ReminderDates dates;
  private final CurrentLinkVisitor visitor;

  AnswerResource(RequestAnswers answers, ReminderDates dates, CurrentLinkVisitor visitor) {
    this.answers = answers;
    this.dates = dates;
    this.visitor = visitor;
  }

  /** Two of the answers end the link, so nothing is open afterwards. */
  @POST
  @Path("{link}/answer")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ANSWER_REQUEST, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "It was kept, now or since before",
      content = @Content(schema = @Schema(implementation = KeptAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description =
          "not-signed-in, when the link isn't open in this browser any more, whatever the reason. After an answer that ends the link, a repeat gets this, too",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, for what is no ID",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "already-answered, when there is an answer already, also the same one when this one has a reason, or request-changed, when nobody can answer now. Nothing was kept",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = AnswerProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "reason-too-long. Nothing was kept",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was kept",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response answerRequest(@PathParam("link") UUID link, AnswerToRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var kind = ProblemException.unlessPresent(asked.kind());
    var press = ProblemException.unlessPresent(asked.press());
    return switch (answers.answer(visitor.visit(), visitor.token(), kind, asked.reason(), press)) {
      case AnswerResult.Done(var counts, var possible) ->
          Response.ok(new KeptAnswer(counts, possible)).build();
      case AnswerResult.AlreadyAnswered(var before) -> {
        var problem = ProblemCode.ALREADY_ANSWERED;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new AnswerProblem("about:blank", problem.status(), problem.code(), before))
            .build();
      }
      case AnswerResult.NotOpen() -> throw new ProblemException(ProblemCode.NOT_SIGNED_IN);
      case AnswerResult.TooLong() -> throw new ProblemException(ProblemCode.REASON_TOO_LONG);
      case AnswerResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
    };
  }

  /**
   * One email with the same link on that day, or on the Monday after it. The Request stays as it
   * is. The same day again is kept already, so a repeat needs no ID.
   */
  @POST
  @Path("{link}/reminder")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHOOSE_REMINDER, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "It was kept, now or since before",
      content = @Content(schema = @Schema(implementation = ReminderAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description =
          "not-signed-in, when the link isn't open in this browser any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, for what is no ID",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "request-changed, when nobody can choose a day now. Nothing was kept",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "day-wrong. Nothing was kept",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = ReminderDayProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "date-limit, or too-many-calls. Nothing was kept",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was kept",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response chooseReminder(@PathParam("link") UUID link, ReminderToChoose request) {
    var asked = ProblemException.unlessPresent(request);
    return switch (dates.choose(visitor.visit(), visitor.token(), asked.day())) {
      case ChosenDayResult.Done(var choice) -> Response.ok(ReminderAnswer.of(choice)).build();
      case ChosenDayResult.NotOpen() -> throw new ProblemException(ProblemCode.NOT_SIGNED_IN);
      case ChosenDayResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case ChosenDayResult.DayWrong(var why, var first, var last) -> {
        var problem = ProblemCode.DAY_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new ReminderDayProblem(
                    "about:blank", problem.status(), problem.code(), why, first, last))
            .build();
      }
      case ChosenDayResult.Limit(var nextAt) -> {
        var problem = ProblemCode.DATE_LIMIT;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new LinkProblem("about:blank", problem.status(), problem.code(), null, nextAt))
            .build();
      }
    };
  }

  /**
   * For a page that never got the answer of {@link #answerRequest}. The link can have ended with
   * it, and then nothing else tells whether it counts.
   */
  @POST
  @Path("{link}/answered")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WHETHER_ANSWERED, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "True when this press was kept. False for everything else, also for a link that doesn't exist",
      content = @Content(schema = @Schema(implementation = WasAnsweredAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, for what is no ID",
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
  public WasAnsweredAnswer wasRequestAnswered(
      @PathParam("link") UUID link, WasAnsweredRequest request) {
    var press = ProblemException.unlessPresent(ProblemException.unlessPresent(request).press());
    return new WasAnsweredAnswer(answers.wasAnswered(link, press));
  }
}
