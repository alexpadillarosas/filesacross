package com.filesacross.transfers.requests;

/** What came of opening a closed Request again. Except with {@link Done}, nothing changed. */
public sealed interface ReopenResult {

  /** It is open again, now or since a moment ago. */
  record Done() implements ReopenResult {}

  /** Not in this practice, or deleted meanwhile. */
  record NotFound() implements ReopenResult {}

  /** It isn't the end that the page showed, or it went on since. */
  record ChangedMeanwhile() implements ReopenResult {}

  record Refused(NotReopened why) implements ReopenResult {}
}
