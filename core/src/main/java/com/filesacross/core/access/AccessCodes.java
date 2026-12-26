package com.filesacross.core.access;

import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.ClosedSecret;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.Pasted;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.Passwords;
import jakarta.enterprise.context.ApplicationScoped;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Six-digit codes by email (AD-12). Each is for one purpose and one subject, and only its hash is
 * stored. Another code for the same subject doesn't end one that still works, because emails can
 * arrive in any order.
 *
 * <p>Whoever uses this holds the {@link com.filesacross.core.practices.PracticeLock}, so that two
 * requests are judged one after the other.
 */
@ApplicationScoped
public class AccessCodes {

  /** What a code is good for, with the email that brings it. */
  public enum Purpose {
    CONFIRM_REPLY_INBOX(Template.REPLY_INBOX_CODE);

    private final Template template;

    Purpose(Template template) {
      this.template = template;
    }
  }

  /** What the settings call "per hour". */
  private static final Duration HOUR = Duration.ofHours(1);

  private static final int DIFFERENT_CODES = 1_000_000;
  private static final Pattern CODE = Pattern.compile("[0-9]{6}");
  private static final SecureRandom RANDOM = new SecureRandom();

  /** Prepared outside a transaction, because it takes time and calls another service. */
  public record NewCode(String hash, ClosedSecret closed) {}

  /** Whether any code of a subject can be used. */
  public enum CodeState {
    WORKS,
    TOO_OLD,
    TOO_MANY_TRIES
  }

  /**
   * @param until when the last one that works ends, or null when none does
   */
  public record Status(CodeState state, Instant until) {}

  /**
   * A try, which is counted already.
   *
   * @param hashes of every code that works, or empty when none does
   * @param number of this try
   * @param last whether no code works any more unless this try is right
   */
  public record Try(CodeState state, List<String> hashes, int number, boolean last) {}

  private final Outbox outbox;
  private final Passwords hashes;
  private final Clock clock;

  public AccessCodes(Outbox outbox, Passwords hashes, Clock clock) {
    this.outbox = outbox;
    this.hashes = hashes;
    this.clock = clock;
  }

  /** Only when a code will really be sent: it takes a place that signing in needs too. */
  public NewCode prepare() {
    var code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(DIFFERENT_CODES));
    return new NewCode(hashes.hash(code), outbox.close(code));
  }

  /** The six digits, however they were typed or pasted. Nothing when it can't be a code. */
  public static Optional<String> digitsIn(String typed) {
    return Optional.of(Pasted.compact(typed)).filter(code -> CODE.matcher(code).matches());
  }

  /**
   * Nothing when another code can be sent now, or else the moment when it can. Every address
   * counts, so a new address is no way round the limit.
   */
  public Optional<Instant> waitUntil(Connection connection, Purpose purpose) throws SQLException {
    var limit = SettingValues.count(connection, Setting.EMAILED_CODES_PER_HOUR);
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.access_code WHERE purpose = ? AND made_at > ?
            ORDER BY made_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setString(1, purpose.name());
      question.setObject(2, clock.instant().minus(HOUR).atOffset(ZoneOffset.UTC));
      question.setInt(3, limit - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(HOUR))
            : Optional.empty();
      }
    }
  }

  /** Adds the code and its email. The caller has asked {@link #waitUntil} before. */
  public void send(
      Connection connection, Purpose purpose, UUID subject, String address, NewCode code)
      throws SQLException {
    var now = clock.instant();
    var id = Ids.next(now);
    var length = SettingValues.time(connection, Setting.EMAILED_CODE);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.access_code (id, purpose, reply_inbox_id, code_hash, made_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, id);
      change.setString(2, purpose.name());
      change.setObject(3, subject);
      change.setString(4, code.hash());
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.setObject(6, now.plus(length).atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    outbox.add(
        connection,
        Subject.accessCode(id),
        Letter.of(purpose.template, Map.of(Field.MINUTES, Letter.minutes(length.toMinutes()))),
        address,
        code.closed(),
        now.plus(length));
  }

  /** From now on none of them works, and an email that still waits isn't sent. */
  public void end(Connection connection, UUID subject) throws SQLException {
    var ended = new ArrayList<UUID>();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_code SET ended_at = ? WHERE reply_inbox_id = ? AND ended_at IS NULL
            RETURNING id\
            """)) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, subject);
      try (var answer = change.executeQuery()) {
        while (answer.next()) {
          ended.add(answer.getObject(1, UUID.class));
        }
      }
    }
    for (var code : ended) {
      Outbox.remove(connection, Subject.accessCode(code));
    }
  }

  public Status status(Connection connection, UUID subject) throws SQLException {
    var limit = SettingValues.count(connection, Setting.WRONG_EMAILED_CODE_TRIES);
    try (var question =
        connection.prepareStatement(
            """
            SELECT max(expires_at) FILTER (WHERE tries < ?), count(*) FROM core.access_code
            WHERE reply_inbox_id = ? AND ended_at IS NULL AND expires_at > ?\
            """)) {
      question.setInt(1, limit);
      question.setObject(2, subject);
      question.setObject(3, clock.instant().atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        var until = answer.getObject(1, OffsetDateTime.class);
        if (until != null) {
          return new Status(CodeState.WORKS, until.toInstant());
        }
        return new Status(
            answer.getInt(2) > 0 ? CodeState.TOO_MANY_TRIES : CodeState.TOO_OLD, null);
      }
    }
  }

  /**
   * Counts a try before anything is compared, in a transaction of its own (AD-6). So neither an
   * error nor many tries at the same moment give one for free.
   */
  public Try count(Connection connection, UUID subject) throws SQLException {
    var limit = SettingValues.count(connection, Setting.WRONG_EMAILED_CODE_TRIES);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_code SET tries = tries + 1
            WHERE reply_inbox_id = ? AND ended_at IS NULL AND expires_at > ? AND tries < ?
            RETURNING code_hash, tries\
            """)) {
      change.setObject(1, subject);
      change.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
      change.setInt(3, limit);
      try (var answer = change.executeQuery()) {
        var found = new ArrayList<String>();
        var most = 0;
        var fewest = Integer.MAX_VALUE;
        while (answer.next()) {
          found.add(answer.getString(1));
          most = Math.max(most, answer.getInt(2));
          fewest = Math.min(fewest, answer.getInt(2));
        }
        return found.isEmpty()
            ? new Try(status(connection, subject).state(), List.of(), 0, true)
            : new Try(CodeState.WORKS, List.copyOf(found), most, fewest >= limit);
      }
    }
  }

  /**
   * Outside a transaction, because it takes time.
   *
   * @param digits from {@link #digitsIn}
   */
  public boolean isRight(Try counted, String digits) {
    return counted.hashes().stream().anyMatch(hash -> hashes.matches(digits, hash));
  }

  /**
   * Those that can't be used and don't count for the limit any more. While an address waits that
   * can't get an email, its code stays, because that is known only with the email.
   */
  public static void deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.access_code c
            WHERE made_at <= ? AND (expires_at <= ? OR ended_at IS NOT NULL) AND NOT EXISTS (
              SELECT FROM core.email e
              WHERE e.access_code_id = c.id AND e.report IN ('NO_MAILBOX', 'COMPLAINT'))\
            """)) {
      change.setObject(1, now.minus(HOUR).atOffset(ZoneOffset.UTC));
      change.setObject(2, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
