package com.filesacross.transfers.requests;

import java.time.DayOfWeek;
import java.time.Duration;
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
    var moment = withoutWeekend(LocalDateTime.ofInstant(now, zone));
    for (var day = 0; day < count; day++) {
      do {
        moment = moment.minusDays(1);
      } while (isWeekend(moment));
    }
    return moment.atZone(zone).toInstant();
  }

  /** How much of this time lies on weekdays, by the clocks there. */
  static Duration between(Instant from, Instant to, ZoneId zone) {
    var end = LocalDateTime.ofInstant(to, zone);
    var sum = Duration.ZERO;
    for (var moment = LocalDateTime.ofInstant(from, zone); moment.isBefore(end); ) {
      var midnight = moment.toLocalDate().plusDays(1).atStartOfDay();
      var next = midnight.isBefore(end) ? midnight : end;
      if (!isWeekend(moment)) {
        sum = sum.plus(Duration.between(moment, next));
      }
      moment = next;
    }
    return sum;
  }

  /** So much earlier that this time lies between, without the weekends. */
  static Instant back(Instant now, Duration time, ZoneId zone) {
    if (time.isZero()) {
      return now;
    }
    var moment = withoutWeekend(LocalDateTime.ofInstant(now, zone));
    var left = time;
    while (true) {
      // At midnight, the day before is the one that passes.
      var midnight = moment.toLocalDate().atStartOfDay();
      if (midnight.equals(moment)) {
        midnight = midnight.minusDays(1);
      }
      if (isWeekend(midnight)) {
        moment = midnight;
        continue;
      }
      var ofDay = Duration.between(midnight, moment);
      if (left.compareTo(ofDay) <= 0) {
        return moment.minus(left).atZone(zone).toInstant();
      }
      left = left.minus(ofDay);
      moment = midnight;
    }
  }

  /** Nothing passes on a weekend, so until Monday it is still the end of Friday. */
  private static LocalDateTime withoutWeekend(LocalDateTime moment) {
    return isWeekend(moment)
        ? moment
            .toLocalDate()
            .minusDays(moment.getDayOfWeek() == DayOfWeek.SUNDAY ? 1 : 0)
            .atStartOfDay()
        : moment;
  }

  private static boolean isWeekend(LocalDateTime moment) {
    return moment.getDayOfWeek() == DayOfWeek.SATURDAY || moment.getDayOfWeek() == DayOfWeek.SUNDAY;
  }
}
