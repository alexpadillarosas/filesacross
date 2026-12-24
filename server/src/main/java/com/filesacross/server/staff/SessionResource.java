package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Role;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignIn.Attempt;
import com.filesacross.core.signin.SignInResult;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SessionCookie;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.server.web.VisitorAddress;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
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

/** Signing in, who is signed in, and signing out. */
@Path("/api/staff/session")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SessionResource {

  @Schema(name = "Session", requiredProperties = "role")
  public record SessionAnswer(Role role) {}

  @Schema(requiredProperties = {"email", "password", "code"})
  public record SignInRequest(String email, String password, String code) {}

  private final com.filesacross.core.signin.SignIn signIn;
  private final Sessions sessions;
  private final CurrentCaller caller;

  SessionResource(
      com.filesacross.core.signin.SignIn signIn, Sessions sessions, CurrentCaller caller) {
    this.signIn = signIn;
    this.sessions = sessions;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_OWN_SESSION, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Who is signed in",
      content = @Content(schema = @Schema(implementation = SessionAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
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
  public SessionAnswer getSession() {
    return new SessionAnswer(caller.person().role());
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.SIGN_IN, signIn = SignIn.NONE)
  @APIResponse(responseCode = "204", description = "Signed in. The session is in the cookie")
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "sign-in-refused, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "too-many-tries from this address",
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
  public Response signIn(
      SignInRequest typed, @Context HttpHeaders headers, @Context HttpServerRequest request) {
    if (typed == null) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    var result =
        signIn.signIn(
            new Attempt(
                typed.email(),
                typed.password(),
                typed.code(),
                VisitorAddress.of(request),
                SessionCookie.tokenIn(headers.getCookies())));
    return switch (result) {
      case SignInResult.SignedIn(var token) ->
          Response.noContent().header(HttpHeaders.SET_COOKIE, SessionCookie.holding(token)).build();
      case SignInResult.Refused() -> throw new ProblemException(ProblemCode.SIGN_IN_REFUSED);
      case SignInResult.AddressBlocked() -> throw new ProblemException(ProblemCode.TOO_MANY_TRIES);
    };
  }

  @DELETE
  @Access(action = Action.SIGN_OUT, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(responseCode = "204", description = "Signed out. The session has ended")
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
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
  public Response signOut(@Context HttpHeaders headers) {
    sessions.end(SessionCookie.tokenIn(headers.getCookies()));
    return Response.noContent().header(HttpHeaders.SET_COOKIE, SessionCookie.removed()).build();
  }
}
