package com.filesacross.transfers.requests;

/** Why files that were sent aren't sent any more. The names are stored. */
public enum ReturnedWhy {
  /** The Old Practice wants to replace those that weren't accepted. The others stay. */
  REPLACING,
  /** None of them was accepted. */
  ALL_REFUSED,
  /** Nobody said what to do about those that weren't accepted, so the others were deleted, too. */
  NO_ANSWER,
  /** Not every check has ended in time, so all of them were deleted. */
  NOT_CHECKED,
  /** The Old Practice said of the last one, too, that it is about somebody else. */
  NOT_THEIRS,
  /** The Old Practice stopped it. The files stay. */
  CANCELLED;

  /** Whether the Old Practice didn't want to send it after all. Nobody must tell it why. */
  boolean isBySender() {
    return this == NOT_THEIRS || this == CANCELLED;
  }
}
