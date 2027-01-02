package com.filesacross.transfers.requests;

/** What became of giving an Upload Link more time. */
public enum ExtendResult {
  /** It works until the day that the page offered, now or since before. */
  DONE,
  NOT_FOUND,
  /** The Request ended. */
  ENDED,
  /** The link has another end than the page showed, or the Request isn't waiting for an answer. */
  CHANGED,
  /** Its time is over, or nobody can use it any more. */
  LINK_ENDED,
  /** It works as long as any link can. */
  LONGEST
}
