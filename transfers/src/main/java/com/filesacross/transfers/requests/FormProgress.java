package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants;
import com.filesacross.core.gate.SigningDevice;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * How far the form got on the tablet or the phone, for the people of the practice.
 *
 * @param form names the opening that this is about, as the answer with its code did. Null when
 *     there was none
 * @param device that its code was shown for. As above
 * @param codeUntil when the code stops working. Null when none works
 * @param correction what the Patient said is wrong, until somebody corrects the details or shows
 *     another code. Null when nothing is
 * @param emailed the last link that was emailed, or null when none was
 */
public record FormProgress(
    UUID form,
    SigningDevice device,
    Stage stage,
    Instant codeUntil,
    FormProblem correction,
    Emailed emailed) {

  /** What became of a link that was emailed. */
  public enum FormLinkState {
    SENT,
    /** Somebody gave the right date of birth. Nobody has signed. */
    OPENED,
    SIGNED,
    /** After too many wrong dates of birth. */
    LOCKED,
    /** Whoever read the form said that something is wrong. */
    RETURNED,
    /** Staff changed what the form says. */
    CHANGED,
    /** The link opens nothing until Staff correct the Old Practices on the form. */
    BLOCKED,
    /** The sign-in of whoever sent it was reset. */
    ACCESS_ENDED,
    /** Its time is over, or nothing waits for it any more. */
    ENDED
  }

  /**
   * The address isn't here, because nobody is recorded for this: see {@link OpenedRequest}.
   *
   * @param form names the link, and is no secret
   * @param by who sent it, or null when that person has no name
   * @param until the last whole day on which it works, or today when none is left
   * @param endsSoon whether it still works, but only for a short time
   * @param problem what went wrong with the email, or null when nothing is known, or when it
   *     doesn't matter any more
   */
  public record Emailed(
      UUID form,
      Instant at,
      String by,
      LocalDate until,
      boolean endsSoon,
      FormLinkState state,
      FormEmailProblem problem) {}

  public enum Stage {
    /** Nothing that anybody must know. */
    NOT_OPEN,
    /** Nobody scanned the code yet. */
    CODE_SHOWN,
    /** Nobody used the code in time. */
    CODE_TOO_OLD,
    /** The device asks for the date of birth. */
    OPENED,
    /** The Patient sees the form. */
    READING,
    /** What was signed is stored, and nothing waits for this form any more. */
    SIGNED,
    TIMED_OUT,
    /** After too many wrong dates of birth. */
    LOCKED,
    /**
     * Somebody left the page, or scanned another code with the device. Or there is nothing to sign
     * any more.
     */
    CLOSED
  }

  /**
   * @param hasEnded whether every Request of it did. Then its code opens nothing, and an open form
   *     closes as soon as the device asks
   */
  static FormProgress of(
      Grants.Newest newest, FormProblem correction, boolean hasEnded, Emailed emailed) {
    var stage = hasEnded && newest.reason() == null ? Stage.CLOSED : stageOf(newest);
    return new FormProgress(
        newest.grant(),
        newest.purpose().device(),
        stage,
        stage == Stage.CODE_SHOWN ? newest.codeUntil() : null,
        correction,
        emailed);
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
      // Only an emailed link ends because of a change.
      case REPLACED, RETURNED, CHANGED -> Stage.NOT_OPEN;
      // The page says that the others can still be signed on a screen.
      case SIGNED_ON_PAPER -> Stage.NOT_OPEN;
    };
  }
}
