package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.RememberedComputers;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.web.Problem;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** Computers that need no authenticator code. */
@Path("/api/staff/remembered-computers")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RememberedComputersResource {

  /**
   * @param possible whether any computer can be remembered now. It is the same for everybody
   */
  @Schema(requiredProperties = {"remembered", "possible"})
  public record ThisComputer(boolean remembered, boolean possible) {}

  private final RememberedComputers computers;
  private final CurrentCaller caller;

  RememberedComputersResource(RememberedComputers computers, CurrentCaller caller) {
    this.computers = computers;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WHETHER_REMEMBERED, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "Whether this browser is remembered, so that the code can be left out",
      content = @Content(schema = @Schema(implementation = ThisComputer.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public ThisComputer isRemembered(@Context HttpHeaders headers) {
    return new ThisComputer(
        computers.isRemembered(TokenCookie.COMPUTER.tokenIn(headers.getCookies())),
        computers.isPossible());
  }

  @DELETE
  @Access(action = Action.FORGET_COMPUTERS, signIn = SignIn.SIGNED_IN)
  @APIResponse(
      responseCode = "204",
      description = "Every computer is forgotten, and every other session has ended")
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
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response forgetComputers() {
    computers.forgetAll(caller.scope(), caller.id(), caller.token());
    return Response.noContent()
        .header(HttpHeaders.SET_COOKIE, TokenCookie.COMPUTER.removed())
        .build();
  }
}
