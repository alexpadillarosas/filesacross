package com.filesacross.transfers.requests;

import java.util.List;

/** What came of an answer. Except with {@link Done}, nothing changed. */
public sealed interface AnswerResult {

  /**
   * It was kept, now or since before.
   *
   * @param counts what counts now, or null. Since an older press was kept, Staff can have let the
   *     Old Practice go on, and somebody can have answered something else
   * @param possible what can be answered now
   */
  record Done(AnswerKind counts, List<AnswerKind> possible) implements AnswerResult {}

  /** The Request isn't open in this browser any more, whatever the reason. */
  record NotOpen() implements AnswerResult {}

  /**
   * There is an answer already, and it counts. Also when it is the same one, but this one came with
   * a reason, which nobody would ever read.
   *
   * @param kind never with what they wrote
   */
  record AlreadyAnswered(AnswerKind kind) implements AnswerResult {}

  /** The reason is longer than it can be. */
  record TooLong() implements AnswerResult {}

  /** The Request went on in another way, so nobody can answer now. */
  record ChangedMeanwhile() implements AnswerResult {}
}
