package com.filesacross.transfers.filecheck;

/** The file isn't accepted, and nothing more of it is looked at. */
final class RefusedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final Why why;
  private final String inner;

  RefusedException(Why why) {
    this(why, null);
  }

  /**
   * @param inner the name of the file in it that is the reason, as it stands there, or null. Never
   *     in the text of this exception
   */
  RefusedException(Why why, String inner) {
    super(why.name(), null, false, false);
    this.why = why;
    this.inner = inner;
  }

  Why why() {
    return why;
  }

  String inner() {
    return inner;
  }
}
