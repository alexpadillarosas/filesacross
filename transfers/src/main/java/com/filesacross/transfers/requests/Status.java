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

  /** Whether nothing more is expected. */
  public boolean isFinished() {
    return this == COMPLETE || this == CLOSED;
  }
}
