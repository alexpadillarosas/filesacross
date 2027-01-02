package com.filesacross.transfers.directory;

import java.time.Instant;
import java.util.List;

/** What came of a call to an Old Practice, or of the decision about one. */
public sealed interface CallResult {

  /**
   * Also when the same was done before. Whether the address is the one of the entry now, the state
   * of the call says.
   */
  record Done(OldPractice practice, RecordedCall call) implements CallResult {}

  /** Nothing is missing, and nothing was saved yet. This is what would be saved. */
  record CanBeRecorded(NewCall call) implements CallResult {}

  /** All of these are missing. Nothing was saved, as with everything below. */
  record Wrong(List<WrongEntryCall> fields) implements CallResult {}

  /** No such entry, or no such call of this practice. */
  record NotFound() implements CallResult {}

  /** The Super Admin must first decide whether the entry is there twice. */
  record Doubtful() implements CallResult {}

  /** Another entry is the same Old Practice, and that one stays. */
  record Merged() implements CallResult {}

  /** The Super Admin found that nobody may use the entry. */
  record Rejected() implements CallResult {}

  /**
   * It has another address already, and nothing is sent to that one any more, because emails came
   * back or were marked as spam. A call can only confirm that one again.
   */
  record AddressStopped() implements CallResult {}

  /**
   * Emails to the address that was given on the phone came back or were marked as spam, when it was
   * the one of another entry. Nobody learns whose emails those were.
   */
  record EmailStopped() implements CallResult {}

  /**
   * Emails to its address came back, but somebody wants to replace it, or the same mailbox of
   * another entry. That must be decided first. Whose proposal it is, nobody learns.
   */
  record ChangeProposed() implements CallResult {}

  /** This form recorded a call with other details before. */
  record FormUsed() implements CallResult {}

  /**
   * The practice recorded too many.
   *
   * @param nextAt when it can record the next one
   */
  record Limit(Instant nextAt) implements CallResult {}

  /** Whoever wants to decide made the call. */
  record SecondPersonNeeded() implements CallResult {}

  /** The setting says that only the Super Admin decides about calls. */
  record OnlySuperAdmin() implements CallResult {}

  /** In another way or by somebody else, or a newer call took its place. */
  record DecidedBefore() implements CallResult {}
}
