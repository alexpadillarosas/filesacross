package com.filesacross.core.signin;

import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;

/**
 * Counts wrong tries, for each email address that was typed and for each address that visitors come
 * from. Email addresses without an account are counted in the same way, so nothing tells them
 * apart.
 */
final class Tries {

  enum Scope {
    /** In a row: only signing in, or a reset, starts again at zero. */
    ACCOUNT(Setting.WRONG_SIGN_IN_TRIES, Duration.ofDays(30)),
    /** Within the length of one lock. Signing in doesn't help, or an own account would. */
    ADDRESS(Setting.WRONG_SIGN_IN_TRIES_PER_ADDRESS, Duration.ofHours(2));

    private final Setting limit;

    /** Afterwards a count is deleted, so that no list of typed addresses is kept forever. */
    private final Duration kept;

    Scope(Setting limit, Duration kept) {
      this.limit = limit;
      this.kept = kept;
    }
  }

  private final Connection connection;
  private final Scope scope;
  private final byte[] key;
  private final Instant now;

  /** At this moment, with an ended lock or time already forgotten. */
  private int wrong;

  private Instant startedAt;
  private boolean locked;
  private boolean startsLock;

  private Tries(Connection connection, Scope scope, byte[] key, Instant now) {
    this.connection = connection;
    this.scope = scope;
    this.key = key;
    this.now = now;
  }

  static byte[] keyOf(String email) {
    return SecretToken.hash(email);
  }

  /** One IPv6 connection has a whole network of addresses, so only its first half counts. */
  static byte[] keyOf(InetAddress address) {
    var bytes = address.getAddress();
    var network = bytes.length == 16 ? Arrays.copyOf(bytes, 8) : bytes;
    return SecretToken.hash("address " + Arrays.toString(network));
  }

  /** Reads the count and holds it until the transaction ends, so tries are judged one by one. */
  static Tries hold(Connection connection, Scope scope, byte[] key, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            INSERT INTO core.sign_in_try (scope, key_hash, wrong, started_at, last_at)
            VALUES (?, ?, 0, ?, ?)
            ON CONFLICT (scope, key_hash) DO UPDATE SET scope = excluded.scope
            RETURNING wrong, started_at, locked_until\
            """)) {
      question.setString(1, scope.name());
      question.setBytes(2, key);
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      question.setObject(4, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        var tries = new Tries(connection, scope, key, now);
        tries.judge(
            answer.getInt(1),
            answer.getObject(2, OffsetDateTime.class),
            answer.getObject(3, OffsetDateTime.class));
        return tries;
      }
    }
  }

  private void judge(int count, OffsetDateTime started, OffsetDateTime lockedUntil)
      throws SQLException {
    if (lockedUntil != null && now.isBefore(lockedUntil.toInstant())) {
      locked = true;
      return;
    }
    var timeIsOver =
        scope == Scope.ADDRESS
            && !now.isBefore(
                started.toInstant().plus(SettingValues.time(connection, Setting.SIGN_IN_LOCK)));
    if (lockedUntil != null || timeIsOver) {
      wrong = 0;
      startedAt = now;
    } else {
      wrong = count;
      startedAt = started.toInstant();
    }
  }

  /** A quick look without holding anything. */
  static boolean isLocked(Connection connection, Scope scope, byte[] key, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM core.sign_in_try WHERE scope = ? AND key_hash = ? AND locked_until > ?")) {
      question.setString(1, scope.name());
      question.setBytes(2, key);
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  boolean isLocked() {
    return locked;
  }

  /** Counts one more. */
  void addWrong() throws SQLException {
    if (locked) {
      return;
    }
    wrong++;
    startsLock = wrong >= SettingValues.count(connection, scope.limit);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.sign_in_try SET wrong = ?, started_at = ?, last_at = ?, locked_until = ?
            WHERE scope = ? AND key_hash = ?\
            """)) {
      change.setInt(1, wrong);
      change.setObject(2, startedAt.atOffset(ZoneOffset.UTC));
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.setObject(
          4,
          startsLock
              ? now.plus(SettingValues.time(connection, Setting.SIGN_IN_LOCK))
                  .atOffset(ZoneOffset.UTC)
              : null);
      change.setString(5, scope.name());
      change.setBytes(6, key);
      change.executeUpdate();
    }
  }

  /** Whether the last wrong try was the one too many. */
  boolean startsLock() {
    return startsLock;
  }

  int wrong() {
    return wrong;
  }

  void forget() throws SQLException {
    forget(connection, scope, key);
  }

  static void forget(Connection connection, Scope scope, byte[] key) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.sign_in_try WHERE scope = ? AND key_hash = ?")) {
      change.setString(1, scope.name());
      change.setBytes(2, key);
      change.executeUpdate();
    }
  }

  /** Skips what another try holds, so that two never wait for each other. */
  static void deleteOld(Connection connection, Instant now) throws SQLException {
    for (var scope : Scope.values()) {
      try (var change =
          connection.prepareStatement(
              """
              DELETE FROM core.sign_in_try WHERE (scope, key_hash) IN (
                SELECT scope, key_hash FROM core.sign_in_try WHERE scope = ? AND last_at < ?
                FOR UPDATE SKIP LOCKED)\
              """)) {
        change.setString(1, scope.name());
        change.setObject(2, now.minus(scope.kept).atOffset(ZoneOffset.UTC));
        change.executeUpdate();
      }
    }
  }
}
