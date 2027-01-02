package com.filesacross.transfers.requests;

import com.filesacross.core.details.AustralianState;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.OptionalInt;

/**
 * When an Old Practice is reminded: on a weekday morning, by its own calendar and clock. The one
 * place that works it out. It knows no database and no moment of its own.
 *
 * @param zone of the Old Practice
 * @param hour when its morning begins
 */
record ReminderTimes(ZoneId zone, int hour) {

  /** Until then the reminders of a morning are spread, one mailbox after the other. */
  private static final LocalTime SPREAD_UNTIL = LocalTime.of(11, 0);

  /** With a morning that begins so late, there is only this for it. In minutes. */
  private static final int SHORTEST_SPREAD = 15;

  /** From then on none is made, so that each has some time to leave. */
  private static final LocalTime MADE_BEFORE = LocalTime.of(11, 30);

  /** One that hasn't left by then never leaves. */
  private static final LocalTime LEAVES_BEFORE = LocalTime.NOON;

  /** So long the link of a reminder still works after the last moment at which it can leave. */
  private static final Duration LEAST_TIME = Duration.ofDays(2);

  static ReminderTimes in(AustralianState state, int hour) {
    return new ReminderTimes(ZoneId.of(state.usualTimeZone()), hour);
  }

  /** Over how many minutes the mailboxes are spread. */
  static int spread(int hour) {
    var minutes = Duration.between(LocalTime.of(hour, 0), SPREAD_UNTIL).toMinutes();
    return Math.max(SHORTEST_SPREAD, (int) minutes);
  }

  LocalDate dayOf(Instant moment) {
    return LocalDate.ofInstant(moment, zone);
  }

  /** How many minutes of a morning are over, or nothing when no reminder can be made now. */
  OptionalInt minutesOver(Instant now) {
    var there = now.atZone(zone);
    var time = there.toLocalTime();
    return isWeekend(there.toLocalDate())
            || time.isBefore(LocalTime.of(hour, 0))
            || !time.isBefore(MADE_BEFORE)
        ? OptionalInt.empty()
        : OptionalInt.of(
            (int)
                Duration.between(there.toLocalDate().atTime(hour, 0), there.toLocalDateTime())
                    .toMinutes());
  }

  /**
   * The end of the time in which the Old Practice could have answered, without what is added for a
   * hold or a suspension. It can be on a Sunday.
   *
   * @param days by the calendar, whatever the clocks do meanwhile
   */
  Instant end(Instant from, int days) {
    return morningOf(dayOf(from).plusDays(days));
  }

  /**
   * The first weekday whose morning isn't over.
   *
   * @param end as above, with what is added
   * @param last the day of the last one, also of one that never left, or null
   */
  LocalDate next(Instant end, Instant now, LocalDate last) {
    var from = (end.isAfter(now) ? end : now).atZone(zone);
    var day = from.toLocalDate();
    if (!from.toLocalTime().isBefore(MADE_BEFORE)) {
      day = day.plusDays(1);
    }
    if (last != null && !day.isAfter(last)) {
      day = last.plusDays(1);
    }
    return weekdayFrom(day);
  }

  /** This day, or the Monday after it. */
  static LocalDate weekdayFrom(LocalDate day) {
    var weekday = day;
    while (isWeekend(weekday)) {
      weekday = weekday.plusDays(1);
    }
    return weekday;
  }

  /** From when on something of this day is due, unless it is a weekend. */
  Instant morningOf(LocalDate day) {
    return day.atTime(hour, 0).atZone(zone).toInstant();
  }

  /** Whether one that is due like this can be made at this moment. */
  boolean isNow(Instant end, Instant now, LocalDate last) {
    return !now.isBefore(end)
        && minutesOver(now).isPresent()
        && next(end, now, last).equals(dayOf(now));
  }

  /** From when on one of this day may not leave any more. */
  Instant tooLate(LocalDate day) {
    return day.atTime(LEAVES_BEFORE).atZone(zone).toInstant();
  }

  /**
   * Whether a reminder of this day leaves the Old Practice enough time.
   *
   * @param linkEnds when the time of its link is over
   */
  boolean fits(Instant linkEnds, LocalDate day) {
    return !linkEnds.isBefore(leastEnd(day));
  }

  /** The first end of a link that leaves enough time after a reminder of this day. */
  Instant leastEnd(LocalDate day) {
    return tooLate(day).plus(LEAST_TIME);
  }

  /** For what one mailbox gets on the day of this moment. */
  Instant startOfDay(Instant now) {
    return dayOf(now).atStartOfDay(zone).toInstant();
  }

  Instant endOfDay(Instant now) {
    return dayOf(now).plusDays(1).atStartOfDay(zone).toInstant();
  }

  private static boolean isWeekend(LocalDate day) {
    return day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY;
  }
}
