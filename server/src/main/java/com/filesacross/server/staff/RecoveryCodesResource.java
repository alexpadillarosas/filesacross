package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.NewCodesResult;
import com.filesacross.core.signin.RecoveryCodes;
import com.filesacross.core.signin.RecoveryCodes.NewSet;
import com.filesacross.core.signin.SignIn.Confirmation;
import com.filesacross.core.signin.SignInResult;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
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
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** Making recovery codes, and confirming that they were saved. */
@Path("/api/staff/recovery-codes")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RecoveryCodesResource {

  /**
   * @param set names these codes when they are confirmed
   * @param codes never sent again
   * @param email whose codes they are, so that a printed list says it
   */
  @Schema(requiredProperties = {"set", "codes", "email", "madeAt"})
  public record MadeRecoveryCodes(UUID set, List<String> codes, String email, Instant madeAt) {
    private static MadeRecoveryCodes of(NewSet made) {
      return new MadeRecoveryCodes(made.id(), made.codes(), made.email(), made.madeAt());
    }
  }

  @Schema(requiredProperties = {"password", "code"})
  public record NewRecoveryCodesRequest(String password, String code) {}

  @Schema(requiredProperties = "set")
  public record SavedRecoveryCodesRequest(UUID set) {}

  private final RecoveryCodes codes;
  private final com.filesacross.core.signin.SignIn signIn;
  private final CurrentCaller caller;

  RecoveryCodesResource(
      RecoveryCodes codes, com.filesacross.core.signin.SignIn signIn, CurrentCaller caller) {
    this.codes = codes;
    this.signIn = signIn;
    this.caller = caller;
  }

  @POST
  @Path("first")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.MAKE_FIRST_RECOVERY_CODES, signIn = SignIn.SAVING_CODES)
  @APIResponse(
      responseCode = "200",
      description = "New codes, which work when they are confirmed",
      content = @Content(schema = @Schema(implementation = MadeRecoveryCodes.class)))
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
  public MadeRecoveryCodes makeFirstRecoveryCodes() {
    return codes
        .makeFirst(caller.scope(), caller.id(), caller.token())
        .map(MadeRecoveryCodes::of)
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_SIGNED_IN));
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.MAKE_NEW_RECOVERY_CODES, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description =
          "New codes, which work when they are confirmed. The earlier ones stop working at once",
      content = @Content(schema = @Schema(implementation = MadeRecoveryCodes.class)))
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
  public MadeRecoveryCodes makeNewRecoveryCodes(
      NewRecoveryCodesRequest body, @Context HttpServerRequest request) {
    var typed = ProblemException.unlessPresent(body);
    var result =
        signIn.makeRecoveryCodes(
            new Confirmation(
                caller.scope(),
                caller.id(),
                typed.password(),
                typed.code(),
                VisitorAddress.of(request)));
    return switch (result) {
      case NewCodesResult.Made(var made) -> MadeRecoveryCodes.of(made);
      case SignInResult.Refused() -> throw new ProblemException(ProblemCode.SIGN_IN_REFUSED);
      case SignInResult.AddressBlocked() -> throw new ProblemException(ProblemCode.TOO_MANY_TRIES);
    };
  }

  @POST
  @Path("saved")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.CONFIRM_RECOVERY_CODES, signIn = SignIn.SAVING_CODES_OR_SUPER_ADMIN)
  @APIResponse(
      responseCode = "204",
      description =
          "Only these codes work now. If this step was missing, the session goes on in a new cookie")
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
      description = "codes-replaced, because newer ones were made or one was used",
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
  public Response confirmRecoveryCodes(SavedRecoveryCodesRequest request) {
    var set = ProblemException.unlessPresent(ProblemException.unlessPresent(request).set());
    var answer =
        codes.confirm(caller.scope(), caller.id(), set, caller.token(), caller.isUnfinished());
    return switch (answer.result()) {
      case SAVED -> {
        var response = Response.noContent();
        if (answer.token() != null) {
          response.header(HttpHeaders.SET_COOKIE, TokenCookie.SESSION.holding(answer.token()));
        }
        yield response.build();
      }
      case REPLACED -> throw new ProblemException(ProblemCode.CODES_REPLACED);
      case SESSION_ENDED -> throw new ProblemException(ProblemCode.NOT_SIGNED_IN);
    };
  }
}
