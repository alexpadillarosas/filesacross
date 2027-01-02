package com.filesacross.core.files;

import com.filesacross.core.files.RecordStore.Copied;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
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
            case UPLOADING, SCANNING, CHECKING, NEEDS_CONFIRMATION, PASSED -> isReady = false;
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

  /** What one copy can take at most. */
  public Duration longestCopy() {
    return store.longest();
  }

  /** Outside a transaction. */
  public Copied copy(Ready file) {
    return store.copy(file.storedName(), file.tag(), file.size());
  }

  /** The names in the store of everything of a subject that the practice doesn't have. */
  public static List<UUID> notReleased(Connection connection, UUID subject) throws SQLException {
    return uuids(
        connection,
        """
        SELECT stored_name FROM core.incoming_file
        WHERE subject_id = ? AND state <> 'PASSED' ORDER BY id\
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
   * are what {@link #ready} says in this transaction, and what was copied. Nothing deletes them
   * after a time yet: the story with the confirmation (4.8) decides from when that counts, also for
   * those that were released before it.
   */
  public static void release(Connection connection, List<Ready> files, Instant now)
      throws SQLException {
    for (var file : files) {
      try (var change =
          connection.prepareStatement(
              """
              UPDATE core.incoming_file SET state = 'PASSED', passed_at = ?, next_try = ?
              WHERE id = ? AND state = 'CLEARED' AND stored_name = ? AND etag = ? AND size = ?\
              """)) {
        change.setObject(1, now.atOffset(ZoneOffset.UTC));
        change.setObject(2, now.plus(RemovalWork.ORIGINAL_KEPT).atOffset(ZoneOffset.UTC));
        change.setObject(3, file.id());
        change.setObject(4, file.storedName());
        change.setString(5, file.tag());
        change.setLong(6, file.size());
        if (change.executeUpdate() != 1) {
          throw new IllegalStateException("A file isn't the one that was copied: " + file.id());
        }
      }
    }
  }
}
