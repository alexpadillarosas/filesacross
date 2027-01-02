package com.filesacross.core.help;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.history.Visit;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.HelpLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The Super Admin acts in one practice, in one tab, to help with its settings and accounts. An
 * entry here says so, and every request of that tab names it. What such a request can reach is
 * decided by the gate and by {@link PracticeScope#helping}. All of this belongs to the platform, so
 * no practice sees when somebody was there.
 */
@ApplicationScoped
public class PracticeHelps {

  /**
   * What the person can look at while acting in a practice. Each is recorded once for each entry.
   * The names are stored.
   */
  public enum Page {
    DETAILS,
    SETTINGS,
    PEOPLE,
    /** Of one person, before a reset. */
    RESET,
    CHANGES_OF_DETAILS,
    CHANGES_OF_PEOPLE;

    /** Nothing for an action that changes something, or that shows nothing of the practice. */
    public static Optional<Page> of(Action action) {
      return Optional.ofNullable(
          switch (action) {
            // The public page is a section of the same page.
            case SEE_PRACTICE_DETAILS, SEE_OWN_PUBLIC_PAGE -> DETAILS;
            case SEE_OWN_SETTINGS -> SETTINGS;
            case LIST_OWN_PEOPLE -> PEOPLE;
            case SEE_RESET_OF_PRACTICE_ADMIN -> RESET;
            case SEE_CHANGES_OF_DETAILS -> CHANGES_OF_DETAILS;
            case SEE_CHANGES_OF_PEOPLE -> CHANGES_OF_PEOPLE;
            default -> null;
          });
    }
  }

  /**
   * @param visits the newest first
   * @param isMoreLeft whether there are older ones, which the page doesn't show
   */
  public record Visits(List<Visit> visits, boolean isMoreLeft) {}

  /** Entries on the page of the Super Admin. */
  private static final int SHOWN = 100;

  /**
   * In one session at the same time. Far more tabs than anybody has open, so that pressing again
   * and again doesn't fill the table. Then the one goes whose time would be over first: usually the
   * one in which nobody has done anything for longest.
   */
  static final int MOST_AT_ONCE = 20;

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public PracticeHelps(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Begins to act in a practice.
   *
   * @return the ID of the entry, or nothing when there is no such practice
   */
  public Optional<UUID> start(SignedIn superAdmin, UUID practice) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          PracticeLock.check(connection, clock, superAdmin, Action.HELP_PRACTICE);
          if (Lookups.practice(connection, practice).isEmpty()) {
            return Optional.empty();
          }
          var now = clock.instant();
          var id = Ids.next(now);
          endFirst(connection, superAdmin, now);
          try (var change =
              connection.prepareStatement(
                  """
                  INSERT INTO core.practice_help (id, session_id, helped_practice_id, started_at,
                    ends_at)
                  SELECT ?, id, ?, ?, least(?, expires_at) FROM core.session WHERE token_hash = ?\
                  """)) {
            change.setObject(1, id);
            change.setObject(2, practice);
            change.setObject(3, at(now));
            change.setObject(4, at(end(connection, now)));
            change.setBytes(5, superAdmin.session());
            if (change.executeUpdate() != 1) {
              // The session ended since the gate was asked.
              throw new RefusedException(Decision.NOT_SIGNED_IN);
            }
          }
          history.record(
              connection, HistoryEvent.PRACTICE_HELP_STARTED, superAdmin.actor(), practice);
          return Optional.of(id);
        });
  }

  private void endFirst(Connection connection, SignedIn who, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.practice_help WHERE id IN (
              SELECT h.id FROM core.practice_help h JOIN core.session s ON s.id = h.session_id
              WHERE s.token_hash = ? ORDER BY h.ends_at DESC, h.id DESC OFFSET ?)
            RETURNING helped_practice_id, least(ends_at, ?)\
            """)) {
      change.setBytes(1, who.session());
      change.setInt(2, MOST_AT_ONCE - 1);
      change.setObject(3, at(now));
      recordEnds(connection, change);
    }
  }

  /**
   * "Leave". Waits for a change that is under way. From then on, nothing that names this entry goes
   * through. When that takes too long, the person still acts in the practice, and can try again.
   */
  public void stop(SignedIn helper) {
    LimitedTime.run(
        transactions,
        PracticeScope.PLATFORM,
        "Leaving a practice",
        connection -> {
          HelpLock.hold(connection, helper.help());
          var now = clock.instant();
          try (var change =
              connection.prepareStatement(
                  """
                  DELETE FROM core.practice_help h USING core.session s
                  WHERE h.id = ? AND s.id = h.session_id AND s.token_hash = ? AND h.ends_at > ?
                  RETURNING h.helped_practice_id\
                  """)) {
            fill(change, helper, now);
            try (var answer = change.executeQuery()) {
              if (answer.next()) {
                history.record(
                    connection,
                    HistoryEvent.PRACTICE_HELP_LEFT,
                    Actor.person(helper.person()),
                    answer.getObject(1, UUID.class));
              }
            }
          }
          return null;
        });
  }

  /**
   * The person did something, so the time begins again. It never brings back what has ended, and
   * never outlasts the session.
   *
   * @throws RefusedException when it has ended since the gate was asked
   */
  public void goOn(SignedIn helper) {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = clock.instant();
          try (var change =
              connection.prepareStatement(
                  """
                  UPDATE core.practice_help h SET ends_at = least(?, s.expires_at)
                  FROM core.session s
                  WHERE h.id = ? AND s.id = h.session_id AND s.token_hash = ? AND h.ends_at > ?\
                  """)) {
            change.setObject(1, at(end(connection, now)));
            change.setObject(2, helper.help());
            change.setBytes(3, helper.session());
            change.setObject(4, at(now));
            if (change.executeUpdate() == 0) {
              throw new RefusedException(Decision.HELP_ENDED);
            }
          }
          return null;
        });
  }

  /**
   * Records that a page was looked at, before anything of it is given. Only the first time.
   *
   * @throws RefusedException when it has ended since the gate was asked. Then nothing is given
   */
  public void look(SignedIn helper, Page page) {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = at(clock.instant());
          try (var change =
              connection.prepareStatement(
                  """
                  UPDATE core.practice_help h SET looked_at =
                    CASE WHEN ? = ANY (h.looked_at) THEN h.looked_at ELSE h.looked_at || ?::text END
                  FROM core.session s
                  WHERE h.id = ? AND s.id = h.session_id AND s.token_hash = ? AND h.ends_at > ?
                    AND s.expires_at > ?
                  RETURNING h.helped_practice_id, ? = ANY (old.looked_at)\
                  """)) {
            change.setString(1, page.name());
            change.setString(2, page.name());
            change.setObject(3, helper.help());
            change.setBytes(4, helper.session());
            change.setObject(5, now);
            change.setObject(6, now);
            change.setString(7, page.name());
            try (var answer = change.executeQuery()) {
              if (!answer.next()) {
                throw new RefusedException(Decision.HELP_ENDED);
              }
              if (!answer.getBoolean(2)) {
                history.record(
                    connection,
                    HistoryEvent.PRACTICE_PAGE_SEEN,
                    Actor.person(helper.person()),
                    answer.getObject(1, UUID.class),
                    Detail.of(Detail.Name.PAGE, page));
              }
            }
          }
          return null;
        });
  }

  /** For the clean-up: those whose time is over, or whose session is gone. It writes that down. */
  public void removeOver() {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          try (var change =
              connection.prepareStatement(
                  """
                  DELETE FROM core.practice_help WHERE id IN (
                    SELECT h.id FROM core.practice_help h WHERE h.ends_at <= ?
                      OR NOT EXISTS (SELECT FROM core.session s WHERE s.id = h.session_id)
                    FOR UPDATE SKIP LOCKED)
                  RETURNING helped_practice_id, least(ends_at, ?)\
                  """)) {
            var now = at(clock.instant());
            change.setObject(1, now);
            change.setObject(2, now);
            recordEnds(connection, change);
          }
          return null;
        });
  }

  /** The newest visits of the Super Admin to all practices. */
  public Visits visits() {
    var found =
        transactions.run(
            PracticeScope.PLATFORM, connection -> History.visits(connection, SHOWN + 1));
    return new Visits(found.stream().limit(SHOWN).toList(), found.size() > SHOWN);
  }

  private void recordEnds(Connection connection, PreparedStatement change) throws SQLException {
    try (var answer = change.executeQuery()) {
      while (answer.next()) {
        history.recordAt(
            connection,
            answer.getObject(2, OffsetDateTime.class).toInstant(),
            HistoryEvent.PRACTICE_HELP_ENDED,
            Actor.JOB,
            answer.getObject(1, UUID.class));
      }
    }
  }

  private static void fill(PreparedStatement change, SignedIn helper, Instant now)
      throws SQLException {
    change.setObject(1, helper.help());
    change.setBytes(2, helper.session());
    change.setObject(3, at(now));
  }

  private static Instant end(Connection connection, Instant now) throws SQLException {
    return now.plus(SettingValues.time(connection, Setting.HELP_IDLE));
  }

  private static OffsetDateTime at(Instant moment) {
    return moment.atOffset(ZoneOffset.UTC);
  }
}
