package com.filesacross.core.files;

import com.filesacross.core.files.IncomingFiles.Purpose;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * One file as the checks see it.
 *
 * @param storedName as the store calls it
 * @param tag which object that is, or null before it has arrived
 * @param purpose what it was sent for
 * @param name null when it was given up
 */
record ArrivedFile(
    UUID id,
    UUID subject,
    UUID storedName,
    String tag,
    Purpose purpose,
    String name,
    long size,
    IncomingState state,
    int checkTries) {

  /** Held until the end of the transaction. Nothing when it is gone. */
  static Optional<ArrivedFile> hold(Connection connection, UUID id) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT subject_id, stored_name, etag, name, size, state, check_tries, purpose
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
                    Purpose.valueOf(answer.getString(8)),
                    answer.getString(4),
                    answer.getLong(5),
                    IncomingState.valueOf(answer.getString(6)),
                    answer.getInt(7)))
            : Optional.empty();
      }
    }
  }

  /** Whether somebody is there that it must be about. */
  boolean isRecord() {
    return purpose == Purpose.RECORD;
  }

  /** Neither its name nor anything of the store. */
  @Override
  public String toString() {
    return "ArrivedFile " + id + " " + state;
  }
}
