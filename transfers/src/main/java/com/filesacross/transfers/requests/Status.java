package com.filesacross.transfers.requests;

/** Where a Request stands, as in the status table of the product requirements. */
public enum Status {
  WAITING_FOR_SIGNATURE,
  /** Signed on the public page, and not checked by Staff yet. */
  NEW_FROM_WEBSITE,
  READY_TO_SEND,
  SENT,
  OPENED,
  CANNOT_UPLOAD,
  REFUSED,
  BEING_CHECKED,
  RECEIVED,
  NOT_COLLECTED,
  COMPLETE,
  CLOSED;

  /**
   * Whether Staff can send it, for the first time or again. One that was refused goes again with a
   * new link, after the same checks as the first time. The others only after something happened to
   * the address, see {@link SendingConditions#isDone}.
   *
   * <p>D-47, open: how long a refused one can be sent again. It has no end until the founder says
   * otherwise, and then {@link Deadlines} closes it.
   */
  boolean canBeSent() {
    return this == READY_TO_SEND || this == REFUSED || isWaitingForAnswer();
  }

  /** Whether it was sent and the Old Practice still has something to do. */
  boolean isWaitingForAnswer() {
    return this == SENT || this == OPENED || this == CANNOT_UPLOAD;
  }

  /** Whether it was sent and hasn't ended, whatever came of it since. */
  boolean isAfterSending() {
    return switch (this) {
      case SENT, OPENED, CANNOT_UPLOAD, REFUSED, BEING_CHECKED, RECEIVED, NOT_COLLECTED -> true;
      case WAITING_FOR_SIGNATURE, NEW_FROM_WEBSITE, READY_TO_SEND, COMPLETE, CLOSED -> false;
    };
  }

  /** Whether nothing more is expected. */
  public boolean isFinished() {
    return this == COMPLETE || this == CLOSED;
  }
}
