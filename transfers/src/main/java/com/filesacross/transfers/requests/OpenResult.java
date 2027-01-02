package com.filesacross.transfers.requests;

import java.time.Instant;

/**
 * What came of opening something. Except with {@link Opened}, nothing was recorded.
 *
 * @param <T> what is shown
 */
public sealed interface OpenResult<T> {

  record Opened<T>(T shown) implements OpenResult<T> {}

  /** Not in this practice. */
  record NotFound<T>() implements OpenResult<T> {}

  /**
   * The person opened too many.
   *
   * @param nextAt when the next one can be opened
   */
  record Limit<T>(Instant nextAt) implements OpenResult<T> {}

  /** Another list doesn't go on from there. The same for something unknown and of others. */
  record NoSuchPlace<T>() implements OpenResult<T> {}
}
