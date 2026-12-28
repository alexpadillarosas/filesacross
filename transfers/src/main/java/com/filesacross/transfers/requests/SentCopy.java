package com.filesacross.transfers.requests;

import java.time.Instant;

/** What came of downloading the copy of a Signed Form. */
public sealed interface SentCopy {

  /**
   * @param reference for the name of the file
   */
  record Made(String reference, byte[] pdf) implements SentCopy {}

  /** The Request isn't open in this browser any more, whatever the reason. */
  record NotOpen() implements SentCopy {}

  /**
   * It can't be shown: what is stored isn't what was signed, we can't read it, or nothing says who
   * signed.
   */
  record Changed() implements SentCopy {}

  /** It was downloaded too often. */
  record Limit(Instant nextAt) implements SentCopy {}
}
