package com.filesacross.transfers.requests;

import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.ScanStore.Content;
import java.time.Instant;

/** What came of opening the scan of a form on paper. */
public sealed interface PaperLookResult {

  /**
   * @param reference for the name of the file
   * @param content whoever gets it closes it
   */
  record Opened(String reference, FileKind kind, Content content) implements PaperLookResult {}

  /** There is none that came through every check, or not any more. */
  record NotFound() implements PaperLookResult {}

  /** What is stored isn't what was confirmed. The Super Admin knows. */
  record Changed() implements PaperLookResult {}

  /** The person, or the Old Practice, opened too many. */
  record Limit(Instant nextAt) implements PaperLookResult {}
}
