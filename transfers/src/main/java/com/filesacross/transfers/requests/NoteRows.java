package com.filesacross.transfers.requests;

import com.filesacross.core.people.Names;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

/**
 * The rows of transfers.request_note, for the practice of the transaction, and those of
 * transfers.request_note_deletion, which say that there was one and nothing of what it said.
 */
final class NoteRows {

  private NoteRows() {}

  /** What came with a press before. */
  record Pressed(UUID author, String text) {

    /** Never the text, because this can get into a log. */
    @Override
    public String toString() {
      return "Pressed by " + author;
    }
  }

  static Optional<Pressed> ofPress(Connection connection, UUID request, UUID press)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT author, text FROM transfers.request_note WHERE request_id = ? AND press = ?")) {
      question.setObject(1, request);
      question.setObject(2, press);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(new Pressed(answer.getObject(1, UUID.class), answer.getString(2)))
            : Optional.empty();
      }
    }
  }

  /** Whether this press saved a note that was deleted since then. */
  static boolean wasDeleted(Connection connection, UUID request, UUID press) throws SQLException {
    return isThere(
        connection,
        "SELECT 1 FROM transfers.request_note_deletion WHERE request_id = ? AND press = ?",
        request,
        press);
  }

  static boolean isDeleted(Connection connection, UUID request, UUID note) throws SQLException {
    return isThere(
        connection,
        "SELECT 1 FROM transfers.request_note_deletion WHERE request_id = ? AND id = ?",
        request,
        note);
  }

  private static boolean isThere(Connection connection, String sql, UUID request, UUID id)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setObject(1, request);
      question.setObject(2, id);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** When the one at this place was added, counted from the newest. Deleted ones count, too. */
  static Optional<Instant> nthLast(Connection connection, UUID request, int place)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT added_at FROM (
              SELECT added_at FROM transfers.request_note WHERE request_id = ?
              UNION ALL
              SELECT added_at FROM transfers.request_note_deletion WHERE request_id = ?) every
            ORDER BY added_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, request);
      question.setObject(2, request);
      question.setInt(3, place - 1);
      return moment(question);
    }
  }

  static void add(
      Connection connection,
      UUID id,
      UUID request,
      String text,
      UUID author,
      UUID press,
      Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.request_note (id, request_id, text, author, press, added_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setObject(2, request);
      change.setString(3, text);
      change.setObject(4, author);
      change.setObject(5, press);
      change.setObject(6, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * For good. The database deletes the note itself, once it knows that a Practice Admin does it.
   *
   * @return false when there is no such note on this Request, and then nothing was changed
   */
  static boolean delete(Connection connection, UUID request, UUID note, UUID person, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.request_note_deletion
              (id, request_id, press, added_at, deleted_by, deleted_at)
            SELECT id, request_id, press, added_at, ?, ? FROM transfers.request_note
            WHERE request_id = ? AND id = ?\
            """)) {
      change.setObject(1, person);
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setObject(3, request);
      change.setObject(4, note);
      return change.executeUpdate() == 1;
    }
  }

  /** When a note was added, also one that was deleted while a page still showed it. */
  static Optional<Instant> addedAt(Connection connection, UUID request, UUID note)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT added_at FROM transfers.request_note WHERE request_id = ? AND id = ?
            UNION ALL
            SELECT added_at FROM transfers.request_note_deletion WHERE request_id = ? AND id = ?\
            """)) {
      question.setObject(1, request);
      question.setObject(2, note);
      question.setObject(3, request);
      question.setObject(4, note);
      return moment(question);
    }
  }

  private static Optional<Instant> moment(java.sql.PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      return answer.next()
          ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant())
          : Optional.empty();
    }
  }

  record Row(UUID id, UUID author, String text, Instant at) {

    /** Never the text. */
    @Override
    public String toString() {
      return "Row " + id;
    }
  }

  /**
   * @param before the note after which to go on, or null for the newest
   * @param at when that one was added
   */
  static NotesPart part(Connection connection, UUID request, UUID before, Instant at, int most)
      throws SQLException {
    var rows = new ArrayList<Row>();
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, author, text, added_at FROM transfers.request_note
            WHERE request_id = ? AND (?::uuid IS NULL OR (added_at, id) < (?, ?))
            ORDER BY added_at DESC, id DESC LIMIT ?\
            """)) {
      question.setObject(1, request);
      question.setObject(2, before, java.sql.Types.OTHER);
      question.setObject(
          3,
          at == null ? null : at.atOffset(ZoneOffset.UTC),
          java.sql.Types.TIMESTAMP_WITH_TIMEZONE);
      question.setObject(4, before, java.sql.Types.OTHER);
      question.setInt(5, most + 1);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          rows.add(
              new Row(
                  answer.getObject(1, UUID.class),
                  answer.getObject(2, UUID.class),
                  answer.getString(3),
                  answer.getObject(4, OffsetDateTime.class).toInstant()));
        }
      }
    }
    var shown = rows.subList(0, Math.min(rows.size(), most));
    var names = Names.of(connection, shown.stream().map(Row::author).toList());
    return new NotesPart(
        shown.stream()
            .map(row -> new Note(row.id(), names.get(row.author()), row.text(), row.at()))
            .toList(),
        rows.size() > most);
  }
}
