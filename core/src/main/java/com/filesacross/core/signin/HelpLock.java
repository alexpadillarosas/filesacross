package com.filesacross.core.signin;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Keeps "Leave" and the changes of one entry apart, with which the Super Admin acts in a practice.
 * A change that was allowed counts, and "Leave" waits for it. Whatever comes later is refused.
 *
 * <p>A change holds the practice first and then this. "Leave" holds nothing before it.
 */
public final class HelpLock {

  private HelpLock() {}

  /** For a change, until its transaction ends. Many can have it at once. */
  static void share(Connection connection, UUID entry) throws SQLException {
    lock(connection, "pg_advisory_xact_lock_shared", entry);
  }

  /** For "Leave". Waits until nobody has it. */
  public static void hold(Connection connection, UUID entry) throws SQLException {
    lock(connection, "pg_advisory_xact_lock", entry);
  }

  private static void lock(Connection connection, String function, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT %s(hashtextextended('filesacross help ' || ?, 0))".formatted(function))) {
      question.setString(1, entry.toString());
      question.execute();
    }
  }
}
