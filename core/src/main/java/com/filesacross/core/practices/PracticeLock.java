package com.filesacross.core.practices;

import java.sql.Connection;
import java.sql.SQLException;

/** Lets only one person at a time change the practice of a transaction, until it ends. */
public final class PracticeLock {

  private PracticeLock() {}

  /** Everything else that belongs to the practice can still be added meanwhile. */
  public static void hold(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT id FROM core.practice FOR NO KEY UPDATE")) {
      question.execute();
    }
  }
}
