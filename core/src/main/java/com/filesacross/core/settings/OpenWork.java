package com.filesacross.core.settings;

import com.filesacross.core.history.Actor;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * What of a module has a deadline that began with the value of a setting. Only the module knows
 * what that is (AD-1). It works in the practice of the transaction. What is over already never
 * counts.
 */
public interface OpenWork {

  /**
   * @param changed how many have another deadline now
   * @param isMoreLeft whether it must be asked again, in another transaction
   */
  record Part(int changed, boolean isMoreLeft) {}

  /**
   * How many there are that a new value would count for.
   *
   * @param setting one that {@link Running#canCountForOpenWork} allows
   */
  int count(Connection connection, Setting setting) throws SQLException;

  /**
   * Gives some of them the deadline that they would have with this value. None ends sooner than
   * some days from now because of it. The practice is held. Safe to repeat.
   *
   * @param actor for the History of each of them
   */
  Part apply(Connection connection, Actor actor, Setting setting, int value) throws SQLException;
}
