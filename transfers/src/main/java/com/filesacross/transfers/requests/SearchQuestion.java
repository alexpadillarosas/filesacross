package com.filesacross.transfers.requests;

import com.filesacross.transfers.requests.RequestPage.Place;
import java.util.Set;

/**
 * What somebody looks for. With words and statuses, both must fit.
 *
 * @param text as it was typed. Blank when only the statuses count
 * @param statuses empty for all of them
 * @param after where the part before ended, or null for the first one
 * @param rows how many at most
 */
public record SearchQuestion(String text, Set<Status> statuses, FoundPlace after, int rows) {

  /** Whoever asks for what is there again gets it at once, up to so many. */
  public static final int MOST_ROWS = 500;

  /** Without another wish. */
  public static final int USUAL_ROWS = Requests.MOST;

  /**
   * After a Request, by what the answer is sorted by.
   *
   * @param rank how well it fits. The best is 0
   * @param place its place among those that fit as well and are open, or finished, too
   */
  public record FoundPlace(int rank, boolean isFinished, Place place) {}

  /** The words are the name of a Patient, so they are in no text that could be logged. */
  @Override
  public String toString() {
    return "SearchQuestion " + statuses;
  }
}
