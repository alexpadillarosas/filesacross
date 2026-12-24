package com.filesacross.core.practices;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.gate.Role;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/** Lets only one person at a time change the practice of a transaction, until it ends. */
public final class PracticeLock {

  private static final Gate GATE = new Gate();

  private PracticeLock() {}

  /** Everything else that belongs to the practice can still be added meanwhile. */
  public static void hold(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT id FROM core.practice FOR NO KEY UPDATE")) {
      question.execute();
    }
  }

  /**
   * For somebody of the practice. Asks the gate again after the wait, in which that person can have
   * been removed or got another role.
   *
   * @throws RefusedException when this isn't allowed any more
   */
  public static void hold(Connection connection, UUID person, Action action) throws SQLException {
    hold(connection);
    var decision = GATE.decide(callerNow(connection, person), action);
    if (decision != Decision.ALLOWED) {
      throw new RefusedException(decision);
    }
  }

  private static Caller callerNow(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT role FROM core.person WHERE id = ? AND removed_at IS NULL")) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? new Caller.Person(
                person, Role.valueOf(answer.getString(1)), PracticeStates.current(connection))
            : new Caller.Visitor();
      }
    }
  }
}
