package com.filesacross.transfers.requests;

import java.time.Instant;

/** What came of asking for more files. Only after {@link Done} was anything changed. */
public sealed interface MoreFilesResult {

  /** The Old Practice was asked, now or by the same press before. */
  record Done() implements MoreFilesResult {}

  record NotFound() implements MoreFilesResult {}

  /** Nobody can ask in this status, or the page showed another one. */
  record ChangedMeanwhile() implements MoreFilesResult {}

  /** Others came since the page was shown. Perhaps nothing is missing any more. */
  record FilesChanged() implements MoreFilesResult {}

  /** As for {@link RightPatientResult.AdditionsRunning}. */
  record AdditionsRunning() implements MoreFilesResult {}

  /** Nobody wrote what is missing. */
  record MessageMissing() implements MoreFilesResult {}

  record MessageTooLong() implements MoreFilesResult {}

  /** Something must be done first. The page of the Request says what. */
  record NotReady() implements MoreFilesResult {}

  /** The Old Practice has another confirmed address than the page showed. */
  record AddressChanged() implements MoreFilesResult {}

  /** The Request was sent too often in one day. */
  record Limit(Instant nextAt) implements MoreFilesResult {}
}
