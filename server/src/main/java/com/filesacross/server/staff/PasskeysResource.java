package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.signin.PasskeyCheck.NewPasskey;
import com.filesacross.core.signin.PasskeyCheck.PasskeyAnswer;
import com.filesacross.core.signin.Passkeys;
import com.filesacross.core.signin.Passkeys.InSession;
import com.filesacross.core.signin.Passkeys.Proof;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.access.TokenCookie;
import com.filesacross.server.staff.PasskeyAnswers.AddedPasskey;
import com.filesacross.server.staff.PasskeyAnswers.NewPasskeyQuestion;
import com.filesacross.server.staff.PasskeyAnswers.NewPasskeyRequest;
import com.filesacross.server.staff.PasskeyAnswers.PasskeyQuestion;
import com.filesacross.server.staff.PasskeyAnswers.PasskeyUse;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemException;
import com.filesacross.server.web.VisitorAddress;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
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

/** The passkeys of the signed-in Super Admin. */
@Path("/api/staff/passkeys")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PasskeysResource {

  /**
   * @param canBeCopied whether the device can give it to another one
   * @param lastUsedAt not there until its first use, and until then it doesn't count
   * @param ofThisSession whether it opened this session, which then ends with it
   */
  @Schema(requiredProperties = {"id", "name", "canBeCopied", "addedAt", "ofThisSession"})
  public record PasskeyListed(
      UUID id,
      String name,
      boolean canBeCopied,
      Instant addedAt,
      Instant lastUsedAt,
      boolean ofThisSession) {}

  /**
   * @param complete whether only passkeys let the person in
   */
  @Schema(
      name = "Passkeys",
      requiredProperties = {"complete", "passkeys"})
  public record PasskeysAnswer(boolean complete, List<PasskeyListed> passkeys) {}

  /**
   * @param passkey the one to remove. Without it, the question is for adding one
   */
  public record ConfirmationRequest(UUID passkey) {}

  /**
   * What the person shows before a change: a passkey in use, or before there are two the password
   * and a code.
   */
  public record PasskeyProof(String password, String code, PasskeyUse use) {

    static Proof of(PasskeyProof given, HttpServerRequest request) {
      var proof = ProblemException.unlessPresent(given);
      return new Proof(
          proof.password(),
          proof.code(),
          proof.use() == null ? null : proof.use().answer(),
          VisitorAddress.of(request));
    }
  }

  /**
   * @param name what the person calls the device
   */
  @Schema(requiredProperties = {"name", "proof"})
  public record StartPasskeyRequest(String name, PasskeyProof proof) {}

  /**
   * @param endsOldWay whether the page has said that this first use ends the password and
   *     everything else of the old way. When it is otherwise, the answer is list-changed
   * @param userHandle whose passkey the device says it is. Without it, the passkey can't be used
   *     here
   */
  @Schema(
      requiredProperties = {
        "endsOldWay",
        "credential",
        "clientData",
        "authenticatorData",
        "signature"
      })
  public record PasskeyFirstUse(
      Boolean endsOldWay,
      String credential,
      String clientData,
      String authenticatorData,
      String signature,
      String userHandle) {}

  private final Passkeys passkeys;
  private final CurrentCaller caller;

  PasskeysResource(Passkeys passkeys, CurrentCaller caller) {
    this.passkeys = passkeys;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_OWN_PASSKEYS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "All of them, the oldest first",
      content = @Content(schema = @Schema(implementation = PasskeysAnswer.class)))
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
  public PasskeysAnswer getPasskeys() {
    var all = passkeys.list(caller.signedIn());
    return new PasskeysAnswer(
        all.complete(),
        all.passkeys().stream()
            .map(one ->
                new PasskeyListed(
                    one.id(),
                    one.name(),
                    one.canBeCopied(),
                    one.addedAt(),
                    one.lastUsedAt(),
                    one.ofThisSession()))
            .toList());
  }

  @POST
  @Path("confirmation")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_OWN_PASSKEYS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "The question for a passkey in use, before one is added or removed",
      content = @Content(schema = @Schema(implementation = PasskeyQuestion.class)))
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
      responseCode = "404",
      description = "not-found",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "passkeys-full, passkey-needed or list-changed",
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
  public PasskeyQuestion askToConfirmPasskeyChange(ConfirmationRequest body) {
    var removed = ProblemException.unlessPresent(body).passkey();
    return PasskeyQuestion.of(
        PasskeyAnswers.valueOf(passkeys.askToConfirm(caller.signedIn(), removed)));
  }

  @POST
  @Path("new")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_OWN_PASSKEYS, signIn = SignIn.SUPER_ADMIN)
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
      responseCode = "409",
      description = "passkeys-full, question-ended or list-changed",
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
  public NewPasskeyQuestion startPasskey(
      StartPasskeyRequest body, @Context HttpServerRequest request) {
    var typed = ProblemException.unlessPresent(body);
    return NewPasskeyQuestion.of(
        PasskeyAnswers.valueOf(
            passkeys.startAdding(
                caller.signedIn(), typed.name(), PasskeyProof.of(typed.proof(), request))));
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_OWN_PASSKEYS, signIn = SignIn.SUPER_ADMIN)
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
  public AddedPasskey addPasskey(NewPasskeyRequest body) {
    var made = ProblemException.unlessPresent(body);
    return new AddedPasskey(
        PasskeyAnswers.valueOf(
            passkeys.add(
                new InSession(caller.signedIn()),
                made.name(),
                new NewPasskey(made.clientData(), made.attestation()))));
  }

  @POST
  @Path("{passkey}/first-use/question")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_OWN_PASSKEYS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "The question for this passkey",
      content = @Content(schema = @Schema(implementation = PasskeyQuestion.class)))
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
  public PasskeyQuestion askForFirstUse(@PathParam("passkey") UUID passkey) {
    return PasskeyQuestion.of(
        PasskeyAnswers.valueOf(passkeys.askForFirstUse(new InSession(caller.signedIn()), passkey)));
  }

  @POST
  @Path("{passkey}/first-use")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_OWN_PASSKEYS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "204",
      description =
          "Signed in with it. The new session is in the cookie, and this one has ended. With the second one, only passkeys let the person in")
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
  public Response useFirst(
      @PathParam("passkey") UUID passkey,
      PasskeyFirstUse body,
      @Context HttpServerRequest request) {
    var use = ProblemException.unlessPresent(body);
    var answer =
        new PasskeyAnswer(
            use.credential(),
            use.clientData(),
            use.authenticatorData(),
            use.signature(),
            use.userHandle());
    var token =
        PasskeyAnswers.valueOf(
            passkeys.useFirst(
                new InSession(caller.signedIn()),
                passkey,
                answer,
                Boolean.TRUE.equals(use.endsOldWay()),
                VisitorAddress.of(request)));
    return Response.noContent()
        .header(HttpHeaders.SET_COOKIE, TokenCookie.SESSION.holding(token))
        .build();
  }

  @POST
  @Path("{passkey}/remove")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_OWN_PASSKEYS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "204",
      description = "Removed, and every session that it opened has ended, also this one")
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
      responseCode = "404",
      description = "not-found",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description = "passkey-needed, question-ended or list-changed",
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
  public Response removePasskey(
      @PathParam("passkey") UUID passkey, PasskeyProof body, @Context HttpServerRequest request) {
    PasskeyAnswers.valueOf(
        passkeys.remove(caller.signedIn(), passkey, PasskeyProof.of(body, request)));
    return Response.noContent().build();
  }
}
