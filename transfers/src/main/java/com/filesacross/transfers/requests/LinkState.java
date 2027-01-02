package com.filesacross.transfers.requests;

/** What an Upload Link is good for at this moment. */
public enum LinkState {
  WORKS,
  /** Not now, and perhaps later. */
  ON_HOLD,
  /** Never again: the Request ended or is with somebody else, or the link was replaced. */
  ENDED,
  /** Never again, because the practice doesn't want the Record any more. */
  STOPPED,
  /** After too many wrong codes, until Staff unlock it. */
  LOCKED,
  /** Never again, because its time is over, or was when the Request ended. */
  EXPIRED,
  /**
   * Its time is over too, but whoever began to send files before that can finish: see {@link
   * Finishing}. Nothing new can begin.
   */
  FINISHING,
  /**
   * The practice has the Record, but a file was left out of it. For some days the link works only
   * for adding that: {@link MissingFiles} says what it allows.
   */
  ADDING;

  /** Whether it can't work again, whatever happens. */
  boolean isOver() {
    return this == ENDED || this == STOPPED || this == EXPIRED;
  }
}
