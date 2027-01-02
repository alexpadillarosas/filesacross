package com.filesacross.transfers.requests;

import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.ScanStore.Content;
import java.time.Instant;

/** What came of opening the scan of a form on paper with an Upload Link. */
public sealed interface SentScan {

  /**
   * @param reference for the name of the file
   * @param content whoever gets it closes it
   */
  record Opened(String reference, FileKind kind, Content content) implements SentScan {}

  /** The Request isn't open in this browser any more, whatever the reason. */
  record NotOpen() implements SentScan {}

  /** There is none to show: what is stored isn't what was confirmed, or nobody signed on paper. */
  record Changed() implements SentScan {}

  /** It was opened too often. */
  record Limit(Instant nextAt) implements SentScan {}
}
