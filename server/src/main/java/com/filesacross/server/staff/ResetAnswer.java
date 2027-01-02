package com.filesacross.server.staff;

import com.filesacross.core.people.ResetResult;
import com.filesacross.core.people.SignInResets.Seen;
import com.filesacross.server.staff.PracticeResource.PersonAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/** What came of a reset, with the same answers for the Super Admin and a Practice Admin. */
final class ResetAnswer {

  /**
   * What the page showed, so that a repeated request sends nothing more.
   *
   * @param timesSent of the person
   * @param open whether the person still had to set up the sign-in after an earlier reset
   */
  @Schema(requiredProperties = {"timesSent", "open"})
  public record ResetRequest(Integer timesSent, Boolean open) {}

  /** A {@link Problem} that says when another link can be sent. */
  @Schema(requiredProperties = {"type", "status", "code", "nextAt"})
  public record ResetLimitProblem(String type, int status, String code, Instant nextAt) {}

  private ResetAnswer() {}

  static Seen seen(ResetRequest request) {
    var typed = ProblemException.unlessPresent(request);
    return new Seen(
        ProblemException.unlessPresent(typed.timesSent()),
        ProblemException.unlessPresent(typed.open()));
  }

  static Response of(ResetResult result) {
    return switch (result) {
      case ResetResult.Done(var person) -> Response.ok(PersonAnswer.of(person)).build();
      case ResetResult.NotFound _ -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case ResetResult.NumberNotChecked _ ->
          throw new ProblemException(ProblemCode.NUMBER_NOT_CHECKED);
      case ResetResult.CallNeeded _ -> throw new ProblemException(ProblemCode.CALL_NEEDED);
      case ResetResult.AddressHopeless _ ->
          throw new ProblemException(ProblemCode.ADDRESS_HOPELESS);
      case ResetResult.Limit(var nextAt) -> {
        var problem = ProblemCode.RESET_LIMIT;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(new ResetLimitProblem("about:blank", problem.status(), problem.code(), nextAt))
            .build();
      }
    };
  }
}
