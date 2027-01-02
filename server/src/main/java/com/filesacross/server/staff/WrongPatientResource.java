package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.files.BlockedSchedule;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.FileAnswer;
import com.filesacross.transfers.requests.NotSent;
import com.filesacross.transfers.requests.WrongPatient;
import com.filesacross.transfers.requests.WrongPatientResult;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Somebody says which received files aren't the Patient's. Those are blocked at once, and the Old
 * Practice is asked for the right ones (FR-27). Never the Super Admin, in no mode.
 */
@Path("/api/staff/practices/{practice}/requests/{request}/wrong-patient")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class WrongPatientResource {

  /** As in {@link RightPatientResource}. */
  private static final int MOST_FILES = 10_000;

  private final WrongPatient wrongPatient;
  private final BlockedSchedule moving;
  private final CurrentCaller caller;

  WrongPatientResource(WrongPatient wrongPatient, BlockedSchedule moving, CurrentCaller caller) {
    this.wrongPatient = wrongPatient;
    this.moving = moving;
    this.caller = caller;
  }

  /**
   * @param file by its ID
   * @param answer whose it is. Without one that we know, nothing is blocked
   */
  @Schema(name = "AnswerAboutFile", requiredProperties = "file")
  public record FileAnswerRequest(UUID file, FileAnswer answer) {}

  /**
   * Everything as the page showed it. The server compares it with what it has.
   *
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param press made by the page before its first try, and the same with each repeat, so that it
   *     counts once
   * @param newest the newest of the times that files came, by its ID
   * @param answers one for each file that the practice has
   * @param address the confirmed one of the Old Practice. It is asked there for the right files and
   *     nowhere else. Left out when the page showed none
   * @param endsAdditions when those missing files were sent of which the page said that they are
   *     being checked and are deleted with this. Left out when it didn't
   */
  @Schema(requiredProperties = {"pressedBy", "press", "newest", "answers"})
  public record WrongPatientRequest(
      String pressedBy,
      UUID press,
      UUID newest,
      List<FileAnswerRequest> answers,
      String address,
      Instant endsAdditions) {}

  /**
   * The files are blocked. What it says about the Old Practice is from this moment.
   *
   * @param asked SENT with a new link, WAITS while something is in the way, OPEN_LINK when the link
   *     that it has shows what to send again, or NOT_ASKED
   * @param missing why it waits, what to do first at the beginning. Empty otherwise, and also when
   *     only the limit is in the way
   * @param nextAt when it can be sent again after that limit. Left out otherwise
   * @param oldPracticeTold whether we email the Old Practice about it
   * @param downloadedBy the names of those who had downloaded one of the blocked files
   */
  @Schema(
      name = "BlockedAnswer",
      requiredProperties = {"asked", "missing", "oldPracticeTold", "downloadedBy"})
  public record BlockedAnswer(
      WrongPatientResult.Asked asked,
      List<NotSent> missing,
      Instant nextAt,
      boolean oldPracticeTold,
      List<String> downloadedBy) {

    /** Never the names, because this can get into a log. */
    @Override
    public String toString() {
      return "Blocked " + asked;
    }
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.BLOCK_FILES, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "Nobody gets these files any more. Now or by the same press before",
      content = @Content(schema = @Schema(implementation = BlockedAnswer.class)))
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
          "not-found, also for a Request of another practice, for the Super Admin, and when somebody else is signed in by now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "files-changed when the practice has others than the page showed, or additions-running when missing files are being checked and the page didn't say that they would be deleted. Nothing was blocked",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description =
          "answers-missing when a file has no answer or two, or nothing-to-block when every file is the Patient's. Nothing was blocked",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was blocked",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public BlockedAnswer blockFiles(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      WrongPatientRequest question) {
    var asked = ProblemException.unlessPresent(question);
    check(practice, asked.pressedBy());
    var answers = ProblemException.unlessPresent(asked.answers());
    if (answers.size() > MOST_FILES
        || answers.stream().anyMatch(one -> one == null || one.file() == null)) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    var shown =
        new WrongPatient.Shown(
            ProblemException.unlessPresent(asked.newest()),
            answers.stream()
                .map(one -> new WrongPatient.Answered(one.file(), one.answer()))
                .toList(),
            asked.address(),
            asked.endsAdditions());
    var press = ProblemException.unlessPresent(asked.press());
    return switch (wrongPatient.block(caller.scope(), caller.signedIn(), request, shown, press)) {
      case WrongPatientResult.Done done -> {
        // A link that was given out just before works until they are moved.
        moving.wake();
        yield new BlockedAnswer(
            done.asked(),
            done.missing(),
            done.nextAt(),
            done.isOldPracticeTold(),
            done.downloadedBy());
      }
      case WrongPatientResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case WrongPatientResult.FilesChanged() ->
          throw new ProblemException(ProblemCode.FILES_CHANGED);
      case WrongPatientResult.AnswersMissing() ->
          throw new ProblemException(ProblemCode.ANSWERS_MISSING);
      case WrongPatientResult.NothingToBlock() ->
          throw new ProblemException(ProblemCode.NOTHING_TO_BLOCK);
      case WrongPatientResult.AdditionsRunning() ->
          throw new ProblemException(ProblemCode.ADDITIONS_RUNNING);
    };
  }

  private void check(UUID practice, String pressedBy) {
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(pressedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  /**
   * Everything as the page showed it. Two presses are the same as one.
   *
   * @param pressedBy as above, and so is the last one
   * @param address the confirmed one of the Old Practice. It is sent there and nowhere else
   */
  @Schema(requiredProperties = {"pressedBy", "address"})
  public record RightFilesRequest(String pressedBy, String address, Instant endsAdditions) {}

  @POST
  @Path("ask")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEND_REQUEST_AGAIN, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description = "The Old Practice is asked for the right files, now or before")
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
      description =
          "not-found, also for a Request of another practice, for the Super Admin, and when somebody else is signed in by now",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "request-changed when nothing waits to be asked for, request-not-ready, address-changed, or additions-running when missing files are being checked and the page didn't say that they would be deleted. Nothing was changed",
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
  public Response askForRightFiles(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      RightFilesRequest question) {
    var asked = ProblemException.unlessPresent(question);
    check(practice, asked.pressedBy());
    return MoreFilesResource.answer(
        wrongPatient.ask(
            caller.scope(),
            caller.signedIn(),
            request,
            ProblemException.unlessPresent(asked.address()),
            asked.endsAdditions()));
  }
}
