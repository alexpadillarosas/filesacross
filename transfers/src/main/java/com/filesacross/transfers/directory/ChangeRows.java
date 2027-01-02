package com.filesacross.transfers.directory;

import com.filesacross.core.people.Names;
import com.filesacross.transfers.directory.ProposedChange.ChangeState;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The proposals to replace an address in the database. Each transaction sees only those of its own
 * practice.
 */
final class ChangeRows {

  /** As it is stored. {@link ProposedChange.ChangeState} says more. */
  enum Stored {
    PENDING,
    APPROVED,
    REJECTED,
    TAKEN_BACK,
    TIMED_OUT,
    CANCELLED
  }

  /**
   * As it is stored.
   *
   * @param newMark of the new address, or null when it never was the one of the entry
   * @param secondBy the second person of the practice, or null
   * @param secondByPlatform the Super Admin as the second person, or null
   * @param platformBy the Super Admin after a second person of the practice, or null
   * @param isDoubtful whether the entry can be there twice, so that nobody can approve it now
   */
  record Row(
      UUID id,
      UUID entry,
      String phone,
      NewCall call,
      String oldEmail,
      UUID oldMark,
      UUID newMark,
      UUID proposedBy,
      Instant proposedAt,
      Instant remindAt,
      Instant remindedAt,
      Instant decideBy,
      UUID secondBy,
      UUID secondByPlatform,
      UUID platformBy,
      Stored state,
      Instant endedAt,
      boolean isReversed,
      boolean isDoubtful) {

    /** From then on it holds nothing up, also before a job has written that down. */
    boolean isOver(Instant now) {
      return state == Stored.PENDING && !now.isBefore(decideBy);
    }

    boolean isPending(Instant now) {
      return state == Stored.PENDING && !isOver(now);
    }

    ChangeState shown(Instant now, boolean onlySuperAdmin) {
      if (isOver(now)) {
        return ChangeState.TIMED_OUT;
      }
      return switch (state) {
        case PENDING ->
            secondBy != null || onlySuperAdmin
                ? ChangeState.WAITS_FOR_SUPER_ADMIN
                : ChangeState.WAITING;
        case APPROVED -> isReversed ? ChangeState.REVERSED : ChangeState.APPROVED;
        case REJECTED -> ChangeState.REJECTED;
        case TAKEN_BACK -> ChangeState.TAKEN_BACK;
        case TIMED_OUT -> ChangeState.TIMED_OUT;
        case CANCELLED -> ChangeState.CANCELLED;
      };
    }
  }

  /** The address of an entry as it is now. */
  record Current(String email, UUID mark) {}

  private static final String SELECT =
      """
      SELECT c.id, c.entry_id, c.phone, c.listing, c.new_address, c.old_address, c.old_mark,
        c.new_mark, c.proposed_by, c.proposed_at, c.remind_at, c.reminded_at, c.decide_by,
        c.second_by, c.second_by_platform, c.platform_by, c.state, c.ended_at,
        c.reversed_at IS NOT NULL, e.needs_approval
      FROM transfers.address_change c JOIN transfers.directory_entry e ON e.id = c.entry_id\s\
      """;

  private ChangeRows() {}

  static Optional<Row> ofForm(Connection connection, UUID form) throws SQLException {
    return first(connection, "WHERE c.form_id = ?", form);
  }

  static Optional<Row> withId(Connection connection, UUID id) throws SQLException {
    return first(connection, "WHERE c.id = ?", id);
  }

  /** The one that waits, or else the newest one. */
  static Optional<Row> lastFor(Connection connection, UUID entry) throws SQLException {
    return first(
        connection,
        """
        WHERE c.entry_id = ? ORDER BY c.state = 'PENDING' DESC, c.proposed_at DESC, c.id DESC
        LIMIT 1\
        """,
        entry);
  }

  /** Those of the practice that nobody has decided, the oldest first. */
  static List<Row> pending(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            SELECT + "WHERE c.state = 'PENDING' ORDER BY c.proposed_at, c.id")) {
      return read(question);
    }
  }

  /**
   * Those of them about which a second person of the practice can say something, and that this
   * person didn't propose.
   */
  static List<Row> toDecide(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement(
            SELECT
                + """
                WHERE c.state = 'PENDING' AND c.second_by IS NULL
                  AND NOT e.needs_approval AND e.same_as IS NULL AND NOT e.is_rejected
                  AND NOT transfers.is_same_person(c.proposed_by, ?)
                ORDER BY c.proposed_at, c.id\
                """)) {
      question.setObject(1, person);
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
                answer.getString(6),
                answer.getObject(7, UUID.class),
                answer.getObject(8, UUID.class),
                answer.getObject(9, UUID.class),
                momentIn(answer, 10),
                momentIn(answer, 11),
                momentIn(answer, 12),
                momentIn(answer, 13),
                answer.getObject(14, UUID.class),
                answer.getObject(15, UUID.class),
                answer.getObject(16, UUID.class),
                Stored.valueOf(answer.getString(17)),
                momentIn(answer, 18),
                answer.getBoolean(19),
                answer.getBoolean(20)));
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
   * @param asker whoever asks, also the Super Admin
   * @param onlySuperAdmin whether nobody of a practice decides now
   */
  static List<ProposedChange> shown(
      Connection connection, List<Row> rows, UUID asker, Instant now, boolean onlySuperAdmin)
      throws SQLException {
    var entries = DirectoryRows.withIds(connection, rows.stream().map(Row::entry).toList());
    var names =
        Names.of(
            connection,
            rows.stream()
                .flatMap(row -> Stream.of(row.proposedBy(), row.secondBy()))
                .filter(Objects::nonNull)
                .distinct()
                .toList());
    Set<UUID> ofAsker = new HashSet<>();
    for (var person : rows.stream().map(Row::proposedBy).distinct().toList()) {
      if (isSamePerson(connection, person, asker)) {
        ofAsker.add(person);
      }
    }
    var shown = new ArrayList<ProposedChange>();
    for (var row : rows) {
      shown.add(
          new ProposedChange(
              row.id(),
              entries.get(row.entry()),
              row.phone(),
              row.call().listing(),
              row.oldEmail(),
              row.call().email(),
              names.get(row.proposedBy()),
              row.proposedAt(),
              ofAsker.contains(row.proposedBy()),
              row.shown(now, onlySuperAdmin),
              row.isDoubtful(),
              row.decideBy(),
              row.secondBy() == null ? null : names.get(row.secondBy()),
              row.secondByPlatform() != null || row.platformBy() != null,
              row.isOver(now) ? row.decideBy() : row.endedAt()));
    }
    return shown;
  }

  /**
   * Whether two accounts belong to one person, also when one of them is the Super Admin, whom
   * {@link com.filesacross.core.people.SamePerson} can't see.
   */
  static boolean isSamePerson(Connection connection, UUID one, UUID other) throws SQLException {
    return isTrue(connection, "SELECT transfers.is_same_person(?, ?)", one, other);
  }

  /**
   * Whether another practice still waits for something from this entry or can send it again,
   * whatever address it went to, or a change of this entry was reversed before.
   */
  static boolean isRisky(Connection connection, Row change) throws SQLException {
    return isTrue(
        connection,
        "SELECT transfers.has_reversed_change(?) OR transfers.other_practice_waits_for(?, ?, ?)",
        change.entry(),
        change.entry(),
        change.oldMark(),
        change.oldEmail());
  }

  /**
   * Whether an address that got one mark is there, or there again, with the other one: every change
   * since then was reversed, by whichever practice it was.
   *
   * @param later can be null, and then the answer is no
   */
  static boolean isMarkSince(Connection connection, UUID earlier, UUID later) throws SQLException {
    return isTrue(connection, "SELECT transfers.is_mark_since(?::uuid, ?::uuid)", earlier, later);
  }

  private static boolean isTrue(Connection connection, String sql, Object... values)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      for (var i = 0; i < values.length; i++) {
        question.setObject(i + 1, values[i]);
      }
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /** Whether this is an address of the practice itself, or of somebody in it, now or before. */
  static boolean isOwnEmail(Connection connection, String email) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.person WHERE email = ? AND practice_id = core.current_practice()
            UNION ALL SELECT 1 FROM core.reply_inbox WHERE address = ?
            UNION ALL SELECT 1 FROM core.practice_identity WHERE reply_inbox = ?\
            """)) {
      question.setString(1, email);
      question.setString(2, email);
      question.setString(3, email);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  static Optional<Current> current(Connection connection, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT address, mark FROM transfers.directory_address WHERE entry_id = ?")) {
      question.setObject(1, entry);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(new Current(answer.getString(1), answer.getObject(2, UUID.class)))
            : Optional.empty();
      }
    }
  }

  /**
   * @return false when one waits for this entry already, of whichever practice
   */
  static boolean add(
      Connection connection,
      UUID id,
      UUID form,
      DirectoryEntry entry,
      NewCall call,
      Current replaced,
      UUID proposer,
      Instant now,
      Instant remindAt,
      Instant decideBy)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.address_change (id, form_id, entry_id, phone, listing, new_address,
              old_address, old_mark, proposed_by, proposed_at, remind_at, decide_by, state)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')
            ON CONFLICT (entry_id) WHERE state = 'PENDING' DO NOTHING\
            """)) {
      change.setObject(1, id);
      change.setObject(2, form);
      change.setObject(3, entry.id());
      change.setString(4, entry.phone());
      change.setString(5, call.listing());
      change.setString(6, call.email());
      change.setString(7, replaced.email());
      change.setObject(8, replaced.mark());
      change.setObject(9, proposer);
      change.setObject(10, now.atOffset(ZoneOffset.UTC));
      change.setObject(11, remindAt.atOffset(ZoneOffset.UTC));
      change.setObject(12, decideBy.atOffset(ZoneOffset.UTC));
      return change.executeUpdate() == 1;
    }
  }

  /** Who decided. At most one of these is somebody. */
  record Decider(UUID second, UUID secondOfPlatform, UUID platform) {
    static final Decider NOBODY = new Decider(null, null, null);
  }

  /**
   * Writes down a decision about one that waits.
   *
   * @param to {@link Stored#PENDING} when the Super Admin must decide too
   * @param at when it ended, or when the second person approved it
   */
  static void decide(Connection connection, UUID id, Stored to, Instant at, Decider by)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.address_change
            SET second_by = coalesce(second_by, ?), second_by_platform = coalesce(second_by_platform, ?),
              second_at = CASE WHEN ? THEN ? ELSE second_at END,
              platform_by = ?, platform_at = CASE WHEN ? THEN ?::timestamptz END,
              state = ?, ended_at = CASE WHEN ? THEN ?::timestamptz END
            WHERE id = ? AND state = 'PENDING'\
            """)) {
      var moment = at.atOffset(ZoneOffset.UTC);
      change.setObject(1, by.second(), Types.OTHER);
      change.setObject(2, by.secondOfPlatform(), Types.OTHER);
      change.setBoolean(3, by.second() != null || by.secondOfPlatform() != null);
      change.setObject(4, moment);
      change.setObject(5, by.platform(), Types.OTHER);
      change.setBoolean(6, by.platform() != null);
      change.setObject(7, moment);
      change.setString(8, to.name());
      change.setBoolean(9, to != Stored.PENDING);
      change.setObject(10, moment);
      change.setObject(11, id);
      onlyOne(change);
    }
  }

  /**
   * The entry has another address from now on. The database takes that only for a proposal that was
   * approved, or reversed, just before. A mailbox that was stopped, or is for another entry that
   * has it, comes back as that.
   *
   * @param day when somebody phoned, or null for an earlier address, of which nobody kept it
   * @return the new mark
   */
  static UUID replace(Connection connection, UUID entry, UUID mark, String email, LocalDate day)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.directory_address SET address = ?,
              problem = (SELECT min(b.problem) FROM (
                SELECT address, problem FROM transfers.directory_address
                UNION ALL SELECT address, problem FROM transfers.stopped_mailbox) b
                WHERE b.address = ?)
            WHERE entry_id = ? AND mark = ? RETURNING mark\
            """)) {
      change.setString(1, email);
      change.setString(2, email);
      change.setObject(3, entry);
      change.setObject(4, mark);
      try (var answer = change.executeQuery()) {
        if (!answer.next()) {
          throw new IllegalStateException("The address is another one");
        }
        var changed = answer.getObject(1, UUID.class);
        if (day != null) {
          noteDay(connection, entry, day);
        }
        return changed;
      }
    }
  }

  /**
   * The database forgets the day with the address, because a release from before doesn't say it.
   */
  private static void noteDay(Connection connection, UUID entry, LocalDate day)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.directory_address SET confirmed_on = ? WHERE entry_id = ?")) {
      change.setObject(1, day);
      change.setObject(2, entry);
      onlyOne(change);
    }
  }

  static void noteNewMark(Connection connection, UUID id, UUID mark) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.address_change SET new_mark = ? WHERE id = ?")) {
      change.setObject(1, mark);
      change.setObject(2, id);
      onlyOne(change);
    }
  }

  /** It was wrong. The database rejects whatever waits for the entry with it, in every practice. */
  static void reverse(Connection connection, UUID id, UUID superAdmin, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.address_change SET reversed_by = ?, reversed_at = ?
            WHERE id = ? AND reversed_at IS NULL\
            """)) {
      change.setObject(1, superAdmin);
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setObject(3, id);
      onlyOne(change);
    }
  }

  static void noteRestoredMark(Connection connection, UUID id, UUID mark) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.address_change SET restored_mark = ? WHERE id = ?")) {
      change.setObject(1, mark);
      change.setObject(2, id);
      onlyOne(change);
    }
  }

  static void noteReminded(Connection connection, UUID id, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.address_change SET reminded_at = ? WHERE id = ?")) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      onlyOne(change);
    }
  }

  private static void onlyOne(PreparedStatement change) throws SQLException {
    if (change.executeUpdate() != 1) {
      throw new IllegalStateException("This proposal isn't as it was found");
    }
  }

  /**
   * What a job must remind of or end, of every practice, in the order of their IDs.
   *
   * @param after the one after which to go on, or null for the beginning
   * @param entry only for this one, or null for all
   */
  static List<Changes.Due> due(Connection connection, Instant now, UUID after, UUID entry)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM transfers.find_due_changes(?, ?, ?)")) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, after, Types.OTHER);
      question.setObject(3, entry, Types.OTHER);
      try (var answer = question.executeQuery()) {
        var due = new ArrayList<Changes.Due>();
        while (answer.next()) {
          due.add(
              new Changes.Due(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)));
        }
        return due;
      }
    }
  }

  /**
   * @param requests how many went to the address that is replaced and are open, or, once it was
   *     replaced, how many went to the new one
   * @param practices of how many practices those are
   */
  record Found(UUID id, UUID practice, int requests, int practices) {}

  /**
   * Of every practice. Only in a transaction of the platform.
   *
   * @param waiting those that nobody has decided, the oldest first, or else all others, the newest
   *     first
   * @param before the one after which to go on, or null for the beginning
   */
  static List<Found> ofEveryPractice(Connection connection, boolean waiting, UUID before, int most)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT found_id, found_practice_id, found_requests, found_practices
            FROM transfers.list_address_changes(?, ?, ?)\
            """)) {
      question.setBoolean(1, waiting);
      question.setObject(2, before, Types.OTHER);
      question.setInt(3, most);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Found>();
        while (answer.next()) {
          found.add(
              new Found(
                  answer.getObject(1, UUID.class),
                  answer.getObject(2, UUID.class),
                  answer.getInt(3),
                  answer.getInt(4)));
        }
        return found;
      }
    }
  }

  /** Whether another entry has this address now. */
  static boolean isOfAnother(Connection connection, UUID entry, String email) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.directory_address WHERE address = ? AND entry_id <> ?")) {
      question.setString(1, email);
      question.setObject(2, entry);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }
}
