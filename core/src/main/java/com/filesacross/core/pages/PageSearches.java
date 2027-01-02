package com.filesacross.core.pages;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * How often strangers search from public pages, so that no program copies what can be found (G-10).
 * Each search is counted and saved before anything is looked for: for the browser, then for the
 * network that it comes from, and then for the wide one around that, which only IPv6 has.
 *
 * <p>There is one row for each of them, without a practice and with a hash instead of what it
 * stands for. What was searched is never written down. An hour begins with the first search, and
 * the first one after it begins another hour. So around that moment, up to twice as many are
 * possible.
 *
 * <p>Only these rows are held, each for a moment, and always in this order.
 */
@ApplicationScoped
public class PageSearches {

  /** At most this many go at once, so that nothing is held for long. */
  public static final int MOST_AT_ONCE = 5_000;

  private static final Duration HOUR = Duration.ofHours(1);

  private final Transactions transactions;
  private final LinkKeys keys;
  private final Clock clock;

  public PageSearches(Transactions transactions, LinkKeys keys, Clock clock) {
    this.transactions = transactions;
    this.keys = keys;
    this.clock = clock;
  }

  /** What a row counts for. */
  private enum Counted {
    BROWSER(Setting.PAGE_SEARCHES_PER_BROWSER),
    NETWORK(Setting.PAGE_SEARCHES_PER_NETWORK),
    WIDE_NETWORK(Setting.PAGE_SEARCHES_PER_WIDE_NETWORK);

    private final Setting most;

    Counted(Setting most) {
      this.most = most;
    }
  }

  /** So that nothing of what was counted before in the same transaction stays. */
  private static final class TooManyException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    TooManyException() {
      super("Too many searches within an hour", null, false, false);
    }
  }

  /**
   * Counts more searches. When they are too many for one of the rows, they count for none, so
   * nobody uses up what the others on the same network have.
   *
   * @param visit of the page in this browser. It stays the same when the browser gets another token
   * @param searches how many at once
   * @return whether all of them may be made
   */
  public boolean count(UUID visit, InetAddress network, int searches) {
    try {
      return LimitedTime.run(
          transactions,
          PracticeScope.NONE,
          "Counting a search",
          connection -> {
            add(connection, Counted.BROWSER, keys.hashOfSearchingVisit(visit), searches);
            add(connection, Counted.NETWORK, keys.hashOfSearchingNetwork(network), searches);
            var wide = keys.hashOfSearchingWideNetwork(network);
            if (wide.isPresent()) {
              add(connection, Counted.WIDE_NETWORK, wide.get(), searches);
            }
            return true;
          });
    } catch (TooManyException _) {
      return false;
    }
  }

  private void add(Connection connection, Counted counted, byte[] key, int searches)
      throws SQLException {
    var most = SettingValues.count(connection, counted.most);
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.page_search_count AS c (counted, key_hash, started_at, searches)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (counted, key_hash) DO UPDATE SET
              started_at = CASE WHEN c.started_at <= ? THEN excluded.started_at ELSE c.started_at END,
              searches = CASE WHEN c.started_at <= ? THEN excluded.searches
                ELSE c.searches + excluded.searches END
            RETURNING searches\
            """)) {
      change.setString(1, counted.name());
      change.setBytes(2, key);
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.setInt(4, searches);
      change.setObject(5, now.minus(HOUR).atOffset(ZoneOffset.UTC));
      change.setObject(6, now.minus(HOUR).atOffset(ZoneOffset.UTC));
      try (var answer = change.executeQuery()) {
        answer.next();
        if (answer.getInt(1) > most) {
          throw new TooManyException();
        }
      }
    }
  }

  /**
   * Some of those whose hour is over. One that is counted at this moment goes the next time, so
   * nobody waits.
   *
   * @return how many. Fewer than {@link #MOST_AT_ONCE} when nothing is left that can go now
   */
  public static int deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            WITH old AS MATERIALIZED (
              SELECT counted, key_hash FROM core.page_search_count WHERE started_at <= ?
              LIMIT ? FOR UPDATE SKIP LOCKED)
            DELETE FROM core.page_search_count c USING old
            WHERE c.counted = old.counted AND c.key_hash = old.key_hash\
            """)) {
      change.setObject(1, now.minus(HOUR).atOffset(ZoneOffset.UTC));
      change.setInt(2, MOST_AT_ONCE);
      return change.executeUpdate();
    }
  }
}
