package com.filesacross.transfers.requests;

import java.time.LocalDate;
import java.util.UUID;

/**
 * One reason why a Request waits for somebody, with what its words need. Nothing here ever holds a
 * name, a number or a typed word.
 *
 * @param key tells a call from every other one for the same reason: a second lock isn't the first
 *     one. It can hold a moment that nobody may learn, so it is never shown. Null when it is no
 *     call
 * @param day for the words of the reason, or null
 * @param call which one, only for {@link TaskReason#TELL_PATIENT}. As the next one, null otherwise
 */
public record Need(
    TaskReason reason, String key, LocalDate day, UUID call, PatientMessage message) {

  /** A call without a key could be put off for ever, or never. */
  public Need {
    if ((key == null) != (reason.call() == null)) {
      throw new IllegalArgumentException(
          reason + " is a call without a key, or the other way round");
    }
  }

  static Need of(TaskReason reason) {
    return new Need(reason, null, null, null, null);
  }

  static Need on(TaskReason reason, LocalDate day) {
    return new Need(reason, null, day, null, null);
  }

  /**
   * @param about the moments and marks that make it this one
   */
  static Need call(TaskReason reason, Object... about) {
    var key = new StringBuilder(reason.name());
    for (var part : about) {
      key.append(' ').append(part);
    }
    return new Need(reason, key.toString(), null, null, null);
  }

  /** Never the key, because this can get into a log. */
  @Override
  public String toString() {
    return "Need " + reason;
  }
}
