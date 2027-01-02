package com.filesacross.core.jobs;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.Grants;
import com.filesacross.core.access.LinkTries;
import com.filesacross.core.access.LinkVisits;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.InboxRows;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.help.PracticeHelps;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.pages.PageCodes;
import com.filesacross.core.pages.PageSearches;
import com.filesacross.core.pages.PageVisits;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.practices.Suspensions;
import com.filesacross.core.settings.RunningTimes;
import com.filesacross.core.signin.ExpiredSignIns;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.jboss.logging.Logger;

/**
 * Removes expired links, codes, sessions and remembered computers, and files that nothing belongs
 * to, shortens what runs ({@link RunningTimes}), reminds the Super Admin of what is suspended, and
 * does the {@link TimedWork} of the modules: one job for each practice (AD-3), a row in the job
 * table (AD-10). What all practices share goes in a transaction of its own. It is safe to repeat.
 */
@ApplicationScoped
public class CleanUp {

  private static final Logger LOG = Logger.getLogger(CleanUp.class);

  static final Duration CLAIM = Duration.ofMinutes(5);
  static final Duration PAUSE = Duration.ofHours(1);

  /** For all practices together, so that emails, which use the same thread, never wait long. */
  static final Duration LONGEST_FOR_FILES = Duration.ofMinutes(1);

  /** The same for what a new value of a setting changes. */
  static final Duration LONGEST_FOR_SETTINGS = Duration.ofMinutes(1);

  /** The same for the work of the modules. */
  static final Duration LONGEST_FOR_MODULES = Duration.ofMinutes(1);

  /** The same for old visits of public pages. */
  static final Duration LONGEST_FOR_VISITS = Duration.ofMinutes(1);

  private final Transactions transactions;
  private final ExpiredSignIns expired;
  private final Grants grants;
  private final FileVault files;
  private final Instance<TimedWork> modules;
  private final RunningTimes running;
  private final PracticeHelps helps;
  private final Suspensions suspensions;
  private final Gate gate;
  private final Clock clock;

  public CleanUp(
      Transactions transactions,
      ExpiredSignIns expired,
      Grants grants,
      FileVault files,
      Instance<TimedWork> modules,
      RunningTimes running,
      PracticeHelps helps,
      Suspensions suspensions,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.expired = expired;
    this.grants = grants;
    this.files = files;
    this.modules = modules;
    this.running = running;
    this.helps = helps;
    this.suspensions = suspensions;
    this.gate = gate;
    this.clock = clock;
  }

  public void runDue() {
    // The platform has no clean-up of its own, and this finds hardly ever anything.
    running.bringInLine(PracticeScope.PLATFORM, clock.instant().plus(LONGEST_FOR_SETTINGS));
    try {
      helps.removeOver();
    } catch (RuntimeException e) {
      // No practice waits for it. They count no longer all the same.
      LOG.errorf("The end of acting in a practice wasn't recorded: %s", ErrorSummary.of(e));
    }
    var due =
        transactions.run(
            PracticeScope.NONE, connection -> Lookups.dueCleanUps(connection, clock.instant()));
    var end = clock.instant().plus(LONGEST_FOR_FILES);
    var endOfSettings = clock.instant().plus(LONGEST_FOR_SETTINGS);
    var others = due.size();
    var claimed = new ArrayList<Lookups.Due>();
    for (var one : due) {
      var now = clock.instant();
      // Each one gets its part of what is left. So one whose files take long leaves time to the
      // others.
      var part = now.plus(Duration.between(now, end).dividedBy(others));
      var partOfSettings = now.plus(Duration.between(now, endOfSettings).dividedBy(others--));
      try {
        if (transactions.run(one.scope(), this::claim)) {
          claimed.add(one);
          // First, so that what is over because of a shorter time goes now.
          running.bringInLine(one.scope(), partOfSettings);
          transactions.run(one.scope(), this::work);
          // Not in the transaction, because the store can be slow. What is left stays due.
          files.removeUnfinished(one.scope(), part);
        }
      } catch (RuntimeException e) {
        // The other practices don't wait for it. It is due again when its claim runs out.
        LOG.errorf("The clean-up of practice %s failed: %s", one.id(), ErrorSummary.of(e));
      }
    }
    if (!claimed.isEmpty()) {
      removeShared();
    }
    remind(claimed);
    removeVisits(claimed);
    runModules(claimed);
  }

  /** Once for all practices, and while none of them is held. What fails is done in the next run. */
  private void removeShared() {
    try {
      transactions.run(
          PracticeScope.NONE,
          connection -> {
            LinkTries.deleteOldOfAll(connection, clock.instant());
            return null;
          });
    } catch (RuntimeException e) {
      LOG.errorf("Old tries of visitors couldn't be removed: %s", ErrorSummary.of(e));
    }
    var end = clock.instant().plus(LONGEST_FOR_VISITS);
    try {
      int removed;
      do {
        removed =
            LimitedTime.run(
                transactions,
                PracticeScope.NONE,
                "Removing old counts",
                connection -> PageSearches.deleteOld(connection, clock.instant()));
      } while (removed == PageSearches.MOST_AT_ONCE && clock.instant().isBefore(end));
    } catch (RuntimeException e) {
      LOG.errorf("Old counts of searches couldn't be removed: %s", ErrorSummary.of(e));
    }
    var endOfCodes = clock.instant().plus(LONGEST_FOR_VISITS);
    try {
      int removed;
      do {
        removed =
            LimitedTime.run(
                transactions,
                PracticeScope.NONE,
                "Removing old counts",
                connection -> PageCodes.deleteOldTries(connection, clock.instant()));
      } while (removed == PageCodes.MOST_AT_ONCE && clock.instant().isBefore(endOfCodes));
    } catch (RuntimeException e) {
      LOG.errorf("Old counts of codes couldn't be removed: %s", ErrorSummary.of(e));
    }
  }

  /**
   * Also when the clean-up of a practice failed. Strangers make as many as they like, so they go in
   * parts, and nobody holds the practice for it. What is left goes in the next run.
   */
  private void removeVisits(List<Lookups.Due> practices) {
    var end = clock.instant().plus(LONGEST_FOR_VISITS);
    var others = practices.size();
    for (var one : practices) {
      var now = clock.instant();
      var part = now.plus(Duration.between(now, end).dividedBy(others--));
      try {
        int removed;
        do {
          removed =
              LimitedTime.run(
                  transactions,
                  one.scope(),
                  "Removing old visits",
                  connection -> {
                    checkMayRemove(connection);
                    return PageVisits.deleteOld(connection, now);
                  });
        } while (removed == PageVisits.MOST_AT_ONCE && clock.instant().isBefore(part));
      } catch (RuntimeException e) {
        LOG.errorf(
            "Old visits of practice %s couldn't be removed: %s", one.id(), ErrorSummary.of(e));
      }
      removeCodes(one, part);
    }
  }

  /** The same for the codes of those visits, and for what was confirmed with them. */
  private void removeCodes(Lookups.Due one, Instant end) {
    try {
      int removed;
      do {
        removed =
            LimitedTime.run(
                transactions,
                one.scope(),
                "Removing old codes",
                connection -> {
                  checkMayRemove(connection);
                  return PageCodes.deleteOld(connection, clock.instant());
                });
      } while (removed == PageCodes.MOST_AT_ONCE && clock.instant().isBefore(end));
    } catch (RuntimeException e) {
      LOG.errorf("Old codes of practice %s couldn't be removed: %s", one.id(), ErrorSummary.of(e));
    }
  }

  private void checkMayRemove(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.REMOVE_EXPIRED_SIGN_INS) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses the clean-up");
    }
  }

  /** Also when the clean-up of a practice failed. What failed is due again in the next run. */
  private void remind(List<Lookups.Due> practices) {
    for (var one : practices) {
      try {
        suspensions.remind(one.scope());
      } catch (RuntimeException e) {
        LOG.errorf(
            "The reminder about practice %s couldn't be made: %s", one.id(), ErrorSummary.of(e));
      }
    }
  }

  /** Also when the clean-up of a practice failed. What isn't done now stays due in the module. */
  private void runModules(List<Lookups.Due> practices) {
    var end = clock.instant().plus(LONGEST_FOR_MODULES);
    var others = practices.size();
    for (var one : practices) {
      var now = clock.instant();
      var part = now.plus(Duration.between(now, end).dividedBy(others--));
      for (var work : modules) {
        try {
          work.run(one.scope(), part);
        } catch (RuntimeException e) {
          LOG.errorf("Timed work of practice %s failed: %s", one.id(), ErrorSummary.of(e));
        }
      }
    }
  }

  /** False when another worker has it. The first claim of a practice also makes its row. */
  private boolean claim(Connection connection) throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.job (type, due_at) VALUES ('CLEAN_UP', ?)
            ON CONFLICT (practice_id, type) DO UPDATE SET due_at = excluded.due_at
              WHERE job.due_at <= ?\
            """)) {
      change.setObject(1, now.plus(CLAIM).atOffset(ZoneOffset.UTC));
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      return change.executeUpdate() == 1;
    }
  }

  private Void work(Connection connection) throws SQLException {
    // Suspending a practice ends the same rows in another order, so one of the two waits here.
    PracticeLock.hold(connection);
    checkMayRemove(connection);
    var now = clock.instant();
    expired.remove(connection, now);
    AccessCodes.deleteOld(connection, now);
    LinkVisits.deleteOld(connection, now);
    grants.removeOld(connection, now);
    InboxRows.deleteEnded(connection);
    try (var change =
        connection.prepareStatement(
            "UPDATE core.job SET due_at = ?, done_at = ? WHERE type = 'CLEAN_UP'")) {
      change.setObject(1, now.plus(PAUSE).atOffset(ZoneOffset.UTC));
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
      return null;
    }
  }
}
