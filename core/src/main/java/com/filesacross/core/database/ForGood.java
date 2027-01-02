package com.filesacross.core.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.UUID;

/** Deletes everything about something that is deleted for good (AD-6), or nothing at all. */
public final class ForGood {

  private ForGood() {}

  /**
   * @param column which says what a row is about
   * @throws IllegalStateException when the database keeps any of it. The transaction must be undone
   */
  public static void delete(
      Connection connection, String table, String column, Collection<UUID> about)
      throws SQLException {
    var which = " FROM %s WHERE %s = ANY (?)".formatted(table, column);
    var ids = connection.createArrayOf("uuid", about.toArray());
    try (var change = connection.prepareStatement("DELETE" + which)) {
      change.setArray(1, ids);
      change.executeUpdate();
    }
    // A rule of the database hides what it keeps, without an error.
    try (var question = connection.prepareStatement("SELECT count(*)" + which)) {
      question.setArray(1, ids);
      try (var answer = question.executeQuery()) {
        answer.next();
        if (answer.getInt(1) > 0) {
          throw new IllegalStateException("The database keeps rows of " + table);
        }
      }
    }
  }
}
