package com.filesacross.server.visitor;

import com.filesacross.core.gate.Action;
import com.filesacross.core.invitations.InvitationAnswers.Wording;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.LinkCookies;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.Invitations;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The question on the page after a release whether its reader wants to hear of FilesAcross (D-26,
 * open). Nothing is ever sent for it yet. It stands alone, so that it can go without touching
 * anything else.
 */
@Path("/api/visitor/links")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class InvitationResource {

  private final Invitations invitations;

  InvitationResource(Invitations invitations) {
    this.invitations = invitations;
  }

  /** A "No thanks" is never sent, because nothing is kept of it. */
  public enum InvitationAnswer {
    YES
  }

  /**
   * @param wording which words the page showed
   */
  @Schema(requiredProperties = {"answer", "wording"})
  public record AnswerInvitationRequest(InvitationAnswer answer, Wording wording) {}

  /** The same browser as for {@link ReleaseResource}. The address is the one of the request. */
  @POST
  @Path("{link}/invitation")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ANSWER_INVITATION, signIn = SignIn.RELEASED_LINK_VISITOR)
  @APIResponse(responseCode = "204", description = "It is kept. A second one changes nothing")
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, for everybody who doesn't hear of the release either, and when the address isn't usable any more. Trying again doesn't help",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public void answerInvitation(
      @PathParam("link") UUID link, AnswerInvitationRequest request, @Context HttpHeaders headers) {
    ProblemException.unlessPresent(ProblemException.unlessPresent(request).answer());
    var wording = ProblemException.unlessPresent(request.wording());
    if (!invitations.sayYes(link, new LinkCookies(headers.getCookies()).visit(link), wording)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
