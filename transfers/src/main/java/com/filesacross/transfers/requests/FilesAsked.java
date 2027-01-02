package com.filesacross.transfers.requests;

import com.filesacross.core.people.Names;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * What a practice still needed after its Old Practice had sent files, or had to. The rows of
 * transfers.files_asked, for the practice of the transaction.
 *
 * <p>This is also the one answer to whether more files are being asked for, for the page of the Old
 * Practice, the email and the reminder: from the moment somebody asks until the practice gets the
 * next files, whatever happens to the Request meanwhile. Only when they came another way, nothing
 * is missing any more either.
 */
final class FilesAsked {

  private static final String NEWEST_FIRST = " ORDER BY after_round DESC, asked_at DESC, id DESC";

  /**
   * SQL: whether nothing has come for the row "a" yet. While the Request is Complete, somebody
   * confirmed what came, or recorded that it arrived another way. It goes on only with another row,
   * and only the newest one can be open.
   */
  private static final String IS_OPEN =
      """
      (NOT EXISTS (SELECT FROM transfers.delivery d WHERE d.request_id = a.request_id
        AND d.released_at IS NOT NULL AND d.round > a.after_round)
      AND NOT EXISTS (SELECT FROM transfers.request r
        WHERE r.id = a.request_id AND r.status = 'INVENTED'))\
      """;

  /** SQL: when somebody asked for the last time for the Request "r", or nothing. */
  static final String LAST_ASKED_AT =
      "SELECT max(a.asked_at) FROM transfers.files_asked a WHERE a.request_id = r.id";

  private FilesAsked() {}

  /** What came with a press before. */
  record Pressed(UUID by, String message) {

    /** Never the message, because this can get into a log. */
    @Override
    public String toString() {
      return "Pressed by " + by;
    }
  }

  static Optional<Pressed> ofPress(Connection connection, UUID request, UUID press)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT asked_by, message FROM transfers.files_asked
            WHERE request_id = ? AND press = ?\
            """)) {
      question.setObject(1, request);
      question.setObject(2, press);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(new Pressed(answer.getObject(1, UUID.class), answer.getString(2)))
            : Optional.empty();
      }
    }
  }

  /**
   * @param afterRound the last one that the practice got, or 0
   */
  static void add(
      Connection connection,
      UUID id,
      UUID request,
      int afterRound,
      String message,
      UUID by,
      UUID press,
      Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.files_asked
              (id, request_id, after_round, message, asked_by, press, asked_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setObject(2, request);
      change.setInt(3, afterRound);
      change.setString(4, message);
      change.setObject(5, by);
      change.setObject(6, press);
      change.setObject(7, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** What the Old Practice must send now, or nothing when it is only asked for the Record. */
  static Optional<SentRequest.Asked> open(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT message, asked_at, "
                + IS_OPEN
                + " FROM transfers.files_asked a WHERE request_id = ?"
                + NEWEST_FIRST
                + " LIMIT 1")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(3)
            ? Optional.of(
                new SentRequest.Asked(
                    answer.getString(1), answer.getObject(2, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }

  /** The ID of the last time that somebody asked, or nothing when nobody has. */
  static Optional<UUID> newest(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT id FROM transfers.files_asked WHERE request_id = ?"
                + NEWEST_FIRST
                + " LIMIT 1")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  /** The last round before anybody asked for the first time, or nothing when nobody has. */
  static OptionalInt firstAfter(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT min(after_round) FROM transfers.files_asked WHERE request_id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        var round = answer.getObject(1, Integer.class);
        return round == null ? OptionalInt.empty() : OptionalInt.of(round);
      }
    }
  }

  static boolean isOpen(Connection connection, UUID request) throws SQLException {
    return open(connection, request).isPresent();
  }

  /** Every one, for the practice itself, the newest first. Only the newest can be open. */
  static List<OpenedRequest.AskedFiles> all(Connection connection, UUID request)
      throws SQLException {
    record Row(UUID id, UUID press, UUID by, Instant at, String message, boolean isOpen) {}
    var rows = new ArrayList<Row>();
    try (var question =
        connection.prepareStatement(
            "SELECT id, press, asked_by, asked_at, message, "
                + IS_OPEN
                + " FROM transfers.files_asked a WHERE request_id = ?"
                + NEWEST_FIRST)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          rows.add(
              new Row(
                  answer.getObject(1, UUID.class),
                  answer.getObject(2, UUID.class),
                  answer.getObject(3, UUID.class),
                  answer.getObject(4, OffsetDateTime.class).toInstant(),
                  answer.getString(5),
                  rows.isEmpty() && answer.getBoolean(6)));
        }
      }
    }
    var names = Names.of(connection, rows.stream().map(Row::by).toList());
    return rows.stream()
        .map(row ->
            new OpenedRequest.AskedFiles(
                row.id(), row.press(), names.get(row.by()), row.at(), row.message(), row.isOpen()))
        .toList();
  }
}
