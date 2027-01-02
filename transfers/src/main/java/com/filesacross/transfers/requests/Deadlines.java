package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.jobs.TimedWork;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Closes the Requests that nobody signed or sent in time, and tells the practice before the second
 * (AD-10). Each one has a transaction of its own, which holds the same as whoever signs or sends,
 * and looks again. So a signature at the same moment comes either before or not at all. The job
 * runs about once an hour, and a form can be signed until it has: up to about an hour after the 14
 * days.
 *
 * <p>While a practice is suspended, nothing here happens. What was over meanwhile is closed
 * afterwards, but the time to sign is longer by then: {@code core.end_with_stops} adds the time
 * that the practice was suspended. The time to send isn't.
 */
@ApplicationScoped
public class Deadlines implements TimedWork {

  private static final Logger LOG = Logger.getLogger(Deadlines.class);

  /** Between two emails about the same Request, when the first one never went out. */
  private static final Duration NEXT_WARNING = Duration.ofDays(1);

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final Outbox outbox;
  private final Gate gate;
  private final Clock clock;

  public Deadlines(
      Transactions transactions,
      RequestLifecycle lifecycle,
      Outbox outbox,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.outbox = outbox;
    this.gate = gate;
    this.clock = clock;
  }

  @Override
  public void run(PracticeScope practice, Instant end) {
    for (var request : transactions.run(practice, this::due)) {
      if (!clock.instant().isBefore(end)) {
        return;
      }
      try {
        LimitedTime.run(
            transactions,
            practice,
            "The time of a Request",
            connection -> {
              act(connection, request);
              return null;
            });
      } catch (RuntimeException e) {
        // The others don't wait for it, and it is due again in the next run.
        LOG.errorf("The time of Request %s couldn't be ended: %s", request, ErrorSummary.of(e));
      }
    }
  }

  private boolean isAllowed(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    return gate.decide(worker, Action.END_OVERDUE_REQUESTS) == Decision.ALLOWED;
  }

  /** The oldest first. Nobody is held yet. */
  private List<UUID> due(Connection connection) throws SQLException {
    if (!isAllowed(connection)) {
      return List.of();
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, status = 'READY_TO_SEND' AND send_by > ? AND warned_at IS NOT NULL
            FROM transfers.request
            WHERE status = 'WAITING_FOR_SIGNATURE' AND sign_by <= ?
                AND core.end_with_stops(status_since, sign_by, ?) <= ?
              OR status = 'READY_TO_SEND' AND (send_by <= ?
                OR send_by <= ? AND (warned_at IS NULL OR warned_at <= ?) AND ?)
            ORDER BY coalesce(sign_by, send_by), id\
            """)) {
      var now = clock.instant().atOffset(ZoneOffset.UTC);
      question.setObject(1, now);
      question.setObject(2, now);
      question.setObject(3, now);
      question.setObject(4, now);
      question.setObject(5, now);
      question.setObject(6, warnedUntil(connection).atOffset(ZoneOffset.UTC));
      question.setObject(7, now.minus(NEXT_WARNING));
      // Without one there is nobody to tell, and the time goes on all the same.
      question.setBoolean(8, Identities.inboxForNotices(connection).isPresent());
      try (var answer = question.executeQuery()) {
        var due = new ArrayList<UUID>();
        while (answer.next()) {
          var request = answer.getObject(1, UUID.class);
          if (!answer.getBoolean(2) || hasWarningFailed(connection, request)) {
            due.add(request);
          }
        }
        return due;
      }
    }
  }

  private static boolean hasWarningFailed(Connection connection, UUID request) throws SQLException {
    return Outbox.hasFailed(connection, Outbox.Subject.endingRequest(request));
  }

  /** Not yet, or a day ago in an email that never went out. */
  private boolean needsWarning(Connection connection, UUID request, Instant warnedAt)
      throws SQLException {
    return warnedAt == null
        || !clock.instant().isBefore(warnedAt.plus(NEXT_WARNING))
            && hasWarningFailed(connection, request);
  }

  /** The practice is told of everything that ends before this moment. */
  private Instant warnedUntil(Connection connection) throws SQLException {
    return TimeZones.after(
        connection, clock.instant(), SettingValues.period(connection, Setting.REQUEST_WARNING));
  }

  /**
   * @param signBy null unless it waits for the signature
   * @param sendBy null until it was signed
   * @param warnedAt null while no email said that the one before comes soon
   */
  private record Clocks(
      Status status, Instant signBy, Instant sendBy, Instant warnedAt, String reference) {}

  private void act(Connection connection, UUID request) throws SQLException {
    PracticeLock.hold(connection);
    var found = hold(connection, request);
    if (found.isEmpty() || !isAllowed(connection)) {
      return;
    }
    var one = found.get();
    if (one.status() == Status.WAITING_FOR_SIGNATURE && isOver(one.signBy())) {
      lifecycle.change(connection, Actor.JOB, request, Status.CLOSED, ClosedReason.NOT_SIGNED);
    } else if (one.status() == Status.READY_TO_SEND && isOver(one.sendBy())) {
      lifecycle.change(
          connection, Actor.JOB, request, Status.CLOSED, ClosedReason.NOT_SENT_IN_TIME);
    } else if (one.status() == Status.READY_TO_SEND
        && one.sendBy() != null
        && !one.sendBy().isAfter(warnedUntil(connection))
        && Identities.inboxForNotices(connection).isPresent()
        && needsWarning(connection, request, one.warnedAt())) {
      warn(connection, request, one);
    }
  }

  private boolean isOver(Instant end) {
    return end != null && !clock.instant().isBefore(end);
  }

  /**
   * Once, unless the email never went out. It goes when the Request goes on or ends before it was
   * sent.
   */
  private void warn(Connection connection, UUID request, Clocks one) throws SQLException {
    var day = LocalDate.ofInstant(one.sendBy(), TimeZones.zone(connection));
    var subject = Outbox.Subject.endingRequest(request);
    lifecycle.noteWarned(connection, request);
    Outbox.remove(connection, subject);
    outbox.addWithoutAddress(
        connection,
        subject,
        Wordings.letter(
            connection,
            Template.REQUEST_ENDS_SOON,
            Map.of(Field.REFERENCE, one.reference(), Field.DATE, Letter.date(day))),
        one.sendBy());
  }

  private Optional<Clocks> hold(Connection connection, UUID request) throws SQLException {
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return Optional.empty();
    }
    PackRows.hold(connection, pack.get());
    try (var question =
        connection.prepareStatement(
            """
            SELECT status, core.end_with_stops(status_since, sign_by, ?), send_by, warned_at, reference
            FROM transfers.request WHERE id = ? FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      question.setObject(2, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Clocks(
                    Known.of(Status.class, answer.getString(1)),
                    moment(answer.getObject(2, OffsetDateTime.class)),
                    moment(answer.getObject(3, OffsetDateTime.class)),
                    moment(answer.getObject(4, OffsetDateTime.class)),
                    answer.getString(5)))
            : Optional.empty();
      }
    }
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }
}
