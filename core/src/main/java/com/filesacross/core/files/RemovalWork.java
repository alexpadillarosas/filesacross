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
 *
 * <p>A file that is being released can have a copy in the store of the practice, also one that is
 * still being written. So both stores are emptied. Of a file that the practice has, only the
 * original goes, where it arrived, and only once the store of the practice said that the copy is
 * there. Otherwise a deletion that began before the release, and was late, could take both. One
 * that was blocked before it was given up lies in a third store, and goes from there too.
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

  /**
   * How long the original stays after the release. Longer than any run of a release can own it, and
   * so longer than one that was overtaken can still delete a copy.
   */
  public static final Duration ORIGINAL_KEPT = Duration.ofHours(1);

  /** From then on, somebody must look at it. */
  static final Duration TOO_LONG = Duration.ofHours(24);

  /** In one run for all practices. The rest stays due. */
  static final Duration LONGEST_RUN = Duration.ofMinutes(2);

  private final Transactions transactions;
  private final IncomingFiles files;
  private final UploadStore store;
  private final RecordStore records;
  private final Instance<UploadOwner> owners;
  private final Gate gate;
  private final Clock clock;

  private volatile boolean isStopping;

  public RemovalWork(
      Transactions transactions,
      IncomingFiles files,
      UploadStore store,
      RecordStore records,
      Instance<UploadOwner> owners,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.store = store;
    this.records = records;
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
   * @param cancelled when the stores first said that nothing is left, or null
   * @param isReleased whether the practice has it, so that only the original goes
   * @param tag which object was scanned, or null when none arrived
   */
  private record Removing(
      UUID id,
      UUID storedName,
      String uploadId,
      Instant since,
      Instant cancelled,
      boolean isReleased,
      String tag,
      long size) {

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
      if (file.isReleased() && !isReceived(practice, file)) {
        return true;
      }
      removeCopies(file);
    } catch (TemporarilyUnavailableException e) {
      if (Duration.between(file.since(), asked).compareTo(TOO_LONG) >= 0) {
        LOG.errorf(
            "The file %s should be gone since more than a day: %s", file.id(), ErrorSummary.of(e));
      }
      return true;
    }
    transactions.run(
        practice,
        connection ->
            file.isReleased() ? noteGone(connection, file, asked) : note(connection, file, asked));
    return true;
  }

  /**
   * The copy of a file that the practice has stays. Otherwise both go, and a store that doesn't
   * work never keeps what is in the other one.
   *
   * @throws TemporarilyUnavailableException when one of them doesn't work. Then it isn't over
   */
  private void removeCopies(Removing file) {
    try {
      if (!file.isReleased()) {
        records.remove(file.storedName());
      }
    } finally {
      store.cancel(file.storedName(), file.uploadId());
    }
  }

  /**
   * Whether the practice has the whole copy. Without it, the original is the only one that is left:
   * it stays, and is copied again. The next try, an hour later, looks whether that one is there.
   *
   * <p>Not when the practice has given it up meanwhile. Then both must go, and the copy can be
   * missing because that has begun. One that is given up while it is copied again is deleted all
   * the same: the stores are asked once more after {@link #ONCE_MORE}, and no copy takes so long.
   */
  private boolean isReceived(PracticeScope practice, Removing file) {
    var found = records.find(file.storedName());
    if (found.isPresent() && found.getAsLong() == file.size()) {
      return true;
    }
    // First this, because the copy can take long, or fail.
    var isMissing =
        transactions.run(
            practice,
            connection -> {
              if (!isStillReceived(connection, file)) {
                return false;
              }
              LateAlert.note(connection, LateAlert.Kind.RECORD_MISSING, file.id());
              return true;
            });
    if (!isMissing) {
      return false;
    }
    LOG.errorf("The file %s was released, and its copy isn't there", file.id());
    var copied = records.copy(file.storedName(), file.tag(), file.size());
    if (copied != RecordStore.Copied.YES) {
      LOG.errorf("The file %s couldn't be copied again: %s", file.id(), copied);
    }
    return false;
  }

  private static boolean isStillReceived(Connection connection, Removing file) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM core.incoming_file WHERE id = ? AND state = 'PASSED' FOR SHARE")) {
      question.setObject(1, file.id());
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** Whatever becomes of this try, there is another one later. */
  private Optional<Removing> claim(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.REMOVE_UNSENT_UPLOADS) != Decision.ALLOWED
        || gate.decide(worker, Action.REMOVE_RELEASED_ORIGINALS) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses to remove files");
    }
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET next_try = ? WHERE id = (
              SELECT id FROM core.incoming_file
              WHERE state IN ('REMOVING', 'PASSED') AND next_try <= ?
              ORDER BY next_try, id LIMIT 1 FOR UPDATE SKIP LOCKED)
            RETURNING id, stored_name, coalesce(removing_since, passed_at), cancelled_at, upload_id,
              state = 'PASSED', etag, size\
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
                cancelled == null ? null : cancelled.toInstant(),
                answer.getBoolean(6),
                answer.getString(7),
                answer.getLong(8)));
      }
    }
  }

  /** Once is enough: no part of a file that arrived whole can be on its way any more. */
  private static Void noteGone(Connection connection, Removing file, Instant asked)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET original_gone_at = ?, next_try = NULL
            WHERE id = ? AND state = 'PASSED'\
            """)) {
      change.setObject(1, asked.atOffset(ZoneOffset.UTC));
      change.setObject(2, file.id());
      change.executeUpdate();
    }
    return null;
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
