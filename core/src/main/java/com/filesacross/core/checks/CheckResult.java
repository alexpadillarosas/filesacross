package com.filesacross.core.checks;

import java.util.List;

/** What came of recording a check. Except with {@link Done}, nothing was recorded. */
public sealed interface CheckResult {

  /** Also when the same was recorded before. */
  record Done(ChecksOverview now) implements CheckResult {}

  record NotFound() implements CheckResult {}

  /** The practice has other details than those on the page, so nobody has checked these. */
  record ChangedMeanwhile() implements CheckResult {}

  /** Somebody, or another window, recorded something else for this check. */
  record RecordedMeanwhile() implements CheckResult {}

  /** Something is missing in the details of the practice. */
  record NotReady() implements CheckResult {}

  /** All of these must be corrected. */
  record Wrong(List<WrongCheck> fields) implements CheckResult {}
}
