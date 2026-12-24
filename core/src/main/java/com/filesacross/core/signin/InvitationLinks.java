package com.filesacross.core.signin;

import com.filesacross.core.ids.Ids;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Set-up links for people who are invited. {@link SetUp} opens them like the one of the private
 * command: each works once, and only its hash is stored.
 */
public final class InvitationLinks {

  private InvitationLinks() {}

  public static String newToken() {
    return SecretToken.next();
  }

  public static void add(
      Connection connection, UUID invitation, String token, Instant now, Instant expiresAt)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.set_up_link (id, invitation_id, token_hash, made_at, expires_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setObject(2, invitation);
      change.setBytes(3, SecretToken.hash(token));
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.setObject(5, expiresAt.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * Removes those that can't be used any more, with the secret of an authenticator app that
   * somebody began to connect. A removed link gets the same answer as one that is too old. Skips
   * what another request holds, so that two never wait for each other. The next run gets it.
   */
  static void deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.set_up_link WHERE id IN (
              SELECT id FROM core.set_up_link
              WHERE invitation_id IS NOT NULL AND (used_at IS NOT NULL OR expires_at <= ?)
              FOR UPDATE SKIP LOCKED)\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** Of somebody who is removed, whose ID is the one of the invitation too. */
  static void deleteAllOf(Connection connection, UUID person) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.set_up_link WHERE invitation_id = ? OR person_id = ?")) {
      change.setObject(1, person);
      change.setObject(2, person);
      change.executeUpdate();
    }
  }

  /** From now on none of them works. Waits for somebody who joins at this moment. */
  public static void end(Connection connection, UUID invitation, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.set_up_link SET used_at = ?, authenticator_secret = NULL
            WHERE invitation_id = ? AND used_at IS NULL\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, invitation);
      change.executeUpdate();
    }
  }
}
