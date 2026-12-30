package com.filesacross.transfers.directory;

import java.time.Instant;
import java.util.List;

/** What came of a proposal to replace an address, or of a decision about one. */
public sealed interface ChangeResult {

  /** Also when the same was done before. What became of it, its state says. */
  record Done(OldPractice practice, ProposedChange change) implements ChangeResult {}

  /**
   * Nothing is missing, and nothing was saved yet. This is what would be saved.
   *
   * @param oldEmail the address that it would replace
   */
  record CanBeProposed(String oldEmail, NewCall call) implements ChangeResult {}

  /** All of these are missing. Nothing was saved, as with everything below. */
  record Wrong(List<WrongEntryCall> fields) implements ChangeResult {}

  /** No such entry, or no such proposal of this practice. */
  record NotFound() implements ChangeResult {}

  /** The entry has no address yet, so a first call can give it one. */
  record NothingToReplace() implements ChangeResult {}

  /** The entry has this address already. */
  record SameAddress() implements ChangeResult {}

  /** The entry has another address by now than the one that whoever proposes this saw. */
  record AddressChanged() implements ChangeResult {}

  /** The Super Admin must first decide whether the entry is there twice. */
  record Doubtful() implements ChangeResult {}

  /** One waits already. Whose it is, nobody says. */
  record OneWaits() implements ChangeResult {}

  /** Emails to the new address came back or were marked as spam. As for a call. */
  record EmailStopped() implements ChangeResult {}

  /** The new address belongs to the own practice: its Reply Inbox, or somebody in it. */
  record OwnEmail() implements ChangeResult {}

  /** This form recorded something else before. */
  record FormUsed() implements ChangeResult {}

  /**
   * The practice recorded too many calls. A proposal counts as one.
   *
   * @param nextAt when it can record the next one
   */
  record Limit(Instant nextAt) implements ChangeResult {}

  /** Whoever wants to approve it proposed it. */
  record SecondPersonNeeded() implements ChangeResult {}

  /** Whoever wants to take it back didn't propose it. They can reject it. */
  record NotTheProposer() implements ChangeResult {}

  /** The setting says that only the Super Admin decides. */
  record OnlySuperAdmin() implements ChangeResult {}

  /** In another way or by somebody else, or the time to decide is over. */
  record DecidedBefore() implements ChangeResult {}

  /** The entry has another address since, which must be reversed first. */
  record NotTheLast() implements ChangeResult {}
}
