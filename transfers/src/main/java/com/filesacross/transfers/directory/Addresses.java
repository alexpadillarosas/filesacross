package com.filesacross.transfers.directory;

import com.filesacross.core.email.EmailReports;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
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
  public static final String ON_HOLD = onHoldAt("?::timestamptz");

  /**
   * SQL: the same at another moment.
   *
   * @param moment as SQL
   */
  public static String onHoldAt(String moment) {
    return "SELECT found_entry_id FROM transfers.entries_on_hold(" + moment + ")";
  }

  private Addresses() {}

  /**
   * Lets only one transaction at a time do something that depends on the address of an entry, until
   * it ends. Always taken after {@link com.filesacross.core.practices.PracticeLock}, and before a
   * SigningPack or a Request. Every practice waits for the same one, so it is held only shortly.
   *
   * <p>Whatever marks an entry as a possible duplicate, or decides about one, must take it too, or
   * a call could confirm an address at the same moment. Only a new entry is marked, which nobody
   * can call yet. {@link EntryDecisions} decides. Whoever needs two takes them with the method
   * below.
   */
  public static void hold(Connection connection, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
      question.setString(1, "filesacross directory entry " + entry);
      question.execute();
    }
  }

  /** The same for several, always in the same order, so that nobody waits for each other. */
  public static void holdAll(Connection connection, Collection<UUID> entries) throws SQLException {
    for (var entry : new TreeSet<>(entries)) {
      hold(connection, entry);
    }
  }

  /**
   * Lets only one transaction at a time confirm this address or stop it, for whichever entry. Two
   * entries can have the same mailbox. Whoever counts what goes to it takes it too. Always taken
   * last, after {@link #hold}.
   */
  public static void holdMailbox(Connection connection, String email) throws SQLException {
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
   * @param confirmedOn the day when somebody phoned for it, or null when it isn't known. That every
   *     practice may see it is D-85, open
   */
  public record Now(UUID mark, SendingAddress address, LocalDate confirmedOn) {}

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
              e.id IN (%s), a.mark, a.confirmed_on, e.same_as IS NOT NULL, e.is_rejected
            FROM transfers.directory_entry e
              LEFT JOIN transfers.directory_address a ON a.entry_id = e.id
            WHERE e.id = ?\
            """
                .formatted(ON_HOLD))) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, entry);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? new Now(
                answer.getObject(6, UUID.class), read(answer), answer.getObject(7, LocalDate.class))
            : new Now(null, SendingAddress.None.NOT_CONFIRMED, null);
      }
    }
  }

  private static SendingAddress read(ResultSet answer) throws SQLException {
    if (answer.getBoolean(8)) {
      return SendingAddress.None.MERGED;
    }
    if (answer.getBoolean(9)) {
      return SendingAddress.None.REJECTED;
    }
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
   * One email that went to an Old Practice.
   *
   * @param mark of the address at that moment
   */
  public record Sending(UUID entry, String email, UUID mark, Instant at) {}

  /** The confirmation of the address of an entry that ended, or was stopped. */
  public record Confirmation(UUID entry, UUID mark) {}

  /**
   * Whether an email that ended like this stops the address for every practice. This is D-66, open:
   * a full mailbox stops it too. The database has the same list.
   */
  public static boolean stopsAddress(EmailReports.Kind kind) {
    return switch (kind) {
      case RETURNED, NO_MAILBOX, COMPLAINT -> true;
      case DELAYED, DELIVERED, NOT_TRIED -> false;
    };
  }

  /**
   * No practice sends to this address any more, for whichever entry has it. The database demands
   * the report about an email of this practice. A complaint stays one.
   *
   * <p>When the entry has another address by now, that one stays as it is. Its earlier mailbox is
   * stopped all the same, for other entries and for a reversal. Only when somebody confirmed that
   * mailbox since the email was sent, the report says nothing new, and nothing happens. That
   * somebody marked an email as spam is new until the Super Admin confirms the mailbox.
   *
   * @return what was stopped by this, and what was stopped before and is spam only now. With it the
   *     confirmation that the email went to, when its entry has another address by now
   */
  public static List<Confirmation> stop(Connection connection, Sending sending, boolean isComplaint)
      throws SQLException {
    hold(connection, sending.entry());
    holdMailbox(connection, sending.email());
    if (!isOfNow(connection, sending, isComplaint)) {
      return List.of();
    }
    var problem =
        (isComplaint ? SendingAddress.None.COMPLAINT : SendingAddress.None.RETURNED).name();
    var stopped = new ArrayList<Confirmation>();
    if (!hasAddress(connection, sending.entry(), sending.email())
        && !isRemembered(connection, sending.email(), isComplaint)) {
      rememberStopped(connection, sending.email(), problem);
      stopped.add(new Confirmation(sending.entry(), sending.mark()));
    }
    try (var change =
        connection.prepareStatement(
            """
            WITH before AS (
              SELECT entry_id, mark, problem FROM transfers.directory_address
              WHERE address = ? AND (problem IS NULL OR problem = 'RETURNED' AND ?)
              ORDER BY entry_id FOR UPDATE)
            UPDATE transfers.directory_address a SET problem = ? FROM before b
            WHERE a.entry_id = b.entry_id RETURNING b.entry_id, b.mark\
            """)) {
      change.setString(1, sending.email());
      change.setBoolean(2, isComplaint);
      change.setString(3, problem);
      try (var answer = change.executeQuery()) {
        while (answer.next()) {
          stopped.add(
              new Confirmation(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)));
        }
        return stopped;
      }
    }
  }

  private static boolean isOfNow(Connection connection, Sending sending, boolean isComplaint)
      throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT transfers.is_report_of_now(?, ?, ?, ?)")) {
      question.setObject(1, sending.mark());
      question.setString(2, sending.email());
      question.setObject(3, sending.at().atOffset(ZoneOffset.UTC));
      question.setBoolean(4, isComplaint);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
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

  /** Whether the list of stopped mailboxes says as much already. Spam says more. */
  private static boolean isRemembered(Connection connection, String email, boolean isComplaint)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM transfers.stopped_mailbox
            WHERE address = ? AND (problem = 'COMPLAINT' OR NOT ?)\
            """)) {
      question.setString(1, email);
      question.setBoolean(2, isComplaint);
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
   * For every practice, unless the entry has an address already. To replace that one, somebody must
   * check more than a call can (FR-9). For one from which emails came back, see {@link
   * #confirmAgain}.
   *
   * @param day of the call
   * @return whether this is its address now
   */
  static boolean confirm(Connection connection, UUID entry, String email, LocalDate day)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.directory_address (entry_id, address, confirmed_on)
            VALUES (?, ?, ?) ON CONFLICT (entry_id) DO NOTHING\
            """)) {
      change.setObject(1, entry);
      change.setString(2, email);
      change.setObject(3, day);
      return change.executeUpdate() == 1;
    }
  }

  /**
   * The mailbox is right after all, so it counts again for every practice and for every entry that
   * has it. Each gets another mark with it, so nothing that was sent before works again. The
   * database demands the confirmed call about this entry, which is written down before.
   *
   * @param day of that call, which was about the mailbox, so it counts for each of them
   * @return what was stopped until now
   */
  static List<Confirmation> confirmAgain(
      Connection connection, UUID entry, String email, LocalDate day) throws SQLException {
    var ended = new ArrayList<Confirmation>();
    // The called one comes last, because its mark is the proof for the others.
    for (var which : List.of("entry_id <> ?", "entry_id = ?")) {
      try (var change =
          connection.prepareStatement(
              """
              WITH before AS (
                SELECT entry_id, mark FROM transfers.directory_address
                WHERE address = ? AND problem IS NOT NULL AND %s ORDER BY entry_id FOR UPDATE)
              UPDATE transfers.directory_address a SET problem = NULL, confirmed_on = ? FROM before b
              WHERE a.entry_id = b.entry_id RETURNING b.entry_id, b.mark\
              """
                  .formatted(which))) {
        change.setString(1, email);
        change.setObject(2, entry);
        change.setObject(3, day);
        try (var answer = change.executeQuery()) {
          while (answer.next()) {
            ended.add(
                new Confirmation(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)));
          }
        }
      }
    }
    return ended;
  }

  /** Whether somebody wants to replace this address for one of the entries that have it. */
  static boolean isMailboxOnHold(Connection connection, String email, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.directory_address WHERE address = ? AND entry_id IN ("
                + ON_HOLD
                + ")")) {
      question.setString(1, email);
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }
}
