package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Product;
import com.filesacross.core.gate.Role;
import com.filesacross.core.signin.Mode;
import com.filesacross.core.signin.Palette;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignIn.Attempt;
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
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** Signing in, who is signed in, and signing out. */
@Path("/api/staff/session")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SessionResource {

  /** What the person can do now, or must do first. */
  public enum SessionState {
    SIGNED_IN,
    NEW_APP,
    SAVE_CODES
  }

  /**
   * @param practice the ID of the person's practice, only when nothing is missing and there is one
   * @param helped the practice that the Super Admin acts in, in the tab that asks. It is never the
   *     one above, which opens the pages about Requests
   * @param suspended whether FilesAcross has suspended the person's practice. Then only the own
   *     account is left, and the page says so. Never true for the Super Admin
   * @param newRequestsStopped the same for new Requests. What is open can be finished
   * @param helpEnded whether the tab still says that somebody acts in a practice, but that is over
   * @param timeZone in use in that practice, or in the one that the Super Admin acts in, for every
   *     time on a screen, also while something is missing. Until somebody chose one, it is the
   *     usual one, by which the server counts days too
   * @param email of the person, only when nothing is missing
   * @param mode of the person, also while something is missing
   * @param modeVersion goes up with each choice of a mode
   * @param palette what the person sees, also while something is missing
   * @param ownPalette what the person chose. Not there for the same as the practice
   * @param startPalette what the person sees without an own choice
   * @param paletteVersion goes up with each choice of a palette
   * @param endsInSeconds a length and not a moment, because the clock of a computer can be wrong
   * @param warnInSeconds zero when the warning is due
   */
  @Schema(
      name = "Session",
      requiredProperties = {
        "role",
        "state",
        "mode",
        "modeVersion",
        "palette",
        "startPalette",
        "paletteVersion",
        "endsInSeconds",
        "warnInSeconds",
        "helpEnded",
        "suspended",
        "newRequestsStopped"
      })
  public record SessionAnswer(
      Role role,
      SessionState state,
      UUID practice,
      String timeZone,
      String email,
      Mode mode,
      int modeVersion,
      Palette palette,
      Palette ownPalette,
      Palette startPalette,
      int paletteVersion,
      long endsInSeconds,
      long warnInSeconds,
      HelpedAnswer helped,
      boolean helpEnded,
      boolean suspended,
      boolean newRequestsStopped) {}

  /**
   * @param name as it is now
   * @param endsInSeconds unless the person does something before
   * @param suspended whether FilesAcross has suspended it, so that no code can be sent for it
   */
  @Schema(
      name = "HelpedPractice",
      requiredProperties = {"practice", "name", "endsInSeconds", "suspended"})
  public record HelpedAnswer(UUID practice, String name, long endsInSeconds, boolean suspended) {}

  /**
   * @param code not needed on a computer that is remembered
   * @param recoveryCode takes the place of the code
   * @param remember whether this computer should need no code next time
   */
  @Schema(requiredProperties = {"email", "password"})
  public record SignInRequest(
      String email, String password, String code, String recoveryCode, Boolean remember) {}

  private final com.filesacross.core.signin.SignIn signIn;
  private final Sessions sessions;
  private final CurrentCaller caller;
  private final Clock clock;

  SessionResource(
      com.filesacross.core.signin.SignIn signIn,
      Sessions sessions,
      CurrentCaller caller,
      Clock clock) {
    this.signIn = signIn;
    this.sessions = sessions;
    this.caller = caller;
    this.clock = clock;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_OWN_SESSION, signIn = SignIn.ANY_SESSION)
  @APIResponse(
      responseCode = "200",
      description = "Who is signed in, and for how long",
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
    var session = caller.session();
    return switch (session.caller()) {
      case Caller.FormerHelper(var person) -> answer(session, person, null, true);
      case Caller.Helper(var id, _, var practice) -> {
        var helped = session.helped();
        yield answer(
            session,
            new Caller.Person(id, Role.SUPER_ADMIN, null),
            new HelpedAnswer(
                helped.practice(),
                helped.name(),
                Duration.between(clock.instant(), helped.endsAt()).toSeconds(),
                practice.suspended()),
            false);
      }
      case Caller other -> answer(session, other, null, false);
    };
  }

  private SessionAnswer answer(
      Sessions.Found session, Caller who, HelpedAnswer helped, boolean helpEnded) {
    var mode = session.mode();
    var palette = session.palette();
    var left = sessions.timeLeft(session.endsAt());
    var ends = left.untilEnd().toSeconds();
    var warns = left.untilWarning().toSeconds();
    return switch (who) {
      case Caller.Person(_, var role, var practice) ->
          new SessionAnswer(
              role,
              SessionState.SIGNED_IN,
              practice == null ? null : practice.id(),
              session.timeZone(),
              session.email(),
              mode.mode(),
              mode.version(),
              palette.shown(),
              palette.own(),
              palette.start(),
              palette.version(),
              ends,
              warns,
              helped,
              helpEnded,
              practice != null && practice.suspended(),
              practice != null && !practice.switchedOn().contains(Product.TRANSFERS));
      case Caller.Unfinished(_, var role, var step) ->
          new SessionAnswer(
              role,
              switch (step) {
                case NEW_APP -> SessionState.NEW_APP;
                case SAVE_CODES -> SessionState.SAVE_CODES;
              },
              null,
              session.timeZone(),
              null,
              mode.mode(),
              mode.version(),
              palette.shown(),
              palette.own(),
              palette.start(),
              palette.version(),
              ends,
              warns,
              helped,
              helpEnded,
              false,
              false);
      case Caller.Visitor _,
          Caller.GrantHolder _,
          Caller.PageVisitor _,
          Caller.Helper _,
          Caller.FormerHelper _,
          Caller.ServerCommand _,
          Caller.Worker _ ->
          throw new IllegalStateException("This caller has no session");
    };
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.SIGN_IN, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "204",
      description = "Signed in. The session is in the cookie, and says what is still missing")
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
      SignInRequest body, @Context HttpHeaders headers, @Context HttpServerRequest request) {
    var typed = ProblemException.unlessPresent(body);
    var result =
        signIn.signIn(
            new Attempt(
                typed.email(),
                typed.password(),
                typed.code(),
                typed.recoveryCode(),
                Boolean.TRUE.equals(typed.remember()),
                VisitorAddress.of(request),
                TokenCookie.SESSION.tokenIn(headers.getCookies()),
                TokenCookie.COMPUTER.tokenIn(headers.getCookies())));
    return switch (result) {
      case SignInResult.SignedIn(var token, var computer) -> {
        var answer =
            Response.noContent().header(HttpHeaders.SET_COOKIE, TokenCookie.SESSION.holding(token));
        computer.ifPresent(remembered ->
            answer.header(
                HttpHeaders.SET_COOKIE,
                TokenCookie.COMPUTER.holding(
                    remembered.token(), Duration.between(clock.instant(), remembered.endsAt()))));
        yield answer.build();
      }
      case SignInResult.Refused() -> throw new ProblemException(ProblemCode.SIGN_IN_REFUSED);
      case SignInResult.AddressBlocked() -> throw new ProblemException(ProblemCode.TOO_MANY_TRIES);
    };
  }

  @DELETE
  @Access(action = Action.SIGN_OUT, signIn = SignIn.ANY_SESSION)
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
  public Response signOut() {
    sessions.end(caller.token());
    return Response.noContent()
        .header(HttpHeaders.SET_COOKIE, TokenCookie.SESSION.removed())
        .build();
  }
}
