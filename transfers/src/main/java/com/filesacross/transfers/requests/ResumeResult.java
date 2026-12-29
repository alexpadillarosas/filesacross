package com.filesacross.transfers.requests;

/** What came of "Resume". Except with {@link #DONE}, nothing changed. */
public enum ResumeResult {
  /** The Old Practice can go on, now or since before. */
  DONE,
  /** Not in this practice. */
  NOT_FOUND,
  /** There is another answer than the page showed, or the Request went on since then. */
  CHANGED,
  /** The Request ended. */
  ENDED,
  /** Its link is over, so the Old Practice could do nothing with it. */
  LINK_ENDED
}
