package com.filesacross.core.signin;

import com.filesacross.core.ids.Ids;
import com.filesacross.core.signin.PasskeyCheck.Made;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Reads and changes the table of passkeys. Whoever changes it holds the person before. */
final class PasskeyTable {

  /**
   * @param publicKey as {@link PasskeyCheck} made it
   * @param canBeCopied whether the device can give it to another one
   * @param lastUsedAt null until its first use, and until then it doesn't count
   */
  record Stored(
      UUID id,
      UUID person,
      String name,
      byte[] credentialId,
      byte[] publicKey,
      long counter,
      boolean canBeCopied,
      Instant addedAt,
      Instant lastUsedAt) {

    boolean isUsed() {
      return lastUsedAt != null;
    }
  }

  private PasskeyTable() {}

  /** The oldest first. */
  static List<Stored> of(Connection connection, UUID person) throws SQLException {
    return find(connection, "person_id = ? ORDER BY added_at, id", person);
  }

  /**
   * @param credentialId as the device made it
   */
  static Optional<Stored> find(Connection connection, byte[] credentialId) throws SQLException {
    return find(connection, "credential_id = ?", credentialId).stream().findFirst();
  }

  private static List<Stored> find(Connection connection, String condition, Object value)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, person_id, name, credential_id, public_key, counter, can_be_copied, added_at,
              last_used_at
            FROM core.passkey WHERE\
            """
                + " "
                + condition)) {
      question.setObject(1, value);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Stored>();
        while (answer.next()) {
          found.add(
              new Stored(
                  answer.getObject(1, UUID.class),
                  answer.getObject(2, UUID.class),
                  answer.getString(3),
                  answer.getBytes(4),
                  answer.getBytes(5),
                  answer.getLong(6),
                  answer.getBoolean(7),
                  moment(answer, 8),
                  moment(answer, 9)));
        }
        return found;
      }
    }
  }

  private static Instant moment(ResultSet answer, int column) throws SQLException {
    var moment = answer.getObject(column, OffsetDateTime.class);
    return moment == null ? null : moment.toInstant();
  }

  /** Nothing when somebody has it already. */
  static Optional<UUID> add(Connection connection, UUID person, String name, Made made, Instant now)
      throws SQLException {
    var id = Ids.next(now);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.passkey (id, person_id, name, credential_id, public_key, counter,
              can_be_copied, added_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (credential_id) DO NOTHING\
            """)) {
      change.setObject(1, id);
      change.setObject(2, person);
      change.setString(3, name);
      change.setBytes(4, made.credentialId());
      change.setBytes(5, made.publicKey());
      change.setLong(6, made.counter());
      change.setBoolean(7, made.canBeCopied());
      change.setObject(8, now.atOffset(ZoneOffset.UTC));
      return change.executeUpdate() == 1 ? Optional.of(id) : Optional.empty();
    }
  }

  /**
   * Counts a use. False when the passkey was removed since it was read, or was used with this
   * counter or a later one, also at the same moment. A clock that was set back changes nothing.
   */
  static boolean use(Connection connection, UUID id, long counter, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.passkey SET counter = ?,
              first_used_at = coalesce(first_used_at, greatest(?, added_at)),
              last_used_at = greatest(?, added_at, last_used_at)
            WHERE id = ? AND (counter < ? OR (counter = 0 AND ? = 0))\
            """)) {
      change.setLong(1, counter);
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.setObject(4, id);
      change.setLong(5, counter);
      change.setLong(6, counter);
      return change.executeUpdate() == 1;
    }
  }

  static void delete(Connection connection, UUID id) throws SQLException {
    try (var change = connection.prepareStatement("DELETE FROM core.passkey WHERE id = ?")) {
      change.setObject(1, id);
      change.executeUpdate();
    }
  }

  static int deleteAll(Connection connection, UUID person) throws SQLException {
    try (var change = connection.prepareStatement("DELETE FROM core.passkey WHERE person_id = ?")) {
      change.setObject(1, person);
      return change.executeUpdate();
    }
  }
}
