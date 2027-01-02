package com.filesacross.transfers.requests;

/**
 * Why an Old Practice gets no other reminder, or none now. That a mailbox gets no more on one day
 * isn't here: it would tell a practice that others write to it too.
 */
public enum NoReminder {
  /** One was made, and leaves today or never. */
  LEAVING,
  /**
   * So many were sent as the practice wants, or the link ends too soon for another one. Without an
   * answer they count as run out after the same time again.
   */
  LAST_SENT,
  RAN_OUT,
  /** The practice chose that none is sent, and the Old Practice can still answer in time. */
  NONE_WANTED,
  /** The same, and nobody answered in time. */
  TIME_OVER,
  /** Its link is locked after too many wrong codes. */
  LOCKED,
  /** Somebody wants to replace the address, or the Old Practice may be there twice. */
  ON_HOLD,
  /**
   * Nobody can open the page of a Request then, so nobody reads this today. It is here so that the
   * plan is never wrong.
   */
  SUSPENDED,
  /** It isn't the confirmed one any more, or emails to it came back. */
  ADDRESS,
  /** The server can't make the link again. */
  NOT_POSSIBLE,
  /** The time of the link is over, also while the Old Practice still finishes. */
  LINK_OVER
}
