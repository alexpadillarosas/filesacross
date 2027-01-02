package com.filesacross.transfers.requests;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * How the end of the time to add a missing file is said, everywhere. A suspension or a hold can
 * move it into the middle of a day, and then the day before is the last one that counts as a whole.
 *
 * @param day the last whole day, at the practice
 * @param at the moment itself, and only when no whole day is left. Otherwise null
 */
public record LastTime(LocalDate day, Instant at) {

  /** Before midnight, so that the whole day counts, and no clock is changed then. */
  static final LocalTime LAST_MINUTE = LocalTime.of(23, 59);

  static LastTime of(Instant end, ZoneId zone, Instant now) {
    var local = end.atZone(zone);
    var day =
        local.toLocalTime().isBefore(LAST_MINUTE)
            ? local.toLocalDate().minusDays(1)
            : local.toLocalDate();
    return day.isBefore(now.atZone(zone).toLocalDate())
        // Shown to the minute, and never later than it is.
        ? new LastTime(local.toLocalDate(), end.truncatedTo(ChronoUnit.MINUTES))
        : new LastTime(day, null);
  }
}
