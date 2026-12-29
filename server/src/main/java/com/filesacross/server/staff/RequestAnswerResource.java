package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.RequestAnswers;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * What Staff do about an answer of an Old Practice that can still send the Record. For one that
 * refused, there are {@link RequestSendingResource} and {@link RequestStopResource}.
 */
@Path("/api/staff/practices/{practice}/requests/{request}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestAnswerResource {

  /**
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param answer the newest one that the page showed
   */
  @Schema(requiredProperties = {"pressedBy", "answer"})
  public record RequestToResume(String pressedBy, UUID answer) {}

  private final RequestAnswers answers;
  private final CurrentCaller caller;

  RequestAnswerResource(RequestAnswers answers, CurrentCaller caller) {
    this.answers = answers;
    this.caller = caller;
  }

  @POST
  @Path("resume")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.RESUME_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description = "The Old Practice can go on with the same link, now or since before")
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
      description = "not-found, also for something of another practice, and for the Super Admin",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "request-changed when there is another answer than the page showed or the Request went on, link-ended when its link is over, or request-ended. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response resumeRequest(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RequestToResume question) {
    var asked = ProblemException.unlessPresent(question);
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(asked.pressedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return switch (answers.resume(
        caller.scope(),
        caller.signedIn(),
        request,
        ProblemException.unlessPresent(asked.answer()))) {
      case DONE -> Response.noContent().build();
      case NOT_FOUND -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case CHANGED -> throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case ENDED -> throw new ProblemException(ProblemCode.REQUEST_ENDED);
      case LINK_ENDED -> throw new ProblemException(ProblemCode.LINK_ENDED);
    };
  }
}
