package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

/**
 * The reminders that were made. A row stays as it is, and can only say later that it never left.
 */
final class ReminderRows {

  /**
   * @param grant of the link in it
   * @param number which one it is with that link, of those that the practice wants. Null for one
   *     that the Old Practice asked for, which isn't one of them
   * @param wasOpened whether that link had been opened, which its words say
   * @param madeOn the day at the Old Practice
   * @param askedOn the day that the Old Practice chose, when it is for that, or null
   */
  record Reminder(
      UUID id,
      UUID request,
      UUID grant,
      Integer number,
      boolean wasOpened,
      Instant madeAt,
      LocalDate madeOn,
      LocalDate askedOn) {

    /** For the History. */
    Detail which() {
      return ReminderRows.which(number, askedOn);
    }
  }

  private static Detail which(Integer number, LocalDate askedOn) {
    return number == null
        ? Detail.changed(Detail.Name.DEADLINE, null, askedOn)
        : Detail.of(Detail.Name.NUMBER, number);
  }

  /**
   * SQL: the day that the Old Practice chose for the Request "r", while no reminder that was made
   * for it counts. So one that never left is due again. A chosen day lies ahead, so none was made
   * for the same day before.
   */
  static final String STILL_ASKED_ON =
      """
      CASE WHEN r.status = 'OPENED' AND r.remind_on IS NOT NULL AND NOT EXISTS (
        SELECT FROM transfers.request_reminder m WHERE m.request_id = r.id
          AND m.asked_on = r.remind_on AND m.never_left_at IS NULL) THEN r.remind_on END\
      """;

  private ReminderRows() {}

  /**
   * Whether the Old Practice chose a day, or the usual reminders have run out. Without one of them,
   * a longer link changes nothing for its reminders. The Request is held.
   */
  static boolean hasChosenOrRunOut(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM transfers.request
            WHERE id = ? AND (remind_on IS NOT NULL OR reminders_ran_out_at IS NOT NULL)\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  static void add(Connection connection, Reminder one) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.request_reminder (id, request_id, grant_id, number, was_opened, made_at,
              made_on, asked_on)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, one.id());
      change.setObject(2, one.request());
      change.setObject(3, one.grant());
      change.setObject(4, one.number(), Types.INTEGER);
      change.setBoolean(5, one.wasOpened());
      change.setObject(6, one.madeAt().atOffset(ZoneOffset.UTC));
      change.setObject(7, one.madeOn());
      change.setObject(8, one.askedOn(), Types.DATE);
      change.executeUpdate();
    }
  }

  /** Whether one was made for this day that the Old Practice chose, also one that never left. */
  static boolean wasMadeFor(Connection connection, UUID request, LocalDate askedOn)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.request_reminder WHERE request_id = ? AND asked_on = ?")) {
      question.setObject(1, request);
      question.setObject(2, askedOn);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  static Optional<Reminder> find(Connection connection, UUID id) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT request_id, grant_id, number, was_opened, made_at, made_on, asked_on
            FROM transfers.request_reminder WHERE id = ?\
            """)) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Reminder(
                    id,
                    answer.getObject(1, UUID.class),
                    answer.getObject(2, UUID.class),
                    answer.getObject(3, Integer.class),
                    answer.getBoolean(4),
                    answer.getObject(5, OffsetDateTime.class).toInstant(),
                    answer.getObject(6, LocalDate.class),
                    answer.getObject(7, LocalDate.class)))
            : Optional.empty();
      }
    }
  }

  /**
   * Nothing sends it any more. When it can have arrived it still counts, for the Old Practice and
   * for its mailbox, and only the History says that nobody knows.
   */
  static void ended(Connection connection, Outbox outbox, History history, Instant now, UUID id)
      throws SQLException {
    if (outbox.departureOf(connection, Outbox.Subject.reminder(id)) == Outbox.Departure.NONE) {
      neverLeft(connection, history, now, id);
      return;
    }
    var one = find(connection, id);
    if (one.isPresent()) {
      history.record(
          connection,
          HistoryEvent.REMINDER_UNCLEAR,
          Actor.JOB,
          one.get().request(),
          one.get().which());
    }
  }

  /** It doesn't count any more. Said twice, it is written down once. */
  static void neverLeft(Connection connection, History history, Instant now, UUID id)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request_reminder SET never_left_at = ?
            WHERE id = ? AND never_left_at IS NULL RETURNING request_id, number, asked_on\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      try (var answer = change.executeQuery()) {
        if (answer.next()) {
          history.record(
              connection,
              HistoryEvent.REMINDER_NEVER_LEFT,
              Actor.JOB,
              answer.getObject(1, UUID.class),
              which(answer.getObject(2, Integer.class), answer.getObject(3, LocalDate.class)));
        }
      }
    }
  }

  /**
   * One of a Request that hasn't left says something wrong now. One that a worker is sending at
   * this moment stays and counts, unless the worker finds out that it didn't leave.
   */
  static void removeWaiting(
      Connection connection, Outbox outbox, History history, Instant now, UUID request)
      throws SQLException {
    removeWaiting(connection, outbox, history, now, request, true);
  }

  /** As above, but one that the Old Practice asked for still leaves. */
  static void removeUsualWaiting(
      Connection connection, Outbox outbox, History history, Instant now, UUID request)
      throws SQLException {
    removeWaiting(connection, outbox, history, now, request, false);
  }

  private static void removeWaiting(
      Connection connection,
      Outbox outbox,
      History history,
      Instant now,
      UUID request,
      boolean isAskedToo)
      throws SQLException {
    var waiting = new ArrayList<UUID>();
    try (var question =
        connection.prepareStatement(
            """
            SELECT m.id FROM transfers.request_reminder m
              JOIN core.email e ON e.about_id = m.id AND e.template = 'REQUEST_REMINDER'
            WHERE m.request_id = ? AND e.state = 'WAITING' AND (? OR m.asked_on IS NULL)\
            """)) {
      question.setObject(1, request);
      question.setBoolean(2, isAskedToo);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          waiting.add(answer.getObject(1, UUID.class));
        }
      }
    }
    for (var id : waiting) {
      var subject = Outbox.Subject.reminder(id);
      outbox.removeWaiting(connection, subject);
      var state = Outbox.stateOf(connection, subject);
      if (state.isEmpty() || state.get() == EmailState.FAILED) {
        ended(connection, outbox, history, now, id);
      }
    }
  }
}
