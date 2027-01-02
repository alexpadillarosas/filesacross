package com.filesacross.transfers.requests;

import java.time.Instant;

/** What came of opening a Signed Form. */
public sealed interface SignedFormResult {

  /**
   * Exactly what was signed.
   *
   * @param content a web page that is only ever saved, and never shown by us
   */
  record Opened(byte[] content) implements SignedFormResult {}

  /** The pack isn't in this practice, or nobody signed it here. */
  record NotFound() implements SignedFormResult {}

  /** What is stored isn't what was signed. The Super Admin knows. */
  record Changed() implements SignedFormResult {}

  /**
   * The person opened too many.
   *
   * @param nextAt when the next one can be opened
   */
  record Limit(Instant nextAt) implements SignedFormResult {}
}
