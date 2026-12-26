package com.filesacross.transfers.directory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/** The confirmed email addresses of Old Practices. Each has one at most. */
public final class Addresses {

  private Addresses() {}

  /**
   * Lets only one transaction at a time do something that depends on the address of an entry, until
   * it ends. Always taken after {@link com.filesacross.core.practices.PracticeLock}, and only when
   * nothing else is left to wait for, because every practice waits for the same one.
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
   * The one answer to whether a Request may go to an Old Practice. Whoever sends asks it in the
   * same transaction, after {@link #hold}, and sends only to the address in it.
   */
  public static SendingAddress of(Connection connection, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT e.needs_approval, a.address, EXISTS (
              SELECT FROM transfers.directory_call c WHERE c.entry_id = e.id AND c.state = 'WAITING')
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
   * For every practice, unless the entry has an address already.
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
