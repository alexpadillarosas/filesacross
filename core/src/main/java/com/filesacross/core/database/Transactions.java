package com.filesacross.core.database;

import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * Runs work in one transaction of its own: all of it is kept, or nothing. This is the only way to
 * the database, and each transaction works for one {@link PracticeScope}, which ends with it.
 */
@ApplicationScoped
public class Transactions {

  /** Work with one connection. It must not call anything outside the database (AD-10). */
  @FunctionalInterface
  public interface Work<T> {
    T run(Connection connection) throws SQLException;
  }

  private final DataSource dataSource;

  public Transactions(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  public <T> T run(PracticeScope scope, Work<T> work) {
    try (var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try {
        setScope(connection, scope);
        var result = work.run(connection);
        connection.commit();
        return result;
      } catch (Throwable e) {
        // An Error too: what was done so far would otherwise be kept.
        undo(connection, e);
        throw e;
      } finally {
        connection.setAutoCommit(true);
      }
    } catch (SQLException e) {
      throw new DatabaseException(e);
    }
  }

  /** Both every time, so that neither can be left over from anything else. */
  private static void setScope(Connection connection, PracticeScope scope) throws SQLException {
    try (var command =
        connection.prepareStatement(
            """
            SELECT set_config('filesacross.practice', ?, true),
              set_config('filesacross.helped_practice', ?, true)\
            """)) {
      command.setString(1, scope.setting());
      command.setString(2, scope.helped());
      command.execute();
    }
  }

  private static void undo(Connection connection, Throwable reason) {
    try {
      connection.rollback();
    } catch (SQLException e) {
      reason.addSuppressed(e);
    }
  }
}
