package com.filesacross.transfers.requests;

import java.util.Set;

/** What came of confirming a scan. Only after the first one, somebody signed. */
public sealed interface PaperConfirmResult {

  /** Also when the same was said before. */
  record Confirmed() implements PaperConfirmResult {}

  /** The Request isn't in this practice. */
  record NotFound() implements PaperConfirmResult {}

  /** The Request went on, or ended, or its details are for somebody else who signs. */
  record Closed() implements PaperConfirmResult {}

  /** Somebody signed it on a screen meanwhile. */
  record SignedOnScreen() implements PaperConfirmResult {}

  /** As before a signature on a screen. */
  record Rejected() implements PaperConfirmResult {}

  record SameTwice() implements PaperConfirmResult {}

  /** The page showed another scan than the one that is there, or there is none. */
  record FilesChanged() implements PaperConfirmResult {}

  /**
   * The typed number isn't that of a paper that counts.
   *
   * @param newest the version that does. Only for an older one
   */
  record WrongVersion(WhyVersion why, Integer newest) implements PaperConfirmResult {}

  /** What is wrong with the version. */
  enum WhyVersion {
    /** None with this number was ever printed for this Request. */
    UNKNOWN,
    /** There is a newer one, which says what is true now. */
    OLDER,
    /** It is the newest one, but the details are others by now, so another one must be printed. */
    DETAILS_CHANGED,
    /**
     * The same, because the Patient was 18 on the day of the signature, and not when it was
     * printed.
     */
    GROWN_UP
  }

  record Wrong(Set<WrongPaper> paper, Set<WrongSigner> signer) implements PaperConfirmResult {}
}
