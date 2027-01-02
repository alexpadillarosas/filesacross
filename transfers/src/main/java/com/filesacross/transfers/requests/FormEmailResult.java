package com.filesacross.transfers.requests;

import java.time.Instant;

/** What came of emailing a form. Except with {@link Sent}, nothing was changed. */
public sealed interface FormEmailResult {

  /** It is in the outbox, and the link before it has ended. */
  record Sent() implements FormEmailResult {}

  /**
   * Nobody can sign it now, so no code could be shown for it either.
   *
   * @param why never {@link CodeResult.Shown} or {@link CodeResult.Limit}
   */
  record NotPossible(CodeResult why) implements FormEmailResult {}

  /** Somebody else, or another press, emailed it since the page was loaded. */
  record EmailedMeanwhile() implements FormEmailResult {}

  /** It is no email address. */
  record WrongAddress() implements FormEmailResult {}

  /** An email from this practice was marked as spam there. */
  record Refused() implements FormEmailResult {}

  /**
   * Too many for the same form, or for the practice.
   *
   * @param nextAt when the next one is possible
   */
  record Limit(Instant nextAt) implements FormEmailResult {}
}
