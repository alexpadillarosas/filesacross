package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Reminds Old Practices of Requests that nobody has answered (FR-10). It only adds emails to the
 * outbox. What is due stands in the tables: nothing is lost when the server was off, and then one
 * reminder comes and not all that were missed. A pause and a day that the Old Practice chose are
 * weighed in {@link ReminderPlans}.
 *
 * <p>Each one is made in its own transaction, which asks everything again. Locks are taken in the
 * order practice, entry of the Directory, SigningPack, Request, link, mailbox.
 */
@ApplicationScoped
public class Reminders {

  private static final Logger LOG = Logger.getLogger(Reminders.class);

  /** For the log. */
  private static final String WHAT = "The reminder of a Request";

  /** Then it looks again what is urgent. */
  private static final Duration LONGEST_RUN = Duration.ofMinutes(5);

  /** In one part of the list. */
  static final int MOST = 200;

  private final Transactions transactions;
  private final ReminderPlans plans;
  private final ReminderEmails emails;
  private final RequestLifecycle lifecycle;
  private final UploadLinks links;
  private final Gate gate;
  private final Clock clock;
  private volatile boolean stopping;

  /**
   * Those that had their turn since the list began, so that some that fail, or wait, never keep the
   * others back. It is used by one thread only.
   */
  private final Set<UUID> seen = new HashSet<>();

  /**
   * Of a Request that can't be due on this day at its Old Practice, as long as these two settings
   * stay the same.
   */
  private record Later(PracticeScope scope, Instant until, int interval, int hour) {}

  /** So that thousands that wait aren't worked out again each minute. Used by one thread only. */
  private final Map<UUID, Later> later = new HashMap<>();

  /** Said once in the log, because it stays so until somebody brings the key back. */
  private final Set<UUID> withoutKey = new HashSet<>();

  public Reminders(
      Transactions transactions,
      ReminderPlans plans,
      ReminderEmails emails,
      RequestLifecycle lifecycle,
      UploadLinks links,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.plans = plans;
    this.emails = emails;
    this.lifecycle = lifecycle;
    this.links = links;
    this.gate = gate;
    this.clock = clock;
  }

  /** The one under way is finished, and no other one begins. */
  public void stop() {
    stopping = true;
  }

  /** What isn't done stays due. */
  public void runDue() {
    var now = clock.instant();
    var end = now.plus(LONGEST_RUN);
    leaveOutLater(now);
    for (var part = next(); !part.isEmpty(); part = next()) {
      var due = due(part, end);
      for (var one : part) {
        if (stopping || !clock.instant().isBefore(end)) {
          return;
        }
        seen.add(one.id());
        if (!due.contains(one.id())) {
          continue;
        }
        try {
          run(
              one.scope(),
              connection -> {
                act(connection, one.scope(), one.id());
                return null;
              });
        } catch (RuntimeException e) {
          // Nothing of it happened, so it is still due.
          LOG.errorf("Request %s couldn't be reminded: %s", one.id(), ErrorSummary.of(e));
        }
      }
    }
    seen.clear();
  }

  /** Asks each practice once for its settings, and forgets what was worked out with others. */
  private void leaveOutLater(Instant now) {
    later.values().removeIf(one -> !now.isBefore(one.until()));
    var scopes = new HashSet<PracticeScope>();
    later.values().forEach(one -> scopes.add(one.scope()));
    for (var scope : scopes) {
      if (stopping) {
        return;
      }
      var changed = new HashSet<UUID>();
      try {
        run(
            scope,
            connection -> {
              var interval = SettingValues.period(connection, Setting.REMINDER_INTERVAL).getDays();
              var hour = SettingValues.count(connection, Setting.REMINDER_HOUR);
              later.forEach((request, one) -> {
                if (one.scope().equals(scope)
                    && (one.interval() != interval || one.hour() != hour)) {
                  changed.add(request);
                }
              });
              return null;
            });
      } catch (RuntimeException e) {
        // They are left out for this run only. What is wrong is asked again a minute later.
        LOG.errorf("The settings for reminders couldn't be read: %s", ErrorSummary.of(e));
      }
      later.keySet().removeAll(changed);
      seen.removeAll(changed);
    }
    seen.addAll(later.keySet());
  }

  /** The urgent ones first, then those that have waited longest. Nothing when it is no morning. */
  private List<Lookups.Due> next() {
    return run(
        PracticeScope.NONE,
        connection -> {
          var now = clock.instant();
          var hour = SettingValues.count(connection, Setting.REMINDER_HOUR);
          var states = new ArrayList<String>();
          var days = new ArrayList<LocalDate>();
          var minutes = new ArrayList<Integer>();
          for (var state : AustralianState.values()) {
            var times = ReminderTimes.in(state, hour);
            times
                .minutesOver(now)
                .ifPresent(over -> {
                  states.add(state.name());
                  days.add(times.dayOf(now));
                  minutes.add(over);
                });
          }
          var found = new ArrayList<Lookups.Due>();
          if (states.isEmpty()) {
            return found;
          }
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT found_id, found_practice_id
                  FROM transfers.find_requests_to_remind(?, ?, ?, ?, ?, ?, ?)\
                  """)) {
            question.setArray(1, connection.createArrayOf("text", states.toArray()));
            question.setArray(2, connection.createArrayOf("date", days.toArray()));
            question.setArray(3, connection.createArrayOf("integer", minutes.toArray()));
            question.setInt(4, ReminderTimes.spread(hour));
            // A day less than the shortest time, because that ends in the morning.
            question.setObject(
                5,
                now.minus(Duration.ofDays(Setting.REMINDER_INTERVAL.lowest() - 1L))
                    .atOffset(ZoneOffset.UTC));
            question.setArray(6, connection.createArrayOf("uuid", seen.toArray()));
            question.setInt(7, MOST);
            try (var answer = question.executeQuery()) {
              while (answer.next()) {
                found.add(
                    new Lookups.Due(
                        answer.getObject(1, UUID.class),
                        PracticeScope.of(answer.getObject(2, UUID.class))));
              }
              return found;
            }
          }
        });
  }

  /** Without holding anything. Most of them aren't due, because their practice waits longer. */
  private Set<UUID> due(List<Lookups.Due> part, Instant end) {
    var ofPractice = new LinkedHashMap<PracticeScope, List<UUID>>();
    for (var one : part) {
      ofPractice.computeIfAbsent(one.scope(), _ -> new ArrayList<>()).add(one.id());
    }
    var due = new HashSet<UUID>();
    ofPractice.forEach((scope, requests) -> {
      if (stopping) {
        return;
      }
      try {
        due.addAll(due(scope, requests));
      } catch (RuntimeException e) {
        // One of them is enough for that, and the others don't wait for it.
        for (var request : requests) {
          if (stopping || !clock.instant().isBefore(end)) {
            return;
          }
          try {
            due.addAll(due(scope, List.of(request)));
          } catch (RuntimeException ofOne) {
            LOG.errorf("Request %s couldn't be looked at: %s", request, ErrorSummary.of(ofOne));
          }
        }
      }
    });
    return due;
  }

  private List<UUID> due(PracticeScope scope, List<UUID> requests) {
    return run(
        scope,
        connection -> {
          var found = new ArrayList<UUID>();
          for (var request : requests) {
            if (toDo(connection, scope, request).isPresent()) {
              found.add(request);
            }
          }
          return found;
        });
  }

  /** The plan of one for which something must be done now, or nothing. */
  private Optional<ReminderPlan> toDo(Connection connection, PracticeScope scope, UUID request)
      throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.REMIND_OLD_PRACTICES) != Decision.ALLOWED) {
      return Optional.empty();
    }
    var found = plans.of(connection, request);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    var plan = found.get();
    if (plan.isLaterThanToday()) {
      later.put(
          request,
          new Later(scope, plan.times().endOfDay(plan.at()), plan.interval(), plan.times().hour()));
      return Optional.empty();
    }
    if (plan.isNow() && plan.isKeyMissing() && withoutKey.add(plan.link().id())) {
      LOG.errorf(
          "Request %s can't be reminded, because the key of its link is missing or wrong", request);
    }
    return plan.runsOut() || plan.isDue() && !isFull(connection, plan) ? found : Optional.empty();
  }

  /** Whether the mailbox got enough on this day, from whichever practices. Nobody hears of it. */
  private static boolean isFull(Connection connection, ReminderPlan plan) throws SQLException {
    try (var question = connection.prepareStatement("SELECT transfers.count_reminders(?, ?)")) {
      question.setString(1, plan.address());
      question.setObject(2, plan.times().startOfDay(plan.at()).atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1) >= SettingValues.count(connection, Setting.REMINDERS_PER_MORNING);
      }
    }
  }

  private void act(Connection connection, PracticeScope scope, UUID request) throws SQLException {
    PracticeLock.hold(connection);
    var entry = RequestRows.entryOf(connection, request);
    if (entry.isEmpty()) {
      return;
    }
    Addresses.hold(connection, entry.get());
    PackRows.hold(connection, RequestRows.packOf(connection, request).orElseThrow());
    var address = holdRequest(connection, request);
    var link = links.current(connection, request);
    if (link.isPresent()) {
      links.hold(connection, link.get().id());
    }
    if (address != null) {
      Addresses.holdMailbox(connection, address);
    }
    // Only now, so that nothing of the answer can change any more.
    var plan = toDo(connection, scope, request);
    if (plan.isEmpty()) {
      return;
    }
    if (plan.get().runsOut()) {
      lifecycle.noteRanOut(connection, request, plan.get().shown().most() > 0);
    } else {
      emails.add(connection, request, plan.get());
    }
  }

  /**
   * @return where it was sent, or null
   */
  private static String holdRequest(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT sent_to FROM transfers.request WHERE id = ? FOR NO KEY UPDATE")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() ? answer.getString(1) : null;
      }
    }
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
