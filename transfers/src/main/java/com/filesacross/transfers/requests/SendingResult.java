package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.Set;

/** What came of "Send" or "Undo". Except with {@link Done}, nothing changed. */
public sealed interface SendingResult {

  /** It is as the person wanted it, now or since before. */
  record Done() implements SendingResult {}

  /** Not in this practice. */
  record NotFound() implements SendingResult {}

  /** Something is different from what the page showed, so the person must look again. */
  record ChangedMeanwhile() implements SendingResult {}

  /** The Old Practice has another confirmed address than the page showed. */
  record AddressChanged() implements SendingResult {}

  /**
   * Its form names another entry of the Directory, and whoever sends must say first that they saw
   * both names.
   */
  record NotConfirmed() implements SendingResult {}

  /**
   * It can't be sent like this.
   *
   * @param what never empty
   */
  record Missing(Set<MissingForSending> what) implements SendingResult {}

  /** It came from the public page, and the practice must check it first. */
  record NotChecked() implements SendingResult {}

  /** It has left. */
  record Sent() implements SendingResult {}

  record Ended() implements SendingResult {}

  /**
   * Too often for one Request.
   *
   * @param nextAt when it can be sent
   */
  record Limit(Instant nextAt) implements SendingResult {}
}
