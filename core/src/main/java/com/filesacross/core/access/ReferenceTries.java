package com.filesacross.core.access;

import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What visitors do who type a Reference instead of using a link (AD-12): each press for a code, and
 * each code. Whether anything has that Reference is never asked here, and every row is the same, so
 * what a visitor hears says only what they did themselves. All of it counts, or the end of the
 * tries would tell a real Reference from the invented ones.
 *
 * <p>As with {@link LinkTries}, each code is written down as a wrong one, and that is saved, before
 * anybody compares it. The right one takes back what that browser did with the Reference.
 *
 * <p>Every row says from the beginning when the job looks at it. So whatever fails afterwards, a
 * press that the visitor was told about leads to its email, and a wrong code counts for the lock.
 *
 * <p>When Staff unlock a link, a visitor who is blocked here stays so until the block is over.
 * Otherwise its early end would say that the Reference is a real one.
 *
 * <p>Whoever counts holds the Reference as it was typed, then the network, and nothing else. So
 * nobody waits for a Request, whose Reference may be known to somebody else.
 */
@ApplicationScoped
public class ReferenceTries {

  /** What the settings call "per hour". */
  private static final Duration HOUR = Duration.ofHours(1);

  private static final Duration DAY = Duration.ofDays(1);

  /** At a time, for the job. */
  public static final int MOST_WAITING = 100;

  public enum Kind {
    /** Somebody pressed for a code. */
    ASK,
    /** Somebody typed one. */
    CODE
  }

  /** What became of it. It depends only on what this visitor did before. */
  public sealed interface Counted {

    /**
     * It is written down.
     *
     * @param left how many codes the visitor can still type when this one is wrong
     * @param until when they can go on when it is wrong and none is left
     * @param compareBy when it opens nothing any more, see {@link LinkTries#LONGEST_COMPARISON}
     */
    record Yes(UUID id, int left, Instant until, Instant compareBy) implements Counted {}

    /** The same press as before, whose answer was lost. Nothing was added. */
    record Again() implements Counted {}

    /** Its ID belongs to something else, so it can be no press of our page. Nothing was added. */
    record Taken() implements Counted {}

    /** The visitor must wait until then. It wasn't written down. */
    record Blocked(Instant until) implements Counted {}

    /** The visitor pressed often enough for this Reference. It wasn't written down. */
    record PressLimit(Instant nextAt) implements Counted {}
  }

  private final LinkKeys keys;
  private final Clock clock;

  public ReferenceTries(LinkKeys keys, Clock clock) {
    this.keys = keys;
    this.clock = clock;
  }

  /**
   * Somebody pressed for a code.
   *
   * @param press the ID that the page gave it
   * @param isForJob whether the job may send a code at once. Otherwise after {@link #release}, or
   *     by itself after some time, unless the press is taken back
   */
  public Counted press(
      Connection connection, String reference, UUID press, boolean isForJob, LinkVisitor visitor)
      throws SQLException {
    var browser = visitor.browserHash();
    var network = keys.hashOfNetwork(visitor.address());
    hold(connection, reference, network);
    var now = clock.instant();
    var isSame = isSame(connection, press, reference, browser, network);
    if (isSame.isPresent()) {
      return isSame.get() ? new Counted.Again() : new Counted.Taken();
    }
    var limit = limit(connection, reference, browser, network, now);
    if (limit.blockedUntil() != null) {
      return new Counted.Blocked(limit.blockedUntil());
    }
    var nextAt = nextPress(connection, reference, browser, network, now);
    if (nextAt.isPresent()) {
      return new Counted.PressLimit(nextAt.get());
    }
    var due = isForJob ? now : now.plus(LinkTries.LONGEST_COMPARISON);
    return add(connection, press, Kind.ASK, reference, browser, network, now, due)
        ? new Counted.Yes(press, limit.left(), null, null)
        : new Counted.Taken();
  }

  /** Somebody typed a code. It must be saved before the code is compared. */
  public Counted code(Connection connection, String reference, LinkVisitor visitor)
      throws SQLException {
    var browser = visitor.browserHash();
    var network = keys.hashOfNetwork(visitor.address());
    hold(connection, reference, network);
    // Only now, because the wait before is no part of the comparison.
    var now = clock.instant();
    var limit = limit(connection, reference, browser, network, now);
    if (limit.blockedUntil() != null) {
      return new Counted.Blocked(limit.blockedUntil());
    }
    var id = Ids.next(now);
    var compareBy = now.plus(LinkTries.LONGEST_COMPARISON);
    if (!add(connection, id, Kind.CODE, reference, browser, network, now, compareBy)) {
      throw new IllegalStateException("The new ID of a try is there already");
    }
    return new Counted.Yes(
        id,
        limit.left() - 1,
        now.plus(SettingValues.time(connection, Setting.LINK_CODE_BLOCK)),
        compareBy);
  }

  /** Until the transaction ends. The Reference first, so that nobody waits for each other. */
  private static void hold(Connection connection, String reference, byte[] network)
      throws SQLException {
    LinkTries.holdText(connection, "filesacross reference " + reference);
    LinkTries.holdNetwork(connection, network);
  }

  /**
   * Whether this ID is the one of the same press, or nothing when it is a new one. The first press
   * of a browser can come without a cookie, and when its answer is lost, the next one does too. So
   * the same network is enough. Nobody else knows the ID.
   */
  private static Optional<Boolean> isSame(
      Connection connection, UUID press, String reference, byte[] browser, byte[] network)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT kind = 'ASK' AND reference = ? AND (browser_hash = ? OR network_hash = ?)
            FROM core.reference_try WHERE id = ?\
            """)) {
      question.setString(1, reference);
      question.setBytes(2, browser);
      question.setBytes(3, network);
      question.setObject(4, press);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getBoolean(1)) : Optional.empty();
      }
    }
  }

  /** The strictest of all that count for this visitor. */
  private static LinkTries.Limit limit(
      Connection connection, String reference, byte[] browser, byte[] network, Instant now)
      throws SQLException {
    var block = SettingValues.time(connection, Setting.LINK_CODE_BLOCK);
    var most = SettingValues.count(connection, Setting.WRONG_EMAILED_CODE_TRIES);
    var mostOfNetwork = SettingValues.count(connection, Setting.WRONG_LINK_CODES_BY_NETWORK);
    return LinkTries.strictest(
        List.of(
            forReference(connection, "browser_hash", reference, browser, most, block, now),
            forReference(connection, "network_hash", reference, network, most, block, now),
            // D-78: see add.
            LinkTries.everywhere(connection, network, mostOfNetwork, block, now)));
  }

  /**
   * Only the codes that were typed here. Those that others in the same network typed with the link
   * would say that there is one.
   */
  private static LinkTries.Limit forReference(
      Connection connection,
      String column,
      String reference,
      byte[] hash,
      int most,
      Duration block,
      Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.reference_try
            WHERE reference = ? AND kind = 'CODE' AND %s = ? ORDER BY made_at DESC LIMIT ?\
            """
                .formatted(column))) {
      question.setString(1, reference);
      question.setBytes(2, hash);
      question.setInt(3, most);
      return LinkTries.limit(question, most, block, now);
    }
  }

  /**
   * When this visitor can press again for this Reference, or nothing when they can now. It is the
   * same number as for the codes of one Request, but counts only their own presses.
   */
  private static Optional<Instant> nextPress(
      Connection connection, String reference, byte[] browser, byte[] network, Instant now)
      throws SQLException {
    var most = SettingValues.count(connection, Setting.EMAILED_CODES_PER_HOUR);
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.reference_try
            WHERE reference = ? AND kind = 'ASK' AND made_at > ?
              AND (browser_hash = ? OR network_hash = ?)
            ORDER BY made_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setString(1, reference);
      question.setObject(2, now.minus(HOUR).atOffset(ZoneOffset.UTC));
      question.setBytes(3, browser);
      question.setBytes(4, network);
      question.setInt(5, most - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(HOUR))
            : Optional.empty();
      }
    }
  }

  /**
   * @param due when the job looks at it
   * @return false when the ID was used for something else at the same moment. Nothing was added
   */
  private static boolean add(
      Connection connection,
      UUID id,
      Kind kind,
      String reference,
      byte[] browser,
      byte[] network,
      Instant now,
      Instant due)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.reference_try (id, kind, reference, browser_hash, network_hash, made_at,
              due_at)
            VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING\
            """)) {
      change.setObject(1, id);
      change.setString(2, kind.name());
      change.setString(3, reference);
      change.setBytes(4, browser);
      change.setBytes(5, network);
      change.setObject(6, now.atOffset(ZoneOffset.UTC));
      change.setObject(7, due.atOffset(ZoneOffset.UTC));
      if (change.executeUpdate() == 0) {
        return false;
      }
    }
    // D-78, open: links and References count together for one network, as G-8 says. To count them
    // apart, this row goes, and "everywhere" asks core.reference_try instead.
    LinkTries.addForNetwork(connection, id, network, now);
    return true;
  }

  /** The code was right. Nothing that this browser did with the Reference counts any more. */
  public static void takeBack(Connection connection, String reference, LinkVisitor visitor)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            WITH gone AS (
              DELETE FROM core.reference_try WHERE reference = ? AND browser_hash = ? RETURNING id)
            DELETE FROM core.network_try WHERE id IN (SELECT id FROM gone)\
            """)) {
      change.setString(1, reference);
      change.setBytes(2, visitor.browserHash());
      change.executeUpdate();
    }
  }

  /** The browser needed no code, so this press was none for one. */
  public static void takeBack(Connection connection, UUID press) throws SQLException {
    for (var sql :
        List.of(
            "DELETE FROM core.reference_try WHERE id = ?",
            "DELETE FROM core.network_try WHERE id = ?")) {
      change(connection, sql, press);
    }
  }

  /** The job may send a code for this press at once. */
  public void release(Connection connection, UUID press) throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE core.reference_try SET due_at = ? WHERE id = ?")) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, press);
      change.executeUpdate();
    }
  }

  private static void change(Connection connection, String sql, UUID id) throws SQLException {
    try (var change = connection.prepareStatement(sql)) {
      change.setObject(1, id);
      change.executeUpdate();
    }
  }

  // The job. Whoever holds a link takes that first.

  /** What the job hasn't looked at yet. */
  public record Waiting(UUID id, String reference) {

    /** Never the Reference. */
    @Override
    public String toString() {
      return "Waiting " + id;
    }
  }

  /**
   * What is due, the oldest first, and never more than {@link #MOST_WAITING}.
   *
   * @param until none that is due later
   * @param except none with these References
   */
  public static List<Waiting> waiting(
      Connection connection, Kind kind, Instant until, Collection<String> except)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, reference FROM core.reference_try
            WHERE done_at IS NULL AND kind = ? AND due_at <= ? AND reference <> ALL (?)
            ORDER BY due_at, id LIMIT ?\
            """)) {
      question.setString(1, kind.name());
      question.setObject(2, until.atOffset(ZoneOffset.UTC));
      question.setArray(3, connection.createArrayOf("text", except.toArray()));
      question.setInt(4, MOST_WAITING);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Waiting>();
        while (answer.next()) {
          found.add(new Waiting(answer.getObject(1, UUID.class), answer.getString(2)));
        }
        return found;
      }
    }
  }

  /**
   * The job has looked at this one.
   *
   * @return false when it was done already
   */
  public boolean finish(Connection connection, UUID id) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.reference_try SET done_at = ? WHERE id = ? AND done_at IS NULL")) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      return change.executeUpdate() == 1;
    }
  }

  /**
   * The job has looked at all with these References.
   *
   * @param until none that is due later
   */
  public void finish(Connection connection, Kind kind, Collection<String> references, Instant until)
      throws SQLException {
    set(connection, "done_at", clock.instant(), kind, references, until);
  }

  /** The job looks at them again, when those that are being compared now are decided. */
  public void putOff(Connection connection, Kind kind, String reference, Instant until)
      throws SQLException {
    var due = clock.instant().plus(LinkTries.LONGEST_COMPARISON);
    set(connection, "due_at", due, kind, List.of(reference), until);
  }

  private static void set(
      Connection connection,
      String column,
      Instant value,
      Kind kind,
      Collection<String> references,
      Instant until)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.reference_try SET %s = ?
            WHERE done_at IS NULL AND kind = ? AND due_at <= ? AND reference = ANY (?)\
            """
                .formatted(column))) {
      change.setObject(1, value.atOffset(ZoneOffset.UTC));
      change.setString(2, kind.name());
      change.setObject(3, until.atOffset(ZoneOffset.UTC));
      change.setArray(4, connection.createArrayOf("text", references.toArray()));
      change.executeUpdate();
    }
  }

  /**
   * Whatever came of them, the job needs these no more: presses that nobody waits for now, and
   * codes that no lock counts. It leaves out what somebody holds, because whoever takes tries back
   * deletes several of them, in any order. The next run finds what is left.
   *
   * @param longestWait for the code after a press
   */
  public void finishOld(Connection connection, Duration longestWait) throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.reference_try SET done_at = ? WHERE id IN (
              SELECT id FROM core.reference_try WHERE done_at IS NULL
                AND made_at <= CASE kind WHEN 'ASK' THEN ?::timestamptz ELSE ?::timestamptz END
              FOR UPDATE SKIP LOCKED)\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, now.minus(longestWait).atOffset(ZoneOffset.UTC));
      change.setObject(3, now.minus(DAY).atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * How many codes were typed for a Reference, by anybody, and count for the lock of its link. Not
   * those that were typed while its basis was held up: nothing could open the link then, and the
   * visitor didn't hear that. They count for the visitor all the same, as for a Reference that
   * doesn't exist. By the link itself, nobody can even try then.
   *
   * @param basis of the link, or null
   * @param from only later ones
   * @param until none that is newer
   * @param except not this one, or null
   */
  static int codes(
      Connection connection, String reference, UUID basis, Instant from, Instant until, UUID except)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) FROM core.reference_try WHERE reference = ? AND kind = 'CODE'
              AND made_at > ? AND made_at <= ? AND id IS DISTINCT FROM ?::uuid
              AND NOT EXISTS (SELECT FROM core.held_spans(?::uuid, ?::timestamptz)
                WHERE made_at BETWEEN found_began AND found_ended)\
            """)) {
      question.setString(1, reference);
      question.setObject(2, from.atOffset(ZoneOffset.UTC));
      question.setObject(3, until.atOffset(ZoneOffset.UTC));
      question.setObject(4, except);
      question.setObject(5, basis, Types.OTHER);
      question.setObject(6, until.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  /** What no limit counts any more, except what somebody holds: see {@link LinkTries}. */
  static void deleteOld(Connection connection, Instant now) throws SQLException {
    var longest =
        DAY.compareTo(LinkTries.TWO_LONGEST_BLOCKS) > 0 ? DAY : LinkTries.TWO_LONGEST_BLOCKS;
    LinkTries.delete(
        connection,
        """
        DELETE FROM core.reference_try WHERE id IN (
          SELECT id FROM core.reference_try WHERE made_at <= ? FOR UPDATE SKIP LOCKED)\
        """,
        now.minus(longest));
  }
}
