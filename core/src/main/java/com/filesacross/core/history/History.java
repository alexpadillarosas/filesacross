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

  /** Whether this person did this with this file. */
  public static boolean has(
      Connection connection, HistoryEvent event, UUID subjectId, UUID person, UUID file)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.history WHERE subject_id = ? AND type = ? AND actor_id = ?
              AND details ->> 'FILE' = ? LIMIT 1\
            """)) {
      question.setObject(1, subjectId);
      question.setString(2, event.name());
      question.setObject(3, person);
      question.setString(4, file.toString());
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /** When this person did this the last time with this number. */
  public static Optional<Instant> last(
      Connection connection, HistoryEvent event, UUID subjectId, UUID person, int number)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT max(happened_at) FROM core.history
            WHERE subject_id = ? AND type = ? AND actor_id = ? AND details ->> 'NUMBER' = ?\
            """)) {
      question.setObject(1, subjectId);
      question.setString(2, event.name());
      question.setObject(3, person);
      question.setString(4, Integer.toString(number));
      try (var answer = question.executeQuery()) {
        answer.next();
        return Optional.ofNullable(answer.getObject(1, OffsetDateTime.class))
            .map(OffsetDateTime::toInstant);
      }
    }
  }

  /** When the last entry of this kind with one of these reasons was written. */
  public static Optional<Instant> lastWith(
      Connection connection,
      HistoryEvent event,
      UUID subjectId,
      Collection<? extends Enum<?>> reasons)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT happened_at FROM core.history
            WHERE subject_id = ? AND type = ? AND details ->> 'REASON' = ANY (?)
            ORDER BY happened_at DESC LIMIT 1\
            """)) {
      question.setObject(1, subjectId);
      question.setString(2, event.name());
      question.setArray(
          3, connection.createArrayOf("text", reasons.stream().map(Enum::name).toArray()));
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant())
            : Optional.empty();
      }
    }
  }

  /**
   * An entry about something that somebody chose from a short list, or that we chose.
   *
   * @param reason or null when there is none
   * @param signer which kind of person it is about, or null
   */
  public record Chosen(
      UUID subject, HistoryEvent event, String choice, String reason, String signer, Instant at) {}

  /** Every entry of these kinds about any of these, the oldest first. Only kinds with a choice. */
  public static List<Chosen> chosen(
      Connection connection, Collection<UUID> subjects, Collection<HistoryEvent> events)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT subject_id, type, details ->> 'CHOICE', details ->> 'REASON',
              details ->> 'SIGNER', happened_at
            FROM core.history WHERE subject_id = ANY (?) AND type = ANY (?)
            ORDER BY happened_at, id\
            """)) {
      question.setArray(1, connection.createArrayOf("uuid", subjects.toArray()));
      question.setArray(
          2, connection.createArrayOf("text", events.stream().map(Enum::name).toArray()));
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Chosen>();
        while (answer.next()) {
          found.add(
              new Chosen(
                  answer.getObject(1, UUID.class),
                  HistoryEvent.valueOf(answer.getString(2)),
                  answer.getString(3),
                  answer.getString(4),
                  answer.getString(5),
                  answer.getObject(6, OffsetDateTime.class).toInstant()));
        }
        return found;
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

  /** The status that this had before the one it has now, or nothing when it never changed. */
  public static Optional<String> statusBefore(Connection connection, UUID subject)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT details #>> '{STATUS,OLD}' FROM core.history
            WHERE subject_id = ? AND details #>> '{STATUS,NEW}' IS NOT NULL
            ORDER BY happened_at DESC, id DESC LIMIT 1\
            """)) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.ofNullable(answer.getString(1)) : Optional.empty();
      }
    }
  }

  /**
   * @param into how often it got the status
   * @param outOf how often it had it no more afterwards
   */
  public record Turns(int into, int outOf) {}

  /** What happened with one status of this from a moment on. */
  public static Turns turns(Connection connection, UUID subject, Enum<?> status, Instant from)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) FILTER (WHERE details #>> '{STATUS,NEW}' = ?),
              count(*) FILTER (WHERE details #>> '{STATUS,OLD}' = ?)
            FROM core.history
            WHERE subject_id = ? AND happened_at >= ?
              AND details #>> '{STATUS,OLD}' IS DISTINCT FROM details #>> '{STATUS,NEW}'\
            """)) {
      question.setString(1, status.name());
      question.setString(2, status.name());
      question.setObject(3, subject);
      question.setObject(4, from.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return new Turns(answer.getInt(1), answer.getInt(2));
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
   * The same for one kind, counted apart for whoever of FilesAcross acts in the practice and for
   * everybody else. So neither can use up what the other may do.
   */
  public static Optional<Instant> nthLast(
      Connection connection, UUID subject, HistoryEvent event, boolean isBySupport, int place)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT happened_at FROM core.history
            WHERE subject_id = ? AND type = ? AND (actor_kind = 'SUPPORT') = ?
            ORDER BY happened_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, subject);
      question.setString(2, event.name());
      question.setBoolean(3, isBySupport);
      question.setInt(4, place - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant())
            : Optional.empty();
      }
    }
  }

  /** The same for one kind, and only what this person did. */
  public static Optional<Instant> nthLast(
      Connection connection, UUID subject, HistoryEvent event, UUID person, int place)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT happened_at FROM core.history
            WHERE subject_id = ? AND type = ? AND actor_id = ?
            ORDER BY happened_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, subject);
      question.setString(2, event.name());
      question.setObject(3, person);
      question.setInt(4, place - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant())
            : Optional.empty();
      }
    }
  }

  /**
   * Who did something last, and when.
   *
   * @param actorName as it is now, also of somebody who left. Null when there is none
   */
  public record Done(Instant at, String actorName) {}

  /** The last entry of this kind, or nothing when there is none. */
  public static Optional<Done> newest(Connection connection, UUID subject, HistoryEvent event)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT h.happened_at, p.name FROM core.history h
              LEFT JOIN core.person p ON p.id = h.actor_id
            WHERE h.subject_id = ? AND h.type = ? ORDER BY h.happened_at DESC, h.id DESC LIMIT 1\
            """)) {
      question.setObject(1, subject);
      question.setString(2, event.name());
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Done(
                    answer.getObject(1, OffsetDateTime.class).toInstant(), answer.getString(2)))
            : Optional.empty();
      }
    }
  }

  /**
   * Files that came together and ended.
   *
   * @param round with which time they came
   * @param files how many
   * @param blocked how many of those nobody could open, because of a virus
   */
  public record EndedFiles(Instant at, int round, int files, int blocked) {}

  /** What every entry of this kind says, the newest first. Only for one that has all of this. */
  public static List<EndedFiles> endedFiles(Connection connection, UUID subject, HistoryEvent event)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT happened_at, (details ->> 'ROUND')::integer, (details ->> 'FILES')::integer,
              (details ->> 'NUMBER')::integer
            FROM core.history WHERE subject_id = ? AND type = ? ORDER BY happened_at DESC, id DESC\
            """)) {
      question.setObject(1, subject);
      question.setString(2, event.name());
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<EndedFiles>();
        while (answer.next()) {
          found.add(
              new EndedFiles(
                  answer.getObject(1, OffsetDateTime.class).toInstant(),
                  answer.getInt(2),
                  answer.getInt(3),
                  answer.getInt(4)));
        }
        return found;
      }
    }
  }

  /**
   * Everybody who did this with one of these files, by the name as it is now, also of somebody who
   * left. In the order of the names, and nobody twice.
   */
  public static List<String> whoDid(
      Connection connection, UUID subject, HistoryEvent event, Collection<UUID> files)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT p.name FROM core.person p WHERE p.id IN (SELECT h.actor_id FROM core.history h
              WHERE h.subject_id = ? AND h.type = ? AND h.details ->> 'FILE' = ANY (?))
            ORDER BY p.name, p.id\
            """)) {
      question.setObject(1, subject);
      question.setString(2, event.name());
      question.setArray(
          3, connection.createArrayOf("text", files.stream().map(UUID::toString).toArray()));
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<String>();
        while (answer.next()) {
          found.add(answer.getString(1));
        }
        return found;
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
              (h.details #>> '{DEADLINE,OLD}')::date, (h.details #>> '{DEADLINE,NEW}')::date,
              CASE jsonb_typeof(h.details -> 'FILES') WHEN 'number'
                THEN (h.details ->> 'FILES')::integer END,
              CASE jsonb_typeof(h.details -> 'NUMBER') WHEN 'number'
                THEN (h.details ->> 'NUMBER')::integer END,
              CASE jsonb_typeof(h.details -> 'ROUND') WHEN 'number'
                THEN (h.details ->> 'ROUND')::integer END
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
                  answer.getObject(20, Integer.class),
                  answer.getObject(18, LocalDate.class),
                  answer.getObject(19, LocalDate.class),
                  answer.getObject(21, Integer.class),
                  answer.getObject(22, Integer.class),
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
            SELECT h.id, h.happened_at, coalesce(p.name, p.email), h.actor_kind = 'SUPPORT', (h.details #>> '{VALUE,OLD}')::integer,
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
                  answer.getBoolean(4),
                  answer.getInt(5),
                  answer.getInt(6),
                  answer.getString(7),
                  answer.getString(8),
                  answer.getBoolean(9)));
        }
        return changes;
      }
    }
  }

  /** What a page shows at once of what follows. */
  private static final int SHOWN = 50;

  /**
   * The newest changes of these kinds in the practice of the transaction, for its Practice Admin.
   *
   * @param types about the practice, or about its people and whoever is invited
   */
  public static PracticeChange.Newest changes(Connection connection, Collection<HistoryEvent> types)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT h.id, h.type, h.happened_at,
              CASE h.actor_kind WHEN 'SUPPORT' THEN 'SUPPORT'
                -- A person who isn't one of the practice is the Super Admin.
                WHEN 'PERSON' THEN CASE WHEN p.id IS NULL THEN 'FILESACROSS' ELSE 'PERSON' END
                ELSE 'FILESACROSS' END,
              coalesce(p.name, p.email), coalesce(a.name, a.email, i.name),
              ARRAY(SELECT v.key FROM jsonb_each(h.details) v WHERE v.key = ANY (?) ORDER BY 1),
              ARRAY(SELECT CASE WHEN jsonb_typeof(v.value) = 'object' THEN v.value ->> 'OLD'
                  WHEN h.type = 'PERSON_REMOVED' THEN v.value #>> '{}' END FROM jsonb_each(h.details) v WHERE v.key = ANY (?)
                ORDER BY v.key),
              ARRAY(SELECT CASE jsonb_typeof(v.value) WHEN 'object' THEN v.value ->> 'NEW'
                  ELSE nullif(v.value #>> '{}', CASE h.type WHEN 'PERSON_REMOVED'
                    THEN v.value #>> '{}' END) END
                FROM jsonb_each(h.details) v WHERE v.key = ANY (?) ORDER BY v.key)
            FROM core.history h LEFT JOIN core.person p ON p.id = h.actor_id
              LEFT JOIN core.person a ON a.id = h.subject_id
              LEFT JOIN core.invitation i ON i.id = h.subject_id
            WHERE h.type = ANY (?)
            ORDER BY h.happened_at DESC, h.id DESC LIMIT ?\
            """)) {
      var names =
          connection.createArrayOf(
              "text",
              Arrays.stream(PracticeChange.What.values()).map(PracticeChange.What::name).toArray());
      question.setArray(1, names);
      question.setArray(2, names);
      question.setArray(3, names);
      question.setArray(
          4, connection.createArrayOf("text", types.stream().map(Enum::name).toArray()));
      question.setInt(5, SHOWN + 1);
      try (var answer = question.executeQuery()) {
        var changes = new ArrayList<PracticeChange>();
        while (answer.next()) {
          var whats = (String[]) answer.getArray(7).getArray();
          var before = (String[]) answer.getArray(8).getArray();
          var after = (String[]) answer.getArray(9).getArray();
          var values = new ArrayList<PracticeChange.Value>();
          for (var i = 0; i < whats.length; i++) {
            values.add(
                new PracticeChange.Value(
                    PracticeChange.What.valueOf(whats[i]), before[i], after[i]));
          }
          changes.add(
              new PracticeChange(
                  answer.getObject(1, UUID.class),
                  HistoryEvent.valueOf(answer.getString(2)),
                  answer.getObject(3, OffsetDateTime.class).toInstant(),
                  PracticeChange.By.valueOf(answer.getString(4)),
                  answer.getString(5),
                  answer.getString(6),
                  List.copyOf(values)));
        }
        return new PracticeChange.Newest(
            changes.stream().limit(SHOWN).toList(), changes.size() > SHOWN);
      }
    }
  }

  /** The newest entries about the Super Admin acting in practices. Only the platform has any. */
  public static List<Visit> visits(Connection connection, int most) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT h.id, h.type, h.happened_at, o.found_name, h.details ->> 'PAGE'
            FROM core.history h JOIN core.list_practices() o ON o.found_practice_id = h.subject_id
            WHERE h.practice_id IS NULL AND h.type = ANY (?)
            ORDER BY h.happened_at DESC, h.id DESC LIMIT ?\
            """)) {
      question.setArray(
          1,
          connection.createArrayOf(
              "text",
              new String[] {
                HistoryEvent.PRACTICE_HELP_STARTED.name(),
                HistoryEvent.PRACTICE_HELP_LEFT.name(),
                HistoryEvent.PRACTICE_HELP_ENDED.name(),
                HistoryEvent.PRACTICE_PAGE_SEEN.name()
              }));
      question.setInt(2, most);
      try (var answer = question.executeQuery()) {
        var visits = new ArrayList<Visit>();
        while (answer.next()) {
          visits.add(
              new Visit(
                  answer.getObject(1, UUID.class),
                  answer.getString(2),
                  answer.getObject(3, OffsetDateTime.class).toInstant(),
                  answer.getString(4),
                  answer.getString(5)));
        }
        return visits;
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
