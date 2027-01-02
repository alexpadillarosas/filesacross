package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/**
 * Writes the Old Practices that a Patient only wrote on the public page. They belong to the
 * practice and to one SigningPack. The Directory never learns of them.
 */
final class TypedRecipients {

  private TypedRecipients() {}

  static void add(Connection connection, UUID pack, List<NamedPractice> typed) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.typed_recipient (pack_id, id, name, suburb) VALUES (?, ?, ?, ?)\
            """)) {
      for (var one : typed) {
        change.setObject(1, pack);
        change.setObject(2, one.id());
        change.setString(3, one.name());
        change.setString(4, one.suburb());
        change.executeUpdate();
      }
    }
  }
}
