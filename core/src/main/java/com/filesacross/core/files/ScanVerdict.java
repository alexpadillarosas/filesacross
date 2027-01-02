package com.filesacross.core.files;

import com.filesacross.core.files.ScanResults.Result;
import java.util.Set;

/**
 * What a result of the scanner means (AD-8). There is one combination of words that lets a file go
 * on. The words are those of Amazon GuardDuty Malware Protection for S3, as its guide listed them
 * in December 2026, and everything else, also a word that comes later, changes nothing.
 */
enum ScanVerdict {
  PASSED(null),
  VIRUS(RefusedWhy.VIRUS),
  PASSWORD(RefusedWhy.PASSWORD),
  TOO_MUCH(RefusedWhy.TOO_MUCH),
  NOT_SCANNABLE(RefusedWhy.NOT_SCANNABLE),
  /** The file waits, and a new scan is asked for when its time is over. */
  UNDECIDED(null);

  private static final Set<String> LIMITS =
      Set.of(
          "OBJECT_SIZE_LIMIT_EXCEEDED",
          "EXTRACTED_FILE_LIMIT_EXCEEDED",
          "EXTRACTED_LEVEL_LIMIT_EXCEEDED",
          "EXTRACTED_BYTE_LIMIT_EXCEEDED",
          "EXTRACTION_RATIO_LIMIT_EXCEEDED");

  private final RefusedWhy why;

  ScanVerdict(RefusedWhy why) {
    this.why = why;
  }

  /** Null when the file isn't refused. */
  RefusedWhy why() {
    return why;
  }

  static ScanVerdict of(Result result) {
    if (result.result().equals("THREATS_FOUND")) {
      return VIRUS;
    }
    if (result.status().equals("COMPLETED")
        && result.result().equals("NO_THREATS_FOUND")
        && result.reasons().isEmpty()) {
      return PASSED;
    }
    // Whatever the status is: with this word it never passes, so a new scan would say it again.
    if (result.result().equals("UNSUPPORTED")) {
      if (result.reasons().contains("PASSWORD_PROTECTED")) {
        return PASSWORD;
      }
      return result.reasons().stream().anyMatch(LIMITS::contains) ? TOO_MUCH : NOT_SCANNABLE;
    }
    return UNDECIDED;
  }
}
