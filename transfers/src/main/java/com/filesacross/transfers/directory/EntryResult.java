package com.filesacross.transfers.directory;

import java.time.Instant;
import java.util.List;

/** What came of the details of a new entry. Except with {@link Added}, nothing was saved. */
public sealed interface EntryResult {

  /** Also when the same form added it before. */
  record Added(DirectoryEntry entry) implements EntryResult {}

  /**
   * Nothing is wrong, and nothing was saved yet.
   *
   * @param entry exactly what would be saved
   * @param similar the entries that look like it, the most similar first
   * @param more whether others look like it too
   */
  record CanBeAdded(NewEntry entry, List<DirectoryEntry> similar, boolean more)
      implements EntryResult {}

  /** All of these must be corrected. */
  record Wrong(List<WrongEntry> fields) implements EntryResult {}

  /**
   * At least one of these wasn't shown yet to the person who adds it.
   *
   * @param more whether others look like it too
   */
  record Similar(List<DirectoryEntry> entries, boolean more) implements EntryResult {}

  /**
   * This form added an entry with other details before.
   *
   * @param entry that one
   */
  record FormUsed(DirectoryEntry entry) implements EntryResult {}

  /**
   * The practice added too many.
   *
   * @param nextAt when it can add the next one
   */
  record Limit(Instant nextAt) implements EntryResult {}
}
