package com.filesacross.core.settings;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import org.jboss.logging.Logger;

/** Reads the value of a setting: the stored one, or the starting value when nothing is stored. */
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

  /** For every other setting. */
  public static Duration time(Connection connection, Setting setting) throws SQLException {
    var value = read(connection, setting);
    return switch (setting.type()) {
      case MINUTES -> Duration.ofMinutes(value);
      case HOURS -> Duration.ofHours(value);
      case DAYS -> Duration.ofDays(value);
      case COUNT -> throw new IllegalArgumentException(setting + " is not a time");
    };
  }

  private static int read(Connection connection, Setting setting) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT value FROM core.setting WHERE key = ?")) {
      question.setString(1, setting.key());
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return setting.startingValue();
        }
        var value = answer.getInt(1);
        if (!setting.allows(value)) {
          LOG.errorf("The stored value of %s is out of its range and not used", setting.key());
          return setting.startingValue();
        }
        return value;
      }
    }
  }
}
