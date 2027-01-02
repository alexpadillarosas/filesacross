package com.filesacross.transfers.requests;

import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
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
 * it, and the page and the emails name the day. All of them ask here. Only a last warning that is
 * written late moves the day afterwards, and then that warning names the new one.
 *
 * @param now the moment for which all of this is so
 * @param round which sending it was
 * @param end when they have been there for long enough, later by every suspension since then. It is
 *     never stored, so none is forgotten, and while one lasts, it still moves
 * @param firstWarnedFor the end that the first warning was about, or null
 * @param lastWarnedFor the same of the last one, or null
 * @param lastWarnedAt when that was written, or null
 * @param isStoppedSince whether the practice was suspended since then. Nobody could act on that
 *     warning meanwhile, so it doesn't count any more
 * @param isWarnedInTime whether that warning came within the time that the setting says now. When
 *     it was made shorter since then, another one comes on the new day
 * @param lastEmail what became of that warning. When there is none, {@link LastEmail#LOST}
 * @param hasReader whether a warning helps anybody: there is a Reply Inbox that it can go to, and a
 *     file that can be downloaded. Nobody can do anything about blocked ones
 */
record RecordEnd(
    Instant now,
    UUID delivery,
    UUID request,
    int round,
    Instant releasedAt,
    Instant end,
    Instant firstWarnedFor,
    Instant lastWarnedFor,
    Instant lastWarnedAt,
    boolean isStoppedSince,
    boolean isWarnedInTime,
    LastEmail lastEmail,
    boolean hasReader) {

  enum LastEmail {
    /** It hasn't left, and it is still tried. */
    WAITS,
    LEFT,
    /** It was given up, so it counts as if it had never been written. */
    LOST
  }

  /**
   * However late the last warning was written, because we stood still: nobody loses files less than
   * this after it.
   */
  static final Duration AFTER_LAST_WARNING = Duration.ofDays(1);

  /**
   * So much earlier it is written. Whoever writes it looks only about once an hour, and a day can
   * have 23 hours. Without this, the day that was named before would move.
   */
  private static final Duration EARLIER = Duration.ofHours(2);

  /**
   * So long after their end, files wait for a last warning that can't leave. Otherwise emails that
   * never work would keep them for ever.
   */
  static final Duration LONGEST_WITHOUT_EMAIL = Duration.ofDays(7);

  /** Nothing when the practice has no file of this Delivery, never had or not any more. */
  static Optional<RecordEnd> of(Connection connection, UUID delivery, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT d.request_id, d.round, d.released_at,
              core.end_with_stops(d.released_at, f.stored, moment),
              d.first_warned_for, d.last_warned_for, d.last_warned_at,
              coalesce(core.end_with_stops(d.last_warned_at, moment, moment) > moment, false),
              f.can_be_read
            FROM (SELECT ?::timestamptz AS moment) n, transfers.delivery d
              CROSS JOIN LATERAL (SELECT max(delete_at) AS stored,
                  bool_or(virus_found_at IS NULL) AS can_be_read
                FROM core.incoming_file WHERE subject_id = d.id AND state = 'PASSED') f
            WHERE d.id = ? AND d.released_at IS NOT NULL AND f.stored IS NOT NULL\
            """)) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, delivery);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var end = moment(answer.getObject(4, OffsetDateTime.class));
        var lastWarnedAt = moment(answer.getObject(7, OffsetDateTime.class));
        return Optional.of(
            new RecordEnd(
                now,
                delivery,
                answer.getObject(1, UUID.class),
                answer.getInt(2),
                moment(answer.getObject(3, OffsetDateTime.class)),
                end,
                moment(answer.getObject(5, OffsetDateTime.class)),
                moment(answer.getObject(6, OffsetDateTime.class)),
                lastWarnedAt,
                answer.getBoolean(8),
                lastWarnedAt != null
                    // It was stored a little less exactly than it was.
                    && !end.isAfter(lastWarnedUntil(connection, lastWarnedAt.plusSeconds(1))),
                lastWarnedAt == null
                    ? LastEmail.LOST
                    : lastEmail(connection, delivery, lastWarnedAt),
                answer.getBoolean(9) && Identities.inboxForNotices(connection).isPresent()));
      }
    }
  }

  /** At this moment, the last warning is due for everything that ends until then. */
  static Instant lastWarnedUntil(Connection connection, Instant at) throws SQLException {
    return TimeZones.after(
        connection,
        at.plus(EARLIER),
        SettingValues.period(connection, Setting.UNCONFIRMED_LAST_WARNING));
  }

  /**
   * As the outbox says it. Nothing of this is stored here, so this is right whatever the worker
   * that sends emails does at this moment: one under way still waits.
   */
  private static LastEmail lastEmail(Connection connection, UUID delivery, Instant since)
      throws SQLException {
    return Outbox.stateOf(connection, Subject.endingFiles(delivery), since)
        .map(state ->
            switch (state) {
              case NOT_SENT, TRYING_AGAIN -> LastEmail.WAITS;
              case FAILED -> LastEmail.LOST;
              case SENT, DELIVERED, DELAYED, NOT_TRIED, RETURNED, NO_MAILBOX, COMPLAINT ->
                  LastEmail.LEFT;
            })
        .orElse(LastEmail.LOST);
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  /** Whether the last warning was written for this end, and still counts. */
  boolean isLastWarned() {
    return end.equals(lastWarnedFor)
        && !isStoppedSince
        && isWarnedInTime
        && (!hasReader || lastEmail != LastEmail.LOST || isTooLateForAnother());
  }

  /** The next one would have to keep them for longer than {@link #LONGEST_WITHOUT_EMAIL}. */
  private boolean isTooLateForAnother() {
    return !now.isBefore(end.plus(LONGEST_WITHOUT_EMAIL).minus(AFTER_LAST_WARNING));
  }

  /** Whether somebody who can read it has the last warning, or had it once. */
  boolean isWarned() {
    return isLastWarned() && lastEmail == LastEmail.LEFT;
  }

  /** Whether everything is over. */
  boolean isOver() {
    return !now.isBefore(deletion())
        && (!hasReader || isWarned() || !now.isBefore(end.plus(LONGEST_WITHOUT_EMAIL)));
  }

  /** Before this moment nothing is deleted, whatever happens from now on. */
  Instant deletion() {
    if (isLastWarned()) {
      // Also when nobody can read one any more: that day was named.
      return later(end, lastWarnedAt.plus(AFTER_LAST_WARNING));
    }
    return hasReader ? later(end, now.plus(AFTER_LAST_WARNING)) : end;
  }

  /** The day of that by the calendar of the practice, as the page and the emails name it. */
  LocalDate day(Connection connection) throws SQLException {
    return LocalDate.ofInstant(later(deletion(), now), TimeZones.zone(connection));
  }

  private static Instant later(Instant one, Instant other) {
    return one.isAfter(other) ? one : other;
  }
}
