package com.filesacross.transfers.requests;

import java.util.EnumSet;
import java.util.Set;

/** Something must be done before the Request can be sent. */
public class NotReadyToSendException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final EnumSet<MissingForSending> missing;

  NotReadyToSendException(Set<MissingForSending> missing) {
    super("This Request can't be sent before: " + missing);
    this.missing = EnumSet.copyOf(missing);
  }

  /** Never empty. */
  public Set<MissingForSending> missing() {
    return EnumSet.copyOf(missing);
  }
}
