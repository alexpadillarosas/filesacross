package com.filesacross.core.details;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;

/**
 * Every time zone that a practice can choose. A part of a state can have another one than the rest,
 * such as Broken Hill, and the islands belong to a state for their addresses.
 */
public final class TimeZones {

  /** The same as in the database. */
  public static final List<String> ALL =
      List.of(
          "Australia/Sydney",
          "Australia/Melbourne",
          "Australia/Brisbane",
          "Australia/Lindeman",
          "Australia/Adelaide",
          "Australia/Broken_Hill",
          "Australia/Darwin",
          "Australia/Perth",
          "Australia/Eucla",
          "Australia/Hobart",
          "Australia/Lord_Howe",
          "Pacific/Norfolk",
          "Indian/Christmas",
          "Indian/Cocos");

  /** Until a practice has chosen one. Hardly anywhere in Australia does a day begin earlier. */
  private static final String USUAL = "Australia/Sydney";

  private TimeZones() {}

  /** The date at this moment in the practice of the transaction. */
  public static LocalDate today(Connection connection, Instant now) throws SQLException {
    return LocalDate.ofInstant(now, zone(connection));
  }

  /** The one of the practice of the transaction. */
  public static ZoneId zone(Connection connection) throws SQLException {
    try (var question = connection.prepareStatement("SELECT time_zone FROM core.practice");
        var answer = question.executeQuery()) {
      return ZoneId.of(inUse(answer.next() ? answer.getString(1) : null));
    }
  }

  /**
   * So many days or months later by the calendar of the practice of the transaction, at the same
   * time of day. A day that a month doesn't have is its last one.
   */
  public static Instant after(Connection connection, Instant start, Period time)
      throws SQLException {
    return after(zone(connection), start, time);
  }

  /** The same by a calendar that is known already. */
  public static Instant after(ZoneId zone, Instant start, Period time) {
    return start.atZone(zone).plus(time).toInstant();
  }

  /**
   * The one place that decides what counts until a practice has chosen one.
   *
   * @param chosen or null
   */
  public static String inUse(String chosen) {
    return chosen == null ? USUAL : chosen;
  }
}
