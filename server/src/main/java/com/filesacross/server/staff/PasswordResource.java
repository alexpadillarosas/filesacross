package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.NewPasswordResult;
import com.filesacross.core.signin.SignIn.Confirmation;
import com.filesacross.core.signin.SignInResult;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.server.web.VisitorAddress;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** The own password of somebody who is signed in. */
@Path("/api/staff/password")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PasswordResource {

  /**
   * @param password the one so far
   * @param code of the authenticator app, also on a remembered computer
   */
  @Schema(requiredProperties = {"password", "code", "newPassword"})
  public record NewPasswordRequest(String password, String code, String newPassword) {}

  /**
   * A {@link Problem}.
   *
   * @param nextAt when the next change is possible, only with password-limit
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record PasswordLimitProblem(String type, int status, String code, Instant nextAt) {}

  private final com.filesacross.core.signin.SignIn signIn;
  private final CurrentCaller caller;

  PasswordResource(com.filesacross.core.signin.SignIn signIn, CurrentCaller caller) {
    this.signIn = signIn;
    this.caller = caller;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_OWN_PASSWORD, signIn = SignIn.SIGNED_IN)
  @APIResponse(
      responseCode = "204",
      description = "Changed. This session stays, and every other one has ended")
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
      description = "sign-in-refused, whatever the reason, or not-allowed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "password-too-short, password-too-long or password-same, about the new one",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description =
          "too-many-tries from this address, or password-limit, when this person changed it too often within a day",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PasswordLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "temporarily-unavailable or database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response changePassword(NewPasswordRequest body, @Context HttpServerRequest request) {
    var typed = ProblemException.unlessPresent(body);
    var result =
        signIn.changePassword(
            new Confirmation(
                caller.scope(),
                caller.id(),
                typed.password(),
                typed.code(),
                VisitorAddress.of(request)),
            caller.signedIn(),
            typed.newPassword());
    return switch (result) {
      case NewPasswordResult.Changed _ -> Response.noContent().build();
      case NewPasswordResult.TooShort _ ->
          throw new ProblemException(ProblemCode.PASSWORD_TOO_SHORT);
      case NewPasswordResult.TooLong _ -> throw new ProblemException(ProblemCode.PASSWORD_TOO_LONG);
      case NewPasswordResult.SameAsBefore _ ->
          throw new ProblemException(ProblemCode.PASSWORD_SAME);
      case NewPasswordResult.Limit(var nextAt) -> {
        var problem = ProblemCode.PASSWORD_LIMIT;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new PasswordLimitProblem("about:blank", problem.status(), problem.code(), nextAt))
            .build();
      }
      case SignInResult.Refused _ -> throw new ProblemException(ProblemCode.SIGN_IN_REFUSED);
      case SignInResult.AddressBlocked _ -> throw new ProblemException(ProblemCode.TOO_MANY_TRIES);
    };
  }
}
