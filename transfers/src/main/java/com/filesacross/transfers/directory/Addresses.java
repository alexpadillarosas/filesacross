package com.filesacross.transfers.directory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/** The confirmed email addresses of Old Practices. Each has one at most. */
public final class Addresses {

  /**
   * SQL: whether emails still go to the address "a". Two entries can have the same mailbox, and
   * what came back from it counts for both.
   */
  public static final String IS_IN_USE =
      """
      NOT EXISTS (SELECT FROM transfers.directory_address b
        WHERE b.address = a.address AND b.problem IS NOT NULL)\
      """;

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

  /** Whether emails to it came back or were marked as spam, for this entry or for another one. */
  static boolean isStopped(Connection connection, String email) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.directory_address WHERE address = ? AND problem IS NOT NULL")) {
      question.setString(1, email);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * The one answer to whether a Request may go to an Old Practice. Whoever sends asks it in the
   * same transaction, after {@link #hold}, and sends only to the address in it.
   */
  public static SendingAddress of(Connection connection, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.needs_approval, a.address, EXISTS (
              SELECT FROM transfers.directory_call c WHERE c.entry_id = e.id AND c.state = 'WAITING'),
              (SELECT min(b.problem) FROM transfers.directory_address b
                WHERE b.address = a.address)
            FROM transfers.directory_entry e
              LEFT JOIN transfers.directory_address a ON a.entry_id = e.id
            WHERE e.id = ?\
            """)) {
      question.setObject(1, entry);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return SendingAddress.None.NOT_CONFIRMED;
        }
        if (answer.getBoolean(1)) {
          return SendingAddress.None.POSSIBLE_DUPLICATE;
        }
        if (answer.getString(4) != null) {
          return SendingAddress.None.valueOf(answer.getString(4));
        }
        if (answer.getString(2) != null) {
          return new SendingAddress.Confirmed(answer.getString(2));
        }
        return answer.getBoolean(3)
            ? SendingAddress.None.WAITS_FOR_SECOND_PERSON
            : SendingAddress.None.NOT_CONFIRMED;
      }
    }
  }

  /**
   * Whether it is still the confirmed address of the entry, and emails to it arrive. An entry that
   * may be there twice keeps it. So this is for whoever has heard from us at this address before,
   * and {@link #of} for everything new.
   *
   * @param address can be null, and then the answer is no
   */
  public static boolean isStillUsed(Connection connection, UUID entry, String address)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.directory_address a WHERE a.entry_id = ? AND a.address = ? AND "
                + IS_IN_USE)) {
      question.setObject(1, entry);
      question.setString(2, address);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * Stands for one confirmation of the address of an entry, or null when it has none. It is another
   * one when the same address was confirmed again. It is random, because every practice sees it.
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
   * No practice sends to this address any more. Nothing happens when the entry has another one by
   * now. The database demands the report about an email of this practice. A complaint stays one.
   *
   * @return the mark that its confirmation had until now, and nothing when it was stopped before
   */
  public static Optional<UUID> stop(
      Connection connection, UUID entry, String email, boolean isComplaint) throws SQLException {
    hold(connection, entry);
    holdMailbox(connection, email);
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
      change.setString(
          4, (isComplaint ? SendingAddress.None.COMPLAINT : SendingAddress.None.RETURNED).name());
      try (var answer = change.executeQuery()) {
        return answer.next() && answer.getBoolean(2)
            ? Optional.of(answer.getObject(1, UUID.class))
            : Optional.empty();
      }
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
