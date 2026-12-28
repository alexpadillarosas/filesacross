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
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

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
  private static final Duration TWO_LONGEST_BLOCKS =
      Duration.ofMinutes(2L * Setting.LINK_CODE_BLOCK.highest());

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
     */
    record Yes(UUID id, int number, int left, Instant until) implements Counted {}

    /** The visitor must wait until then. It wasn't counted. */
    record Blocked(Instant until) implements Counted {}

    /** There were too many by anybody already. It wasn't counted, and the link must be locked. */
    record TooMany() implements Counted {}
  }

  public Counted count(Connection connection, UploadLinks.Link link, LinkVisitor visitor)
      throws SQLException {
    var now = clock.instant();
    var before = wrong(connection, link);
    if (before >= limit(connection)) {
      return new Counted.TooMany();
    }
    var block = SettingValues.time(connection, Setting.LINK_CODE_BLOCK);
    var most = SettingValues.count(connection, Setting.WRONG_EMAILED_CODE_TRIES);
    var mostOfNetwork = SettingValues.count(connection, Setting.WRONG_LINK_CODES_BY_NETWORK);
    var browser = visitor.browserHash();
    var network = keys.hashOfNetwork(visitor.address());
    holdNetwork(connection, network);
    var limits =
        new Limit[] {
          forLink(connection, "browser_hash", link, browser, most, block, now),
          forLink(connection, "network_hash", link, network, most, block, now),
          everywhere(connection, network, mostOfNetwork, block, now)
        };
    Instant until = null;
    var left = Integer.MAX_VALUE;
    for (var limit : limits) {
      if (limit.blockedUntil() != null && (until == null || limit.blockedUntil().isAfter(until))) {
        until = limit.blockedUntil();
      }
      left = Math.min(left, limit.left());
    }
    if (until != null) {
      return new Counted.Blocked(until);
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
    try (var change =
        connection.prepareStatement(
            "INSERT INTO core.network_try (id, network_hash, made_at) VALUES (?, ?, ?)")) {
      change.setObject(1, id);
      change.setBytes(2, network);
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    return new Counted.Yes(id, before + 1, left - 1, now.plus(block));
  }

  /**
   * @param blockedUntil or null
   * @param left more tries at this moment
   */
  private record Limit(Instant blockedUntil, int left) {}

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

  private static Limit everywhere(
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
  private static Limit limit(PreparedStatement question, int most, Duration block, Instant now)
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

  /** How many by anybody count for this link: those within a day, since Staff unlocked it. */
  int wrong(Connection connection, UploadLinks.Link link) throws SQLException {
    var from = clock.instant().minus(DAY);
    if (link.unlockedAt() != null && link.unlockedAt().isAfter(from)) {
      from = link.unlockedAt();
    }
    try (var question =
        connection.prepareStatement(
            "SELECT count(*) FROM core.link_try WHERE grant_id = ? AND made_at > ?")) {
      question.setObject(1, link.id());
      question.setObject(2, from.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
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
  private static void holdNetwork(Connection connection, byte[] network) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
      question.setString(1, "filesacross network " + HexFormat.of().formatHex(network));
      question.execute();
    }
  }

  /** Those of this practice that no limit counts any more, and those that all practices share. */
  static void deleteOld(Connection connection, Instant now) throws SQLException {
    delete(connection, "DELETE FROM core.link_try WHERE made_at <= ?", now.minus(DAY));
    delete(
        connection,
        "DELETE FROM core.network_try WHERE made_at <= ?",
        now.minus(TWO_LONGEST_BLOCKS));
  }

  private static void delete(Connection connection, String sql, Instant until) throws SQLException {
    try (var change = connection.prepareStatement(sql)) {
      change.setObject(1, until.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
