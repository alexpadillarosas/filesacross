package com.filesacross.core.history;

import com.filesacross.core.database.ForGood;
import com.filesacross.core.ids.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The only writer and reader of the History (AD-6). It writes in the transaction of what it
 * records, so an entry belongs to the practice of that transaction.
 */
@ApplicationScoped
public class History {

  private final Clock clock;

  public History(Clock clock) {
    this.clock = clock;
  }

  /**
   * @param subjectId what it is about, or null when that is unknown
   */
  public void record(
      Connection connection, HistoryEvent event, Actor actor, UUID subjectId, Detail... details)
      throws SQLException {
    recordAt(connection, clock.instant(), event, actor, subjectId, details);
  }

  /** For something that ended by itself, and is noticed only later. */
  public void recordAt(
      Connection connection,
      Instant now,
      HistoryEvent event,
      Actor actor,
      UUID subjectId,
      Detail... details)
      throws SQLException {
    try (var statement =
        connection.prepareStatement(
            """
            INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details)
            VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)\
            """)) {
      statement.setObject(1, Ids.next(now));
      statement.setString(2, event.name());
      statement.setObject(3, now.atOffset(ZoneOffset.UTC));
      statement.setString(4, actor.kind().name());
      statement.setObject(5, actor.personId());
      statement.setObject(6, subjectId);
      statement.setString(7, Detail.asJson(List.of(details)));
      statement.executeUpdate();
    }
  }

  /** Whether there is an entry already, so that repeating something useless doesn't fill it. */
  public static boolean has(
      Connection connection, HistoryEvent event, UUID subjectId, Enum<?> reason)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.history
            WHERE subject_id = ? AND type = ? AND details ->> 'REASON' = ? LIMIT 1\
            """)) {
      question.setObject(1, subjectId);
      question.setString(2, event.name());
      question.setString(3, reason.name());
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** Whether any of these ever got this status, also when it has another one now. */
  public static boolean everHad(Connection connection, Collection<UUID> subjects, Enum<?> status)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.history
            WHERE subject_id = ANY (?) AND details #>> '{STATUS,NEW}' = ? LIMIT 1\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", subjects.toArray()));
      question.setString(2, status.name());
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** When the last entry about this was written, not after a moment. */
  public static Optional<Instant> lastUntil(Connection connection, UUID subject, Instant moment)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT happened_at FROM core.history WHERE subject_id = ? AND happened_at <= ?
            ORDER BY happened_at DESC LIMIT 1\
            """)) {
      question.setObject(1, subject);
      question.setObject(2, moment.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant())
            : Optional.empty();
      }
    }
  }

  /**
   * When the last but so many of these entries was written, for a limit.
   *
   * @param place 1 for the last one
   */
  public static Optional<Instant> nthLast(
      Connection connection, UUID subject, Collection<HistoryEvent> events, int place)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT happened_at FROM core.history WHERE subject_id = ? AND type = ANY (?)
            ORDER BY happened_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, subject);
      question.setArray(
          2, connection.createArrayOf("text", events.stream().map(Enum::name).toArray()));
      question.setInt(3, place - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant())
            : Optional.empty();
      }
    }
  }

  /**
   * What entries are about.
   *
   * @param whole what the subject is a part of
   * @param from entries about the whole that are older don't count
   */
  public record About(UUID subject, UUID whole, Instant from) {}

  private static final String ABOUT =
      " h.subject_id = ANY (?) AND (h.subject_id = ? OR h.happened_at >= ?) ";

  /** Whether an entry is one about this. */
  public static boolean has(Connection connection, About about, UUID entry) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM core.history h WHERE" + ABOUT + "AND h.id = ?")) {
      fill(connection, question, about);
      question.setObject(4, entry);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * The newest entries, the newest first. An entry never changes, so its ID is enough to go on
   * from.
   *
   * @param before the entry after which to go on, or null for the beginning
   * @param most how many
   */
  public static List<HistoryEntry> about(Connection connection, About about, UUID before, int most)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT h.id, h.type, h.happened_at, h.actor_kind, p.id IS NOT NULL, p.name,
              h.details #>> '{STATUS,OLD}', h.details #>> '{STATUS,NEW}', h.details ->> 'REASON',
              CASE jsonb_typeof(h.details -> 'CHANGED') WHEN 'array'
                THEN ARRAY(SELECT jsonb_array_elements_text(h.details -> 'CHANGED')) END,
              CASE jsonb_typeof(h.details -> 'WRONG_TRIES') WHEN 'number'
                THEN (h.details ->> 'WRONG_TRIES')::integer END,
              h.details ->> 'METHOD', h.details ->> 'DEVICE',
              h.details ->> 'SIGNER', h.details ->> 'CHOICE',
              h.details #>> '{PRIVATE_PERSON_CHECK,OLD}', h.details #>> '{PRIVATE_PERSON_CHECK,NEW}',
              (h.details #>> '{DEADLINE,OLD}')::date, (h.details #>> '{DEADLINE,NEW}')::date
            FROM core.history h LEFT JOIN core.person p ON p.id = h.actor_id
            WHERE\
            """
                + ABOUT
                + """
                AND (?::uuid IS NULL OR (h.happened_at, h.id) <
                  (SELECT b.happened_at, b.id FROM core.history b WHERE b.id = ?))
                ORDER BY h.happened_at DESC, h.id DESC LIMIT ?\
                """)) {
      fill(connection, question, about);
      question.setObject(4, before, java.sql.Types.OTHER);
      question.setObject(5, before, java.sql.Types.OTHER);
      question.setInt(6, most);
      try (var answer = question.executeQuery()) {
        var entries = new ArrayList<HistoryEntry>();
        while (answer.next()) {
          var changed = answer.getArray(10);
          entries.add(
              new HistoryEntry(
                  answer.getObject(1, UUID.class),
                  answer.getString(2),
                  answer.getObject(3, OffsetDateTime.class).toInstant(),
                  kindOf(answer.getString(4)),
                  answer.getBoolean(5),
                  answer.getString(6),
                  answer.getString(7),
                  answer.getString(8),
                  answer.getString(9),
                  answer.getString(12),
                  answer.getString(13),
                  answer.getString(14),
                  answer.getString(15),
                  answer.getString(16),
                  answer.getString(17),
                  answer.getObject(11, Integer.class),
                  answer.getObject(18, LocalDate.class),
                  answer.getObject(19, LocalDate.class),
                  changed == null ? List.of() : List.of((String[]) changed.getArray())));
        }
        return entries;
      }
    }
  }

  /** The newest changes of one setting, the newest first, by the practice or for the platform. */
  public static List<SettingChange> ofSetting(Connection connection, Enum<?> setting, int most)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT h.id, h.happened_at, coalesce(p.name, p.email), (h.details #>> '{VALUE,OLD}')::integer,
              (h.details #>> '{VALUE,NEW}')::integer, h.details #>> '{SOURCE,OLD}',
              h.details #>> '{SOURCE,NEW}', h.details ->> 'CHOICE' = 'OPEN_WORK_TOO'
            FROM core.history h LEFT JOIN core.person p ON p.id = h.actor_id
            WHERE h.type = 'SETTING_CHANGED' AND h.details ->> 'SETTING' = ?
            ORDER BY h.happened_at DESC, h.id DESC LIMIT ?\
            """)) {
      question.setString(1, setting.name());
      question.setInt(2, most);
      try (var answer = question.executeQuery()) {
        var changes = new ArrayList<SettingChange>();
        while (answer.next()) {
          changes.add(
              new SettingChange(
                  answer.getObject(1, UUID.class),
                  answer.getObject(2, OffsetDateTime.class).toInstant(),
                  answer.getString(3),
                  answer.getInt(4),
                  answer.getInt(5),
                  answer.getString(6),
                  answer.getString(7),
                  answer.getBoolean(8)));
        }
        return changes;
      }
    }
  }

  /**
   * Removes every entry about these. Only the command that deletes may do that (AD-6), and only its
   * database role can: a build test finds any other caller.
   */
  public static void delete(Connection connection, Collection<UUID> subjects) throws SQLException {
    ForGood.delete(connection, "core.history", "subject_id", subjects);
  }

  private static void fill(Connection connection, PreparedStatement question, About about)
      throws SQLException {
    question.setArray(
        1, connection.createArrayOf("uuid", new UUID[] {about.subject(), about.whole()}));
    question.setObject(2, about.subject());
    question.setObject(3, about.from().atOffset(ZoneOffset.UTC));
  }

  private static Actor.Kind kindOf(String name) {
    return Arrays.stream(Actor.Kind.values())
        .filter(one -> one.name().equals(name))
        .findFirst()
        .orElse(null);
  }
}
