package com.filesacross.transfers.requests;

/** Why nobody can give the link of a Request more time. */
public enum NoExtension {
  /** It works as long as any link can. */
  LONGEST,
  /** Its time is over, and the Old Practice still finishes what it began before. */
  FINISHING,
  /** Its time is over, so the Request closes by itself soon. */
  OVER,
  /** Its address isn't right any more. The Request can be sent again until the same day. */
  NO_LINK
}
