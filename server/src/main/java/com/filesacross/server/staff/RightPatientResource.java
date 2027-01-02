package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.RightPatient;
import com.filesacross.transfers.requests.RightPatientResult;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Somebody confirms that all received files belong to the right Patient, and then every copy is
 * deleted for good (FR-26). Never the Super Admin, in no mode.
 */
@Path("/api/staff/practices/{practice}/requests/{request}/right-patient")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RightPatientResource {

  /**
   * More than a Request can ever have. The list was read by then: what ends a longer one is the
   * limit for the body of a request.
   */
  private static final int MOST_FILES = 10_000;

  private final RightPatient rightPatient;
  private final CurrentCaller caller;

  RightPatientResource(RightPatient rightPatient, CurrentCaller caller) {
    this.rightPatient = rightPatient;
    this.caller = caller;
  }

  /**
   * What the page showed when the person confirmed. The server compares it with what it has.
   *
   * @param pressedBy the email of whoever confirmed, as the session said it. An old page can belong
   *     to somebody else
   * @param newest the newest of the times that files came, by its ID
   * @param files every file that the page showed, by its ID, also a blocked one
   * @param blocked those of them that it showed as blocked
   * @param confirmed always true: that somebody opened and checked every file, and that all of them
   *     are deleted for good
   * @param endsAdditions whether the page said that missing files are being checked, and that they
   *     are deleted, too. Left out when it didn't
   */
  @Schema(requiredProperties = {"pressedBy", "newest", "files", "blocked", "confirmed"})
  public record RightPatientRequest(
      String pressedBy,
      UUID newest,
      List<UUID> files,
      List<UUID> blocked,
      Boolean confirmed,
      Boolean endsAdditions) {}

  /**
   * Why nothing was confirmed and nothing is deleted.
   *
   * @param files with files-not-downloaded those that nobody ever downloaded, by their IDs. Left
   *     out with every other code
   */
  @Schema(
      name = "RightPatientProblem",
      requiredProperties = {"type", "status", "code"})
  public record RightPatientProblem(String type, int status, String code, List<UUID> files) {}

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONFIRM_FILES, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description =
          "Nobody can start a new download, and every copy is deleted. Also when this was confirmed before")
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
          "not-found, also for a Request of another practice, and when somebody else is signed in by now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "files-not-downloaded with the files that nobody downloaded yet, files-changed when the practice has others than the page showed or another one is blocked, additions-running when missing files are being checked and the page didn't say that they would be deleted, or request-changed when there is nothing to confirm any more. Nothing was deleted",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RightPatientProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when the receipt can't be stored or it takes too long. Nothing was confirmed or deleted",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response confirmRightPatient(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RightPatientRequest asked) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var pressedBy = ProblemException.unlessPresent(asked).pressedBy();
    if (!caller.session().email().equals(ProblemException.unlessPresent(pressedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var newest = ProblemException.unlessPresent(asked.newest());
    var files = ProblemException.unlessPresent(asked.files());
    var blocked = ProblemException.unlessPresent(asked.blocked());
    if (!ProblemException.unlessPresent(asked.confirmed())
        || files.size() > MOST_FILES
        || blocked.size() > files.size()
        || files.stream().anyMatch(Objects::isNull)
        || blocked.stream().anyMatch(Objects::isNull)) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    var shown =
        new RightPatient.Shown(
            newest,
            new HashSet<>(files),
            new HashSet<>(blocked),
            Boolean.TRUE.equals(asked.endsAdditions()));
    return switch (rightPatient.confirm(caller.scope(), caller.signedIn(), request, shown)) {
      case RightPatientResult.Done() -> Response.noContent().build();
      case RightPatientResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case RightPatientResult.NotDownloaded(var missing) -> notDownloaded(missing);
      case RightPatientResult.FilesChanged() ->
          throw new ProblemException(ProblemCode.FILES_CHANGED);
      case RightPatientResult.AdditionsRunning() ->
          throw new ProblemException(ProblemCode.ADDITIONS_RUNNING);
      case RightPatientResult.RequestChanged() ->
          throw new ProblemException(ProblemCode.REQUEST_CHANGED);
    };
  }

  private static Response notDownloaded(List<UUID> files) {
    var problem = ProblemCode.FILES_NOT_DOWNLOADED;
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(new RightPatientProblem("about:blank", problem.status(), problem.code(), files))
        .build();
  }
}
