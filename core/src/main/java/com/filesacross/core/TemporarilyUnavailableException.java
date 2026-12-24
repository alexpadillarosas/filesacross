package com.filesacross.core;

/**
 * Something that the system needs doesn't answer now. Trying again later can work. Its text is
 * logged, so it never holds a value.
 */
public class TemporarilyUnavailableException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public TemporarilyUnavailableException(String what) {
    super(what);
  }

  public TemporarilyUnavailableException(String what, Throwable cause) {
    super(what, cause);
  }
}
