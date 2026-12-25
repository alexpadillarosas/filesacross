package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.Palette;
import com.filesacross.core.signin.Palettes;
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

/** The colours of the own screens. The session says which ones are stored. */
@Path("/api/staff/palette")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PaletteResource {

  /**
   * @param email of whoever chose, as the session said it. An old page can belong to somebody else.
   * @param palette missing for the same as the practice
   * @param version the last one that the page knew
   */
  @Schema(requiredProperties = {"email", "version"})
  public record PaletteRequest(String email, Palette palette, Integer version) {}

  /**
   * @param palette what the person sees now
   * @param ownPalette missing for the same as the practice
   * @param startPalette what the person sees without an own choice
   * @param version for the next choice
   */
  @Schema(requiredProperties = {"palette", "startPalette", "version"})
  public record StoredPalette(
      Palette palette, Palette ownPalette, Palette startPalette, int version) {}

  private final Palettes palettes;
  private final CurrentCaller caller;

  PaletteResource(Palettes palettes, CurrentCaller caller) {
    this.palettes = palettes;
    this.caller = caller;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHOOSE_OWN_PALETTE, signIn = SignIn.SIGNED_IN)
  @APIResponse(
      responseCode = "200",
      description = "Stored, also when it was the one before",
      content = @Content(schema = @Schema(implementation = StoredPalette.class)))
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
          "palette-changed, when another one was chosen since this version, or by somebody else",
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
  public StoredPalette choosePalette(PaletteRequest body) {
    var typed = ProblemException.unlessPresent(body);
    var stored =
        palettes
            .choose(
                caller.scope(),
                caller.signedIn(),
                ProblemException.unlessPresent(typed.email()),
                typed.palette(),
                ProblemException.unlessPresent(typed.version()))
            .orElseThrow(() -> new ProblemException(ProblemCode.PALETTE_CHANGED));
    return new StoredPalette(stored.shown(), stored.own(), stored.start(), stored.version());
  }
}
