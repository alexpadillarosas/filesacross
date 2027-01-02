package com.filesacross.core.signin;

import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Caller.Step;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Sessions are rows in the database, so ending one works on the next request (AD-13). */
@ApplicationScoped
public class Sessions {

  /**
   * @param caller a person, or somebody whose sign-in still misses a step
   * @param scope the practice of that person, for everything the request does
   * @param timeZone in use in that practice, or null without a practice
   * @param email of that person
   * @param mode of that person
   * @param palette of that person, and of the practice
   * @param helped the practice that the Super Admin acts in, or null
   */
  public record Found(
      Caller caller,
      Instant endsAt,
      PracticeScope scope,
      String timeZone,
      String email,
      Mode.Stored mode,
      Palette.Stored palette,
      Helped helped) {}

  /**
   * @param name as it is now
   * @param endsAt unless the person does something before
   */
  public record Helped(UUID practice, String name, Instant endsAt) {}

  /**
   * @param untilWarning zero when the warning is due
   */
  public record TimeLeft(Duration untilEnd, Duration untilWarning) {}

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public Sessions(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Whose session a token belongs to. One whose time is over is removed.
   *
   * @param token from the browser, or null
   */
  public Optional<Found> find(String token) {
    if (token == null) {
      return Optional.empty();
    }
    var scope = scopeOf(token);
    return transactions.run(
        scope,
        connection -> {
          var now = clock.instant();
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT p.id, p.role, s.step, s.expires_at, o.time_zone, p.email, p.mode,
                    p.mode_version, p.palette, o.palette, p.palette_version, o.id IS NOT NULL
                  FROM core.session s JOIN core.person p ON p.id = s.person_id
                    LEFT JOIN core.practice o ON o.id = p.practice_id
                  WHERE s.token_hash = ? AND p.removed_at IS NULL\
                  """)) {
            question.setBytes(1, SecretToken.hash(token));
            try (var answer = question.executeQuery()) {
              if (!answer.next()) {
                return Optional.empty();
              }
              var person = answer.getObject(1, UUID.class);
              var role = Role.valueOf(answer.getString(2));
              var step = answer.getString(3);
              var endsAt = answer.getObject(4, OffsetDateTime.class).toInstant();
              if (!now.isBefore(endsAt)) {
                deleteOld(connection, now);
                return Optional.empty();
              }
              return Optional.of(
                  new Found(
                      step == null
                          ? new Caller.Person(person, role, PracticeStates.current(connection))
                          : new Caller.Unfinished(person, role, Step.valueOf(step)),
                      endsAt,
                      scope,
                      answer.getBoolean(12) ? TimeZones.inUse(answer.getString(5)) : null,
                      answer.getString(6),
                      new Mode.Stored(Mode.valueOf(answer.getString(7)), answer.getInt(8)),
                      Palette.Stored.read(answer, 9),
                      null));
            }
          }
        });
  }

  /**
   * Whose session a token belongs to, when the request says that it acts in a practice. An entry
   * that doesn't count is never left out: see {@link Caller.FormerHelper}.
   *
   * @param help the entry that the request names. Null for one that can't be read
   */
  public Optional<Found> findHelping(String token, UUID help) {
    return find(token)
        .map(session ->
            helping(session, SecretToken.hash(token), help)
                .orElseGet(() ->
                    new Found(
                        new Caller.FormerHelper(session.caller()),
                        session.endsAt(),
                        PracticeScope.NONE,
                        session.timeZone(),
                        session.email(),
                        session.mode(),
                        session.palette(),
                        null)));
  }

  private Optional<Found> helping(Found session, byte[] tokenHash, UUID help) {
    if (help == null
        || !(session.caller() instanceof Caller.Person(var person, var role, _))
        || role != Role.SUPER_ADMIN) {
      return Optional.empty();
    }
    var now = clock.instant();
    return transactions
        .run(
            PracticeScope.NONE,
            connection -> Lookups.practiceHelp(connection, tokenHash, help, now))
        .map(found -> {
          var scope = PracticeScope.helping(found.practice());
          return transactions.run(
              scope,
              connection -> {
                try (var question =
                        connection.prepareStatement("SELECT name, time_zone FROM core.practice");
                    var answer = question.executeQuery()) {
                  answer.next();
                  return new Found(
                      new Caller.Helper(person, help, PracticeStates.current(connection)),
                      session.endsAt(),
                      scope,
                      TimeZones.inUse(answer.getString(2)),
                      session.email(),
                      session.mode(),
                      session.palette(),
                      new Helped(found.practice(), answer.getString(1), found.endsAt()));
                }
              });
        });
  }

  /**
   * Who somebody is at this moment, or a visitor when that session has ended or still misses a
   * step. A transaction for a practice can't see the Super Admin, so there a lookup asks the same.
   *
   * <p>Whoever acts in a practice is asked only about that: when it has ended, the same person
   * can't go on as the Super Admin, or in another practice.
   */
  public static Caller callerNow(Connection connection, SignedIn who, Instant now)
      throws SQLException {
    if (who.isHelping()) {
      return helperNow(connection, who, now);
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT p.role FROM core.session s JOIN core.person p ON p.id = s.person_id
            WHERE s.token_hash = ? AND p.id = ? AND s.step IS NULL AND p.removed_at IS NULL
              AND s.expires_at > ?\
            """)) {
      question.setBytes(1, who.session());
      question.setObject(2, who.person());
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        if (answer.next()) {
          var role = Role.valueOf(answer.getString(1));
          return new Caller.Person(who.person(), role, PracticeStates.current(connection));
        }
      }
    }
    return Lookups.isSuperAdmin(connection, who.session(), who.person(), now)
        ? new Caller.Person(who.person(), Role.SUPER_ADMIN, null)
        : new Caller.Visitor();
  }

  private static Caller helperNow(Connection connection, SignedIn who, Instant now)
      throws SQLException {
    HelpLock.share(connection, who.help());
    var found = Lookups.practiceHelp(connection, who.session(), who.help(), now);
    var practice = PracticeStates.current(connection);
    return found.isPresent() && practice != null && practice.id().equals(found.get().practice())
        ? new Caller.Helper(who.person(), who.help(), practice)
        : new Caller.FormerHelper(new Caller.Visitor());
  }

  /** Without a session, nothing can be seen. */
  private PracticeScope scopeOf(String token) {
    return transactions
        .run(PracticeScope.NONE, connection -> Lookups.session(connection, SecretToken.hash(token)))
        .orElse(PracticeScope.NONE);
  }

  public TimeLeft timeLeft(Instant endsAt) {
    var untilEnd = Duration.between(clock.instant(), endsAt);
    var untilWarning =
        untilEnd.minus(
            transactions.run(
                PracticeScope.NONE,
                connection -> SettingValues.time(connection, Setting.SESSION_WARNING)));
    return new TimeLeft(untilEnd, untilWarning.isNegative() ? Duration.ZERO : untilWarning);
  }

  /** Signs out. Nothing happens when the session has ended already. */
  public void end(String token) {
    transactions.run(
        scopeOf(token),
        connection -> {
          end(connection, token, clock.instant());
          return null;
        });
  }

  void end(Connection connection, String token, Instant now) throws SQLException {
    end(connection, SecretToken.hash(token), now);
  }

  /**
   * Leaves one whose time is over to {@link #deleteOld}, because nobody signed out of it.
   *
   * @param session the hash of its token
   */
  void end(Connection connection, byte[] session, Instant now) throws SQLException {
    leavePractices(connection, session, now);
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.session WHERE token_hash = ? AND expires_at > ? RETURNING person_id")) {
      change.setBytes(1, session);
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      recordEach(connection, change, HistoryEvent.SIGNED_OUT);
    }
  }

  /**
   * Whoever signs out leaves every practice in which that session acts. When a session ends in any
   * other way, its entries count for nothing, and the clean-up writes down their end.
   */
  private void leavePractices(Connection connection, byte[] session, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.practice_help h USING core.session s
            WHERE s.id = h.session_id AND s.token_hash = ? AND s.expires_at > ? AND h.ends_at > ?
            RETURNING s.person_id, h.helped_practice_id\
            """)) {
      change.setBytes(1, session);
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = change.executeQuery()) {
        while (answer.next()) {
          history.record(
              connection,
              HistoryEvent.PRACTICE_HELP_LEFT,
              Actor.person(answer.getObject(1, UUID.class)),
              answer.getObject(2, UUID.class));
        }
      }
    }
  }

  /**
   * Ends every session of a person except one.
   *
   * @param token of the one that stays, or null for none
   */
  int endOthers(Connection connection, UUID person, String token) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.session WHERE person_id = ? AND token_hash IS DISTINCT FROM ?")) {
      change.setObject(1, person);
      change.setBytes(2, token == null ? null : SecretToken.hash(token));
      return change.executeUpdate();
    }
  }

  /** Ends every session of a person except the one of this request. */
  static int endOthers(Connection connection, SignedIn who) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.session WHERE person_id = ? AND token_hash <> ?")) {
      change.setObject(1, who.person());
      change.setBytes(2, who.session());
      return change.executeUpdate();
    }
  }

  /**
   * How many sessions end with a passkey. The database ends them when the passkey is deleted.
   *
   * @param passkey or null for every one of this person
   */
  static int openedWith(Connection connection, UUID person, UUID passkey) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) FROM core.session
            WHERE person_id = ? AND passkey_id = coalesce(?, passkey_id)\
            """)) {
      question.setObject(1, person);
      question.setObject(2, passkey, java.sql.Types.OTHER);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  /** The session of this request stays when the passkey that opened it goes. */
  static void keepWithoutPasskey(Connection connection, SignedIn who) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.session
            WHERE token_hash = ? AND person_id = ? AND passkey_id IS NOT NULL
            RETURNING started_at, expires_at, step\
            """)) {
      change.setBytes(1, who.session());
      change.setObject(2, who.person());
      try (var answer = change.executeQuery()) {
        if (answer.next()) {
          var step = answer.getString(3);
          insert(
              connection,
              who.session(),
              who.person(),
              step == null ? null : Step.valueOf(step),
              null,
              answer.getObject(1, OffsetDateTime.class).toInstant(),
              answer.getObject(2, OffsetDateTime.class).toInstant());
        }
      }
    }
  }

  /** The passkey that opened a session, unless it was opened in another way. */
  static Optional<UUID> passkeyOf(Connection connection, SignedIn who) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT passkey_id FROM core.session WHERE token_hash = ? AND person_id = ?")) {
      question.setBytes(1, who.session());
      question.setObject(2, who.person());
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.ofNullable(answer.getObject(1, UUID.class))
            : Optional.empty();
      }
    }
  }

  static int endAll(Connection connection, UUID person) throws SQLException {
    try (var change = connection.prepareStatement("DELETE FROM core.session WHERE person_id = ?")) {
      change.setObject(1, person);
      return change.executeUpdate();
    }
  }

  /** Of the practice of the transaction. */
  static int endAllOfPractice(Connection connection) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.session WHERE practice_id = core.current_practice()")) {
      return change.executeUpdate();
    }
  }

  /**
   * Starts a session and gives its token, which is never shown again.
   *
   * @param step what the person must still do before anything else, or null
   */
  String start(Connection connection, UUID person, Step step, Instant now) throws SQLException {
    return start(connection, person, step, null, now);
  }

  /** Starts a session that ends with the passkey that opened it. */
  String startWith(Connection connection, UUID person, UUID passkey, Instant now)
      throws SQLException {
    return start(connection, person, null, passkey, now);
  }

  private String start(Connection connection, UUID person, Step step, UUID passkey, Instant now)
      throws SQLException {
    deleteOld(connection, now);
    var end = now.plus(SettingValues.time(connection, Setting.SESSION_LENGTH));
    return insert(connection, person, step, passkey, now, end);
  }

  private static String insert(
      Connection connection, UUID person, Step step, UUID passkey, Instant started, Instant end)
      throws SQLException {
    var token = SecretToken.next();
    insert(connection, SecretToken.hash(token), person, step, passkey, started, end);
    return token;
  }

  private static void insert(
      Connection connection,
      byte[] tokenHash,
      UUID person,
      Step step,
      UUID passkey,
      Instant started,
      Instant end)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at, step,
              passkey_id)
            VALUES (?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(started));
      change.setBytes(2, tokenHash);
      change.setObject(3, person);
      change.setObject(4, started.atOffset(ZoneOffset.UTC));
      change.setObject(5, end.atOffset(ZoneOffset.UTC));
      change.setString(6, step == null ? null : step.name());
      change.setObject(7, passkey, java.sql.Types.OTHER);
      change.executeUpdate();
    }
  }

  /**
   * Whether a session is still there, and at this step.
   *
   * @param step or null when none is missing
   */
  static boolean isAt(Connection connection, String token, Step step, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.session
            WHERE token_hash = ? AND step IS NOT DISTINCT FROM ? AND expires_at > ?\
            """)) {
      question.setBytes(1, SecretToken.hash(token));
      question.setString(2, step == null ? null : step.name());
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * A step is done. The session gets a new token, as after every change of what it may do, and ends
   * when it would have ended before.
   *
   * @param next what is missing now, or null
   * @return the new token, or nothing when no such session waits for this step
   */
  Optional<String> goOn(Connection connection, String token, Step done, Step next, Instant now)
      throws SQLException {
    return goOn(connection, token, done, null, next, now);
  }

  /**
   * @param secret that the session must still hold
   */
  Optional<String> goOn(
      Connection connection, String token, Step done, byte[] secret, Step next, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.session WHERE token_hash = ? AND step = ? AND expires_at > ?
              AND new_authenticator_secret IS NOT DISTINCT FROM ?
            RETURNING person_id, started_at, expires_at\
            """)) {
      change.setBytes(1, SecretToken.hash(token));
      change.setString(2, done.name());
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.setBytes(4, secret);
      try (var answer = change.executeQuery()) {
        return answer.next()
            ? Optional.of(
                insert(
                    connection,
                    answer.getObject(1, UUID.class),
                    next,
                    null, // only a password leaves a step
                    answer.getObject(2, OffsetDateTime.class).toInstant(),
                    answer.getObject(3, OffsetDateTime.class).toInstant()))
            : Optional.empty();
      }
    }
  }

  /** False when no session waits for a new authenticator app with this token. */
  static boolean keepSecret(Connection connection, String token, byte[] closed)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.session SET new_authenticator_secret = ?
            WHERE token_hash = ? AND step = 'NEW_APP'\
            """)) {
      change.setBytes(1, closed);
      change.setBytes(2, SecretToken.hash(token));
      return change.executeUpdate() == 1;
    }
  }

  static Optional<byte[]> secretOf(Connection connection, String token) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT new_authenticator_secret FROM core.session WHERE token_hash = ?")) {
      question.setBytes(1, SecretToken.hash(token));
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.ofNullable(answer.getBytes(1)) : Optional.empty();
      }
    }
  }

  /**
   * Only those of this practice. Skips what another request holds, so that two never wait for each
   * other.
   */
  void deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.session WHERE id IN (
              SELECT id FROM core.session WHERE expires_at <= ? FOR UPDATE SKIP LOCKED)
            RETURNING person_id\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      recordEach(connection, change, HistoryEvent.SESSION_ENDED);
    }
  }

  private void recordEach(Connection connection, PreparedStatement change, HistoryEvent event)
      throws SQLException {
    try (var answer = change.executeQuery()) {
      while (answer.next()) {
        var person = answer.getObject(1, UUID.class);
        history.record(connection, event, Actor.person(person), person);
      }
    }
  }
}
