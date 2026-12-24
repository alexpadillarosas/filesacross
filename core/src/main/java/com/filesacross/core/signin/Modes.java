package com.filesacross.core.signin;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.practices.PracticeLock;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

/** Everybody chooses light or dark for their own account. The History has no entry for it. */
@ApplicationScoped
public class Modes {

  private final Transactions transactions;
  private final Clock clock;

  public Modes(Transactions transactions, Clock clock) {
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Nothing when another choice was stored since this version was seen, unless it was the same one.
   * So a request that was lost on its way, and arrives after a newer one, changes nothing.
   *
   * <p>Nor when the choice is of somebody else, who used this browser before. An old page can still
   * send it, with the session of whoever signed in meanwhile.
   *
   * @param email of whoever chose
   * @param seen the version that the page knew
   */
  public Optional<Mode.Stored> choose(
      PracticeScope scope, SignedIn who, String email, Mode mode, int seen) {
    return transactions.run(
        scope,
        connection -> {
          Accounts.hold(connection, who.person());
          PracticeLock.check(connection, clock, who, Action.CHOOSE_OWN_MODE);
          if (!emailOf(connection, who.person()).equals(email)) {
            return Optional.empty();
          }
          var stored = stored(connection, who.person());
          if (stored.version() == seen) {
            return Optional.of(store(connection, who.person(), mode));
          }
          return stored.mode() == mode ? Optional.of(stored) : Optional.empty();
        });
  }

  private static String emailOf(Connection connection, UUID person) throws SQLException {
    try (var question = connection.prepareStatement("SELECT email FROM core.person WHERE id = ?")) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getString(1);
      }
    }
  }

  private static Mode.Stored stored(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT mode, mode_version FROM core.person WHERE id = ?")) {
      question.setObject(1, person);
      return read(question);
    }
  }

  private static Mode.Stored store(Connection connection, UUID person, Mode mode)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.person SET mode = ?, mode_version = mode_version + 1 WHERE id = ?
            RETURNING mode, mode_version\
            """)) {
      change.setString(1, mode.name());
      change.setObject(2, person);
      return read(change);
    }
  }

  private static Mode.Stored read(PreparedStatement statement) throws SQLException {
    try (var answer = statement.executeQuery()) {
      answer.next();
      return new Mode.Stored(Mode.valueOf(answer.getString(1)), answer.getInt(2));
    }
  }
}
