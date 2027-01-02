package com.filesacross.transfers.requests;

/** What is wrong with what Staff typed from a paper, apart from who signed: {@link WrongSigner}. */
public enum WrongPaper {
  /** Nobody confirms what they haven't seen. */
  NOT_LOOKED_AT,
  VERSION_MISSING,
  /** There is no such day. */
  DATE_WRONG,
  DATE_IN_FUTURE,
  /** Before the day on which this version was printed first. */
  DATE_BEFORE_PRINT,
  /** With this signature, nothing can be sent any more. */
  DATE_TOO_OLD,
  NOT_READABLE,
  NOT_SIGNED,
  NOT_THE_RIGHT_FORM
}
