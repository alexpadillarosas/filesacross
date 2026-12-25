package com.filesacross.core.details;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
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
    try (var question = connection.prepareStatement("SELECT time_zone FROM core.practice");
        var answer = question.executeQuery()) {
      var chosen = answer.next() ? answer.getString(1) : null;
      return LocalDate.ofInstant(now, ZoneId.of(chosen == null ? USUAL : chosen));
    }
  }
}
