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
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Removes files that nobody sent in time, and those that were given up, from the store and then
 * from the database. It is repeated until the store says twice that nothing is left: a part or a
 * completion that was on its way the first time can still have made something. It goes on while a
 * practice is suspended.
 */
@ApplicationScoped
public class RemovalWork {

  private static final Logger LOG = Logger.getLogger(RemovalWork.class);

  /**
   * Between the first and the last time that the store is asked. A signature ends after 5 minutes,
   * and a part that began with it needs less than the rest of the hour on almost every connection:
   * 16 MB at about 40 kbit/s. Of a slower one only the rule of the store for unfinished uploads
   * removes what arrives later still.
   */
  static final Duration ONCE_MORE = Duration.ofHours(1);

  /** After a try that failed, or that nobody heard of. */
  static final Duration NEXT_TRY = Duration.ofHours(1);

  /** From then on, somebody must look at it. */
  static final Duration TOO_LONG = Duration.ofHours(24);

  /** In one run for all practices. The rest stays due. */
  static final Duration LONGEST_RUN = Duration.ofMinutes(2);

  private final Transactions transactions;
  private final IncomingFiles files;
  private final UploadStore store;
  private final Instance<UploadOwner> owners;
  private final Gate gate;
  private final Clock clock;

  private volatile boolean isStopping;

  public RemovalWork(
      Transactions transactions,
      IncomingFiles files,
      UploadStore store,
      Instance<UploadOwner> owners,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.store = store;
    this.owners = owners;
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
            PracticeScope.NONE, connection -> Lookups.dueRemovals(connection, clock.instant()));
    if (!due.isEmpty()) {
      decideFirst();
    }
    // First what stands only in the database, so that nothing waits for the store.
    for (var practice : due) {
      try {
        transactions.run(practice, this::giveUpOverdue);
      } catch (RuntimeException e) {
        LOG.errorf("Files that are over couldn't be given up: %s", ErrorSummary.of(e));
      }
    }
    var end = clock.instant().plus(LONGEST_RUN);
    var others = due.size();
    for (var practice : due) {
      var now = clock.instant();
      // Each one gets its part of what is left, so none waits for one with very many files.
      var part = now.plus(Duration.between(now, end).dividedBy(others--));
      try {
        while (!isStopping && clock.instant().isBefore(part) && removeOne(practice)) {
          // the next one
        }
      } catch (RuntimeException e) {
        LOG.errorf("Files of a practice couldn't be removed: %s", ErrorSummary.of(e));
      }
    }
  }

  /** After a server was away for long, the time of a file can be over that still counts. */
  private void decideFirst() {
    for (var owner : owners) {
      try {
        owner.beforeGivingUp();
      } catch (RuntimeException e) {
        // Their time ends them all the same, or a fault would keep them for ever.
        LOG.errorf("Nothing was decided about files that are over: %s", ErrorSummary.of(e));
      }
    }
  }

  private Void giveUpOverdue(Connection connection) throws SQLException {
    PracticeLock.hold(connection);
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.REMOVE_UNSENT_UPLOADS) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses to remove unsent files");
    }
    files.forgetStarts(connection);
    for (var one : files.giveUpOverdue(connection).entrySet()) {
      for (var owner : owners) {
        owner.gaveUp(connection, one.getKey(), one.getValue());
      }
    }
    return null;
  }

  /**
   * @param uploadId or null when none was ever noted
   * @param cancelled when the store first said that nothing is left, or null
   */
  private record Removing(
      UUID id, UUID storedName, String uploadId, Instant since, Instant cancelled) {

    /** Never the ID of the upload. */
    @Override
    public String toString() {
      return "Removing " + id;
    }
  }

  /** False when nothing is due any more. */
  private boolean removeOne(PracticeScope practice) {
    var claimed = transactions.run(practice, this::claim);
    if (claimed.isEmpty()) {
      return false;
    }
    var file = claimed.get();
    var asked = clock.instant();
    try {
      // Outside a transaction, because the store can be slow.
      store.cancel(file.storedName(), file.uploadId());
    } catch (TemporarilyUnavailableException e) {
      if (Duration.between(file.since(), asked).compareTo(TOO_LONG) >= 0) {
        LOG.errorf(
            "The file %s should be gone since more than a day: %s", file.id(), ErrorSummary.of(e));
      }
      return true;
    }
    transactions.run(practice, connection -> note(connection, file, asked));
    return true;
  }

  /** Whatever becomes of this try, there is another one later. */
  private Optional<Removing> claim(Connection connection) throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET next_try = ? WHERE id = (
              SELECT id FROM core.incoming_file WHERE state = 'REMOVING' AND next_try <= ?
              ORDER BY next_try, id LIMIT 1 FOR UPDATE SKIP LOCKED)
            RETURNING id, stored_name, removing_since, cancelled_at, upload_id\
            """)) {
      change.setObject(1, now.plus(NEXT_TRY).atOffset(ZoneOffset.UTC));
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      try (var answer = change.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var cancelled = answer.getObject(4, OffsetDateTime.class);
        return Optional.of(
            new Removing(
                answer.getObject(1, UUID.class),
                answer.getObject(2, UUID.class),
                answer.getString(5),
                answer.getObject(3, OffsetDateTime.class).toInstant(),
                cancelled == null ? null : cancelled.toInstant()));
      }
    }
  }

  private static Void note(Connection connection, Removing file, Instant asked)
      throws SQLException {
    if (file.cancelled() != null && !asked.isBefore(file.cancelled().plus(ONCE_MORE))) {
      try (var change =
          connection.prepareStatement("DELETE FROM core.incoming_file WHERE id = ?")) {
        change.setObject(1, file.id());
        change.executeUpdate();
      }
      return null;
    }
    var first = file.cancelled() == null ? asked : file.cancelled();
    try (var change =
        connection.prepareStatement(
            "UPDATE core.incoming_file SET cancelled_at = ?, next_try = ? WHERE id = ?")) {
      change.setObject(1, first.atOffset(ZoneOffset.UTC));
      change.setObject(2, first.plus(ONCE_MORE).atOffset(ZoneOffset.UTC));
      change.setObject(3, file.id());
      change.executeUpdate();
    }
    return null;
  }
}
