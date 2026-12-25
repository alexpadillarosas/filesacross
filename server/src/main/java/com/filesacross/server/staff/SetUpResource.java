package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.SetUp;
import com.filesacross.server.access.Access;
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

/**
 * Finishing an account with the link of the private command or of an invitation. Without a link,
 * nothing here can create one.
 */
@Path("/api/staff/set-up")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SetUpResource {

  @Schema(requiredProperties = "token")
  public record OpenSetUpRequest(String token) {}

  /**
   * @param key the secret for the authenticator app, which is never sent again. Not there when the
   *     link sets up passkeys
   */
  @Schema(requiredProperties = "email")
  public record OpenedSetUp(String email, String key) {}

  @Schema(requiredProperties = {"token", "password", "code"})
  public record FinishSetUpRequest(String token, String password, String code) {}

  private final SetUp setUp;

  SetUpResource(SetUp setUp) {
    this.setUp = setUp;
  }

  @POST
  @Path("open")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SET_UP_OWN_ACCOUNT, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "A new key for the authenticator app. Any earlier one stops working. Without a key, the link sets up two passkeys from the beginning, and only this browser can go on",
      content = @Content(schema = @Schema(implementation = OpenedSetUp.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "link-refused, whatever the reason",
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
  public Response openSetUp(OpenSetUpRequest request) {
    var opened =
        setUp
            .open(ProblemException.unlessPresent(request).token())
            .orElseThrow(() -> new ProblemException(ProblemCode.LINK_REFUSED));
    var answer = Response.ok(new OpenedSetUp(opened.email(), opened.key()));
    if (opened.browserToken() != null) {
      answer.header(HttpHeaders.SET_COOKIE, TokenCookie.SET_UP.holding(opened.browserToken()));
    }
    return answer.build();
  }

  @POST
  @Path("finish")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.SET_UP_OWN_ACCOUNT, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "204",
      description =
          "The link can't be used any more. A session has started, in which only the recovery codes are missing")
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "link-refused, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "password-too-short, password-too-long or wrong-code",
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
  public Response finishSetUp(FinishSetUpRequest request) {
    var typed = ProblemException.unlessPresent(request);
    var answer = setUp.finish(typed.token(), typed.password(), typed.code());
    return switch (answer.result()) {
      case FINISHED ->
          Response.noContent()
              .header(HttpHeaders.SET_COOKIE, TokenCookie.SESSION.holding(answer.token()))
              .build();
      case LINK_REFUSED -> throw new ProblemException(ProblemCode.LINK_REFUSED);
      case PASSWORD_TOO_SHORT -> throw new ProblemException(ProblemCode.PASSWORD_TOO_SHORT);
      case PASSWORD_TOO_LONG -> throw new ProblemException(ProblemCode.PASSWORD_TOO_LONG);
      case WRONG_CODE -> throw new ProblemException(ProblemCode.WRONG_CODE);
    };
  }
}
