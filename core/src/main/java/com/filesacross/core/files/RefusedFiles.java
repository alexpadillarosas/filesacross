package com.filesacross.core.files;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;

/**
 * What is left of files that weren't accepted: their names and the reasons, for whoever sent them
 * and nobody else. Whoever changes one holds what it belongs to.
 */
public final class RefusedFiles {

  /**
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
      change.setString(6, inner);
      change.setObject(7, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * All of one subject, in the order in which they were added, without those in whose place another
   * file is being uploaded. When that one is given up, the sender hears of this one again.
   */
  public static List<Shown> of(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.id, r.name, r.size, r.why, r.inner_name, r.left_out_at FROM core.refused_file r
            WHERE r.subject_id = ? AND NOT EXISTS (SELECT FROM core.incoming_file f
              WHERE f.id = r.replaced_by AND f.state = 'UPLOADING')
            ORDER BY r.id\
            """)) {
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

  /** The sender goes on without it. The first time counts. */
  public static void leaveOut(Connection connection, UUID subject, UUID file, Instant now)
      throws SQLException {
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
   * A file takes the place of one that wasn't accepted. It counts only when it arrives.
   *
   * @param replaced nothing happens when it isn't one of the same subject
   */
  public static void replace(Connection connection, UUID replaced, UUID file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.refused_file SET replaced_by = ?
            WHERE id = ? AND subject_id = (SELECT subject_id FROM core.incoming_file WHERE id = ?)\
            """)) {
      change.setObject(1, file);
      change.setObject(2, replaced);
      change.setObject(3, file);
      change.executeUpdate();
    }
  }

  /** What it took the place of isn't missing any more. */
  static void arrived(Connection connection, UUID file) throws SQLException {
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
            WHERE subject_id = ? AND left_out_at IS NULL\
            """)) {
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
   * When the first of those was refused that the sender must still be asked about by email, or null
   * without one. After an email, a later one is asked about only when somebody has answered since:
   * whoever answers nothing gets one email.
   *
   * @param asked when the last email asked, or null
   */
  public static Instant unasked(Connection connection, UUID subject, Instant asked)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT min(refused_at) FILTER (WHERE left_out_at IS NULL
                AND (a.at IS NULL OR refused_at > a.at)),
              a.at IS NULL OR coalesce(bool_or(left_out_at >= a.at), false)
            FROM core.refused_file, (SELECT ?::timestamptz AS at) a
            WHERE subject_id = ? GROUP BY a.at\
            """)) {
      question.setObject(
          1, asked == null ? null : asked.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE);
      question.setObject(2, subject);
      try (var answer = question.executeQuery()) {
        if (!answer.next() || !answer.getBoolean(2)) {
          return null;
        }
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
            WHERE subject_id = ? AND noted IS NULL RETURNING why\
            """)) {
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
