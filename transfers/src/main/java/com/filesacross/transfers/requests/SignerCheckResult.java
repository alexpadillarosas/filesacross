package com.filesacross.transfers.requests;

/** What came of recording that somebody who signed for a Patient was checked. */
public sealed interface SignerCheckResult {

  /** It is recorded, now or by a try whose answer was lost. */
  record Done(SignerCheck check) implements SignerCheckResult {}

  /** Not recorded, because of what was typed. */
  record Wrong(WrongSignerCheck why) implements SignerCheckResult {}

  /** There is none here, or nobody signed it for the Patient. */
  record NotFound() implements SignerCheckResult {}

  /** Somebody recorded or corrected it since the page was loaded. */
  record ChangedMeanwhile() implements SignerCheckResult {}

  /** Something was sent because of this check, so it stays as it is. */
  record Sent() implements SignerCheckResult {}

  /** Every Request ended. */
  record Ended() implements SignerCheckResult {}
}
