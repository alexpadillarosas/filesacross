package com.filesacross.transfers.requests;

/** A change that the {@link StatusTable} doesn't have. */
public class StatusRefusedException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  StatusRefusedException(Status from, Status to) {
    super("No Request goes from " + from + " to " + to);
  }
}
