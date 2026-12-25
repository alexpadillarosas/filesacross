package com.filesacross.core.practices;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignedIn;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;

/** Lets only one person at a time change the practice of a transaction, until it ends. */
public final class PracticeLock {

  private static final Gate GATE = new Gate();

  private PracticeLock() {}

  /**
   * Everything else that belongs to the practice can still be added meanwhile. Asks the gate again
   * after the wait, in which that person can have been removed or reset, or got another role, and
   * in which the time of the session can have ended.
   *
   * @throws RefusedException when this isn't allowed any more
   */
  public static void hold(Connection connection, Clock clock, SignedIn who, Action action)
      throws SQLException {
    hold(connection);
    check(connection, clock, who, action);
  }

  /** For whoever isn't a person of a practice, and asks the gate again afterwards. */
  public static void hold(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT id FROM core.practice FOR NO KEY UPDATE")) {
      question.execute();
    }
  }

  /**
   * Asks only the gate again, when something else is held or the action depends on what is found.
   */
  public static void check(Connection connection, Clock clock, SignedIn who, Action action)
      throws SQLException {
    var decision = GATE.decide(Sessions.callerNow(connection, who, clock.instant()), action);
    if (decision != Decision.ALLOWED) {
      throw new RefusedException(decision);
    }
  }
}
