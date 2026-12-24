package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.NewApp;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** The step after a recovery code: a new authenticator app. */
@Path("/api/staff/new-app")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class NewAppResource {

  /**
   * @param key the secret for the authenticator app, which is never sent again
   */
  @Schema(requiredProperties = {"email", "key"})
  public record OpenedNewApp(String email, String key) {}

  @Schema(requiredProperties = "code")
  public record FinishNewAppRequest(String code) {}

  private final NewApp newApp;
  private final CurrentCaller caller;

  NewAppResource(NewApp newApp, CurrentCaller caller) {
    this.newApp = newApp;
    this.caller = caller;
  }

  @POST
  @Path("open")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONNECT_NEW_APP, signIn = SignIn.CONNECTING_APP)
  @APIResponse(
      responseCode = "200",
      description = "A new key for the authenticator app. Any earlier one stops working",
      content = @Content(schema = @Schema(implementation = OpenedNewApp.class)))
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
      description = "temporarily-unavailable or database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public OpenedNewApp openNewApp() {
    return newApp
        .open(caller.scope(), caller.id(), caller.token())
        .map(opened -> new OpenedNewApp(opened.email(), opened.key()))
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_SIGNED_IN));
  }

  @POST
  @Path("finish")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONNECT_NEW_APP, signIn = SignIn.CONNECTING_APP)
  @APIResponse(
      responseCode = "204",
      description = "The app is connected. The session goes on in a new cookie")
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
      description = "key-replaced, because a newer one was made meanwhile",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "wrong-code",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "temporarily-unavailable or database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response finishNewApp(FinishNewAppRequest request) {
    var code = ProblemException.unlessPresent(request).code();
    var answer = newApp.finish(caller.scope(), caller.id(), caller.token(), code);
    return switch (answer.result()) {
      case CONNECTED ->
          Response.noContent()
              .header(HttpHeaders.SET_COOKIE, TokenCookie.SESSION.holding(answer.token()))
              .build();
      case WRONG_CODE -> throw new ProblemException(ProblemCode.WRONG_CODE);
      case KEY_REPLACED -> throw new ProblemException(ProblemCode.KEY_REPLACED);
      case SESSION_ENDED -> throw new ProblemException(ProblemCode.NOT_SIGNED_IN);
    };
  }
}
