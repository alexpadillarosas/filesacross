package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.History;
import com.filesacross.core.people.Names;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.Openings.Opening;
import com.filesacross.transfers.requests.RequestPage.OpenOrFinished;
import com.filesacross.transfers.requests.RequestPage.Place;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Shows Requests to the people of their practice, and keeps who opened one. The gate has already
 * said that this is allowed.
 */
@ApplicationScoped
public class Requests {

  /** In one part of a list. */
  static final int MOST = 50;

  private final Transactions transactions;
  private final Clock clock;

  public Requests(Transactions transactions, Clock clock) {
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * @param after where the part before ended, or null for the first one
   */
  public RequestPage list(PracticeScope scope, SignedIn who, OpenOrFinished which, Place after) {
    return show(
        scope,
        who,
        Action.SEE_REQUEST,
        connection -> {
          var zone = TimeZones.zone(connection);
          var today = LocalDate.ofInstant(clock.instant(), zone);
          return which == OpenOrFinished.OPEN
              ? RequestRows.open(
                  connection, zone, today, after == null ? today : after.day(), after, MOST)
              : RequestRows.finished(connection, zone, today, after, MOST);
        });
  }

  /**
   * Everything about one, with the newest part of its History, for a person who is recorded in the
   * same transaction. {@link #openPack} shows the details of its Patient too, and records it too.
   *
   * @param page as in {@link OpeningRows#record}
   */
  public OpenResult<OpenedRequest> open(
      PracticeScope scope, SignedIn who, UUID request, UUID page) {
    return openOne(
        scope,
        who,
        request,
        page,
        null,
        (connection, found, history) -> {
          var pack = PackRows.read(connection, found.pack()).orElseThrow();
          var zone = TimeZones.zone(connection);
          var one =
              pack.requests().stream()
                  .filter(other -> other.id().equals(request))
                  .findAny()
                  .orElseThrow();
          return new OpenedRequest(
              one,
              pack,
              found.since(),
              RequestRows.days(found.since(), zone, LocalDate.ofInstant(clock.instant(), zone)),
              found.why(),
              RequestStops.canBeStopped(one.status()) ? stop(connection, pack) : null,
              history);
        });
  }

  private static OpenedRequest.Stop stop(Connection connection, SigningPack pack)
      throws SQLException {
    return new OpenedRequest.Stop(
        pack.stillAsked().size() - 1,
        SettingValues.period(connection, Setting.UNSIGNED_REQUEST_KEPT).getDays());
  }

  /**
   * An older part of the History, and nothing else, so that it says nothing newer than the page.
   *
   * @param page the one that shows it
   * @param before the entry after which to go on
   */
  public OpenResult<HistoryPart> openHistory(
      PracticeScope scope, SignedIn who, UUID request, UUID page, UUID before) {
    return openOne(scope, who, request, page, before, (_, _, history) -> history);
  }

  /** What is shown of one. */
  @FunctionalInterface
  private interface Shown<T> {
    T of(Connection connection, RequestRows.Found found, HistoryPart history) throws SQLException;
  }

  private <T> OpenResult<T> openOne(
      PracticeScope scope, SignedIn who, UUID request, UUID page, UUID before, Shown<T> shown) {
    return show(
        scope,
        who,
        Action.SEE_REQUEST,
        connection -> {
          var found = RequestRows.hold(connection, request);
          if (found.isEmpty()) {
            return new OpenResult.NotFound<>();
          }
          var about = historyOf(connection, request, found.get());
          if (before != null && !History.has(connection, about, before)) {
            return new OpenResult.NoSuchPlace<>();
          }
          var wait = OpeningRows.record(connection, clock, who, List.of(request), page);
          if (wait.isPresent()) {
            return new OpenResult.Limit<>(wait.get());
          }
          var entries = History.about(connection, about, before, MOST + 1);
          var history =
              new HistoryPart(
                  entries.stream().limit(MOST).map(RequestHistoryEntry::of).toList(),
                  entries.size() > MOST);
          // Again, because its status can have changed in the wait.
          var now = RequestRows.hold(connection, request).orElseThrow();
          return new OpenResult.Opened<>(shown.of(connection, now, history));
        });
  }

  /**
   * Its own entries, and those of its SigningPack from the one that made it. What happened to the
   * others before that isn't about this one.
   */
  private static History.About historyOf(
      Connection connection, UUID request, RequestRows.Found found) throws SQLException {
    var from = History.lastUntil(connection, found.pack(), found.createdAt());
    return new History.About(request, found.pack(), from.orElse(found.createdAt()));
  }

  /**
   * The form of a SigningPack. It shows the same about the Patient as each of its Requests, so it
   * counts as opening all of them.
   *
   * @param page as in {@link OpeningRows#record}
   */
  public OpenResult<SigningPack> openPack(PracticeScope scope, SignedIn who, UUID pack, UUID page) {
    return show(
        scope,
        who,
        Action.SEE_REQUEST,
        connection -> {
          var requests = RequestRows.holdAll(connection, pack);
          if (requests.isEmpty()) {
            return new OpenResult.NotFound<>();
          }
          var wait = OpeningRows.record(connection, clock, who, requests, page);
          return wait.isPresent()
              ? new OpenResult.Limit<>(wait.get())
              : new OpenResult.Opened<>(PackRows.read(connection, pack).orElseThrow());
        });
  }

  /**
   * Who opened one, for a Practice Admin.
   *
   * @param before the opening after which to go on, or null for the newest
   */
  public OpenResult<Openings> openings(
      PracticeScope scope, SignedIn who, UUID request, UUID before) {
    return show(
        scope,
        who,
        Action.SEE_WHO_OPENED_REQUEST,
        connection -> {
          if (RequestRows.hold(connection, request).isEmpty()) {
            return new OpenResult.NotFound<>();
          }
          if (before != null && !OpeningRows.has(connection, request, before)) {
            return new OpenResult.NoSuchPlace<>();
          }
          var rows = OpeningRows.openings(connection, request, before, MOST + 1);
          var names =
              Names.of(connection, rows.stream().map(OpeningRows.OpeningRow::person).toList());
          return new OpenResult.Opened<>(
              new Openings(
                  rows.stream()
                      .limit(MOST)
                      .map(row -> new Opening(row.id(), names.get(row.person()), row.at()))
                      .toList(),
                  rows.size() > MOST));
        });
  }

  /**
   * Asks the gate again at the end, after every wait. Whoever was removed or got another role
   * meanwhile, or whose practice was suspended, sees nothing, and nothing is recorded.
   */
  private <T> T show(PracticeScope scope, SignedIn who, Action action, Transactions.Work<T> work) {
    return LimitedTime.run(
        transactions,
        scope,
        "Showing Requests",
        connection -> {
          var shown = work.run(connection);
          PracticeLock.check(connection, clock, who, action);
          return shown;
        });
  }
}
