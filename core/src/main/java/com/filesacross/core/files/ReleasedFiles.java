package com.filesacross.core.files;

import com.filesacross.core.files.RecordStore.Copied;
import com.filesacross.core.files.RecordStore.Link;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Gives the files of one subject to the practice: first they are copied to the store of its
 * Records, and then all of them are released in one transaction. Whoever calls this decides whether
 * that may be, and asks it twice.
 */
@ApplicationScoped
public class ReleasedFiles {

  private final RecordStore store;
  private final IncomingFiles files;

  public ReleasedFiles(RecordStore store, IncomingFiles files) {
    this.store = store;
    this.files = files;
  }

  /**
   * One file that passed every check.
   *
   * @param tag which object was scanned
   */
  public record Ready(UUID id, UUID storedName, String tag, long size) {

    /** Nothing of the store. */
    @Override
    public String toString() {
      return "Ready " + id;
    }
  }

  /**
   * All files of a subject, in the order of their IDs. They are held until the end of the
   * transaction. None at all while one of them still waits for something.
   */
  public static List<Ready> ready(Connection connection, UUID subject) throws SQLException {
    var found = new ArrayList<Ready>();
    var isReady = true;
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, stored_name, etag, size, state FROM core.incoming_file
            WHERE subject_id = ? ORDER BY id FOR UPDATE\
            """)) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          switch (IncomingState.valueOf(answer.getString(5))) {
            case CLEARED ->
                found.add(
                    new Ready(
                        answer.getObject(1, UUID.class),
                        answer.getObject(2, UUID.class),
                        answer.getString(3),
                        answer.getLong(4)));
            case REMOVING -> {
              // It isn't part of what was sent any more.
            }
            case UPLOADING, SCANNING, CHECKING, NEEDS_CONFIRMATION, PASSED, LOCKED ->
                isReady = false;
          }
        }
      }
    }
    return isReady ? found : List.of();
  }

  /** Those of a subject that the practice has, in the order of their IDs. */
  public static List<UUID> of(Connection connection, UUID subject) throws SQLException {
    return uuids(
        connection,
        "SELECT id FROM core.incoming_file WHERE subject_id = ? AND state = 'PASSED' ORDER BY id",
        subject);
  }

  private static List<UUID> uuids(Connection connection, String sql, UUID subject)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<UUID>();
        while (answer.next()) {
          found.add(answer.getObject(1, UUID.class));
        }
        return found;
      }
    }
  }

  /**
   * One file that the practice has.
   *
   * @param name as its sender wrote it. It can name a private person, so it is in no address,
   *     email, History or log
   * @param number its place among those that were released together. It stays the same when another
   *     one of them is deleted
   * @param compared or null, when a later release wrote something that this one doesn't know
   * @param isBlocked whether a virus was found in it since then. Nobody gets such a file any more
   * @param firstDownloadedAt when somebody got a link to it for the first time, or null
   */
  public record Received(
      UUID id,
      UUID storedName,
      String name,
      long size,
      int number,
      Compared compared,
      boolean isBlocked,
      Instant firstDownloadedAt) {

    /** Neither its name nor anything of the store. */
    @Override
    public String toString() {
      return "Received " + id;
    }
  }

  private static final String RECEIVED =
      """
      SELECT id, stored_name, name, size, number, compared, virus_found_at IS NOT NULL,
        first_downloaded_at
      FROM core.incoming_file WHERE subject_id = ? AND state = 'PASSED'\
      """;

  /** Those of a subject that the practice has, in the order of their numbers. */
  public static List<Received> received(Connection connection, UUID subject) throws SQLException {
    try (var question = connection.prepareStatement(RECEIVED + " ORDER BY number")) {
      question.setObject(1, subject);
      return received(question);
    }
  }

  /** One of them, and nothing when it isn't of this subject. */
  public static Optional<Received> received(Connection connection, UUID subject, UUID file)
      throws SQLException {
    return received(connection, subject, file, "");
  }

  /** The same, and it stays as it is until the end of the transaction. */
  public static Optional<Received> hold(Connection connection, UUID subject, UUID file)
      throws SQLException {
    return received(connection, subject, file, " FOR NO KEY UPDATE");
  }

  private static Optional<Received> received(
      Connection connection, UUID subject, UUID file, String held) throws SQLException {
    try (var question = connection.prepareStatement(RECEIVED + " AND id = ?" + held)) {
      question.setObject(1, subject);
      question.setObject(2, file);
      return received(question).stream().findFirst();
    }
  }

  private static List<Received> received(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      var found = new ArrayList<Received>();
      while (answer.next()) {
        var first = answer.getObject(8, OffsetDateTime.class);
        found.add(
            new Received(
                answer.getObject(1, UUID.class),
                answer.getObject(2, UUID.class),
                answer.getString(3),
                answer.getLong(4),
                answer.getInt(5),
                compared(answer.getString(6)),
                answer.getBoolean(7),
                first == null ? null : first.toInstant()));
      }
      return found;
    }
  }

  /**
   * SQL: whether the practice has one of a subject that somebody can open. Nobody gets one in which
   * a virus was found since.
   *
   * @param subject as SQL
   */
  public static String hasOneToOpen(String subject) {
    return """
    EXISTS (SELECT FROM core.incoming_file f
      WHERE f.subject_id = %s AND f.state = 'PASSED' AND f.virus_found_at IS NULL)\
    """
        .formatted(subject);
  }

  /**
   * SQL: how many of those that the practice has of a subject nobody gets, because a virus was
   * found in them since.
   *
   * @param subject as SQL
   * @param after as SQL: only those in which it was found later than this, or all when it is null
   */
  public static String countBlocked(String subject, String after) {
    return """
    (SELECT count(*) FROM core.incoming_file f
      WHERE f.subject_id = %s AND f.state = 'PASSED'
        AND f.virus_found_at > coalesce((%s), '-infinity'))\
    """
        .formatted(subject, after);
  }

  /** Only a hint, so one file with an unknown one never keeps anybody from the others. */
  private static Compared compared(String stored) {
    return Arrays.stream(Compared.values())
        .filter(one -> one.name().equals(stored))
        .findFirst()
        .orElse(null);
  }

  /** One of {@link #received}. Outside a transaction. Nothing when its store has none. */
  public Optional<Link> link(Received file, SavedAs savedAs) {
    return store.link(file.storedName(), file.size(), savedAs);
  }

  /**
   * Somebody gets a link to it now. Whoever calls this holds it with {@link #hold}.
   *
   * @return when that was so for the first time
   */
  public static Instant noteDownload(Connection connection, Received file, Instant now)
      throws SQLException {
    if (file.firstDownloadedAt() != null) {
      return file.firstDownloadedAt();
    }
    try (var change =
        connection.prepareStatement(
            "UPDATE core.incoming_file SET first_downloaded_at = ? WHERE id = ?")) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, file.id());
      change.executeUpdate();
    }
    return now;
  }

  /** What one copy can take at most. */
  public Duration longestCopy() {
    return store.longest();
  }

  /** Outside a transaction. */
  public Copied copy(Ready file) {
    return store.copy(file.storedName(), file.tag(), file.size());
  }

  /** The names in the store of everything of a subject that the practice never had. */
  public static List<UUID> notReleased(Connection connection, UUID subject) throws SQLException {
    return uuids(
        connection,
        """
        SELECT stored_name FROM core.incoming_file
        WHERE subject_id = ? AND state NOT IN ('PASSED', 'LOCKED') ORDER BY id\
        """,
        subject);
  }

  /** One of {@link #notReleased}. Outside a transaction. */
  public void removeCopy(UUID storedName) {
    store.remove(storedName);
  }

  /**
   * Where it arrived, it isn't the file any more that was scanned. Nobody can use it, and the Super
   * Admin hears of it. Whoever calls this holds what its subject depends on.
   *
   * @return false when nobody wants it any more, or it was given up meanwhile. Then it can be gone
   *     because that is right, and nothing happens
   */
  public boolean refuse(Connection connection, Ready file) throws SQLException {
    var found = ArrivedFile.hold(connection, file.id());
    if (found.isEmpty()
        || found.get().state() != IncomingState.CLEARED
        || !file.tag().equals(found.get().tag())) {
      return false;
    }
    LateAlert.note(connection, LateAlert.Kind.FILE_EXCHANGED, file.id());
    files.refuse(connection, found.get(), RefusedWhy.NOT_SCANNABLE, null);
    return true;
  }

  /**
   * From now on the practice has these, and {@link RemovalWork} removes the originals later. They
   * are what {@link #ready} says in this transaction, and what was copied. Each gets its number, in
   * the order in which their sender added them.
   *
   * @param end when they have been there for long enough. Nothing here acts on it: whoever calls
   *     this warns first, and then calls {@link #remove}
   */
  public static void release(Connection connection, List<Ready> files, Instant now, Instant end)
      throws SQLException {
    var together = files.stream().map(Ready::id).toArray();
    for (var file : files) {
      try (var change =
          connection.prepareStatement(
              """
              UPDATE core.incoming_file f SET state = 'PASSED', passed_at = ?, next_try = ?,
                delete_at = ?, number = (SELECT count(*) FROM core.incoming_file o
                  WHERE o.id = ANY (?) AND (o.started_at, o.id) <= (f.started_at, f.id))
              WHERE id = ? AND state = 'CLEARED' AND stored_name = ? AND etag = ? AND size = ?\
              """)) {
        change.setObject(1, now.atOffset(ZoneOffset.UTC));
        change.setObject(2, now.plus(RemovalWork.ORIGINAL_KEPT).atOffset(ZoneOffset.UTC));
        change.setObject(3, end.atOffset(ZoneOffset.UTC));
        change.setArray(4, connection.createArrayOf("uuid", together));
        change.setObject(5, file.id());
        change.setObject(6, file.storedName());
        change.setString(7, file.tag());
        change.setLong(8, file.size());
        if (change.executeUpdate() != 1) {
          throw new IllegalStateException("A file isn't the one that was copied: " + file.id());
        }
      }
    }
  }

  /**
   * One file that the practice has, without its name.
   *
   * @param number as in {@link Received}, and so is the next one
   * @param wasDownloaded whether somebody ever got a link to it
   */
  public record Held(UUID id, UUID subject, int number, boolean isBlocked, boolean wasDownloaded) {}

  /**
   * All that the practice has of these subjects, in the order of their IDs. They stay as they are
   * until the end of the transaction.
   */
  public static List<Held> holdAll(Connection connection, Collection<UUID> subjects)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, subject_id, number, virus_found_at IS NOT NULL,
              first_downloaded_at IS NOT NULL
            FROM core.incoming_file WHERE subject_id = ANY (?) AND state = 'PASSED'
            ORDER BY id FOR NO KEY UPDATE\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", subjects.toArray()));
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Held>();
        while (answer.next()) {
          found.add(
              new Held(
                  answer.getObject(1, UUID.class),
                  answer.getObject(2, UUID.class),
                  answer.getInt(3),
                  answer.getBoolean(4),
                  answer.getBoolean(5)));
        }
        return found;
      }
    }
  }

  /**
   * From the end of the transaction on, nobody of the practice gets these any more. {@link
   * RemovalWork} then deletes every copy, and goes on until there is none. That can't be undone,
   * and the trigger "check_incoming_file" empties their names at the same moment.
   *
   * @param files what {@link #holdAll} said in this transaction
   */
  public static void remove(Connection connection, List<Held> files, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = 'REMOVING', removing_since = ?, next_try = ?
            WHERE id = ANY (?) AND state = 'PASSED'\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setArray(3, connection.createArrayOf("uuid", files.stream().map(Held::id).toArray()));
      if (change.executeUpdate() != files.size()) {
        throw new IllegalStateException("The practice doesn't have every file that should go");
      }
    }
  }

  /**
   * From the end of the transaction on, nobody gets these any more, whoever asks. {@link
   * BlockedFiles} then moves them away, and ends them. That can't be undone. Their names stay until
   * then, for whoever sent them.
   *
   * @param files some of what {@link #holdAll} said in this transaction
   */
  public static void block(Connection connection, List<Held> files, Instant now, Instant end)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = 'LOCKED', locked_at = ?, move_next_try = ?,
              delete_at = ?, next_try = NULL
            WHERE id = ANY (?) AND state = 'PASSED'\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setObject(3, end.atOffset(ZoneOffset.UTC));
      change.setArray(4, connection.createArrayOf("uuid", files.stream().map(Held::id).toArray()));
      if (change.executeUpdate() != files.size()) {
        throw new IllegalStateException("The practice doesn't have every file to block");
      }
    }
  }
}
