package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants.TimeLeft;
import java.util.Set;

/** What a visitor who opened a form with its code gets. */
public sealed interface FormAnswer {

  /**
   * It is open.
   *
   * @param form or null until the right date of birth was given
   */
  record Open(TimeLeft time, ShownForm form) implements FormAnswer {}

  /** It isn't open any more, whatever the reason. */
  record Closed() implements FormAnswer {}

  /** What was typed can't be read as a date, so it was no try. */
  record NotADate() implements FormAnswer {}

  record WrongDate() implements FormAnswer {}

  /** Too many wrong dates of birth. It is closed. */
  record Locked() implements FormAnswer {}

  /** It shows something else now than the visitor has seen. Nothing was changed. */
  record ChangedMeanwhile() implements FormAnswer {}

  /** What was typed about a helper or about whoever signs can't stay so. Nothing was changed. */
  record WrongDetails(Set<WrongSigner> wrong) implements FormAnswer {}

  /** Not signed. Everything that is missing. */
  record NotSignedYet(Set<WrongSignature> wrong) implements FormAnswer {}

  /** Not signed, because it couldn't be stored too often. Later it can be tried again. */
  record TooManyTries() implements FormAnswer {}

  /** It is stored, and every Request that waited for it is ready to be sent. The form is closed. */
  record Signed() implements FormAnswer {}

  /** It is closed unsigned, and the practice sees why. */
  record Returned() implements FormAnswer {}
}
