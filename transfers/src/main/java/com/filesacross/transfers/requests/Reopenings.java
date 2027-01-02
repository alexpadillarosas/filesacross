package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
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
 * Staff open a Request again that closed too early (FR-23). It goes back to the step before it was
 * sent, and nothing leaves. Its old link stays dead, whatever happens next: only "Send" makes
 * another one. All of it is asked again under the locks: practice, pack, Request.
 */
@ApplicationScoped
public class Reopenings {

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final Clock clock;

  public Reopenings(Transactions transactions, RequestLifecycle lifecycle, Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.clock = clock;
  }

  /**
   * Pressed twice, or by two people, it counts once. The entry of the Directory isn't held, because
   * its address is only used when somebody sends the Request.
   *
   * @param since when the Request closed, as the page showed it. So nobody opens one whose later
   *     end they haven't seen, or hears that they did
   */
  public ReopenResult reopen(PracticeScope scope, SignedIn who, UUID request, Instant since) {
    return LimitedTime.run(
        transactions,
        scope,
        "Opening a Request again",
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.REOPEN_REQUEST);
          var found = hold(connection, request);
          // The time of the session can have ended in the wait.
          PracticeLock.check(connection, clock, who, Action.REOPEN_REQUEST);
          if (found.isEmpty()) {
            return new ReopenResult.NotFound();
          }
          if (found.get().status() != Status.CLOSED) {
            // Again, because the answer was lost, or a colleague did it. It can have been sent
            // meanwhile, but the end that the page showed must be the last one. It counts too.
            var turns = History.turns(connection, request, Status.CLOSED, since);
            return turns.outOf() > 0 && turns.into() <= 1
                ? new ReopenResult.Done()
                : new ReopenResult.ChangedMeanwhile();
          }
          if (!found.get().since().equals(since)) {
            return new ReopenResult.ChangedMeanwhile();
          }
          return switch (Reopening.of(connection, request, clock.instant()).orElseThrow()) {
            case Reopening.Refused(var why, _, _) -> new ReopenResult.Refused(why);
            case Reopening.Possible(var to, _) -> {
              lifecycle.change(connection, Actor.person(who.person()), request, to, null);
              yield new ReopenResult.Done();
            }
          };
        });
  }

  /**
   * @param status null when only a later release knows it
   */
  private record Held(Status status, Instant since) {}

  private static Optional<Held> hold(Connection connection, UUID request) throws SQLException {
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return Optional.empty();
    }
    PackRows.hold(connection, pack.get());
    try (var question =
        connection.prepareStatement(
            """
            SELECT status, status_since FROM transfers.request
            WHERE id = ? FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Held(
                    Known.of(Status.class, answer.getString(1)),
                    answer.getObject(2, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }
}
