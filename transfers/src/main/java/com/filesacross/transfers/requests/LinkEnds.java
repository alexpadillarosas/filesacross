package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.details.AustralianState;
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

  /**
   * What is the same for every link of a practice, with the settings of now.
   *
   * @param afterPause as above, and so is the one before
   * @param hour of the reminders
   * @param extension how much more time somebody can give a link at once
   */
  record Rules(Period longest, int afterPause, int hour, Period extension) {

    static Rules now(Connection connection) throws SQLException {
      return new Rules(
          SettingValues.period(connection, Setting.LONGEST_LINK),
          SettingValues.period(connection, Setting.LINK_AFTER_PAUSE).getDays(),
          SettingValues.count(connection, Setting.REMINDER_HOUR),
          SettingValues.period(connection, Setting.UPLOAD_LINK_EXTENSION));
    }
  }

  /**
   * For a list, where nobody asks for each link.
   *
   * @param storedEnd without what was added
   * @param there where the Old Practice is
   */
  static LinkEnds of(
      Rules rules,
      Instant madeAt,
      Instant storedEnd,
      Instant end,
      ZoneId practice,
      AustralianState there) {
    return new LinkEnds(
        madeAt,
        end,
        Duration.between(storedEnd, end),
        rules.longest(),
        rules.afterPause(),
        practice,
        ReminderTimes.in(there, rules.hour()));
  }

  /** Before midnight, so that the whole day counts, and no clock is changed then. */
  private static final LocalTime LAST_MINUTE = LocalTime.of(23, 59);

  /** The same for the Old Practice that the Request of this link goes to. */
  static LinkEnds of(Connection connection, Link link) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.state FROM transfers.request r JOIN transfers.directory_entry e ON e.id = r.entry_id
            WHERE r.id = ?\
            """)) {
      question.setObject(1, link.subject());
      try (var answer = question.executeQuery()) {
        answer.next();
        return of(
            connection,
            link,
            ReminderTimes.in(
                AustralianState.valueOf(answer.getString(1)),
                SettingValues.count(connection, Setting.REMINDER_HOUR)));
      }
    }
  }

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

  /** The last day on which it works, at the Old Practice. */
  LocalDate lastDay() {
    return times.dayOf(end);
  }

  /** By the calendar of the practice, for its page. */
  LocalDate dayOf(Instant moment) {
    return LocalDate.ofInstant(moment, practice);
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

  /**
   * When a link is over that somebody gives more time: so many days later by the calendar of the
   * practice, at the same time of day, or what is left of its longest life when that is less.
   */
  Instant extended(Period time) {
    var wanted = TimeZones.after(practice, end, time);
    return wanted.isAfter(longestEnd()) ? longestEnd() : wanted;
  }

  /** Whether somebody can give it so much more time. A link at its longest life gets none. */
  boolean canBeExtended(Period time) {
    return isLonger(extended(time));
  }

  /** The same link, as it is after that. */
  LinkEnds movedTo(Instant newEnd) {
    return new LinkEnds(madeAt, newEnd, stops, longest, afterPause, practice, times);
  }

  /** Whether that is worth a press. What is left can be some minutes, or nothing. */
  boolean isLonger(Instant newEnd) {
    return !newEnd.isBefore(TimeZones.after(practice, end, Period.ofDays(1)));
  }

  /**
   * A shorter life that a practice chooses for what it sent already ends no link before this. So it
   * is told of the end in time, what follows a pause has its time, and a reminder that the Old
   * Practice asked for still comes.
   *
   * @param warning how long before the end the practice is told
   * @param pausedUntil or null. One that is over counts for nothing
   * @param askedOn the day of such a reminder that is still to come, or null
   */
  Instant soonest(Instant now, Period warning, LocalDate pausedUntil, LocalDate askedOn) {
    var soonest = TimeZones.after(practice, now, warning.plusDays(1));
    if (ReminderPlans.isAhead(pausedUntil, times.dayOf(now))) {
      soonest = later(soonest, endOf(lastDayAfter(pausedUntil)));
    }
    return askedOn == null
        ? soonest
        : later(soonest, times.leastEnd(ReminderTimes.weekdayFrom(askedOn)));
  }

  private static Instant later(Instant one, Instant other) {
    return one.isAfter(other) ? one : other;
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
