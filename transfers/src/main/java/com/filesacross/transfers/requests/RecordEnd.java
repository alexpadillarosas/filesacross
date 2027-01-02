package com.filesacross.transfers.requests;

import com.filesacross.core.details.TimeZones;
import com.filesacross.core.identity.Identities;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * How long the files of one Delivery stay that nobody confirms. {@link UnconfirmedRecords} acts on
 * it, and the page and the emails name the day. All of them ask here, so they say the same.
 *
 * @param round which sending it was
 * @param stored the end as it was given at the release
 * @param end the same, later by every suspension since then. It is never stored, so none is
 *     forgotten, and while one lasts, it still moves
 * @param firstWarnedFor the end that the first warning was about, or null
 * @param lastWarnedFor the same of the last one, or null
 * @param lastWarnedAt when that was written, or null
 * @param isStoppedSince whether the practice was suspended since then. Nobody could act on that
 *     warning meanwhile, so it doesn't count any more
 * @param hasReader whether there is a Reply Inbox that a warning can go to
 */
record RecordEnd(
    UUID delivery,
    UUID request,
    int round,
    Instant releasedAt,
    Instant stored,
    Instant end,
    Instant firstWarnedFor,
    Instant lastWarnedFor,
    Instant lastWarnedAt,
    boolean isStoppedSince,
    boolean hasReader) {

  /**
   * However late the last warning was written, because we stood still: nobody loses files less than
   * this after it.
   */
  static final Duration AFTER_LAST_WARNING = Duration.ofDays(1);

  /** Nothing when the practice has no file of this Delivery, never had or not any more. */
  static Optional<RecordEnd> of(Connection connection, UUID delivery, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT d.request_id, d.round, d.released_at, f.stored,
              core.end_with_stops(d.released_at, f.stored, moment),
              d.first_warned_for, d.last_warned_for, d.last_warned_at,
              coalesce(core.end_with_stops(d.last_warned_at, moment, moment) > moment, false)
            FROM (SELECT ?::timestamptz AS moment) n, transfers.delivery d
              CROSS JOIN LATERAL (SELECT max(delete_at) AS stored FROM core.incoming_file
                WHERE subject_id = d.id AND state = 'PASSED') f
            WHERE d.id = ? AND d.released_at IS NOT NULL AND f.stored IS NOT NULL\
            """)) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, delivery);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        return Optional.of(
            new RecordEnd(
                delivery,
                answer.getObject(1, UUID.class),
                answer.getInt(2),
                moment(answer.getObject(3, OffsetDateTime.class)),
                moment(answer.getObject(4, OffsetDateTime.class)),
                moment(answer.getObject(5, OffsetDateTime.class)),
                moment(answer.getObject(6, OffsetDateTime.class)),
                moment(answer.getObject(7, OffsetDateTime.class)),
                moment(answer.getObject(8, OffsetDateTime.class)),
                answer.getBoolean(9),
                Identities.inboxForNotices(connection).isPresent()));
      }
    }
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  /** Whether the last warning was written and is still right. */
  boolean isLastWarned() {
    return end.equals(lastWarnedFor) && !isStoppedSince;
  }

  /** Before this moment nothing is deleted, whatever happens from now on. */
  Instant deletion(Instant now) {
    if (!hasReader) {
      return end;
    }
    return later(end, (isLastWarned() ? lastWarnedAt : now).plus(AFTER_LAST_WARNING));
  }

  /** The day of that by the calendar of the practice, as the page and the emails name it. */
  LocalDate day(Connection connection, Instant now) throws SQLException {
    return LocalDate.ofInstant(later(deletion(now), now), TimeZones.zone(connection));
  }

  private static Instant later(Instant one, Instant other) {
    return one.isAfter(other) ? one : other;
  }
}
