package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.Code;
import java.time.Instant;

/** What came of showing a code for the tablet. Except with {@link Shown}, nothing was changed. */
public sealed interface CodeResult {

  record Shown(Code code) implements CodeResult {}

  /** Not in this practice. */
  record NotFound() implements CodeResult {}

  record Signed() implements CodeResult {}

  /** Every Request of it ended. */
  record Ended() implements CodeResult {}

  /**
   * Too many codes for the same form.
   *
   * @param nextAt when the next one is possible
   */
  record Limit(Instant nextAt) implements CodeResult {}
}
