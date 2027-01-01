package com.filesacross.transfers.requests;

import com.filesacross.core.files.Upload;
import com.filesacross.core.ids.Ids;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The rows of transfers.file_confirmation, for the practice of the transaction: who said of a file
 * that it is about the right person. None ever changes, whatever becomes of the file.
 */
final class ConfirmationRows {

  private ConfirmationRows() {}

  /**
   * @param files those that somebody had to look into
   * @param name as the person typed it
   * @param now the moment of the entry in the History
   */
  static void add(
      Connection connection, UUID request, List<Upload.Shown> files, String name, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.file_confirmation (id, request_id, file_id, compared, name, said_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      for (var file : files) {
        change.setObject(1, Ids.next(now));
        change.setObject(2, request);
        change.setObject(3, file.id());
        change.setString(4, file.compared().name());
        change.setString(5, name);
        change.setObject(6, now.atOffset(ZoneOffset.UTC));
        change.addBatch();
      }
      change.executeBatch();
    }
  }

  /** Who said something, by the moment. Without one where two people did at the same moment. */
  static Map<Instant, String> names(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT said_at, min(name) FROM transfers.file_confirmation WHERE request_id = ?
            GROUP BY said_at HAVING count(DISTINCT name) = 1\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var names = new HashMap<Instant, String>();
        while (answer.next()) {
          names.put(answer.getObject(1, OffsetDateTime.class).toInstant(), answer.getString(2));
        }
        return names;
      }
    }
  }
}
