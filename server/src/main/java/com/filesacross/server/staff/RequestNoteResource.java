package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.RequestResource.OpenRequest;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.Note;
import com.filesacross.transfers.requests.NoteResult;
import com.filesacross.transfers.requests.Notes;
import com.filesacross.transfers.requests.NotesPart;
import com.filesacross.transfers.requests.Requests;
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
 * Notes on a Request, for the people of its practice only. Nothing changes one. The newest come
 * with the Request, from {@link RequestResource}.
 */
@Path("/api/staff/practices/{practice}/requests/{request}/notes")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestNoteResource {

  /**
   * One that is there.
   *
   * @param author the name of whoever wrote it, also of somebody who left. Left out without one
   * @param text can have several lines, and is never more than text
   */
  @Schema(
      name = "RequestNote",
      requiredProperties = {"id", "text", "at"})
  public record NoteAnswer(
      UUID id, String author, @Schema(maxLength = Notes.LONGEST) String text, Instant at) {

    static NoteAnswer of(Note note) {
      return new NoteAnswer(note.id(), note.author(), note.text(), note.at());
    }

    /** Never the text. */
    @Override
    public String toString() {
      return "NoteAnswer " + id;
    }
  }

  /**
   * @param notes the newest first
   * @param moreNotes whether there are some before these
   */
  @Schema(
      name = "EarlierNotes",
      requiredProperties = {"notes", "moreNotes"})
  public record NotesAnswer(List<NoteAnswer> notes, boolean moreNotes) {

    static NotesAnswer of(NotesPart part) {
      return new NotesAnswer(part.notes().stream().map(NoteAnswer::of).toList(), part.hasMore());
    }
  }

  /**
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param text as it was typed
   * @param press an ID made by the page before its first try, and the same with each repeat
   */
  @Schema(requiredProperties = {"pressedBy", "text", "press"})
  public record NewNote(String pressedBy, String text, UUID press) {

    /** Never the text. */
    @Override
    public String toString() {
      return "NewNote " + press;
    }
  }

  /**
   * @param pressedBy as above
   */
  @Schema(requiredProperties = {"pressedBy"})
  public record NoteToDelete(String pressedBy) {}

  /**
   * As for the older part of the History.
   *
   * @param before the last note that is there, to get the ones before it
   */
  @Schema(requiredProperties = {"page", "openedBy", "before"})
  public record EarlierNotesRequest(String page, String openedBy, UUID before) {}

  /** Why a note wasn't saved. */
  public enum WrongNote {
    MISSING,
    TOO_LONG
  }

  /**
   * A {@link Problem} that says what is wrong with the note, and never repeats it.
   *
   * @param most so many characters a note can have
   */
  @Schema(requiredProperties = {"type", "status", "code", "why", "most"})
  public record NoteProblem(String type, int status, String code, WrongNote why, int most) {}

  private static final String ABOUT = "about:blank";

  private final Notes notes;
  private final Requests requests;
  private final CurrentCaller caller;

  RequestNoteResource(Notes notes, Requests requests, CurrentCaller caller) {
    this.notes = notes;
    this.requests = requests;
    this.caller = caller;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.ADD_NOTE, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It is saved, now or by the same press before")
  @APIResponse(
      responseCode = "400",
      description = "bad-request, also for a press that came before with something else",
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
          "note-deleted, when the same press saved it before and it was deleted since. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "note-wrong. Nothing was changed, and what was typed is written nowhere",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = NoteProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "note-limit, when this Request got too many. Nothing was changed",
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
  public Response addNote(
      @PathParam("practice") UUID practice, @PathParam("request") UUID request, NewNote question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.pressedBy());
    return answer(
        notes.add(
            caller.scope(),
            caller.signedIn(),
            request,
            asked.text(),
            ProblemException.unlessPresent(asked.press())));
  }

  /** For good. */
  @POST
  @Path("{note}/delete")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.DELETE_NOTE, signIn = SignIn.PRACTICE_ADMIN)
  @APIResponse(responseCode = "204", description = "It is deleted, now or before")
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
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response deleteNote(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      @PathParam("note") UUID note,
      NoteToDelete question) {
    onlyBy(practice, ProblemException.unlessPresent(question).pressedBy());
    return answer(notes.delete(caller.scope(), caller.signedIn(), request, note));
  }

  /** For the page that is open. It is recorded too, when the page wasn't. */
  @POST
  @Path("earlier")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "The notes before one that the page has",
      content = @Content(schema = @Schema(implementation = NotesAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request, also for a note that never was on this Request",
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
      responseCode = "429",
      description = "opening-limit, when the person opened too many. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response earlierNotes(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      EarlierNotesRequest question) {
    var asked = ProblemException.unlessPresent(question);
    onlyBy(practice, asked.openedBy());
    return RequestResource.answer(
        requests.openNotes(
            caller.scope(),
            caller.signedIn(),
            request,
            OpenRequest.idOf(asked.page()),
            ProblemException.unlessPresent(asked.before())),
        NotesAnswer::of);
  }

  private static Response answer(NoteResult result) {
    return switch (result) {
      case NoteResult.Done() -> Response.noContent().build();
      case NoteResult.Missing() -> wrong(WrongNote.MISSING);
      case NoteResult.TooLong() -> wrong(WrongNote.TOO_LONG);
      case NoteResult.Limit(var nextAt) -> {
        var problem = ProblemCode.NOTE_LIMIT;
        yield problem(
            problem, new RequestLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
      }
      case NoteResult.DeletedMeanwhile() -> throw new ProblemException(ProblemCode.NOTE_DELETED);
      case NoteResult.OtherPress() -> throw new ProblemException(ProblemCode.BAD_REQUEST);
      case NoteResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
    };
  }

  private static Response wrong(WrongNote why) {
    var problem = ProblemCode.NOTE_WRONG;
    return problem(
        problem, new NoteProblem(ABOUT, problem.status(), problem.code(), why, Notes.LONGEST));
  }

  private static Response problem(ProblemCode problem, Object body) {
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(body).build();
  }

  private void onlyBy(UUID practice, String email) {
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(email))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
