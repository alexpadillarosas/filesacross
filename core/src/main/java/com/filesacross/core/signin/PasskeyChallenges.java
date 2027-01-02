package com.filesacross.core.signin;

import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Random bytes that a passkey signs. Each works once, for a short time, for one purpose, and only
 * in the browser that asked for it. A browser has one at a time, and the newest counts.
 */
final class PasskeyChallenges {

  enum Purpose {
    SIGN_IN,
    /** By a passkey in use, before another one is made. */
    CONFIRM_ADD,
    /** By a passkey in use, before one is removed. */
    CONFIRM_REMOVE,
    /** For a new passkey itself. */
    ADD,
    /** For the first use of a new one. */
    USE
  }

  /**
   * @param challenge the bytes, as text
   * @param length how long it works
   */
  record Made(String challenge, Duration length) {}

  /**
   * @param passkey the one to use or to remove, or null
   */
  record Taken(byte[] challenge, UUID passkey) {}

  private static final int BYTES = 32;

  private PasskeyChallenges() {}

  /**
   * @param holder the hash of what only this browser holds
   * @param passkey the one to use or to remove, or null
   * @param addressKey of a visitor, or null for whoever is known already
   */
  static Made make(
      Connection connection,
      byte[] holder,
      Purpose purpose,
      UUID passkey,
      byte[] addressKey,
      Instant now)
      throws SQLException {
    deleteOld(connection, now);
    var challenge = SecretToken.randomBytes(BYTES);
    var length = SettingValues.time(connection, Setting.PASSKEY_CHALLENGE);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.passkey_challenge (holder_hash, purpose, challenge, passkey_id,
              address_hash, expires_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (holder_hash) DO UPDATE SET purpose = excluded.purpose,
              challenge = excluded.challenge, passkey_id = excluded.passkey_id,
              address_hash = excluded.address_hash, expires_at = excluded.expires_at\
            """)) {
      change.setBytes(1, holder);
      change.setString(2, purpose.name());
      change.setBytes(3, challenge);
      change.setObject(4, passkey, java.sql.Types.OTHER);
      change.setBytes(5, addressKey);
      change.setObject(6, now.plus(length).atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    return new Made(PasskeyCheck.text(challenge), length);
  }

  /** From now on it is used up, whatever it was for and whatever comes of it. */
  static Optional<Taken> take(Connection connection, byte[] holder, Purpose purpose, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.passkey_challenge WHERE holder_hash = ?
            RETURNING purpose, challenge, passkey_id, expires_at\
            """)) {
      change.setBytes(1, holder);
      try (var answer = change.executeQuery()) {
        if (!answer.next()
            || !answer.getString(1).equals(purpose.name())
            || !now.isBefore(answer.getObject(4, OffsetDateTime.class).toInstant())) {
          return Optional.empty();
        }
        return Optional.of(new Taken(answer.getBytes(2), answer.getObject(3, UUID.class)));
      }
    }
  }

  /** The question that the same browser asked for before, and will not answer any more. */
  static void forgetSignIn(Connection connection, byte[] holder) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.passkey_challenge WHERE holder_hash = ? AND purpose = 'SIGN_IN'")) {
      change.setBytes(1, holder);
      change.executeUpdate();
    }
  }

  /** How many a visitor address holds that still work. */
  static int openFrom(Connection connection, byte[] addressKey, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT count(*) FROM core.passkey_challenge WHERE address_hash = ? AND expires_at > ?")) {
      question.setBytes(1, addressKey);
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  /** Skips what another request holds, so that two never wait for each other. */
  private static void deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.passkey_challenge WHERE holder_hash IN (
              SELECT holder_hash FROM core.passkey_challenge WHERE expires_at <= ?
              FOR UPDATE SKIP LOCKED)\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
