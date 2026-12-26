package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants;
import java.time.Instant;
import java.util.UUID;

/**
 * How far the form got on the tablet, for the people of the practice.
 *
 * @param form names the opening that this is about, as the answer with its code did. Null when
 *     there was none
 * @param codeUntil when the code stops working. Null when none works
 * @param correction what the Patient said is wrong, until somebody corrects the details or shows
 *     another code. Null when nothing is
 */
public record FormProgress(UUID form, Stage stage, Instant codeUntil, FormProblem correction) {

  public enum Stage {
    /** Nothing that anybody must know. */
    NOT_OPEN,
    /** Nobody scanned the code yet. */
    CODE_SHOWN,
    /** Nobody used the code in time. */
    CODE_TOO_OLD,
    /** The tablet asks for the date of birth. */
    OPENED,
    /** The Patient sees the form. */
    READING,
    /** What was signed is stored, and nothing waits for this form any more. */
    SIGNED,
    TIMED_OUT,
    /** After too many wrong dates of birth. */
    LOCKED,
    /**
     * Somebody left the page, or scanned another code with the tablet. Or there is nothing to sign
     * any more.
     */
    CLOSED
  }

  /**
   * @param hasEnded whether every Request of it did. Then its code opens nothing, and an open form
   *     closes as soon as the tablet asks
   */
  static FormProgress of(Grants.Newest newest, FormProblem correction, boolean hasEnded) {
    var stage = hasEnded && newest.reason() == null ? Stage.CLOSED : stageOf(newest);
    return new FormProgress(
        newest.grant(), stage, stage == Stage.CODE_SHOWN ? newest.codeUntil() : null, correction);
  }

  private static Stage stageOf(Grants.Newest newest) {
    return switch (newest.reason()) {
      case null -> {
        if (newest.isConfirmed()) {
          yield Stage.READING;
        }
        yield newest.isOpened() ? Stage.OPENED : Stage.CODE_SHOWN;
      }
      case SIGNED -> Stage.SIGNED;
      case UNUSED -> Stage.CODE_TOO_OLD;
      case TIMED_OUT -> Stage.TIMED_OUT;
      case WRONG_ANSWERS -> Stage.LOCKED;
      case LEFT, OTHER_CODE, NOT_POSSIBLE -> Stage.CLOSED;
      // Of a code that nobody used, nobody must know.
      case ACCESS_ENDED -> newest.isOpened() ? Stage.CLOSED : Stage.NOT_OPEN;
      case REPLACED, RETURNED -> Stage.NOT_OPEN;
    };
  }
}
