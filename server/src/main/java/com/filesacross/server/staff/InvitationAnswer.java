package com.filesacross.server.staff;

import com.filesacross.core.invitations.InvitationResult;
import com.filesacross.core.invitations.InvitationResult.WrongField;
import com.filesacross.core.invitations.Invitations.Cancelled;
import com.filesacross.server.staff.PracticeResource.PersonAnswer;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/** What came of an invitation, with the same answers for the Super Admin and a Practice Admin. */
final class InvitationAnswer {

  private static final String ABOUT = "about:blank";

  /** A {@link Problem} that names everything to correct. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record WrongInvitationProblem(
      String type, int status, String code, List<WrongField> wrong) {}

  /** A {@link Problem} that says when the practice can send another invitation. */
  @Schema(requiredProperties = {"type", "status", "code", "nextAt"})
  public record InvitationLimitProblem(String type, int status, String code, Instant nextAt) {}

  private InvitationAnswer() {}

  static Response of(InvitationResult result) {
    return switch (result) {
      case InvitationResult.Sent(var person) -> Response.ok(PersonAnswer.of(person)).build();
      case InvitationResult.Wrong(var fields) -> {
        var problem = ProblemCode.INVITATION_WRONG;
        yield problem(
            problem, new WrongInvitationProblem(ABOUT, problem.status(), problem.code(), fields));
      }
      case InvitationResult.Limit(var nextAt) -> {
        var problem = ProblemCode.INVITATION_LIMIT;
        yield problem(
            problem, new InvitationLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
      }
      case InvitationResult.NotFound _ -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case InvitationResult.EmailWrong _ -> throw new ProblemException(ProblemCode.EMAIL_WRONG);
      case InvitationResult.EmailTaken _ -> throw new ProblemException(ProblemCode.EMAIL_TAKEN);
      case InvitationResult.FormUsed _ -> throw new ProblemException(ProblemCode.FORM_USED);
      case InvitationResult.Ended _ -> throw new ProblemException(ProblemCode.INVITATION_ENDED);
    };
  }

  private static Response problem(ProblemCode problem, Object body) {
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(body).build();
  }

  static void check(Cancelled result) {
    switch (result) {
      case DONE -> {
        // nothing to say
      }
      case NOT_FOUND -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case JOINED -> throw new ProblemException(ProblemCode.INVITATION_ENDED);
    }
  }
}
