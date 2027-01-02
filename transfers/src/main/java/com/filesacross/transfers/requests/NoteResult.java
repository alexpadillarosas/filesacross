package com.filesacross.transfers.requests;

import java.time.Instant;

/** What came of adding or deleting a note. Except with {@link Done}, nothing was changed. */
public sealed interface NoteResult {

  /** Now, or by the same press before. */
  record Done() implements NoteResult {}

  /** No such Request in this practice, or no such note on it. */
  record NotFound() implements NoteResult {}

  /** Nothing is in it that anybody can see. */
  record Missing() implements NoteResult {}

  /** Longer than {@link Notes#LONGEST}. */
  record TooLong() implements NoteResult {}

  /** This press saved a note before, and somebody deleted it since then. */
  record DeletedMeanwhile() implements NoteResult {}

  /** The same press came before with something else, which no page does. */
  record OtherPress() implements NoteResult {}

  /**
   * There are too many on this Request.
   *
   * @param nextAt when the next one can be added
   */
  record Limit(Instant nextAt) implements NoteResult {}
}
