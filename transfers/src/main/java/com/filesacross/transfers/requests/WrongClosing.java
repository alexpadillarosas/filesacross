package com.filesacross.transfers.requests;

/** What is wrong with a reason for closing a Request. There is never more than one thing. */
public enum WrongClosing {
  CHOICE_MISSING,
  /** For {@link CloseChoice#OTHER}. */
  NOTE_MISSING,
  NOTE_TOO_LONG
}
