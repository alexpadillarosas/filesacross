package com.filesacross.transfers.requests;

/** What came of recording an arrival. Except with {@link Done}, nothing changed. */
public sealed interface ArrivalResult {

  /** It was recorded with this route, now or before. */
  record Done() implements ArrivalResult {}

  /** Not in this practice. */
  record NotFound() implements ArrivalResult {}

  /** It ended in another way, or is something else than what the page showed. */
  record ChangedMeanwhile() implements ArrivalResult {}

  /** The files are here, so the question is whether they belong to the Patient. */
  record Received() implements ArrivalResult {}

  /** The practice has files from before that nobody has confirmed. */
  record FilesHeld() implements ArrivalResult {}
}
