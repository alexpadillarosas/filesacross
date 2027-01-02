package com.filesacross.transfers.requests;

import com.filesacross.core.files.RefusedWhy;
import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * What {@link ReleaseWork} writes down about a Delivery: who works on the copies of its files now,
 * and that the practice has them. For the practice of the transaction.
 *
 * <p>It also says what is tried and since when, for the alert that it takes too long: to release
 * the files, or to delete copies of what can't be released.
 */
final class ReleaseRows {

  /**
   * @param since since when copies can exist, or null when there is none
   * @param until until when nobody but the one that copies now may, or null
   * @param nextAt before that it isn't tried again, or null
   */
  record Copying(Instant since, Instant until, int tries, Instant nextAt) {

    boolean isDue(Instant now) {
      return (until == null || !now.isBefore(until)) && (nextAt == null || !now.isBefore(nextAt));
    }
  }

  /**
   * What the practice got.
   *
   * @param leftOut why each file is missing that its sender left out. Null for a reason that only a
   *     later release knows
   */
  record Released(UUID delivery, Instant at, Instant sentAt, List<RefusedWhy> leftOut) {}

  /**
   * What came at one time.
   *
   * @param round which sending it was, from 1 on. One that the practice never got has a number too
   * @param leftOut as in {@link Released}
   */
  record Round(
      UUID delivery,
      int round,
      Instant at,
      String senderName,
      DeliveryKind kind,
      List<RefusedWhy> leftOut) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "Round " + round + " " + delivery;
    }
  }

  private ReleaseRows() {}

  private static final String ROUNDS =
      """
      SELECT id, round, released_at, sender_name, kind, left_out FROM transfers.delivery
      WHERE request_id = ? AND released_at IS NOT NULL ORDER BY round DESC\
      """;

  /** Everything that the practice got for a Request, the newest first. */
  static List<Round> rounds(Connection connection, UUID request) throws SQLException {
    return rounds(connection, request, ROUNDS);
  }

  /**
   * The same, and nobody else changes them until the end of the transaction. So whatever deletes
   * one of them can't begin between the look at it and the entry that says somebody got a file of
   * it.
   */
  static List<Round> holdRounds(Connection connection, UUID request) throws SQLException {
    return rounds(connection, request, ROUNDS + " FOR NO KEY UPDATE");
  }

  private static List<Round> rounds(Connection connection, UUID request, String sql)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Round>();
        while (answer.next()) {
          found.add(
              new Round(
                  answer.getObject(1, UUID.class),
                  answer.getInt(2),
                  moment(answer.getObject(3, OffsetDateTime.class)),
                  answer.getString(4),
                  Known.of(DeliveryKind.class, answer.getString(5)),
                  reasons(answer.getArray(6))));
        }
        return found;
      }
    }
  }

  /** Its row is held until the end of the transaction. Nothing for one that was released. */
  static Optional<Copying> hold(Connection connection, UUID delivery) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT copying_since, copy_until, copy_tries, copy_next_at FROM transfers.delivery
            WHERE id = ? AND released_at IS NULL FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, delivery);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Copying(
                    moment(answer.getObject(1, OffsetDateTime.class)),
                    moment(answer.getObject(2, OffsetDateTime.class)),
                    answer.getInt(3),
                    moment(answer.getObject(4, OffsetDateTime.class))))
            : Optional.empty();
      }
    }
  }

  private static List<RefusedWhy> reasons(Array stored) throws SQLException {
    return Stream.of((String[]) stored.getArray())
        .map(why -> Known.of(RefusedWhy.class, why))
        .toList();
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  private static final String TRYING =
      """
      trying_since = CASE WHEN trying = ? AND (trying = 'REMOVAL' OR trying_since >= sent_at)
        THEN trying_since ELSE ? END, trying = ?\
      """;

  /**
   * From now on only this run copies or deletes copies, until then. Its row is held.
   *
   * @param isRelease whether it copies, and doesn't only delete copies
   */
  static void begin(
      Connection connection, UUID delivery, UUID run, boolean isRelease, Instant now, Instant until)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET copying_since = coalesce(copying_since, ?), copy_run = ?,
              copy_until = ?, copy_next_at = NULL,\
            """
                + TRYING
                + " WHERE id = ?")) {
      var trying = isRelease ? "RELEASE" : "REMOVAL";
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, run);
      change.setObject(3, until.atOffset(ZoneOffset.UTC));
      change.setString(4, trying);
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.setString(6, trying);
      change.setObject(7, delivery);
      change.executeUpdate();
    }
  }

  /** From now on this run only deletes copies. */
  static void beginRemoval(Connection connection, UUID delivery, UUID run, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.delivery SET " + TRYING + " WHERE id = ? AND copy_run = ?")) {
      change.setString(1, "REMOVAL");
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setString(3, "REMOVAL");
      change.setObject(4, delivery);
      change.setObject(5, run);
      change.executeUpdate();
    }
  }

  /** Whether a run may go on. */
  enum Turn {
    YES,
    /** Its files aren't sent any more, or the Request doesn't wait for them. */
    NOT_WANTED,
    /** Another run took its place, or the Delivery is gone. This one must stop. */
    NOT_OURS
  }

  /** Moves the end of a run that is still the only one. */
  static Turn goOn(Connection connection, UUID delivery, UUID run, Instant until)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery d SET copy_until = ? FROM transfers.request r
            WHERE d.id = ? AND d.copy_run = ? AND r.id = d.request_id
            RETURNING d.state = 'SENT' AND %s\
            """
                .formatted(FilesStage.IS_CHECKED))) {
      change.setObject(1, until.atOffset(ZoneOffset.UTC));
      change.setObject(2, delivery);
      change.setObject(3, run);
      try (var answer = change.executeQuery()) {
        if (!answer.next()) {
          return Turn.NOT_OURS;
        }
        return answer.getBoolean(1) ? Turn.YES : Turn.NOT_WANTED;
      }
    }
  }

  /** How often it failed since it last worked. Zero when it is gone. */
  static int tries(Connection connection, UUID delivery) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT copy_tries FROM transfers.delivery WHERE id = ?")) {
      question.setObject(1, delivery);
      try (var answer = question.executeQuery()) {
        return answer.next() ? answer.getInt(1) : 0;
      }
    }
  }

  /** No run could begin. Nothing happens when somebody else works on it meanwhile. */
  static void couldNotBegin(
      Connection connection, UUID delivery, int tries, Instant now, Instant next)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET copy_tries = ?, copy_next_at = ?,
              trying = coalesce(trying, 'RELEASE'), trying_since = coalesce(trying_since, ?)
            WHERE id = ? AND released_at IS NULL AND (copy_until IS NULL OR copy_until <= ?)\
            """)) {
      change.setInt(1, tries);
      change.setObject(2, next.atOffset(ZoneOffset.UTC));
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.setObject(4, delivery);
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * This run stops. Copies can still exist.
   *
   * @param tries how often it has failed since it last worked
   * @param next when it can begin again, or null for at once
   */
  static void stop(Connection connection, UUID delivery, UUID run, int tries, Instant next)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET copy_run = NULL, copy_until = NULL, copy_tries = ?,
              copy_next_at = ?
            WHERE id = ? AND copy_run = ?\
            """)) {
      change.setInt(1, tries);
      change.setObject(
          2, next == null ? null : next.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(3, delivery);
      change.setObject(4, run);
      change.executeUpdate();
    }
  }

  /** This run deleted every copy. */
  static void noCopiesLeft(Connection connection, UUID delivery, UUID run) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET copying_since = NULL, copy_run = NULL, copy_until = NULL,
              copy_tries = 0, trying = NULL, trying_since = NULL
            WHERE id = ? AND copy_run = ?\
            """)) {
      change.setObject(1, delivery);
      change.setObject(2, run);
      change.executeUpdate();
    }
  }

  /** It passed everything, but can't be released now. Nobody needs to look each time. */
  static void lookAgain(Connection connection, UUID delivery, Instant next) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET copy_next_at = ?, copy_tries = 0, trying = NULL,
              trying_since = NULL
            WHERE id = ?\
            """)) {
      change.setObject(1, next.atOffset(ZoneOffset.UTC));
      change.setObject(2, delivery);
      change.executeUpdate();
    }
  }

  /**
   * With the address that the files came from, whose reader alone may see their names again.
   *
   * @return false when another run took its place. Then nothing may be released
   */
  static boolean release(
      Connection connection, UUID delivery, UUID run, List<RefusedWhy> leftOut, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.delivery SET released_at = ?, left_out = ?, copying_since = NULL,
              copy_run = NULL, copy_until = NULL, copy_next_at = NULL, trying = NULL,
              trying_since = NULL,
              came_mark = (SELECT r.sent_mark FROM transfers.request r WHERE r.id = request_id)
            WHERE id = ? AND copy_run = ? AND state = 'SENT'\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setArray(
          2, connection.createArrayOf("text", leftOut.stream().map(Enum::name).toArray()));
      change.setObject(3, delivery);
      change.setObject(4, run);
      return change.executeUpdate() == 1;
    }
  }

  /** What the practice got last for a Request. */
  static Optional<Released> released(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, released_at, sent_at, left_out FROM transfers.delivery
            WHERE request_id = ? AND released_at IS NOT NULL ORDER BY round DESC LIMIT 1\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Released(
                    answer.getObject(1, UUID.class),
                    moment(answer.getObject(2, OffsetDateTime.class)),
                    moment(answer.getObject(3, OffsetDateTime.class)),
                    reasons(answer.getArray(4))))
            : Optional.empty();
      }
    }
  }
}
