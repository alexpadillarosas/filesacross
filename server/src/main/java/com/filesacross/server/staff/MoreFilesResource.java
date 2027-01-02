package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.MoreFiles;
import com.filesacross.transfers.requests.MoreFilesResult;
import com.filesacross.transfers.requests.Status;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Something is missing, so somebody asks the Old Practice for more files on the same Request
 * (FR-26). It is sent at once, with a new link. Never by the Super Admin, in no mode.
 */
@Path("/api/staff/practices/{practice}/requests/{request}/more-files")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class MoreFilesResource {

  private final MoreFiles moreFiles;
  private final CurrentCaller caller;

  MoreFilesResource(MoreFiles moreFiles, CurrentCaller caller) {
    this.moreFiles = moreFiles;
    this.caller = caller;
  }

  /**
   * Everything as the page showed it.
   *
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param press made by the page before its first try, and the same with each repeat, so that it
   *     counts once
   * @param since when it got that status
   * @param newest the newest of the times that files came, by its ID. Left out when none ever did
   * @param asked the last time that somebody asked for more files, by its ID. Left out when nobody
   *     ever did
   * @param address the confirmed one of the Old Practice. It is sent there and nowhere else
   * @param message what is missing. The Old Practice sees it only after a code, and no email has it
   * @param endsAdditions when those missing files were sent of which the page said that they are
   *     being checked and are deleted with this. Left out when it didn't
   */
  @Schema(requiredProperties = {"pressedBy", "press", "status", "since", "address", "message"})
  public record MoreFilesRequest(
      String pressedBy,
      UUID press,
      Status status,
      Instant since,
      UUID newest,
      UUID asked,
      String address,
      String message,
      Instant endsAdditions) {

    /** Never the message, because this can get into a log. */
    @Override
    public String toString() {
      return "Press " + press;
    }
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEND_REQUEST_AGAIN, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description = "The Old Practice is asked, now or by the same press before")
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
          "not-allowed, practice-suspended, practice-not-checked, or product-off for a Request that is complete",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, also for a Request of another practice, for the Super Admin, and when somebody else is signed in by now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "request-changed when nobody can ask now, the status is another one than the page showed, or somebody asked since then, files-changed when others came since then, request-not-ready, or address-changed. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "message-missing, or message-too-long. Nothing was changed",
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
  public Response askForMoreFiles(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      MoreFilesRequest question) {
    var asked = ProblemException.unlessPresent(question);
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(asked.pressedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var shown =
        new MoreFiles.Shown(
            ProblemException.unlessPresent(asked.status()),
            ProblemException.unlessPresent(asked.since()),
            asked.newest(),
            asked.asked(),
            ProblemException.unlessPresent(asked.address()),
            asked.endsAdditions());
    return answer(
        moreFiles.ask(
            caller.scope(),
            caller.signedIn(),
            request,
            shown,
            asked.message(),
            ProblemException.unlessPresent(asked.press())));
  }

  private static Response answer(MoreFilesResult result) {
    return switch (result) {
      case MoreFilesResult.Done() -> Response.noContent().build();
      case MoreFilesResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case MoreFilesResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case MoreFilesResult.FilesChanged() -> throw new ProblemException(ProblemCode.FILES_CHANGED);
      case MoreFilesResult.AdditionsRunning() ->
          throw new ProblemException(ProblemCode.ADDITIONS_RUNNING);
      case MoreFilesResult.MessageMissing() ->
          throw new ProblemException(ProblemCode.MESSAGE_MISSING);
      case MoreFilesResult.MessageTooLong() ->
          throw new ProblemException(ProblemCode.MESSAGE_TOO_LONG);
      case MoreFilesResult.NotReady() -> throw new ProblemException(ProblemCode.REQUEST_NOT_READY);
      case MoreFilesResult.AddressChanged() ->
          throw new ProblemException(ProblemCode.ADDRESS_CHANGED);
      case MoreFilesResult.Limit(var nextAt) -> {
        var problem = ProblemCode.SENDING_LIMIT;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new RequestLimitProblem("about:blank", problem.status(), problem.code(), nextAt))
            .build();
      }
    };
  }
}
