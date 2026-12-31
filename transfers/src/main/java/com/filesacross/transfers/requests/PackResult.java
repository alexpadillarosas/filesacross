package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.DirectoryEntry;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * What came of preparing or changing a SigningPack. Except with {@link Done}, nothing was saved.
 */
public sealed interface PackResult {

  /** Also when the same was saved before. */
  record Done(SigningPack pack) implements PackResult {}

  /**
   * All of these must be corrected.
   *
   * @param mostOldPractices that one form may name
   */
  record Wrong(Set<WrongRequest> fields, int mostOldPractices) implements PackResult {}

  /** At least one of these open Requests for the same Patient wasn't shown yet. */
  record Exists(List<ExistingRequest> requests) implements PackResult {}

  /** This form prepared these before, with other details, or somebody has changed them since. */
  record FormUsed(List<ExistingRequest> requests) implements PackResult {}

  /** Not in this practice. */
  record NotFound() implements PackResult {}

  /** The Directory has no such entry. */
  record NoSuchOldPractice() implements PackResult {}

  /**
   * One that was chosen newly is the same Old Practice as another entry, which stays. Or it is that
   * one, and the form names the other one already.
   */
  record Merged(DirectoryEntry chosen, DirectoryEntry staying) implements PackResult {}

  /** FilesAcross didn't accept one that was chosen newly. */
  record Rejected(DirectoryEntry chosen) implements PackResult {}

  /** Somebody, or another window, saved something since the page was loaded. */
  record ChangedMeanwhile() implements PackResult {}

  /** What was signed can't be changed. */
  record Signed() implements PackResult {}

  /** Every Request of it ended. */
  record Ended() implements PackResult {}

  /**
   * The practice started too many Requests.
   *
   * @param nextAt when these can be started
   */
  record Limit(Instant nextAt) implements PackResult {}

  /**
   * It said the same already, and the person opened too many Requests to see it.
   *
   * @param nextAt when the next one can be opened
   */
  record OpeningLimit(Instant nextAt) implements PackResult {}
}
