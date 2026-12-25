package com.filesacross.server.staff;

import com.filesacross.core.signin.PasskeyCheck.PasskeyAnswer;
import com.filesacross.core.signin.PasskeyResult;
import com.filesacross.core.signin.PasskeyResult.Done;
import com.filesacross.core.signin.PasskeyResult.Not;
import com.filesacross.core.signin.Passkeys;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/** What the pages for passkeys have in common. Every binary value is Base64 for web addresses. */
final class PasskeyAnswers {

  /**
   * What the browser needs to use a passkey.
   *
   * @param allowed the passkeys that can answer. Empty for whichever the device has
   */
  @Schema(requiredProperties = {"challenge", "address", "allowed", "seconds"})
  public record PasskeyQuestion(
      String challenge, String address, List<String> allowed, long seconds) {

    static PasskeyQuestion of(Passkeys.Question question) {
      return new PasskeyQuestion(
          question.challenge(), question.address(), question.allowed(), question.seconds());
    }
  }

  /**
   * What the browser needs to make a passkey.
   *
   * @param owner what the device keeps about the person
   * @param algorithms by their numbers, the preferred one first
   * @param present a device that has one of these makes no other
   */
  @Schema(
      requiredProperties = {
        "challenge",
        "address",
        "owner",
        "email",
        "algorithms",
        "present",
        "seconds"
      })
  public record NewPasskeyQuestion(
      String challenge,
      String address,
      String owner,
      String email,
      List<Integer> algorithms,
      List<String> present,
      long seconds) {

    static NewPasskeyQuestion of(Passkeys.NewQuestion question) {
      return new NewPasskeyQuestion(
          question.challenge(),
          question.address(),
          question.owner(),
          question.email(),
          question.algorithms(),
          question.present(),
          question.seconds());
    }
  }

  /**
   * What the browser got from the device.
   *
   * @param userHandle whose passkey the device says it is. Without it, the passkey can't be used
   *     here
   */
  @Schema(requiredProperties = {"credential", "clientData", "authenticatorData", "signature"})
  public record PasskeyUse(
      String credential,
      String clientData,
      String authenticatorData,
      String signature,
      String userHandle) {

    PasskeyAnswer answer() {
      return new PasskeyAnswer(credential, clientData, authenticatorData, signature, userHandle);
    }
  }

  @Schema(requiredProperties = {"name", "clientData", "attestation"})
  public record NewPasskeyRequest(String name, String clientData, String attestation) {}

  @Schema(requiredProperties = "id")
  public record AddedPasskey(UUID id) {}

  private PasskeyAnswers() {}

  static <T> T valueOf(PasskeyResult<T> result) {
    return switch (result) {
      case Done<T>(var value) -> value;
      case Not<T>(var problem) ->
          throw new ProblemException(
              switch (problem) {
                case REFUSED -> ProblemCode.SIGN_IN_REFUSED;
                case ADDRESS_BLOCKED -> ProblemCode.TOO_MANY_TRIES;
                case LINK_REFUSED -> ProblemCode.LINK_REFUSED;
                case NAME_MISSING -> ProblemCode.NAME_MISSING;
                case NAME_TOO_LONG -> ProblemCode.NAME_TOO_LONG;
                case TOO_MANY -> ProblemCode.PASSKEYS_FULL;
                case TOO_FEW -> ProblemCode.PASSKEY_NEEDED;
                case NOT_FOUND -> ProblemCode.NOT_FOUND;
                case QUESTION_ENDED -> ProblemCode.QUESTION_ENDED;
                case UNSUITABLE -> ProblemCode.PASSKEY_UNSUITABLE;
                case LIST_CHANGED -> ProblemCode.LIST_CHANGED;
              });
    };
  }
}
