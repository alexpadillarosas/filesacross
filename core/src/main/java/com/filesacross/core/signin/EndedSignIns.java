package com.filesacross.core.signin;

import com.filesacross.core.email.Outbox;
import com.filesacross.core.signin.Tries.Scope;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/**
 * The one place that decides what ends when a sign-in is reset, by whomever, or when somebody is
 * removed: the lock after wrong tries, every link and the email with it, the password, the
 * authenticator app, also one that is only half connected, the remembered computers, the recovery
 * codes, the passkeys and the sessions.
 */
public final class EndedSignIns {

  /**
   * How many computers were forgotten, how many passkeys were removed, and how many sessions ended.
   */
  public record Ended(int computers, int passkeys, int sessions) {}

  private EndedSignIns() {}

  /**
   * Waits for a sign-in or a set-up of this person that is under way. The next one waits until the
   * transaction ends.
   */
  public static void hold(Connection connection, UUID person, Instant now) throws SQLException {
    holdTries(connection, person, now);
  }

  private static Tries holdTries(Connection connection, UUID person, Instant now)
      throws SQLException {
    var email = Accounts.emailOf(connection, person);
    return Tries.hold(connection, Scope.ACCOUNT, Tries.keyOf(email), now);
  }

  /** In the order of {@link Accounts#hold}. Whoever signs in at this moment is refused then. */
  public static Ended end(Connection connection, UUID person, Instant now) throws SQLException {
    return end(connection, person, false, now);
  }

  /** Two passkeys take the place of everything else. */
  static Ended endOldWay(Connection connection, UUID person, Instant now) throws SQLException {
    return end(connection, person, true, now);
  }

  private static Ended end(Connection connection, UUID person, boolean keepsPasskeys, Instant now)
      throws SQLException {
    holdTries(connection, person, now).forget();
    SetUpLinks.deleteAllOf(connection, person);
    Outbox.remove(connection, Outbox.Subject.invitation(person));
    Outbox.remove(connection, Outbox.Subject.signInReset(person));
    Accounts.hold(connection, person);
    Accounts.clear(connection, person);
    var computers = RememberedComputers.deleteAll(connection, person);
    RecoveryCodes.deleteAll(connection, person);
    var passkeys = keepsPasskeys ? 0 : PasskeyTable.deleteAll(connection, person);
    return new Ended(computers, passkeys, Sessions.endAll(connection, person));
  }

  /**
   * The person stays in the practice and can only set up the sign-in again, with the next link.
   *
   * @param since when the reset began, also when this is a later link of it
   */
  public static Ended reset(Connection connection, UUID person, Instant since, Instant now)
      throws SQLException {
    var ended = end(connection, person, now);
    Accounts.waitForSetUp(connection, person, since);
    return ended;
  }

  /**
   * Everybody of the practice of the transaction is signed out, and every remembered computer needs
   * a code again. Passwords, authenticator apps and recovery codes stay. Nothing happens without a
   * practice.
   */
  public static Ended endAllOfPractice(Connection connection) throws SQLException {
    // In the order of Accounts.hold, for all of them.
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.person WHERE practice_id = core.current_practice()
            ORDER BY id FOR NO KEY UPDATE\
            """)) {
      question.execute();
    }
    return new Ended(
        RememberedComputers.deleteAllOfPractice(connection),
        0,
        Sessions.endAllOfPractice(connection));
  }

  /** The person leaves the practice too. The row stays, for the name in the History. */
  public static Ended remove(Connection connection, UUID person, Instant now) throws SQLException {
    var ended = end(connection, person, now);
    Accounts.remove(connection, person, now);
    Outbox.removeNewsTo(connection, person);
    return ended;
  }
}
