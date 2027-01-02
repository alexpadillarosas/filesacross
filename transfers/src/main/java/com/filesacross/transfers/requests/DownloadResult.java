package com.filesacross.transfers.requests;

import java.time.Instant;

/** What came of asking for one received file. */
public sealed interface DownloadResult {

  /**
   * It was written down, and now a browser can begin to get the file for a minute.
   *
   * @param address whoever has it needs nothing else, so it is a secret
   * @param firstDownloadedAt when somebody got one for this file for the first time
   */
  record Given(String address, Instant firstDownloadedAt) implements DownloadResult {

    /** Never the address, because this can get into a log. */
    @Override
    public String toString() {
      return "Given " + firstDownloadedAt;
    }
  }

  /**
   * This practice has no such file for this Request, or nobody may have it any more. Nobody learns
   * which of these it is.
   */
  record NotFound() implements DownloadResult {}

  /**
   * The files of this Request were downloaded too often.
   *
   * @param nextAt when the next one is possible
   */
  record Limit(Instant nextAt) implements DownloadResult {}
}
