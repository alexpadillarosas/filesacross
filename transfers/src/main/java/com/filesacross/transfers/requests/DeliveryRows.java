package com.filesacross.transfers.requests;

import com.filesacross.core.ids.Ids;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The rows of transfers.delivery, for the practice of the transaction. The Request is held by
 * whoever changes one.
 */
final class DeliveryRows {

  /**
   * @param sent null for a draft
   */
  record Row(UUID id, ShownDelivery.Sent sent) {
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
            SELECT id, sent_at, sender_name, kind FROM transfers.delivery
            WHERE request_id = ? ORDER BY round DESC\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Row>();
        while (answer.next()) {
          var sentAt = answer.getObject(2, OffsetDateTime.class);
          found.add(
              new Row(
                  answer.getObject(1, UUID.class),
                  sentAt == null
                      ? null
                      : new ShownDelivery.Sent(
                          sentAt.toInstant(),
                          answer.getString(3),
                          Known.of(DeliveryKind.class, answer.getString(4)))));
        }
        return found;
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
              sent_at = ?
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

  static boolean hasPress(Connection connection, UUID request, UUID press) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.delivery WHERE request_id = ? AND press = ?")) {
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
