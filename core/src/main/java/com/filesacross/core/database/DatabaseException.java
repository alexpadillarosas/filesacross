package com.filesacross.core.database;

import java.sql.SQLException;
import java.util.Set;

/** The database refused or didn't answer. Its message is never shown or logged. */
public class DatabaseException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * The first two characters of a SQLSTATE: no connection, no sign-in, no resources, stopped by an
   * administrator, or a failing system. Without a SQLSTATE no connection came in time.
   */
  private static final Set<String> UNAVAILABLE = Set.of("08", "28", "53", "57", "58");

  /** Stopped at the limit for one statement, or for waiting for a lock. */
  private static final Set<String> TOOK_TOO_LONG = Set.of("57014", "55P03");

  DatabaseException(SQLException cause) {
    super("The database refused or didn't answer", cause);
  }

  /** True when a limit of time ended it. Nothing was kept, and trying again can work. */
  public boolean tookTooLong() {
    var state = ((SQLException) getCause()).getSQLState();
    return state != null && TOOK_TOO_LONG.contains(state);
  }

  /** True when the database can't be used now. False when it refused what we asked, by mistake. */
  public boolean isUnavailable() {
    var state = ((SQLException) getCause()).getSQLState();
    return state == null || state.length() < 2 || UNAVAILABLE.contains(state.substring(0, 2));
  }
}
