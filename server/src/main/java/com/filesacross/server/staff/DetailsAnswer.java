package com.filesacross.server.staff;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.details.DetailsResult;
import com.filesacross.core.details.PracticeOverview;
import com.filesacross.core.details.WrongDetail;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.history.Detail.OfPractice;
import com.filesacross.core.signin.Palette;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/**
 * Everything on the page with the details of a practice. Each change answers with all of it, as it
 * is then.
 *
 * @param abn its 11 digits. Only the Super Admin changes it
 * @param version to send back with the details, so that nothing newer is overwritten
 * @param phone as it is dialled within Australia, without spaces
 * @param palette of the staff screens. It is not on the checklist
 * @param replyInbox the one in use
 * @param newReplyInbox one that waits for its code
 * @param missing the checklist
 */
@Schema(
    name = "PracticeDetails",
    requiredProperties = {"abn", "version", "name", "missing", "check"})
public record DetailsAnswer(
    String abn,
    int version,
    String name,
    String phone,
    String software,
    String colour,
    AustralianState state,
    @Schema(
            enumeration = {
              "Australia/Sydney",
              "Australia/Melbourne",
              "Australia/Brisbane",
              "Australia/Lindeman",
              "Australia/Adelaide",
              "Australia/Broken_Hill",
              "Australia/Darwin",
              "Australia/Perth",
              "Australia/Eucla",
              "Australia/Hobart",
              "Australia/Lord_Howe",
              "Pacific/Norfolk",
              "Indian/Christmas",
              "Indian/Cocos"
            })
        String timeZone,
    Palette palette,
    ReplyInbox replyInbox,
    NewReplyInbox newReplyInbox,
    List<OfPractice> missing,
    StandingAnswer check) {

  @Schema(requiredProperties = {"id", "address"})
  public record ReplyInbox(UUID id, String address) {}

  /**
   * @param codesSent to send back when another code is wanted
   * @param codeWorksUntil missing when no code works any more
   * @param emailState of the newest code. Missing when nothing is left of that email
   */
  @Schema(requiredProperties = {"id", "address", "codesSent", "codeState"})
  public record NewReplyInbox(
      UUID id,
      String address,
      int codesSent,
      AccessCodes.CodeState codeState,
      Instant codeWorksUntil,
      EmailState emailState) {}

  /** A {@link Problem} that says when another code can be sent. */
  @Schema(requiredProperties = {"type", "status", "code", "nextAt"})
  public record CodeLimitProblem(String type, int status, String code, Instant nextAt) {}

  /** A {@link Problem} that names everything to correct. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record WrongDetailsProblem(
      String type, int status, String code, List<WrongDetail> wrong) {}

  private static final String ABOUT = "about:blank";

  private static Response problem(ProblemCode problem, Object body) {
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(body).build();
  }

  static DetailsAnswer of(PracticeOverview now) {
    var details = now.details();
    var inUse = now.inbox();
    var waiting = now.newInbox();
    return new DetailsAnswer(
        now.abn().digits(),
        now.version(),
        details.name(),
        details.phone(),
        details.software(),
        details.colour(),
        details.state(),
        details.timeZone(),
        details.palette(),
        inUse == null ? null : new ReplyInbox(inUse.id(), inUse.address()),
        waiting == null
            ? null
            : new NewReplyInbox(
                waiting.id(),
                waiting.address(),
                waiting.codesSent(),
                waiting.code().state(),
                waiting.code().until(),
                waiting.emailState()),
        now.missing(),
        StandingAnswer.of(now.standing()));
  }

  static Response answer(DetailsResult result) {
    return switch (result) {
      case DetailsResult.Done(var now) -> Response.ok(of(now)).build();
      case DetailsResult.CodeLimit(var nextAt) -> {
        var problem = ProblemCode.CODE_LIMIT;
        yield problem(
            problem, new CodeLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
      }
      case DetailsResult.NotFound _ -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case DetailsResult.Wrong(var details) -> {
        var problem = ProblemCode.DETAILS_WRONG;
        yield problem(
            problem, new WrongDetailsProblem(ABOUT, problem.status(), problem.code(), details));
      }
      case DetailsResult.TimeZoneUnknown _ -> throw new ProblemException(ProblemCode.BAD_REQUEST);
      case DetailsResult.EmailWrong _ -> throw new ProblemException(ProblemCode.EMAIL_WRONG);
      case DetailsResult.AddressHopeless _ ->
          throw new ProblemException(ProblemCode.ADDRESS_HOPELESS);
      case DetailsResult.ChangedMeanwhile _ ->
          throw new ProblemException(ProblemCode.DETAILS_CHANGED);
      case DetailsResult.WrongCode _ -> throw new ProblemException(ProblemCode.WRONG_CODE);
      case DetailsResult.CodeTooOld _ -> throw new ProblemException(ProblemCode.CODE_TOO_OLD);
      case DetailsResult.TooManyTries _ -> throw new ProblemException(ProblemCode.TOO_MANY_TRIES);
    };
  }
}
