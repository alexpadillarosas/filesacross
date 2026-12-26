package com.filesacross.core.log;

import java.sql.SQLException;
import java.util.StringJoiner;

/**
 * Describes an error for a log without its message, because messages can hold addresses, names or
 * values: only the kinds of error, and the database's own codes (SQLSTATE).
 */
public final class ErrorSummary {

  private static final int DEEPEST_CAUSE = 10;

  private ErrorSummary() {}

  public static String of(Throwable error) {
    var kinds = new StringJoiner(", caused by ");
    var current = error;
    for (var depth = 0; current != null && depth < DEEPEST_CAUSE; depth++) {
      var kind = current.getClass().getName();
      kinds.add(
          current instanceof SQLException sql ? kind + " SQLSTATE " + sql.getSQLState() : kind);
      current = current.getCause();
    }
    return kinds.toString();
  }
}
