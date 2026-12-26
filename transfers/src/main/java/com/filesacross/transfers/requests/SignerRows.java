package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Who signed for a Patient, and that Staff checked that person. */
final class SignerRows {

  private SignerRows() {}

  /** In the transaction of the signature. It never changes. */
  static void add(Connection connection, UUID pack, WhoSigns.SomeoneElse signer)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.signer (pack_id, name, email, phone, authority, authority_words)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, pack);
      change.setString(2, signer.name());
      change.setString(3, signer.email());
      change.setString(4, signer.phone());
      change.setString(5, signer.authority().name());
      change.setString(6, signer.words());
      change.executeUpdate();
    }
  }

  /** Nothing when the Patient signed, or nobody yet. */
  static Optional<WhoSigns.SomeoneElse> of(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT name, email, phone, authority, authority_words FROM transfers.signer
            WHERE pack_id = ?\
            """)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new WhoSigns.SomeoneElse(
                    answer.getString(1),
                    answer.getString(2),
                    answer.getString(3),
                    Authority.valueOf(answer.getString(4)),
                    answer.getString(5)))
            : Optional.empty();
      }
    }
  }

  static Optional<SignerCheck> check(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT c.version, c.seen, c.checked_by, p.name, c.checked_at
            FROM transfers.signer_check c LEFT JOIN core.person p ON p.id = c.checked_by
            WHERE c.pack_id = ?\
            """)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new SignerCheck(
                    answer.getInt(1),
                    answer.getString(2),
                    answer.getObject(3, UUID.class),
                    answer.getString(4),
                    answer.getObject(5, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }

  /** The first one, or a correction, of which only the last one stays. */
  static void saveCheck(Connection connection, UUID pack, String seen, UUID person, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.signer_check AS c (pack_id, seen, checked_by, checked_at)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (pack_id) DO UPDATE SET (version, seen, checked_by, checked_at) =
              (c.version + 1, excluded.seen, excluded.checked_by, excluded.checked_at)\
            """)) {
      change.setObject(1, pack);
      change.setString(2, seen);
      change.setObject(3, person);
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
