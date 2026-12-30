package com.filesacross.transfers.directory;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** The confirmed email addresses of Old Practices. Each has one at most. */
public final class Addresses {

  /**
   * SQL: whether emails still go to the address "a". Two entries can have the same mailbox, and
   * what came back from it counts for both, also when the other one has another address by now.
   */
  public static final String IS_IN_USE =
      """
      NOT EXISTS (SELECT FROM transfers.directory_address b
        WHERE b.address = a.address AND b.problem IS NOT NULL)
        AND NOT EXISTS (SELECT FROM transfers.stopped_mailbox s WHERE s.address = a.address)\
      """;

  /**
   * SQL: the entries whose Requests are on hold at the moment of the parameter, because somebody
   * wants to replace their address. The one answer for everybody, also for a list. A proposal holds
   * only the Requests of its own entry, and not those of another one with the same mailbox. That is
   * D-83, open: for the other way, this gives those entries too.
   */
  public static final String ON_HOLD =
      "SELECT found_entry_id FROM transfers.entries_on_hold(?::timestamptz)";

  private Addresses() {}

  /**
   * Lets only one transaction at a time do something that depends on the address of an entry, until
   * it ends. Always taken after {@link com.filesacross.core.practices.PracticeLock}, and before a
   * SigningPack or a Request. Every practice waits for the same one, so it is held only shortly.
   *
   * <p>Whatever marks an entry as a possible duplicate must take it too, or a call could confirm an
   * address at the same moment. Today only a new entry is marked, which nobody can call yet.
   */
  public static void hold(Connection connection, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
      question.setString(1, "filesacross directory entry " + entry);
      question.execute();
    }
  }

  /**
   * Lets only one transaction at a time confirm this address or stop it, for whichever entry. Two
   * entries can have the same mailbox. Always taken last, after {@link #hold}.
   */
  static void holdMailbox(Connection connection, String email) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
      question.setString(1, "filesacross mailbox " + email);
      question.execute();
    }
  }

  /**
   * Whether emails to it came back or were marked as spam, for this entry or for another one, now
   * or before it was replaced.
   */
  static boolean isStopped(Connection connection, String email) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM transfers.directory_address WHERE address = ? AND problem IS NOT NULL
            UNION ALL SELECT 1 FROM transfers.stopped_mailbox WHERE address = ?\
            """)) {
      question.setString(1, email);
      question.setString(2, email);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** Whether somebody wants to replace its address, whoever that is. As {@link #ON_HOLD}. */
  static boolean isOnHold(Connection connection, UUID entry, Instant now) throws SQLException {
    try (var question = connection.prepareStatement("SELECT ? IN (" + ON_HOLD + ")")) {
      question.setObject(1, entry);
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /**
   * The address of an entry at one moment.
   *
   * @param mark stands for the confirmation, or null when it has none. See {@link #markOf}
   */
  public record Now(UUID mark, SendingAddress address) {}

  /** Only the answer of {@link #now}. */
  public static SendingAddress of(Connection connection, UUID entry, Instant now)
      throws SQLException {
    return now(connection, entry, now).address();
  }

  /**
   * The one answer to whether a Request may go to an Old Practice. Whoever sends asks it in the
   * same transaction, after {@link #hold}, and sends only to the address in it.
   *
   * <p>A problem comes before a proposal, so a proposal never makes something look alive that has
   * ended.
   *
   * <p>Both parts come from one statement. Asked one after the other, an approval between them
   * would give the new address together with the mark of the old one.
   */
  public static Now now(Connection connection, UUID entry, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.needs_approval, a.address, EXISTS (
              SELECT FROM transfers.directory_call c WHERE c.entry_id = e.id AND c.state = 'WAITING'),
              (SELECT min(b.problem) FROM (
                SELECT address, problem FROM transfers.directory_address
                UNION ALL SELECT address, problem FROM transfers.stopped_mailbox) b
                WHERE b.address = a.address),
              e.id IN (%s), a.mark
            FROM transfers.directory_entry e
              LEFT JOIN transfers.directory_address a ON a.entry_id = e.id
            WHERE e.id = ?\
            """
                .formatted(ON_HOLD))) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, entry);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? new Now(answer.getObject(6, UUID.class), read(answer))
            : new Now(null, SendingAddress.None.NOT_CONFIRMED);
      }
    }
  }

  private static SendingAddress read(ResultSet answer) throws SQLException {
    if (answer.getBoolean(1)) {
      return SendingAddress.None.POSSIBLE_DUPLICATE;
    }
    if (answer.getString(4) != null) {
      return SendingAddress.None.valueOf(answer.getString(4));
    }
    if (answer.getBoolean(5)) {
      return SendingAddress.None.CHANGE_PROPOSED;
    }
    if (answer.getString(2) != null) {
      return new SendingAddress.Confirmed(answer.getString(2));
    }
    return answer.getBoolean(3)
        ? SendingAddress.None.WAITS_FOR_SECOND_PERSON
        : SendingAddress.None.NOT_CONFIRMED;
  }

  /**
   * Whether the entry still has the confirmation of an address with this mark, and emails to it
   * arrive. An entry that may be there twice keeps it, and so does one with a proposal that nobody
   * has decided. So this is for whoever has heard from us at this address before, and {@link #of}
   * for everything new.
   *
   * <p>Never compare the text of an address for that. After a change and its reversal it is the
   * same one again, and what ended with the change must stay so.
   *
   * @param mark can be null, and then the answer is no
   */
  public static boolean isStillUsed(Connection connection, UUID entry, UUID mark)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.directory_address a WHERE a.entry_id = ? AND a.mark = ? AND "
                + IS_IN_USE)) {
      question.setObject(1, entry);
      question.setObject(2, mark, Types.OTHER);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * Stands for one confirmation of the address of an entry, or null when it has none. It is another
   * one when the address was replaced, also by one that it had before. It is random, because every
   * practice sees it.
   */
  public static UUID markOf(Connection connection, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT mark FROM transfers.directory_address WHERE entry_id = ?")) {
      question.setObject(1, entry);
      try (var answer = question.executeQuery()) {
        return answer.next() ? answer.getObject(1, UUID.class) : null;
      }
    }
  }

  /**
   * No practice sends to this address any more. When the entry has another one by now, that one
   * stays as it is, and only the mailbox is remembered, for other entries and for a reversal. The
   * database demands the report about an email of this practice. A complaint stays one.
   *
   * <p>Here the text counts, and not the mark: what comes back says something about the mailbox,
   * whichever confirmation it was used with.
   *
   * @return the mark of its confirmation, and nothing when it was stopped before
   */
  public static Optional<UUID> stop(
      Connection connection, UUID entry, String email, boolean isComplaint) throws SQLException {
    hold(connection, entry);
    holdMailbox(connection, email);
    var problem =
        (isComplaint ? SendingAddress.None.COMPLAINT : SendingAddress.None.RETURNED).name();
    if (!hasAddress(connection, entry, email)) {
      rememberStopped(connection, email, problem);
      return Optional.empty();
    }
    try (var change =
        connection.prepareStatement(
            """
            WITH before AS (
              SELECT entry_id, mark, problem FROM transfers.directory_address
              WHERE entry_id = ? AND address = ? AND (problem IS NULL OR problem = 'RETURNED' AND ?)
              FOR UPDATE)
            UPDATE transfers.directory_address a SET problem = ? FROM before b
            WHERE a.entry_id = b.entry_id RETURNING b.mark, b.problem IS NULL\
            """)) {
      change.setObject(1, entry);
      change.setString(2, email);
      change.setBoolean(3, isComplaint);
      change.setString(4, problem);
      try (var answer = change.executeQuery()) {
        return answer.next() && answer.getBoolean(2)
            ? Optional.of(answer.getObject(1, UUID.class))
            : Optional.empty();
      }
    }
  }

  private static boolean hasAddress(Connection connection, UUID entry, String email)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.directory_address WHERE entry_id = ? AND address = ?")) {
      question.setObject(1, entry);
      question.setString(2, email);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  private static void rememberStopped(Connection connection, String email, String problem)
      throws SQLException {
    try (var change = connection.prepareStatement("SELECT transfers.remember_late_report(?, ?)")) {
      change.setString(1, email);
      change.setString(2, problem);
      change.execute();
    }
  }

  /**
   * For every practice, unless the entry has an address already, also one from which emails come
   * back. To replace that one, somebody must check more than a call can (FR-9).
   *
   * @return whether this is its address now
   */
  static boolean confirm(Connection connection, UUID entry, String email) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.directory_address (entry_id, address) VALUES (?, ?)
            ON CONFLICT (entry_id) DO NOTHING\
            """)) {
      change.setObject(1, entry);
      change.setString(2, email);
      return change.executeUpdate() == 1;
    }
  }
}
