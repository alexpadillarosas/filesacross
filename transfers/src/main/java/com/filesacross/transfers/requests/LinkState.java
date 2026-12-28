package com.filesacross.transfers.requests;

/** What an Upload Link is good for at this moment. */
public enum LinkState {
  WORKS,
  /** Not now, and perhaps later. */
  ON_HOLD,
  /** Never again: the Request ended or is with somebody else, or the link was replaced. */
  ENDED,
  /** After too many wrong codes, until Staff unlock it. */
  LOCKED
}
