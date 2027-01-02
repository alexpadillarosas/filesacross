package com.filesacross.transfers.requests;

import java.time.Instant;

/** What came of recording or withdrawing a check of a Patient. */
public sealed interface PatientCheckResult {

  /** It is as asked for, now or by a try whose answer was lost. */
  record Done(PatientCheck check) implements PatientCheckResult {}

  /** Not recorded, because of what was chosen. */
  record Wrong(WrongPatientCheck why) implements PatientCheckResult {}

  /** There is no such pack here. */
  record NotFound() implements PatientCheckResult {}

  /** The pack says something else than the page showed, so nobody compared what it says now. */
  record DetailsChanged() implements PatientCheckResult {}

  /** Somebody recorded or withdrew one since the page was loaded, or it ended. */
  record ChangedMeanwhile() implements PatientCheckResult {}

  /** Something was sent, so a check that counts stays as it is. */
  record Sent() implements PatientCheckResult {}

  /** Every Request ended. */
  record Ended() implements PatientCheckResult {}

  /**
   * @param nextAt when one can be recorded again
   */
  record Limit(Instant nextAt) implements PatientCheckResult {}
}
