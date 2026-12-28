package com.filesacross.core.settings;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.history.SettingChange;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting.ChangedBy;
import com.filesacross.core.settings.SettingValues.Stored;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What people change on the screen (AD-11): the Super Admin for the platform, and a Practice Admin
 * for the own practice. The gate has already said that this is allowed.
 */
@ApplicationScoped
public class SettingChanges {

  /**
   * @param value the wanted one, or null for the standard one
   * @param seenValue what the page showed, as the next two
   * @param seenStandard the standard value, which counts only when that is wanted
   * @param openWork whether it counts for what is open, too
   */
  public record Wanted(
      Setting setting,
      Integer value,
      int seenValue,
      SettingSource seenSource,
      int seenStandard,
      boolean openWork) {}

  /**
   * @param changes the newest first
   * @param isMoreLeft whether there are older ones, which the page doesn't show
   */
  public record Earlier(List<SettingChange> changes, boolean isMoreLeft) {}

  /**
   * @param count null when nobody could count it in time
   */
  public record OpenCount(Integer count) {}

  /** Why it counts for more than usual. The name is stored. */
  private enum Choice {
    OPEN_WORK_TOO
  }

  private static final Duration DAY = Duration.ofDays(1);

  /**
   * By the people of one practice within a day, because each stays in the History, and as many by
   * the Super Admin who acts in it. Far more than anybody needs, so it stops only programs.
   */
  static final int MOST_PER_DAY = 100;

  /** Earlier values on the page. */
  private static final int SHOWN = 50;

  private final Transactions transactions;
  private final RunningTimes running;
  private final History history;
  private final Clock clock;

  public SettingChanges(
      Transactions transactions, RunningTimes running, History history, Clock clock) {
    this.transactions = transactions;
    this.running = running;
    this.history = history;
    this.clock = clock;
  }

  /** Every one that there is, for the Super Admin. */
  public List<ShownSetting> all() {
    var stored = transactions.run(PracticeScope.PLATFORM, SettingValues::all);
    return stored.stream().map(SettingChanges::ofPlatform).toList();
  }

  /** Those that a practice may choose. It never sees the others. */
  public List<ShownSetting> all(PracticeScope own) {
    return transactions.run(
        own,
        connection -> {
          var shown = new ArrayList<ShownSetting>();
          for (var stored : SettingValues.all(connection)) {
            if (isOfPractices(stored.setting())) {
              shown.add(ofPractice(stored));
            }
          }
          return shown;
        });
  }

  private static boolean isOfPractices(Setting setting) {
    return setting != null && setting.changedBy() == ChangedBy.PRACTICE_ADMIN;
  }

  private static ShownSetting ofPlatform(Stored stored) {
    var setting = stored.setting();
    return new ShownSetting(
        setting,
        stored.withoutPractice(),
        stored.sourceWithoutPractice(),
        setting.startingValue(),
        SettingSource.STARTING_VALUE);
  }

  private static ShownSetting ofPractice(Stored stored) {
    return new ShownSetting(
        stored.setting(),
        stored.value(),
        stored.source(),
        stored.withoutPractice(),
        stored.sourceWithoutPractice());
  }

  /** The newest first. For a setting that the practice may not choose, nothing. */
  public Optional<Earlier> earlier(PracticeScope scope, Setting setting) {
    if (!scope.equals(PracticeScope.PLATFORM) && !isOfPractices(setting)) {
      return Optional.empty();
    }
    var found =
        transactions.run(scope, connection -> History.ofSetting(connection, setting, SHOWN + 1));
    return Optional.of(new Earlier(found.stream().limit(SHOWN).toList(), found.size() > SHOWN));
  }

  /**
   * How much open work a new value could count for, now. Asked only when somebody is about to
   * change it, because the Super Admin's number needs every practice.
   *
   * @return nothing when it never counts for open work, or isn't theirs to choose
   */
  public Optional<OpenCount> countOpen(PracticeScope scope, Setting setting) {
    if (!Running.canCountForOpenWork(setting)
        || !scope.equals(PracticeScope.PLATFORM) && !isOfPractices(setting)) {
      return Optional.empty();
    }
    var count = running.countOpen(scope, setting);
    return Optional.of(new OpenCount(count.isPresent() ? count.getAsInt() : null));
  }

  /** By the Super Admin, for every practice that chose nothing of its own. */
  public SettingResult save(SignedIn superAdmin, Wanted wanted) {
    return save(PracticeScope.PLATFORM, superAdmin, wanted);
  }

  /** By a Practice Admin, for the practice of the session. */
  public SettingResult save(PracticeScope own, SignedIn practiceAdmin, Wanted wanted) {
    var setting = wanted.setting();
    var isPlatform = own.equals(PracticeScope.PLATFORM);
    if (!isPlatform && !isOfPractices(setting)
        || wanted.openWork()
            // Whoever acts in a practice for FilesAcross never changes a Request of it.
            && (!Running.canCountForOpenWork(setting) || practiceAdmin.isHelping())) {
      return new SettingResult.NotPossible();
    }
    if (wanted.value() != null && !setting.allows(wanted.value())) {
      return new SettingResult.OutOfRange(setting.lowest(), setting.highest());
    }
    var result =
        LimitedTime.run(
            transactions,
            own,
            "A setting",
            connection -> save(connection, isPlatform, practiceAdmin, wanted));
    // It is saved now, so nothing from here on may fail. Also when it was saved before: that try
    // can have ended in the middle.
    return isPlatform && result instanceof SettingResult.Saved(var now, _)
        ? new SettingResult.Saved(now, running.bringInLineEverywhere(setting))
        : result;
  }

  private SettingResult save(Connection connection, boolean isPlatform, SignedIn who, Wanted wanted)
      throws SQLException {
    if (isPlatform) {
      holdPlatform(connection);
      PracticeLock.check(connection, clock, who, Action.CHANGE_SETTING);
    } else {
      PracticeLock.hold(connection, clock, who, Action.CHANGE_OWN_SETTING);
    }
    var setting = wanted.setting();
    var before = SettingValues.stored(connection, setting);
    var chosen = isPlatform ? before.platform() : before.practice();
    if (wanted.value() == null && wanted.seenStandard() != standard(isPlatform, before)) {
      return new SettingResult.ChangedMeanwhile();
    }
    if (Objects.equals(chosen, wanted.value())
        && (!wanted.openWork() || wasForOpenWork(connection, before))) {
      // Saved already, by a try whose answer was lost or by somebody with the same idea.
      if (chosen == null) {
        // One that isn't allowed can be stored. It never counts, and this removes it.
        store(connection, isPlatform, setting, null);
      }
      return saved(connection, isPlatform, who, before);
    }
    if (before.value() != wanted.seenValue() || before.source() != wanted.seenSource()) {
      return new SettingResult.ChangedMeanwhile();
    }
    var after =
        isPlatform
            ? new Stored(setting, null, wanted.value())
            : new Stored(setting, wanted.value(), before.platform());
    for (var other : Contradictions.partnersOf(setting)) {
      var otherValue = SettingValues.stored(connection, other).value();
      if (!Contradictions.fit(setting, after.value(), other, otherValue)) {
        var fitting = Contradictions.fitting(setting, other, otherValue);
        return new SettingResult.Contradicts(
            other, otherValue, fitting[0], fitting[fitting.length - 1]);
      }
    }
    var practice = isPlatform ? null : RunningTimes.practiceOf(connection);
    if (!isPlatform) {
      var last =
          History.nthLast(
              connection, practice, HistoryEvent.SETTING_CHANGED, who.isHelping(), MOST_PER_DAY);
      if (last.isPresent() && clock.instant().isBefore(last.get().plus(DAY))) {
        return new SettingResult.Limit(last.get().plus(DAY));
      }
    }
    store(connection, isPlatform, setting, wanted.value());
    var details =
        new ArrayList<>(
            List.of(
                Detail.of(Detail.Name.SETTING, setting),
                Detail.changed(Detail.Name.VALUE, before.value(), after.value()),
                Detail.changed(Detail.Name.SOURCE, before.source(), after.source())));
    if (wanted.openWork()) {
      details.add(Detail.of(Detail.Name.CHOICE, Choice.OPEN_WORK_TOO));
    }
    var actor = who.actor();
    history.record(
        connection, HistoryEvent.SETTING_CHANGED, actor, practice, details.toArray(Detail[]::new));
    if (isPlatform) {
      running.wish(connection, setting, after.value(), wanted.openWork());
    } else {
      running.cut(connection, setting);
      // Whoever acts in a practice never decides about its open Requests. What the practice wanted
      // for them stays, and counts as long as the value is the one that it wanted.
      if (!who.isHelping()) {
        running.wishOwn(connection, who.person(), setting, after.value(), wanted.openWork());
      }
    }
    return saved(connection, isPlatform, who, after);
  }

  /** Whether it counts for every practice of the Super Admin is found out afterwards. */
  private SettingResult saved(Connection connection, boolean isPlatform, SignedIn who, Stored now)
      throws SQLException {
    return isPlatform
        ? new SettingResult.Saved(ofPlatform(now), false)
        : new SettingResult.Saved(
            ofPractice(now),
            !Running.canCountForOpenWork(now.setting())
                // In that mode no Request can be changed. The clean-up does what still waits.
                || (who.isHelping()
                    ? !RunningTimes.isOpenWorkWaiting(connection, now)
                    : !running.doPart(connection, now.setting())));
  }

  private static int standard(boolean isPlatform, Stored now) {
    return isPlatform ? now.setting().startingValue() : now.withoutPractice();
  }

  /** Whether the value of now was wanted for that, too. Then doing it again changes nothing. */
  private static boolean wasForOpenWork(Connection connection, Stored now) throws SQLException {
    var last = History.ofSetting(connection, now.setting(), 1);
    return !last.isEmpty()
        && last.getFirst().openWork()
        && last.getFirst().newValue() == now.value();
  }

  /** All settings of the platform at once, because some of them must fit each other. */
  private static void holdPlatform(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT pg_advisory_xact_lock(hashtext('filesacross settings'))")) {
      question.execute();
    }
  }

  private static void store(
      Connection connection, boolean isPlatform, Setting setting, Integer value)
      throws SQLException {
    if (value == null) {
      try (var change =
          connection.prepareStatement(
              isPlatform
                  ? "DELETE FROM core.setting WHERE key = ?"
                  : "DELETE FROM core.practice_setting WHERE key = ?")) {
        change.setString(1, setting.key());
        change.executeUpdate();
      }
      return;
    }
    try (var change =
        connection.prepareStatement(
            isPlatform
                ? """
                INSERT INTO core.setting (key, value) VALUES (?, ?)
                ON CONFLICT (key) DO UPDATE SET value = excluded.value\
                """
                : """
                INSERT INTO core.practice_setting (key, value) VALUES (?, ?)
                ON CONFLICT (practice_id, key) DO UPDATE SET value = excluded.value\
                """)) {
      change.setString(1, setting.key());
      change.setInt(2, value);
      change.executeUpdate();
    }
  }
}
