package com.filesacross.core.email;

/** This email will never be accepted as it is, so trying again is useless. */
public class EmailRefusedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public EmailRefusedException(String what) {
    super(what);
  }
}
