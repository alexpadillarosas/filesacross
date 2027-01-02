package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The rows of transfers.request_answer, for the practice of the transaction. None ever changes. */
final class AnswerRows {

  private AnswerRows() {}

  static void add(
      Connection connection,
      UUID id,
      UUID request,
      AnswerKind kind,
      String reason,
      UUID press,
      Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.request_answer (id, request_id, kind, reason, press, answered_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setObject(2, request);
      change.setString(3, kind.name());
      change.setString(4, reason);
      change.setObject(5, press);
      change.setObject(6, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** Everything that was ever answered, the newest first. */
  static List<GivenAnswer> of(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, kind, reason, answered_at FROM transfers.request_answer
            WHERE request_id = ? ORDER BY answered_at DESC, id DESC\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var given = new ArrayList<GivenAnswer>();
        while (answer.next()) {
          given.add(
              new GivenAnswer(
                  answer.getObject(1, UUID.class),
                  Known.of(AnswerKind.class, answer.getString(2)),
                  answer.getString(3),
                  answer.getObject(4, OffsetDateTime.class).toInstant()));
        }
        return given;
      }
    }
  }

  /**
   * The one that counts now, without its reason. None unless the Old Practice can still go on: once
   * Staff let it, or something was sent again, what it said before doesn't count any more.
   */
  static Optional<AnswerKind> current(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT a.kind FROM transfers.request_answer a JOIN transfers.request r
              ON r.id = a.request_id
            WHERE a.request_id = ? AND r.status = 'CANNOT_UPLOAD'
            ORDER BY a.answered_at DESC, a.id DESC LIMIT 1\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.ofNullable(Known.of(AnswerKind.class, answer.getString(1)))
            : Optional.empty();
      }
    }
  }

  /**
   * Whether this is the newest answer to its Request, and nobody let it go on or ended it since.
   */
  static boolean isWaitedFor(Connection connection, UUID id) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT a.kind, r.status FROM transfers.request_answer a JOIN transfers.request r
              ON r.id = a.request_id
            WHERE a.id = ? AND NOT EXISTS (SELECT FROM transfers.request_answer newer
              WHERE newer.request_id = a.request_id
                AND (newer.answered_at, newer.id) > (a.answered_at, a.id))\
            """)) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return false;
        }
        var kind = Known.of(AnswerKind.class, answer.getString(1));
        // One that only a later release knows isn't ours to judge.
        return kind == null || kind.status() == Known.of(Status.class, answer.getString(2));
      }
    }
  }

  /** Whether something with this press was kept, also when only a later release knows what. */
  static boolean hasPress(Connection connection, UUID request, UUID press) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.request_answer WHERE request_id = ? AND press = ?")) {
      question.setObject(1, request);
      question.setObject(2, press);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** What came with this press before, or nothing. */
  static Optional<AnswerKind> ofPress(Connection connection, UUID request, UUID press)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT kind FROM transfers.request_answer WHERE request_id = ? AND press = ?")) {
      question.setObject(1, request);
      question.setObject(2, press);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.ofNullable(Known.of(AnswerKind.class, answer.getString(1)))
            : Optional.empty();
      }
    }
  }

  /** Only those of the given kinds. */
  static int countSince(
      Connection connection, UUID request, Collection<AnswerKind> kinds, Instant moment)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) FROM transfers.request_answer
            WHERE request_id = ? AND answered_at > ? AND kind = ANY (?)\
            """)) {
      question.setObject(1, request);
      question.setObject(2, moment.atOffset(ZoneOffset.UTC));
      question.setArray(
          3, connection.createArrayOf("text", kinds.stream().map(Enum::name).toArray()));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }
}
