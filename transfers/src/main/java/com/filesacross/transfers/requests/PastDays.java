package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.jobs.TimedWork;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Removes the days for the reminders of a Request once they are over (FR-20): a pause with its
 * reason, which nobody could see or remove any more, and a day that the Old Practice chose whose
 * reminder can't come any more. By the calendar there, within about an hour, in every status and
 * also while the practice is suspended.
 */
@ApplicationScoped
public class PastDays implements TimedWork {

  private static final Logger LOG = Logger.getLogger(PastDays.class);

  /** For the log. */
  private static final String WHAT = "A day of a Request that is over";

  private final Transactions transactions;
  private final ReminderPlans plans;
  private final ReminderDates dates;
  private final RequestLifecycle lifecycle;
  private final Gate gate;
  private final Clock clock;

  public PastDays(
      Transactions transactions,
      ReminderPlans plans,
      ReminderDates dates,
      RequestLifecycle lifecycle,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.plans = plans;
    this.dates = dates;
    this.lifecycle = lifecycle;
    this.gate = gate;
    this.clock = clock;
  }

  @Override
  public void run(PracticeScope practice, Instant end) {
    for (var request : transactions.run(practice, PastDays::withDays)) {
      if (!clock.instant().isBefore(end)) {
        return;
      }
      try {
        // Most of them still lie ahead, and then nobody waits for this.
        if (LimitedTime.run(
            transactions, practice, WHAT, connection -> isAnyOver(connection, request))) {
          LimitedTime.run(
              transactions,
              practice,
              WHAT,
              connection -> {
                act(connection, request);
                return null;
              });
        }
      } catch (RuntimeException e) {
        // The others don't wait for it, and it is due again in the next run.
        LOG.errorf(
            "The past days of Request %s couldn't be removed: %s", request, ErrorSummary.of(e));
      }
    }
  }

  private static List<UUID> withDays(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT r.id FROM transfers.request r
                WHERE r.paused_until IS NOT NULL OR (%s) IS NOT NULL
                ORDER BY least(r.paused_until, r.remind_on), r.id\
                """
                    .formatted(ReminderRows.STILL_ASKED_ON));
        var answer = question.executeQuery()) {
      var found = new ArrayList<UUID>();
      while (answer.next()) {
        found.add(answer.getObject(1, UUID.class));
      }
      return found;
    }
  }

  private boolean isAnyOver(Connection connection, UUID request) throws SQLException {
    return isPauseOver(connection, request)
        || plans.of(connection, request).filter(plan -> plan.missedOn() != null).isPresent();
  }

  private boolean isPauseOver(Connection connection, UUID request) throws SQLException {
    return RequestRows.pauseOf(connection, request, clock.instant())
        .filter(pause -> !pause.isAhead())
        .isPresent();
  }

  /** Everything is asked again, once it is held. */
  private void act(Connection connection, UUID request) throws SQLException {
    PracticeLock.hold(connection);
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.CLEAR_PAST_DAYS) != Decision.ALLOWED
        || !dates.holdRest(connection, request)) {
      return;
    }
    if (isPauseOver(connection, request)) {
      lifecycle.forgetPause(connection, request);
    }
    var plan = plans.of(connection, request);
    if (plan.isPresent() && plan.get().missedOn() != null) {
      lifecycle.dropChosen(connection, request, plan.get());
    }
  }
}
