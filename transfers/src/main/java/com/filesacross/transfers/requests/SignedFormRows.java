package com.filesacross.transfers.requests;

import com.filesacross.core.gate.SigningDevice;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Which file is the Signed Form of a SigningPack, and how it was signed. */
final class SignedFormRows {

  private SignedFormRows() {}

  static void add(
      Connection connection,
      UUID pack,
      UUID file,
      SigningMethod method,
      SigningDevice device,
      int words,
      Instant signedAt,
      String helper)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.signed_form (pack_id, file_id, method, device, words, signed_at,
              helper_name)
            VALUES (?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, pack);
      change.setObject(2, file);
      change.setString(3, method.name());
      change.setString(4, device.name());
      change.setInt(5, words);
      change.setObject(6, signedAt.atOffset(ZoneOffset.UTC));
      change.setString(7, helper);
      change.executeUpdate();
    }
  }

  static Optional<UUID> fileOf(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT file_id FROM transfers.signed_form WHERE pack_id = ?")) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }
}
