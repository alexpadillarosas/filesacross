package com.filesacross.transfers.requests;

import java.time.Instant;
import java.util.List;

/** What came of blocking files. Only after {@link Done} was anything changed. */
public sealed interface WrongPatientResult {

  /**
   * They are blocked, now or by the same press before. What it says about the Old Practice is from
   * this moment.
   *
   * @param missing why the new request waits, what to do first at the beginning. Empty unless it
   *     {@link Asked#WAITS}, and also when only the limit is in the way
   * @param nextAt when it can be sent again, or null when it wasn't sent too often in one day
   * @param isOldPracticeTold whether an email to it was written
   * @param downloadedBy the names of those who had downloaded one of the blocked files
   */
  record Done(
      Asked asked,
      List<NotSent> missing,
      Instant nextAt,
      boolean isOldPracticeTold,
      List<String> downloadedBy)
      implements WrongPatientResult {

    /** Never the names, because this can get into a log. */
    @Override
    public String toString() {
      return "Blocked " + asked + " " + missing;
    }
  }

  /** How the right files are asked for. */
  enum Asked {
    /** With a new link. */
    SENT,
    /** Something is in the way. Somebody must ask once it isn't any more. */
    WAITS,
    /** The link that the Old Practice has shows them. */
    OPEN_LINK,
    /** Nobody asks for them, because the Request isn't open at the Old Practice. */
    NOT_ASKED
  }

  record NotFound() implements WrongPatientResult {}

  /** There are others than the page showed. Perhaps somebody else blocked or confirmed them. */
  record FilesChanged() implements WrongPatientResult {}

  /** A file has no answer, or two. */
  record AnswersMissing() implements WrongPatientResult {}

  /** Every file is the Patient's. */
  record NothingToBlock() implements WrongPatientResult {}

  /** As for {@link RightPatientResult.AdditionsRunning}. */
  record AdditionsRunning() implements WrongPatientResult {}
}
