package com.filesacross.transfers.requests;

import java.time.Instant;

/**
 * One Request with everything that its page shows.
 *
 * @param pack with what the Patient signs, and the other Requests of the same signature
 * @param since when it got its status
 * @param days since then, by the calendar of the practice
 * @param closing what Staff said when they closed it, or null
 * @param stop what to know before ending it, or null when it can't be ended here
 * @param history the first part
 */
public record OpenedRequest(
    SigningPack.Request request,
    SigningPack pack,
    Instant since,
    long days,
    StaffClosing closing,
    Stop stop,
    HistoryPart history) {

  /**
   * @param others how many other Requests of the same signature go on
   * @param keptDays how long it stays when it ends unsigned. Afterwards it is deleted
   */
  public record Stop(int others, int keptDays) {}
}
