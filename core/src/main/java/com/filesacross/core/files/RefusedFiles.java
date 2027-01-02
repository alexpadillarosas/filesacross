package com.filesacross.core.files;

import java.sql.Array;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What is left of files that weren't accepted: their names and the reasons, for whoever sent them
 * and nobody else. Whoever changes one holds what it belongs to.
 */
public final class RefusedFiles {

  /**
   * Those that count now. One in whose place another file came waits for what becomes of that one,
   * and counts again when it goes ({@link #goesAgain}).
   */
  private static final String COUNTS =
      """
      NOT EXISTS (SELECT FROM core.incoming_file f
        WHERE f.id = refused_file.replaced_by AND f.state <> 'REMOVING')\
      """;

  /**
   * @param name null for one about somebody else that was sent without it: the name can be the one
   *     of that person
   * @param inner the name of the file in it that is the reason, or null
   * @param isLeftOut whether the sender goes on without it
   */
  public record Shown(
      UUID id, String name, long size, RefusedWhy why, String inner, boolean isLeftOut) {

    /** Never a name, because this can get into a log. */
    @Override
    public String toString() {
      return "Refused " + id + " " + why;
    }
  }

  private RefusedFiles() {}

  static void add(
      Connection connection, ArrivedFile file, RefusedWhy why, String inner, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.refused_file (id, subject_id, name, size, why, inner_name, refused_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, file.id());
      change.setObject(2, file.subject());
      change.setString(3, file.name());
      change.setLong(4, file.size());
      change.setString(5, why.name());
      // Only whoever sends Records is asked to look for the one in it.
      change.setString(6, file.isRecord() ? inner : null);
      change.setObject(7, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * Nothing was wrong with it but whose it is. It was written down when somebody said so, so it is
   * noted already.
   */
  static void addNotTheirs(Connection connection, UUID subject, Upload.Shown file, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.refused_file (id, subject_id, name, size, why, refused_at, noted)
            VALUES (?, ?, ?, ?, 'NOT_THEIRS', ?, 'REFUSED')\
            """)) {
      change.setObject(1, file.id());
      change.setObject(2, subject);
      change.setString(3, file.name());
      change.setLong(4, file.size());
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * Those that somebody said aren't about the right person. Once the sender goes on, nobody needs
   * their names.
   */
  public static void forgetNotTheirs(Connection connection, UUID subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.refused_file WHERE subject_id = ? AND why = 'NOT_THEIRS'")) {
      change.setObject(1, subject);
      change.executeUpdate();
    }
  }

  /**
   * The same once its own time would be over, when no file is left with which somebody could go on.
   * {@link IncomingFiles#forgetStarts} comes first.
   */
  static void forgetNotTheirsLeft(Connection connection) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.refused_file WHERE why = 'NOT_THEIRS'
              AND NOT EXISTS (SELECT FROM core.upload_start s WHERE s.id = refused_file.id)
              AND NOT EXISTS (SELECT FROM core.incoming_file f
                WHERE f.subject_id = refused_file.subject_id AND f.state <> 'REMOVING')\
            """)) {
      change.executeUpdate();
    }
  }

  /**
   * Once the sender went on without a file about somebody else, only that it is missing counts. Its
   * name can be the one of that person.
   */
  public static void forgetNames(Connection connection, UUID subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.refused_file SET name = NULL
            WHERE subject_id = ? AND why = ANY (?) AND left_out_at IS NOT NULL\
            """)) {
      change.setObject(1, subject);
      change.setArray(2, aboutAnother(connection));
      change.executeUpdate();
    }
  }

  private static Array aboutAnother(Connection connection) throws SQLException {
    return connection.createArrayOf(
        "text", RefusedWhy.ABOUT_ANOTHER.stream().map(Enum::name).toArray());
  }

  /** All of one subject that count now, in the order in which they were added. */
  public static List<Shown> of(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, name, size, why, inner_name, left_out_at FROM core.refused_file
            WHERE subject_id = ? AND %s ORDER BY id\
            """
                .formatted(COUNTS))) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Shown>();
        while (answer.next()) {
          found.add(
              new Shown(
                  answer.getObject(1, UUID.class),
                  answer.getString(2),
                  answer.getLong(3),
                  RefusedWhy.valueOf(answer.getString(4)),
                  answer.getString(5),
                  answer.getObject(6, OffsetDateTime.class) != null));
        }
        return found;
      }
    }
  }

  /** Whether another file came in its place, and nobody knows yet whether that is the right one. */
  public static boolean isReplaced(Connection connection, UUID subject, UUID file)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM core.refused_file WHERE subject_id = ? AND id = ? AND NOT " + COUNTS)) {
      question.setObject(1, subject);
      question.setObject(2, file);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * The sender goes on without it. The first time counts. Nothing stays of one that makes nothing
   * incomplete.
   */
  public static void leaveOut(Connection connection, UUID subject, Shown refused, Instant now)
      throws SQLException {
    var file = refused.id();
    if (!refused.why().makesIncomplete()) {
      try (var change =
          connection.prepareStatement(
              "DELETE FROM core.refused_file WHERE subject_id = ? AND id = ?")) {
        change.setObject(1, subject);
        change.setObject(2, file);
        change.executeUpdate();
      }
      return;
    }
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.refused_file SET left_out_at = ?
            WHERE subject_id = ? AND id = ? AND left_out_at IS NULL\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, subject);
      change.setObject(3, file);
      change.executeUpdate();
    }
  }

  /**
   * A file takes the place of one that wasn't accepted, and with it of those in whose place that
   * one had come.
   *
   * @param replaced nothing happens when it isn't one of the same subject
   */
  public static void replace(Connection connection, UUID replaced, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.refused_file SET replaced_by = ?
            WHERE ? IN (id, replaced_by)
              AND subject_id = (SELECT subject_id FROM core.incoming_file WHERE id = ?)\
            """)) {
      change.setObject(1, file);
      change.setObject(2, replaced);
      change.setObject(3, file);
      change.executeUpdate();
    }
  }

  /**
   * These files go, whatever for. So what they took the place of is missing again, and the sender
   * is asked about it from now on.
   */
  static void goesAgain(Connection connection, Collection<UUID> files, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.refused_file SET refused_at = ?, left_out_at = NULL
            WHERE replaced_by = ANY (?)\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setArray(2, connection.createArrayOf("uuid", files.toArray()));
      change.executeUpdate();
    }
  }

  /**
   * The file is certainly the right one, so what it took the place of isn't missing any more. Not
   * before that, or nobody would know of it when this one goes, too.
   */
  public static void isRight(Connection connection, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.refused_file
            WHERE replaced_by = ? AND subject_id = (SELECT subject_id FROM core.incoming_file WHERE id = ?)\
            """)) {
      change.setObject(1, file);
      change.setObject(2, file);
      change.executeUpdate();
    }
  }

  /**
   * Another file was added. It can be the one that was missing, so the sender is asked again about
   * those that were left out.
   */
  public static void addedAnother(Connection connection, UUID subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.refused_file SET left_out_at = NULL
            WHERE subject_id = ? AND left_out_at IS NOT NULL\
            """)) {
      change.setObject(1, subject);
      change.executeUpdate();
    }
  }

  /**
   * Those that the sender hasn't answered about.
   *
   * @param first when the first of them was refused, or null without one
   * @param newest the same for the last one
   */
  public record Open(int count, Instant first, Instant newest) {}

  public static Open open(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*), min(refused_at), max(refused_at) FROM core.refused_file
            WHERE subject_id = ? AND left_out_at IS NULL AND %s\
            """
                .formatted(COUNTS))) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        answer.next();
        var first = answer.getObject(2, OffsetDateTime.class);
        var newest = answer.getObject(3, OffsetDateTime.class);
        return new Open(
            answer.getInt(1),
            first == null ? null : first.toInstant(),
            newest == null ? null : newest.toInstant());
      }
    }
  }

  /**
   * How many of them seemed to be about somebody else, for each such reason, while the sender has
   * neither left them out nor sent another one. Then what was asked for can be wrong, which only
   * the practice can know. It hears nothing else of such a file.
   */
  public static SortedMap<RefusedWhy, Integer> waitForStaff(Connection connection, UUID subject)
      throws SQLException {
    try (var question = connection.prepareStatement(reasonsForStaff("?"))) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        return count(answer);
      }
    }
  }

  /**
   * SQL: the reasons of those of {@link #waitForStaff}, one for each file, for a list.
   *
   * @param subject as SQL
   */
  public static String reasonsForStaff(String subject) {
    return """
    SELECT why FROM core.refused_file
    WHERE subject_id = %s AND why IN (%s) AND left_out_at IS NULL AND %s\
    """
        .formatted(
            subject,
            RefusedWhy.ABOUT_ANOTHER.stream()
                .map(why -> "'" + why + "'")
                .collect(Collectors.joining(", ")),
            COUNTS);
  }

  /**
   * When the first of those was refused that the sender hasn't answered about and that are newer
   * than this, or null without one.
   *
   * @param after null for all of them
   */
  public static Instant firstOpen(Connection connection, UUID subject, Instant after)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT min(refused_at) FROM core.refused_file WHERE subject_id = ?
              AND left_out_at IS NULL AND refused_at > coalesce(?, '-infinity'::timestamptz)
              AND %s\
            """
                .formatted(COUNTS))) {
      question.setObject(1, subject);
      question.setObject(
          2, after == null ? null : after.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE);
      try (var answer = question.executeQuery()) {
        answer.next();
        var first = answer.getObject(1, OffsetDateTime.class);
        return first == null ? null : first.toInstant();
      }
    }
  }

  /** How many were refused since the last time that this was asked, for each reason. */
  public static SortedMap<RefusedWhy, Integer> noteRefused(Connection connection, UUID subject)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.refused_file SET noted = 'REFUSED'
            WHERE subject_id = ? AND noted IS NULL AND %s RETURNING why\
            """
                .formatted(COUNTS))) {
      change.setObject(1, subject);
      try (var answer = change.executeQuery()) {
        return count(answer);
      }
    }
  }

  /** How many were left out and not counted here before, whenever that was. */
  public static int noteLeftOut(Connection connection, UUID subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.refused_file SET noted = 'LEFT_OUT'
            WHERE subject_id = ? AND left_out_at IS NOT NULL AND noted IS DISTINCT FROM 'LEFT_OUT'\
            """)) {
      change.setObject(1, subject);
      return change.executeUpdate();
    }
  }

  private static SortedMap<RefusedWhy, Integer> count(ResultSet answer) throws SQLException {
    var found = new TreeMap<RefusedWhy, Integer>();
    while (answer.next()) {
      found.merge(RefusedWhy.valueOf(answer.getString(1)), 1, Integer::sum);
    }
    return found;
  }

  /** Nobody can see them any more, or what they were sent for ended. */
  public static void forget(Connection connection, UUID subject) throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.refused_file WHERE subject_id = ?")) {
      change.setObject(1, subject);
      change.executeUpdate();
    }
  }
}
