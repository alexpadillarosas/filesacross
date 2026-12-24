package com.filesacross.server.staff;

import com.filesacross.core.checks.CheckResult;
import com.filesacross.core.checks.ChecksOverview;
import com.filesacross.core.checks.PracticeChecks;
import com.filesacross.core.checks.WrongCheck;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.history.Detail.OfPractice;
import com.filesacross.core.identity.CheckState;
import com.filesacross.core.identity.Identity;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/** The three checks that a practice is genuine. Only for the Super Admin. */
@Path("/api/staff/practices/{practice}/checks")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PracticeChecksResource {

  /**
   * The details that checks belong to.
   *
   * @param abn its 11 digits
   * @param phone as it is dialled within Australia, without spaces
   * @param replyInbox the confirmed one
   */
  @Schema(requiredProperties = {"name", "abn"})
  public record IdentityAnswer(String name, String abn, String phone, String replyInbox) {
    static IdentityAnswer of(Identity identity) {
      return new IdentityAnswer(
          identity.name(), identity.abn(), identity.phone(), identity.replyInbox());
    }
  }

  /**
   * @param emailState of the email that told the Super Admin. Missing when nothing is left of it
   */
  @Schema(requiredProperties = {"details", "checkedAt", "changed"})
  public record LastChecked(
      IdentityAnswer details,
      Instant checkedAt,
      List<Identity.Part> changed,
      EmailState emailState) {}

  /**
   * @param name missing for somebody who never gave one
   */
  @Schema(requiredProperties = {"id", "email"})
  public record PracticeAdminAnswer(UUID id, String name, String email) {
    static PracticeAdminAnswer of(ChecksOverview.PracticeAdmin person) {
      return new PracticeAdminAnswer(person.id(), person.name(), person.email());
    }
  }

  /**
   * @param by the name of the Super Admin
   * @param timesRecorded to send back when it is corrected
   * @param registerName only of the ABN
   * @param listing only of the listing: always https
   * @param practiceAdmin only of the call: who was confirmed, as they were then
   */
  @Schema(requiredProperties = {"kind", "by", "at", "timesRecorded"})
  public record CheckAnswer(
      PracticeCheck kind,
      String by,
      Instant at,
      int timesRecorded,
      String registerName,
      String listing,
      PracticeAdminAnswer practiceAdmin) {
    static CheckAnswer of(ChecksOverview.Check check) {
      return new CheckAnswer(
          check.kind(),
          check.by(),
          check.at(),
          check.timesRecorded(),
          check.registerName(),
          check.listing(),
          check.practiceAdmin() == null ? null : PracticeAdminAnswer.of(check.practiceAdmin()));
    }
  }

  /**
   * Everything on the page. Each recorded check answers with all of it, as it is then.
   *
   * @param version to send back with a check, so that it belongs to the details on the page
   * @param nameMixesAlphabets the name can look like another one
   * @param missing in the details. A check is recorded for the first time only when they are
   *     complete
   * @param lastChecked only while other details than now were the last checked ones
   */
  @Schema(
      name = "PracticeChecks",
      requiredProperties = {
        "version",
        "check",
        "details",
        "nameMixesAlphabets",
        "missing",
        "checks",
        "practiceAdmins"
      })
  public record ChecksAnswer(
      int version,
      CheckState check,
      IdentityAnswer details,
      boolean nameMixesAlphabets,
      List<OfPractice> missing,
      List<CheckAnswer> checks,
      List<PracticeAdminAnswer> practiceAdmins,
      LastChecked lastChecked) {
    static ChecksAnswer of(ChecksOverview now) {
      var standing = now.practice().standing();
      var last = standing.lastChecked();
      return new ChecksAnswer(
          standing.version(),
          now.state(),
          IdentityAnswer.of(standing.now()),
          now.nameMixesAlphabets(),
          now.practice().missing(),
          now.checks().stream().map(CheckAnswer::of).toList(),
          now.practiceAdmins().stream().map(PracticeAdminAnswer::of).toList(),
          standing.isStopped()
              ? new LastChecked(
                  IdentityAnswer.of(last.identity()),
                  last.at(),
                  standing.changed(),
                  now.emailState())
              : null);
    }
  }

  /**
   * @param version as the page showed it
   * @param timesRecorded of this check, as the page showed it, or 0
   * @param registerName the name that the register shows for the ABN
   * @param confirmed the ABN is active and belongs to this practice
   */
  @Schema(requiredProperties = {"version", "timesRecorded", "registerName", "confirmed"})
  public record AbnRequest(
      Integer version, Integer timesRecorded, String registerName, boolean confirmed) {}

  /**
   * @param version as the page showed it
   * @param timesRecorded of this check, as the page showed it, or 0
   * @param address of the page, with https
   * @param confirmed the page shows this name and phone number
   */
  @Schema(requiredProperties = {"version", "timesRecorded", "address", "confirmed"})
  public record ListingRequest(
      Integer version, Integer timesRecorded, String address, boolean confirmed) {}

  /**
   * @param version as the page showed it
   * @param timesRecorded of this check, as the page showed it, or 0
   * @param numberCalled the one that was called
   * @param practiceAdmin who was confirmed
   */
  @Schema(
      requiredProperties = {
        "version",
        "timesRecorded",
        "numberCalled",
        "practiceAdminConfirmed",
        "replyInboxConfirmed"
      })
  public record CallRequest(
      Integer version,
      Integer timesRecorded,
      String numberCalled,
      UUID practiceAdmin,
      boolean practiceAdminConfirmed,
      boolean replyInboxConfirmed) {}

  /** A {@link Problem} that names everything to correct. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record WrongCheckProblem(String type, int status, String code, List<WrongCheck> wrong) {}

  private final PracticeChecks checks;
  private final CurrentCaller caller;

  PracticeChecksResource(PracticeChecks checks, CurrentCaller caller) {
    this.checks = checks;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_PRACTICE_CHECKS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "What to check, and what was recorded",
      content = @Content(schema = @Schema(implementation = ChecksAnswer.class)))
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
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public ChecksAnswer getPracticeChecks(@PathParam("practice") UUID practice) {
    return checks
        .find(practice)
        .map(ChecksAnswer::of)
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  /** What the public register says about the ABN. */
  @POST
  @Path("abn")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.RECORD_PRACTICE_CHECK, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Recorded now, or by an earlier try whose answer was lost",
      content = @Content(schema = @Schema(implementation = ChecksAnswer.class)))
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
      description = "details-changed, check-changed or practice-not-ready. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "check-wrong, with everything that must be corrected. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongCheckProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response recordAbnCheck(@PathParam("practice") UUID practice, AbnRequest request) {
    var typed = ProblemException.unlessPresent(request);
    return answer(
        checks.recordAbn(
            caller.signedIn(),
            practice,
            seen(typed.version(), typed.timesRecorded()),
            typed.registerName(),
            typed.confirmed()));
  }

  /** A public page that shows the practice. We never open it. */
  @POST
  @Path("listing")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.RECORD_PRACTICE_CHECK, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Recorded now, or by an earlier try whose answer was lost",
      content = @Content(schema = @Schema(implementation = ChecksAnswer.class)))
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
      description = "details-changed, check-changed or practice-not-ready. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "check-wrong, with everything that must be corrected. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongCheckProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response recordListingCheck(@PathParam("practice") UUID practice, ListingRequest request) {
    var typed = ProblemException.unlessPresent(request);
    return answer(
        checks.recordListing(
            caller.signedIn(),
            practice,
            seen(typed.version(), typed.timesRecorded()),
            typed.address(),
            typed.confirmed()));
  }

  /** A call to the listed phone number. */
  @POST
  @Path("call")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.RECORD_PRACTICE_CHECK, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Recorded now, or by an earlier try whose answer was lost",
      content = @Content(schema = @Schema(implementation = ChecksAnswer.class)))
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
      description = "details-changed, check-changed or practice-not-ready. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "check-wrong, with everything that must be corrected. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongCheckProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response recordCallCheck(@PathParam("practice") UUID practice, CallRequest request) {
    var typed = ProblemException.unlessPresent(request);
    return answer(
        checks.recordCall(
            caller.signedIn(),
            practice,
            seen(typed.version(), typed.timesRecorded()),
            new PracticeChecks.Call(
                typed.numberCalled(),
                typed.practiceAdmin(),
                typed.practiceAdminConfirmed(),
                typed.replyInboxConfirmed())));
  }

  private static PracticeChecks.Seen seen(Integer version, Integer timesRecorded) {
    return new PracticeChecks.Seen(
        ProblemException.unlessPresent(version), ProblemException.unlessPresent(timesRecorded));
  }

  private static Response answer(CheckResult result) {
    return switch (result) {
      case CheckResult.Done(var now) -> Response.ok(ChecksAnswer.of(now)).build();
      case CheckResult.NotFound _ -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case CheckResult.ChangedMeanwhile _ ->
          throw new ProblemException(ProblemCode.DETAILS_CHANGED);
      case CheckResult.RecordedMeanwhile _ -> throw new ProblemException(ProblemCode.CHECK_CHANGED);
      case CheckResult.NotReady _ -> throw new ProblemException(ProblemCode.PRACTICE_NOT_READY);
      case CheckResult.Wrong(var fields) -> {
        var problem = ProblemCode.CHECK_WRONG;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new WrongCheckProblem("about:blank", problem.status(), problem.code(), fields))
            .build();
      }
    };
  }
}
