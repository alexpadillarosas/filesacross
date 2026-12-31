package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.Code;
import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;

/** What came of showing a code. Except with {@link Shown}, nothing was changed. */
public sealed interface CodeResult {

  record Shown(Code code) implements CodeResult {}

  /** Not in this practice. */
  record NotFound() implements CodeResult {}

  record Signed() implements CodeResult {}

  /** Every Request of it ended. */
  record Ended() implements CodeResult {}

  /** FilesAcross didn't accept this Old Practice, so Staff must choose another one first. */
  record Rejected(DirectoryEntry oldPractice) implements CodeResult {}

  /**
   * The form names one Old Practice under two names, so Staff must take one of them away first.
   *
   * @param merged one that was merged
   * @param other the one that stays, or another one that was merged with it
   */
  record SameTwice(DirectoryEntry merged, DirectoryEntry other) implements CodeResult {}

  /**
   * Too many codes for the same form.
   *
   * @param nextAt when the next one is possible
   */
  record Limit(Instant nextAt) implements CodeResult {}
}
