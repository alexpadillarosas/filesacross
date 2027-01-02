package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.Passkeys;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.staff.PasskeyAnswers.PasskeyQuestion;
import com.filesacross.server.staff.PasskeyAnswers.PasskeyUse;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemException;
import com.filesacross.server.web.VisitorAddress;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Duration;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** Signing in with a passkey. No answer says whether anybody has one. */
@Path("/api/staff/session/passkey")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PasskeySignInResource {

  private final Passkeys passkeys;

  PasskeySignInResource(Passkeys passkeys) {
    this.passkeys = passkeys;
  }

  @POST
  @Path("question")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SIGN_IN, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "The same kind of question for everybody. Only this browser can answer it, once",
      content = @Content(schema = @Schema(implementation = PasskeyQuestion.class)))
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
  public Response askForPasskey(@Context HttpHeaders headers, @Context HttpServerRequest request) {
    var earlier = TokenCookie.PASSKEY.tokenIn(headers.getCookies());
    var started = PasskeyAnswers.valueOf(passkeys.startSignIn(earlier, VisitorAddress.of(request)));
    return Response.ok(PasskeyQuestion.of(started.question()))
        .header(
            HttpHeaders.SET_COOKIE,
            TokenCookie.PASSKEY.holding(
                started.token(), Duration.ofSeconds(started.question().seconds())))
        .build();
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
      responseCode = "409",
      description = "question-ended, which says nothing about anybody",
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
  public Response signInWithPasskey(
      PasskeyUse body, @Context HttpHeaders headers, @Context HttpServerRequest request) {
    var answer = ProblemException.unlessPresent(body).answer();
    var cookies = headers.getCookies();
    var token =
        PasskeyAnswers.valueOf(
            passkeys.signIn(
                TokenCookie.PASSKEY.tokenIn(cookies),
                answer,
                VisitorAddress.of(request),
                TokenCookie.SESSION.tokenIn(cookies)));
    return Response.noContent()
        .header(HttpHeaders.SET_COOKIE, TokenCookie.SESSION.holding(token))
        .header(HttpHeaders.SET_COOKIE, TokenCookie.PASSKEY.removed())
        .build();
  }
}
