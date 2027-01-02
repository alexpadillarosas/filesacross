package com.filesacross.core.practices;

import com.filesacross.core.access.Grants;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.StopsOverview.Stop;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.EndedSignIns;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.core.signin.SuperAdminAccount;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Suspends a practice, or stops only its new work, and lets it go on (AD-4). Only the Super Admin
 * does it. The two are independent of each other. The gate reads two stored values, and {@code
 * core.practice_stop} says who changed them, when and why. The database refuses a value that the
 * table doesn't say.
 *
 * <p>Everything happens in the scope of the practice, whose row is invisible in every other one.
 */
@ApplicationScoped
public class Suspensions {

  /** Also in the database. */
  static final int LONGEST_REASON = 500;

  /** So long an email is tried, and so long after one that never left the next one waits. */
  private static final Duration REMINDER_WAITS = Duration.ofDays(1);

  private final Transactions transactions;
  private final Grants grants;
  private final Outbox outbox;
  private final Instance<WhenSuspended> modules;
  private final History history;
  private final Clock clock;

  public Suspensions(
      Transactions transactions,
      Grants grants,
      Outbox outbox,
      Instance<WhenSuspended> modules,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.grants = grants;
    this.outbox = outbox;
    this.modules = modules;
    this.history = history;
    this.clock = clock;
  }

  /** Nothing when there is no such practice. */
  public Optional<StopsOverview> find(UUID practice) {
    var scope = scopeOf(practice);
    if (scope.isEmpty()) {
      return Optional.empty();
    }
    var stops = transactions.run(PracticeScope.PLATFORM, connection -> stops(connection, practice));
    return transactions.run(scope.get(), connection -> overview(connection, practice, stops));
  }

  /**
   * Everything of this practice stops from the next action. Nothing is deleted but sign-ins.
   *
   * @param seen the newest suspension that the page showed, or null without any. When another one
   *     began and ended since, nothing happens
   */
  public StopResult suspend(SignedIn superAdmin, UUID practice, UUID seen, String typedReason) {
    return start(
        superAdmin,
        practice,
        seen,
        typedReason,
        Action.SUSPEND_PRACTICE,
        PracticeStopKind.SUSPENDED,
        (connection, by) -> {
          // In the order of all locks: what modules hold, then forms, then visits and sign-ins.
          for (var module : modules) {
            module.suspended(connection, by);
          }
          grants.endAllOfPractice(connection, by);
          setStatus(connection, "SUSPENDED");
          var ended = EndedSignIns.endAllOfPractice(connection);
          history.record(
              connection,
              HistoryEvent.PRACTICE_SUSPENDED,
              by,
              practice,
              Detail.of(Detail.Name.SESSIONS, ended.sessions()),
              Detail.of(Detail.Name.COMPUTERS, ended.computers()));
        });
  }

  /**
   * What is open can still be finished. Nobody is signed out, and no time gets longer.
   *
   * @param seen as above, of this kind
   */
  public StopResult stopNew(SignedIn superAdmin, UUID practice, UUID seen, String typedReason) {
    return start(
        superAdmin,
        practice,
        seen,
        typedReason,
        Action.STOP_NEW_REQUESTS,
        PracticeStopKind.NO_NEW_REQUESTS,
        (connection, by) -> {
          switchProducts(connection, false);
          history.record(connection, HistoryEvent.NEW_REQUESTS_STOPPED, by, practice);
        });
  }

  /**
   * The practice goes on where it was. What had a time to live lives longer by the time that this
   * took ({@code core.end_with_stops}), so there is nothing to change here.
   *
   * @param seen the one that the page showed
   * @param areResetsDone whether the person said that every sign-in that must be reset was reset,
   *     or that none must be
   */
  public StopResult end(SignedIn superAdmin, UUID practice, UUID seen, boolean areResetsDone) {
    if (!areResetsDone) {
      return new StopResult.ResetsNotConfirmed();
    }
    return finish(
        superAdmin,
        practice,
        seen,
        Action.END_SUSPENSION,
        PracticeStopKind.SUSPENDED,
        (connection, by, lasted) -> {
          setStatus(connection, "ACTIVE");
          // Signing in and asking for a code don't wait for a suspension, so some can be left.
          EndedSignIns.endAllOfPractice(connection);
          Outbox.remove(connection, Subject.suspension(seen));
          history.record(
              connection,
              HistoryEvent.PRACTICE_SUSPENSION_ENDED,
              by,
              practice,
              Detail.of(Detail.Name.DAYS, lasted.toDays()));
        });
  }

  /** As above, without a question about sign-ins. */
  public StopResult allowNew(SignedIn superAdmin, UUID practice, UUID seen) {
    return finish(
        superAdmin,
        practice,
        seen,
        Action.ALLOW_NEW_REQUESTS,
        PracticeStopKind.NO_NEW_REQUESTS,
        (connection, by, lasted) -> {
          switchProducts(connection, true);
          history.record(connection, HistoryEvent.NEW_REQUESTS_ALLOWED, by, practice);
        });
  }

  /**
   * Reminds the Super Admin of a practice that is still suspended. At most one email for each time
   * that this is called, also after a long pause. It is safe to repeat, and two at once send one.
   *
   * @return whether this call made one
   */
  public boolean remind(PracticeScope practice) {
    return transactions.run(
        practice,
        connection -> {
          var now = clock.instant();
          var due = holdToRemind(connection);
          if (due.isEmpty() || !needsReminder(connection, due.get(), now)) {
            return false;
          }
          var stop = due.get();
          try (var change =
              connection.prepareStatement(
                  "UPDATE core.practice_stop SET reminded_at = ? WHERE id = ?")) {
            change.setObject(1, now.atOffset(ZoneOffset.UTC));
            change.setObject(2, stop.id());
            change.executeUpdate();
          }
          addReminder(connection, stop.id(), Duration.between(stop.startedAt(), now));
          return true;
        });
  }

  /**
   * @param remindedAt null until the first one
   */
  private record ToRemind(UUID id, Instant startedAt, Instant remindedAt) {}

  /** The open suspension. A second worker waits, and then sees what the first one wrote. */
  private static Optional<ToRemind> holdToRemind(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT id, started_at, reminded_at FROM core.practice_stop
                WHERE practice_id = core.current_practice() AND kind = 'SUSPENDED'
                  AND ended_at IS NULL
                FOR NO KEY UPDATE\
                """);
        var answer = question.executeQuery()) {
      if (!answer.next()) {
        return Optional.empty();
      }
      var reminded = answer.getObject(3, OffsetDateTime.class);
      return Optional.of(
          new ToRemind(
              answer.getObject(1, UUID.class),
              moment(answer.getObject(2, OffsetDateTime.class)),
              reminded == null ? null : moment(reminded)));
    }
  }

  /** After the time of the setting, or a day after one that never left. */
  private static boolean needsReminder(Connection connection, ToRemind stop, Instant now)
      throws SQLException {
    var last = stop.remindedAt() == null ? stop.startedAt() : stop.remindedAt();
    if (!now.isBefore(last.plus(SettingValues.time(connection, Setting.SUSPENSION_REMINDER)))) {
      return true;
    }
    return stop.remindedAt() != null
        && !now.isBefore(last.plus(REMINDER_WAITS))
        && !Outbox.isWaitingOrSent(connection, Subject.suspension(stop.id()));
  }

  private void addReminder(Connection connection, UUID stop, Duration lasted) throws SQLException {
    var subject = Subject.suspension(stop);
    Outbox.remove(connection, subject);
    outbox.addWithoutAddress(
        connection,
        subject,
        Wordings.letter(
            connection,
            Template.PRACTICE_STILL_SUSPENDED,
            Map.of(
                Field.PRACTICE_NAME,
                Identities.nameForEmails(connection),
                Field.DAYS,
                Letter.days(lasted.toDays()))),
        clock.instant().plus(REMINDER_WAITS));
  }

  private interface Stopping {
    void act(Connection connection, Actor by) throws SQLException;
  }

  private interface Finishing {
    void act(Connection connection, Actor by, Duration lasted) throws SQLException;
  }

  private StopResult start(
      SignedIn superAdmin,
      UUID practice,
      UUID seen,
      String typedReason,
      Action action,
      PracticeStopKind kind,
      Stopping work) {
    var reason = TypedName.clean(typedReason);
    if (TypedName.isMissing(reason)) {
      return new StopResult.ReasonMissing();
    }
    if (reason.codePointCount(0, reason.length()) > LONGEST_REASON) {
      return new StopResult.ReasonTooLong();
    }
    var scope = scopeOf(practice);
    if (scope.isEmpty()) {
      return new StopResult.NotFound();
    }
    var isNew =
        transactions.run(
            scope.get(),
            connection -> {
              hold(connection, superAdmin, action);
              if (openOne(connection, kind).isPresent()) {
                return Optional.of(false);
              }
              if (!Objects.equals(newest(connection, kind), seen)) {
                return Optional.<Boolean>empty();
              }
              insert(connection, kind, reason, superAdmin.person());
              work.act(connection, Actor.person(superAdmin.person()));
              return Optional.of(true);
            });
    return done(practice, isNew);
  }

  private StopResult finish(
      SignedIn superAdmin,
      UUID practice,
      UUID seen,
      Action action,
      PracticeStopKind kind,
      Finishing work) {
    var scope = scopeOf(practice);
    if (scope.isEmpty()) {
      return new StopResult.NotFound();
    }
    var isNew =
        transactions.run(
            scope.get(),
            connection -> {
              hold(connection, superAdmin, action);
              var open = openOne(connection, kind);
              if (open.isEmpty()) {
                return isKnown(connection, kind, seen)
                    ? Optional.of(false)
                    : Optional.<Boolean>empty();
              }
              if (!open.get().id().equals(seen)) {
                return Optional.<Boolean>empty();
              }
              var lasted = close(connection, open.get(), superAdmin.person());
              work.act(connection, Actor.person(superAdmin.person()), lasted);
              return Optional.of(true);
            });
    return done(practice, isNew);
  }

  /**
   * Everything that changes the practice waits for this, and then asks the gate again. This is the
   * one place for asking the Super Admin once more who they are (D-91).
   */
  private void hold(Connection connection, SignedIn superAdmin, Action action) throws SQLException {
    PracticeLock.hold(connection, clock, superAdmin, action);
  }

  /**
   * @param isNew whether this try did it, or nothing when the page showed something older
   */
  private StopResult done(UUID practice, Optional<Boolean> isNew) {
    if (isNew.isEmpty()) {
      return new StopResult.ChangedMeanwhile();
    }
    return find(practice)
        .<StopResult>map(now -> new StopResult.Done(now, isNew.get()))
        .orElseGet(StopResult.NotFound::new);
  }

  private record Open(UUID id, Instant startedAt) {}

  private static Optional<Open> openOne(Connection connection, PracticeStopKind kind)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT id, started_at FROM core.practice_stop WHERE kind = ? AND ended_at IS NULL")) {
      question.setString(1, kind.name());
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Open(
                    answer.getObject(1, UUID.class),
                    moment(answer.getObject(2, OffsetDateTime.class))))
            : Optional.empty();
      }
    }
  }

  /** Also when it is over. Null without any. */
  private static UUID newest(Connection connection, PracticeStopKind kind) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id FROM core.practice_stop WHERE kind = ?
            ORDER BY started_at DESC, id DESC LIMIT 1\
            """)) {
      question.setString(1, kind.name());
      try (var answer = question.executeQuery()) {
        return answer.next() ? answer.getObject(1, UUID.class) : null;
      }
    }
  }

  private static boolean isKnown(Connection connection, PracticeStopKind kind, UUID stop)
      throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT 1 FROM core.practice_stop WHERE kind = ? AND id = ?")) {
      question.setString(1, kind.name());
      question.setObject(2, stop);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  private void insert(Connection connection, PracticeStopKind kind, String reason, UUID by)
      throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.practice_stop (id, kind, reason, started_at, started_by)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setString(2, kind.name());
      change.setString(3, reason);
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      change.setObject(5, by);
      change.executeUpdate();
    }
  }

  /** How long it lasted. A clock that went back makes it no shorter than nothing. */
  private Duration close(Connection connection, Open stop, UUID by) throws SQLException {
    var now = clock.instant();
    var end = now.isBefore(stop.startedAt()) ? stop.startedAt() : now;
    try (var change =
        connection.prepareStatement(
            "UPDATE core.practice_stop SET ended_at = ?, ended_by = ? WHERE id = ?")) {
      change.setObject(1, end.atOffset(ZoneOffset.UTC));
      change.setObject(2, by);
      change.setObject(3, stop.id());
      change.executeUpdate();
    }
    return Duration.between(stop.startedAt(), end);
  }

  private static void setStatus(Connection connection, String status) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.practice SET status = ? WHERE id = core.current_practice()")) {
      change.setString(1, status);
      if (change.executeUpdate() != 1) {
        throw new IllegalStateException("The practice isn't there");
      }
    }
  }

  private static void switchProducts(Connection connection, boolean on) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.practice_product SET switched_on = ? WHERE practice_id = core.current_practice()")) {
      change.setBoolean(1, on);
      if (change.executeUpdate() == 0) {
        throw new IllegalStateException("The practice has no product");
      }
    }
  }

  private Optional<StopsOverview> overview(Connection connection, UUID practice, List<Stop> stops)
      throws SQLException {
    var openWork = 0;
    for (var module : modules) {
      openWork += module.countOpen(connection);
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT name, abn, state,
              (SELECT count(*) FROM core.person WHERE removed_at IS NULL)
            FROM core.practice WHERE id = ?\
            """)) {
      question.setObject(1, practice);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var state = answer.getString(3);
        return Optional.of(
            new StopsOverview(
                practice,
                answer.getString(1),
                new Abn(answer.getString(2)),
                state == null ? null : AustralianState.valueOf(state),
                openWork,
                answer.getInt(4),
                stops));
      }
    }
  }

  /** Only the platform sees the reasons, and the names of the Super Admin. */
  private static List<Stop> stops(Connection connection, UUID practice) throws SQLException {
    var names = SuperAdminAccount.names(connection);
    try (var question =
        connection.prepareStatement(
            """
            SELECT found_id, found_kind, found_reason, found_started_at, found_started_by,
              found_ended_at, found_ended_by
            FROM core.list_practice_stops() WHERE found_practice_id = ?\
            """)) {
      question.setObject(1, practice);
      try (var answer = question.executeQuery()) {
        var stops = new ArrayList<Stop>();
        while (answer.next()) {
          var ended = answer.getObject(6, OffsetDateTime.class);
          stops.add(
              new Stop(
                  answer.getObject(1, UUID.class),
                  PracticeStopKind.valueOf(answer.getString(2)),
                  answer.getString(3),
                  moment(answer.getObject(4, OffsetDateTime.class)),
                  names.get(answer.getObject(5, UUID.class)),
                  ended == null ? null : moment(ended),
                  ended == null ? null : names.get(answer.getObject(7, UUID.class))));
        }
        return List.copyOf(stops);
      }
    }
  }

  private Optional<PracticeScope> scopeOf(UUID practice) {
    return transactions.run(
        PracticeScope.NONE, connection -> Lookups.practice(connection, practice));
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored.toInstant();
  }
}
