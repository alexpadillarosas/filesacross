package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * The one answer to what an Old Practice can do with files for a Request now. Before a Record
 * arrived, its status says so. Afterwards it stays at Received while a missing file is added and
 * checked, so the status alone says nothing then. Whether the link can be used at this moment is
 * another question, which {@link LinkConditions} answers.
 */
enum FilesStage {
  /** Files can be added, removed and sent. */
  OPEN,
  /** What was sent is being checked, and the practice doesn't have it yet. */
  CHECKING,
  /** Nothing can be sent, and nothing that was sent waits. */
  NONE;

  /**
   * SQL: whether the link of the Request "r" is only for adding missing files, also while it is
   * locked, on hold or over. Once it has ended, nothing that was added is there any more.
   */
  static final String IS_FOR_ADDING =
      """
      EXISTS (SELECT FROM core.access_grant w WHERE w.subject_id = r.id AND w.purpose = 'UPLOAD'
        AND w.ended_at IS NULL AND w.adding_from IS NOT NULL)\
      """;

  /**
   * SQL: whether an added file of the Request "r" was sent and the practice doesn't have it yet.
   */
  static final String IS_ADDITION_CHECKED =
      """
      (r.status = 'RECEIVED' AND %s AND EXISTS (SELECT FROM transfers.delivery s
        WHERE s.request_id = r.id AND s.state = 'SENT' AND s.released_at IS NULL
          AND NOT EXISTS (SELECT FROM transfers.delivery n
            WHERE n.request_id = r.id AND n.round > s.round)))\
      """
          .formatted(IS_FOR_ADDING);

  /** SQL: the same for everything that was sent for the Request "r". */
  static final String IS_CHECKED = "(r.status = 'BEING_CHECKED' OR " + IS_ADDITION_CHECKED + ")";

  /** Whoever goes on from the answer holds the Request, or its pack. */
  static FilesStage of(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT r.status, %s, %s FROM transfers.request r WHERE r.id = ?"
                .formatted(IS_CHECKED, IS_FOR_ADDING))) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return NONE;
        }
        if (answer.getBoolean(2)) {
          return CHECKING;
        }
        // While a Record can be sent. Whoever asked for help can still do it.
        return switch (Known.of(Status.class, answer.getString(1))) {
          case OPENED, CANNOT_UPLOAD -> OPEN;
          case RECEIVED -> answer.getBoolean(3) ? OPEN : NONE;
          case null, default -> NONE;
        };
      }
    }
  }
}
