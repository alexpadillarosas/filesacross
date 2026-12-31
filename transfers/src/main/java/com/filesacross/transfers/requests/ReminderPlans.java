package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * The one answer to when the next reminder of a Request is due, or why none comes, for the job and
 * for the page. It is worked out each time from what is stored and from the settings of now, so a
 * new value of a setting counts at once. It writes nothing.
 */
@ApplicationScoped
public class ReminderPlans {

  private final UploadLinks links;
  private final Gate gate;
  private final Clock clock;

  public ReminderPlans(UploadLinks links, Gate gate, Clock clock) {
    this.links = links;
    this.gate = gate;
    this.clock = clock;
  }

  /** What stands in the Request and in its entry of the Directory. */
  private record Asked(
      Status status,
      Instant from,
      boolean hasRunOut,
      boolean isAboutToLeave,
      AustralianState state,
      UUID mark,
      String address,
      boolean isUrgent,
      String reference) {}

  /**
   * The reminders with one link.
   *
   * @param made without those that never left
   * @param sent of these, without one that still waits
   * @param lastDay also of one that never left
   * @param isFirstWaiting whether the email that brings the Request hasn't left yet
   */
  private record Made(
      int made,
      Instant lastMade,
      int sent,
      Instant lastSent,
      LocalDate lastDay,
      boolean isFirstWaiting) {}

  /**
   * Nothing when the Old Practice can't be reminded in this status, or there is no such Request.
   */
  Optional<ReminderPlan> of(Connection connection, UUID request) throws SQLException {
    var found = asked(connection, request);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    var asked = found.get();
    var now = clock.instant();
    var times =
        ReminderTimes.in(asked.state(), SettingValues.count(connection, Setting.REMINDER_HOUR));
    var most = SettingValues.count(connection, Setting.REMINDERS);
    var link = links.current(connection, request).orElse(null);
    var made = made(connection, request, link == null ? null : link.id());
    var from =
        made.lastMade() != null && made.lastMade().isAfter(asked.from())
            ? made.lastMade()
            : asked.from();
    var days = SettingValues.period(connection, Setting.REMINDER_INTERVAL).getDays();
    var end = withStops(connection, from, times.end(from, days), now, asked.mark());
    var next = times.next(end, now, made.lastDay());
    var isKeyMissing = false;
    NoReminder why;
    if (asked.hasRunOut()) {
      why = most == 0 ? NoReminder.TIME_OVER : NoReminder.RAN_OUT;
    } else {
      why = stateOf(connection, link, now);
    }
    if (why == null) {
      if (made.made() > made.sent()) {
        why = NoReminder.LEAVING;
      } else if (most == 0) {
        why = NoReminder.NONE_WANTED;
      } else if (made.made() >= most || !times.fits(link.until(), next)) {
        why = NoReminder.LAST_SENT;
      } else if (!links.canMake(connection, link.id())) {
        isKeyMissing = true;
        why = NoReminder.NOT_POSSIBLE;
      }
    }
    return Optional.of(
        new ReminderPlan(
            made.made(),
            new OpenedRequest.Reminders(
                made.sent(),
                most,
                made.lastSent(),
                why == null || why == NoReminder.LAST_SENT ? next : null,
                why),
            end,
            days,
            !made.isFirstWaiting()
                && !asked.isAboutToLeave()
                && times.isNow(end, now, made.lastDay()),
            link == null ? null : link.id(),
            isKeyMissing,
            asked.address(),
            asked.isUrgent(),
            asked.status() == Status.OPENED,
            asked.reference(),
            times,
            now));
  }

  /** Null while the link works. */
  private NoReminder stateOf(Connection connection, Link link, Instant now) throws SQLException {
    if (link == null) {
      // In these statuses, only an address that was replaced ends it.
      return NoReminder.ADDRESS;
    }
    var conditions = LinkConditions.of(connection, gate, link, now);
    return switch (conditions.state()) {
      case WORKS -> null;
      case LOCKED -> NoReminder.LOCKED;
      // Only then it names nobody.
      case ON_HOLD -> conditions.practice() == null ? NoReminder.SUSPENDED : NoReminder.ON_HOLD;
      case ENDED, STOPPED -> link.isOver() ? NoReminder.NOT_POSSIBLE : NoReminder.ADDRESS;
    };
  }

  private static Optional<Asked> asked(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            // The release before wrote neither moment, and left old ones there when it sent it
            // again.
            """
            SELECT r.status, coalesce(greatest(r.remind_from, last.sent_at), r.status_since),
              r.reminders_ran_out_at IS NOT NULL
                AND r.reminders_ran_out_at >= coalesce(last.sent_at, r.reminders_ran_out_at),
              r.sending_at IS NOT NULL, e.state, r.sent_mark, r.sent_to,
              coalesce(r.sent_urgent, r.is_urgent), r.reference
            FROM transfers.request r JOIN transfers.directory_entry e ON e.id = r.entry_id
              CROSS JOIN LATERAL (SELECT max(s.sent_at) AS sent_at FROM transfers.request_sending s
                WHERE s.request_id = r.id) last
            WHERE r.id = ? AND r.status IN ('SENT', 'OPENED')\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Asked(
                    Status.valueOf(answer.getString(1)),
                    answer.getObject(2, OffsetDateTime.class).toInstant(),
                    answer.getBoolean(3),
                    answer.getBoolean(4),
                    AustralianState.valueOf(answer.getString(5)),
                    answer.getObject(6, UUID.class),
                    answer.getString(7),
                    answer.getBoolean(8),
                    answer.getString(9)))
            : Optional.empty();
      }
    }
  }

  private static Made made(Connection connection, UUID request, UUID grant) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) FILTER (WHERE counts), max(made_at) FILTER (WHERE counts),
              count(*) FILTER (WHERE counts AND NOT waits),
              max(made_at) FILTER (WHERE counts AND NOT waits),
              (SELECT max(d.made_on) FROM transfers.request_reminder d WHERE d.request_id = ?),
              EXISTS (SELECT FROM core.email f
                WHERE f.grant_id = ? AND f.template = 'REQUEST' AND f.state = 'WAITING')
            FROM (SELECT m.made_at, m.never_left_at IS NULL AS counts, EXISTS (SELECT FROM core.email e
                WHERE e.about_id = m.id AND e.template = 'REQUEST_REMINDER' AND e.state = 'WAITING')
                AS waits
              FROM transfers.request_reminder m WHERE m.grant_id = ?) each_one\
            """)) {
      question.setObject(1, request);
      question.setObject(2, grant, java.sql.Types.OTHER);
      question.setObject(3, grant, java.sql.Types.OTHER);
      try (var answer = question.executeQuery()) {
        answer.next();
        return new Made(
            answer.getInt(1),
            momentOf(answer.getObject(2, OffsetDateTime.class)),
            answer.getInt(3),
            momentOf(answer.getObject(4, OffsetDateTime.class)),
            answer.getObject(5, LocalDate.class),
            answer.getBoolean(6));
      }
    }
  }

  private static Instant momentOf(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  /** Later by the time that the practice was suspended or the address held up meanwhile. */
  private static Instant withStops(
      Connection connection, Instant from, Instant end, Instant now, UUID mark)
      throws SQLException {
    try (var question = connection.prepareStatement("SELECT core.end_with_stops(?, ?, ?, ?)")) {
      question.setObject(1, from.atOffset(ZoneOffset.UTC));
      question.setObject(2, end.atOffset(ZoneOffset.UTC));
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      question.setObject(4, mark, java.sql.Types.OTHER);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getObject(1, OffsetDateTime.class).toInstant();
      }
    }
  }
}
