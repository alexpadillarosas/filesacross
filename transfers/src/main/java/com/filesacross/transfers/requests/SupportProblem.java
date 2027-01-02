package com.filesacross.transfers.requests;

/** What can be stuck in a Request by a fault of the system (G-38). */
public enum SupportProblem {
  /** A file waits too long for the virus scan or for our own check. */
  SCAN_LATE,
  /** The newest email of its kind never arrived. */
  EMAIL_FAILED,
  /** A try to send it failed, and it still tries. */
  EMAIL_LATE,
  /** Something should have been deleted, and is still there. */
  DELETION_LATE,
  /** A stored form or receipt isn't what was stored. */
  FORM_CHANGED,
  /** Somebody pressed "Send", and nothing has left. */
  SENDING_LATE,
  /** Files passed every check, and the practice still can't open them. */
  RELEASE_LATE
}
