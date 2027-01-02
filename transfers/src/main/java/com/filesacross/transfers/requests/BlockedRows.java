package com.filesacross.transfers.requests;

import com.filesacross.core.files.ReleasedFiles;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * That somebody blocked received files, and what they said about each. The rows of
 * transfers.files_blocked and transfers.blocked_file, for the practice of the transaction. They
 * stay when the files are gone, and hold no name of anybody and of no file.
 */
final class BlockedRows {

  /** SQL: whether nothing has come in place of what the event "e" blocked. */
  private static final String IS_OPEN =
      """
      NOT EXISTS (SELECT FROM transfers.delivery n WHERE n.request_id = e.request_id
        AND n.released_at IS NOT NULL AND n.round > e.after_round)\
      """;

  private BlockedRows() {}

  /**
   * @param answers about each file that the practice had then
   */
  record Event(
      UUID id, UUID by, Instant at, Map<UUID, FileAnswer> answers, List<BlockedReader> told) {}

  /** What came of a press before. */
  static Optional<Event> ofPress(Connection connection, UUID request, UUID press)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.id, e.blocked_by, e.blocked_at, f.file_id, f.answer
            FROM transfers.files_blocked e JOIN transfers.blocked_file f ON f.event_id = e.id
            WHERE e.request_id = ? AND e.press = ?\
            """)) {
      question.setObject(1, request);
      question.setObject(2, press);
      try (var answer = question.executeQuery()) {
        Event found = null;
        while (answer.next()) {
          if (found == null) {
            found =
                new Event(
                    answer.getObject(1, UUID.class),
                    answer.getObject(2, UUID.class),
                    answer.getObject(3, OffsetDateTime.class).toInstant(),
                    new TreeMap<>(),
                    told(connection, answer.getObject(1, UUID.class)));
          }
          found
              .answers()
              .put(answer.getObject(4, UUID.class), FileAnswer.valueOf(answer.getString(5)));
        }
        return Optional.ofNullable(found);
      }
    }
  }

  /**
   * @param afterRound as in {@link FilesAsked#add}
   * @param held every file that the event has an answer for
   */
  static void add(
      Connection connection,
      UUID request,
      Event event,
      int afterRound,
      UUID press,
      List<ReleasedFiles.Held> held)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.files_blocked
              (id, request_id, why, after_round, blocked_by, blocked_at, press, told)
            VALUES (?, ?, 'WRONG_PATIENT', ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, event.id());
      change.setObject(2, request);
      change.setInt(3, afterRound);
      change.setObject(4, event.by());
      change.setObject(5, event.at().atOffset(ZoneOffset.UTC));
      change.setObject(6, press);
      change.setArray(
          7, connection.createArrayOf("text", event.told().stream().map(Enum::name).toArray()));
      change.executeUpdate();
    }
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.blocked_file
              (event_id, file_id, request_id, delivery_id, number, answer)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      for (var file : held) {
        change.setObject(1, event.id());
        change.setObject(2, file.id());
        change.setObject(3, request);
        change.setObject(4, file.subject());
        change.setInt(5, file.number());
        change.setString(6, event.answers().get(file.id()).name());
        change.addBatch();
      }
      change.executeBatch();
    }
  }

  /** The email with the new link leaves now, and it tells the Old Practice of what was blocked. */
  static void noteAsked(Connection connection, UUID request) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.files_blocked e SET told = told || ARRAY['OLD_PRACTICE']
            WHERE e.request_id = ? AND NOT 'OLD_PRACTICE' = ANY (e.told) AND %s
              AND EXISTS (SELECT FROM transfers.files_asked a
                WHERE (a.request_id, a.press) = (e.request_id, e.press))\
            """
                .formatted(IS_OPEN))) {
      change.setObject(1, request);
      change.executeUpdate();
    }
  }

  /** Their days were over, and nothing of them is left. */
  static void noteDeleted(Connection connection, Collection<UUID> files, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.blocked_file SET deleted_at = ?
            WHERE file_id = ANY (?) AND answer <> 'THEIRS' AND deleted_at IS NULL\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setArray(2, connection.createArrayOf("uuid", files.toArray()));
      change.executeUpdate();
    }
  }

  static Optional<UUID> requestOf(Connection connection, UUID event) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT request_id FROM transfers.files_blocked WHERE id = ?")) {
      question.setObject(1, event);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  /** For whom an email was written until now. */
  static List<BlockedReader> told(Connection connection, UUID event) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT told FROM transfers.files_blocked WHERE id = ?")) {
      question.setObject(1, event);
      try (var answer = question.executeQuery()) {
        answer.next();
        return Stream.of((String[]) answer.getArray(1).getArray())
            .map(BlockedReader::valueOf)
            .toList();
      }
    }
  }

  /** Whether the Old Practice should still send something for what this event blocked. */
  static boolean isOpen(Connection connection, UUID event) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT %s AND EXISTS (SELECT FROM transfers.files_asked a
              WHERE (a.request_id, a.press) = (e.request_id, e.press))
            FROM transfers.files_blocked e WHERE e.id = ?\
            """
                .formatted(IS_OPEN))) {
      question.setObject(1, event);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  /**
   * What the Old Practice must send again, or nothing. Only while {@link FilesAsked} says that it
   * is asked for something. Each file has its number and its day, and its name only for the mailbox
   * that sent it: another patient can be named in it. That is asked of what stands for the address,
   * never of its text. What the practice said about a file isn't here.
   */
  static Optional<SentRequest.Replace> toReplace(Connection connection, UUID request, ZoneId zone)
      throws SQLException {
    if (FilesAsked.openKind(connection, request).isEmpty()) {
      return Optional.empty();
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT f.number, d.sent_at, CASE WHEN d.came_mark = r.sent_mark THEN i.name END,
              i.delete_at
            FROM transfers.files_blocked e JOIN transfers.blocked_file f ON f.event_id = e.id
              JOIN transfers.delivery d ON d.id = f.delivery_id
              JOIN transfers.request r ON r.id = e.request_id
              LEFT JOIN core.incoming_file i ON i.id = f.file_id AND i.state = 'LOCKED'
            WHERE e.request_id = ? AND f.answer <> 'THEIRS' AND %s
            ORDER BY d.round DESC, f.number\
            """
                .formatted(IS_OPEN))) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var files = new ArrayList<SentRequest.ToReplace>();
        LocalDate last = null;
        while (answer.next()) {
          files.add(
              new SentRequest.ToReplace(
                  answer.getInt(1),
                  LocalDate.ofInstant(answer.getObject(2, OffsetDateTime.class).toInstant(), zone),
                  answer.getString(3)));
          var end = answer.getObject(4, OffsetDateTime.class);
          if (end != null) {
            var day = LocalDate.ofInstant(end.toInstant(), zone);
            last = last == null || day.isAfter(last) ? day : last;
          }
        }
        return files.isEmpty()
            ? Optional.empty()
            : Optional.of(new SentRequest.Replace(List.copyOf(files), last));
      }
    }
  }

  /** Those that are still there, by the time with which they came, the newest first. */
  static List<OpenedRequest.BlockedFiles> there(Connection connection, UUID request, ZoneId zone)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT d.round, d.released_at, i.delete_at, count(*)
            FROM transfers.delivery d JOIN core.incoming_file i ON i.subject_id = d.id
            WHERE d.request_id = ? AND i.state = 'LOCKED'
            GROUP BY d.round, d.released_at, i.delete_at ORDER BY d.round DESC, i.delete_at DESC\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<OpenedRequest.BlockedFiles>();
        while (answer.next()) {
          found.add(
              new OpenedRequest.BlockedFiles(
                  answer.getInt(1),
                  answer.getObject(2, OffsetDateTime.class).toInstant(),
                  answer.getInt(4),
                  LocalDate.ofInstant(
                      answer.getObject(3, OffsetDateTime.class).toInstant(), zone)));
        }
        return found;
      }
    }
  }

  /** Whether the Request was sent at this moment or later. */
  static boolean wasSentSince(Connection connection, UUID request, Instant at) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT EXISTS (SELECT FROM transfers.request_sending
              WHERE request_id = ? AND sent_at >= ?::timestamptz)\
            """)) {
      question.setObject(1, request);
      question.setObject(2, at.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }
}
