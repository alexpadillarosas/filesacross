package com.filesacross.transfers.requests;

import java.time.Instant;
import java.time.LocalDate;

/**
 * What came of putting a call off, or of saying that somebody made it. Except with {@link Done},
 * nothing changed. All days are days at the practice.
 */
public sealed interface CallAgainResult {

  /** It is as the person wanted it, now or since before. */
  record Done() implements CallAgainResult {}

  /** Not in this practice, or not about this Request. */
  record NotFound() implements CallAgainResult {}

  /** Other calls wait than the page showed, or none any more, so the person must look again. */
  record ChangedMeanwhile() implements CallAgainResult {}

  /**
   * @param first that is possible
   * @param last as above
   */
  record DayWrong(WrongDay why, LocalDate first, LocalDate last) implements CallAgainResult {}

  /**
   * Too often for one Request.
   *
   * @param nextAt when it is possible again
   */
  record Limit(Instant nextAt) implements CallAgainResult {}
}
