package com.filesacross.core.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * What becomes of files after somebody blocked them. Each is moved at once to a store that nobody
 * can read, so that links which were given out just before find nothing any more. When its days are
 * over, it is given up, and {@link RemovalWork} deletes it from every store. Both go on while the
 * practice is suspended, and both are repeated until they worked.
 *
 * <p>That nobody gets a new link doesn't depend on any of this: a file is blocked as soon as its
 * state says so.
 */
@ApplicationScoped
public class BlockedFiles {

  private static final Logger LOG = Logger.getLogger(BlockedFiles.class);

  /** After a try that failed, or that nobody heard of. */
  static final Duration NEXT_TRY = Duration.ofMinutes(1);

  /** The same once it has failed for this long. */
  static final Duration LATER_TRY = Duration.ofMinutes(10);

  /** From then on, somebody must look at it. */
  static final Duration TOO_LONG = Duration.ofMinutes(15);

  /** In one run for all practices. The rest stays due. */
  static final Duration LONGEST_RUN = Duration.ofMinutes(2);

  private final Transactions transactions;
  private final RecordStore records;
  private final Instance<UploadOwner> owners;
  private final LateAlert alerts;
  private final Gate gate;
  private final Clock clock;

  private volatile boolean isStopping;

  public BlockedFiles(
      Transactions transactions,
      RecordStore records,
      Instance<UploadOwner> owners,
      LateAlert alerts,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.records = records;
    this.owners = owners;
    this.alerts = alerts;
    this.gate = gate;
    this.clock = clock;
  }

  /** The one that runs is finished, and no other one is begun. */
  public void stop() {
    isStopping = true;
  }

  public void runDue() {
    var due =
        transactions.run(
            PracticeScope.NONE, connection -> Lookups.dueBlockedFiles(connection, clock.instant()));
    // First what stands only in the database, so that nothing waits for the store.
    for (var practice : due) {
      try {
        transactions.run(practice, this::end);
      } catch (RuntimeException e) {
        LOG.errorf("Blocked files that are over couldn't be given up: %s", ErrorSummary.of(e));
      }
    }
    var end = clock.instant().plus(LONGEST_RUN);
    for (var practice : due) {
      try {
        while (!isStopping && clock.instant().isBefore(end) && moveOne(practice)) {
          // the next one
        }
      } catch (TemporarilyUnavailableException e) {
        // The others would only find out the same. This one comes after them the next time.
        LOG.errorf("A blocked file couldn't be moved: %s", ErrorSummary.of(e));
        break;
      } catch (RuntimeException e) {
        LOG.errorf("Blocked files of a practice couldn't be moved: %s", ErrorSummary.of(e));
      }
    }
    alert();
  }

  private Void end(Connection connection) throws SQLException {
    PracticeLock.hold(connection);
    askTheGate(connection);
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    var ended = new TreeMap<UUID, List<UUID>>();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = 'REMOVING', removing_since = ?, next_try = ?,
              move_next_try = NULL
            WHERE id IN (SELECT id FROM core.incoming_file
              WHERE state = 'LOCKED' AND delete_at <= ? ORDER BY id FOR UPDATE)
            RETURNING subject_id, id\
            """)) {
      change.setObject(1, now);
      change.setObject(2, now);
      change.setObject(3, now);
      try (var answer = change.executeQuery()) {
        while (answer.next()) {
          ended
              .computeIfAbsent(answer.getObject(1, UUID.class), _ -> new ArrayList<>())
              .add(answer.getObject(2, UUID.class));
        }
      }
    }
    for (var one : ended.entrySet()) {
      for (var owner : owners) {
        owner.endedBlocked(connection, one.getKey(), one.getValue());
      }
    }
    return null;
  }

  private record Moving(UUID id, UUID storedName) {

    /** Nothing of the store. */
    @Override
    public String toString() {
      return "Moving " + id;
    }
  }

  /** False when nothing is due any more. */
  private boolean moveOne(PracticeScope practice) {
    var claimed = transactions.run(practice, this::claim);
    if (claimed.isEmpty()) {
      return false;
    }
    // Outside a transaction, because the store can be slow.
    records.lock(claimed.get().storedName());
    transactions.run(practice, connection -> noteMoved(connection, claimed.get()));
    return true;
  }

  /** Whatever becomes of this try, there is another one later. */
  private Optional<Moving> claim(Connection connection) throws SQLException {
    askTheGate(connection);
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file
            SET move_next_try = CASE WHEN locked_at <= ? THEN ?::timestamptz ELSE ? END
            WHERE id = (SELECT id FROM core.incoming_file
              WHERE state = 'LOCKED' AND move_next_try <= ?
              ORDER BY move_next_try, id LIMIT 1 FOR UPDATE SKIP LOCKED)
            RETURNING id, stored_name\
            """)) {
      change.setObject(1, now.minus(LATER_TRY).atOffset(ZoneOffset.UTC));
      change.setObject(2, now.plus(LATER_TRY).atOffset(ZoneOffset.UTC));
      change.setObject(3, now.plus(NEXT_TRY).atOffset(ZoneOffset.UTC));
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      try (var answer = change.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Moving(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)))
            : Optional.empty();
      }
    }
  }

  /** Nothing when its days ended meanwhile. Then it is deleted from every store. */
  private Void noteMoved(Connection connection, Moving file) throws SQLException {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET moved_at = ?, move_next_try = NULL,
              original_gone_at = coalesce(original_gone_at, ?)
            WHERE id = ? AND state = 'LOCKED' AND moved_at IS NULL\
            """)) {
      change.setObject(1, now);
      change.setObject(2, now);
      change.setObject(3, file.id());
      change.executeUpdate();
    }
    return null;
  }

  private void askTheGate(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.MOVE_AND_DELETE_BLOCKED_FILES) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses to move and delete blocked files");
    }
  }

  private void alert() {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var late = Lookups.lateMoves(connection, clock.instant().minus(TOO_LONG));
          if (late > 0) {
            alerts.send(connection, LateAlert.Kind.LOCK_LATE, late);
          }
          return null;
        });
  }
}
