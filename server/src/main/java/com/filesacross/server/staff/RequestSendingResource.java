package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.SendingResult;
import com.filesacross.transfers.requests.Sendings;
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
 * Sends a Request to its Old Practice, also again, after some seconds, in which anybody of the
 * practice can undo it. What became of it, the page of the Request says.
 */
@Path("/api/staff/practices/{practice}/requests/{request}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestSendingResource {

  /**
   * Everything as the page showed it.
   *
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param address the confirmed one of the Old Practice. It is sent there and nowhere else
   * @param urgent whether the email says so
   * @param staying the entry of the Old Practice, when its form names it under another name and the
   *     person says that they saw both. Left out otherwise
   */
  @Schema(requiredProperties = {"pressedBy", "address", "urgent", "version"})
  public record RequestToSend(
      String pressedBy, String address, Boolean urgent, Integer version, UUID staying) {}

  /**
   * As above.
   *
   * @param version of the sending that it undoes
   */
  @Schema(requiredProperties = {"pressedBy", "version"})
  public record SendingToUndo(String pressedBy, Integer version) {}

  private final Sendings sendings;
  private final CurrentCaller caller;

  RequestSendingResource(Sendings sendings, CurrentCaller caller) {
    this.sendings = sendings;
    this.caller = caller;
  }

  @POST
  @Path("send")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEND_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description = "It leaves in some seconds, or has left like this")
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
      description = "not-allowed, practice-suspended, practice-not-checked, or product-off",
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
          "request-changed when somebody sent it, undid that or changed something else since the page was shown, address-changed, names-not-confirmed when the form names the Old Practice under another name and nobody said that they saw both, request-not-ready, request-sent, or request-ended. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "sending-limit. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response sendRequest(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RequestToSend question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.pressedBy());
    return answer(
        sendings.send(
            caller.scope(),
            caller.signedIn(),
            Action.SEND_REQUEST,
            request,
            ProblemException.unlessPresent(asked.address()),
            ProblemException.unlessPresent(asked.urgent()),
            ProblemException.unlessPresent(asked.version()),
            asked.staying()));
  }

  /**
   * One that was sent before, with a new link: after a refusal, or when what was sent isn't to the
   * confirmed address of the Old Practice any more. It goes the same way as the first time, and
   * everything that it needs is asked again.
   */
  @POST
  @Path("send-again")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEND_REQUEST_AGAIN, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description = "It leaves in some seconds, or has left like this")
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
      description = "not-allowed, practice-suspended, or practice-not-checked",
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
          "request-changed when somebody sent it, undid that or changed something else since the page was shown, address-changed, request-not-ready, request-sent, or request-ended. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "sending-limit. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response sendRequestAgain(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RequestToSend question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.pressedBy());
    return answer(
        sendings.send(
            caller.scope(),
            caller.signedIn(),
            Action.SEND_REQUEST_AGAIN,
            request,
            ProblemException.unlessPresent(asked.address()),
            ProblemException.unlessPresent(asked.urgent()),
            ProblemException.unlessPresent(asked.version()),
            asked.staying()));
  }

  /** Until it has really left, also when the seconds are over. */
  @POST
  @Path("undo")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.UNDO_SENDING, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It isn't sent, now or since before")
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
          "request-sent when it was too late, request-changed when it was sent again since the page was shown, or request-ended. Nothing was changed",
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
  public Response undoSending(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      SendingToUndo question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.pressedBy());
    return answer(
        sendings.undo(
            caller.scope(),
            caller.signedIn(),
            request,
            ProblemException.unlessPresent(asked.version())));
  }

  private static Response answer(SendingResult result) {
    return switch (result) {
      case SendingResult.Done() -> Response.noContent().build();
      case SendingResult.Limit(var nextAt) -> {
        var problem = ProblemCode.SENDING_LIMIT;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new RequestLimitProblem("about:blank", problem.status(), problem.code(), nextAt))
            .build();
      }
      case SendingResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case SendingResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case SendingResult.AddressChanged() ->
          throw new ProblemException(ProblemCode.ADDRESS_CHANGED);
      case SendingResult.NotConfirmed() ->
          throw new ProblemException(ProblemCode.NAMES_NOT_CONFIRMED);
      case SendingResult.Missing _, SendingResult.NotChecked _ ->
          throw new ProblemException(ProblemCode.REQUEST_NOT_READY);
      case SendingResult.Sent() -> throw new ProblemException(ProblemCode.REQUEST_SENT);
      case SendingResult.Ended() -> throw new ProblemException(ProblemCode.REQUEST_ENDED);
    };
  }

  private void onlyBy(UUID practice, String pressedBy) {
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(pressedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
