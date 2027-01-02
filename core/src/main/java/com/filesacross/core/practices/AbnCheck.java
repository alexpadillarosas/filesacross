package com.filesacross.core.practices;

/** What the check of a typed ABN gives: the number, or what is wrong with it. */
public sealed interface AbnCheck permits Abn, AbnCheck.Fault {

  enum Fault implements AbnCheck {
    NOT_11_DIGITS,
    WRONG_CHECK_DIGITS
  }
}
