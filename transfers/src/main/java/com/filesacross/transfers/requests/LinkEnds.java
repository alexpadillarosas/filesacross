package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Period;
import java.time.ZoneId;

/**
 * Which days fit an Upload Link, and how long it can work at most. The one place that works it out,
 * from one moment. A day is one at the Old Practice.
 *
 * <p>A day fits when a reminder of the first weekday from it still leaves the Old Practice the time
 * that every reminder must ({@link ReminderTimes#fits}). Otherwise none would come, so this one
 * rule counts for the end of a pause and for a day that the Old Practice chooses. Such a day always
 * lies before the one on which the link ends.
 *
 * @param madeAt of the link
 * @param end when its time is over, with what was added for a suspension or a hold
 * @param stops that time
 * @param longest how long a link may work without it
 * @param afterPause for how many days it works after a pause that it was extended for
 * @param practice the zone of the practice, whose calendar counts for how long a link works
 * @param times of the Old Practice
 */
record LinkEnds(
    Instant madeAt,
    Instant end,
    Duration stops,
    Period longest,
    int afterPause,
    ZoneId practice,
    ReminderTimes times) {

  /** Before midnight, so that the whole day counts, and no clock is changed then. */
  private static final LocalTime LAST_MINUTE = LocalTime.of(23, 59);

  /** With the settings of now. */
  static LinkEnds of(Connection connection, Link link, ReminderTimes times) throws SQLException {
    return new LinkEnds(
        link.madeAt(),
        link.until(),
        link.stops(),
        SettingValues.period(connection, Setting.LONGEST_LINK),
        SettingValues.period(connection, Setting.LINK_AFTER_PAUSE).getDays(),
        TimeZones.zone(connection),
        times);
  }

  /** The last day on which it works. */
  LocalDate lastDay() {
    return times.dayOf(end);
  }

  /** Whether the link can stay as it is. */
  boolean fits(LocalDate day) {
    return !day.isAfter(latestWithoutExtending());
  }

  /** It can be over. */
  LocalDate latestWithoutExtending() {
    var day = lastDay();
    while (!times.fits(end, day) || !ReminderTimes.weekdayFrom(day).equals(day)) {
      day = day.minusDays(1);
    }
    return day;
  }

  /** The last day on which a link works that is extended for this pause. */
  LocalDate lastDayAfter(LocalDate pausedUntil) {
    return pausedUntil.plusDays(afterPause);
  }

  /** When a link is over that works for the whole of a day. */
  Instant endOf(LocalDate lastDay) {
    return lastDay.atTime(LAST_MINUTE).atZone(times.zone()).toInstant();
  }

  /** However often it is extended. */
  Instant longestEnd() {
    return TimeZones.after(practice, madeAt, longest).plus(stops);
  }

  /** The latest day for a pause, with the link as it is or extended. It can be over. */
  LocalDate latestForPause() {
    var latest = times.dayOf(longestEnd());
    if (endOf(latest).isAfter(longestEnd())) {
      latest = latest.minusDays(1);
    }
    var extended = latest.minusDays(afterPause);
    var asItIs = latestWithoutExtending();
    return extended.isAfter(asItIs) ? extended : asItIs;
  }
}
