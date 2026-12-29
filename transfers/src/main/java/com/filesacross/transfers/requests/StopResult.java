package com.filesacross.transfers.requests;

/** What came of withdrawing or closing a Request. Except with {@link Done}, nothing changed. */
public sealed interface StopResult {

  /** It ended like this, now or before. */
  record Done() implements StopResult {}

  /** Not in this practice. */
  record NotFound() implements StopResult {}

  record Wrong(WrongClosing why) implements StopResult {}

  /** It has another status than the page showed, so the person was told something else. */
  record ChangedMeanwhile() implements StopResult {}

  /** It ended before in another way, or for another reason. */
  record Ended() implements StopResult {}

  /** It was sent, and the Old Practice hasn't refused it. That is another matter. */
  record Sent() implements StopResult {}
}
