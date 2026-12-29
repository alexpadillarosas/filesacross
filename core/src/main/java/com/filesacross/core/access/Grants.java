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
 * <p>A link that is sent and can be opened again and again is something else: see {@link
 * UploadLinks}. Nothing here finds one, ends one or removes one, except {@link #delete}.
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
    SIGNED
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
   * @param subject what the visitor opened, and nothing else
   * @param scope of the practice, for everything the request does
   */
  public record Visit(Caller.GrantHolder caller, UUID subject, PracticeScope scope) {}

  /**
   * The same inside a transaction, where it is asked again.
   *
   * @param endsLatest whatever the visitor does
   */
  public record Held(Caller.GrantHolder caller, UUID subject, Instant endsAt, Instant endsLatest) {
    public UUID grant() {
      return caller.grant();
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
   * subject counts, whatever its purpose was.
   */
  public Optional<Instant> waitUntil(Connection connection, GrantPurpose purpose, UUID subject)
      throws SQLException {
    var limit = SettingValues.count(connection, GrantRules.of(purpose).codesPerDay());
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.access_grant WHERE subject_id = ? AND made_at > ?
            ORDER BY made_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, subject);
      question.setObject(2, at(clock.instant().minus(DAY)));
      question.setInt(3, limit - 1);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(moment(answer, 1).plus(DAY)) : Optional.empty();
      }
    }
  }

  /**
   * A new code. The last one for the same subject, and whatever it opened, end with it, whatever
   * its purpose was. The caller holds the subject, and has asked {@link #waitUntil}.
   */
  public Code make(Connection connection, GrantPurpose purpose, UUID subject, UUID person)
      throws SQLException {
    var live = live(connection, subject);
    if (live.isPresent() && !endWhenOver(connection, live.get())) {
      end(connection, live.get(), EndReason.REPLACED, Actor.person(person));
    }
    var rules = GrantRules.of(purpose);
    var now = clock.instant();
    var id = Ids.next(now);
    var until = now.plus(SettingValues.time(connection, rules.code()));
    var token = SecretToken.next();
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
    history.record(connection, rules.shown(), Actor.person(person), subject, deviceOf(purpose));
    return new Code(id, token, until);
  }

  /** How far it went, as it is now. Nothing when there was none within the last day. */
  public Optional<Newest> newest(Connection connection, UUID subject) throws SQLException {
    var live = live(connection, subject);
    if (live.isPresent()) {
      endWhenOver(connection, live.get());
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, purpose, opened_at IS NOT NULL, confirmed_at IS NOT NULL, expires_at,
              end_reason
            FROM core.access_grant WHERE subject_id = ?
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
   * bring this about.
   */
  public static void askAgain(Connection connection, UUID subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET confirmed_at = NULL, tries = 0
            WHERE subject_id = ? AND ended_at IS NULL\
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
            WHERE id = ? AND token_hash = ? AND ended_at IS NULL\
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

  /** Nothing for a code that was used, was replaced, or is too old. */
  public Optional<Unopened> unopened(Connection connection, String token) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, purpose, subject_id FROM core.access_grant
            WHERE token_hash = ? AND opened_at IS NULL AND ended_at IS NULL AND expires_at > ?
              AND purpose <> 'UPLOAD'\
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
    var idle = SettingValues.time(connection, GrantRules.of(code.purpose()).idle());
    var latest = latest(connection, code.purpose(), now);
    var token = SecretToken.next();
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.visitor_session (id, grant_id, token_hash, started_at, ends_at)
            VALUES (?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setObject(2, code.grant());
      change.setBytes(3, SecretToken.hash(token));
      change.setObject(4, at(now));
      change.setObject(5, at(earlier(now.plus(idle), latest)));
      change.executeUpdate();
    }
    return Optional.of(token);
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
                .map(held -> new Visit(held.caller(), held.subject(), scope)));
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
    UUID subject;
    boolean isConfirmed;
    Instant endsAt;
    Instant startedAt;
    try (var question =
        connection.prepareStatement(
            """
            SELECT g.id, g.purpose, g.subject_id, g.confirmed_at IS NOT NULL, s.ends_at,
              s.started_at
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
          ? Optional.of(new Held(held.caller(), held.subject(), end, held.endsLatest()))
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
    var limit =
        SettingValues.count(connection, GrantRules.of(held.caller().purpose()).wrongAnswers());
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET tries = tries + 1, wrong_answers = wrong_answers + 1
            WHERE id = ? AND ended_at IS NULL AND tries < ? RETURNING tries\
            """)) {
      change.setObject(1, held.grant());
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

  /**
   * What the code for this subject was for can't be done any more. Its code opens nothing from now
   * on, and what it opened ends. The caller holds the subject.
   */
  public void endFor(Connection connection, UUID subject, Actor actor) throws SQLException {
    var live = live(connection, subject);
    if (live.isPresent() && !endWhenOver(connection, live.get())) {
      end(connection, live.get(), EndReason.NOT_POSSIBLE, actor);
    }
  }

  /** Whatever there is for this subject, which is deleted for good (AD-6). */
  public static void delete(Connection connection, UUID subject) throws SQLException {
    ForGood.delete(connection, "core.access_grant", "subject_id", List.of(subject));
  }

  /**
   * Ends what a browser has open, in a transaction of its own. Nothing happens when there is
   * nothing.
   *
   * @param token or null
   * @param which the only grant that is meant, or null for whatever it is
   */
  public void leave(String token, UUID which, EndReason reason) {
    scopeOf(token)
        .ifPresent(scope ->
            run(
                scope,
                connection -> {
                  var held = held(connection, token);
                  if (held.isPresent() && (which == null || which.equals(held.get().grant()))) {
                    end(connection, held.get(), reason);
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
   */
  public boolean wasSigned(String token, UUID grant) {
    return scopeOf(token)
        .map(scope ->
            run(
                scope,
                connection -> {
                  var before = endOf(connection, token, grant);
                  if (before.isEmpty() || before.get().reason() != null) {
                    return isSigned(before);
                  }
                  var live = liveGrant(connection, grant);
                  if (live.isPresent()) {
                    endWhenOver(connection, live.get());
                  }
                  return isSigned(endOf(connection, token, grant));
                }))
        .orElse(false);
  }

  /**
   * @param reason or null while it hasn't ended
   */
  private record End(String reason) {}

  private static boolean isSigned(Optional<End> end) {
    return end.isPresent() && EndReason.SIGNED.name().equals(end.get().reason());
  }

  /** Nothing when this session never had it. */
  private static Optional<End> endOf(Connection connection, String token, UUID grant)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT g.end_reason FROM core.visitor_session s JOIN core.access_grant g ON g.id = s.grant_id
            WHERE s.token_hash = ? AND g.id = ?\
            """)) {
      question.setBytes(1, SecretToken.hash(token));
      question.setObject(2, grant);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(new End(answer.getString(1))) : Optional.empty();
      }
    }
  }

  /**
   * Ends every code that somebody made, and whatever it opened. Whoever was removed, was reset or
   * has another role can have kept one, and nobody knows who holds the other device.
   *
   * @param by who changed the access of that person. Holds the practice, so that no new one is made
   *     meanwhile
   */
  public void endAllBy(Connection connection, UUID person, Actor by) throws SQLException {
    try (var question =
        connection.prepareStatement(LIVE + "g.made_by = ? ORDER BY g.id FOR NO KEY UPDATE")) {
      question.setObject(1, person);
      endAll(connection, lives(question), by);
    }
  }

  /**
   * The same for everybody of the practice of the transaction, which is held.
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
        end(connection, grant, EndReason.ACCESS_ENDED, by);
      }
    }
  }

  /**
   * For the clean-up: ends what is over, and removes what ended long ago. Skips what somebody
   * holds.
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
                AND purpose <> 'UPLOAD'
              FOR UPDATE SKIP LOCKED)\
            """)) {
      change.setObject(1, at(now.minus(DAY)));
      change.setObject(2, at(now.minus(DAY)));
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

  private static Optional<Live> live(Connection connection, UUID subject) throws SQLException {
    return liveWith(connection, "g.subject_id = ?", subject);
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
                (g.opened_at IS NULL AND g.expires_at <= ? OR EXISTS (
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
    // A code that nobody used says nothing, and the rest is said by whoever knows it.
    if (grant.isOpened() && reason != EndReason.RETURNED && reason != EndReason.SIGNED) {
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
