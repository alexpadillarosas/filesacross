package com.filesacross.transfers.requests;

/** The time in which the signed Request could be sent is over, so its signature is never used. */
public class SignatureTooOldException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  SignatureTooOldException() {
    super("The signature of this Request is too old for sending it");
  }
}
