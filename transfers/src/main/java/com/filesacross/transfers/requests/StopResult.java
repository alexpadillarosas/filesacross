package com.filesacross.transfers.requests;

/** What came of withdrawing or closing a Request. Except with {@link Done}, nothing changed. */
public sealed interface StopResult {

  /** It ended like this, now or before. */
  record Done() implements StopResult {}

  /** Not in this practice. */
  record NotFound() implements StopResult {}

  record Wrong(WrongClosing why) implements StopResult {}

  /** What it is now means something else than what the page showed when the person decided. */
  record ChangedMeanwhile() implements StopResult {}

  /** It ended before in another way, or for another reason. */
  record Ended() implements StopResult {}

  /** The Record has arrived, so the question is whether it belongs to the Patient. */
  record Received() implements StopResult {}
}
