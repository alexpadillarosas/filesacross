package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff withdraw or close a Request that wasn't sent, or that was refused (FR-10). The others of
 * the same signature go on, but {@link CloseChoice#NOT_BELIEVED} ends the check of the Patient for
 * all of them.
 */
@ApplicationScoped
public class RequestStops {

  /** The same as in the database. */
  private static final int LONGEST = 200;

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final Clock clock;

  public RequestStops(Transactions transactions, RequestLifecycle lifecycle, Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.clock = clock;
  }

  /**
   * Because the Patient changed their mind. Nobody can open it again.
   *
   * @param shown the status that the page showed
   */
  public StopResult withdraw(PracticeScope scope, SignedIn who, UUID request, Status shown) {
    return stop(scope, who, Action.WITHDRAW_REQUEST, request, shown, null, null);
  }

  /**
   * For a reason of the practice.
   *
   * @param shown as above
   * @param choice or null when nobody chose one
   * @param typed only counts for {@link CloseChoice#OTHER}, or null. When it is refused, it is
   *     written nowhere
   */
  public StopResult close(
      PracticeScope scope,
      SignedIn who,
      UUID request,
      Status shown,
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
      Status shown,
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
          if (!canBeStopped(now.status())) {
            return new StopResult.Sent();
          }
          if (now.status() != shown) {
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
   * Until it was sent, and once it was refused, because the Old Practice can do nothing with it
   * then. What is between needs more (FR-10).
   */
  static boolean canBeStopped(Status status) {
    return status == Status.WAITING_FOR_SIGNATURE
        || status == Status.READY_TO_SEND
        || status == Status.REFUSED;
  }

  /**
   * @param why null unless Staff closed it and said why
   */
  private record Held(Status status, ClosedReason reason, StaffClosing why) {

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
            SELECT status, closed_reason, closed_choice, closed_note FROM transfers.request
            WHERE id = ? FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Held(
                    Known.of(Status.class, answer.getString(1)),
                    Known.of(ClosedReason.class, answer.getString(2)),
                    RequestRows.closing(answer.getString(3), answer.getString(4))))
            : Optional.empty();
      }
    }
  }
}
