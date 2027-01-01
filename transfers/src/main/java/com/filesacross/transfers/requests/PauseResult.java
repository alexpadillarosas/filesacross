package com.filesacross.transfers.requests;

import java.time.Instant;
import java.time.LocalDate;

/**
 * What came of pausing the reminders of a Request, or of ending that. Except with {@link Done},
 * nothing changed. All days are days at the Old Practice.
 */
public sealed interface PauseResult {

  /** It is as the person wanted it, now or since before. */
  record Done() implements PauseResult {}

  /** Not in this practice. */
  record NotFound() implements PauseResult {}

  /** Something is different from what the page showed, so the person must look again. */
  record ChangedMeanwhile() implements PauseResult {}

  /** The Request itself. */
  record Ended() implements PauseResult {}

  /** Nobody can use the link any more. */
  record LinkEnded() implements PauseResult {}

  /** The reason is longer than it can be. */
  record TooLong() implements PauseResult {}

  /**
   * @param first that is possible
   * @param last as above, also when the link must be extended for it
   */
  record DayWrong(WrongDay why, LocalDate first, LocalDate last) implements PauseResult {}

  /**
   * It is possible, but only with a longer link, and the person hasn't said yes to this day.
   *
   * @param end the last day of the link as it is
   * @param newEnd its last day afterwards
   * @param latest the last day for which it can stay as it is, or null when there is none
   */
  record LinkTooShort(LocalDate end, LocalDate newEnd, LocalDate latest) implements PauseResult {}

  /**
   * Too often for one Request.
   *
   * @param nextAt when it is possible again
   */
  record Limit(Instant nextAt) implements PauseResult {}
}
