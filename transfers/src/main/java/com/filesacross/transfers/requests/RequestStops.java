package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff withdraw or close a Request until the Record has arrived (FR-10). The others of the same
 * signature go on, but {@link CloseChoice#NOT_BELIEVED} ends the check of the Patient for all of
 * them. Those that were sent keep their links all the same (D-16, open).
 */
@ApplicationScoped
public class RequestStops {

  /** The same as in the database. */
  private static final int LONGEST = 200;

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final EndNotices notices;
  private final Clock clock;

  public RequestStops(
      Transactions transactions, RequestLifecycle lifecycle, EndNotices notices, Clock clock) {
    this.notices = notices;
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.clock = clock;
  }

  /**
   * What the page showed when the person decided.
   *
   * @param since when it got that status
   * @param telling what the Old Practice would hear
   */
  public record Shown(Status status, Instant since, EndNotices.Telling telling) {}

  /** Because the Patient changed their mind. Nobody can open it again. */
  public StopResult withdraw(PracticeScope scope, SignedIn who, UUID request, Shown shown) {
    return stop(scope, who, Action.WITHDRAW_REQUEST, request, shown, null, null);
  }

  /**
   * For a reason of the practice.
   *
   * @param choice or null when nobody chose one
   * @param typed only counts for {@link CloseChoice#OTHER}, or null. When it is refused, it is
   *     written nowhere
   */
  public StopResult close(
      PracticeScope scope,
      SignedIn who,
      UUID request,
      Shown shown,
      CloseChoice choice,
      String typed) {
    var note = choice == CloseChoice.OTHER ? TypedName.clean(typed == null ? "" : typed) : null;
    return stop(
        scope,
        who,
        Action.CLOSE_REQUEST,
        request,
        shown,
        new StaffClosing(choice, note),
        wrong(choice, note));
  }

  private static WrongClosing wrong(CloseChoice choice, String note) {
    if (choice == null) {
      return WrongClosing.CHOICE_MISSING;
    }
    if (note == null) {
      return null;
    }
    if (TypedName.isMissing(note)) {
      return WrongClosing.NOTE_MISSING;
    }
    return note.codePointCount(0, note.length()) > LONGEST ? WrongClosing.NOTE_TOO_LONG : null;
  }

  /**
   * @param why null when it is withdrawn
   */
  private StopResult stop(
      PracticeScope scope,
      SignedIn who,
      Action action,
      UUID request,
      Shown shown,
      StaffClosing why,
      WrongClosing wrong) {
    return LimitedTime.run(
        transactions,
        scope,
        "The end of a Request",
        connection -> {
          PracticeLock.hold(connection, clock, who, action);
          var found = hold(connection, request);
          if (found.isEmpty()) {
            return new StopResult.NotFound();
          }
          var now = found.get();
          if (now.status() == Status.CLOSED) {
            // Again, because the answer was lost, or a colleague did the same.
            return now.isFor(why) ? new StopResult.Done() : new StopResult.Ended();
          }
          if (now.status() == Status.COMPLETE) {
            return new StopResult.Ended();
          }
          if (now.status() == Status.RECEIVED) {
            return new StopResult.Received();
          }
          if (!canBeStopped(now.status(), reasonOf(why))
              || !isAsShown(connection, request, now, shown, why)
              // Otherwise nobody would phone an Old Practice that no email tells.
              || notices.tellingOf(connection, request) != shown.telling()) {
            return new StopResult.ChangedMeanwhile();
          }
          if (wrong != null) {
            return new StopResult.Wrong(wrong);
          }
          var actor = Actor.person(who.person());
          if (why == null) {
            lifecycle.change(connection, actor, request, Status.CLOSED, ClosedReason.WITHDRAWN);
          } else {
            lifecycle.close(connection, actor, request, why);
          }
          return new StopResult.Done();
        });
  }

  /**
   * Until the Record has arrived. The status table says it, and one from the website waits for the
   * check by Staff first. That a Patient can change their mind so long is decided only here (D-80,
   * open).
   *
   * @param status null when only a later release knows it
   */
  static boolean canBeStopped(Status status, ClosedReason reason) {
    return status != null
        && status != Status.NEW_FROM_WEBSITE
        && StatusTable.allows(status, Status.CLOSED, reason);
  }

  private static ClosedReason reasonOf(StaffClosing why) {
    return why == null ? ClosedReason.WITHDRAWN : ClosedReason.CLOSED_BY_STAFF;
  }

  /**
   * Whether the person has read what is so now. After sending, the question is the same whatever
   * the Old Practice does meanwhile, so its answer never stops a withdrawal. But files that arrived
   * would be deleted, and somebody who closes it must know that. And when somebody opened it again
   * since then, an old page doesn't undo that. Once it was refused, the page says that its link has
   * stopped, which isn't so any more when it was sent again.
   */
  private static boolean isAsShown(
      Connection connection, UUID request, Held now, Shown shown, StaffClosing why)
      throws SQLException {
    if (!now.status().isAfterSending()) {
      return now.status() == shown.status() && now.since().equals(shown.since());
    }
    if (shown.status() == Status.REFUSED) {
      return now.status() == Status.REFUSED && now.since().equals(shown.since());
    }
    return (now.status() == shown.status()
            || shown.status().isAfterSending()
                && (why == null || now.status() != Status.BEING_CHECKED))
        && History.turns(connection, request, Status.CLOSED, shown.since()).outOf() == 0;
  }

  /**
   * @param why null unless Staff closed it and said why
   */
  private record Held(Status status, Instant since, ClosedReason reason, StaffClosing why) {

    private boolean isFor(StaffClosing wanted) {
      return wanted == null
          ? reason == ClosedReason.WITHDRAWN
          : reason == ClosedReason.CLOSED_BY_STAFF && wanted.equals(why);
    }
  }

  private static Optional<Held> hold(Connection connection, UUID request) throws SQLException {
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return Optional.empty();
    }
    PackRows.hold(connection, pack.get());
    try (var question =
        connection.prepareStatement(
            """
            SELECT status, closed_reason, closed_choice, closed_note, status_since
            FROM transfers.request WHERE id = ? FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Held(
                    Known.of(Status.class, answer.getString(1)),
                    answer.getObject(5, OffsetDateTime.class).toInstant(),
                    Known.of(ClosedReason.class, answer.getString(2)),
                    RequestRows.closing(answer.getString(3), answer.getString(4))))
            : Optional.empty();
      }
    }
  }
}
