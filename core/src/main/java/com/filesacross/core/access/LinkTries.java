package com.filesacross.core.access;

import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Codes that visitors type for an Upload Link (AD-12). Each is written down as a wrong one, and
 * that is saved, before anybody compares it. When it was right, it is taken back. So many at the
 * same moment are never more than the limit, and whatever fails in between counts as wrong.
 *
 * <p>Too many by one browser or from one network block that visitor for some time, and nobody else.
 * Those of a visitor who is blocked aren't counted. Too many by anybody within a day lock the link:
 * see {@link LinkVisits#afterWrong}. One visitor who goes on after each block can reach that too,
 * and that is wanted.
 *
 * <p>A try that isn't compared yet counts for the next ones, or a crash could give one for free. So
 * when right codes are compared at the same moment, the lock can come one or two wrong ones early.
 * A lower limit that the Super Admin sets counts at once. Another key makes other hashes of the
 * networks, so it ends the blocks by network, but not those by browser and not the count for the
 * lock.
 *
 * <p>Codes that were typed with the Reference of a Request are in {@link ReferenceTries}. For the
 * lock, whoever knows the Reference says how many there were. All of them refuse the next one, but
 * only those that were surely compared lock the link.
 *
 * <p>Whoever calls this holds the link. The row that all practices share is taken last.
 */
@ApplicationScoped
public class LinkTries {

  /** In which the tries of anybody are counted. */
  private static final Duration DAY = Duration.ofDays(1);

  /**
   * The first try of a block can be nearly as long before the last one as the block lasts after it.
   * Later, a try from a network says nothing any more.
   */
  static final Duration TWO_LONGEST_BLOCKS =
      Duration.ofMinutes(2L * Setting.LINK_CODE_BLOCK.highest());

  /**
   * After it, no code opens anything any more, also when it was right. So whatever is still written
   * down then was a wrong one. Whoever opens a link asks for this while the link is held.
   */
  public static final Duration LONGEST_COMPARISON = Duration.ofSeconds(30);

  private final LinkKeys keys;
  private final Clock clock;

  public LinkTries(LinkKeys keys, Clock clock) {
    this.keys = keys;
    this.clock = clock;
  }

  /** What became of a try before it is compared. */
  public sealed interface Counted {

    /**
     * It may be compared.
     *
     * @param number how many by anybody there are with it
     * @param left how many the visitor still has when it is wrong
     * @param until when they can go on when it is wrong and none is left
     * @param compareBy when it opens nothing any more, see {@link #LONGEST_COMPARISON}
     */
    record Yes(UUID id, int number, int left, Instant until, Instant compareBy)
        implements Counted {}

    /** The visitor must wait until then. It wasn't counted. */
    record Blocked(Instant until) implements Counted {}

    /** There were too many by anybody already. It wasn't counted, and the link must be locked. */
    record TooMany() implements Counted {}
  }

  /**
   * @param byReference how many others were typed with the Reference, see {@link #byReference}
   */
  public Counted count(
      Connection connection, UploadLinks.Link link, int byReference, LinkVisitor visitor)
      throws SQLException {
    var now = clock.instant();
    var before = wrong(connection, link, false) + byReference;
    if (before >= limit(connection)) {
      return new Counted.TooMany();
    }
    var block = SettingValues.time(connection, Setting.LINK_CODE_BLOCK);
    var most = SettingValues.count(connection, Setting.WRONG_EMAILED_CODE_TRIES);
    var mostOfNetwork = SettingValues.count(connection, Setting.WRONG_LINK_CODES_BY_NETWORK);
    var browser = visitor.browserHash();
    var network = keys.hashOfNetwork(visitor.address());
    holdNetwork(connection, network);
    var limit =
        strictest(
            List.of(
                forLink(connection, "browser_hash", link, browser, most, block, now),
                forLink(connection, "network_hash", link, network, most, block, now),
                everywhere(connection, network, mostOfNetwork, block, now)));
    if (limit.blockedUntil() != null) {
      return new Counted.Blocked(limit.blockedUntil());
    }
    var id = Ids.next(now);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.link_try (id, grant_id, browser_hash, network_hash, made_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setObject(2, link.id());
      change.setBytes(3, browser);
      change.setBytes(4, network);
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    addForNetwork(connection, id, network, now);
    return new Counted.Yes(
        id, before + 1, limit.left() - 1, now.plus(block), now.plus(LONGEST_COMPARISON));
  }

  static void addForNetwork(Connection connection, UUID id, byte[] network, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "INSERT INTO core.network_try (id, network_hash, made_at) VALUES (?, ?, ?)")) {
      change.setObject(1, id);
      change.setBytes(2, network);
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /**
   * @param blockedUntil or null
   * @param left more tries at this moment
   */
  public record Limit(Instant blockedUntil, int left) {}

  /** The latest end of a block, and the fewest tries. */
  public static Limit strictest(List<Limit> limits) {
    return new Limit(
        limits.stream()
            .map(Limit::blockedUntil)
            .filter(Objects::nonNull)
            .max(Comparator.naturalOrder())
            .orElse(null),
        limits.stream().mapToInt(Limit::left).min().orElseThrow());
  }

  /**
   * Every link to the same thing counts, so another link is no way round the limit. When Staff
   * unlocked this one, only what came after that counts, or the visitor couldn't go on.
   */
  private static Limit forLink(
      Connection connection,
      String column,
      UploadLinks.Link link,
      byte[] hash,
      int most,
      Duration block,
      Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.link_try WHERE %s = ? AND grant_id IN (
              SELECT id FROM core.access_grant WHERE subject_id = ? AND purpose = 'UPLOAD')
              AND made_at > coalesce(?, '-infinity'::timestamptz)
            ORDER BY made_at DESC LIMIT ?\
            """
                .formatted(column))) {
      question.setBytes(1, hash);
      question.setObject(2, link.subject());
      question.setObject(
          3,
          link.unlockedAt() == null ? null : link.unlockedAt().atOffset(ZoneOffset.UTC),
          Types.TIMESTAMP_WITH_TIMEZONE);
      question.setInt(4, most);
      return limit(question, most, block, now);
    }
  }

  static Limit everywhere(
      Connection connection, byte[] network, int most, Duration block, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.network_try WHERE network_hash = ?
            ORDER BY made_at DESC LIMIT ?\
            """)) {
      question.setBytes(1, network);
      question.setInt(2, most);
      return limit(question, most, block, now);
    }
  }

  /**
   * So many within the length of one block start one, and it begins with the last of them.
   *
   * @param question gives the newest tries, never more than that
   */
  public static Limit limit(PreparedStatement question, int most, Duration block, Instant now)
      throws SQLException {
    try (var answer = question.executeQuery()) {
      Instant last = null;
      Instant first = null;
      var all = 0;
      var recent = 0;
      while (answer.next()) {
        first = answer.getObject(1, OffsetDateTime.class).toInstant();
        last = last == null ? first : last;
        all++;
        recent += first.isAfter(now.minus(block)) ? 1 : 0;
      }
      var isBlocked =
          all == most && first.plus(block).isAfter(last) && last.plus(block).isAfter(now);
      return new Limit(isBlocked ? last.plus(block) : null, Math.max(1, most - recent));
    }
  }

  static int limit(Connection connection) throws SQLException {
    return SettingValues.count(connection, Setting.WRONG_LINK_CODES_UNTIL_LOCK);
  }

  /**
   * How many by anybody count for this link: those within a day, since Staff unlocked it.
   *
   * @param isSettled only those that were surely compared by now, so that none of them is right
   */
  int wrong(Connection connection, UploadLinks.Link link, boolean isSettled) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) FROM core.link_try WHERE grant_id = ? AND made_at > ? AND made_at <= ?\
            """)) {
      question.setObject(1, link.id());
      question.setObject(2, countedFrom(link).atOffset(ZoneOffset.UTC));
      question.setObject(3, countedUntil(isSettled).atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  /**
   * What was typed for the link before it, with the same Reference, says nothing about this one.
   */
  private Instant countedFrom(UploadLinks.Link link) {
    return Stream.of(clock.instant().minus(DAY), link.madeAt(), link.unlockedAt())
        .filter(Objects::nonNull)
        .max(Comparator.naturalOrder())
        .orElseThrow();
  }

  private Instant countedUntil(boolean isSettled) {
    var now = clock.instant();
    return isSettled ? now.minus(LONGEST_COMPARISON) : now;
  }

  /**
   * How many codes count for this link that anybody typed with its Reference: as above, those
   * within a day, since it was made or Staff unlocked it.
   *
   * @param isSettled as above
   * @param except not this one, or null
   */
  public int byReference(
      Connection connection,
      UploadLinks.Link link,
      String reference,
      boolean isSettled,
      UUID except)
      throws SQLException {
    return ReferenceTries.codes(
        connection, reference, link.basis(), countedFrom(link), countedUntil(isSettled), except);
  }

  /**
   * Whether anybody typed so many wrong ones that no code may open the link, also when nothing has
   * locked it yet.
   *
   * @param byReference as above
   */
  public boolean areTooMany(Connection connection, UploadLinks.Link link, int byReference)
      throws SQLException {
    return wrong(connection, link, false) + byReference >= limit(connection);
  }

  /** It was right, so it doesn't count. */
  public static void takeBack(Connection connection, UUID counted) throws SQLException {
    for (var sql :
        List.of(
            "DELETE FROM core.link_try WHERE id = ?",
            "DELETE FROM core.network_try WHERE id = ?")) {
      try (var change = connection.prepareStatement(sql)) {
        change.setObject(1, counted);
        change.executeUpdate();
      }
    }
  }

  /** Until the transaction ends, so that tries from one network are judged one by one. */
  static void holdNetwork(Connection connection, byte[] network) throws SQLException {
    holdText(connection, "filesacross network " + HexFormat.of().formatHex(network));
  }

  public static void holdText(Connection connection, String what) throws SQLException {
    hold(connection, "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", what);
  }

  /**
   * Many can share it at the same moment, and whoever holds it alone waits for them. Those who come
   * after that wait too, so it is never put off for ever.
   */
  public static void shareText(Connection connection, String what) throws SQLException {
    hold(connection, "SELECT pg_advisory_xact_lock_shared(hashtextextended(?, 0))", what);
  }

  private static void hold(Connection connection, String sql, String what) throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setString(1, what);
      question.execute();
    }
  }

  /** Those of this practice that no limit counts any more. */
  static void deleteOld(Connection connection, Instant now) throws SQLException {
    delete(connection, "DELETE FROM core.link_try WHERE made_at <= ?", now.minus(DAY));
  }

  /**
   * The same for those that all practices share. It needs a transaction of its own that holds no
   * practice, or one practice would make the visitors of all others wait.
   *
   * <p>Whoever takes tries back deletes several rows of each table, in any order. So this never
   * waits for them. It leaves out each Reference that somebody holds, and the row of its network,
   * which goes in the next run. Any other row of a network is deleted alone, and last.
   */
  public static void deleteOldOfAll(Connection connection, Instant now) throws SQLException {
    // One at a time, because two of these could wait for each other.
    holdText(connection, "filesacross old tries");
    delete(
        connection,
        """
        WITH free AS MATERIALIZED (
          SELECT id FROM core.reference_try WHERE made_at <= ? FOR UPDATE SKIP LOCKED)
        DELETE FROM core.network_try n WHERE made_at <= ? AND (id IN (SELECT id FROM free)
          OR NOT EXISTS (SELECT FROM core.reference_try r WHERE r.id = n.id))\
        """,
        now.minus(TWO_LONGEST_BLOCKS),
        now.minus(TWO_LONGEST_BLOCKS));
    ReferenceTries.deleteOld(connection, now);
  }

  /**
   * @param until for each place in the statement
   */
  static void delete(Connection connection, String sql, Instant... until) throws SQLException {
    try (var change = connection.prepareStatement(sql)) {
      for (var place = 0; place < until.length; place++) {
        change.setObject(place + 1, until[place].atOffset(ZoneOffset.UTC));
      }
      change.executeUpdate();
    }
  }
}
