package com.filesacross.core.access;

import com.filesacross.core.access.AccessCodes.Purpose;
import com.filesacross.core.access.Grants.TimeLeft;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SecretToken;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Which browsers have an Upload Link open, and which may open it without a code (AD-12). Unlike
 * what {@link Grants} opens, one link can be open in several browsers, and one browser can have
 * several links open: each visit is one link in one browser, so nothing that holds for one link
 * says anything about another (Q-50).
 *
 * <p>A visit alone allows nothing. The module that the link belongs to asks with every use whether
 * the link still works. Whoever calls this holds the link.
 */
@ApplicationScoped
public class LinkVisits {

  /** For one subject within a day. Far more than anybody needs, so it stops only programs. */
  private static final int MOST_WITHOUT_CODE = 100;

  private final AccessCodes codes;
  private final LinkTries tries;
  private final History history;
  private final Clock clock;

  public LinkVisits(AccessCodes codes, LinkTries tries, History history, Clock clock) {
    this.codes = codes;
    this.tries = tries;
    this.history = history;
    this.clock = clock;
  }

  /**
   * A browser that has something open, or needs no code, from now on.
   *
   * @param token a new one, which only this browser gets. What it held before never opens anything
   * @param end when that is over
   */
  public record Started(String token, Instant end) {

    /** Never the token. */
    @Override
    public String toString() {
      return "Started until " + end;
    }
  }

  /**
   * When the visit of this browser ends, or nothing when it has none.
   *
   * @param browser its token for this link, or null
   * @param basis what the link stands on now. A visit that began on something else doesn't count
   */
  public Optional<Instant> endOf(Connection connection, UUID link, String browser, UUID basis)
      throws SQLException {
    return end(connection, "core.link_visit", link, browser, basis);
  }

  /**
   * Whether this browser had the link open or was remembered, whatever became of the link since.
   */
  public boolean isKnown(Connection connection, UUID link, String visit, String remembered)
      throws SQLException {
    return isThere(connection, "core.link_visit", link, visit)
        || isThere(connection, "core.remembered_browser", link, remembered)
            && remembersAny(connection);
  }

  /** From now on this browser has the link open, for the time without activity. */
  public Started start(Connection connection, Link link, UUID basis) throws SQLException {
    var now = clock.instant();
    var end = now.plus(SettingValues.time(connection, Setting.LINK_IDLE));
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.link_visit (id, grant_id, token_hash, basis, started_at, ends_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      return fill(change, link, basis, now, end);
    }
  }

  /** The visitor did something, so the time begins again. Nothing when it had ended. */
  public Optional<Instant> stay(Connection connection, Link link, String browser)
      throws SQLException {
    var now = clock.instant();
    var end = now.plus(SettingValues.time(connection, Setting.LINK_IDLE));
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.link_visit SET ends_at = ?
            WHERE grant_id = ? AND token_hash = ? AND ends_at > ?\
            """)) {
      change.setObject(1, end.atOffset(ZoneOffset.UTC));
      change.setObject(2, link.id());
      change.setBytes(3, SecretToken.hash(browser));
      change.setObject(4, now.atOffset(ZoneOffset.UTC));
      return change.executeUpdate() == 1 ? Optional.of(end) : Optional.empty();
    }
  }

  public TimeLeft timeLeft(Connection connection, Instant end) throws SQLException {
    var untilEnd = Duration.between(clock.instant(), end);
    var warning = SettingValues.time(connection, Setting.LINK_WARNING);
    var untilWarning = untilEnd.minus(warning);
    return new TimeLeft(untilEnd, untilWarning.isNegative() ? Duration.ZERO : untilWarning, true);
  }

  /** The visitor closed it. A browser that is remembered stays so. */
  public static void leave(Connection connection, Link link, String browser) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.link_visit WHERE grant_id = ? AND token_hash = ?")) {
      change.setObject(1, link.id());
      change.setBytes(2, SecretToken.hash(browser));
      change.executeUpdate();
    }
  }

  /**
   * This link needs no code in this browser for some days.
   *
   * @param before the token with which it was remembered until now, or null. It ends
   * @return nothing when no browser is remembered at all
   */
  public Optional<Started> remember(Connection connection, Link link, UUID basis, String before)
      throws SQLException {
    var time = SettingValues.time(connection, Setting.REMEMBERED_BROWSER);
    if (time.isZero()) {
      return Optional.empty();
    }
    if (before != null) {
      try (var change =
          connection.prepareStatement(
              "DELETE FROM core.remembered_browser WHERE grant_id = ? AND token_hash = ?")) {
        change.setObject(1, link.id());
        change.setBytes(2, SecretToken.hash(before));
        change.executeUpdate();
      }
    }
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.remembered_browser (id, grant_id, token_hash, basis, made_at, ends_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      var started = fill(change, link, basis, now, now.plus(time));
      history.record(
          connection,
          HistoryEvent.BROWSER_REMEMBERED,
          Actor.VISITOR,
          link.subject(),
          Detail.of(Detail.Name.DAYS, time.toDays()));
      return Optional.of(started);
    }
  }

  /**
   * Also asks the setting, so that no browser is remembered any more as soon as it says so.
   *
   * @param browser its token for this link, or null
   * @param basis as above
   */
  public boolean isRemembered(Connection connection, UUID link, String browser, UUID basis)
      throws SQLException {
    return end(connection, "core.remembered_browser", link, browser, basis).isPresent()
        && remembersAny(connection);
  }

  private static boolean remembersAny(Connection connection) throws SQLException {
    return !SettingValues.time(connection, Setting.REMEMBERED_BROWSER).isZero();
  }

  /**
   * A visit without a code, in a browser that is remembered. Each one is in the History, so a
   * program that opens and closes the link all the time needs a code after a while.
   */
  public Optional<Started> startRemembered(Connection connection, Link link, UUID basis)
      throws SQLException {
    var event = HistoryEvent.LINK_OPENED_WITHOUT_CODE;
    if (happenedToday(connection, link, event, MOST_WITHOUT_CODE)) {
      return Optional.empty();
    }
    history.record(connection, event, Actor.VISITOR, link.subject());
    return Optional.of(start(connection, link, basis));
  }

  /** So many times within a day. */
  private boolean happenedToday(Connection connection, Link link, HistoryEvent event, int times)
      throws SQLException {
    return History.nthLast(connection, link.subject(), List.of(event), times)
        .filter(last -> last.isAfter(clock.instant().minus(Duration.ofDays(1))))
        .isPresent();
  }

  private Optional<Instant> end(
      Connection connection, String table, UUID link, String browser, UUID basis)
      throws SQLException {
    if (browser == null) {
      return Optional.empty();
    }
    try (var question =
        connection.prepareStatement(
            "SELECT ends_at FROM "
                + table
                + " WHERE grant_id = ? AND token_hash = ? AND ends_at > ? AND basis = ?")) {
      question.setObject(1, link);
      question.setBytes(2, SecretToken.hash(browser));
      question.setObject(3, clock.instant().atOffset(ZoneOffset.UTC));
      question.setObject(4, basis, Types.OTHER);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant())
            : Optional.empty();
      }
    }
  }

  private boolean isThere(Connection connection, String table, UUID link, String browser)
      throws SQLException {
    if (browser == null) {
      return false;
    }
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM " + table + " WHERE grant_id = ? AND token_hash = ? AND ends_at > ?")) {
      question.setObject(1, link);
      question.setBytes(2, SecretToken.hash(browser));
      question.setObject(3, clock.instant().atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  private static Started fill(
      PreparedStatement change, Link link, UUID basis, Instant from, Instant end)
      throws SQLException {
    var token = SecretToken.next();
    change.setObject(1, Ids.next(from));
    change.setObject(2, link.id());
    change.setBytes(3, SecretToken.hash(token));
    change.setObject(4, basis);
    change.setObject(5, from.atOffset(ZoneOffset.UTC));
    change.setObject(6, end.atOffset(ZoneOffset.UTC));
    change.executeUpdate();
    return new Started(token, end);
  }

  /**
   * Whatever is open with this link ends, and no browser is remembered for it any more. Nothing
   * brings it back when the link works again.
   *
   * <p>A suspension ends the same rows without holding the link, and so does {@link
   * AccessCodes#end}. So everybody takes them in one order: visits, browsers, codes, each by its
   * ID. Otherwise two could wait for each other.
   */
  public static void endAll(Connection connection, Link link) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            WITH held AS (SELECT id FROM core.link_visit WHERE grant_id = ? ORDER BY id FOR UPDATE)
            DELETE FROM core.link_visit v USING held WHERE v.id = held.id\
            """)) {
      change.setObject(1, link.id());
      change.executeUpdate();
    }
    forgetBrowsers(connection, link);
  }

  /**
   * Only the second half of that. Whoever has the link open did what it was for, and its page still
   * asks what came of it until the time of the visit is over. The link itself has ended, so the
   * visit opens nothing.
   */
  public static void forgetBrowsers(Connection connection, Link link) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            WITH held AS (
              SELECT id FROM core.remembered_browser WHERE grant_id = ? ORDER BY id FOR UPDATE)
            DELETE FROM core.remembered_browser b USING held WHERE b.id = held.id\
            """)) {
      change.setObject(1, link.id());
      change.executeUpdate();
    }
  }

  /**
   * After a wrong code. When it was one too many by anybody, nothing opens the link from now on,
   * and whatever was open ends. Half as many are only written down for Staff.
   *
   * @param number of the try. Another one that isn't compared yet may be right, so a try counts
   *     only with those before it. As many as the limit or more when it wasn't even counted
   * @param byReference how many others were typed with the Reference and surely compared, see
   *     {@link LinkTries#byReference}
   * @return whether it is locked now
   */
  public boolean afterWrong(Connection connection, Link link, int number, int byReference)
      throws SQLException {
    return link.lockedAt() != null
        || isLockedAfter(
            connection, link, number, tries.wrong(connection, link, false) + byReference);
  }

  /**
   * The same some time after codes were typed with the Reference. Only what was surely compared
   * counts here, whichever way it was typed.
   *
   * @param settled how many with the Reference were surely compared
   * @param all how many with the Reference there are
   * @return false when it must be judged again, because those that may still be right decide it
   */
  public boolean judge(Connection connection, Link link, int settled, int all) throws SQLException {
    return link.lockedAt() != null
        || isLockedAfter(
            connection, link, Integer.MAX_VALUE, tries.wrong(connection, link, true) + settled)
        || !tries.areTooMany(connection, link, all);
  }

  private boolean isLockedAfter(Connection connection, Link link, int number, int wrong)
      throws SQLException {
    var limit = LinkTries.limit(connection);
    if (number < limit || wrong < limit) {
      var half = (limit + 1) / 2;
      if (wrong >= half && !happenedToday(connection, link, HistoryEvent.LINK_WRONG_CODES, 1)) {
        record(connection, link, HistoryEvent.LINK_WRONG_CODES, half);
      }
      return false;
    }
    set(connection, link, "locked_at = ?");
    endAll(connection, link);
    codes.end(connection, Purpose.OPEN_LINK, link.id());
    record(connection, link, HistoryEvent.LINK_LOCKED, limit);
    return true;
  }

  private void record(Connection connection, Link link, HistoryEvent event, int wrong)
      throws SQLException {
    history.record(
        connection,
        event,
        Actor.VISITOR,
        link.subject(),
        Detail.of(Detail.Name.WRONG_TRIES, wrong));
  }

  /** Staff let it be used again, with a new code. The wrong ones begin again at zero. */
  public void unlock(Connection connection, Link link, UUID person) throws SQLException {
    set(connection, link, "locked_at = NULL, unlocked_at = ?");
    history.record(connection, HistoryEvent.LINK_UNLOCKED, Actor.person(person), link.subject());
  }

  private void set(Connection connection, Link link, String what) throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE core.access_grant SET " + what + " WHERE id = ?")) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, link.id());
      change.executeUpdate();
    }
  }

  /**
   * What has ended, and tries that no limit counts any more. What somebody holds at this moment
   * goes the next time, so nobody waits.
   */
  public static void deleteOld(Connection connection, Instant now) throws SQLException {
    for (var sql :
        List.of(
            """
            WITH held AS (SELECT id FROM core.link_visit WHERE ends_at <= ? FOR UPDATE SKIP LOCKED)
            DELETE FROM core.link_visit v USING held WHERE v.id = held.id\
            """,
            """
            WITH held AS (
              SELECT id FROM core.remembered_browser WHERE ends_at <= ? FOR UPDATE SKIP LOCKED)
            DELETE FROM core.remembered_browser b USING held WHERE b.id = held.id\
            """)) {
      try (var change = connection.prepareStatement(sql)) {
        change.setObject(1, now.atOffset(ZoneOffset.UTC));
        change.executeUpdate();
      }
    }
    LinkTries.deleteOld(connection, now);
  }
}
