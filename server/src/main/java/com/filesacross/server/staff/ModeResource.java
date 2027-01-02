package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.Mode;
import com.filesacross.core.signin.Modes;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** Light or dark, for somebody who is signed in. The session says which one is stored. */
@Path("/api/staff/mode")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class ModeResource {

  /**
   * @param email of whoever chose, as the session said it. An old page can belong to somebody else.
   * @param version the last one that the page knew
   */
  @Schema(requiredProperties = {"email", "mode", "version"})
  public record ModeRequest(String email, Mode mode, Integer version) {}

  /**
   * @param version for the next choice
   */
  @Schema(requiredProperties = {"mode", "version"})
  public record StoredMode(Mode mode, int version) {}

  private final Modes modes;
  private final CurrentCaller caller;

  ModeResource(Modes modes, CurrentCaller caller) {
    this.modes = modes;
    this.caller = caller;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHOOSE_OWN_MODE, signIn = SignIn.SIGNED_IN)
  @APIResponse(
      responseCode = "200",
      description = "Stored, also when it was the one before",
      content = @Content(schema = @Schema(implementation = StoredMode.class)))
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
      responseCode = "409",
      description =
          "mode-changed, when another one was chosen since this version, or by somebody else",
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
  public StoredMode chooseMode(ModeRequest body) {
    var typed = ProblemException.unlessPresent(body);
    var stored =
        modes
            .choose(
                caller.scope(),
                caller.signedIn(),
                ProblemException.unlessPresent(typed.email()),
                ProblemException.unlessPresent(typed.mode()),
                ProblemException.unlessPresent(typed.version()))
            .orElseThrow(() -> new ProblemException(ProblemCode.MODE_CHANGED));
    return new StoredMode(stored.mode(), stored.version());
  }
}
