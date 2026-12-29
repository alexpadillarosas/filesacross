package com.filesacross.transfers.requests;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A part of a list of Requests.
 *
 * @param next where the rest begins, or null when there is none
 * @param endedMeanwhile what stands above the list, only with its first part. Usually empty
 * @param refresh how to notice that the list changed, only with the first part of the open ones.
 *     Null otherwise
 */
public record RequestPage(
    List<ListedRequest> requests,
    Place next,
    List<EndedMeanwhile> endedMeanwhile,
    OpenMark refresh) {

  RequestPage with(List<EndedMeanwhile> ended, OpenMark mark) {
    return new RequestPage(requests, next, ended, mark);
  }

  /** Every Request is in one of the two lists. */
  public enum OpenOrFinished {
    /** The nearest coming appointment first, then the oldest. */
    OPEN,
    /** The last one that ended first. */
    FINISHED
  }

  /**
   * After a Request, by what the list is sorted by and not by a number, so that nobody else is
   * missing or twice when a Request comes, goes or moves meanwhile.
   *
   * @param day for which the list began, because an appointment that was coming is past at midnight
   * @param appointment only a coming one, or null
   * @param since when an open one was prepared, or when a finished one ended
   */
  public record Place(LocalDate day, LocalDate appointment, Instant since, UUID id) {}
}
