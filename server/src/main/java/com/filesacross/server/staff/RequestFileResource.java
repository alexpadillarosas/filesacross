package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.DownloadResult;
import com.filesacross.transfers.requests.RecordDownloads;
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

/** One file that the practice received for a Request (FR-25). */
@Path("/api/staff/practices/{practice}/requests/{request}/files/{file}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestFileResource {

  /**
   * @param openedBy the email of whoever pressed, as the session said it. An old page can belong to
   *     somebody else
   */
  @Schema(requiredProperties = "openedBy")
  public record DownloadFileRequest(String openedBy) {}

  /**
   * Where the browser gets the file, straight from its store.
   *
   * @param address works for about a minute, for whoever has it, and always saves the file
   * @param firstDownloadedAt when somebody of the practice got the file for the first time
   */
  @Schema(
      name = "FileDownload",
      requiredProperties = {"address", "firstDownloadedAt"})
  public record FileDownloadAnswer(String address, Instant firstDownloadedAt) {

    /** Never the address, because this can get into a log. */
    @Override
    public String toString() {
      return "FileDownloadAnswer " + firstDownloadedAt;
    }
  }

  private final RecordDownloads downloads;
  private final CurrentCaller caller;

  RequestFileResource(RecordDownloads downloads, CurrentCaller caller) {
    this.downloads = downloads;
    this.caller = caller;
  }

  /** Records who downloads it, so it is no GET. */
  @POST
  @Path("download")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.DOWNLOAD_RECORD, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "Each time is written into the History, also when the file never arrives",
      content = @Content(schema = @Schema(implementation = FileDownloadAnswer.class)))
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
          "not-found, also for a file of another practice or Request, for one that was deleted or blocked, and when somebody else is signed in by now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "too-many-downloads, when the files of this Request were downloaded too often. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when the store doesn't answer or it takes too long. Nobody got the file",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response downloadFile(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      @PathParam("file") UUID file,
      DownloadFileRequest asked) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var openedBy = ProblemException.unlessPresent(asked).openedBy();
    if (!caller.session().email().equals(ProblemException.unlessPresent(openedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return switch (downloads.download(caller.scope(), caller.signedIn(), request, file)) {
      case DownloadResult.Given(var address, var firstDownloadedAt) ->
          Response.ok(new FileDownloadAnswer(address, firstDownloadedAt)).build();
      case DownloadResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case DownloadResult.Limit(var nextAt) ->
          SigningPackResource.limit(ProblemCode.TOO_MANY_DOWNLOADS, nextAt);
    };
  }
}
