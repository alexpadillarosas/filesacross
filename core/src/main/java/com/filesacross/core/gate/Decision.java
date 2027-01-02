package com.filesacross.core.gate;

/** The answer of the {@link Gate}: allowed, or the reason why not. */
public enum Decision {
  ALLOWED,
  NOT_SIGNED_IN,
  NOT_ALLOWED,
  /** The Super Admin doesn't act in that practice any more, so nothing of it can be changed. */
  HELP_ENDED,
  PRACTICE_SUSPENDED,
  PRODUCT_OFF,
  /**
   * A check that the practice is genuine is missing: {@link PracticeState#missingChecks}. For work
   * that needs only {@link PracticeState#wasChecked}, there never were all of them.
   */
  PRACTICE_NOT_CHECKED,
  /**
   * The practice can't go on, and whoever asks hasn't shown yet that it is their business why: a
   * {@link Caller.GrantHolder} before the right answer.
   */
  NOT_POSSIBLE_NOW
}
