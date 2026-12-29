package com.filesacross.core.settings;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.ShorterTimes.Cut;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/**
 * Brings what runs already in line with the settings: shorter times that give access, and the
 * deadlines that a person wanted changed. What the Super Admin changes reaches each practice in a
 * transaction of its own (AD-3), and many deadlines are changed in parts. The hourly clean-up does
 * the same again, so it is finished after a crash, and catches what began with the old value at the
 * same moment.
 *
 * <p>Such a wish of a person counts only while its value is the one that counts. Whoever starts
 * something with a deadline holds the practice, and reads the value after that. So everything that
 * began before has the old value and is found, and everything later has the new one already.
 */
@ApplicationScoped
public class RunningTimes {

  private static final Logger LOG = Logger.getLogger(RunningTimes.class);

  /** Whoever pressed "Save" doesn't wait longer. The clean-up does the rest. */
  private static final Duration LONGEST = Duration.ofSeconds(10);

  /** Nobody waits longer for a number that only helps to decide. */
  private static final Duration LONGEST_TO_COUNT = Duration.ofSeconds(3);

  private final Transactions transactions;
  private final Instance<OpenWork> openWork;
  private final History history;
  private final Gate gate;
  private final Clock clock;

  public RunningTimes(
      Transactions transactions,
      Instance<OpenWork> openWork,
      History history,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.openWork = openWork;
    this.history = history;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * Everything of one practice, or of the platform. What fails is logged and stays for the next
   * time, and never stops anything else.
   *
   * @param end when to stop. What is left is done the next time
   */
  public void bringInLine(PracticeScope scope, Instant end) {
    for (var setting : Setting.values()) {
      if (!clock.instant().isBefore(end)) {
        return;
      }
      bringInLine(scope, setting, () -> clock.instant().isBefore(end));
    }
  }

  /**
   * After a change by the Super Admin, which is saved already. So this never fails.
   *
   * @return whether it counts everywhere now. If not, the clean-up goes on within about an hour
   */
  boolean bringInLineEverywhere(Setting setting) {
    if (Running.of(setting) != Running.GIVES_ACCESS && !Running.canCountForOpenWork(setting)) {
      return true;
    }
    var hasTime = until(LONGEST);
    var isFinished = bringInLine(PracticeScope.PLATFORM, setting, hasTime);
    try {
      for (var scope : practices()) {
        if (!hasTime.getAsBoolean()) {
          return false;
        }
        // The others don't wait for one that fails.
        isFinished &= bringInLine(scope, setting, hasTime);
      }
      return isFinished;
    } catch (RuntimeException e) {
      log(setting, e);
      return false;
    }
  }

  private static BooleanSupplier until(Duration longest) {
    var end = System.nanoTime() + longest.toNanos();
    return () -> System.nanoTime() < end;
  }

  private static void log(Setting setting, RuntimeException e) {
    LOG.errorf("%s doesn't count for everything yet: %s", setting, ErrorSummary.of(e));
  }

  private List<PracticeScope> practices() {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          try (var question =
                  connection.prepareStatement(
                      "SELECT found_practice_id FROM core.list_practices()");
              var answer = question.executeQuery()) {
            var scopes = new ArrayList<PracticeScope>();
            while (answer.next()) {
              scopes.add(PracticeScope.of(answer.getObject(1, UUID.class)));
            }
            return scopes;
          }
        });
  }

  /**
   * Each table in a transaction of its own, so that nobody who signs in waits for two. Each holds
   * the practice, for which signing in never waits.
   *
   * @return whether everything is done
   */
  private boolean bringInLine(PracticeScope scope, Setting setting, BooleanSupplier hasTime) {
    var isPlatform = scope.equals(PracticeScope.PLATFORM);
    var isFinished = true;
    for (var cut : ShorterTimes.of(setting)) {
      if (cut.isFor(isPlatform)) {
        try {
          LimitedTime.run(
              transactions,
              scope,
              "A shorter time",
              connection -> {
                // Suspending a practice ends the same rows in another order. The platform has no
                // practice that anybody could suspend.
                if (!isPlatform) {
                  PracticeLock.hold(connection);
                }
                cut.run(connection, clock.instant());
                return null;
              });
        } catch (RuntimeException e) {
          log(setting, e);
          isFinished = false;
        }
      }
    }
    if (isPlatform || !Running.canCountForOpenWork(setting)) {
      return isFinished;
    }
    try {
      while (LimitedTime.run(
          transactions,
          scope,
          "A new time for open work",
          connection -> isWaiting(connection, setting) && doPart(connection, setting))) {
        if (!hasTime.getAsBoolean()) {
          return false;
        }
      }
      return isFinished;
    } catch (RuntimeException e) {
      log(setting, e);
      return false;
    }
  }

  /** In the transaction of a practice that changes its own value. Its lock is held. */
  void cut(Connection connection, Setting setting) throws SQLException {
    for (Cut cut : ShorterTimes.of(setting)) {
      if (cut.isFor(false)) {
        cut.run(connection, clock.instant());
      }
    }
  }

  /**
   * How many a new value would count for, in the practice of the scope, or in all practices that
   * chose nothing of their own.
   *
   * @return nothing when counting fails or takes long
   */
  OptionalInt countOpen(PracticeScope scope, Setting setting) {
    try {
      if (!scope.equals(PracticeScope.PLATFORM)) {
        return OptionalInt.of(count(scope, setting, false));
      }
      var hasTime = until(LONGEST_TO_COUNT);
      var count = 0;
      for (var one : practices()) {
        if (!hasTime.getAsBoolean()) {
          return OptionalInt.empty();
        }
        count += count(one, setting, true);
      }
      return OptionalInt.of(count);
    } catch (RuntimeException e) {
      LOG.errorf("What is open for %s couldn't be counted: %s", setting, ErrorSummary.of(e));
      return OptionalInt.empty();
    }
  }

  private int count(PracticeScope scope, Setting setting, boolean isOnlyWithoutOwn) {
    return LimitedTime.run(
        transactions,
        scope,
        "Counting what is open",
        connection -> {
          var count = 0;
          if (!isOnlyWithoutOwn || SettingValues.stored(connection, setting).practice() == null) {
            for (var work : openWork) {
              count += work.count(connection, setting);
            }
          }
          return count;
        });
  }

  /**
   * The Super Admin changed this value. Whatever anybody wanted before for what is open doesn't
   * count any more.
   *
   * @param isForOpenWork whether the new value counts for that. It must outlive a crash, so it is
   *     stored with the change
   */
  void wish(Connection connection, Setting setting, int value, boolean isForOpenWork)
      throws SQLException {
    delete(connection, "DELETE FROM core.setting_for_open_work WHERE key = ?", setting);
    if (!isForOpenWork) {
      return;
    }
    try (var change =
        connection.prepareStatement(
            "INSERT INTO core.setting_for_open_work (key, value, asked_at) VALUES (?, ?, ?)")) {
      change.setString(1, setting.key());
      change.setInt(2, value);
      change.setObject(3, clock.instant().atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** The same by a person of the practice of the transaction, for that practice. It is held. */
  void wishOwn(
      Connection connection, UUID person, Setting setting, int value, boolean isForOpenWork)
      throws SQLException {
    delete(connection, Wish.DELETE_OWN, setting);
    if (!isForOpenWork) {
      return;
    }
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.practice_setting_for_open_work (key, value, asked_by)
            VALUES (?, ?, ?)\
            """)) {
      change.setString(1, setting.key());
      change.setInt(2, value);
      change.setObject(3, person);
      change.executeUpdate();
    }
  }

  /**
   * @param askedBy the person of the practice, or null for the Super Admin
   * @param askedAt null for one of a practice
   */
  private record Wish(int value, UUID askedBy, OffsetDateTime askedAt) {
    static final String DELETE_OWN =
        "DELETE FROM core.practice_setting_for_open_work WHERE key = ?";

    boolean isOwn() {
      return askedBy != null;
    }

    /** The practice doesn't learn who the Super Admin is. */
    Actor actor() {
      return isOwn() ? Actor.person(askedBy) : Actor.JOB;
    }

    /** One of the Super Admin is not for a practice that chose its own value. */
    boolean counts(SettingValues.Stored now) {
      return isOwn()
          ? value == now.value()
          : now.practice() == null && value == now.withoutPractice();
    }
  }

  private static boolean isWaiting(Connection connection, Setting setting) throws SQLException {
    return !wishesFor(connection, setting).isEmpty();
  }

  /**
   * Whether open work of the practice of the transaction still waits for this value, because a
   * person wanted that before. Only asks, so that nothing of it changes.
   */
  static boolean isOpenWorkWaiting(Connection connection, SettingValues.Stored now)
      throws SQLException {
    return wishesFor(connection, now.setting()).stream().anyMatch(wish -> wish.counts(now));
  }

  /**
   * Some of what a person wanted for the open work of the practice of the transaction. It is done
   * once in each practice. While a practice is suspended, nothing happens, and it stays to be done.
   *
   * @return whether another part is left
   */
  boolean doPart(Connection connection, Setting setting) throws SQLException {
    PracticeLock.hold(connection);
    if (!isAllowed(connection)) {
      return false;
    }
    // Another one can have come, or have been done, before the practice was held.
    for (var wish = wishFor(connection, setting);
        wish != null;
        wish = wishFor(connection, setting)) {
      if (wish.counts(SettingValues.stored(connection, setting))
          && apply(connection, wish.actor(), setting, wish.value())) {
        return true;
      }
      noteDone(connection, setting, wish);
    }
    return false;
  }

  private boolean isAllowed(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    return gate.decide(worker, Action.END_OVERDUE_REQUESTS) == Decision.ALLOWED;
  }

  /**
   * @return whether another part is left
   */
  private boolean apply(Connection connection, Actor actor, Setting setting, int value)
      throws SQLException {
    var changed = 0;
    var isMoreLeft = false;
    for (var work : openWork) {
      var part = work.apply(connection, actor, setting, value);
      changed += part.changed();
      isMoreLeft |= part.isMoreLeft();
    }
    if (changed > 0) {
      history.record(
          connection,
          HistoryEvent.SETTING_APPLIED,
          actor,
          practiceOf(connection),
          Detail.of(Detail.Name.SETTING, setting),
          Detail.of(Detail.Name.VALUE, value),
          Detail.of(Detail.Name.OPEN_WORK, changed));
    }
    return isMoreLeft;
  }

  private static void noteDone(Connection connection, Setting setting, Wish wish)
      throws SQLException {
    if (wish.isOwn()) {
      delete(connection, Wish.DELETE_OWN, setting);
      return;
    }
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.job (type, due_at, done_at) VALUES (?, ?, ?)
            ON CONFLICT (practice_id, type)
              DO UPDATE SET due_at = excluded.due_at, done_at = excluded.done_at\
            """)) {
      change.setString(1, setting.name());
      change.setObject(2, wish.askedAt(), Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(3, wish.askedAt(), Types.TIMESTAMP_WITH_TIMEZONE);
      change.executeUpdate();
    }
  }

  private static void delete(Connection connection, String sql, Setting setting)
      throws SQLException {
    try (var change = connection.prepareStatement(sql)) {
      change.setString(1, setting.key());
      change.executeUpdate();
    }
  }

  /** Null when there is none left. */
  private static Wish wishFor(Connection connection, Setting setting) throws SQLException {
    return wishesFor(connection, setting).stream().findFirst().orElse(null);
  }

  /** Without those that this practice has done. Its own one comes first. */
  private static List<Wish> wishesFor(Connection connection, Setting setting) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT o.value, o.asked_by, NULL::timestamptz AS asked_at
            FROM core.practice_setting_for_open_work o WHERE o.key = ?
            UNION ALL
            SELECT w.value, NULL, w.asked_at FROM core.setting_for_open_work w
            WHERE w.key = ? AND NOT EXISTS (
              SELECT FROM core.job j WHERE j.type = ? AND j.done_at = w.asked_at)
            ORDER BY asked_at NULLS FIRST\
            """)) {
      question.setString(1, setting.key());
      question.setString(2, setting.key());
      question.setString(3, setting.name());
      try (var answer = question.executeQuery()) {
        var wishes = new ArrayList<Wish>();
        while (answer.next()) {
          wishes.add(
              new Wish(
                  answer.getInt(1),
                  answer.getObject(2, UUID.class),
                  answer.getObject(3, OffsetDateTime.class)));
        }
        return wishes;
      }
    }
  }

  static UUID practiceOf(Connection connection) throws SQLException {
    try (var question = connection.prepareStatement("SELECT id FROM core.practice");
        var answer = question.executeQuery()) {
      answer.next();
      return answer.getObject(1, UUID.class);
    }
  }
}
