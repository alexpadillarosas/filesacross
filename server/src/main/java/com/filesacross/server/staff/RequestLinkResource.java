package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.LinkExtensions;
import com.filesacross.transfers.requests.RequestLinks;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.MediaType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** What Staff do about the link that the Old Practice got. */
@Path("/api/staff/practices/{practice}/requests/{request}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestLinkResource {

  /**
   * @param pressedBy the email of whoever pressed the button, as the session said it. An old page
   *     can belong to somebody else
   * @param lockedAt as the page showed it, so that it never undoes a later lock
   */
  @Schema(requiredProperties = {"pressedBy", "lockedAt"})
  public record LinkToUnlock(String pressedBy, Instant lockedAt) {}

  /**
   * @param pressedBy as above
   * @param moves as the page showed it, so that an older page changes nothing
   * @param until the day that the page offered, which the person has read
   */
  @Schema(requiredProperties = {"pressedBy", "moves", "until"})
  public record LinkToExtend(String pressedBy, Integer moves, LocalDate until) {}

  private final RequestLinks links;
  private final LinkExtensions extensions;
  private final CurrentCaller caller;

  RequestLinkResource(RequestLinks links, LinkExtensions extensions, CurrentCaller caller) {
    this.links = links;
    this.extensions = extensions;
    this.caller = caller;
  }

  /** The Old Practice can use its link again, with a new code. Nothing that was open comes back. */
  @POST
  @Path("unlock")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.UNLOCK_LINK, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It isn't locked, now or since before")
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
          "request-changed when it was locked again since the page was shown, or there is no such link any more. Nothing was changed",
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
  public void unlockLink(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      LinkToUnlock question) {
    var asked = ProblemException.unlessPresent(question);
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(asked.pressedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var lockedAt = ProblemException.unlessPresent(asked.lockedAt());
    switch (links.unlock(caller.scope(), caller.signedIn(), request, lockedAt)) {
      case DONE -> {}
      case NOT_FOUND -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case CHANGED -> throw new ProblemException(ProblemCode.REQUEST_CHANGED);
    }
  }

  /**
   * The same link works for longer, for everybody who has it. Pressed twice, it counts once. At its
   * longest life, the way on is to close the Request, open it again and send it again.
   */
  @POST
  @Path("extend")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.EXTEND_LINK, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It works until that day, now or since before")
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
          "request-changed when its end or the offered day is another one than the page showed, or the Request isn't waiting for an answer. request-ended when it ended. link-ended when nobody can use the link any more, also while the Old Practice still finishes. link-longest when it works as long as one link can. Nothing was changed",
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
  public void extendLink(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      LinkToExtend question) {
    var asked = ProblemException.unlessPresent(question);
    if (!caller.belongsTo(practice)
        || !caller.session().email().equals(ProblemException.unlessPresent(asked.pressedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var moves = ProblemException.unlessPresent(asked.moves());
    var until = ProblemException.unlessPresent(asked.until());
    switch (extensions.extend(caller.scope(), caller.signedIn(), request, moves, until)) {
      case DONE -> {}
      case NOT_FOUND -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case ENDED -> throw new ProblemException(ProblemCode.REQUEST_ENDED);
      case CHANGED -> throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case LINK_ENDED -> throw new ProblemException(ProblemCode.LINK_ENDED);
      case LONGEST -> throw new ProblemException(ProblemCode.LINK_LONGEST);
    }
  }
}
