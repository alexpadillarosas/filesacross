package com.filesacross.core.people;

import java.util.List;

/** What came of recording a call. Except with {@link Done}, nothing was recorded. */
public sealed interface ResetCallResult {

  /** Also when one that still counts was recorded before. */
  record Done(ResetOverview now) implements ResetCallResult {}

  record NotFound() implements ResetCallResult {}

  record NumberNotChecked() implements ResetCallResult {}

  enum WrongCall {
    NUMBER_WRONG,
    /** Another one than the checked one. */
    NUMBER_DIFFERENT,
    /** Nobody at the practice said that this person needs the reset. */
    NOT_CONFIRMED
  }

  /** All of these must be corrected. */
  record Wrong(List<WrongCall> fields) implements ResetCallResult {}
}
