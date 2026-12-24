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

  DatabaseException(SQLException cause) {
    super("The database refused or didn't answer", cause);
  }

  /** True when the database can't be used now. False when it refused what we asked, by mistake. */
  public boolean isUnavailable() {
    var state = ((SQLException) getCause()).getSQLState();
    return state == null || state.length() < 2 || UNAVAILABLE.contains(state.substring(0, 2));
  }
}
