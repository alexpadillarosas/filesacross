package com.filesacross.core.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * The only one that handles files (AD-7). A new one takes three steps, because the store can be
 * slow, can fail, and can do its work without anybody hearing of it:
 *
 * <ol>
 *   <li>{@link #begin} writes down that there may be a file from now on
 *   <li>{@link #store}, outside any transaction, puts it there
 *   <li>{@link #keep} makes it a file that something belongs to, together with that
 * </ol>
 *
 * <p>Whatever never gets to the third step is removed after {@link #UNFINISHED}. From then on, it
 * can't be kept any more: both change the same row, and only one of them finds it as it must be.
 */
@ApplicationScoped
public class FileVault {

  private static final Logger LOG = Logger.getLogger(FileVault.class);

  /** Far longer than the store may take, so none is removed while it is still being put there. */
  static final Duration UNFINISHED = Duration.ofHours(1);

  /** In one run. The rest stays due. */
  private static final int MOST_REMOVED = 100;

  /** After a try to remove one failed. It is longer than that try, so the others come first. */
  private static final Duration NEXT_TRY = Duration.ofHours(1);

  /** So often at most the store is asked for a file that isn't what it was. */
  private static final Duration LOOK_AGAIN = Duration.ofMinutes(1);

  /** The last try to send an email comes long before. */
  private static final Duration NEWS = Duration.ofDays(1);

  /** A file that isn't kept yet. */
  public record NewFile(UUID id, Place place, UUID name, byte[] content) {}

  /** The same for one that is copied from another store, and never comes through this server. */
  public record NewCopy(UUID id, UUID name) {}

  /** What a kept file must be. */
  public record KeptFile(UUID id, Place place, UUID name, byte[] hash, int size) {}

  private final Transactions transactions;
  private final FileStore store;
  private final Outbox outbox;
  private final Gate gate;
  private final Clock clock;

  public FileVault(
      Transactions transactions, FileStore store, Outbox outbox, Gate gate, Clock clock) {
    this.transactions = transactions;
    this.store = store;
    this.outbox = outbox;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * The first step. Nothing when too many for the same subject were begun and not kept.
   *
   * @param subject what it belongs to, which the caller holds, so that the limit is exact
   */
  public Optional<NewFile> begin(
      Connection connection, FilePurpose purpose, UUID subject, byte[] content)
      throws SQLException {
    return beginCopy(connection, purpose, subject, hash(content), content.length)
        .map(copy -> new NewFile(copy.id(), purpose.place(), copy.name(), content));
  }

  /** The same for a file that {@link Scans} stores. */
  Optional<NewCopy> beginCopy(
      Connection connection, FilePurpose purpose, UUID subject, byte[] hash, int size)
      throws SQLException {
    if (!canBegin(connection, subject)) {
      return Optional.empty();
    }
    var now = clock.instant();
    // The name in the store is only by chance, and says nothing about when.
    var file = new NewCopy(Ids.next(now), UUID.randomUUID());
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.stored_file (id, purpose, subject_id, stored_name, hash, size, made_at,
              delete_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, file.id());
      change.setString(2, purpose.name());
      change.setObject(3, subject);
      change.setObject(4, file.name());
      change.setBytes(5, hash);
      change.setInt(6, size);
      change.setObject(7, now.atOffset(ZoneOffset.UTC));
      change.setObject(8, now.plus(UNFINISHED).atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    return Optional.of(file);
  }

  /**
   * Whether another one can be begun, for whoever asks before the work of making it. {@link #begin}
   * asks again.
   */
  public boolean canBegin(Connection connection, UUID subject) throws SQLException {
    return unfinished(connection, subject)
        < SettingValues.count(connection, Setting.UNFINISHED_FILES);
  }

  private static int unfinished(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT count(*) FROM core.stored_file WHERE subject_id = ? AND state <> 'STORED'")) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  /**
   * The second step, outside any transaction.
   *
   * @throws TemporarilyUnavailableException when nobody can say that it is there
   */
  public void store(NewFile file) {
    store.add(file.place(), file.name(), file.content());
  }

  /** The third step. False when that comes too late, and then the caller must undo everything. */
  public boolean keep(Connection connection, NewFile file) throws SQLException {
    return keep(connection, file.id());
  }

  /** The same for a file that {@link Scans} stored. */
  public boolean keep(Connection connection, NewCopy file) throws SQLException {
    return keep(connection, file.id());
  }

  private boolean keep(Connection connection, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.stored_file SET state = 'STORED', delete_at = NULL
            WHERE id = ? AND state = 'STORING' AND delete_at > ?\
            """)) {
      change.setObject(1, file);
      change.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
      return change.executeUpdate() == 1;
    }
  }

  /** Nothing for one that isn't kept, or isn't of this practice. */
  public static Optional<KeptFile> find(Connection connection, UUID file) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT purpose, stored_name, hash, size FROM core.stored_file
            WHERE id = ? AND state = 'STORED'\
            """)) {
      question.setObject(1, file);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new KeptFile(
                    file,
                    FilePurpose.valueOf(answer.getString(1)).place(),
                    answer.getObject(2, UUID.class),
                    answer.getBytes(3),
                    answer.getInt(4)))
            : Optional.empty();
      }
    }
  }

  /**
   * Whether the store should be asked for this file now. While it is known to be another one, only
   * once a minute, however many ask, because the store has few places for all practices together.
   */
  public boolean mayRead(Connection connection, KeptFile file) throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            "UPDATE core.stored_file SET looked_at = ? WHERE id = ? AND looked_at <= ?")) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, file.id());
      change.setObject(3, now.minus(LOOK_AGAIN).atOffset(ZoneOffset.UTC));
      if (change.executeUpdate() == 1) {
        return true;
      }
    }
    try (var question =
        connection.prepareStatement(
            "SELECT looked_at IS NULL FROM core.stored_file WHERE id = ?")) {
      question.setObject(1, file.id());
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  /**
   * The content, outside any transaction. Nothing when the store has something else than what was
   * kept, or nothing at all. The caller then says so with {@link #noteChanged}, or else {@link
   * #noteFits}.
   *
   * @throws TemporarilyUnavailableException when nobody knows
   */
  public Optional<byte[]> read(KeptFile file) {
    return store
        .read(file.place(), file.name(), file.size())
        .filter(content -> MessageDigest.isEqual(file.hash(), hash(content)));
  }

  /**
   * The store has something else than what was kept. The Super Admin gets an email with the ID of
   * the file and nothing about whom it concerns. When that one could never be sent, there is
   * another one the next time, but never two that were sent or wait.
   *
   * @return false when that was known already
   */
  public boolean noteChanged(Connection connection, KeptFile file) throws SQLException {
    var now = clock.instant();
    var isNews = !isKnownAsChanged(connection, file);
    if (isNews) {
      try (var change =
          connection.prepareStatement(
              "UPDATE core.stored_file SET changed_at = ?, looked_at = ? WHERE id = ?")) {
        change.setObject(1, now.atOffset(ZoneOffset.UTC));
        change.setObject(2, now.atOffset(ZoneOffset.UTC));
        change.setObject(3, file.id());
        change.executeUpdate();
      }
      // Also for when the email never arrives.
      LOG.error("A stored file isn't what it was");
    } else if (Outbox.isWaitingOrSent(connection, Subject.changedFile(file.id()))) {
      return false;
    }
    // One that failed, or of an earlier time, after which the file was right again.
    Outbox.remove(connection, Subject.changedFile(file.id()));
    outbox.addWithoutAddress(
        connection,
        Subject.changedFile(file.id()),
        Wordings.letter(
            connection, Template.FILE_CHANGED, Map.of(Field.FILE, file.id().toString())),
        now.plus(NEWS));
    return isNews;
  }

  /**
   * Whether somebody noticed that the store has something else, and nobody saw since that it is
   * right again. It holds the file, so that of several who notice it at once only one tells
   * anybody.
   */
  public static boolean isKnownAsChanged(Connection connection, KeptFile file) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT changed_at IS NOT NULL FROM core.stored_file WHERE id = ? FOR UPDATE")) {
      question.setObject(1, file.id());
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /** Somebody may have put the right one back. If it changes again, that is news again. */
  public void noteFits(Connection connection, KeptFile file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.stored_file SET changed_at = NULL, looked_at = NULL
            WHERE id = ? AND changed_at IS NOT NULL\
            """)) {
      change.setObject(1, file.id());
      change.executeUpdate();
    }
  }

  /** A lock that lasts longer than this needs nothing yet. So a store can fail for some days. */
  public static final Duration LOCK_AGAIN = Duration.ofDays(28);

  /**
   * Makes sure that nobody can remove a kept file for the next weeks, whoever asks the store. It is
   * safe to repeat. The end in the database is never later than the true one.
   *
   * @throws TemporarilyUnavailableException when the store doesn't say that it worked
   */
  public void lock(PracticeScope scope, UUID id) {
    var file = transactions.run(scope, connection -> find(connection, id));
    if (file.isEmpty()) {
      return;
    }
    var until = clock.instant().plus(FileStore.LOCKED);
    store.lock(file.get().place(), file.get().name());
    transactions.run(scope, connection -> noteLock(connection, id, until));
  }

  private static Void noteLock(Connection connection, UUID file, Instant until)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.stored_file SET locked_until = greatest(locked_until, ?)
            WHERE id = ? AND state = 'STORED'\
            """)) {
      change.setObject(1, until.atOffset(ZoneOffset.UTC));
      change.setObject(2, file);
      change.executeUpdate();
      return null;
    }
  }

  /** What there is for one subject. */
  public enum Files {
    NONE,
    /** Only what was begun and never kept. The clean-up removes it. */
    UNFINISHED,
    KEPT
  }

  /** Before the subject is deleted for good (AD-6). A file never goes with it. */
  public static Files of(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT CASE WHEN bool_or(state = 'STORED') THEN 'KEPT' WHEN count(*) > 0 THEN 'UNFINISHED'
              ELSE 'NONE' END
            FROM core.stored_file WHERE subject_id = ?\
            """)) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        answer.next();
        return Files.valueOf(answer.getString(1));
      }
    }
  }

  /**
   * For the clean-up: removes what was begun and never kept. It is safe to repeat, and a file goes
   * before its row, so that none is forgotten.
   *
   * @param end from then on, no other one is begun
   */
  public void removeUnfinished(PracticeScope scope, Instant end) {
    if (!clock.instant().isBefore(end)) {
      return;
    }
    for (var file : transactions.run(scope, this::giveUp)) {
      if (!clock.instant().isBefore(end)) {
        return;
      }
      try {
        store.remove(file.place(), file.name());
      } catch (RuntimeException e) {
        // One that never works doesn't stop the others, also not in the next runs.
        LOG.warnf("File %s could not be removed: %s", file.id(), ErrorSummary.of(e));
        transactions.run(scope, connection -> tryLater(connection, file.id()));
        continue;
      }
      transactions.run(scope, connection -> forget(connection, file.id()));
    }
  }

  private record Unfinished(UUID id, Place place, UUID name) {}

  /**
   * From here on nobody can keep them. Skips one that somebody keeps at this moment. The one that
   * waits longest comes first, so that those that can't be removed don't hold up the others.
   */
  private List<Unfinished> giveUp(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.REMOVE_UNFINISHED_FILES) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses the clean-up of files");
    }
    try (var change =
        connection.prepareStatement(
            """
            WITH due AS (
              UPDATE core.stored_file SET state = 'REMOVING' WHERE id IN (
                SELECT id FROM core.stored_file WHERE state <> 'STORED' AND delete_at <= ?
                ORDER BY delete_at LIMIT ? FOR UPDATE SKIP LOCKED)
              RETURNING id, purpose, stored_name, delete_at)
            SELECT id, purpose, stored_name FROM due ORDER BY delete_at\
            """)) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setInt(2, MOST_REMOVED);
      try (var answer = change.executeQuery()) {
        var files = new ArrayList<Unfinished>();
        while (answer.next()) {
          files.add(
              new Unfinished(
                  answer.getObject(1, UUID.class),
                  FilePurpose.valueOf(answer.getString(2)).place(),
                  answer.getObject(3, UUID.class)));
        }
        return files;
      }
    }
  }

  private Void tryLater(Connection connection, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.stored_file SET delete_at = ? WHERE id = ? AND state = 'REMOVING'")) {
      change.setObject(1, clock.instant().plus(NEXT_TRY).atOffset(ZoneOffset.UTC));
      change.setObject(2, file);
      change.executeUpdate();
      return null;
    }
  }

  private static Void forget(Connection connection, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.stored_file WHERE id = ? AND state = 'REMOVING'")) {
      change.setObject(1, file);
      change.executeUpdate();
      return null;
    }
  }

  private static byte[] hash(byte[] content) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(content);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }
}
