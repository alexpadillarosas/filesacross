package com.filesacross.transfers.requests;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Counts full weekdays by the calendar of one time zone. What begins on a weekend begins with the
 * Monday after it. A public holiday counts as a weekday, as for the reminders.
 */
final class Weekdays {

  private Weekdays() {}

  /**
   * The last moment for which so many full weekdays are over now. What began then or earlier has
   * waited long enough: what began on a Friday at three has waited for three weekdays on Wednesday
   * at three.
   *
   * @param count at least 1
   */
  static Instant before(Instant now, ZoneId zone, int count) {
    var moment = LocalDateTime.ofInstant(now, zone);
    if (isWeekend(moment)) {
      // Nothing passes on a weekend, so it is still the end of Friday.
      moment =
          moment
              .toLocalDate()
              .minusDays(moment.getDayOfWeek() == DayOfWeek.SUNDAY ? 1 : 0)
              .atStartOfDay();
    }
    for (var day = 0; day < count; day++) {
      do {
        moment = moment.minusDays(1);
      } while (isWeekend(moment));
    }
    return moment.atZone(zone).toInstant();
  }

  private static boolean isWeekend(LocalDateTime moment) {
    return moment.getDayOfWeek() == DayOfWeek.SATURDAY || moment.getDayOfWeek() == DayOfWeek.SUNDAY;
  }
}
