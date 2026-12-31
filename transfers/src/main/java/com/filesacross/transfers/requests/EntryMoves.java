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
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Moves Requests to the entry of the Directory that stays, after the Super Admin said that theirs
 * is the same Old Practice. It looks for them each time and keeps no list, so it also finds one
 * that was prepared in the moment of the decision, and goes on where it stopped.
 *
 * <p>Nothing depends on when this runs: until then, nothing is sent to the entry that was merged.
 * Each SigningPack has a transaction of its own in its own practice, so no practice waits for
 * another one, and one that fails keeps none of the others back.
 */
@ApplicationScoped
public class EntryMoves {

  private static final Logger LOG = Logger.getLogger(EntryMoves.class);

  /** So that the emails, which use the same thread, never wait long. */
  private static final Duration LONGEST_RUN = Duration.ofSeconds(30);

  /** After it failed. So one that never works fills no log, and holds nothing else back. */
  private static final Duration NEXT_TRY = Duration.ofMinutes(10);

  private record Move(UUID pack, UUID from, UUID to) {}

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final Gate gate;
  private final Clock clock;
  private volatile boolean stopping;

  /**
   * The SigningPacks whose move failed, and when each is tried again. Only here: after a new start,
   * each is tried at once.
   */
  private final Map<UUID, Instant> waiting = new HashMap<>();

  /** The last practice of the run before when it had no more time, or null. */
  private UUID after;

  public EntryMoves(Transactions transactions, RequestLifecycle lifecycle, Gate gate, Clock clock) {
    this.transactions = transactions;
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
    var begin = clock.instant();
    waiting.values().removeIf(next -> !next.isAfter(begin));
    var end = begin.plus(LONGEST_RUN);
    for (var part = practices(after); !part.isEmpty(); part = practices(after)) {
      for (var practice : part) {
        if (mustEnd(end)) {
          return;
        }
        after = practice;
        moveAll(practice, end);
      }
    }
    after = null;
  }

  private boolean mustEnd(Instant end) {
    return stopping || !clock.instant().isBefore(end);
  }

  private void moveAll(UUID practice, Instant end) {
    var scope = PracticeScope.of(practice);
    try {
      for (var move : run(scope, EntryMoves::moves)) {
        if (mustEnd(end)) {
          return;
        }
        if (waiting.containsKey(move.pack())) {
          continue;
        }
        try {
          run(scope, connection -> act(connection, move));
        } catch (RuntimeException e) {
          waiting.put(move.pack(), clock.instant().plus(NEXT_TRY));
          LOG.errorf("The Requests of a form couldn't be moved: %s", ErrorSummary.of(e));
        }
      }
    } catch (RuntimeException e) {
      LOG.errorf("The Requests of a practice couldn't be moved: %s", ErrorSummary.of(e));
    }
  }

  private Void act(Connection connection, Move move) throws SQLException {
    PracticeLock.hold(connection);
    // Also for a suspended practice.
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.MOVE_REQUESTS_OF_ENTRY) == Decision.ALLOWED) {
      Addresses.holdAll(connection, List.of(move.from(), move.to()));
      lifecycle.moveTo(connection, move.pack(), move.from(), move.to());
    }
    return null;
  }

  private List<UUID> practices(UUID last) {
    return run(
        PracticeScope.NONE,
        connection -> {
          try (var question =
              connection.prepareStatement(
                  "SELECT found_practice_id FROM transfers.find_practices_to_move(?)")) {
            question.setObject(1, last, Types.OTHER);
            try (var answer = question.executeQuery()) {
              var found = new ArrayList<UUID>();
              while (answer.next()) {
                found.add(answer.getObject(1, UUID.class));
              }
              return found;
            }
          }
        });
  }

  /** Also those that must stay where they are for now. Nothing happens to them. */
  private static List<Move> moves(Connection connection) throws SQLException {
    try (var question =
            connection.prepareStatement(
                """
                SELECT DISTINCT r.pack_id, r.entry_id, d.same_as
                FROM transfers.request r JOIN transfers.directory_entry d ON d.id = r.entry_id
                WHERE d.same_as IS NOT NULL AND num_nonnulls(r.sent_to, r.sending_at) = 0
                ORDER BY r.pack_id\
                """);
        var answer = question.executeQuery()) {
      var found = new ArrayList<Move>();
      while (answer.next()) {
        found.add(
            new Move(
                answer.getObject(1, UUID.class),
                answer.getObject(2, UUID.class),
                answer.getObject(3, UUID.class)));
      }
      return found;
    }
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "The move of Requests", work);
  }
}
