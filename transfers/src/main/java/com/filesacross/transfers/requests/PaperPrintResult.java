package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;
import java.util.UUID;

/** What came of printing a form. Only the first one did something. */
public sealed interface PaperPrintResult {

  /**
   * @param version that stands on it. The same for the same words and facts
   * @param oldPractice the only one that is on it
   * @param place which one of those that still wait for a signature this is, from 1 on
   * @param of how many there are
   * @param next the Request that comes after it, or null. Like the two before, it isn't on the
   *     paper
   */
  record Printed(
      String reference,
      int version,
      DirectoryEntry oldPractice,
      PaperText text,
      int place,
      int of,
      UUID next)
      implements PaperPrintResult {}

  /** The Request isn't in this practice. */
  record NotFound() implements PaperPrintResult {}

  /** It waits for no signature: somebody signed it, or it ended. */
  record NotWaiting() implements PaperPrintResult {}

  /**
   * Staff must take an Old Practice away first, as before a signature on a screen.
   *
   * @param isFrozen whether nobody can change the form any more, so that only closing a Request
   *     helps
   */
  record Rejected(boolean isFrozen) implements PaperPrintResult {}

  /** As above: two of them are the same. */
  record SameTwice(boolean isFrozen) implements PaperPrintResult {}

  /**
   * This person has opened too many Requests today. Then nothing was recorded.
   *
   * @param nextAt when they can open the next one
   */
  record Limit(Instant nextAt) implements PaperPrintResult {}
}
