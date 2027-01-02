package com.filesacross.transfers.requests;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff put a call off until a day, for everybody of the practice, or say that they told a Patient
 * what they had to (FR-21, FR-24). What is stored of the first is the day and which calls there
 * were: {@link Needs} brings the row back with any other one. It never puts off anything else.
 *
 * <p>Locks are taken in the order practice, SigningPack, Request. The entry of the Directory isn't
 * held, because every practice would wait for it, and neither are its files. What changes of them
 * at the same moment is another call, and the row is back with the next question.
 */
@ApplicationScoped
public class CallsAgain {

  /** For the log. */
  private static final String WHAT = "A call about a Request";

  private static final Duration DAY = Duration.ofDays(1);

  private final Transactions transactions;
  private final PatientCalls calls;
  private final History history;
  private final LinkKeys keys;
  private final Gate gate;
  private final Clock clock;

  public CallsAgain(
      Transactions transactions,
      PatientCalls calls,
      History history,
      LinkKeys keys,
      Gate gate,
      Clock clock) {
    this.keys = keys;
    this.transactions = transactions;
    this.calls = calls;
    this.history = history;
    this.gate = gate;
    this.clock = clock;
  }

  /** The first day that somebody can choose. */
  static LocalDate first(LocalDate today) {
    return today.plusDays(1);
  }

  static LocalDate last(Connection connection, LocalDate today) throws SQLException {
    return today.plus(SettingValues.period(connection, Setting.LATEST_CALL_AGAIN));
  }

  /**
   * @param typed the day, or null
   * @param version of the calls that the page showed, as {@link Needs#version} gives it
   */
  public CallAgainResult putOff(
      PracticeScope scope,
      SignedIn who,
      UUID request,
      CallAbout about,
      String typed,
      String version) {
    var wanted = TypedDay.of(typed);
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection ->
            hold(connection, who, request, Action.CHOOSE_CALL_AGAIN)
                ? putOff(connection, who, request, about, wanted, version)
                : new CallAgainResult.NotFound());
  }

  private CallAgainResult putOff(
      Connection connection,
      SignedIn who,
      UUID request,
      CallAbout about,
      TypedDay typed,
      String version)
      throws SQLException {
    var viewer = Viewer.of(connection, gate, who, clock.instant());
    var needs = RequestRows.withIds(connection, viewer, List.of(request)).get(request).needs();
    var now = needs.version(keys, request, about);
    if (now == null || !now.equals(version)) {
      return new CallAgainResult.ChangedMeanwhile();
    }
    var before = needs.until(about);
    if (typed.day() != null && typed.day().equals(before)) {
      // Again, because the answer was lost, or a colleague did it.
      return new CallAgainResult.Done();
    }
    var first = first(viewer.today());
    var last = last(connection, viewer.today());
    var wrong = typed.wrongWithin(first, last);
    if (wrong != null) {
      return new CallAgainResult.DayWrong(wrong, first, last);
    }
    var wait = waitUntil(connection, request);
    if (wait.isPresent() && version == null) {
      return new CallAgainResult.Limit(wait.get());
    }
    save(connection, request, about, typed.day(), needs.keys(about));
    history.record(
        connection,
        HistoryEvent.CALL_AGAIN_CHOSEN,
        Actor.person(who.person()),
        request,
        Detail.changed(Detail.Name.DEADLINE, before, typed.day()),
        Detail.of(Detail.Name.CHOICE, about));
    return new CallAgainResult.Done();
  }

  private static void save(
      Connection connection, UUID request, CallAbout about, LocalDate until, List<String> keys)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.call_again (request_id, about, until, reasons) VALUES (?, ?, ?, ?)
            ON CONFLICT (request_id, about)
              DO UPDATE SET (until, reasons) = (excluded.until, excluded.reasons)\
            """)) {
      change.setObject(1, request);
      change.setString(2, about.name());
      change.setObject(3, until);
      change.setArray(4, connection.createArrayOf("text", keys.toArray()));
      change.executeUpdate();
    }
  }

  /** Nothing when somebody can choose a day now, or else the moment when they can. */
  private Optional<Instant> waitUntil(Connection connection, UUID request) throws SQLException {
    return History.nthLast(
            connection,
            request,
            List.of(HistoryEvent.CALL_AGAIN_CHOSEN),
            SettingValues.count(connection, Setting.DATE_CHANGES_PER_DAY))
        .map(last -> last.plus(DAY))
        .filter(next -> clock.instant().isBefore(next));
  }

  /**
   * Somebody phoned and told the Patient, or whoever signed. Another call that came meanwhile
   * stays.
   *
   * @param shown the calls on the page
   */
  public CallAgainResult told(
      PracticeScope scope, SignedIn who, UUID request, Collection<UUID> shown) {
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection ->
            hold(connection, who, request, Action.END_PATIENT_CALL)
                    && calls.done(connection, request, shown, who.person())
                ? new CallAgainResult.Done()
                : new CallAgainResult.NotFound());
  }

  /** Whether there is such a Request. Then everything is held that a person changes here. */
  private boolean hold(Connection connection, SignedIn who, UUID request, Action action)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, action);
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return false;
    }
    PackRows.hold(connection, pack.get());
    RequestLifecycle.hold(connection, request);
    // The time of the session can have ended in the wait.
    PracticeLock.check(connection, clock, who, action);
    return true;
  }
}
