package com.filesacross.transfers.requests;

import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import java.sql.Connection;
import java.sql.SQLException;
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

/** Who opened which Request. Everything that shows a Patient to somebody records it here first. */
final class OpeningRows {

  private static final Duration DAY = Duration.ofDays(1);

  /** No page lives longer than the longest session, so afterwards its ID means another opening. */
  private static final Duration LONGEST_PAGE = Duration.ofHours(Setting.SESSION_LENGTH.highest());

  private OpeningRows() {}

  /**
   * Records that this person sees these Requests, except those recorded for the same page. Only
   * then somebody has to wait, and only for the same person, so that the limit is exact.
   *
   * @param requests held by this transaction
   * @param page the same each time that the same page asks. Null when the browser sent none that
   *     can be used, and then it counts as another one
   * @return nothing when all are recorded, or else the moment when the person can open them. Then
   *     none was recorded
   */
  static Optional<Instant> record(
      Connection connection, Clock clock, SignedIn who, Collection<UUID> requests, UUID page)
      throws SQLException {
    var person = who.person();
    if (page != null && missing(connection, clock.instant(), person, requests, page).isEmpty()) {
      return Optional.empty();
    }
    holdPerson(connection, person);
    var now = clock.instant();
    var ofPage = page == null ? Ids.next(now) : page;
    var missing = missing(connection, now, person, requests, ofPage);
    if (missing.isEmpty()) {
      return Optional.empty();
    }
    var limit = SettingValues.count(connection, Setting.REQUEST_OPENINGS_PER_DAY);
    var wait = waitUntil(connection, person, now, limit, missing.size());
    if (wait.isEmpty()) {
      for (var request : missing) {
        add(connection, Ids.next(now), request, person, ofPage, now);
      }
    }
    return wait;
  }

  /**
   * Whether the person can open so many more now, as {@link #record} says it. Nobody is held, so
   * that is only good for refusing early.
   */
  static Optional<Instant> waitUntil(Connection connection, Clock clock, SignedIn who, int more)
      throws SQLException {
    var limit = SettingValues.count(connection, Setting.REQUEST_OPENINGS_PER_DAY);
    return waitUntil(connection, who.person(), clock.instant(), limit, more);
  }

  /** Always the last one that a transaction holds. */
  private static void holdPerson(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT 1 FROM core.person WHERE id = ? FOR NO KEY UPDATE")) {
      question.setObject(1, person);
      question.execute();
    }
  }

  private static List<UUID> missing(
      Connection connection, Instant now, UUID person, Collection<UUID> requests, UUID page)
      throws SQLException {
    var missing = new ArrayList<>(requests);
    try (var question =
        connection.prepareStatement(
            """
            SELECT request_id FROM transfers.request_opening
            WHERE opened_by = ? AND opened_at > ? AND page_id = ?\
            """)) {
      question.setObject(1, person);
      question.setObject(2, now.minus(LONGEST_PAGE).atOffset(ZoneOffset.UTC));
      question.setObject(3, page);
      try (var answer = question.executeQuery()) {
        while (answer.next()) {
          missing.remove(answer.getObject(1, UUID.class));
        }
      }
    }
    return missing;
  }

  private static Optional<Instant> waitUntil(
      Connection connection, UUID person, Instant now, int limit, int more) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT opened_at FROM transfers.request_opening WHERE opened_by = ? AND opened_at > ?
            ORDER BY opened_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, person);
      question.setObject(2, now.minus(DAY).atOffset(ZoneOffset.UTC));
      // More at once than the limit can only be opened when there was nothing else.
      question.setInt(3, Math.max(0, limit - more));
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(DAY))
            : Optional.empty();
      }
    }
  }

  private static void add(
      Connection connection, UUID id, UUID request, UUID person, UUID page, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.request_opening (id, request_id, opened_by, page_id, opened_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setObject(2, request);
      change.setObject(3, person);
      change.setObject(4, page);
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  static boolean has(Connection connection, UUID request, UUID opening) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.request_opening WHERE id = ? AND request_id = ?")) {
      question.setObject(1, opening);
      question.setObject(2, request);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  record OpeningRow(UUID id, UUID person, Instant at) {}

  /**
   * The last one first. None ever changes, so its ID is enough to go on from.
   *
   * @param before the one after which to go on, or null for the beginning
   */
  static List<OpeningRow> openings(Connection connection, UUID request, UUID before, int most)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, opened_by, opened_at FROM transfers.request_opening
            WHERE request_id = ? AND (?::uuid IS NULL OR (opened_at, id) <
              (SELECT opened_at, id FROM transfers.request_opening WHERE id = ?))
            ORDER BY opened_at DESC, id DESC LIMIT ?\
            """)) {
      question.setObject(1, request);
      question.setObject(2, before, java.sql.Types.OTHER);
      question.setObject(3, before, java.sql.Types.OTHER);
      question.setInt(4, most);
      try (var answer = question.executeQuery()) {
        var rows = new ArrayList<OpeningRow>();
        while (answer.next()) {
          rows.add(
              new OpeningRow(
                  answer.getObject(1, UUID.class),
                  answer.getObject(2, UUID.class),
                  answer.getObject(3, OffsetDateTime.class).toInstant()));
        }
        return rows;
      }
    }
  }
}
