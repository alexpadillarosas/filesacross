package com.filesacross.core.files;

import java.util.List;
import java.util.UUID;

/**
 * What the virus scanner says about files that arrived in the store. It scans each one by itself.
 * Only {@link ScanWork} uses this, and never inside a transaction. Each of these throws a {@link
 * com.filesacross.core.TemporarilyUnavailableException} when it doesn't know that it worked.
 */
public interface ScanResults {

  /**
   * One result, in the words of the scanner. {@link ScanVerdict} says what they mean.
   *
   * @param storedName of the file in the store
   * @param tag which object of that name was scanned
   * @param receipt names this message, and removes it
   */
  record Result(
      UUID storedName,
      String tag,
      String status,
      String result,
      List<String> reasons,
      String receipt) {

    /** Nothing that names the file. */
    @Override
    public String toString() {
      return "Result " + status + " " + result;
    }
  }

  /** Some of those that wait. One that isn't removed comes again later. */
  List<Result> next();

  void remove(Result result);

  /** The result of the new scan comes like every other one. */
  void scanAgain(UUID storedName);
}
