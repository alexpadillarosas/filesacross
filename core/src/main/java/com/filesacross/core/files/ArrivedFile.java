package com.filesacross.core.files;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * One file as the checks see it.
 *
 * @param storedName as the store calls it
 * @param tag which object that is, or null before it has arrived
 * @param isRecord whether somebody is there that it must be about
 * @param name null when it was given up
 */
record ArrivedFile(
    UUID id,
    UUID subject,
    UUID storedName,
    String tag,
    boolean isRecord,
    String name,
    long size,
    IncomingState state,
    int checkTries) {

  /** Held until the end of the transaction. Nothing when it is gone. */
  static Optional<ArrivedFile> hold(Connection connection, UUID id) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT subject_id, stored_name, etag, name, size, state, check_tries, purpose = 'RECORD'
            FROM core.incoming_file WHERE id = ? FOR UPDATE\
            """)) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new ArrivedFile(
                    id,
                    answer.getObject(1, UUID.class),
                    answer.getObject(2, UUID.class),
                    answer.getString(3),
                    answer.getBoolean(8),
                    answer.getString(4),
                    answer.getLong(5),
                    IncomingState.valueOf(answer.getString(6)),
                    answer.getInt(7)))
            : Optional.empty();
      }
    }
  }

  /** Neither its name nor anything of the store. */
  @Override
  public String toString() {
    return "ArrivedFile " + id + " " + state;
  }
}
