package com.filesacross.core.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.files.FileVault.KeptFile;
import com.filesacross.core.files.FileVault.NewCopy;
import com.filesacross.core.files.IncomingFiles.Purpose;
import com.filesacross.core.files.ScanStore.Content;
import com.filesacross.core.files.ScanStore.Sum;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Gives out the scan of a form on paper, and keeps one that Staff confirmed: a file of its own,
 * which {@link FileVault} then has, as every Signed Form. Nobody gets a scan before every check let
 * it through. What takes a connection belongs into a transaction, and nothing else does.
 */
@ApplicationScoped
public class Scans {

  private final ScanStore store;
  private final FileVault files;

  /**
   * How many the people of one practice and its links read at once, all together. Fewer than the
   * store has places, so that no practice can take all of them.
   */
  static final int OF_ONE_PRACTICE = 2;

  /** Who reads now, and for which practice. Each of them reads one at a time. */
  private final Map<UUID, PracticeScope> reading = new HashMap<>();

  public Scans(ScanStore store, FileVault files) {
    this.store = store;
    this.files = files;
  }

  /**
   * A scan that came through every check.
   *
   * @param tag which object was scanned
   */
  public record Cleared(UUID id, UUID storedName, String tag, int size, FileKind kind) {

    @Override
    public String toString() {
      return "Cleared " + id;
    }
  }

  /**
   * The one that waits for somebody to confirm it. Nothing while it is still checked, and once its
   * time is over. It stays as it is until the transaction ends, so neither the clean-up nor a late
   * virus takes it away meanwhile.
   */
  public static Optional<Cleared> cleared(Connection connection, UUID subject, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, stored_name, etag, size, name FROM core.incoming_file
            WHERE subject_id = ? AND purpose = ? AND state = 'CLEARED' AND delete_at > ?
            FOR UPDATE\
            """)) {
      question.setObject(1, subject);
      question.setString(2, Purpose.PAPER_FORM.name());
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Cleared(
                    answer.getObject(1, UUID.class),
                    answer.getObject(2, UUID.class),
                    answer.getString(3),
                    answer.getInt(4),
                    FileKind.of(answer.getString(5)).orElseThrow()))
            : Optional.empty();
      }
    }
  }

  /**
   * The practice has it now, as the Signed Form, and the one that arrived is being removed. When
   * the scanner finds a virus in that one all the same, {@link ScanWork} tells the Super Admin, as
   * about a file that was released.
   */
  public static void noteKept(Connection connection, Cleared scan, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET passed_at = ?, number = 1
            WHERE id = ? AND state = 'REMOVING' AND passed_at IS NULL\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, scan.id());
      if (change.executeUpdate() != 1) {
        throw new IllegalStateException("A scan that was confirmed isn't removed");
      }
    }
  }

  /** What is in it. Nothing when the store has another one by now, or none. */
  public Optional<Sum> sum(Cleared scan) {
    return store.sum(scan.storedName(), scan.tag());
  }

  /**
   * As {@link FileVault#begin}: {@link #store} and {@link FileVault#keep(Connection, NewCopy)} must
   * follow.
   */
  public Optional<NewCopy> begin(Connection connection, UUID subject, Sum sum) throws SQLException {
    return files.beginCopy(connection, FilePurpose.PAPER_FORM, subject, sum.hash(), sum.size());
  }

  public void store(Cleared scan, NewCopy copy, Sum sum) {
    store.keep(scan.storedName(), scan.tag(), copy.name(), sum);
  }

  /**
   * Nothing when the store has another one by now, or none.
   *
   * @param practice that it belongs to
   * @param by who reads it: a person or a link
   * @throws TemporarilyUnavailableException also when the same one reads another one, or others of
   *     the practice read too many
   */
  public Optional<Content> open(PracticeScope practice, UUID by, Cleared scan) {
    return open(
        practice, by, ended -> store.arrived(scan.storedName(), scan.tag(), scan.size(), ended));
  }

  /** The same for one that is kept. */
  public Optional<Content> open(PracticeScope practice, UUID by, KeptFile file) {
    return open(
        practice, by, ended -> store.kept(file.name(), new Sum(file.hash(), file.size()), ended));
  }

  private Optional<Content> open(
      PracticeScope practice, UUID by, Function<Runnable, Optional<Content>> question) {
    synchronized (reading) {
      if (reading.containsKey(by)
          || Collections.frequency(reading.values(), practice) >= OF_ONE_PRACTICE) {
        throw new TemporarilyUnavailableException("The same ones read other scans already");
      }
      reading.put(by, practice);
    }
    var place = new Place(by);
    var content = Optional.<Content>empty();
    try {
      content = question.apply(place::sourceEnded);
      return content.map(one -> new Given(one, place));
    } finally {
      if (content.isEmpty()) {
        place.end();
      }
    }
  }

  /**
   * That somebody reads. While it goes out, this lasts as long as the browser takes, also when the
   * store has ended long before. When nobody ever begins to read it, it ends with the store.
   */
  private final class Place {

    private final UUID by;
    private boolean isGoingOut;
    private boolean isOver;

    private Place(UUID by) {
      this.by = by;
    }

    private synchronized void goesOut() {
      isGoingOut = true;
    }

    private synchronized void sourceEnded() {
      if (!isGoingOut) {
        end();
      }
    }

    private synchronized void end() {
      if (!isOver) {
        isOver = true;
        synchronized (reading) {
          reading.remove(by);
        }
      }
    }
  }

  private record Given(Content content, Place place) implements Content {

    @Override
    public int size() {
      return content.size();
    }

    @Override
    public InputStream stream() throws IOException {
      place.goesOut();
      return content.stream();
    }

    @Override
    public void close() {
      try {
        content.close();
      } finally {
        place.end();
      }
    }
  }
}
