package com.filesacross.transfers.requests;

import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.ids.Ids;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The rows of transfers.delivery, for the practice of the transaction. The Request is held by
 * whoever changes one.
 */
final class DeliveryRows {

  /**
   * @param sent null for a draft
   * @param questionToldAt when an email asked last about what isn't accepted, or null
   * @param answeredAt when somebody answered last since it was sent, or null
   * @param isDelayTold whether it was said that its checks take long
   * @param givenUp how many files the net removed since it was sent, because this wasn't looked
   *     after in time
   */
  record Row(
      UUID id,
      ShownDelivery.Sent sent,
      Instant questionToldAt,
      Instant answeredAt,
      boolean isDelayTold,
      int givenUp) {
    boolean isDraft() {
      return sent == null;
    }
  }

  private DeliveryRows() {}

  /** Every round of a Request, the newest first. */
  static List<Row> of(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, sent_at, sender_name, kind, question_told_at, delay_told_at IS NOT NULL, given_up,
              answered_at
            FROM transfers.delivery
            WHERE request_id = ? ORDER BY round DESC\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Row>();
        while (answer.next()) {
          var sentAt = answer.getObject(2, OffsetDateTime.class);
          var toldAt = answer.getObject(5, OffsetDateTime.class);
          var answeredAt = answer.getObject(8, OffsetDateTime.class);
          found.add(
              new Row(
                  answer.getObject(1, UUID.class),
                  sentAt == null
                      ? null
                      : new ShownDelivery.Sent(
                          sentAt.toInstant(),
                          answer.getString(3),
                          Known.of(DeliveryKind.class, answer.getString(4))),
                  toldAt == null ? null : toldAt.toInstant(),
                  answeredAt == null ? null : answeredAt.toInstant(),
                  answer.getBoolean(6),
                  answer.getInt(7)));
        }
        return found;
      }
    }
  }

  /** Which time it was that something was sent last. It was sent before. */
  static int newestRound(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT max(round) FROM transfers.delivery WHERE request_id = ? AND sent_at IS NOT NULL\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  /** What was added and not sent yet, if anything ever was. */
  static Optional<UUID> draft(Connection connection, UUID request) throws SQLException {
    return of(connection, request).stream().filter(Row::isDraft).map(Row::id).findFirst();
  }

  /** What was sent last. */
  static Optional<Row> sent(Connection connection, UUID request) throws SQLException {
    return of(connection, request).stream().filter(row -> !row.isDraft()).findFirst();
  }

  /**
   * A draft that was sent before.
   *
   * @param at when it became a draft again
   * @param refused why files weren't accepted since it was sent, once for each file. It stays so,
   *     whatever becomes of the draft
   */
  record Returned(UUID delivery, Instant at, ReturnedWhy why, List<RefusedWhy> refused) {}

  /** The draft of a Request, when it was sent before. */
  static Optional<Returned> returned(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, returned_at, returned_why, refused_whys FROM transfers.delivery
            WHERE request_id = ? AND returned_why IS NOT NULL\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Returned(
                    answer.getObject(1, UUID.class),
                    answer.getObject(2, OffsetDateTime.class).toInstant(),
                    ReturnedWhy.valueOf(answer.getString(3)),
                    whys(answer.getArray(4))))
            : Optional.empty();
      }
    }
  }

  private static List<RefusedWhy> whys(Array stored) throws SQLException {
    return Stream.of((String[]) stored.getArray()).map(RefusedWhy::valueOf).toList();
  }

  /** Some weren't accepted after it was sent. */
  static void addRefused(Connection connection, UUID delivery, RefusedWhy why, int count)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET refused_whys = refused_whys || array_fill(?::text, ARRAY[?])
            WHERE id = ?\
            """)) {
      change.setString(1, why.name());
      change.setInt(2, count);
      change.setObject(3, delivery);
      change.executeUpdate();
    }
  }

  /** How many weren't accepted since it was sent, also those that nobody asks about any more. */
  static int countRefused(Connection connection, UUID delivery) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT cardinality(refused_whys) FROM transfers.delivery WHERE id = ?")) {
      question.setObject(1, delivery);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  /**
   * The net removed files of a sent one. For a draft, that is how it ends, and nothing is noted.
   */
  static void addGivenUp(Connection connection, UUID delivery, int files) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET given_up = given_up + ? WHERE id = ? AND state = 'SENT'\
            """)) {
      change.setInt(1, files);
      change.setObject(2, delivery);
      change.executeUpdate();
    }
  }

  /**
   * The only way back of a sent one: it is the draft of the same round again. Who sent it goes, and
   * so does its press, which can't send it a second time.
   */
  static void giveBack(Connection connection, UUID delivery, ReturnedWhy why, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET state = 'DRAFT', kind = NULL, sender_name = NULL,
              presses = presses || press, press = NULL, sent_at = NULL, question_told_at = NULL, delay_told_at = NULL,
              answered_at = NULL, given_up = 0, returned_at = ?, returned_why = ?
            WHERE id = ?\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setString(2, why.name());
      change.setObject(3, delivery);
      change.executeUpdate();
    }
  }

  static void noteQuestionTold(Connection connection, UUID delivery, Instant at)
      throws SQLException {
    note(connection, delivery, "question_told_at", at);
  }

  static void noteAnswered(Connection connection, UUID delivery, Instant at) throws SQLException {
    note(connection, delivery, "answered_at", at);
  }

  static void noteDelayTold(Connection connection, UUID delivery, Instant at) throws SQLException {
    note(connection, delivery, "delay_told_at", at);
  }

  private static void note(Connection connection, UUID delivery, String column, Instant at)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.delivery SET " + column + " = ? WHERE id = ?")) {
      change.setObject(1, at.atOffset(ZoneOffset.UTC));
      change.setObject(2, delivery);
      change.executeUpdate();
    }
  }

  /** The draft of the next round. There is never a second one. */
  static UUID begin(Connection connection, UUID request, Instant now) throws SQLException {
    var id = Ids.next(now);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.delivery (id, request_id, round, made_at)
            SELECT ?, ?, coalesce(max(round), 0) + 1, ? FROM transfers.delivery WHERE request_id = ?\
            """)) {
      change.setObject(1, id);
      change.setObject(2, request);
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.setObject(4, request);
      change.executeUpdate();
      return id;
    }
  }

  static void send(
      Connection connection,
      UUID draft,
      DeliveryKind kind,
      String senderName,
      UUID press,
      Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET state = 'SENT', kind = ?, sender_name = ?, press = ?,
              sent_at = ?, returned_at = NULL, returned_why = NULL, refused_whys = '{}',
              copy_tries = 0, copy_next_at = NULL
            WHERE id = ?\
            """)) {
      change.setString(1, kind.name());
      change.setString(2, senderName);
      change.setObject(3, press);
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.setObject(5, draft);
      change.executeUpdate();
    }
  }

  /** Whether it sent something before, also when that isn't sent any more. */
  static boolean hasPress(Connection connection, UUID request, UUID press) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.delivery WHERE request_id = ? AND ? = ANY (presses || press)")) {
      question.setObject(1, request);
      question.setObject(2, press);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  static void deleteDraft(Connection connection, UUID request) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM transfers.delivery WHERE request_id = ? AND state = 'DRAFT'")) {
      change.setObject(1, request);
      change.executeUpdate();
    }
  }

  static Optional<UUID> requestOf(Connection connection, UUID delivery) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT request_id FROM transfers.delivery WHERE id = ?")) {
      question.setObject(1, delivery);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }
}
