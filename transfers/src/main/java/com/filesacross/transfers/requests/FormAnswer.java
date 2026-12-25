package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.TimeLeft;

/** What a visitor who opened a form with its code gets. */
public sealed interface FormAnswer {

  /**
   * It is open.
   *
   * @param form or null until the right date of birth was given
   */
  record Open(TimeLeft time, SignerForm form) implements FormAnswer {}

  /** It isn't open any more, whatever the reason. */
  record Closed() implements FormAnswer {}

  /** What was typed can't be read as a date, so it was no try. */
  record NotADate() implements FormAnswer {}

  record WrongDate() implements FormAnswer {}

  /** Too many wrong dates of birth. It is closed. */
  record Locked() implements FormAnswer {}

  /** It shows something else now than the visitor has seen. Nothing was changed. */
  record ChangedMeanwhile() implements FormAnswer {}

  /** It is closed unsigned, and the practice sees why. */
  record Returned() implements FormAnswer {}
}
