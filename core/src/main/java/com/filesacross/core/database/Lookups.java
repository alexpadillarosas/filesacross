package com.filesacross.core.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Finds out to which practice something belongs, before that practice is known. Only these database
 * functions can (AD-3). They give IDs and nothing else.
 */
public final class Lookups {

  private Lookups() {}

  public static Optional<PracticeScope> session(Connection connection, byte[] tokenHash)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_session(?)", tokenHash);
  }

  /** Of a code that a visitor scanned, whatever became of it. */
  public static Optional<PracticeScope> accessGrant(Connection connection, byte[] tokenHash)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_access_grant(?)", tokenHash);
  }

  /**
   * Of an ID that a visitor's page keeps, whatever became of its grant.
   *
   * @param id can be null, and then nothing is found
   */
  public static Optional<PracticeScope> grant(Connection connection, UUID id) throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_grant(?)", id);
  }

  /** A page, and the practice that it is of. */
  public record PageOfPractice(UUID page, PracticeScope scope) {}

  /** Of an address that somebody opens, also when the page is off. */
  public static Optional<PageOfPractice> publicPage(Connection connection, String address)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM core.find_public_page(?)")) {
      question.setString(1, address);
      return page(question);
    }
  }

  /**
   * Of a page that this browser has opened, whatever became of it since.
   *
   * @param page can be null, and then nothing is found
   */
  public static Optional<PageOfPractice> pageVisit(
      Connection connection, UUID page, byte[] tokenHash) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM core.find_page_visit(?, ?)")) {
      question.setObject(1, page, java.sql.Types.OTHER);
      question.setBytes(2, tokenHash);
      return page(question);
    }
  }

  private static Optional<PageOfPractice> page(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      return answer.next()
          ? Optional.of(
              new PageOfPractice(
                  answer.getObject(1, UUID.class),
                  PracticeScope.of(answer.getObject(2, UUID.class))))
          : Optional.empty();
    }
  }

  /** Which of these addresses nobody can take, without a word about whose they are. */
  public static Set<String> takenAddresses(Connection connection, Collection<String> wanted)
      throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT found_address FROM core.taken_addresses(?)")) {
      question.setArray(1, connection.createArrayOf("text", wanted.toArray()));
      try (var answer = question.executeQuery()) {
        var taken = new HashSet<String>();
        while (answer.next()) {
          taken.add(answer.getString(1));
        }
        return taken;
      }
    }
  }

  /** Of a visitor who opened something with such a code. */
  public static Optional<PracticeScope> visitorSession(Connection connection, byte[] tokenHash)
      throws SQLException {
    return find(
        connection, "SELECT found_practice_id FROM core.find_visitor_session(?)", tokenHash);
  }

  /** Whether this is a complete session of the Super Admin, whose time isn't over. */
  public static boolean isSuperAdmin(
      Connection connection, byte[] tokenHash, UUID person, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT found_id FROM core.find_super_admin(?, ?, ?)")) {
      question.setBytes(1, tokenHash);
      question.setObject(2, person);
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * A practice that the Super Admin acts in.
   *
   * @param endsAt unless the person does something before
   */
  public record Help(UUID practice, Instant endsAt) {}

  /**
   * Which practice an entry is for. Nothing when it isn't one of this session, or when either of
   * them is over.
   */
  public static Optional<Help> practiceHelp(
      Connection connection, byte[] tokenHash, UUID entry, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_practice_id, found_ends_at FROM core.find_practice_help(?, ?, ?)")) {
      question.setBytes(1, tokenHash);
      question.setObject(2, entry);
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Help(
                    answer.getObject(1, UUID.class),
                    answer.getObject(2, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }

  public static Optional<PracticeScope> setUpLink(Connection connection, byte[] tokenHash)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_set_up_link(?)", tokenHash);
  }

  /**
   * @param id can be null, and then nothing is found
   */
  public static Optional<PracticeScope> rememberedComputer(Connection connection, UUID id)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_remembered_computer(?)", id);
  }

  public static Optional<PracticeScope> person(Connection connection, String email)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_person(?)", email);
  }

  /**
   * @param id can be null, and then nothing is found
   */
  public static Optional<PracticeScope> practice(Connection connection, UUID id)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_practice(?)", id);
  }

  /**
   * @param id can be null, and then nothing is found
   */
  public static Optional<PracticeScope> invitation(Connection connection, UUID id)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_invitation(?)", id);
  }

  /**
   * @param messageId of the provider
   */
  public static Optional<PracticeScope> sentEmail(Connection connection, String messageId)
      throws SQLException {
    return find(connection, "SELECT found_practice_id FROM core.find_sent_email(?)", messageId);
  }

  /** Something in a practice that waits for a worker. */
  public record Due(UUID id, PracticeScope scope) {}

  public static List<Due> dueEmails(Connection connection, Instant now) throws SQLException {
    return due(connection, "SELECT found_id, found_practice_id FROM core.find_due_emails(?)", now);
  }

  /**
   * What waits for the log outside the database.
   *
   * @param entries the first ones: those of older lines of numbers, and then in the order of their
   *     numbers
   * @param count of all
   * @param oldest when the first of all happened, or null when there is none
   */
  public record OutsideEntries(List<Due> entries, long count, Instant oldest) {}

  /**
   * @param without these, which don't count either
   */
  public static OutsideEntries outsideEntries(Connection connection, Collection<UUID> without)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT found_id, found_practice_id, found_count, found_oldest
            FROM core.find_outside_entries(?)\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", without.toArray()));
      try (var answer = question.executeQuery()) {
        var entries = new ArrayList<Due>();
        var count = 0L;
        Instant oldest = null;
        while (answer.next()) {
          entries.add(
              new Due(
                  answer.getObject(1, UUID.class),
                  PracticeScope.of(answer.getObject(2, UUID.class))));
          count = answer.getLong(3);
          oldest = answer.getObject(4, OffsetDateTime.class).toInstant();
        }
        return new OutsideEntries(entries, count, oldest);
      }
    }
  }

  /** The practices whose expired rows should be removed. The ID is the one of the practice. */
  public static List<Due> dueCleanUps(Connection connection, Instant now) throws SQLException {
    return due(
        connection,
        "SELECT found_practice_id, found_practice_id FROM core.find_due_clean_ups(?)",
        now);
  }

  /** The practices with files that must be removed. */
  public static List<PracticeScope> dueRemovals(Connection connection, Instant now)
      throws SQLException {
    return practices(connection, "SELECT found_practice_id FROM core.find_due_removals(?)", now);
  }

  private static List<PracticeScope> practices(Connection connection, String sql, Instant now)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<PracticeScope>();
        while (answer.next()) {
          found.add(PracticeScope.of(answer.getObject(1, UUID.class)));
        }
        return found;
      }
    }
  }

  /** The practices with a blocked file that must be moved or deleted now. */
  public static List<PracticeScope> dueBlockedFiles(Connection connection, Instant now)
      throws SQLException {
    return practices(
        connection, "SELECT found_practice_id FROM core.find_due_blocked_files(?)", now);
  }

  /** How many files were blocked before this moment and aren't where nobody can read them. */
  public static long lateMoves(Connection connection, Instant before) throws SQLException {
    try (var question = connection.prepareStatement("SELECT core.count_late_moves(?)")) {
      question.setObject(1, before.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getLong(1);
      }
    }
  }

  /**
   * The file that a result of the scanner is about.
   *
   * @param storedName as the store calls it
   */
  public static Optional<Due> incomingFile(Connection connection, UUID storedName)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM core.find_incoming_file(?)")) {
      question.setObject(1, storedName);
      return read(question).stream().findFirst();
    }
  }

  /**
   * Some files that need a new scan, those that wait longest first.
   *
   * @param askedBefore the last scan was asked for before
   * @param most how often one is asked for
   */
  public static List<Due> dueScans(Connection connection, Instant askedBefore, int most)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM core.find_due_scans(?, ?)")) {
      question.setObject(1, askedBefore.atOffset(ZoneOffset.UTC));
      question.setInt(2, most);
      return read(question);
    }
  }

  /**
   * The file that is looked into next. Nothing while another one can still be on the disk.
   *
   * @param lastSubject what the last one belonged to, or null. Others come first
   * @param leftAlone those that aren't looked for now
   */
  public static Optional<Due> dueCheck(
      Connection connection, Instant now, UUID lastSubject, Collection<UUID> leftAlone)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM core.find_due_check(?, ?, ?)")) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, lastSubject, java.sql.Types.OTHER);
      question.setArray(3, connection.createArrayOf("uuid", leftAlone.toArray()));
      return read(question).stream().findFirst();
    }
  }

  /** Those whose content can still be on the disk. */
  public static List<Due> takenFiles(Connection connection, Instant now) throws SQLException {
    return due(connection, "SELECT found_id, found_practice_id FROM core.find_taken_files(?)", now);
  }

  /**
   * How many files wait too long, by what they wait for.
   *
   * @param scan those without a result that arrived before
   * @param check those that the scanner passed before
   * @param removal those that should have been gone since
   */
  public static SortedMap<String, Long> lateFiles(
      Connection connection, Instant scan, Instant check, Instant removal) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_kind, found_count FROM core.count_late_files(?, ?, ?)")) {
      question.setObject(1, scan.atOffset(ZoneOffset.UTC));
      question.setObject(2, check.atOffset(ZoneOffset.UTC));
      question.setObject(3, removal.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var found = new TreeMap<String, Long>();
        while (answer.next()) {
          found.put(answer.getString(1), answer.getLong(2));
        }
        return found;
      }
    }
  }

  private static List<Due> due(Connection connection, String sql, Instant now) throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      return read(question);
    }
  }

  private static List<Due> read(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      var found = new ArrayList<Due>();
      while (answer.next()) {
        found.add(
            new Due(
                answer.getObject(1, UUID.class),
                PracticeScope.of(answer.getObject(2, UUID.class))));
      }
      return found;
    }
  }

  private static Optional<PracticeScope> find(Connection connection, String sql, Object wanted)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      if (wanted instanceof byte[] hash) {
        question.setBytes(1, hash);
      } else if (wanted instanceof String text) {
        question.setString(1, text);
      } else {
        question.setObject(1, wanted, java.sql.Types.OTHER);
      }
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(PracticeScope.of(answer.getObject(1, UUID.class)))
            : Optional.empty();
      }
    }
  }
}
