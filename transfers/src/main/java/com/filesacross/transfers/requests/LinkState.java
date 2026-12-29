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
  LOCKED;

  /** Whether it can't work again, whatever happens. */
  boolean isOver() {
    return this == ENDED || this == STOPPED;
  }
}
