package com.filesacross.core.details;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.details.PracticeOverview.Inbox;
import com.filesacross.core.details.PracticeOverview.NewInbox;
import com.filesacross.core.email.EmailState;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** The rows of core.reply_inbox, for the practice of the transaction. */
public final class InboxRows {

  enum State {
    WAITING,
    CONFIRMED,
    /** Another one took its place. */
    ENDED
  }

  private InboxRows() {}

  static Inbox inUse(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                "SELECT id, address FROM core.reply_inbox WHERE state = 'CONFIRMED'");
        var answer = question.executeQuery()) {
      return answer.next() ? new Inbox(answer.getObject(1, UUID.class), answer.getString(2)) : null;
    }
  }

  /** Where the practice of the transaction can be reached, or nothing when nobody confirmed any. */
  public static Optional<String> addressInUse(Connection connection) throws SQLException {
    return Optional.ofNullable(inUse(connection)).map(Inbox::address);
  }

  static NewInbox waiting(Connection connection, AccessCodes codes) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT i.id, i.address, i.codes_sent,
                  (SELECT %s FROM core.access_code c LEFT JOIN core.email e ON e.access_code_id = c.id
                    WHERE c.reply_inbox_id = i.id ORDER BY c.made_at DESC, c.id DESC LIMIT 1)
                FROM core.reply_inbox i WHERE i.state = 'WAITING'\
                """
                    .formatted(EmailState.SQL));
        var answer = question.executeQuery()) {
      if (!answer.next()) {
        return null;
      }
      var id = answer.getObject(1, UUID.class);
      var emailState = answer.getString(4);
      return new NewInbox(
          id,
          answer.getString(2),
          answer.getInt(3),
          codes.status(connection, id),
          emailState == null ? null : EmailState.valueOf(emailState));
    }
  }

  /** Null when there is no such row in this practice. */
  static State stateOf(Connection connection, UUID inbox) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT state FROM core.reply_inbox WHERE id = ?")) {
      question.setObject(1, inbox);
      try (var answer = question.executeQuery()) {
        return answer.next() ? State.valueOf(answer.getString(1)) : null;
      }
    }
  }

  static void add(Connection connection, UUID id, String address, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "INSERT INTO core.reply_inbox (id, address, saved_at) VALUES (?, ?, ?)")) {
      change.setObject(1, id);
      change.setString(2, address);
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  static void end(Connection connection, UUID id) throws SQLException {
    update(connection, "state = 'ENDED'", id);
  }

  static void countCode(Connection connection, UUID id) throws SQLException {
    update(connection, "codes_sent = codes_sent + 1", id);
  }

  static void confirm(Connection connection, UUID id, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.reply_inbox SET state = 'CONFIRMED', confirmed_at = ? WHERE id = ?")) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      change.executeUpdate();
    }
  }

  private static void update(Connection connection, String what, UUID id) throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE core.reply_inbox SET " + what + " WHERE id = ?")) {
      change.setObject(1, id);
      change.executeUpdate();
    }
  }

  /** An ended one stays only as long as its codes count for the limit. The History keeps more. */
  public static void deleteEnded(Connection connection) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.reply_inbox i WHERE state = 'ENDED'
              AND NOT EXISTS (SELECT FROM core.access_code c WHERE c.reply_inbox_id = i.id)\
            """)) {
      change.executeUpdate();
    }
  }
}
