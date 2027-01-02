package com.filesacross.core.access;

import com.filesacross.core.database.ForGood;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SecretToken;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Lets a visitor do one thing with one subject (AD-12). Somebody of the practice shows a secret
 * code, which opens it once, in a session of its own. The server ends that session, by its own
 * clock. What the subject is, and whether the visitor's answer is right, only the module knows that
 * the purpose belongs to.
 *
 * <p>The same can be done with a link that was emailed. It lives beside a code for the same
 * subject. Only the right answer opens it, and it outlives what it opened: when that is closed, the
 * link can be opened again with the same answer. Its tries are counted over its whole life, for all
 * browsers together. Whether such a link still has time is worked out by {@code
 * core.end_with_stops}, because its stored end never moves.
 *
 * <p>A link for files is something else: see {@link UploadLinks}. Nothing here finds one, ends one
 * or removes one, except {@link #delete}.
 *
 * <p>Rows are held in the order practice, whatever the subject is, person, grant, session. So
 * whoever changes a session holds its grant first.
 */
@ApplicationScoped
public class Grants {

  /** Why a grant ended. The names are stored. */
  public enum EndReason {
    /** Nobody used the code in time. */
    UNUSED,
    /** By a new code for the same subject. */
    REPLACED,
    /** By the visitor, because something is wrong. */
    RETURNED,
    /** Nobody did anything for too long, or it was open for the longest time. */
    TIMED_OUT,
    WRONG_ANSWERS,
    /** The page isn't there any more. */
    LEFT,
    /** The same browser scanned another code. */
    OTHER_CODE,
    /** What it was for can't be done any more. */
    NOT_POSSIBLE,
    /** Whoever made it was removed or reset, or has another role. */
    ACCESS_ENDED,
    /** By the visitor, who did what it was for. */
    SIGNED,
    /** What the visitor would see is something else now. Only for a link that was emailed. */
    CHANGED,
    /**
     * Somebody of the practice confirmed a form on paper, so what the visitor sees names too much.
     */
    SIGNED_ON_PAPER
  }

  /**
   * @param grant names it, and is no secret
   * @param token never shown again
   * @param until when it stops working, unless it was used
   */
  public record Code(UUID grant, String token, Instant until) {}

  /** What a code would open. */
  public record Unopened(UUID grant, GrantPurpose purpose, UUID subject) {}

  /**
   * A visitor's session as a request finds it.
   *
   * @param opening as {@link Held#opening} says it
   * @param subject what the visitor opened, and nothing else
   * @param scope of the practice, for everything the request does
   */
  public record Visit(Caller.GrantHolder caller, UUID opening, UUID subject, PracticeScope scope) {}

  /**
   * The same inside a transaction, where it is asked again.
   *
   * @param session names it, and is no secret
   * @param endsLatest whatever the visitor does
   */
  public record Held(
      Caller.GrantHolder caller, UUID session, UUID subject, Instant endsAt, Instant endsLatest) {
    public UUID grant() {
      return caller.grant();
    }

    /**
     * Names what this browser opened, and nothing that was opened later. A code opens only once,
     * but a link that was emailed can do so again and again.
     */
    public UUID opening() {
      return caller.purpose().outlivesSession() ? session : caller.grant();
    }

    public boolean isConfirmed() {
      return caller.isConfirmed();
    }
  }

  /**
   * @param untilWarning zero when the warning is due
   * @param canStay whether it gets longer when the visitor does something
   */
  public record TimeLeft(Duration untilEnd, Duration untilWarning, boolean canStay) {}

  /**
   * The newest grant of a subject.
   *
   * @param codeUntil when the code stops or stopped working
   * @param reason or null while it hasn't ended
   */
  public record Newest(
      UUID grant,
      GrantPurpose purpose,
      boolean isOpened,
      boolean isConfirmed,
      Instant codeUntil,
      EndReason reason) {}

  /**
   * A link that was emailed.
   *
   * @param isOver whether its own time is over, with the time that the practice was suspended
   * @param reason why it ended before that, or null when it didn't
   */
  public record Emailed(UUID grant, UUID subject, boolean isOver, EndReason reason) {}

  /** What the limit calls "per day". A grant that ended stays as long. */
  private static final Duration DAY = Duration.ofDays(1);

  /** Our own tokens are shorter. */
  private static final int LONGEST_TOKEN = 100;

  private final Transactions transactions;
  private final History history;
  private final Clock clock;

  public Grants(Transactions transactions, History history, Clock clock) {
    this.transactions = transactions;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Nothing when another code can be shown now, or else the moment when it can. Every code for the
   * subject counts, whatever its purpose was. Links that were emailed are counted apart.
   */
  public Optional<Instant> waitUntil(Connection connection, GrantPurpose purpose, UUID subject)
      throws SQLException {
    var limit = SettingValues.count(connection, GrantRules.of(purpose).codesPerDay());
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.access_grant WHERE subject_id = ? AND made_at > ?
              AND (purpose = 'SIGN_BY_EMAIL') = ?
            ORDER BY made_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, subject);
      question.setObject(2, at(clock.instant().minus(DAY)));
      question.setBoolean(3, purpose == GrantPurpose.SIGN_BY_EMAIL);
      question.setInt(4, limit - 1);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(moment(answer, 1).plus(DAY)) : Optional.empty();
      }
    }
  }

  /**
   * A new code. The last one for the same subject, and whatever it opened, end with it, whatever
   * its purpose was. A link that was emailed goes on. The caller holds the subject, and has asked
   * {@link #waitUntil}.
   */
  public Code make(Connection connection, GrantPurpose purpose, UUID subject, UUID person)
      throws SQLException {
    return make(connection, purpose, subject, person, SecretToken.next());
  }

  /**
   * A new link for an email. It ends the last one for the same subject, and no code. The caller
   * does as above.
   *
   * @param token from {@link SecretToken}. It was made before the transaction, because the email
   *     holds it encrypted
   */
  public Code makeForEmail(Connection connection, UUID subject, UUID person, String token)
      throws SQLException {
    return make(connection, GrantPurpose.SIGN_BY_EMAIL, subject, person, token);
  }

  private Code make(
      Connection connection, GrantPurpose purpose, UUID subject, UUID person, String token)
      throws SQLException {
    var live = live(connection, subject, purpose == GrantPurpose.SIGN_BY_EMAIL);
    if (live.isPresent() && !endWhenOver(connection, live.get())) {
      end(connection, live.get(), EndReason.REPLACED, Actor.person(person));
    }
    var rules = GrantRules.of(purpose);
    var now = clock.instant();
    var id = Ids.next(now);
    var until = now.plus(SettingValues.time(connection, rules.code()));
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at,
              expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setString(2, purpose.name());
      change.setObject(3, subject);
      change.setBytes(4, SecretToken.hash(token));
      change.setObject(5, person);
      change.setObject(6, at(now));
      change.setObject(7, at(until));
      change.executeUpdate();
    }
    history.record(connection, rules.made(), Actor.person(person), subject, deviceOf(purpose));
    return new Code(id, token, until);
  }

  /**
   * How far the last code went, as it is now. Nothing when there was none within the last day. It
   * says nothing about a link that was emailed.
   */
  public Optional<Newest> newest(Connection connection, UUID subject) throws SQLException {
    var live = live(connection, subject, false);
    if (live.isPresent()) {
      endWhenOver(connection, live.get());
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, purpose, opened_at IS NOT NULL, confirmed_at IS NOT NULL, expires_at,
              end_reason
            FROM core.access_grant WHERE subject_id = ? AND purpose <> 'SIGN_BY_EMAIL'
            ORDER BY ended_at IS NULL DESC, made_at DESC LIMIT 1\
            """)) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var reason = answer.getString(6);
        return Optional.of(
            new Newest(
                answer.getObject(1, UUID.class),
                GrantPurpose.valueOf(answer.getString(2)),
                answer.getBoolean(3),
                answer.getBoolean(4),
                moment(answer, 5),
                reason == null ? null : EndReason.valueOf(reason)));
      }
    }
  }

  /**
   * The right answer to the question that comes first is another one now, so whoever has the
   * subject open must answer again. The tries begin again too: nobody who holds the device can
   * bring this about. A link that was emailed ends instead: see {@link #endEmailed}.
   */
  public static void askAgain(Connection connection, UUID subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET confirmed_at = NULL, tries = 0
            WHERE subject_id = ? AND ended_at IS NULL AND purpose <> 'SIGN_BY_EMAIL'\
            """)) {
      change.setObject(1, subject);
      change.executeUpdate();
    }
  }

  /**
   * The same browser used the code again that it had used before. That is no way to see anything,
   * because the browser can have another person in front of it by now. Only whoever had given the
   * right answer gets new tries for it.
   *
   * @return false when this isn't its code, or it has ended
   */
  public boolean askAgain(Connection connection, Held held, String code) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET confirmed_at = NULL,
              tries = CASE WHEN confirmed_at IS NULL THEN tries ELSE 0 END
            WHERE id = ? AND token_hash = ? AND ended_at IS NULL AND purpose <> 'SIGN_BY_EMAIL'\
            """)) {
      change.setObject(1, held.grant());
      change.setBytes(2, SecretToken.hash(code));
      return change.executeUpdate() == 1;
    }
  }

  /** To which practice a code belongs, also one that doesn't work any more. */
  public Optional<PracticeScope> scopeOfCode(String token) {
    return isOurs(token)
        ? run(
            PracticeScope.NONE,
            connection -> Lookups.accessGrant(connection, SecretToken.hash(token)))
        : Optional.empty();
  }

  /** Nothing for a code that was used, was replaced, or is too old, and for every link. */
  public Optional<Unopened> unopened(Connection connection, String token) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, purpose, subject_id FROM core.access_grant
            WHERE token_hash = ? AND opened_at IS NULL AND ended_at IS NULL AND expires_at > ?
              AND purpose NOT IN ('UPLOAD', 'SIGN_BY_EMAIL')\
            """)) {
      question.setBytes(1, SecretToken.hash(token));
      question.setObject(2, at(clock.instant()));
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Unopened(
                    answer.getObject(1, UUID.class),
                    GrantPurpose.valueOf(answer.getString(2)),
                    answer.getObject(3, UUID.class)))
            : Optional.empty();
      }
    }
  }

  /**
   * Uses the code up. Only one of several at the same moment succeeds.
   *
   * @return the token of the new session, or nothing when the code doesn't work any more
   */
  public Optional<String> open(Connection connection, Unopened code) throws SQLException {
    var now = clock.instant();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET opened_at = ?
            WHERE id = ? AND opened_at IS NULL AND ended_at IS NULL AND expires_at > ?\
            """)) {
      change.setObject(1, at(now));
      change.setObject(2, code.grant());
      change.setObject(3, at(now));
      if (change.executeUpdate() == 0) {
        return Optional.empty();
      }
    }
    return Optional.of(startSession(connection, code.grant(), code.purpose(), now));
  }

  private static String startSession(
      Connection connection, UUID grant, GrantPurpose purpose, Instant now) throws SQLException {
    var idle = SettingValues.time(connection, GrantRules.of(purpose).idle());
    var latest = latest(connection, purpose, now);
    var token = SecretToken.next();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.visitor_session (id, grant_id, token_hash, started_at, ends_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setObject(2, grant);
      change.setBytes(3, SecretToken.hash(token));
      change.setObject(4, at(now));
      change.setObject(5, at(earlier(now.plus(idle), latest)));
      change.executeUpdate();
    }
    return token;
  }

  /** The emailed link with this token, whatever became of it. It holds nothing. */
  public Optional<Emailed> emailed(Connection connection, String token) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, subject_id, core.end_with_stops(made_at, expires_at, moment) <= moment,
              end_reason
            FROM core.access_grant, (SELECT ?::timestamptz AS moment) now
            WHERE token_hash = ? AND purpose = 'SIGN_BY_EMAIL'\
            """)) {
      question.setObject(1, at(clock.instant()));
      question.setBytes(2, SecretToken.hash(token));
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var reason = answer.getString(4);
        return Optional.of(
            new Emailed(
                answer.getObject(1, UUID.class),
                answer.getObject(2, UUID.class),
                answer.getBoolean(3),
                reason == null ? null : EndReason.valueOf(reason)));
      }
    }
  }

  /** Whether an emailed link hasn't ended. Whether its time is over, the caller knows better. */
  public boolean isEmailedLive(Connection connection, UUID grant) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.access_grant
            WHERE id = ? AND purpose = 'SIGN_BY_EMAIL' AND ended_at IS NULL\
            """)) {
      question.setObject(1, grant);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * The same, held until the transaction ends. The practice, if it is held, and the subject come
   * before.
   */
  public Optional<Emailed> holdEmailed(Connection connection, String token) throws SQLException {
    var link = emailed(connection, token);
    if (link.isPresent()) {
      liveGrant(connection, link.get().grant());
    }
    // It can have ended before it was held.
    return emailed(connection, token);
  }

  /**
   * Opens a link with the answer that was counted and is right. Whatever it opened before ends, so
   * there is one browser at a time. The caller holds the practice, the subject and the link, and
   * has asked again whether it is still possible.
   *
   * @return the token of the new session
   */
  public String openEmailed(Connection connection, Emailed link) throws SQLException {
    var purpose = GrantPurpose.SIGN_BY_EMAIL;
    var now = clock.instant();
    closeSession(connection, link.grant());
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET opened_at = coalesce(opened_at, ?), confirmed_at = ?,
              tries = tries - 1, wrong_answers = wrong_answers - 1
            WHERE id = ? AND ended_at IS NULL\
            """)) {
      change.setObject(1, at(now));
      change.setObject(2, at(now));
      change.setObject(3, link.grant());
      if (change.executeUpdate() != 1) {
        throw new IllegalStateException("A link that has ended opens nothing");
      }
    }
    history.record(
        connection,
        GrantRules.of(purpose).confirmed(),
        Actor.VISITOR,
        link.subject(),
        deviceOf(purpose));
    return startSession(connection, link.grant(), purpose, now);
  }

  /** So that the question is asked again before anybody sees anything. */
  private static void closeSession(Connection connection, UUID grant) throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.visitor_session WHERE grant_id = ?")) {
      change.setObject(1, grant);
      change.executeUpdate();
    }
    try (var change =
        connection.prepareStatement(
            "UPDATE core.access_grant SET confirmed_at = NULL WHERE id = ?")) {
      change.setObject(1, grant);
      change.executeUpdate();
    }
  }

  /**
   * Whose session a token belongs to. One whose time is over ends here.
   *
   * @param token from the browser, or null
   */
  public Optional<Visit> find(String token) {
    return scopeOf(token)
        .flatMap(scope ->
            run(scope, connection -> held(connection, token))
                .map(held -> new Visit(held.caller(), held.opening(), held.subject(), scope)));
  }

  private Optional<PracticeScope> scopeOf(String session) {
    return isOurs(session)
        ? run(
            PracticeScope.NONE,
            connection -> Lookups.visitorSession(connection, SecretToken.hash(session)))
        : Optional.empty();
  }

  /** What a session may do at this moment. Nothing when it has ended, also just now. */
  public Optional<Held> held(Connection connection, String token) throws SQLException {
    UUID grant;
    GrantPurpose purpose;
    UUID session;
    UUID subject;
    boolean isConfirmed;
    Instant endsAt;
    Instant startedAt;
    try (var question =
        connection.prepareStatement(
            """
            SELECT g.id, g.purpose, g.subject_id, g.confirmed_at IS NOT NULL, s.ends_at,
              s.started_at, s.id
            FROM core.visitor_session s JOIN core.access_grant g ON g.id = s.grant_id
            WHERE s.token_hash = ? AND g.ended_at IS NULL\
            """)) {
      question.setBytes(1, SecretToken.hash(token));
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        grant = answer.getObject(1, UUID.class);
        purpose = GrantPurpose.valueOf(answer.getString(2));
        subject = answer.getObject(3, UUID.class);
        isConfirmed = answer.getBoolean(4);
        endsAt = moment(answer, 5);
        startedAt = moment(answer, 6);
        session = answer.getObject(7, UUID.class);
      }
    }
    if (!clock.instant().isBefore(endsAt)) {
      var live = liveGrant(connection, grant);
      return live.isEmpty() || endWhenOver(connection, live.get())
          ? Optional.empty()
          // Somebody did something while this waited.
          : held(connection, token);
    }
    return Optional.of(
        new Held(
            new Caller.GrantHolder(grant, purpose, PracticeStates.current(connection), isConfirmed),
            session,
            subject,
            endsAt,
            latest(connection, purpose, startedAt)));
  }

  private static Instant latest(Connection connection, GrantPurpose purpose, Instant startedAt)
      throws SQLException {
    return startedAt.plus(SettingValues.time(connection, GrantRules.of(purpose).longest()));
  }

  private static Instant earlier(Instant one, Instant other) {
    return one.isBefore(other) ? one : other;
  }

  /**
   * The visitor did something, so the time begins again, but never beyond the longest one.
   *
   * @return the new end, or nothing when it has ended meanwhile
   */
  public Optional<Held> stay(Connection connection, Held held, String token) throws SQLException {
    // Before the session, as everywhere.
    if (liveGrant(connection, held.grant()).isEmpty()) {
      return Optional.empty();
    }
    var now = clock.instant();
    if (!now.isBefore(held.endsLatest())) {
      return Optional.empty();
    }
    var idle = SettingValues.time(connection, GrantRules.of(held.caller().purpose()).idle());
    var end = earlier(now.plus(idle), held.endsLatest());
    try (var change =
        connection.prepareStatement(
            "UPDATE core.visitor_session SET ends_at = ? WHERE token_hash = ? AND ends_at > ?")) {
      change.setObject(1, at(end));
      change.setBytes(2, SecretToken.hash(token));
      change.setObject(3, at(now));
      return change.executeUpdate() == 1
          ? Optional.of(
              new Held(held.caller(), held.session(), held.subject(), end, held.endsLatest()))
          : Optional.empty();
    }
  }

  public TimeLeft timeLeft(Connection connection, Held held) throws SQLException {
    var untilEnd = Duration.between(clock.instant(), held.endsAt());
    var rules = GrantRules.of(held.caller().purpose());
    var half = SettingValues.time(connection, rules.idle()).dividedBy(2);
    var warning = SettingValues.time(connection, rules.warning());
    var untilWarning = untilEnd.minus(warning.compareTo(half) < 0 ? warning : half);
    return new TimeLeft(
        untilEnd,
        untilWarning.isNegative() ? Duration.ZERO : untilWarning,
        held.endsAt().isBefore(held.endsLatest()));
  }

  /**
   * @param isLast whether nothing works any more unless this one is right
   */
  public record Try(boolean isLast) {}

  /**
   * Counts an answer, before anybody compares it and in a transaction of its own, so that many at
   * once are not one. Nothing when there were too many. It counts as a wrong one until {@link
   * #confirm}. When nobody can compare it, because the database took too long, it stays counted:
   * the other way round, whoever makes the database slow would have more tries.
   */
  public Optional<Try> countTry(Connection connection, Held held) throws SQLException {
    return countTry(connection, held.grant(), held.caller().purpose());
  }

  /** The same for a link that nobody has opened. It waits for nothing but the link itself. */
  public Optional<Try> countTry(Connection connection, Emailed link) throws SQLException {
    return countTry(connection, link.grant(), GrantPurpose.SIGN_BY_EMAIL);
  }

  /**
   * The answer that was counted is right, but the link couldn't be opened, so it costs nothing.
   * Nothing happens when the link has ended since.
   */
  public static void giveTryBack(Connection connection, Emailed link) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET tries = tries - 1, wrong_answers = wrong_answers - 1
            WHERE id = ? AND ended_at IS NULL AND tries > 0\
            """)) {
      change.setObject(1, link.grant());
      change.executeUpdate();
    }
  }

  private static Optional<Try> countTry(Connection connection, UUID grant, GrantPurpose purpose)
      throws SQLException {
    var limit = SettingValues.count(connection, GrantRules.of(purpose).wrongAnswers());
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET tries = tries + 1, wrong_answers = wrong_answers + 1
            WHERE id = ? AND ended_at IS NULL AND tries < ? RETURNING tries\
            """)) {
      change.setObject(1, grant);
      change.setInt(2, limit);
      try (var answer = change.executeQuery()) {
        return answer.next() ? Optional.of(new Try(answer.getInt(1) >= limit)) : Optional.empty();
      }
    }
  }

  /**
   * The answer that was counted is right. The caller holds the subject, and has asked who this is
   * since then.
   */
  public Held confirm(Connection connection, Held held) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET confirmed_at = coalesce(confirmed_at, ?),
              wrong_answers = wrong_answers - 1
            WHERE id = ? AND ended_at IS NULL\
            """)) {
      change.setObject(1, at(clock.instant()));
      change.setObject(2, held.grant());
      change.executeUpdate();
    }
    var caller = held.caller();
    if (!held.isConfirmed()) {
      var event = GrantRules.of(caller.purpose()).confirmed();
      history.record(connection, event, Actor.VISITOR, held.subject(), deviceOf(caller.purpose()));
    }
    return new Held(
        new Caller.GrantHolder(caller.grant(), caller.purpose(), caller.practice(), true),
        held.session(),
        held.subject(),
        held.endsAt(),
        held.endsLatest());
  }

  /**
   * False when it had ended already. Whoever ends it with {@link EndReason#RETURNED} records what
   * is wrong, and with {@link EndReason#SIGNED} what was done.
   */
  public boolean end(Connection connection, Held held, EndReason reason) throws SQLException {
    var live = liveGrant(connection, held.grant());
    if (live.isEmpty()) {
      return false;
    }
    end(connection, live.get(), reason, Actor.VISITOR);
    return true;
  }

  /** The link was given too many wrong answers. Nothing happens when it has ended already. */
  public void lock(Connection connection, Emailed link) throws SQLException {
    var live = liveGrant(connection, link.grant());
    if (live.isPresent()) {
      end(connection, live.get(), EndReason.WRONG_ANSWERS, Actor.VISITOR);
    }
  }

  /**
   * What the visitor has open can't be done now. A link that was emailed is only closed, because it
   * can be possible again later.
   */
  public void stop(Connection connection, Held held) throws SQLException {
    close(connection, held, EndReason.NOT_POSSIBLE);
  }

  /**
   * Closes what this browser opened. Another one can have opened the same link before its grant was
   * held here, and that one goes on.
   */
  private void close(Connection connection, Held held, EndReason reason) throws SQLException {
    var live = liveGrant(connection, held.grant());
    if (live.isPresent() && isStillThere(connection, held.session())) {
      closeOrEnd(connection, live.get(), reason, Actor.VISITOR);
    }
  }

  private static boolean isStillThere(Connection connection, UUID session) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT 1 FROM core.visitor_session WHERE id = ?")) {
      question.setObject(1, session);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * The visitor did what it was for. Every other code or link for the same subject ends too,
   * because it can be done only once. False when the own one had ended already, and then the others
   * go on.
   */
  public boolean endSigned(Connection connection, Held held) throws SQLException {
    return endAllWith(connection, held, EndReason.SIGNED, EndReason.NOT_POSSIBLE);
  }

  /**
   * The visitor said that something is wrong. Every other code or link for the same subject ends
   * too, because it shows the same. False as above. What is wrong, the caller records.
   */
  public boolean endReturned(Connection connection, Held held) throws SQLException {
    return endAllWith(connection, held, EndReason.RETURNED, EndReason.RETURNED);
  }

  private boolean endAllWith(Connection connection, Held held, EndReason reason, EndReason ofOthers)
      throws SQLException {
    var all = lives(connection, held.subject());
    if (all.stream().noneMatch(live -> live.id().equals(held.grant()))) {
      return false;
    }
    for (var live : all) {
      if (live.id().equals(held.grant())) {
        end(connection, live, reason, Actor.VISITOR);
      } else if (!endWhenOver(connection, live)) {
        end(connection, live, ofOthers, Actor.VISITOR);
      }
    }
    return true;
  }

  /**
   * What the codes and the link for this subject were for can't be done any more. They open nothing
   * from now on, and what they opened ends. The caller holds the subject.
   */
  public void endFor(Connection connection, UUID subject, Actor actor) throws SQLException {
    endFor(connection, subject, EndReason.NOT_POSSIBLE, actor);
  }

  /** The same for another reason. */
  public void endFor(Connection connection, UUID subject, EndReason reason, Actor actor)
      throws SQLException {
    for (var live : lives(connection, subject)) {
      if (!endWhenOver(connection, live)) {
        end(connection, live, reason, actor);
      }
    }
  }

  /**
   * Ends only the link that was emailed for this subject, if there is one. The caller holds the
   * subject.
   */
  public void endEmailed(Connection connection, UUID subject, EndReason reason, Actor actor)
      throws SQLException {
    var live = live(connection, subject, true);
    if (live.isPresent() && !endWhenOver(connection, live.get())) {
      end(connection, live.get(), reason, actor);
    }
  }

  /** Whatever there is for this subject, which is deleted for good (AD-6). */
  public static void delete(Connection connection, UUID subject) throws SQLException {
    ForGood.delete(connection, "core.access_grant", "subject_id", List.of(subject));
  }

  /**
   * Ends what a browser has open, in a transaction of its own. Nothing happens when there is
   * nothing. The link that opened it goes on, if it was emailed.
   *
   * @param token or null
   * @param which the only {@link Held#opening} that is meant, or null for whatever it is
   */
  public void leave(String token, UUID which, EndReason reason) {
    scopeOf(token)
        .ifPresent(scope ->
            run(
                scope,
                connection -> {
                  var held = held(connection, token);
                  if (held.isPresent() && (which == null || which.equals(held.get().opening()))) {
                    close(connection, held.get(), reason);
                  }
                  return null;
                }));
  }

  /**
   * Whether this browser did what the grant was for, also when the grant has ended. It waits for
   * whoever is about to do it. Only yes is sure. No also means that nobody knows any more: another
   * code has replaced the cookie of this browser, or the grant was removed a day after its end.
   *
   * @param token or null
   * @param opening as {@link Held#opening} says it
   */
  public boolean wasSigned(String token, UUID opening) {
    return scopeOf(token)
        .map(scope ->
            run(
                scope,
                connection -> {
                  var before = endOf(connection, token, opening);
                  if (before.isEmpty() || before.get().reason() != null) {
                    return isSigned(before);
                  }
                  var live = liveGrant(connection, before.get().grant());
                  if (live.isPresent()) {
                    endWhenOver(connection, live.get());
                  }
                  return isSigned(endOf(connection, token, opening));
                }))
        .orElse(false);
  }

  /**
   * @param reason or null while it hasn't ended
   */
  private record End(UUID grant, String reason) {}

  private static boolean isSigned(Optional<End> end) {
    return end.isPresent() && EndReason.SIGNED.name().equals(end.get().reason());
  }

  /** Nothing when this session never had it. */
  private static Optional<End> endOf(Connection connection, String token, UUID opening)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT g.id, g.end_reason
            FROM core.visitor_session s JOIN core.access_grant g ON g.id = s.grant_id
            WHERE s.token_hash = ?
              AND CASE WHEN g.purpose = 'SIGN_BY_EMAIL' THEN s.id ELSE g.id END = ?\
            """)) {
      question.setBytes(1, SecretToken.hash(token));
      question.setObject(2, opening);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(new End(answer.getObject(1, UUID.class), answer.getString(2)))
            : Optional.empty();
      }
    }
  }

  /**
   * Ends every code that somebody made, and whatever it opened. Whoever was removed, was reset or
   * has another role can have kept one, and nobody knows who holds the other device. A link that
   * was emailed goes on, as an Upload Link does: whoever got it can't know who sent it. Only a
   * reset ends those too: see {@link #endEmailedBy}.
   *
   * @param by who changed the access of that person. Holds the practice, so that no new one is made
   *     meanwhile
   */
  public void endAllBy(Connection connection, UUID person, Actor by) throws SQLException {
    try (var question =
        connection.prepareStatement(
            LIVE
                + "g.made_by = ? AND g.purpose <> 'SIGN_BY_EMAIL'"
                + " ORDER BY g.id FOR NO KEY UPDATE")) {
      question.setObject(1, person);
      endAll(connection, lives(question), by);
    }
  }

  /**
   * Ends every link that somebody emailed. Whoever had the sign-in of that person could have sent
   * them to an address of their own.
   *
   * @param by as above
   * @return the subjects, for which no email may wait any more
   */
  public List<UUID> endEmailedBy(Connection connection, UUID person, Actor by) throws SQLException {
    try (var question =
        connection.prepareStatement(
            LIVE
                + "g.made_by = ? AND g.purpose = 'SIGN_BY_EMAIL'"
                + " ORDER BY g.id FOR NO KEY UPDATE")) {
      question.setObject(1, person);
      var links = lives(question);
      for (var link : links) {
        if (!endWhenOver(connection, link)) {
          end(connection, link, EndReason.ACCESS_ENDED, by);
        }
      }
      return links.stream().map(Live::subject).toList();
    }
  }

  /**
   * The same for everybody of the practice of the transaction, which is held. What an emailed link
   * opened is closed, and the link itself goes on after the suspension.
   *
   * @param by who suspended it
   */
  public void endAllOfPractice(Connection connection, Actor by) throws SQLException {
    try (var question =
        connection.prepareStatement(
            LIVE + "g.practice_id = core.current_practice() ORDER BY g.id FOR NO KEY UPDATE")) {
      endAll(connection, lives(question), by);
    }
  }

  private void endAll(Connection connection, List<Live> grants, Actor by) throws SQLException {
    for (var grant : grants) {
      if (!endWhenOver(connection, grant)) {
        closeOrEnd(connection, grant, EndReason.ACCESS_ENDED, by);
      }
    }
  }

  /**
   * For the clean-up: ends what is over, and removes what ended long ago. Skips what somebody
   * holds. A link that was emailed stays as long as its subject, because it says why nobody could
   * sign with it.
   */
  public void removeOld(Connection connection, Instant now) throws SQLException {
    for (var grant : over(connection, now)) {
      endWhenOver(connection, grant);
    }
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.access_grant WHERE id IN (
              SELECT id FROM core.access_grant WHERE ended_at <= ? AND made_at <= ?
                AND purpose NOT IN ('UPLOAD', 'SIGN_BY_EMAIL')
              FOR UPDATE SKIP LOCKED)\
            """)) {
      change.setObject(1, at(now.minus(DAY)));
      change.setObject(2, at(now.minus(DAY)));
      change.executeUpdate();
    }
    // The browser that signed with one can ask as long about it as with a code.
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.visitor_session WHERE grant_id IN (
              SELECT g.id FROM core.access_grant g
              WHERE g.ended_at <= ? AND g.purpose = 'SIGN_BY_EMAIL'
                AND EXISTS (SELECT FROM core.visitor_session s WHERE s.grant_id = g.id)
              ORDER BY g.id FOR NO KEY UPDATE SKIP LOCKED)\
            """)) {
      change.setObject(1, at(now.minus(DAY)));
      change.executeUpdate();
    }
  }

  /**
   * One that hasn't ended, held by this transaction. Never an Upload Link: whoever sent one can
   * leave the practice, and it goes on (see {@link UploadLinks}).
   */
  private record Live(
      UUID id, GrantPurpose purpose, UUID subject, boolean isOpened, Instant codeUntil) {}

  private static final String LIVE =
      """
      SELECT g.id, g.purpose, g.subject_id, g.opened_at IS NOT NULL, g.expires_at
      FROM core.access_grant g
      WHERE g.ended_at IS NULL AND g.purpose <> 'UPLOAD' AND \
      """;

  /**
   * @param isEmailed whether the link that was emailed is meant, and not the code
   */
  private static Optional<Live> live(Connection connection, UUID subject, boolean isEmailed)
      throws SQLException {
    return liveWith(
        connection,
        "g.purpose " + (isEmailed ? "=" : "<>") + " 'SIGN_BY_EMAIL' AND g.subject_id = ?",
        subject);
  }

  /** The code and the link, in the order in which everybody holds them. */
  private static List<Live> lives(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(LIVE + "g.subject_id = ? ORDER BY g.id FOR NO KEY UPDATE")) {
      question.setObject(1, subject);
      return lives(question);
    }
  }

  private static Optional<Live> liveGrant(Connection connection, UUID grant) throws SQLException {
    return liveWith(connection, "g.id = ?", grant);
  }

  private static Optional<Live> liveWith(Connection connection, String which, UUID id)
      throws SQLException {
    try (var question = connection.prepareStatement(LIVE + which + " FOR NO KEY UPDATE")) {
      question.setObject(1, id);
      return lives(question).stream().findFirst();
    }
  }

  private static List<Live> over(Connection connection, Instant now) throws SQLException {
    try (var question =
        connection.prepareStatement(
            LIVE
                + """
                ((g.opened_at IS NULL OR g.purpose = 'SIGN_BY_EMAIL') AND g.expires_at <= ?
                  OR EXISTS (
                  SELECT FROM core.visitor_session s WHERE s.grant_id = g.id AND s.ends_at <= ?))
                ORDER BY g.id FOR NO KEY UPDATE SKIP LOCKED\
                """)) {
      question.setObject(1, at(now));
      question.setObject(2, at(now));
      return lives(question);
    }
  }

  private static List<Live> lives(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      var found = new ArrayList<Live>();
      while (answer.next()) {
        found.add(
            new Live(
                answer.getObject(1, UUID.class),
                GrantPurpose.valueOf(answer.getString(2)),
                answer.getObject(3, UUID.class),
                answer.getBoolean(4),
                moment(answer, 5)));
      }
      return found;
    }
  }

  /** False when it still has time. It ended at that moment, however late somebody notices. */
  private boolean endWhenOver(Connection connection, Live grant) throws SQLException {
    var now = clock.instant();
    if (grant.purpose().outlivesSession()) {
      return endWhenOver(connection, grant, now);
    }
    if (!grant.isOpened()) {
      if (now.isBefore(grant.codeUntil())) {
        return false;
      }
      endAt(connection, grant, EndReason.UNUSED, Actor.VISITOR, grant.codeUntil());
      return true;
    }
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.visitor_session WHERE grant_id = ? AND ends_at <= ?
            RETURNING ends_at\
            """)) {
      change.setObject(1, grant.id());
      change.setObject(2, at(now));
      try (var answer = change.executeQuery()) {
        if (!answer.next()) {
          return false;
        }
        endAt(connection, grant, EndReason.TIMED_OUT, Actor.VISITOR, moment(answer, 1));
        return true;
      }
    }
  }

  /**
   * The same for a link that was emailed. What it opened closes at its own end, also when the link
   * goes on, and can still be used until then when the time of the link is over.
   */
  private boolean endWhenOver(Connection connection, Live link, Instant now) throws SQLException {
    boolean isOpen;
    try (var question =
        connection.prepareStatement(
            "SELECT ends_at > ? FROM core.visitor_session WHERE grant_id = ?")) {
      question.setObject(1, at(now));
      question.setObject(2, link.id());
      try (var answer = question.executeQuery()) {
        isOpen = answer.next() && answer.getBoolean(1);
      }
    }
    if (isOpen) {
      return false;
    }
    closeSession(connection, link.id());
    // The stored end is never later than the real one.
    if (now.isBefore(link.codeUntil())) {
      return false;
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT core.end_with_stops(made_at, expires_at, ?) FROM core.access_grant
            WHERE id = ?\
            """)) {
      question.setObject(1, at(now));
      question.setObject(2, link.id());
      try (var answer = question.executeQuery()) {
        answer.next();
        var end = moment(answer, 1);
        if (now.isBefore(end)) {
          return false;
        }
        endAt(connection, link, EndReason.UNUSED, Actor.VISITOR, end);
        return true;
      }
    }
  }

  /** What was opened ends. A link that outlives it goes on, and nothing in the History says so. */
  private void closeOrEnd(Connection connection, Live grant, EndReason reason, Actor actor)
      throws SQLException {
    if (grant.purpose().outlivesSession()) {
      closeSession(connection, grant.id());
    } else {
      end(connection, grant, reason, actor);
    }
  }

  private void end(Connection connection, Live grant, EndReason reason, Actor actor)
      throws SQLException {
    endAt(connection, grant, reason, actor, clock.instant());
  }

  private void endAt(
      Connection connection, Live grant, EndReason reason, Actor actor, Instant moment)
      throws SQLException {
    int wrong;
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET ended_at = ?, end_reason = ? WHERE id = ?
            RETURNING wrong_answers\
            """)) {
      change.setObject(1, at(moment));
      change.setString(2, reason.name());
      change.setObject(3, grant.id());
      try (var answer = change.executeQuery()) {
        answer.next();
        wrong = answer.getInt(1);
      }
    }
    // The one that signed can still ask whether it did, and nothing else (see wasSigned).
    if (reason != EndReason.SIGNED) {
      try (var change =
          connection.prepareStatement("DELETE FROM core.visitor_session WHERE grant_id = ?")) {
        change.setObject(1, grant.id());
        change.executeUpdate();
      }
    }
    // A code that nobody used says nothing, and the rest is said by whoever knows it. A link can be
    // locked by somebody who never opened it, and a reset ends one that is still on its way.
    var isUsed =
        grant.isOpened()
            || reason == EndReason.WRONG_ANSWERS
            || reason == EndReason.ACCESS_ENDED && grant.purpose().outlivesSession();
    if (isUsed && reason != EndReason.RETURNED && reason != EndReason.SIGNED) {
      history.recordAt(
          connection,
          moment,
          GrantRules.of(grant.purpose()).ended(),
          actor,
          grant.subject(),
          deviceOf(grant.purpose()),
          Detail.of(Detail.Name.REASON, reason),
          Detail.of(Detail.Name.WRONG_TRIES, wrong));
    }
  }

  private static Detail deviceOf(GrantPurpose purpose) {
    return Detail.of(Detail.Name.DEVICE, purpose.device());
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, "The session of a visitor", work);
  }

  private static boolean isOurs(String token) {
    return token != null && token.length() <= LONGEST_TOKEN;
  }

  private static Instant moment(ResultSet answer, int column) throws SQLException {
    return answer.getObject(column, OffsetDateTime.class).toInstant();
  }

  private static OffsetDateTime at(Instant moment) {
    return moment.atOffset(ZoneOffset.UTC);
  }
}
