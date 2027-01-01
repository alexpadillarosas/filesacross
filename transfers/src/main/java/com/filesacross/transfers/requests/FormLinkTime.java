package com.filesacross.transfers.requests;

import com.filesacross.core.details.TimeZones;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * How long an emailed link to a form works. This is the one place that says it, for the email, the
 * pages and the link itself. The form can be signed until the link is over, or until nothing waits
 * for the signature any more, whichever comes first. The time that the practice was suspended is
 * added to both.
 *
 * @param end the first moment at which it doesn't work
 * @param zone of the practice
 */
record FormLinkTime(Instant end, ZoneId zone) {

  /** From then on, Staff see that it isn't signed yet. */
  static final Duration SOON = Duration.ofDays(3);

  /** The link exists, and belongs to the practice of the transaction. */
  static FormLinkTime of(Connection connection, UUID grant, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT core.end_with_stops(g.made_at, g.expires_at, moment),
              (SELECT max(core.end_with_stops(r.status_since, r.sign_by, moment))
                FROM transfers.request r
                WHERE r.pack_id = g.subject_id AND r.status = 'WAITING_FOR_SIGNATURE')
            FROM core.access_grant g, (SELECT ?::timestamptz AS moment) now
            WHERE g.id = ?\
            """)) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, grant);
      try (var answer = question.executeQuery()) {
        answer.next();
        var signBy = answer.getObject(2, OffsetDateTime.class);
        return of(
            answer.getObject(1, OffsetDateTime.class).toInstant(),
            signBy == null ? null : signBy.toInstant(),
            TimeZones.zone(connection));
      }
    }
  }

  /**
   * @param link its own end
   * @param signBy when the last Request that waits closes, or null when none does
   */
  static FormLinkTime of(Instant link, Instant signBy, ZoneId zone) {
    return new FormLinkTime(signBy != null && signBy.isBefore(link) ? signBy : link, zone);
  }

  boolean isOver(Instant now) {
    return !now.isBefore(end);
  }

  /**
   * The last whole day on which it works, so that nobody who comes in the evening is too late. It
   * is the one before the end, also when that is at midnight. When no whole day is left, it is
   * today.
   */
  LocalDate lastDay(Instant now) {
    var whole = LocalDate.ofInstant(end, zone).minusDays(1);
    var today = today(now);
    return whole.isBefore(today) ? today : whole;
  }

  LocalDate today(Instant now) {
    return LocalDate.ofInstant(now, zone);
  }

  boolean endsSoon(Instant now) {
    return !isOver(now) && Duration.between(now, end).compareTo(SOON) < 0;
  }
}
