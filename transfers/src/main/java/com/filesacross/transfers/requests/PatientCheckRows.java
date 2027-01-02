package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** The check of a Patient in the database. One stays for each SigningPack, also when it ended. */
final class PatientCheckRows {

  private PatientCheckRows() {}

  static Optional<PatientCheck> of(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT c.version, c.state, c.kind, c.checked_by, p.name, c.checked_at
            FROM transfers.patient_check c LEFT JOIN core.person p ON p.id = c.checked_by
            WHERE c.pack_id = ?\
            """)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new PatientCheck(
                    answer.getInt(1),
                    PatientCheckState.valueOf(answer.getString(2)),
                    PatientCheckKind.valueOf(answer.getString(3)),
                    answer.getObject(4, UUID.class),
                    answer.getString(5),
                    answer.getObject(6, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }

  /** The first one, or in the place of what was there. */
  static void save(
      Connection connection, UUID pack, PatientCheckKind kind, UUID person, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.patient_check AS c
              (pack_id, state, kind, known_before, checked_by, checked_at)
            VALUES (?, 'RECORDED', ?, ?, ?, ?)
            ON CONFLICT (pack_id) DO UPDATE SET
              (version, state, kind, known_before, checked_by, checked_at) = (c.version + 1,
                excluded.state, excluded.kind, excluded.known_before, excluded.checked_by,
                excluded.checked_at)\
            """)) {
      change.setObject(1, pack);
      change.setString(2, kind.name());
      change.setObject(3, kind == PatientCheckKind.MATCHED ? true : null, java.sql.Types.BOOLEAN);
      change.setObject(4, person);
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** It doesn't count any more. Who recorded it, and when, stays. */
  static void end(Connection connection, UUID pack, PatientCheckState why) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.patient_check SET version = version + 1, state = ? WHERE pack_id = ?\
            """)) {
      change.setString(1, why.name());
      change.setObject(2, pack);
      change.executeUpdate();
    }
  }
}
