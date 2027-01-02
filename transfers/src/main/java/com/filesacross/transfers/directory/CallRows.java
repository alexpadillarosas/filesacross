package com.filesacross.transfers.directory;

import com.filesacross.core.people.Names;
import com.filesacross.core.people.SamePerson;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.RecordedCall.CallState;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The calls to Old Practices in the database. Each transaction sees only those of its own practice.
 */
final class CallRows {

  private static final Duration DAY = Duration.ofDays(1);

  /**
   * As it is stored.
   *
   * @param decidedBy the second person of the practice, or null
   * @param decidedByPlatform the Super Admin as the second person, or null
   * @param aboutMark the confirmation of the address that it is about, because emails to it came
   *     back. Null when the entry had no address
   * @param isOver whether it can't be decided any more: another practice was faster, or it is about
   *     an earlier confirmation
   * @param isDoubtful whether the entry can be there twice, so that nobody can confirm it now
   */
  record Row(
      UUID id,
      UUID entry,
      String phone,
      NewCall call,
      UUID calledBy,
      Instant calledAt,
      CallState state,
      Instant endedAt,
      UUID decidedBy,
      UUID decidedByPlatform,
      UUID aboutMark,
      boolean isOver,
      boolean isDoubtful) {

    /** One that waits can be over although no row says so. */
    CallState stateNow() {
      return state == CallState.WAITING && isOver ? CallState.OVERTAKEN : state;
    }
  }

  /**
   * SQL: whether the address "a" of the entry leaves nothing to decide about the call "c". The
   * function that lists the calls of every practice has the same.
   */
  private static final String IS_OVER =
      """
      CASE WHEN c.about_mark IS NULL THEN a.entry_id IS NOT NULL
        ELSE (a.mark = c.about_mark AND a.problem IS NOT NULL) IS NOT TRUE END\
      """;

  private static final String SELECT =
      """
      SELECT c.id, c.entry_id, c.phone, c.listing, c.address, c.called_by, c.called_at, c.state,
        c.ended_at, c.decided_by, c.decided_by_platform, c.about_mark, %s,
        e.needs_approval
      FROM transfers.directory_call c JOIN transfers.directory_entry e ON e.id = c.entry_id
        LEFT JOIN transfers.directory_address a ON a.entry_id = c.entry_id\s\
      """
          .formatted(IS_OVER);

  /**
   * SQL: whether a call of the practice about an entry waits for somebody's decision.
   *
   * @param entry as SQL
   */
  static String isWaiting(String entry) {
    return """
    EXISTS (SELECT FROM transfers.directory_call c
        LEFT JOIN transfers.directory_address a ON a.entry_id = c.entry_id
      WHERE c.entry_id = %s AND c.state = 'WAITING' AND NOT (%s))\
    """
        .formatted(entry, IS_OVER);
  }

  private CallRows() {}

  static Optional<Row> ofForm(Connection connection, UUID form) throws SQLException {
    return first(connection, "WHERE c.form_id = ?", form);
  }

  static Optional<Row> withId(Connection connection, UUID id) throws SQLException {
    return first(connection, "WHERE c.id = ?", id);
  }

  /** The one that waits, also when it is over. */
  static Optional<Row> waitingFor(Connection connection, UUID entry) throws SQLException {
    return first(connection, "WHERE c.entry_id = ? AND c.state = 'WAITING'", entry);
  }

  /** The one that waits, or else the one that gave the address, or else the last one. */
  static Optional<Row> lastFor(Connection connection, UUID entry) throws SQLException {
    return first(
        connection,
        """
        WHERE c.entry_id = ? ORDER BY c.state = 'WAITING' DESC, c.state = 'CONFIRMED' DESC,
          c.called_at DESC, c.id DESC LIMIT 1\
        """,
        entry);
  }

  /**
   * Those that wait for a second person, the oldest first.
   *
   * @param before the call after which to go on, or null for the beginning
   */
  static List<Row> waiting(Connection connection, UUID before, int most) throws SQLException {
    try (var question =
        connection.prepareStatement(
            SELECT
                + """
                WHERE c.state = 'WAITING' AND NOT (%s)
                  AND (?::uuid IS NULL OR (c.called_at, c.id) >
                    (SELECT b.called_at, b.id FROM transfers.directory_call b WHERE b.id = ?))
                ORDER BY c.called_at, c.id LIMIT ?\
                """
                    .formatted(IS_OVER))) {
      question.setObject(1, before, Types.OTHER);
      question.setObject(2, before, Types.OTHER);
      question.setInt(3, most);
      return read(question);
    }
  }

  /**
   * Those that a second person of the practice can decide about now, the oldest first: the entry is
   * one that can be used, and nobody at the Old Practice marked our emails as spam. {@link
   * Calls#decide} has the same rules.
   */
  static List<Row> toDecide(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            SELECT
                + """
                WHERE c.state = 'WAITING' AND NOT (%s)
                  AND NOT e.needs_approval AND e.same_as IS NULL AND NOT e.is_rejected
                  AND (c.about_mark IS NULL OR NOT EXISTS (
                    SELECT FROM transfers.directory_address b
                    WHERE b.address = a.address AND b.problem = 'COMPLAINT')
                    AND NOT EXISTS (SELECT FROM transfers.stopped_mailbox s
                      WHERE s.address = a.address AND s.problem = 'COMPLAINT'))
                ORDER BY c.called_at, c.id\
                """
                    .formatted(IS_OVER))) {
      return read(question);
    }
  }

  static List<Row> withIds(Connection connection, Collection<UUID> ids) throws SQLException {
    try (var question = connection.prepareStatement(SELECT + "WHERE c.id = ANY (?)")) {
      question.setArray(1, connection.createArrayOf("uuid", ids.toArray()));
      return read(question);
    }
  }

  private static Optional<Row> first(Connection connection, String which, UUID value)
      throws SQLException {
    try (var question = connection.prepareStatement(SELECT + which)) {
      question.setObject(1, value);
      return read(question).stream().findFirst();
    }
  }

  private static List<Row> read(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      var rows = new ArrayList<Row>();
      while (answer.next()) {
        rows.add(
            new Row(
                answer.getObject(1, UUID.class),
                answer.getObject(2, UUID.class),
                answer.getString(3),
                new NewCall(answer.getString(4), answer.getString(5)),
                answer.getObject(6, UUID.class),
                momentIn(answer, 7),
                CallState.valueOf(answer.getString(8)),
                momentIn(answer, 9),
                answer.getObject(10, UUID.class),
                answer.getObject(11, UUID.class),
                answer.getObject(12, UUID.class),
                answer.getBoolean(13),
                answer.getBoolean(14)));
      }
      return rows;
    }
  }

  private static Instant momentIn(ResultSet answer, int column) throws SQLException {
    var moment = answer.getObject(column, OffsetDateTime.class);
    return moment == null ? null : moment.toInstant();
  }

  /**
   * With the names of the people and with the entries, in the same order.
   *
   * @param asker whoever asks, or nobody when it isn't somebody of this practice
   */
  static List<RecordedCall> shown(Connection connection, List<Row> rows, Optional<UUID> asker)
      throws SQLException {
    var entries = DirectoryRows.withIds(connection, rows.stream().map(Row::entry).toList());
    var names =
        Names.of(
            connection,
            rows.stream()
                .flatMap(row -> Stream.of(row.calledBy(), row.decidedBy()))
                .filter(person -> person != null)
                .distinct()
                .toList());
    var isOfAsker =
        asker.isEmpty()
            ? Set.<UUID>of()
            : SamePerson.among(
                connection, rows.stream().map(Row::calledBy).distinct().toList(), asker.get());
    var shown = new ArrayList<RecordedCall>();
    for (var row : rows) {
      shown.add(
          new RecordedCall(
              row.id(),
              entries.get(row.entry()),
              row.phone(),
              row.call().listing(),
              row.call().email(),
              names.get(row.calledBy()),
              row.calledAt(),
              isOfAsker.contains(row.calledBy()),
              row.stateNow(),
              row.isDoubtful(),
              row.endedAt(),
              names.get(row.decidedBy()),
              row.decidedByPlatform() != null));
    }
    return shown;
  }

  /**
   * Nothing when the practice can record another one now, or else the moment when it can. A
   * proposal to replace an address is a call, too.
   */
  static Optional<Instant> waitUntil(Connection connection, Instant now) throws SQLException {
    var limit = SettingValues.count(connection, Setting.SHARED_ENTRY_CALLS_PER_DAY);
    try (var question =
        connection.prepareStatement(
            """
            SELECT called_at FROM (
              SELECT called_at FROM transfers.directory_call
              UNION ALL SELECT proposed_at FROM transfers.address_change) c WHERE called_at > ?
            ORDER BY called_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, now.minus(DAY).atOffset(ZoneOffset.UTC));
      question.setInt(2, limit - 1);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(momentIn(answer, 1).plus(DAY)) : Optional.empty();
      }
    }
  }

  /**
   * @param needsSecond whether somebody else must decide about it
   * @param aboutMark as in {@link Row}
   * @param state anything else than WAITING ends it at once
   */
  static void add(
      Connection connection,
      UUID id,
      UUID form,
      DirectoryEntry entry,
      NewCall call,
      UUID caller,
      Instant now,
      boolean needsSecond,
      UUID aboutMark,
      CallState state)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.directory_call (id, form_id, entry_id, phone, listing, address,
              called_by, called_at, needs_second, state, ended_at, about_mark)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      var moment = now.atOffset(ZoneOffset.UTC);
      change.setObject(1, id);
      change.setObject(2, form);
      change.setObject(3, entry.id());
      change.setString(4, entry.phone());
      change.setString(5, call.listing());
      change.setString(6, call.email());
      change.setObject(7, caller);
      change.setObject(8, moment);
      change.setBoolean(9, needsSecond);
      change.setString(10, state.name());
      change.setObject(
          11, state == CallState.WAITING ? null : moment, Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(12, aboutMark, Types.OTHER);
      change.executeUpdate();
    }
  }

  /**
   * One that waits.
   *
   * @param person the second person of the practice, or null
   * @param superAdmin the Super Admin as the second person, or null
   */
  static void end(
      Connection connection, UUID id, CallState state, Instant now, UUID person, UUID superAdmin)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.directory_call
            SET state = ?, ended_at = ?, decided_by = ?, decided_by_platform = ?
            WHERE id = ? AND state = 'WAITING'\
            """)) {
      change.setString(1, state.name());
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setObject(3, person, Types.OTHER);
      change.setObject(4, superAdmin, Types.OTHER);
      change.setObject(5, id);
      if (change.executeUpdate() != 1) {
        throw new IllegalStateException("This call doesn't wait");
      }
    }
  }

  /** Which practice it belongs to is the first thing to know about it. */
  record Found(UUID id, UUID practice) {}

  /**
   * Of every practice. Only in a transaction of the platform.
   *
   * @param waiting those that wait for a second person, the oldest first, or else all others, the
   *     newest first
   * @param before the call after which to go on, or null for the beginning
   */
  static List<Found> ofEveryPractice(Connection connection, boolean waiting, UUID before, int most)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT found_id, found_practice_id FROM transfers.list_directory_calls(?, ?, ?)\
            """)) {
      question.setBoolean(1, waiting);
      question.setObject(2, before, Types.OTHER);
      question.setInt(3, most);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Found>();
        while (answer.next()) {
          found.add(new Found(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)));
        }
        return found;
      }
    }
  }
}
