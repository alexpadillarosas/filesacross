package com.filesacross.transfers.requests;

import java.util.Arrays;

/** Reads the words of the database, in which a later release can have written new ones. */
final class Known {

  private Known() {}

  /** Null for one that this release doesn't know, and for null. */
  static <T extends Enum<T>> T of(Class<T> type, String name) {
    return Arrays.stream(type.getEnumConstants())
        .filter(one -> one.name().equals(name))
        .findFirst()
        .orElse(null);
  }
}
