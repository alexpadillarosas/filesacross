package com.filesacross.transfers.requests;

import java.time.Instant;
import java.time.LocalDate;

/**
 * What came of an Old Practice choosing the day of a reminder. Except with {@link Done}, nothing
 * changed.
 */
public sealed interface ChosenDayResult {

  /**
   * It counts, now or since before.
   *
   * @param choice what counts now, and what else can be chosen
   */
  record Done(ReminderChoice choice) implements ChosenDayResult {}

  /** The Request isn't open in this browser any more, whatever the reason. */
  record NotOpen() implements ChosenDayResult {}

  /** The Request went on, or no day is possible any more. */
  record ChangedMeanwhile() implements ChosenDayResult {}

  /** With the first and the last day that are possible. */
  record DayWrong(WrongDay why, LocalDate first, LocalDate last) implements ChosenDayResult {}

  /**
   * Too often for one Request.
   *
   * @param nextAt when it is possible again
   */
  record Limit(Instant nextAt) implements ChosenDayResult {}
}
