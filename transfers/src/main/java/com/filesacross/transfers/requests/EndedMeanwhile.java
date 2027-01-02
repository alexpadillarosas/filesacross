package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Requests whose time to be sent ran out while the practice was suspended. That time isn't made
 * longer, because the signature gets old all the same (G-27), and nobody could send them (D-64).
 *
 * @param from when the suspension began
 * @param to when it ended
 * @param count how many there are. The job may not have closed them yet
 * @param lastSignedAt when the last one of them was signed, on a screen or on paper
 */
public record EndedMeanwhile(Instant from, Instant to, int count, Instant lastSignedAt) {

  /** After the end of the suspension, that the practice sees it. */
  private static final Duration SHOWN = Duration.ofDays(30);

  /** One for each suspension that this happened in, the newest first. */
  static List<EndedMeanwhile> find(Connection connection, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT s.started_at, s.ended_at, count(*), max(coalesce(%s, p.signed_at))
            FROM core.practice_stop s
              JOIN transfers.request r ON r.send_by >= s.started_at AND r.send_by < s.ended_at
              JOIN transfers.signing_pack p ON p.id = r.pack_id
            WHERE s.kind = 'SUSPENDED' AND s.ended_at > ? AND (r.status = 'READY_TO_SEND'
              OR r.status = 'CLOSED' AND r.closed_reason = 'NOT_SENT_IN_TIME')
            GROUP BY s.id ORDER BY s.ended_at DESC\
            """
                .formatted(PaperFormRows.SIGNED_AT))) {
      question.setObject(1, now.minus(SHOWN).atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var all = new ArrayList<EndedMeanwhile>();
        while (answer.next()) {
          all.add(
              new EndedMeanwhile(
                  answer.getObject(1, OffsetDateTime.class).toInstant(),
                  answer.getObject(2, OffsetDateTime.class).toInstant(),
                  answer.getInt(3),
                  answer.getObject(4, OffsetDateTime.class).toInstant()));
        }
        return List.copyOf(all);
      }
    }
  }
}
