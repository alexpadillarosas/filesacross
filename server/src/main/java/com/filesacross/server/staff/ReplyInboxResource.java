package com.filesacross.server.staff;

import com.filesacross.core.details.ReplyInboxes;
import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** The address for replies to a practice, for its Practice Admin. */
@Path("/api/staff/practices/{practice}/reply-inbox")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class ReplyInboxResource {

  /**
   * @param seen the ID of the Reply Inbox that the page showed: the one that waits for a code, or
   *     else the one in use. Missing when it showed none
   */
  @Schema(requiredProperties = "address")
  public record ReplyInboxRequest(String address, UUID seen) {}

  /**
   * @param codesSent as the page showed it, so that a repeated request sends nothing more
   */
  @Schema(requiredProperties = {"inbox", "codesSent"})
  public record AnotherCodeRequest(UUID inbox, Integer codesSent) {}

  @Schema(
      name = "InboxCodeRequest",
      requiredProperties = {"inbox", "code"})
  public record CodeRequest(UUID inbox, String code) {}

  /**
   * @param inbox the one that waits for its code
   */
  @Schema(requiredProperties = "inbox")
  public record WithdrawRequest(UUID inbox) {}

  private final ReplyInboxes inboxes;
  private final CurrentCaller caller;

  ReplyInboxResource(ReplyInboxes inboxes, CurrentCaller caller) {
    this.inboxes = inboxes;
    this.caller = caller;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_REPLY_INBOX, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description =
          "Saved, and a code waits to be emailed to it. The one before stays in use until then. With"
              + " the address in use, only a newer one is given up. Also when the same was saved"
              + " before",
      content = @Content(schema = @Schema(implementation = DetailsAnswer.class)))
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
      description = "not-allowed or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for something of others",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "details-changed, when somebody saved another address since the page was loaded, or"
              + " address-hopeless",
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
      responseCode = "429",
      description = "code-limit, and nothing was sent or changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = DetailsAnswer.CodeLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable or temporarily-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response saveReplyInbox(@PathParam("practice") UUID practice, ReplyInboxRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    return DetailsAnswer.answer(
        inboxes.save(caller.scope(), caller.signedIn(), practice, typed.seen(), typed.address()));
  }

  @POST
  @Path("another-code")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_REPLY_INBOX, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description =
          "Another code waits to be emailed. Also when the same request was sent before, or the"
              + " address is confirmed already",
      content = @Content(schema = @Schema(implementation = DetailsAnswer.class)))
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
      description = "not-allowed or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for something of others",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "details-changed, when the address was changed since, or address-hopeless",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "code-limit, and nothing was sent or changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = DetailsAnswer.CodeLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable or temporarily-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response sendAnotherCode(
      @PathParam("practice") UUID practice, AnotherCodeRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    var inbox = ProblemException.unlessPresent(typed.inbox());
    var codesSent = ProblemException.unlessPresent(typed.codesSent());
    return DetailsAnswer.answer(
        inboxes.sendAgain(caller.scope(), caller.signedIn(), practice, inbox, codesSent));
  }

  @POST
  @Path("confirm")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONFIRM_REPLY_INBOX, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "This Reply Inbox is in use now, or was confirmed before",
      content = @Content(schema = @Schema(implementation = DetailsAnswer.class)))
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
      description = "not-allowed or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for something of others",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "details-changed, when the address was changed since",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "wrong-code or code-too-old",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "too-many-tries: only another code helps",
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
  public Response confirmReplyInbox(@PathParam("practice") UUID practice, CodeRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    var inbox = ProblemException.unlessPresent(typed.inbox());
    return DetailsAnswer.answer(
        inboxes.confirm(caller.scope(), caller.signedIn(), practice, inbox, typed.code()));
  }

  @POST
  @Path("withdraw")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_REPLY_INBOX, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "It is given up, or was before. The one in use stays",
      content = @Content(schema = @Schema(implementation = DetailsAnswer.class)))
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
      description = "not-allowed or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for something of others",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "details-changed, when it was confirmed since",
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
  public Response withdrawReplyInbox(
      @PathParam("practice") UUID practice, WithdrawRequest request) {
    onlyOwn(practice);
    var inbox = ProblemException.unlessPresent(ProblemException.unlessPresent(request).inbox());
    return DetailsAnswer.answer(
        inboxes.withdraw(caller.scope(), caller.signedIn(), practice, inbox));
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
