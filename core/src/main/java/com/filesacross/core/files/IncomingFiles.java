package com.filesacross.core.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.files.AddedFile.Why;
import com.filesacross.core.files.UploadStore.StoredFile;
import com.filesacross.core.files.UploadStore.StoredPart;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Files that browsers send straight to the store (AD-7), and the only user of {@link UploadStore}.
 * Whoever uses this says who may do what, and holds the practice in each transaction that changes
 * something. What takes a connection belongs into a transaction, and what takes a {@link
 * PracticeScope} asks the store and never does.
 *
 * <p>The row comes before the file and goes after it ({@link RemovalWork}). Whether something has
 * arrived, only the store says: neither the page nor the row of a part does.
 *
 * <p>A file that has arrived whole waits for the scanner ({@link ScanWork}) and then for our own
 * check ({@link CheckWork}). What isn't accepted goes, and {@link RefusedFiles} keeps the reason.
 */
@ApplicationScoped
public class IncomingFiles {

  /**
   * What a file is for, and with that what may arrive. The names are stored. Each has limits of its
   * own for a day, so files for one purpose never use up those of another. Only the places at the
   * store are for all files of a practice together: {@link #ask}.
   */
  public enum Purpose {
    /**
     * From another business, which can send several. The dots are more than an A0 poster has at 600
     * an inch.
     */
    RECORD(Setting.UPLOAD_SIZE, 1_000_000_000),
    /**
     * The scan of a form that somebody signed on paper. There is one at a time for its subject, and
     * a new one takes its place. Nobody compares what it says. Our pages draw it, with four bytes
     * for each dot: A4 has 35 million at 600 an inch, and A3 has 70 million.
     */
    PAPER_FORM(Setting.PAPER_SIZE, 150_000_000);

    /**
     * Every browser shows the two kinds of pictures. No setting of the Records switches these off.
     */
    private static final Set<FileKind> SCANS =
        Collections.unmodifiableSet(EnumSet.of(FileKind.PDF, FileKind.PNG, FileKind.JPG));

    private final Setting size;
    private final long dots;

    Purpose(Setting size, long dots) {
      this.size = size;
      this.dots = dots;
    }

    /** How many a picture can have. Whoever opens it needs memory for each. */
    long dots() {
      return dots;
    }

    /** Those that may arrive now. */
    Set<FileKind> kinds(Connection connection) throws SQLException {
      if (this == PAPER_FORM) {
        return SCANS;
      }
      var kinds = EnumSet.noneOf(FileKind.class);
      for (var kind : FileKind.values()) {
        if (kind.isAccepted(connection)) {
          kinds.add(kind);
        }
      }
      return kinds;
    }

    private int files(Connection connection) throws SQLException {
      return this == PAPER_FORM ? 1 : SettingValues.count(connection, Setting.UPLOAD_FILES);
    }

    private int startsPerDay(Connection connection) throws SQLException {
      return SettingValues.count(
          connection, this == PAPER_FORM ? Setting.PAPER_SCANS_PER_DAY : Setting.UPLOADS_PER_DAY);
    }

    /** The number of scans is limit enough. */
    private long sizePerDay(Connection connection) throws SQLException {
      return this == PAPER_FORM
          ? Long.MAX_VALUE
          : SettingValues.bytes(connection, Setting.UPLOAD_SIZE_PER_DAY);
    }

    /**
     * What is written down of a name. That of a scan is on the page of whoever chose it, and
     * nowhere else: only its ending is needed here.
     */
    private String stored(String name) {
      return this == PAPER_FORM ? "scan" + name.substring(name.lastIndexOf('.')) : name;
    }
  }

  /**
   * No file stays longer before the practice gets it, whatever stands still meanwhile (D-105,
   * open). It counts from when it was begun, as the store does. A day later comes the net of {@link
   * #giveUpOverdue}, and at the same time the rule of the store, which asks nobody.
   */
  public static final Duration LONGEST_KEPT = Duration.ofDays(13);

  /** For the limits of a day. */
  static final Duration DAY = Duration.ofHours(24);

  /**
   * How often a part can be signed, on average, and how often more for each file, so that a small
   * one isn't stuck on a bad connection. Far more than anybody needs, so it stops only a program
   * that sends the same part again and again. Only signatures that were given count.
   */
  static final int SIGNATURES_PER_PART = 10;

  static final int MORE_SIGNATURES = 20;

  /**
   * One practice never takes all places of the store. Two of them can share these, and then wait
   * for each other a little.
   */
  private static final int AT_ONCE = 2;

  private static final int GROUPS = 256;
  private static final Duration LONGEST_WAIT = Duration.ofSeconds(3);

  private final Semaphore[] places =
      IntStream.range(0, GROUPS)
          .mapToObj(_ -> new Semaphore(AT_ONCE, true))
          .toArray(Semaphore[]::new);

  private final UploadStore store;
  private final Instance<UploadOwner> owners;
  private final Clock clock;

  public IncomingFiles(UploadStore store, Instance<UploadOwner> owners, Clock clock) {
    this.store = store;
    this.owners = owners;
    this.clock = clock;
  }

  /**
   * A file that somebody wants to send.
   *
   * @param press made by the page before its first try, and the same with each repeat
   * @param name as the browser says it
   * @param modified when it was last changed, as the browser says it, in milliseconds
   */
  public record NewUpload(UUID press, String name, long size, long modified) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "NewUpload " + press;
    }
  }

  /**
   * What can still be sent.
   *
   * @param endings of the names, in small letters without the dot
   * @param partSize what a new file is cut into, in bytes
   * @param unsentHours after so long, a new file is deleted unless somebody sent it
   */
  public record Limits(long size, int files, List<String> endings, int partSize, int unsentHours) {}

  /** For Records. */
  public static Limits limits(Connection connection) throws SQLException {
    return limits(connection, Purpose.RECORD);
  }

  public static Limits limits(Connection connection, Purpose purpose) throws SQLException {
    return new Limits(
        SettingValues.bytes(connection, purpose.size),
        purpose.files(connection),
        purpose.kinds(connection).stream().flatMap(kind -> kind.endings().stream()).toList(),
        PartPlan.PART,
        (int) SettingValues.time(connection, Setting.UNSENT_UPLOAD).toHours());
  }

  /**
   * @param size in bytes
   */
  public record Total(int files, long size) {}

  /** What belongs to all of these together, without what was given up or blocked. */
  public static Total total(Connection connection, Collection<UUID> subjects) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*), coalesce(sum(size), 0) FROM core.incoming_file
            WHERE subject_id = ANY (?) AND state NOT IN ('REMOVING', 'LOCKED')\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", subjects.toArray()));
      try (var answer = question.executeQuery()) {
        answer.next();
        return new Total(answer.getInt(1), answer.getLong(2));
      }
    }
  }

  /** What this press began before, or nothing. */
  public static Optional<AddedFile> ofPress(
      Connection connection, UUID subject, UUID limitedBy, UUID press) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT s.id, f.state NOT IN ('REMOVING', 'LOCKED') FROM core.upload_start s
            LEFT JOIN core.incoming_file f ON f.id = s.id AND f.subject_id = ?
            WHERE s.subject_id = ? AND s.press = ?\
            """)) {
      question.setObject(1, subject, Types.OTHER);
      question.setObject(2, limitedBy);
      question.setObject(3, press);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        return Optional.of(
            answer.getBoolean(2)
                ? new AddedFile.Begun(answer.getObject(1, UUID.class))
                : new AddedFile.Gone());
      }
    }
  }

  /**
   * Writes down that there may be a file from now on. The store hears of it with its first part.
   *
   * @param subject what it belongs to. The caller holds it, so that the limits are exact
   * @param with whose files have the same limits for size and number together with it, or none
   * @param limitedBy what the limits of a day are for
   * @param now when it is begun. The caller decided at this moment that it may be
   */
  public AddedFile begin(
      Connection connection,
      Purpose purpose,
      UUID subject,
      Collection<UUID> with,
      UUID limitedBy,
      NewUpload file,
      Instant now)
      throws SQLException {
    var before = ofPress(connection, subject, limitedBy, file.press());
    if (before.isPresent()) {
      return before.get();
    }
    var name = TypedName.clean(file.name());
    var why = whyRefused(connection, purpose, subject, with, name, file.size());
    if (why != null) {
      return new AddedFile.Refused(why);
    }
    var nextAt = nextAt(connection, purpose, limitedBy, file.size(), now);
    if (nextAt != null) {
      return new AddedFile.Limit(nextAt);
    }
    if (purpose == Purpose.PAPER_FORM) {
      // Only now, so that one that isn't accepted leaves the other where it is.
      endAll(connection, subject);
    }
    var id = Ids.next(now);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.incoming_file (id, purpose, subject_id, stored_name, name, size,
              modified, part_size, started_at, delete_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setString(2, purpose.name());
      change.setObject(3, subject);
      // By chance, and it says nothing about when.
      change.setObject(4, UUID.randomUUID());
      change.setString(5, purpose.stored(name));
      change.setLong(6, file.size());
      change.setLong(7, file.modified());
      change.setInt(8, PartPlan.PART);
      change.setObject(9, now.atOffset(ZoneOffset.UTC));
      change.setObject(
          10,
          now.plus(SettingValues.time(connection, Setting.UNSENT_UPLOAD)).atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.upload_start (id, subject_id, press, size, started_at, purpose)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setObject(2, limitedBy);
      change.setObject(3, file.press());
      change.setLong(4, file.size());
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.setString(6, purpose.name());
      change.executeUpdate();
    }
    return new AddedFile.Begun(id);
  }

  /** Null when it can be sent. */
  private static Why whyRefused(
      Connection connection,
      Purpose purpose,
      UUID subject,
      Collection<UUID> with,
      String name,
      long size)
      throws SQLException {
    if (TypedName.isMissing(name) || TypedName.isTooLong(name)) {
      return Why.NAME;
    }
    if (size <= 0) {
      return Why.EMPTY;
    }
    var kind = FileKind.of(name);
    if (kind.isEmpty() || !purpose.kinds(connection).contains(kind.get())) {
      return Why.KIND;
    }
    if (purpose == Purpose.PAPER_FORM) {
      // It takes the place of the one that is there.
      return size > SettingValues.bytes(connection, purpose.size) ? Why.TOO_LARGE : null;
    }
    var all = new ArrayList<>(with);
    all.add(subject);
    var there = total(connection, all);
    // Not added, because a browser can say any number.
    if (size > SettingValues.bytes(connection, purpose.size) - there.size()) {
      return Why.TOO_LARGE;
    }
    return there.files() >= purpose.files(connection) ? Why.TOO_MANY : null;
  }

  private record Start(Instant at, long size) {}

  /** When a file of this size can be begun, or null when it can be now. */
  private static Instant nextAt(
      Connection connection, Purpose purpose, UUID limitedBy, long size, Instant now)
      throws SQLException {
    var starts = new ArrayList<Start>();
    try (var question =
        connection.prepareStatement(
            """
            SELECT started_at, size FROM core.upload_start
            WHERE subject_id = ? AND started_at > ? AND purpose = ? ORDER BY started_at, id\
            """)) {
      question.setObject(1, limitedBy);
      question.setObject(2, now.minus(DAY).atOffset(ZoneOffset.UTC));
      question.setString(3, purpose.name());
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          starts.add(
              new Start(answer.getObject(1, OffsetDateTime.class).toInstant(), answer.getLong(2)));
        }
      }
    }
    var most = purpose.startsPerDay(connection);
    var largest = purpose.sizePerDay(connection);
    var together = starts.stream().mapToLong(Start::size).sum() + size;
    Instant next = null;
    // The oldest ones stop counting first.
    for (var at = 0;
        at < starts.size() && (starts.size() - at >= most || together > largest);
        at++) {
      together -= starts.get(at).size();
      next = starts.get(at).at().plus(DAY);
    }
    return next;
  }

  /** All of one subject but those that were given up or blocked, the oldest first. */
  public static List<Upload.Shown> of(Connection connection, UUID subject) throws SQLException {
    return read(connection, "f.subject_id = ? AND f.state NOT IN ('REMOVING', 'LOCKED')", subject)
        .stream()
        .map(Upload::shown)
        .toList();
  }

  /**
   * How far the files of one subject are, without those that were given up, refused or blocked.
   *
   * @param there how many there are
   * @param checking how many of them are still being checked
   * @param asking about how many somebody must say whose they are
   * @param asked when the last of these questions came, or null without one
   * @param oldest when the first of them was begun, or null without one
   */
  public record Progress(int there, int checking, int asking, Instant asked, Instant oldest) {}

  public static Progress progress(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*), count(*) FILTER (WHERE state NOT IN ('CLEARED', 'PASSED', 'NEEDS_CONFIRMATION')),
              count(asked_at), max(asked_at), min(started_at)
            FROM core.incoming_file WHERE subject_id = ? AND state NOT IN ('REMOVING', 'LOCKED')\
            """)) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        answer.next();
        return new Progress(
            answer.getInt(1),
            answer.getInt(2),
            answer.getInt(3),
            instant(answer, 4),
            instant(answer, 5));
      }
    }
  }

  private static Instant instant(ResultSet answer, int column) throws SQLException {
    var at = answer.getObject(column, OffsetDateTime.class);
    return at == null ? null : at.toInstant();
  }

  /**
   * When the first of those questions came that are open and newer than this, or null without one.
   *
   * @param after null for all of them
   */
  public static Instant firstAsked(Connection connection, UUID subject, Instant after)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT min(asked_at) FROM core.incoming_file
            WHERE subject_id = ? AND asked_at > coalesce(?, '-infinity'::timestamptz)\
            """)) {
      question.setObject(1, subject);
      question.setObject(
          2, after == null ? null : after.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE);
      try (var answer = question.executeQuery()) {
        answer.next();
        return instant(answer, 1);
      }
    }
  }

  /**
   * Somebody looked into it and said that it is about the right person. The file is held.
   *
   * @return whether that was asked
   */
  public static boolean confirm(Connection connection, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = 'CLEARED', asked_at = NULL
            WHERE id = ? AND state = 'NEEDS_CONFIRMATION'\
            """)) {
      change.setObject(1, file);
      return change.executeUpdate() > 0;
    }
  }

  /**
   * That isn't said any more, so it is asked again. The file is held.
   *
   * @return whether somebody had said it
   */
  public boolean askAgain(Connection connection, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = 'NEEDS_CONFIRMATION', asked_at = ?
            WHERE id = ? AND state = 'CLEARED' AND purpose = 'RECORD' AND compared <> 'MATCHED'\
            """)) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, file);
      return change.executeUpdate() > 0;
    }
  }

  /**
   * Somebody said that it is about somebody else. It goes at once, as one that wasn't accepted. The
   * file is held, and somebody was asked about it.
   */
  public void notTheirs(Connection connection, UUID subject, Upload.Shown file)
      throws SQLException {
    RefusedFiles.addNotTheirs(connection, subject, file, clock.instant());
    giveUp(connection, List.of(file.id()));
  }

  /**
   * Whether there was a file with this ID, whatever became of it. It is known for a day.
   *
   * @param limitedBy as when it was begun
   */
  public static boolean wasThere(Connection connection, UUID limitedBy, UUID file)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM core.upload_start WHERE subject_id = ? AND id = ?")) {
      question.setObject(1, limitedBy);
      question.setObject(2, file);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** When the first of them is given up, unless something happens before. Null without one. */
  public static Instant keptUntil(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT min(delete_at) FROM core.incoming_file
            WHERE subject_id = ? AND state NOT IN ('REMOVING', 'LOCKED')\
            """)) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        answer.next();
        var end = answer.getObject(1, OffsetDateTime.class);
        return end == null ? null : end.toInstant();
      }
    }
  }

  /**
   * SQL: whether one that was begun before a moment is still there, and can be for some more time.
   *
   * @param subject as SQL, and so are the moments
   */
  public static String hasOneFrom(String subject, String before, String now) {
    return """
    EXISTS (SELECT FROM core.incoming_file f
      WHERE f.subject_id = %s AND f.state NOT IN ('REMOVING', 'LOCKED') AND f.started_at < %s
        AND f.delete_at > %s)\
    """
        .formatted(subject, before, now);
  }

  /** The same for one subject. */
  public static boolean hasOneFrom(Connection connection, UUID subject, Instant before, Instant now)
      throws SQLException {
    try (var question = connection.prepareStatement("SELECT " + hasOneFrom("?", "?", "?"))) {
      question.setObject(1, subject);
      question.setObject(2, before.atOffset(ZoneOffset.UTC));
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /** Those that arrived so long ago that their checks take longer than usual. */
  public static Set<UUID> late(Connection connection, UUID subject, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id FROM core.incoming_file
            WHERE subject_id = ? AND state IN ('SCANNING', 'CHECKING') AND finished_at <= ?\
            """)) {
      question.setObject(1, subject);
      question.setObject(
          2, now.minus(SettingValues.time(connection, Setting.SCAN_LATE)).atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var found = new HashSet<UUID>();
        while (answer.next()) {
          found.add(answer.getObject(1, UUID.class));
        }
        return found;
      }
    }
  }

  /**
   * One of this subject, also when it was given up. Nothing for one of another subject, which looks
   * like one that doesn't exist.
   */
  public static Optional<Upload> find(Connection connection, UUID subject, UUID file)
      throws SQLException {
    return read(connection, "f.subject_id = ? AND f.id = ?", subject, file).stream().findFirst();
  }

  private static List<Upload> read(Connection connection, String which, UUID... ids)
      throws SQLException {
    var found = new ArrayList<Upload>();
    try (var question =
        connection.prepareStatement(
            """
            SELECT f.id, f.name, f.size, f.modified, f.part_size, f.state, f.stored_name,
              f.upload_id, f.signed_parts, f.compared, f.purpose,
              ARRAY(SELECT p.number FROM core.incoming_part p WHERE p.file_id = f.id
                ORDER BY p.number),
              ARRAY(SELECT p.checksum FROM core.incoming_part p WHERE p.file_id = f.id
                ORDER BY p.number)
            FROM core.incoming_file f WHERE %s ORDER BY f.started_at, f.id\
            """
                .formatted(which))) {
      for (var at = 0; at < ids.length; at++) {
        question.setObject(at + 1, ids[at]);
      }
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          var numbers = (Integer[]) answer.getArray(12).getArray();
          var sums = (byte[][]) answer.getArray(13).getArray();
          var checksums = new TreeMap<Integer, byte[]>();
          var compared = answer.getString(10);
          for (var at = 0; at < numbers.length; at++) {
            checksums.put(numbers[at], sums[at]);
          }
          found.add(
              new Upload(
                  new Upload.Shown(
                      answer.getObject(1, UUID.class),
                      answer.getString(2),
                      answer.getLong(3),
                      answer.getLong(4),
                      answer.getInt(5),
                      IncomingState.valueOf(answer.getString(6)),
                      Purpose.valueOf(answer.getString(11)),
                      compared == null ? null : Compared.valueOf(compared),
                      List.of(numbers)),
                  answer.getObject(7, UUID.class),
                  answer.getString(8),
                  answer.getInt(9),
                  checksums));
        }
      }
    }
    return found;
  }

  /** Whether a part can be sent now. */
  public enum PartAnswer {
    YES,
    /** The file has no such part. */
    NO_SUCH_PART,
    /** This part had another content before, so this is another file. */
    OTHER_FILE,
    /** Its parts were signed far too often. Only removing the file helps. */
    TOO_OFTEN
  }

  /**
   * Writes down what the browser says about a part, before it is signed. The file is held. When
   * nothing is signed after a "yes", {@link #giveBack} must follow.
   *
   * @param checksum SHA-256
   */
  public PartAnswer notePart(Connection connection, Upload file, int number, byte[] checksum)
      throws SQLException {
    if (number < 1 || number > file.partCount()) {
      return PartAnswer.NO_SUCH_PART;
    }
    var before = file.checksums().get(number);
    if (before != null && !MessageDigest.isEqual(before, checksum)) {
      return PartAnswer.OTHER_FILE;
    }
    if (file.signedParts() >= SIGNATURES_PER_PART * file.partCount() + MORE_SIGNATURES) {
      return PartAnswer.TOO_OFTEN;
    }
    if (before == null) {
      try (var change =
          connection.prepareStatement(
              """
              INSERT INTO core.incoming_part (file_id, number, size, checksum) VALUES (?, ?, ?, ?)\
              """)) {
        change.setObject(1, file.id());
        change.setInt(2, number);
        change.setInt(3, file.length(number));
        change.setBytes(4, checksum);
        change.executeUpdate();
      }
    }
    try (var change =
        connection.prepareStatement(
            "UPDATE core.incoming_file SET signed_parts = signed_parts + 1 WHERE id = ?")) {
      change.setObject(1, file.id());
      change.executeUpdate();
    }
    return PartAnswer.YES;
  }

  /** The signature of {@link #notePart} was never given, so it doesn't count. */
  public static void giveBack(Connection connection, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET signed_parts = signed_parts - 1
            WHERE id = ? AND signed_parts > 0\
            """)) {
      change.setObject(1, file);
      change.executeUpdate();
    }
  }

  /**
   * Whether one of these parts had another content when it was signed. One that is only known here
   * or there says nothing: a colleague can be sending the same file at this moment.
   */
  public static boolean isOther(Upload file, Map<Integer, byte[]> checksums) {
    return file.checksums().entrySet().stream()
        .anyMatch(part ->
            checksums.containsKey(part.getKey())
                && !MessageDigest.isEqual(part.getValue(), checksums.get(part.getKey())));
  }

  /** Whether the store must hear of it before a part can be signed. */
  public static boolean isNew(Upload file) {
    return file.uploadId() == null;
  }

  /** Gives a secret, only for {@link #noteStart}. */
  public String start(PracticeScope scope, Upload file) {
    return ask(scope, () -> store.start(file.storedName()));
  }

  /** The first one counts, when two windows began at once. The other goes with the file. */
  public void noteStart(Connection connection, Upload file, String uploadId) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET upload_id = ?
            WHERE id = ? AND state = 'UPLOADING' AND upload_id IS NULL\
            """)) {
      change.setString(1, uploadId);
      change.setObject(2, file.id());
      change.executeUpdate();
    }
  }

  /** A secret address, for the browser that asked and nobody else. */
  public String sign(PracticeScope scope, Upload file, int number, byte[] checksum) {
    return ask(
        scope,
        () ->
            store.sign(file.storedName(), file.uploadId(), number, file.length(number), checksum));
  }

  /**
   * What the store has of a file.
   *
   * @param whole null unless it is complete
   * @param parts that arrived as they were signed, unless it is complete
   * @param isLost whether the store knows nothing of the upload any more
   */
  public record Arrived(StoredFile whole, List<StoredPart> parts, boolean isLost) {

    public boolean isWhole() {
      return whole != null;
    }

    /** The numbers of those that are there. */
    public List<Integer> numbers() {
      return parts.stream().map(StoredPart::number).toList();
    }
  }

  /** Asks the store. */
  public Arrived look(PracticeScope scope, Upload file) {
    if (isNew(file)) {
      return new Arrived(null, List.of(), false);
    }
    var parts = ask(scope, () -> store.parts(file.storedName(), file.uploadId()));
    if (parts.isPresent()) {
      return new Arrived(
          null, parts.get().stream().filter(part -> isAsSigned(file, part)).toList(), false);
    }
    // Completed before, and nobody heard of it.
    var whole = whole(scope, file);
    return new Arrived(whole.orElse(null), List.of(), whole.isEmpty());
  }

  private static boolean isAsSigned(Upload file, StoredPart part) {
    var signed = file.checksums().get(part.number());
    return signed != null
        && part.size() == file.length(part.number())
        && MessageDigest.isEqual(signed, part.checksum());
  }

  private Optional<StoredFile> whole(PracticeScope scope, Upload file) {
    return ask(scope, () -> store.find(file.storedName()))
        .filter(found -> found.size() == file.shown().size());
  }

  /** Those that the store doesn't have yet. */
  public static List<Integer> missing(Upload file, Arrived arrived) {
    var there = arrived.numbers();
    return IntStream.rangeClosed(1, file.partCount())
        .filter(number -> !there.contains(number))
        .boxed()
        .toList();
  }

  /**
   * Makes one file of the parts, which are all there. It is safe to repeat.
   *
   * @throws TemporarilyUnavailableException when nobody can say that it worked
   */
  public StoredFile complete(PracticeScope scope, Upload file, Arrived arrived) {
    ask(scope, () -> store.complete(file.storedName(), file.uploadId(), arrived.parts()));
    return whole(scope, file)
        .orElseThrow(() ->
            new TemporarilyUnavailableException("A completed upload isn't there as one file"));
  }

  /** All of it has arrived. False when it was given up meanwhile. */
  public boolean finish(Connection connection, Upload file, StoredFile whole) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = 'SCANNING', finished_at = ?, etag = ?
            WHERE id = ? AND state = 'UPLOADING'\
            """)) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setString(2, whole.tag());
      change.setObject(3, file.id());
      if (change.executeUpdate() == 0) {
        return false;
      }
    }
    forgetParts(connection, List.of(file.id()));
    return true;
  }

  /** The store lost the upload, so it begins again. The limit of signatures goes on. */
  public void beginAgain(Connection connection, Upload file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET upload_id = NULL
            WHERE id = ? AND state = 'UPLOADING' AND upload_id = ?\
            """)) {
      change.setObject(1, file.id());
      change.setString(2, file.uploadId());
      if (change.executeUpdate() == 1) {
        forgetParts(connection, List.of(file.id()));
      }
    }
  }

  /** D-95, open: they are kept only until the file is complete. */
  private static void forgetParts(Connection connection, Collection<UUID> files)
      throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.incoming_part WHERE file_id = ANY (?)")) {
      change.setArray(1, connection.createArrayOf("uuid", files.toArray()));
      change.executeUpdate();
    }
  }

  /** Another time counts for them now: they wait for their checks, or were taken back. */
  public static void keepUntil(Connection connection, UUID subject, Instant end)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET delete_at = ?
            WHERE subject_id = ? AND state NOT IN ('REMOVING', 'PASSED', 'LOCKED')\
            """)) {
      change.setObject(1, end.atOffset(ZoneOffset.UTC));
      change.setObject(2, subject);
      change.executeUpdate();
    }
  }

  /** Gives up one file. From now on nothing of it is signed, and {@link RemovalWork} removes it. */
  public void remove(Connection connection, Upload file) throws SQLException {
    giveUp(connection, List.of(file.id()));
  }

  /**
   * Gives up every file of a subject that the practice doesn't have yet, whatever becomes of its
   * upload at this moment.
   *
   * @return how many
   */
  public int endAll(Connection connection, UUID subject) throws SQLException {
    var ending =
        Stream.of(IncomingState.values())
            .filter(IncomingState::endsWithItsSubject)
            .map(Enum::name)
            .toArray();
    var files = new ArrayList<UUID>();
    try (var question =
        connection.prepareStatement(
            """
            SELECT id FROM core.incoming_file WHERE subject_id = ? AND state = ANY (?)
            ORDER BY id FOR UPDATE\
            """)) {
      question.setObject(1, subject);
      question.setArray(2, connection.createArrayOf("text", ending));
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          files.add(answer.getObject(1, UUID.class));
        }
      }
    }
    return giveUp(connection, files);
  }

  /**
   * Until the end of the transaction nothing changes what is found about these files, whatever the
   * scanner or our check says at this moment. In the order of their IDs, as everybody holds them.
   */
  public static void hold(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT id FROM core.incoming_file WHERE subject_id = ? ORDER BY id FOR UPDATE")) {
      question.setObject(1, subject);
      question.execute();
    }
  }

  /** Whom the files of a subject must be about, or null when nobody can say so. */
  Wanted wanted(Connection connection, UUID subject) throws SQLException {
    for (var owner : owners) {
      var wanted = owner.wanted(connection, subject);
      if (wanted.isPresent()) {
        return wanted.get();
      }
    }
    return null;
  }

  /**
   * It isn't accepted. The file goes as every other one, and its name and the reason stay for
   * whoever sent it. The file is held.
   *
   * @param inner the name of the file in it that is the reason, or null
   */
  void refuse(Connection connection, ArrivedFile file, RefusedWhy why, String inner)
      throws SQLException {
    RefusedFiles.add(connection, file, why, inner, clock.instant());
    giveUp(connection, List.of(file.id()));
    for (var owner : owners) {
      owner.refused(connection, file.subject(), why);
    }
  }

  /**
   * Gives up what stayed too long, and says how many each subject had. Nothing that the practice
   * has: it would go while the practice is suspended and can't even look at it.
   */
  SortedMap<UUID, Integer> giveUpOverdue(Connection connection) throws SQLException {
    var now = clock.instant();
    var files = new ArrayList<UUID>();
    var subjects = new TreeMap<UUID, Integer>();
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, subject_id FROM core.incoming_file
            WHERE state NOT IN ('REMOVING', 'PASSED', 'LOCKED') AND delete_at <= ? ORDER BY id FOR UPDATE\
            """)) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          files.add(answer.getObject(1, UUID.class));
          subjects.merge(answer.getObject(2, UUID.class), 1, Integer::sum);
        }
      }
    }
    giveUp(connection, files);
    RefusedFiles.forgetNotTheirsLeft(connection);
    return subjects;
  }

  /** The database forgets the names at the same moment. Never what the practice has. */
  private int giveUp(Connection connection, List<UUID> files) throws SQLException {
    var at = clock.instant();
    var now = at.atOffset(ZoneOffset.UTC);
    int given;
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = 'REMOVING', removing_since = ?, next_try = ?,
              asked_at = NULL
            WHERE id = ANY (?) AND state NOT IN ('REMOVING', 'PASSED', 'LOCKED')\
            """)) {
      change.setObject(1, now);
      change.setObject(2, now);
      change.setArray(3, connection.createArrayOf("uuid", files.toArray()));
      given = change.executeUpdate();
    }
    forgetParts(connection, files);
    RefusedFiles.goesAgain(connection, files, at);
    return given;
  }

  /** Those of the last day are the only ones that count. */
  void forgetStarts(Connection connection) throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.upload_start WHERE started_at <= ?")) {
      change.setObject(1, clock.instant().minus(DAY).atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** With a place for this practice. */
  private <T> T ask(PracticeScope scope, Supplier<T> question) {
    var group = places[Math.floorMod(scope.hashCode(), GROUPS)];
    try {
      if (!group.tryAcquire(LONGEST_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new TemporarilyUnavailableException("Too many uploads of one practice are waiting");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("The wait for the upload store was interrupted", e);
    }
    try {
      return question.get();
    } finally {
      group.release();
    }
  }
}
