package com.filesacross.server.staff;

import com.filesacross.core.email.EmailState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Role;
import com.filesacross.core.invitations.Invitations;
import com.filesacross.core.practices.Practices;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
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

/** One practice: what its own people see of it, and its people as the Super Admin sees them. */
@Path("/api/staff/practices/{practice}")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PracticeResource {

  @Schema(requiredProperties = {"name", "check"})
  public record OwnPractice(String name, StandingAnswer check) {}

  /**
   * @param name missing for somebody who never gave one
   * @param emailState of an open invitation or reset. Missing when nothing is left of its email
   * @param timesSent of an invitation, or how many links after a reset the person ever got. To send
   *     back with the next one
   * @param resetNeedsCall whether only the Super Admin can reset this person, after a call: a
   *     Practice Admin, also one who was made Staff within the last 7 days
   */
  @Schema(
      name = "PersonOfPractice",
      requiredProperties = {"id", "email", "role", "state", "timesSent", "resetNeedsCall"})
  public record PersonAnswer(
      UUID id,
      String name,
      String email,
      Role role,
      Invitations.InvitationState state,
      EmailState emailState,
      int timesSent,
      boolean resetNeedsCall) {
    static PersonAnswer of(Invitations.Person person) {
      return new PersonAnswer(
          person.id(),
          person.name(),
          person.email(),
          person.role(),
          person.state(),
          person.emailState(),
          person.timesSent(),
          person.resetNeedsCall());
    }
  }

  @Schema(requiredProperties = {"practiceName", "people"})
  public record PeopleOfPractice(String practiceName, List<PersonAnswer> people) {}

  /**
   * @param form made once for each form that is opened, so that sending it again invites nobody
   *     twice
   */
  @Schema(requiredProperties = {"form", "name", "email"})
  public record NewInvitationRequest(UUID form, String name, String email) {}

  private final Practices practices;
  private final Invitations invitations;
  private final CurrentCaller caller;

  PracticeResource(Practices practices, Invitations invitations, CurrentCaller caller) {
    this.practices = practices;
    this.invitations = invitations;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_OWN_PRACTICE, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "The practice of the person who asks",
      content = @Content(schema = @Schema(implementation = OwnPractice.class)))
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
  public OwnPractice getOwnPractice(@PathParam("practice") UUID practice) {
    return practices
        .own(caller.scope(), practice)
        .map(own -> new OwnPractice(own.name(), StandingAnswer.of(own.standing())))
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  @GET
  @Path("people")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.LIST_PEOPLE_OF_PRACTICE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Everybody who joined, and every open invitation, by name",
      content = @Content(schema = @Schema(implementation = PeopleOfPractice.class)))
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
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public PeopleOfPractice listPeople(@PathParam("practice") UUID practice) {
    return invitations
        .people(practice)
        .map(found ->
            new PeopleOfPractice(
                found.practiceName(), found.people().stream().map(PersonAnswer::of).toList()))
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  @POST
  @Path("invitations")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.INVITE_PRACTICE_ADMIN, signIn = SignIn.SUPER_ADMIN)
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
          "email-taken, by a person or an open invitation of any practice, or form-used, when this"
              + " form was sent before with other details",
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
      responseCode = "503",
      description = "database-unavailable or temporarily-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response invitePracticeAdmin(
      @PathParam("practice") UUID practice, NewInvitationRequest request) {
    var typed = ProblemException.unlessPresent(request);
    var form = ProblemException.unlessPresent(typed.form());
    return InvitationAnswer.of(
        invitations.invite(
            caller.signedIn(),
            practice,
            new Invitations.NewInvitation(form, typed.name(), typed.email(), Role.PRACTICE_ADMIN)));
  }
}
