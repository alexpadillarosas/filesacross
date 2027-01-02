package com.filesacross.transfers.requests;

/**
 * A closed Request can't be opened again, because its SigningPack has another one to the same Old
 * Practice, which isn't closed.
 */
public class NewerRequestException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  NewerRequestException() {
    super("The SigningPack has another Request to the same Old Practice");
  }
}
