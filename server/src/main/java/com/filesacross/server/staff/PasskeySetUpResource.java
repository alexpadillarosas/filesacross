package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.PasskeyCheck.NewPasskey;
import com.filesacross.core.signin.PasskeyCheck.PasskeyAnswer;
import com.filesacross.core.signin.Passkeys;
import com.filesacross.core.signin.Passkeys.WithLink;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.staff.PasskeyAnswers.AddedPasskey;
import com.filesacross.server.staff.PasskeyAnswers.NewPasskeyQuestion;
import com.filesacross.server.staff.PasskeyAnswers.NewPasskeyRequest;
import com.filesacross.server.staff.PasskeyAnswers.PasskeyQuestion;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * Two new passkeys with a link of the private command. {@link SetUpResource} opens it, and the
 * cookie that it sets says which browser can go on here.
 */
@Path("/api/staff/set-up/passkeys")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PasskeySetUpResource {

  /**
   * @param name what the person calls the device
   */
  @Schema(requiredProperties = "name")
  public record StartSetUpPasskeyRequest(String name) {}

  @Schema(requiredProperties = "passkey")
  public record FirstUseQuestionRequest(UUID passkey) {}

  /**
   * @param endsOldWay whether the page has said that this is the last step, which can't be undone.
   *     When it is otherwise, the answer is list-changed
   * @param userHandle whose passkey the device says it is. Without it, the passkey can't be used
   *     here
   */
  @Schema(
      requiredProperties = {
        "passkey",
        "endsOldWay",
        "credential",
        "clientData",
        "authenticatorData",
        "signature"
      })
  public record FirstUseRequest(
      UUID passkey,
      Boolean endsOldWay,
      String credential,
      String clientData,
      String authenticatorData,
      String signature,
      String userHandle) {}

  /**
   * @param finished whether this was the second one. Then a session has started
   */
  @Schema(requiredProperties = "finished")
  public record FirstUseAnswer(boolean finished) {}

  private final Passkeys passkeys;

  PasskeySetUpResource(Passkeys passkeys) {
    this.passkeys = passkeys;
  }

  @POST
  @Path("new")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SET_UP_OWN_ACCOUNT, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "What the browser needs to make a passkey",
      content = @Content(schema = @Schema(implementation = NewPasskeyQuestion.class)))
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
      responseCode = "409",
      description = "passkeys-full",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "name-missing or name-too-long",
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
  public NewPasskeyQuestion startSetUpPasskey(
      StartSetUpPasskeyRequest body, @Context HttpHeaders headers) {
    var name = ProblemException.unlessPresent(body).name();
    return NewPasskeyQuestion.of(
        PasskeyAnswers.valueOf(passkeys.startAdding(linkIn(headers), name)));
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SET_UP_OWN_ACCOUNT, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "Kept. It doesn't count before its first use",
      content = @Content(schema = @Schema(implementation = AddedPasskey.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "link-refused or sign-in-refused, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "passkeys-full",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "name-missing or name-too-long",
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
  public AddedPasskey addSetUpPasskey(NewPasskeyRequest body, @Context HttpHeaders headers) {
    var made = ProblemException.unlessPresent(body);
    return new AddedPasskey(
        PasskeyAnswers.valueOf(
            passkeys.add(
                linkIn(headers),
                made.name(),
                new NewPasskey(made.clientData(), made.attestation()))));
  }

  @POST
  @Path("first-use/question")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SET_UP_OWN_ACCOUNT, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "The question for this passkey",
      content = @Content(schema = @Schema(implementation = PasskeyQuestion.class)))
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
      responseCode = "404",
      description = "not-found, also when it was used before",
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
  public PasskeyQuestion askForFirstSetUpUse(
      FirstUseQuestionRequest body, @Context HttpHeaders headers) {
    var passkey = ProblemException.unlessPresent(body).passkey();
    return PasskeyQuestion.of(
        PasskeyAnswers.valueOf(passkeys.askForFirstUse(linkIn(headers), passkey)));
  }

  @POST
  @Path("first-use")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SET_UP_OWN_ACCOUNT, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description =
          "It counts now. With the second one the link can't be used any more, and a session is in the cookie",
      content = @Content(schema = @Schema(implementation = FirstUseAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "link-refused or sign-in-refused, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also when it was used before",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "question-ended, list-changed or passkey-unsuitable",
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
  public Response useFirstInSetUp(FirstUseRequest body, @Context HttpHeaders headers) {
    var use = ProblemException.unlessPresent(body);
    var token =
        PasskeyAnswers.valueOf(
            passkeys.useFirst(
                linkIn(headers),
                use.passkey(),
                new PasskeyAnswer(
                    use.credential(),
                    use.clientData(),
                    use.authenticatorData(),
                    use.signature(),
                    use.userHandle()),
                Boolean.TRUE.equals(use.endsOldWay())));
    var answer = Response.ok(new FirstUseAnswer(token.isPresent()));
    token.ifPresent(session ->
        answer
            .header(HttpHeaders.SET_COOKIE, TokenCookie.SESSION.holding(session))
            .header(HttpHeaders.SET_COOKIE, TokenCookie.SET_UP.removed()));
    return answer.build();
  }

  private static WithLink linkIn(HttpHeaders headers) {
    return WithLink.of(TokenCookie.SET_UP.tokenIn(headers.getCookies()));
  }
}
