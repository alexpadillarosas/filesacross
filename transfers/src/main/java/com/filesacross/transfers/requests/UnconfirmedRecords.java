package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.jobs.TimedWork;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideLog;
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
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Warns a practice twice about received files that nobody confirmed, and then deletes them (FR-26,
 * AD-4). As {@link LinkDeadlines}: about once an hour, each Delivery in a transaction of its own,
 * which asks everything again under the locks.
 *
 * <p>Each Delivery has its own time. However late this job is, nothing is deleted less than a day
 * after the last warning was written, and not before it has left. For one that can't leave, they
 * wait for 7 days at most, and then the log says that they went without it. While a practice is
 * suspended, nothing happens here, and afterwards the end is later by that time and a new warning
 * comes first: see {@link RecordEnd}.
 *
 * <p>It only gives the files up. {@link com.filesacross.core.files.RemovalWork} deletes them.
 */
@ApplicationScoped
public class UnconfirmedRecords implements TimedWork {

  private static final Logger LOG = Logger.getLogger(UnconfirmedRecords.class);

  private static final String WHAT = "The time of received files";

  /** The email that they arrived names the day, so a warning would only repeat it. */
  static final Duration NOT_WARNED = Duration.ofDays(1);

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final DeletionWarnings warnings;
  private final History history;
  private final OutsideLog log;
  private final Gate gate;
  private final Clock clock;

  public UnconfirmedRecords(
      Transactions transactions,
      RequestLifecycle lifecycle,
      DeletionWarnings warnings,
      History history,
      OutsideLog log,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.warnings = warnings;
    this.history = history;
    this.log = log;
    this.gate = gate;
    this.clock = clock;
  }

  @Override
  public void run(PracticeScope practice, Instant end) {
    for (var delivery : transactions.run(practice, this::candidates)) {
      if (!clock.instant().isBefore(end)) {
        return;
      }
      try {
        // Most of them only wait for their last days, and then nobody waits for this.
        if (LimitedTime.run(
            transactions, practice, WHAT, connection -> isAnythingDue(connection, delivery))) {
          LimitedTime.run(
              transactions,
              practice,
              WHAT,
              connection -> {
                act(connection, delivery);
                return null;
              });
        }
      } catch (RuntimeException e) {
        // The others don't wait for it, and it is due again in the next run.
        LOG.errorf(
            "The warning about the files of the delivery %s, or their end, failed: %s",
            delivery, ErrorSummary.of(e));
      }
    }
  }

  private boolean isAllowed(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    return gate.decide(worker, Action.END_UNCONFIRMED_RECORDS) == Decision.ALLOWED;
  }

  /**
   * The soonest first. A suspension only makes an end later, so each one that matters has a stored
   * end before this moment.
   */
  private List<UUID> candidates(Connection connection) throws SQLException {
    if (!isAllowed(connection)) {
      return List.of();
    }
    var now = clock.instant();
    var first = firstWarnedUntil(connection, now);
    var last = RecordEnd.lastWarnedUntil(connection, now);
    try (var question =
        connection.prepareStatement(
            """
            SELECT d.id FROM transfers.delivery d JOIN core.incoming_file f ON f.subject_id = d.id
            WHERE f.state = 'PASSED' AND f.delete_at <= ? AND d.released_at IS NOT NULL
            GROUP BY d.id ORDER BY max(f.delete_at), d.id\
            """)) {
      question.setObject(1, (first.isAfter(last) ? first : last).atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<UUID>();
        while (answer.next()) {
          found.add(answer.getObject(1, UUID.class));
        }
        return found;
      }
    }
  }

  /** As {@link RecordEnd#lastWarnedUntil}, for the first one. */
  private static Instant firstWarnedUntil(Connection connection, Instant at) throws SQLException {
    return TimeZones.after(
        connection, at, SettingValues.period(connection, Setting.UNCONFIRMED_WARNING));
  }

  private enum Due {
    NOTHING,
    FIRST_WARNING,
    LAST_WARNING,
    END
  }

  private boolean isAnythingDue(Connection connection, UUID delivery) throws SQLException {
    var found = RecordEnd.of(connection, delivery, clock.instant());
    return found.isPresent() && dueOf(connection, found.get()) != Due.NOTHING;
  }

  private static Due dueOf(Connection connection, RecordEnd one) throws SQLException {
    if (one.isOver()) {
      return Due.END;
    }
    if (!one.hasReader()
        || one.isLastWarned()
        || one.now().isBefore(one.releasedAt().plus(NOT_WARNED))) {
      return Due.NOTHING;
    }
    if (!one.end().isAfter(RecordEnd.lastWarnedUntil(connection, one.now()))) {
      return Due.LAST_WARNING;
    }
    return !one.end().equals(one.firstWarnedFor())
            && !one.end().isAfter(firstWarnedUntil(connection, one.now()))
        ? Due.FIRST_WARNING
        : Due.NOTHING;
  }

  /** In the order of every other change: the practice, the pack, the Request, its Deliveries. */
  private void act(Connection connection, UUID delivery) throws SQLException {
    PracticeLock.hold(connection);
    var request = DeliveryRows.requestOf(connection, delivery);
    if (request.isEmpty() || !isAllowed(connection)) {
      return;
    }
    PackRows.hold(connection, RequestRows.packOf(connection, request.get()).orElseThrow());
    var status = RequestLifecycle.hold(connection, request.get()).status();
    var deliveries =
        ReleaseRows.holdRounds(connection, request.get()).stream()
            .map(ReleaseRows.Round::delivery)
            .toList();
    var held = ReleasedFiles.holdAll(connection, deliveries);
    // Somebody can have confirmed them in this moment. Then there is nothing any more.
    var found = RecordEnd.of(connection, delivery, clock.instant());
    if (found.isEmpty()) {
      return;
    }
    switch (dueOf(connection, found.get())) {
      case NOTHING -> {}
      case FIRST_WARNING -> warnings.add(connection, found.get(), false);
      case LAST_WARNING -> warnings.add(connection, found.get(), true);
      case END -> end(connection, found.get(), status, held);
    }
  }

  /**
   * Its files go, and with the last ones that the practice has, the Request has nothing any more
   * that somebody could confirm (G-20). In another status than Received it stays where it is:
   * somebody waits for something else then.
   *
   * @param held everything that the practice has for the Request
   */
  private void end(
      Connection connection, RecordEnd one, Status status, List<ReleasedFiles.Held> held)
      throws SQLException {
    var mine = held.stream().filter(file -> file.subject().equals(one.delivery())).toList();
    ReleasedFiles.remove(connection, mine, clock.instant());
    warnings.removeWaiting(connection, one.delivery());
    log.add(connection, OutsideEntry.Kind.FILES_NOT_COLLECTED, one.delivery());
    if (one.hasReader() && !one.isWarned()) {
      LOG.errorf(
          "The files of the delivery %s are deleted without a last warning having left, because no email did for too long",
          one.delivery());
      history.record(
          connection, HistoryEvent.DELETION_WARNING_NOT_DELIVERED, Actor.JOB, one.request());
    }
    history.record(
        connection,
        HistoryEvent.UNCONFIRMED_FILES_DELETED,
        Actor.JOB,
        one.request(),
        Detail.of(Detail.Name.FILES, mine.size()),
        // Those that nobody could confirm, because of a virus that was found late.
        Detail.of(Detail.Name.NUMBER, mine.stream().filter(ReleasedFiles.Held::isBlocked).count()),
        Detail.of(Detail.Name.ROUND, one.round()));
    if (status == Status.RECEIVED && mine.size() == held.size()) {
      // Its link ended with the release. With the story of the missing file (4.13) it can go on
      // then: this is where it ends, with everything that was added and isn't released.
      lifecycle.change(connection, Actor.JOB, one.request(), Status.NOT_COLLECTED, null);
    }
    LOG.infof(
        "%d files of the delivery %s were given up, because nobody confirmed them",
        mine.size(), one.delivery());
  }
}
