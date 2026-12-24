package com.filesacross.core.history;

import com.filesacross.core.ids.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * The only writer of the History (AD-6). It writes in the transaction of what it records, so an
 * entry belongs to the practice of that transaction.
 */
@ApplicationScoped
public class History {

  private final Clock clock;

  public History(Clock clock) {
    this.clock = clock;
  }

  /**
   * @param subjectId what it is about, or null when that is unknown
   */
  public void record(
      Connection connection, HistoryEvent event, Actor actor, UUID subjectId, Detail... details)
      throws SQLException {
    var now = clock.instant();
    try (var statement =
        connection.prepareStatement(
            """
            INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details)
            VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)\
            """)) {
      statement.setObject(1, Ids.next(now));
      statement.setString(2, event.name());
      statement.setObject(3, now.atOffset(ZoneOffset.UTC));
      statement.setString(4, actor.kind().name());
      statement.setObject(5, actor.personId());
      statement.setObject(6, subjectId);
      statement.setString(7, Detail.asJson(List.of(details)));
      statement.executeUpdate();
    }
  }

  /** Whether there is an entry already, so that repeating something useless doesn't fill it. */
  public static boolean has(
      Connection connection, HistoryEvent event, UUID subjectId, Enum<?> reason)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.history
            WHERE subject_id = ? AND type = ? AND details ->> 'REASON' = ? LIMIT 1\
            """)) {
      question.setObject(1, subjectId);
      question.setString(2, event.name());
      question.setString(3, reason.name());
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }
}
