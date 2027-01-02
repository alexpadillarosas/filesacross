package com.filesacross.core.settings;

import com.filesacross.core.settings.Setting.ChangedBy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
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

  /** For a {@link Setting.Type#MEGABYTES}. */
  public static long bytes(Connection connection, Setting setting) throws SQLException {
    if (setting.type() != Setting.Type.MEGABYTES) {
      throw new IllegalArgumentException(setting + " is not a size");
    }
    return read(connection, setting) * 1_048_576L;
  }

  /** By the calendar, for {@link Setting.Type#DAYS} and {@link Setting.Type#MONTHS}. */
  public static Period period(Connection connection, Setting setting) throws SQLException {
    return periodOf(setting, read(connection, setting));
  }

  /** What a value of such a setting means, whether it is stored or not. */
  public static Period periodOf(Setting setting, int value) {
    return switch (setting.type()) {
      case DAYS -> Period.ofDays(value);
      case MONTHS -> Period.ofMonths(value);
      case SECONDS, MINUTES, HOURS, COUNT, MEGABYTES, CHOICE ->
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
      case MONTHS, COUNT, MEGABYTES, CHOICE ->
          throw new IllegalArgumentException(setting + " is not always as long");
    };
  }

  /** For a {@link Setting.Type#CHOICE}. */
  public static int choice(Connection connection, Setting setting) throws SQLException {
    if (setting.type() != Setting.Type.CHOICE) {
      throw new IllegalArgumentException(setting + " is not a choice");
    }
    return read(connection, setting);
  }

  /**
   * What is stored for a setting.
   *
   * @param practice what the practice of the transaction chose, or null
   * @param platform what the Super Admin chose, or null
   */
  public record Stored(Setting setting, Integer practice, Integer platform) {

    /** The one that counts. */
    public int value() {
      return practice != null ? practice : withoutPractice();
    }

    public SettingSource source() {
      return practice != null ? SettingSource.PRACTICE : sourceWithoutPractice();
    }

    /** What counts for a practice that chose nothing. */
    public int withoutPractice() {
      return platform != null ? platform : setting.startingValue();
    }

    public SettingSource sourceWithoutPractice() {
      return platform != null ? SettingSource.PLATFORM : SettingSource.STARTING_VALUE;
    }
  }

  /**
   * The practice's own value comes first, when the setting is one of those it may choose. Without a
   * practice in the transaction, there is none.
   */
  public static Stored stored(Connection connection, Setting setting) throws SQLException {
    return new Stored(
        setting,
        setting.changedBy() == ChangedBy.PRACTICE_ADMIN
            ? stored(connection, setting, "SELECT value FROM core.practice_setting WHERE key = ?")
            : null,
        stored(connection, setting, "SELECT value FROM core.setting WHERE key = ?"));
  }

  /** Every one, in the order of the registry. */
  public static List<Stored> all(Connection connection) throws SQLException {
    var all = new ArrayList<Stored>();
    for (var setting : Setting.values()) {
      all.add(stored(connection, setting));
    }
    return all;
  }

  private static int read(Connection connection, Setting setting) throws SQLException {
    return stored(connection, setting).value();
  }

  /** Null when there is none, or one that isn't allowed. */
  private static Integer stored(Connection connection, Setting setting, String sql)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setString(1, setting.key());
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return null;
        }
        var value = answer.getInt(1);
        if (!setting.allows(value)) {
          LOG.errorf("A stored value of %s is out of its range and not used", setting.key());
          return null;
        }
        return value;
      }
    }
  }
}
