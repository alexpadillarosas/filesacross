package com.filesacross.core.people;

import com.filesacross.core.invitations.Invitations.Person;
import java.time.Instant;

/** What came of resetting somebody. Except with {@link Done}, nothing changed. */
public sealed interface ResetResult {

  /**
   * The email with the link waits in the outbox. Also when somebody, or a try whose answer was
   * lost, did the same since the page was shown. Then nothing more is sent.
   */
  record Done(Person person) implements ResetResult {}

  /** Nobody like that in this practice. */
  record NotFound() implements ResetResult {}

  /** The practice has no checked phone number to call, so no Practice Admin can be reset. */
  record NumberNotChecked() implements ResetResult {}

  /** No call was recorded for this reset, or it was too long ago. */
  record CallNeeded() implements ResetResult {}

  /** The last email of this reset found no mailbox, or was marked as spam. */
  record AddressHopeless() implements ResetResult {}

  /**
   * Too many links were sent within a day.
   *
   * @param nextAt when another one can be sent
   */
  record Limit(Instant nextAt) implements ResetResult {}
}
