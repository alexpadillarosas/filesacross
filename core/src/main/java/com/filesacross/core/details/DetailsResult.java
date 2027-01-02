package com.filesacross.core.details;

import java.time.Instant;
import java.util.List;

/** What came of a change of the details of a practice, or of its Reply Inbox. */
public sealed interface DetailsResult {

  /** Also when the same was saved before, and nothing changed now. */
  record Done(PracticeOverview now) implements DetailsResult {}

  /** No such practice or Reply Inbox. */
  record NotFound() implements DetailsResult {}

  /** Nothing was saved, and all of these must be corrected. */
  record Wrong(List<WrongDetail> details) implements DetailsResult {}

  /** Not one of the list, which no page offers. */
  record TimeZoneUnknown() implements DetailsResult {}

  record EmailWrong() implements DetailsResult {}

  /** The last email to this address found no mailbox, or was marked as spam. */
  record AddressHopeless() implements DetailsResult {}

  /** Somebody else, or another window, saved something since this page was loaded. */
  record ChangedMeanwhile() implements DetailsResult {}

  /**
   * Nothing was sent and nothing changed.
   *
   * @param nextAt when another code can be sent
   */
  record CodeLimit(Instant nextAt) implements DetailsResult {}

  record WrongCode() implements DetailsResult {}

  record CodeTooOld() implements DetailsResult {}

  /** The codes that were sent are dead, also the right one. */
  record TooManyTries() implements DetailsResult {}
}
