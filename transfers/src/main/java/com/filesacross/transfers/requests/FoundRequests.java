package com.filesacross.transfers.requests;

import com.filesacross.transfers.requests.SearchQuestion.FoundPlace;
import java.time.Duration;
import java.util.List;

/**
 * A part of what a search found.
 *
 * @param next where the rest begins, or null when there is none
 * @param count of all that fit, not only of this part
 * @param isTooShort whether it was too little to search for
 * @param isTooLong whether it was too much
 * @param isTooMany whether so many fit that none is shown. Then the count is 0
 * @param askAgain how long to wait before asking the same again
 */
public record FoundRequests(
    List<Found> requests,
    FoundPlace next,
    int count,
    boolean isTooShort,
    boolean isTooLong,
    boolean isTooMany,
    Duration askAgain) {

  /**
   * @param isSimilar whether it has a word that is only like one that was typed
   * @param isByPreviousName whether a word fits only the previous name of the Patient
   */
  public record Found(ListedRequest request, boolean isSimilar, boolean isByPreviousName) {}

  /** What was typed can't be searched for. */
  static FoundRequests ofTooLong(Duration askAgain) {
    return new FoundRequests(List.of(), null, 0, false, true, false, askAgain);
  }
}
