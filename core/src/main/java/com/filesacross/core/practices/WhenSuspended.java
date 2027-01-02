package com.filesacross.core.practices;

import com.filesacross.core.history.Actor;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * What a module knows about a practice that is suspended. Only the module knows what is open in it
 * (AD-1). It works in the practice of the transaction.
 */
public interface WhenSuspended {

  /** How much is open. Only the number, for whoever decides. */
  int countOpen(Connection connection) throws SQLException;

  /**
   * In the transaction that suspends the practice, which is held: ends what mustn't wait for the
   * end of it, because it affects others. What only the practice needs stays as it is.
   */
  default void suspended(Connection connection, Actor by) throws SQLException {}
}
