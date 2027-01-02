package com.filesacross.core.practices;

/** What became of stopping a practice, or of letting it go on. */
public sealed interface StopResult {

  /**
   * Also when it was so already, by a try whose answer was lost or in another window.
   *
   * @param practice as it is after that, so somebody can have changed it again
   * @param isNew whether this try did it
   */
  record Done(StopsOverview practice, boolean isNew) implements StopResult {}

  record NotFound() implements StopResult {}

  record ReasonMissing() implements StopResult {}

  record ReasonTooLong() implements StopResult {}

  /** Nobody said that every sign-in that must be reset was reset. */
  record ResetsNotConfirmed() implements StopResult {}

  /** The page showed another one. */
  record ChangedMeanwhile() implements StopResult {}
}
