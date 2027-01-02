package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Role;
import com.filesacross.core.invitations.Invitations;
import com.filesacross.core.people.SignInResets;
import com.filesacross.core.people.Team;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.InvitationResource.SendAgainRequest;
import com.filesacross.server.staff.PracticeResource.PersonAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The people of a practice, for its own Practice Admin, and for the Super Admin who acts in it. The
 * practice in the path must be the one of the session, so a page that was opened for another one
 * can't change this one.
 */
@Path("/api/staff/practices/{practice}/team")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class TeamResource {

  /** The roles that somebody of a practice can have. */
  public enum TeamRole {
    PRACTICE_ADMIN(Role.PRACTICE_ADMIN),
    STAFF(Role.STAFF);

    private final Role role;

    TeamRole(Role role) {
      this.role = role;
    }
  }

  /**
   * @param you the ID of the person who asks. The Super Admin isn't one of the people
   */
  @Schema(
      name = "Team",
      requiredProperties = {"you", "people"})
  public record TeamAnswer(UUID you, List<PersonAnswer> people) {}

  /**
   * @param form made once for each form that is opened, so that sending it again invites nobody
   *     twice
   */
  @Schema(requiredProperties = {"form", "name", "email"})
  public record TeamInvitationRequest(UUID form, String name, String email, TeamRole role) {}

  @Schema(requiredProperties = {"role"})
  public record RoleRequest(TeamRole role) {}

  private final Team team;
  private final Invitations invitations;
  private final SignInResets resets;
  private final CurrentCaller caller;

  TeamResource(Team team, Invitations invitations, SignInResets resets, CurrentCaller caller) {
    this.team = team;
    this.invitations = invitations;
    this.resets = resets;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.LIST_OWN_PEOPLE, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "Everybody who belongs to the practice, and every open invitation, by name",
      content = @Content(schema = @Schema(implementation = TeamAnswer.class)))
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
      description = "not-found, also for what belongs to another practice",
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
  public TeamAnswer listTeam(@PathParam("practice") UUID practice) {
    onlyOwn(practice);
    return new TeamAnswer(
        caller.id(), invitations.people(caller.scope()).stream().map(PersonAnswer::of).toList());
  }

  @GET
  @Path("history")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_CHANGES_OF_PEOPLE, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "The newest 50 changes: who changed what, when, and the old and the new values",
      content = @Content(schema = @Schema(implementation = ChangesAnswer.class)))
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
      description = "not-found, also for a practice of others",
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
  public ChangesAnswer listTeamChanges(@PathParam("practice") UUID practice) {
    onlyOwn(practice);
    return ChangesAnswer.of(team.changes(caller.scope()));
  }

  @POST
  @Path("invitations")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.INVITE_TO_OWN_PRACTICE, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description =
          "The email with the link waits to be sent. Also when the same form was sent before",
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
      description = "not-allowed or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for what belongs to another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "email-taken, by a person or an open invitation of any practice, or form-used, when this form was sent before with other details",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "invitation-wrong, with everything that must be corrected. Nobody was invited",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = InvitationAnswer.WrongInvitationProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "invitation-limit, and nothing was sent or changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = InvitationAnswer.InvitationLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable, when this request sent nothing",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response inviteToTeam(
      @PathParam("practice") UUID practice, TeamInvitationRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    var form = ProblemException.unlessPresent(typed.form());
    var role = typed.role() == null ? null : typed.role().role;
    return InvitationAnswer.of(
        invitations.invite(
            caller.scope(),
            caller.signedIn(),
            new Invitations.NewInvitation(form, typed.name(), typed.email(), role)));
  }

  @POST
  @Path("invitations/{invitation}/send-again")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEND_OWN_INVITATION_AGAIN, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description =
          "An email with a new link waits to be sent. The link before stopped working. Also when the same request was sent before",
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
      description = "not-allowed or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for what belongs to another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "email-taken, invitation-ended, when the person joined or it was cancelled, or form-used, when it was sent to another address since",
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
      description = "invitation-limit, and nothing was sent or changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = InvitationAnswer.InvitationLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable, when this request sent nothing",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response sendTeamInvitationAgain(
      @PathParam("practice") UUID practice,
      @PathParam("invitation") UUID invitation,
      SendAgainRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    var timesSent = ProblemException.unlessPresent(typed.timesSent());
    return InvitationAnswer.of(
        invitations.sendAgain(
            caller.scope(), caller.signedIn(), invitation, typed.email(), timesSent));
  }

  @DELETE
  @Path("invitations/{invitation}")
  @Access(action = Action.CANCEL_OWN_INVITATION, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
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
      description = "not-allowed or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for what belongs to another practice",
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
  public void cancelTeamInvitation(
      @PathParam("practice") UUID practice, @PathParam("invitation") UUID invitation) {
    onlyOwn(practice);
    InvitationAnswer.check(invitations.cancel(caller.scope(), caller.signedIn(), invitation));
  }

  @POST
  @Path("people/{person}/role")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_ROLE, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "204",
      description =
          "It counts from the next request of the person. Also when the person had this role before")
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
      description = "not-found, also for what belongs to another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "last-practice-admin, or reset-open, when Staff who were reset haven't set up the sign-in again. Nothing was changed",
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
  public void changeRole(
      @PathParam("practice") UUID practice, @PathParam("person") UUID person, RoleRequest request) {
    onlyOwn(practice);
    var wanted = ProblemException.unlessPresent(ProblemException.unlessPresent(request).role());
    check(team.changeRole(caller.scope(), caller.signedIn(), person, wanted.role));
  }

  /** The account holder gets the link, and nobody else. */
  @POST
  @Path("people/{person}/reset")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.RESET_STAFF, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description =
          "Everything that the person could sign in with has ended, and the email with the link waits to be sent. Also when somebody did the same since the page was shown",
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
      description =
          "not-allowed, also for a Practice Admin and for somebody who was one within the last 7 days, or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for what belongs to another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "address-hopeless, when the last email of this reset found no mailbox or was marked as spam, or, when FilesAcross acts in the practice, call-needed or number-not-checked, for a Practice Admin. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "reset-limit, and nothing was sent or changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = ResetAnswer.ResetLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable, when this request changed nothing",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response resetStaff(
      @PathParam("practice") UUID practice,
      @PathParam("person") UUID person,
      ResetAnswer.ResetRequest request) {
    onlyOwn(practice);
    return ResetAnswer.of(
        resets.reset(caller.scope(), caller.signedIn(), person, ResetAnswer.seen(request)));
  }

  @DELETE
  @Path("people/{person}")
  @Access(action = Action.REMOVE_PERSON, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "204",
      description =
          "The person can't sign in any more, and every session has ended. Also when the person was removed before")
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
      description = "not-found, also for what belongs to another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "last-practice-admin. Nothing was changed",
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
  public void removePerson(@PathParam("practice") UUID practice, @PathParam("person") UUID person) {
    onlyOwn(practice);
    check(team.remove(caller.scope(), caller.signedIn(), person));
  }

  private static void check(Team.Result result) {
    switch (result) {
      case DONE -> {
        // nothing to say
      }
      case NOT_FOUND -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case LAST_PRACTICE_ADMIN -> throw new ProblemException(ProblemCode.LAST_PRACTICE_ADMIN);
      case RESET_OPEN -> throw new ProblemException(ProblemCode.RESET_OPEN);
    }
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
