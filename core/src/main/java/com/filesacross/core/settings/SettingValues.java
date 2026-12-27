package com.filesacross.core.settings;

import com.filesacross.core.settings.Setting.ChangedBy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Period;
import java.util.OptionalInt;
import org.jboss.logging.Logger;

/**
 * Reads the value of a setting: the one of the practice of the transaction, then the one of the
 * platform, or the starting value when nothing is stored.
 */
public final class SettingValues {

  private static final Logger LOG = Logger.getLogger(SettingValues.class);

  private SettingValues() {}

  /** For a {@link Setting.Type#COUNT}. */
  public static int count(Connection connection, Setting setting) throws SQLException {
    if (setting.type() != Setting.Type.COUNT) {
      throw new IllegalArgumentException(setting + " is not a count");
    }
    return read(connection, setting);
  }

  /** By the calendar, for {@link Setting.Type#DAYS} and {@link Setting.Type#MONTHS}. */
  public static Period period(Connection connection, Setting setting) throws SQLException {
    var value = read(connection, setting);
    return switch (setting.type()) {
      case DAYS -> Period.ofDays(value);
      case MONTHS -> Period.ofMonths(value);
      case SECONDS, MINUTES, HOURS, COUNT ->
          throw new IllegalArgumentException(setting + " is not a time by the calendar");
    };
  }

  /** For every other setting. */
  public static Duration time(Connection connection, Setting setting) throws SQLException {
    var value = read(connection, setting);
    return switch (setting.type()) {
      case SECONDS -> Duration.ofSeconds(value);
      case MINUTES -> Duration.ofMinutes(value);
      case HOURS -> Duration.ofHours(value);
      case DAYS -> Duration.ofDays(value);
      case MONTHS, COUNT -> throw new IllegalArgumentException(setting + " is not always as long");
    };
  }

  /** The practice's own value comes first, when the setting is one of those it may choose. */
  private static int read(Connection connection, Setting setting) throws SQLException {
    if (setting.changedBy() == ChangedBy.PRACTICE_ADMIN) {
      var own =
          stored(connection, setting, "SELECT value FROM core.practice_setting WHERE key = ?");
      if (own.isPresent()) {
        return own.getAsInt();
      }
    }
    return stored(connection, setting, "SELECT value FROM core.setting WHERE key = ?")
        .orElse(setting.startingValue());
  }

  /** Nothing when there is none, or one that isn't allowed. */
  private static OptionalInt stored(Connection connection, Setting setting, String sql)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setString(1, setting.key());
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return OptionalInt.empty();
        }
        var value = answer.getInt(1);
        if (!setting.allows(value)) {
          LOG.errorf("A stored value of %s is out of its range and not used", setting.key());
          return OptionalInt.empty();
        }
        return OptionalInt.of(value);
      }
    }
  }
}
