package com.filesacross.server.staff;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.details.PracticeDetails;
import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.Palette;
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
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * What a practice says about itself, for its Practice Admin, and for the Super Admin who acts in
 * it.
 */
@Path("/api/staff/practices/{practice}/details")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PracticeDetailsResource {

  /**
   * Everything that is on the page. What is missing or empty is stored as not filled in yet.
   *
   * @param version as the page showed it
   * @param timeZone the usual one of the state is taken when it is missing
   * @param palette of the staff screens, for its people who never chose one. When it is missing,
   *     the stored one stays, because an old page doesn't know of it
   * @param noPalette the practice chooses none, or no longer
   */
  @Schema(requiredProperties = {"version", "name"})
  public record DetailsRequest(
      Integer version,
      String name,
      String phone,
      String software,
      String colour,
      AustralianState state,
      @Schema(
              enumeration = {
                "Australia/Sydney",
                "Australia/Melbourne",
                "Australia/Brisbane",
                "Australia/Lindeman",
                "Australia/Adelaide",
                "Australia/Broken_Hill",
                "Australia/Darwin",
                "Australia/Perth",
                "Australia/Eucla",
                "Australia/Hobart",
                "Australia/Lord_Howe",
                "Pacific/Norfolk",
                "Indian/Christmas",
                "Indian/Cocos"
              })
          String timeZone,
      Palette palette,
      Boolean noPalette) {}

  private final PracticeDetails details;
  private final CurrentCaller caller;

  PracticeDetailsResource(PracticeDetails details, CurrentCaller caller) {
    this.details = details;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_PRACTICE_DETAILS, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "The details, with what is still missing",
      content = @Content(schema = @Schema(implementation = DetailsAnswer.class)))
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
  public DetailsAnswer getPracticeDetails(@PathParam("practice") UUID practice) {
    return details
        .find(caller.scope(), practice)
        .map(DetailsAnswer::of)
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  @GET
  @Path("history")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_CHANGES_OF_DETAILS, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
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
  public ChangesAnswer listDetailsChanges(@PathParam("practice") UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return ChangesAnswer.of(details.changes(caller.scope()));
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_PRACTICE_DETAILS, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "Saved, also when the same was saved before",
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
      description = "not-found, also for a practice of others",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "details-changed, when somebody saved other details since the page was loaded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "details-wrong, with everything that must be corrected. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = DetailsAnswer.WrongDetailsProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response savePracticeDetails(
      @PathParam("practice") UUID practice, DetailsRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    var version = ProblemException.unlessPresent(typed.version());
    return DetailsAnswer.answer(
        details.save(
            caller.scope(),
            caller.signedIn(),
            practice,
            new PracticeDetails.Typed(
                version,
                typed.name(),
                typed.phone(),
                typed.software(),
                typed.colour(),
                typed.state(),
                typed.timeZone(),
                typed.palette() == null && !Boolean.TRUE.equals(typed.noPalette()),
                typed.palette())));
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
