package com.filesacross.transfers.requests;

import com.filesacross.core.names.TypedName;
import java.time.LocalDate;

/**
 * A day that somebody typed for the reminders of a Request. It is read before anything is held, so
 * that nobody waits for a long text.
 *
 * @param day or null when it is none
 * @param wrong why it is none, or null
 */
record TypedDay(LocalDate day, WrongDay wrong) {

  /**
   * @param typed or null
   */
  static TypedDay of(String typed) {
    if (typed != null && typed.length() > TypedDate.LONGEST) {
      return new TypedDay(null, WrongDay.NO_SUCH_DAY);
    }
    return TypedDate.of(typed)
        .map(day -> new TypedDay(day, null))
        .orElseGet(() ->
            new TypedDay(
                null, TypedName.clean(typed).isEmpty() ? WrongDay.MISSING : WrongDay.NO_SUCH_DAY));
  }

  /** Null when it is one of these days. */
  WrongDay wrongWithin(LocalDate first, LocalDate last) {
    if (day == null) {
      return wrong;
    }
    if (day.isBefore(first)) {
      return WrongDay.TOO_EARLY;
    }
    return day.isAfter(last) ? WrongDay.TOO_LATE : null;
  }
}
