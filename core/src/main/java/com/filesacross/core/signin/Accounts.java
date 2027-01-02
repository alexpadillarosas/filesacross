package com.filesacross.core.signin;

import com.filesacross.core.gate.Role;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Reads and changes the table of people. */
final class Accounts {

  /** What signing in needs. The authenticator secret is still encrypted. */
  record Finished(UUID id, Role role, String passwordHash, byte[] closedSecret) {}

  /**
   * @param onlyPasskeys whether the old way was removed for good
   * @param finished whether the account can be signed in to, by whatever way
   */
  record SuperAdmin(UUID id, String email, boolean onlyPasskeys, boolean finished) {}

  /** Later than every step, so that no code of the authenticator app can be used any more. */
  private static final long NO_STEP_LEFT = Long.MAX_VALUE;

  private Accounts() {}

  /** An account whose set-up isn't finished can't be used, so it isn't found. */
  static Optional<Finished> finished(Connection connection, String email) throws SQLException {
    return finished(connection, "email", email);
  }

  static Optional<Finished> finished(Connection connection, UUID id) throws SQLException {
    return finished(connection, "id", id);
  }

  private static Optional<Finished> finished(Connection connection, String column, Object value)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, role, password_hash, authenticator_secret FROM core.person
            WHERE set_up_at IS NOT NULL AND\
            """
                + " "
                + column
                + " = ?")) {
      question.setObject(1, value);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Finished(
                    answer.getObject(1, UUID.class),
                    Role.valueOf(answer.getString(2)),
                    answer.getString(3),
                    answer.getBytes(4)))
            : Optional.empty();
      }
    }
  }

  static String emailOf(Connection connection, UUID id) throws SQLException {
    try (var question = connection.prepareStatement("SELECT email FROM core.person WHERE id = ?")) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getString(1);
      }
    }
  }

  /**
   * Holds a person until the transaction ends. Everything that changes how somebody signs in takes
   * its locks in this order, so that two never wait for each other: tries, set-up link, invitation,
   * email, person, remembered computers, recovery codes, passkeys, sessions. An email that only
   * tells somebody what happened comes last. The second passkey is counted before the links and
   * emails go, for somebody who is held: nothing else changes those without the tries, held first.
   */
  static void hold(Connection connection, UUID id) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT 1 FROM core.person WHERE id = ? FOR UPDATE")) {
      question.setObject(1, id);
      question.executeQuery();
    }
  }

  /** Holds a person too. False when the password or the app changed since they were read. */
  static boolean holdUnchanged(Connection connection, Finished account) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.person
            WHERE id = ? AND password_hash = ? AND authenticator_secret = ? FOR UPDATE\
            """)) {
      question.setObject(1, account.id());
      question.setString(2, account.passwordHash());
      question.setBytes(3, account.closedSecret());
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  static Optional<SuperAdmin> superAdmin(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT id, email, passkeys_only, set_up_at IS NOT NULL OR passkeys_only AND (
                    SELECT count(*) FROM core.passkey k
                    WHERE k.person_id = p.id AND k.first_used_at IS NOT NULL) >= 2
                FROM core.person p WHERE role = 'SUPER_ADMIN'\
                """);
        var answer = question.executeQuery()) {
      return answer.next() ? Optional.of(superAdminIn(answer)) : Optional.empty();
    }
  }

  private static SuperAdmin superAdminIn(ResultSet answer) throws SQLException {
    return new SuperAdmin(
        answer.getObject(1, UUID.class),
        answer.getString(2),
        answer.getBoolean(3),
        answer.getBoolean(4));
  }

  /** Whether the old way was removed for good. Only two passkeys that were used let them in. */
  static boolean hasOnlyPasskeys(Connection connection, UUID id) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT 1 FROM core.person WHERE id = ? AND passkeys_only")) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** For somebody who is {@link #clear}. It is never taken back. */
  static void useOnlyPasskeys(Connection connection, UUID id) throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE core.person SET passkeys_only = true WHERE id = ?")) {
      change.setObject(1, id);
      change.executeUpdate();
    }
  }

  /**
   * Uses up a code. False when that code or a later one was used before, also at the same moment,
   * when the account was reset since its password was read, or when the app was stopped.
   */
  static boolean useCode(Connection connection, Finished account, long step) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.person SET authenticator_last_step = ?
            WHERE id = ? AND password_hash = ? AND authenticator_secret = ?
              AND authenticator_last_step < ?\
            """)) {
      change.setLong(1, step);
      change.setObject(2, account.id());
      change.setString(3, account.passwordHash());
      change.setBytes(4, account.closedSecret());
      change.setLong(5, step);
      return change.executeUpdate() == 1;
    }
  }

  /** The app stays stopped until another one is connected. */
  static void stopApp(Connection connection, UUID id) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.person SET authenticator_last_step = ? WHERE id = ?")) {
      change.setLong(1, NO_STEP_LEFT);
      change.setObject(2, id);
      change.executeUpdate();
    }
  }

  static void connectApp(Connection connection, UUID id, byte[] closedSecret, long step)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.person SET authenticator_secret = ?, authenticator_last_step = ?
            WHERE id = ?\
            """)) {
      change.setBytes(1, closedSecret);
      change.setLong(2, step);
      change.setObject(3, id);
      change.executeUpdate();
    }
  }

  /**
   * Makes the person of an open invitation, with its role and without a password yet. False when
   * the invitation has ended, or when somebody else has the email address by now.
   */
  static boolean join(Connection connection, UUID invitation, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.invitation SET state = 'JOINED' WHERE id = ? AND state = 'OPEN'
              AND NOT EXISTS (SELECT FROM core.find_person(email))\
            """)) {
      change.setObject(1, invitation);
      if (change.executeUpdate() == 0) {
        return false;
      }
    }
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.person (id, email, name, created_at)
            SELECT id, email, name, ? FROM core.invitation WHERE id = ?\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, invitation);
      change.executeUpdate();
    }
    // The application can't name a role while it adds somebody.
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.person p SET role = i.role FROM core.invitation i
            WHERE i.id = p.id AND p.id = ?\
            """)) {
      change.setObject(1, invitation);
      change.executeUpdate();
      return true;
    }
  }

  /** Nothing is left to sign in with. */
  static void clear(Connection connection, UUID id) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.person SET password_hash = NULL, authenticator_secret = NULL,
              authenticator_last_step = NULL, set_up_at = NULL, reset_at = NULL
            WHERE id = ?\
            """)) {
      change.setObject(1, id);
      change.executeUpdate();
    }
  }

  /**
   * For somebody who is {@link #clear} and waits for a new set-up, with one more link by email.
   *
   * @param since when the reset began, also when this is a later link of it
   */
  static void waitForSetUp(Connection connection, UUID id, Instant since) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.person SET reset_at = ?, reset_links = reset_links + 1 WHERE id = ?")) {
      change.setObject(1, since.atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      change.executeUpdate();
    }
  }

  /** Changes the password of a person who is held. */
  static void changePassword(Connection connection, UUID id, String passwordHash)
      throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE core.person SET password_hash = ? WHERE id = ?")) {
      change.setString(1, passwordHash);
      change.setObject(2, id);
      change.executeUpdate();
    }
  }

  /** For somebody who is {@link #clear}. The row stays, with the name. */
  static void remove(Connection connection, UUID id, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE core.person SET removed_at = ? WHERE id = ?")) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      change.executeUpdate();
    }
  }

  static void finish(
      Connection connection,
      UUID id,
      String passwordHash,
      byte[] closedSecret,
      long step,
      Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.person SET password_hash = ?, authenticator_secret = ?,
              authenticator_last_step = ?, set_up_at = ?, reset_at = NULL
            WHERE id = ?\
            """)) {
      change.setString(1, passwordHash);
      change.setBytes(2, closedSecret);
      change.setLong(3, step);
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.setObject(5, id);
      change.executeUpdate();
    }
  }
}
