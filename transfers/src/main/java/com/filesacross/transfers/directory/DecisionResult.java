package com.filesacross.transfers.directory;

import java.util.List;

/** What came of a decision about an entry that waits. Only with {@link Done}, it counts. */
public sealed interface DecisionResult {

  /** Also when the same was decided before. */
  record Done() implements DecisionResult {}

  /** There is no such entry, or it never waited. */
  record NotFound() implements DecisionResult {}

  /**
   * In another way, perhaps in another window. That one stays.
   *
   * @param staying the entry that stays, or null when they aren't the same
   */
  record DecidedBefore(EntryDecision decision, DirectoryEntry staying) implements DecisionResult {}

  /**
   * At least one of these wasn't shown yet to whoever decides.
   *
   * @param more whether others look like it too
   */
  record NewSimilar(List<LookAlike> similar, boolean more) implements DecisionResult {}

  /**
   * The entry that should stay waits itself, or is the same one. So one decision never leads to
   * another one, and never in a circle.
   */
  record StayingWaits() implements DecisionResult {}

  /** The entry that should stay was merged or rejected itself, perhaps meanwhile. */
  record StayingGone() implements DecisionResult {}

  /** Something was sent to both, or both have an address. Nobody may move that. */
  record InUse() implements DecisionResult {}
}
