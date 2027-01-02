package com.filesacross.core.pages;

import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SecretToken;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Which browsers have a public page open: one row for each browser and page, so nothing that holds
 * for one page says anything about another. It holds nothing about the person.
 *
 * <p>A visit alone allows nothing: {@link PublicPages} asks with every use whether the page can be
 * used. Nobody holds the practice for it, so neither waits for the other.
 */
public final class PageVisits {

  /** At most this many go at once, so that nothing is held for long. */
  public static final int MOST_AT_ONCE = 5_000;

  private PageVisits() {}

  /**
   * @param visit stays the same as long as the visit lasts, whatever the token is
   * @param end unless the visitor does something before
   * @param canStay whether it gets later then. Otherwise this is the longest time of a visit
   */
  record End(UUID visit, Instant end, boolean canStay) {}

  /**
   * @param token a new one, which only this browser gets. What it held before opens nothing
   */
  record Started(String token, End end) {

    /** Never the token. */
    @Override
    public String toString() {
      return "Started " + end;
    }
  }

  /** How long a visit lasts from now on. */
  private record Times(Instant now, Duration idle, Duration longest) {

    static Times at(Connection connection, Instant now) throws SQLException {
      return new Times(
          now,
          SettingValues.time(connection, Setting.PHONE_IDLE),
          SettingValues.time(connection, Setting.SIGNING_LONGEST));
    }

    End of(UUID visit, Instant startedAt) {
      var idleEnd = now.plus(idle);
      var last = startedAt.plus(longest);
      return idleEnd.isBefore(last) ? new End(visit, idleEnd, true) : new End(visit, last, false);
    }
  }

  /**
   * From now on this browser has the page open, or still has it, with a new token. A visit that is
   * over is replaced by another one, so nothing that was kept for it is found again.
   *
   * @param before the token that it holds for this page, or null
   */
  static Started start(Connection connection, UUID page, String before, Instant now)
      throws SQLException {
    var times = Times.at(connection, now);
    var token = SecretToken.next();
    if (before != null) {
      var still = goOn(connection, page, before, token, times);
      if (still.isPresent()) {
        return new Started(token, still.get());
      }
      try (var change =
          connection.prepareStatement(
              "DELETE FROM core.page_visit WHERE page_id = ? AND token_hash = ?")) {
        change.setObject(1, page);
        change.setBytes(2, SecretToken.hash(before));
        change.executeUpdate();
      }
    }
    var end = times.of(Ids.next(now), now);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.page_visit (id, page_id, token_hash, started_at, ends_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, end.visit());
      change.setObject(2, page);
      change.setBytes(3, SecretToken.hash(token));
      setTime(change, 4, now);
      setTime(change, 5, end.end());
      change.executeUpdate();
      return new Started(token, end);
    }
  }

  /** The ID of the visit, when it is open in this browser. The same two times count as below. */
  static Optional<UUID> open(Connection connection, UUID page, String browser, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id FROM core.page_visit
            WHERE page_id = ? AND token_hash = ? AND ends_at > ? AND started_at > ?\
            """)) {
      question.setObject(1, page);
      question.setBytes(2, SecretToken.hash(browser));
      setTime(question, 3, now);
      setTime(question, 4, now.minus(SettingValues.time(connection, Setting.SIGNING_LONGEST)));
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  /**
   * The visitor did something, so the time begins again, but never for longer than a visit can
   * last. Nothing when it had ended.
   */
  static Optional<End> stay(Connection connection, UUID page, String browser, Instant now)
      throws SQLException {
    return goOn(connection, page, browser, browser, Times.at(connection, now));
  }

  /**
   * The same for a visit that was open a moment ago. Meanwhile a second window can have given the
   * browser another token, which changes nothing for the visit.
   *
   * @return whether it still goes on
   */
  static boolean stay(Connection connection, UUID visit, Instant now) throws SQLException {
    var times = Times.at(connection, now);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.page_visit
            SET ends_at = least(?, started_at + make_interval(secs => ?))
            WHERE id = ? AND ends_at > ? AND started_at > ?\
            """)) {
      setTime(change, 1, now.plus(times.idle()));
      change.setDouble(2, times.longest().toSeconds());
      change.setObject(3, visit);
      setTime(change, 4, now);
      setTime(change, 5, now.minus(times.longest()));
      return change.executeUpdate() == 1;
    }
  }

  private static Optional<End> goOn(
      Connection connection, UUID page, String browser, String next, Times times)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.page_visit
            SET token_hash = ?, ends_at = least(?, started_at + make_interval(secs => ?))
            WHERE page_id = ? AND token_hash = ? AND ends_at > ? AND started_at > ?
            RETURNING id, started_at\
            """)) {
      change.setBytes(1, SecretToken.hash(next));
      setTime(change, 2, times.now().plus(times.idle()));
      change.setDouble(3, times.longest().toSeconds());
      change.setObject(4, page);
      change.setBytes(5, SecretToken.hash(browser));
      setTime(change, 6, times.now());
      setTime(change, 7, times.now().minus(times.longest()));
      try (var answer = change.executeQuery()) {
        return answer.next()
            ? Optional.of(
                times.of(
                    answer.getObject(1, UUID.class),
                    answer.getObject(2, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }

  private static void setTime(PreparedStatement statement, int place, Instant time)
      throws SQLException {
    statement.setObject(place, time.atOffset(ZoneOffset.UTC));
  }

  /**
   * Some of what has ended. What a visitor uses at this moment goes the next time, so nobody waits.
   *
   * @return how many. Fewer than {@link #MOST_AT_ONCE} when nothing is left that can go now
   */
  public static int deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.page_visit WHERE id = ANY (ARRAY(
              SELECT id FROM core.page_visit WHERE ends_at <= ? LIMIT ? FOR UPDATE SKIP LOCKED))\
            """)) {
      setTime(change, 1, now);
      change.setInt(2, MOST_AT_ONCE);
      return change.executeUpdate();
    }
  }
}
