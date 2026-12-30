package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.transfers.directory.Changes;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jboss.logging.Logger;

/**
 * What follows from the proposals to replace an address of an Old Practice: it reminds, ends what
 * nobody decided, and writes down what that means for each Request, in every practice alike.
 *
 * <p>Nothing depends on when this runs. Whether something is on hold, or works no more, is asked
 * with every use. Each Request has a transaction of its own in its own practice, so no practice
 * waits for another one.
 */
@ApplicationScoped
public class ChangeWork {

  private static final Logger LOG = Logger.getLogger(ChangeWork.class);

  /** For everything, so that the emails, which use the same thread, never wait long. */
  private static final Duration LONGEST_RUN = Duration.ofSeconds(30);

  /** Which practice it belongs to is the first thing to know about it. */
  private record Noted(UUID request, UUID practice) {}

  private final Transactions transactions;
  private final Changes changes;
  private final RequestLifecycle lifecycle;
  private final Gate gate;
  private final Clock clock;
  private volatile boolean stopping;

  /** Where each list goes on the next time, or null for its beginning. */
  private UUID afterChange;

  private UUID afterRequest;

  public ChangeWork(
      Transactions transactions,
      Changes changes,
      RequestLifecycle lifecycle,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.changes = changes;
    this.lifecycle = lifecycle;
    this.gate = gate;
    this.clock = clock;
  }

  /** The one under way is finished, and no other one begins. */
  public void stop() {
    stopping = true;
  }

  /** What isn't done stays due. */
  public void runDue() {
    var start = clock.instant();
    // At most half of the time, so that the second list always gets its turn.
    afterChange =
        each(
            "A proposed address",
            afterChange,
            start.plus(LONGEST_RUN.dividedBy(2)),
            changes::due,
            Changes.Due::id,
            changes::act);
    afterRequest =
        each(
            "The address of a Request",
            afterRequest,
            start.plus(LONGEST_RUN),
            this::toNote,
            Noted::request,
            this::note);
  }

  /**
   * Part by part, to the end of the list or of the time. One that fails doesn't keep the others
   * back, and also not when there are many of them: those after them have their turn before the
   * list begins again.
   *
   * @param after where the last run stopped, or null for the beginning
   * @return where the next run goes on
   */
  private <T> UUID each(
      String what,
      UUID after,
      Instant end,
      Function<UUID, List<T>> next,
      Function<T, UUID> id,
      Consumer<T> work) {
    var last = after;
    for (var part = next.apply(last); !part.isEmpty(); part = next.apply(last)) {
      for (var one : part) {
        if (stopping || !clock.instant().isBefore(end)) {
          return last;
        }
        last = id.apply(one);
        try {
          work.accept(one);
        } catch (RuntimeException e) {
          LOG.errorf("%s couldn't be looked at: %s", what, ErrorSummary.of(e));
        }
      }
    }
    return null;
  }

  private List<Noted> toNote(UUID after) {
    return run(
        PracticeScope.NONE,
        connection -> {
          try (var question =
              connection.prepareStatement(
                  "SELECT found_id, found_practice_id FROM transfers.find_requests_to_tidy(?, ?)")) {
            question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
            question.setObject(2, after, Types.OTHER);
            try (var answer = question.executeQuery()) {
              var found = new ArrayList<Noted>();
              while (answer.next()) {
                found.add(
                    new Noted(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)));
              }
              return found;
            }
          }
        });
  }

  private void note(Noted one) {
    run(
        PracticeScope.of(one.practice()),
        connection -> {
          PracticeLock.hold(connection);
          if (isAllowed(connection)) {
            lifecycle.noteAddress(connection, one.request());
          }
          return null;
        });
  }

  /** Also for a suspended practice. */
  private boolean isAllowed(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    return gate.decide(worker, Action.NOTE_ADDRESS_CHANGES) == Decision.ALLOWED;
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "The address of a Request", work);
  }
}
