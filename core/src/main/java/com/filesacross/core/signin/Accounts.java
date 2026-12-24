package com.filesacross.core.signin;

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
  record Finished(UUID id, String passwordHash, byte[] closedSecret) {}

  record SuperAdmin(UUID id, String email, boolean finished) {}

  private Accounts() {}

  /** An account whose set-up isn't finished can't be used, so it isn't found. */
  static Optional<Finished> finished(Connection connection, String email) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, password_hash, authenticator_secret FROM core.person
            WHERE email = ? AND set_up_at IS NOT NULL\
            """)) {
      question.setString(1, email);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Finished(
                    answer.getObject(1, UUID.class), answer.getString(2), answer.getBytes(3)))
            : Optional.empty();
      }
    }
  }

  static Optional<SuperAdmin> superAdmin(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                "SELECT id, email, set_up_at IS NOT NULL FROM core.person WHERE role = 'SUPER_ADMIN'");
        var answer = question.executeQuery()) {
      return answer.next() ? Optional.of(superAdminIn(answer)) : Optional.empty();
    }
  }

  private static SuperAdmin superAdminIn(ResultSet answer) throws SQLException {
    return new SuperAdmin(
        answer.getObject(1, UUID.class), answer.getString(2), answer.getBoolean(3));
  }

  /**
   * Uses up a code. False when that code or a later one was used before, also at the same moment,
   * or when the account was reset since its password was read.
   */
  static boolean useCode(Connection connection, Finished account, long step) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.person SET authenticator_last_step = ?
            WHERE id = ? AND password_hash = ? AND authenticator_last_step < ?\
            """)) {
      change.setLong(1, step);
      change.setObject(2, account.id());
      change.setString(3, account.passwordHash());
      change.setLong(4, step);
      return change.executeUpdate() == 1;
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
              authenticator_last_step = ?, set_up_at = ?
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
