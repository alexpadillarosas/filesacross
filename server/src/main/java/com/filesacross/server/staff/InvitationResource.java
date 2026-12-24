package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.invitations.Invitations;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.PracticeResource.PersonAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** One invitation that was sent before. Only for the Super Admin. */
@Path("/api/staff/invitations/{invitation}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class InvitationResource {

  /**
   * @param email the same address, or a corrected one
   * @param timesSent as the list of people said, so that a repeated request sends nothing more
   */
  @Schema(requiredProperties = {"email", "timesSent"})
  public record SendAgainRequest(String email, Integer timesSent) {}

  private final Invitations invitations;
  private final CurrentCaller caller;

  InvitationResource(Invitations invitations, CurrentCaller caller) {
    this.invitations = invitations;
    this.caller = caller;
  }

  @POST
  @Path("send-again")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEND_INVITATION_AGAIN, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "An email with a new link waits to be sent. The link before stopped working. Also when the"
              + " same request was sent before",
      content = @Content(schema = @Schema(implementation = PersonAnswer.class)))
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
      description = "not-allowed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "email-taken, by a person or an open invitation of any practice, invitation-ended, when the"
              + " person joined or it was cancelled, or form-used, when it was sent to another"
              + " address since",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "email-wrong",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable or temporarily-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public PersonAnswer sendInvitationAgain(
      @PathParam("invitation") UUID invitation, SendAgainRequest request) {
    var typed = ProblemException.unlessPresent(request);
    var timesSent = ProblemException.unlessPresent(typed.timesSent());
    return PracticeResource.answer(
        invitations.sendAgain(caller.id(), invitation, typed.email(), timesSent));
  }

  @DELETE
  @Access(action = Action.CANCEL_INVITATION, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "204",
      description = "The link doesn't work any more. Also when it was cancelled before")
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "invitation-ended, when the person has joined",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public void cancelInvitation(@PathParam("invitation") UUID invitation) {
    switch (invitations.cancel(caller.id(), invitation)) {
      case DONE -> {
        // nothing to say
      }
      case NOT_FOUND -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case JOINED -> throw new ProblemException(ProblemCode.INVITATION_ENDED);
    }
  }
}
