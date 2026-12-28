package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.help.PracticeHelps;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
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

/**
 * The Super Admin begins to act in a practice. This is the only request about it that names the
 * practice.
 */
@Path("/api/staff/practices/{practice}/help")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PracticeHelpStartResource {

  /**
   * @param entry for the header of every later request of the same tab. It is worth nothing without
   *     the session
   */
  @Schema(
      name = "PracticeHelp",
      requiredProperties = {"entry"})
  public record HelpAnswer(UUID entry) {}

  private final PracticeHelps helps;
  private final CurrentCaller caller;

  PracticeHelpStartResource(PracticeHelps helps, CurrentCaller caller) {
    this.helps = helps;
    this.caller = caller;
  }

  @POST
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.HELP_PRACTICE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "From now on, the tab that names this entry acts in the practice",
      content = @Content(schema = @Schema(implementation = HelpAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, also in a tab that acts in a practice already",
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
  public HelpAnswer startHelping(@PathParam("practice") UUID practice) {
    return helps
        .start(caller.signedIn(), practice)
        .map(HelpAnswer::new)
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }
}
