package com.filesacross.transfers;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import java.sql.Connection;
import java.sql.SQLException;

/** Transactions with a limit of time, so that nobody holds up the others for long. */
public final class LimitedTime {

  /** Nobody waits longer for one statement, or for one lock. In milliseconds. */
  private static final String LONGEST = "5000";

  private LimitedTime() {}

  /**
   * When the time ends, nothing was saved, and it can be tried again.
   *
   * @param what is logged, so it never holds a value
   */
  public static <T> T run(
      Transactions transactions, PracticeScope scope, String what, Transactions.Work<T> work) {
    try {
      return transactions.run(
          scope,
          connection -> {
            limit(connection);
            return work.run(connection);
          });
    } catch (DatabaseException e) {
      if (e.tookTooLong()) {
        throw new TemporarilyUnavailableException(what + " took too long", e);
      }
      throw e;
    }
  }

  private static void limit(Connection connection) throws SQLException {
    try (var command =
        connection.prepareStatement(
            "SELECT set_config('statement_timeout', ?, true), set_config('lock_timeout', ?, true)")) {
      command.setString(1, LONGEST);
      command.setString(2, LONGEST);
      command.execute();
    }
  }
}
