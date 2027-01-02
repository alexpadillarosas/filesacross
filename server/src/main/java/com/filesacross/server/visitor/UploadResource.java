package com.filesacross.server.visitor;

import com.filesacross.core.files.AddedFile;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.IncomingFiles.NewUpload;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.Upload;
import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentLinkVisitor;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.Deliveries;
import com.filesacross.transfers.requests.Deliveries.Visitor;
import com.filesacross.transfers.requests.DeliveryKind;
import com.filesacross.transfers.requests.ReturnedWhy;
import com.filesacross.transfers.requests.ShownDelivery;
import com.filesacross.transfers.requests.UploadResult;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The files that an Old Practice sends. They never come here: the browser sends each part straight
 * to the store, with an address that is good for this part alone and for a few minutes. No call
 * gives a file back.
 */
@Path("/api/visitor/links")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class UploadResource {

  /** As many as the longest file can have, and some more. */
  private static final int MOST_PARTS = 1000;

  /** SHA-256. */
  private static final int CHECKSUM_LENGTH = 32;

  /**
   * @param press an ID made by the page before its first try, and sent again with each repeat
   * @param size in bytes
   * @param modified when the file was last changed, in milliseconds since 1970
   * @param replaces the refused file that it takes the place of, if any
   */
  @Schema(requiredProperties = {"press", "name", "size", "modified"})
  public record AddFileRequest(UUID press, String name, Long size, Long modified, UUID replaces) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "AddFileRequest " + press;
    }
  }

  @Schema(name = "AddedFile", requiredProperties = "file")
  public record AddedAnswer(UUID file) {}

  /**
   * @param number from 1 on
   * @param checksum SHA-256 of its content, as 64 signs from 0 to 9 and a to f
   */
  @Schema(requiredProperties = {"number", "checksum"})
  public record PartRequest(Integer number, String checksum) {}

  /**
   * @param parts those that were begun, of the file that was chosen again
   * @param replaces as for a new file
   */
  @Schema(requiredProperties = "parts")
  public record ContinueRequest(List<PartRequest> parts, UUID replaces) {}

  /**
   * @param whole whether everything has arrived already
   * @param arrived the parts that needn't be sent again. Each of them was compared
   */
  @Schema(
      name = "ContinuedFile",
      requiredProperties = {"whole", "arrived"})
  public record ContinuedAnswer(boolean whole, List<Integer> arrived) {}

  /**
   * @param address a secret, for this part alone. It ends after a few minutes
   */
  @Schema(name = "PartAddress", requiredProperties = "address")
  public record PartAnswer(String address) {

    @Override
    public String toString() {
      return "PartAnswer";
    }
  }

  /**
   * @param theirs whether it is about the patient
   * @param name of whoever says so. Only needed for a yes after the files were sent
   */
  @Schema(requiredProperties = {"theirs"})
  public record ConfirmRequest(Boolean theirs, String name) {

    /** As above. */
    @Override
    public String toString() {
      return "ConfirmRequest " + theirs;
    }
  }

  /**
   * @param sentAt when the files were sent that the page shows
   */
  @Schema(requiredProperties = {"sentAt"})
  public record CancelRequest(Instant sentAt) {}

  /**
   * @param press as above
   * @param files all that the page shows
   * @param confirmedFiles those of them that the page shows as confirmed. Whoever sends them says
   *     with their name that these are about the patient
   * @param name of whoever sends them
   * @param kind left out only for a missing file that is added later. What is added to a whole
   *     record leaves it whole, and nobody is asked
   */
  @Schema(requiredProperties = {"press", "files", "confirmedFiles", "name"})
  public record SendRequest(
      UUID press, List<UUID> files, List<UUID> confirmedFiles, String name, DeliveryKind kind) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "SendRequest " + press;
    }
  }

  /** Where a file is. */
  public enum FileState {
    UPLOADING,
    /** It has arrived whole. Whether anything is wrong with it, nobody knows yet. */
    CHECKING,
    /** It is safe, and somebody must say whose it is. */
    QUESTION,
    /** Somebody said that it is about the patient, whose name the comparison hadn't found. */
    CONFIRMED,
    /** No virus was found, and our own check is content. */
    PASSED;

    private static FileState of(Upload.Shown file) {
      if (file.isConfirmed()) {
        return CONFIRMED;
      }
      return switch (file.state()) {
        case UPLOADING -> UPLOADING;
        // Never shown as passed before everything has passed.
        case SCANNING, CHECKING, LOCKED, REMOVING -> CHECKING;
        case NEEDS_CONFIRMATION -> QUESTION;
        case CLEARED, PASSED -> PASSED;
      };
    }
  }

  /**
   * A file that wasn't accepted. It is deleted, and only this is left of it.
   *
   * @param name left out for one about somebody else that was sent without it
   * @param size in bytes
   * @param inner the name of the file in it that is the reason. Left out when it is the file itself
   * @param leftOut whether the others are sent without it
   */
  @Schema(
      name = "RefusedFile",
      requiredProperties = {"id", "size", "why", "leftOut"})
  public record RefusedAnswer(
      UUID id, String name, long size, RefusedWhy why, String inner, boolean leftOut) {

    private static RefusedAnswer of(RefusedFiles.Shown file) {
      return new RefusedAnswer(
          file.id(), file.name(), file.size(), file.why(), file.inner(), file.isLeftOut());
    }

    /** As above. */
    @Override
    public String toString() {
      return "RefusedAnswer " + id;
    }
  }

  /**
   * @param size in bytes
   * @param modified in milliseconds since 1970
   * @param partSize in bytes, of each part but the last
   * @param compared what came of comparing it with the patient. Left out until its check ended. It
   *     never says what was found
   * @param begun the parts whose checksums must fit when somebody chooses the file again
   * @param late whether its check takes longer than usual
   */
  @Schema(
      name = "UploadedFile",
      requiredProperties = {"id", "name", "size", "modified", "partSize", "state", "begun", "late"})
  public record FileAnswer(
      UUID id,
      String name,
      long size,
      long modified,
      int partSize,
      FileState state,
      Compared compared,
      List<Integer> begun,
      boolean late) {

    private static FileAnswer of(Upload.Shown file, boolean isLate) {
      return new FileAnswer(
          file.id(),
          file.name(),
          file.size(),
          file.modified(),
          file.partSize(),
          FileState.of(file),
          file.compared(),
          file.begun(),
          isLate);
    }

    /** As above. */
    @Override
    public String toString() {
      return "FileAnswer " + id;
    }
  }

  /**
   * @param size in bytes, of all files together
   * @param endings of the names, without the dot
   * @param partSize in bytes, of each part of a new file but the last
   * @param unsentHours after so many hours, a new file is deleted unless somebody sent it
   */
  @Schema(
      name = "UploadLimits",
      requiredProperties = {"size", "files", "endings", "partSize", "unsentHours"})
  public record LimitsAnswer(
      long size, int files, List<String> endings, int partSize, int unsentHours) {

    public static LimitsAnswer of(IncomingFiles.Limits limits) {
      return new LimitsAnswer(
          limits.size(), limits.files(), limits.endings(), limits.partSize(), limits.unsentHours());
    }
  }

  @Schema(
      name = "SentRecords",
      requiredProperties = {"at", "name", "kind"})
  public record SentAnswer(Instant at, String name, DeliveryKind kind) {

    /** As above. */
    @Override
    public String toString() {
      return "SentAnswer " + kind;
    }
  }

  /**
   * @param size in bytes
   * @param at when it was sent
   */
  @Schema(
      name = "SentFile",
      requiredProperties = {"name", "size", "at"})
  public record SentFileAnswer(String name, long size, Instant at) {

    /** As above. */
    @Override
    public String toString() {
      return "SentFileAnswer " + at;
    }
  }

  /** A file that the record arrived without. It is deleted. */
  @Schema(
      name = "MissingFile",
      requiredProperties = {"size", "why"})
  public record MissingFileAnswer(String name, long size, RefusedWhy why, String inner) {

    /** As above. */
    @Override
    public String toString() {
      return "MissingFileAnswer " + why;
    }
  }

  /**
   * What the practice has already, and what it has not. Only for reading: nothing here can be
   * opened, changed or named to another call.
   *
   * @param until the last day for it, at the practice
   * @param patientName as the practice wrote it
   * @param patientBirthDate the same
   */
  @Schema(
      name = "AddingMissingFile",
      requiredProperties = {"until", "sent", "missing", "full"})
  public record AddingAnswer(
      LocalDate until,
      Instant untilAt,
      List<SentFileAnswer> sent,
      List<MissingFileAnswer> missing,
      boolean full,
      String patientName,
      String previousName,
      LocalDate patientBirthDate) {

    private static AddingAnswer of(ShownDelivery.Adding adding) {
      if (adding == null) {
        return null;
      }
      var patient = adding.patient();
      return new AddingAnswer(
          adding.until().day(),
          adding.until().at(),
          adding.sent().stream()
              .map(file -> new SentFileAnswer(file.name(), file.size(), file.at()))
              .toList(),
          adding.leftOut().stream()
              .map(
                  file -> new MissingFileAnswer(file.name(), file.size(), file.why(), file.inner()))
              .toList(),
          adding.isFull(),
          patient == null ? null : patient.name(),
          patient == null ? null : patient.previous(),
          patient == null ? null : patient.birth());
    }

    /** As above. */
    @Override
    public String toString() {
      return "AddingAnswer until " + until;
    }
  }

  /**
   * @param open whether files can be added, removed and sent now
   * @param timeOver whether the time for the Request is over. Then only what is there can be
   *     finished, until "keptUntil", and no file can be added or replaced
   * @param refused those that weren't accepted. None of them is one of the files
   * @param sent left out while nothing is sent
   * @param returned why they were sent before and aren't any more. Left out until that happens, and
   *     when they are sent again
   * @param answerBy until when somebody can answer about the files that were refused or that have a
   *     question. After that, all files are deleted. Left out unless something is sent and asked.
   *     It can still get later
   * @param keptUntil when the first of the files is deleted unless somebody sends them. Left out
   *     when there is none, or when they are sent
   * @param adding left out unless the record arrived without one of its files, and the link is only
   *     for adding it
   */
  @Schema(
      name = "UploadedFiles",
      requiredProperties = {"open", "timeOver", "files", "refused", "limits"})
  public record FilesAnswer(
      boolean open,
      boolean timeOver,
      List<FileAnswer> files,
      List<RefusedAnswer> refused,
      SentAnswer sent,
      ReturnedWhy returned,
      Instant answerBy,
      Instant keptUntil,
      LimitsAnswer limits,
      AddingAnswer adding) {

    private static FilesAnswer of(ShownDelivery delivery) {
      var sent = delivery.sent();
      return new FilesAnswer(
          delivery.isOpen(),
          delivery.isFinishing(),
          delivery.files().stream()
              .map(file -> FileAnswer.of(file, delivery.late().contains(file.id())))
              .toList(),
          delivery.refused().stream().map(RefusedAnswer::of).toList(),
          sent == null ? null : new SentAnswer(sent.at(), sent.senderName(), sent.kind()),
          delivery.returned(),
          delivery.answerBy(),
          delivery.keptUntil(),
          LimitsAnswer.of(delivery.limits()),
          AddingAnswer.of(delivery.adding()));
    }
  }

  /**
   * A {@link Problem} with what the page says about it.
   *
   * @param why only for "file-refused"
   * @param nextAt from when on it can go on. Only for "upload-limit"
   * @param parts those that must be sent. Only for "parts-missing"
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record UploadProblem(
      String type,
      int status,
      String code,
      AddedFile.Why why,
      Instant nextAt,
      List<Integer> parts) {}

  private final Deliveries deliveries;
  private final CurrentLinkVisitor visitor;

  UploadResource(Deliveries deliveries, CurrentLinkVisitor visitor) {
    this.deliveries = deliveries;
    this.visitor = visitor;
  }

  /** It doesn't count as activity, because the page also asks by itself. */
  @POST
  @Path("{link}/files")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_UPLOADS, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description =
          "The files so far, or what was sent. It is the same for everybody who has this Request open",
      content = @Content(schema = @Schema(implementation = FilesAnswer.class)))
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
      description = "uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response seeFiles(@PathParam("link") UUID link) {
    return answer(deliveries.see(by()));
  }

  @POST
  @Path("{link}/files/add")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.UPLOAD_FILE, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description =
          "It is written down, and can be sent part by part. A repeat gives the same file",
      content = @Content(schema = @Schema(implementation = AddedAnswer.class)))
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
      description =
          "not-found, for what is no ID, or when this press added a file that was removed since",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "files-closed, when the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "file-refused, and why. Other files can still be added",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "upload-limit, and when a file of this size can be added. Those that are there can still be sent",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. The page tries again",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response addFile(@PathParam("link") UUID link, AddFileRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var file =
        new NewUpload(
            ProblemException.unlessPresent(asked.press()),
            ProblemException.unlessPresent(asked.name()),
            ProblemException.unlessPresent(asked.size()),
            ProblemException.unlessPresent(asked.modified()));
    return answer(deliveries.add(by(), file, asked.replaces()));
  }

  /** For a file that somebody chose again, after its upload had stopped. */
  @POST
  @Path("{link}/files/{file}/continue")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.UPLOAD_FILE, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "No part that was compared differs, so it goes on",
      content = @Content(schema = @Schema(implementation = ContinuedAnswer.class)))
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
      description = "not-found, for a file that isn't one of this Request, or that was removed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "file-changed, when a part has another content than before, files-closed, when the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or the store doesn't answer. The page tries again",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response continueFile(
      @PathParam("link") UUID link, @PathParam("file") UUID file, ContinueRequest request) {
    var parts = ProblemException.unlessPresent(ProblemException.unlessPresent(request).parts());
    return answer(deliveries.goOn(by(), file, checksums(parts), request.replaces()));
  }

  /** The address is an answer and never a redirect, so it is in no history of a browser. */
  @POST
  @Path("{link}/files/{file}/part")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.UPLOAD_FILE, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "Where to send this part, with exactly this content",
      content = @Content(schema = @Schema(implementation = PartAnswer.class)))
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
      description = "not-found, for a file that isn't one of this Request, or that was removed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "file-changed, when this part had another content before, file-stuck, when its parts were sent too often, files-closed, when the Request went on or the file is whole, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or the store doesn't answer. The page tries again",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response addressOfPart(
      @PathParam("link") UUID link, @PathParam("file") UUID file, PartRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var number = ProblemException.unlessPresent(asked.number());
    return answer(deliveries.sign(by(), file, number, checksum(asked.checksum())));
  }

  /** Only the store knows whether everything has arrived, so it is asked. */
  @POST
  @Path("{link}/files/{file}/finish")
  @Access(action = Action.UPLOAD_FILE, signIn = SignIn.LINK_VISITOR)
  @APIResponse(responseCode = "204", description = "All of it has arrived, now or before")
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
      description = "not-found, for a file that isn't one of this Request, or that was removed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "parts-missing, and which ones, files-closed, when the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or the store doesn't answer. The page tries again",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response finishFile(@PathParam("link") UUID link, @PathParam("file") UUID file) {
    return answer(deliveries.finish(by(), file));
  }

  /** Nothing of it is there any more, so this changes only what is sent, or what was. */
  @POST
  @Path("{link}/files/{file}/leave-out")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.LEAVE_OUT_UPLOAD, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description =
          "The others can be sent without it, or go on when they were sent, now or since before",
      content = @Content(schema = @Schema(implementation = FilesAnswer.class)))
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
      description =
          "not-found, for what wasn't one of the files of this Request in the last day, or wasn't refused",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "last-file, when no other file would be left to send, files-closed, when the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response leaveOutFile(@PathParam("link") UUID link, @PathParam("file") UUID file) {
    return answer(deliveries.leaveOut(by(), file));
  }

  /** After they were sent, and only while something is asked about them. */
  @POST
  @Path("{link}/files/take-back")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.TAKE_BACK_UPLOADS, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description =
          "How it is now. The files can be changed and sent again, unless nothing is asked any more",
      content = @Content(schema = @Schema(implementation = FilesAnswer.class)))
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
      description =
          "files-closed, when the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response takeBack(@PathParam("link") UUID link) {
    return answer(deliveries.takeBack(by()));
  }

  /** Only for a file with a question. The first answer counts, whoever gives it. */
  @POST
  @Path("{link}/files/{file}/confirm")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONFIRM_FILE, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "How it is now. A repeat of the same answer changes nothing",
      content = @Content(schema = @Schema(implementation = FilesAnswer.class)))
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
      description =
          "not-found, for a file that isn't one of this Request, or that nobody is or was asked about",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "file-answered, when somebody gave the other answer before, files-closed, when the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "422",
      description =
          "name-missing or name-too-long, only for a yes after the files were sent. Nothing was kept",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response confirmFile(
      @PathParam("link") UUID link, @PathParam("file") UUID file, ConfirmRequest request) {
    var asked = ProblemException.unlessPresent(request);
    return answer(
        deliveries.confirm(
            by(), file, ProblemException.unlessPresent(asked.theirs()), asked.name()));
  }

  /** Takes a yes back, before it is sent. */
  @POST
  @Path("{link}/files/{file}/ask-again")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONFIRM_FILE, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "How it is now. The question is open, now or since before",
      content = @Content(schema = @Schema(implementation = FilesAnswer.class)))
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
      description =
          "not-found, for a file that isn't one of this Request, or that nobody was asked about",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "files-closed, when the files were sent or the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response askAgain(@PathParam("link") UUID link, @PathParam("file") UUID file) {
    return answer(deliveries.askAgain(by(), file));
  }

  /** What was sent isn't sent any more. The files and the answers about them stay. */
  @POST
  @Path("{link}/files/cancel")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.TAKE_BACK_UPLOADS, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description =
          "How it is now. Nothing changes when they were sent at another moment than the page showed",
      content = @Content(schema = @Schema(implementation = FilesAnswer.class)))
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
      description =
          "files-closed, when the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response cancelSending(@PathParam("link") UUID link, CancelRequest request) {
    return answer(
        deliveries.cancel(
            by(),
            ProblemException.unlessPresent(ProblemException.unlessPresent(request).sentAt())));
  }

  @POST
  @Path("{link}/files/{file}/remove")
  @Access(action = Action.REMOVE_UPLOAD, signIn = SignIn.LINK_VISITOR)
  @APIResponse(responseCode = "204", description = "It is given up, now or before")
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
      description = "not-found, for a file that isn't one of this Request, or that was removed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "last-file, when this is the only file that was sent, files-closed, when the Request went on, or uploads-off, when nobody can send files here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response removeFile(@PathParam("link") UUID link, @PathParam("file") UUID file) {
    return answer(deliveries.remove(by(), file));
  }

  @POST
  @Path("{link}/send")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEND_RECORDS, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description =
          "They are sent, now or by this press before. When this press was stopped or taken back since, nothing is sent, and the files are open",
      content = @Content(schema = @Schema(implementation = FilesAnswer.class)))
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
      description =
          "files-refused, when one wasn't accepted and is neither replaced nor left out, files-waiting, when nobody has said yet whose one of them is, files-changed, when the page showed other files than there are or others as confirmed, files-not-ready, when one hasn't arrived yet, files-closed, when the Request went on, or uploads-off, when nobody can send files here yet. Nothing was sent",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "name-missing or name-too-long. Nothing was sent",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "upload-limit, when this Request was sent too often within a day, and when it can be sent again. Nothing was sent",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response sendRecords(@PathParam("link") UUID link, SendRequest request) {
    var asked = ProblemException.unlessPresent(request);
    var files = ProblemException.unlessPresent(asked.files());
    files.forEach(ProblemException::unlessPresent);
    var confirmed = ProblemException.unlessPresent(asked.confirmedFiles());
    confirmed.forEach(ProblemException::unlessPresent);
    return answer(
        deliveries.send(
            by(),
            ProblemException.unlessPresent(asked.press()),
            files,
            confirmed,
            ProblemException.unlessPresent(asked.name()),
            asked.kind()));
  }

  private Visitor by() {
    return new Visitor(visitor.visit(), visitor.token());
  }

  public static Map<Integer, byte[]> checksums(List<PartRequest> parts) {
    if (parts.size() > MOST_PARTS) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    var found = new TreeMap<Integer, byte[]>();
    for (var part : parts) {
      var number = ProblemException.unlessPresent(ProblemException.unlessPresent(part).number());
      found.put(number, checksum(part.checksum()));
    }
    return found;
  }

  public static byte[] checksum(String typed) {
    var text = ProblemException.unlessPresent(typed);
    if (text.length() == 2 * CHECKSUM_LENGTH) {
      try {
        return HexFormat.of().parseHex(text);
      } catch (IllegalArgumentException _) {
        // It is no checksum, as below.
      }
    }
    throw new ProblemException(ProblemCode.BAD_REQUEST);
  }

  /** Also for what Staff send. */
  public static Response answer(UploadResult result) {
    return switch (result) {
      case UploadResult.Shown(var delivery) -> Response.ok(FilesAnswer.of(delivery)).build();
      case UploadResult.Added(var file) -> Response.ok(new AddedAnswer(file)).build();
      case UploadResult.Continued(var isWhole, var arrived) ->
          Response.ok(new ContinuedAnswer(isWhole, arrived)).build();
      case UploadResult.Signed(var address) -> Response.ok(new PartAnswer(address)).build();
      case UploadResult.Done() -> Response.noContent().build();
      case UploadResult.NotOpen() -> throw new ProblemException(ProblemCode.NOT_SIGNED_IN);
      case UploadResult.NoSuchFile() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case UploadResult.Off() -> problem(ProblemCode.UPLOADS_OFF, null, null, null);
      case UploadResult.Closed() -> problem(ProblemCode.FILES_CLOSED, null, null, null);
      case UploadResult.Refused(var why) -> problem(ProblemCode.FILE_REFUSED, why, null, null);
      case UploadResult.Limit(var nextAt) -> problem(ProblemCode.UPLOAD_LIMIT, null, nextAt, null);
      case UploadResult.TooOften() -> problem(ProblemCode.FILE_STUCK, null, null, null);
      case UploadResult.OtherFile() -> problem(ProblemCode.FILE_CHANGED, null, null, null);
      case UploadResult.PartsMissing(var numbers) ->
          problem(ProblemCode.PARTS_MISSING, null, null, numbers);
      case UploadResult.FilesChanged() -> problem(ProblemCode.FILES_CHANGED, null, null, null);
      case UploadResult.FilesRefused() -> problem(ProblemCode.FILES_REFUSED, null, null, null);
      case UploadResult.FilesWaiting() -> problem(ProblemCode.FILES_WAITING, null, null, null);
      case UploadResult.Answered() -> problem(ProblemCode.FILE_ANSWERED, null, null, null);
      case UploadResult.LastFile() -> problem(ProblemCode.LAST_FILE, null, null, null);
      case UploadResult.NotReady() -> problem(ProblemCode.FILES_NOT_READY, null, null, null);
      case UploadResult.NameMissing() -> problem(ProblemCode.NAME_MISSING, null, null, null);
      case UploadResult.KindMissing() -> throw new ProblemException(ProblemCode.BAD_REQUEST);
      case UploadResult.NameTooLong() -> problem(ProblemCode.NAME_TOO_LONG, null, null, null);
    };
  }

  private static Response problem(
      ProblemCode problem, AddedFile.Why why, Instant nextAt, List<Integer> parts) {
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(
            new UploadProblem("about:blank", problem.status(), problem.code(), why, nextAt, parts))
        .build();
  }
}
