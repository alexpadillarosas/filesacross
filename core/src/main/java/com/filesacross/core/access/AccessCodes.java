package com.filesacross.core.access;

import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.ClosedSecret;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.Pasted;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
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
    /** Dies after some wrong tries. */
    CONFIRM_REPLY_INBOX(Template.REPLY_INBOX_CODE, "reply_inbox_id"),
    /**
     * Opens an Upload Link. No number of wrong tries ends it, or a stranger could: {@link
     * LinkTries} blocks whoever made them.
     */
    OPEN_LINK(Template.UPLOAD_CODE, "grant_id");

    private final Template template;
    private final String column;

    Purpose(Template template, String column) {
      this.template = template;
      this.column = column;
    }

    private Subject email(UUID code) {
      return switch (this) {
        case CONFIRM_REPLY_INBOX -> Subject.accessCode(code);
        case OPEN_LINK -> Subject.linkCode(code);
      };
    }

    /**
     * With a space in the middle where nobody types it in a hurry, because it is easier to read.
     */
    private String shown(String digits) {
      return this == OPEN_LINK ? digits.substring(0, 3) + " " + digits.substring(3) : digits;
    }
  }

  /**
   * How long a code for a link stays after its hour, because a report about its email can come
   * late. Nobody can use it then.
   */
  private static final Duration FOR_REPORTS = Duration.ofDays(30);

  /** What the settings call "per hour". */
  private static final Duration HOUR = Duration.ofHours(1);

  private static final int DIFFERENT_CODES = 1_000_000;
  private static final Pattern CODE = Pattern.compile("[0-9]{6}");
  private static final SecureRandom RANDOM = new SecureRandom();

  /** Prepared outside a transaction, because it takes time and calls another service. */
  public record NewCode(UUID id, byte[] hash, int keyVersion, ClosedSecret closed) {}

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
   * @param codes every one that works, or empty when none does
   * @param number of this try
   * @param last whether no code works any more unless this try is right
   */
  public record Try(CodeState state, List<Hashed> codes, int number, boolean last) {}

  /** What is stored of a code. */
  public record Hashed(Purpose purpose, UUID id, byte[] hash, int keyVersion) {}

  private static final int MOST_OPEN = Setting.EMAILED_CODES_PER_HOUR.highest();

  /** Takes the place of a code that isn't there. No digits have this hash. */
  private static final Hashed NONE = new Hashed(Purpose.OPEN_LINK, new UUID(0, 0), new byte[32], 0);

  private final Outbox outbox;
  private final LinkKeys keys;
  private final Clock clock;

  public AccessCodes(Outbox outbox, LinkKeys keys, Clock clock) {
    this.outbox = outbox;
    this.keys = keys;
    this.clock = clock;
  }

  /** Only when a code will really be sent, because it calls another service. */
  public NewCode prepare(Purpose purpose) {
    var digits = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(DIFFERENT_CODES));
    var id = Ids.next(clock.instant());
    var version = keys.current();
    return new NewCode(
        id,
        keys.hashOfCode(purpose.name(), id, digits, version).orElseThrow(),
        version,
        outbox.close(purpose.shown(digits)));
  }

  /** The six digits, however they were typed or pasted. Nothing when it can't be a code. */
  public static Optional<String> digitsIn(String typed) {
    return Optional.of(Pasted.compact(typed)).filter(code -> CODE.matcher(code).matches());
  }

  /**
   * Nothing when another code can be sent now, or else the moment when it can. For a Reply Inbox,
   * every address of the practice counts, so a new address is no way round the limit. For a link,
   * every link to the same thing counts.
   *
   * @param subject the thing that the link is for, or null for a Reply Inbox
   * @param since when Staff unlocked the link, or null. Codes from before don't count, because a
   *     lock can have ended them, and Staff want the visitor to go on
   */
  public Optional<Instant> waitUntil(
      Connection connection, Purpose purpose, UUID subject, Instant since) throws SQLException {
    var from = clock.instant().minus(HOUR);
    if (since != null && since.isAfter(from)) {
      from = since;
    }
    var limit = SettingValues.count(connection, Setting.EMAILED_CODES_PER_HOUR);
    try (var question =
        connection.prepareStatement(
            """
            SELECT made_at FROM core.access_code WHERE purpose = ? AND made_at > ?
              AND code_hash IS NOT NULL AND (?::uuid IS NULL
                OR grant_id IN (SELECT id FROM core.access_grant WHERE subject_id = ?))
            ORDER BY made_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setString(1, purpose.name());
      question.setObject(2, from.atOffset(ZoneOffset.UTC));
      question.setObject(3, subject, Types.OTHER);
      question.setObject(4, subject, Types.OTHER);
      question.setInt(5, limit - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant().plus(HOUR))
            : Optional.empty();
      }
    }
  }

  /**
   * Adds the code and its email. The caller has asked {@link #waitUntil} before.
   *
   * @param fields of the email, without how long the code works
   */
  public void send(
      Connection connection,
      Purpose purpose,
      UUID subject,
      String address,
      Map<Field, String> fields,
      NewCode code)
      throws SQLException {
    var now = clock.instant();
    var length = SettingValues.time(connection, Setting.EMAILED_CODE);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.access_code (id, purpose, %s, code_hash, key_version, made_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)\
            """
                .formatted(purpose.column))) {
      change.setObject(1, code.id());
      change.setString(2, purpose.name());
      change.setObject(3, subject);
      change.setBytes(4, code.hash());
      change.setInt(5, code.keyVersion());
      change.setObject(6, now.atOffset(ZoneOffset.UTC));
      change.setObject(7, now.plus(length).atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    var values = new EnumMap<Field, String>(Field.class);
    values.putAll(fields);
    values.put(Field.MINUTES, Letter.minutes(length.toMinutes()));
    outbox.add(
        connection,
        purpose.email(code.id()),
        Wordings.letter(connection, purpose.template, values),
        address,
        code.closed(),
        now.plus(length));
  }

  /**
   * From now on none of them works, and an email that still waits isn't sent. Those of a link come
   * after its visits, see {@link LinkVisits#endAll}.
   */
  public void end(Connection connection, Purpose purpose, UUID subject) throws SQLException {
    var ended = new ArrayList<UUID>();
    try (var change =
        connection.prepareStatement(
            """
            WITH held AS (SELECT id FROM core.access_code WHERE %s = ? AND ended_at IS NULL
              ORDER BY id FOR UPDATE)
            UPDATE core.access_code c SET ended_at = ? FROM held WHERE c.id = held.id
            RETURNING c.id\
            """
                .formatted(purpose.column))) {
      change.setObject(1, subject);
      change.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
      try (var answer = change.executeQuery()) {
        while (answer.next()) {
          ended.add(answer.getObject(1, UUID.class));
        }
      }
    }
    for (var code : ended) {
      if (purpose == Purpose.OPEN_LINK) {
        // What was sent stays, because a report about it can still come.
        outbox.removeWaiting(connection, purpose.email(code));
      } else {
        Outbox.remove(connection, purpose.email(code));
      }
    }
  }

  /**
   * The codes that open a link now. No number of tries ends them: {@link LinkTries} counts those.
   */
  public List<Hashed> open(Connection connection, UUID link) throws SQLException {
    return ofLink(connection, link, "ended_at IS NULL");
  }

  /**
   * Those that opened the link, or that a lock ended, before their time was over. Whoever types one
   * of them knows it from an email, so that is no guess.
   */
  public List<Hashed> usedUp(Connection connection, UUID link) throws SQLException {
    return ofLink(connection, link, "ended_at IS NOT NULL AND code_hash IS NOT NULL");
  }

  private List<Hashed> ofLink(Connection connection, UUID link, String which) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, code_hash, key_version FROM core.access_code
            WHERE grant_id = ? AND expires_at > ? AND\s\
            """
                + which)) {
      question.setObject(1, link);
      question.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Hashed>();
        while (answer.next()) {
          found.add(
              new Hashed(
                  Purpose.OPEN_LINK,
                  answer.getObject(1, UUID.class),
                  answer.getBytes(2),
                  answer.getInt(3)));
        }
        return found;
      }
    }
  }

  /** Uses up exactly this one. False when somebody else did, or when its time is over. */
  public boolean use(Connection connection, Hashed code) throws SQLException {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_code SET ended_at = ?
            WHERE id = ? AND ended_at IS NULL AND expires_at > ?\
            """)) {
      change.setObject(1, now);
      change.setObject(2, code.id());
      change.setObject(3, now);
      return change.executeUpdate() == 1;
    }
  }

  /** Whether this one can still be used. */
  public boolean isOpen(Connection connection, UUID code) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM core.access_code WHERE id = ? AND ended_at IS NULL AND expires_at > ?")) {
      question.setObject(1, code);
      question.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * Its email has never left, so nobody has it, and it doesn't count for the limit of an hour. The
   * email goes with it. One that somebody else holds at this moment is ending anyway. Waiting for
   * it could stop both, because the email is held here already.
   *
   * @return false when it had ended before
   */
  public static boolean forget(Connection connection, UUID code) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            DELETE FROM core.access_code WHERE id IN (SELECT id FROM core.access_code
              WHERE id = ? AND ended_at IS NULL FOR UPDATE SKIP LOCKED)\
            """)) {
      change.setObject(1, code);
      return change.executeUpdate() == 1;
    }
  }

  /** Of the codes for a Reply Inbox. */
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
   * Counts a try for a Reply Inbox before anything is compared, in a transaction of its own (AD-6).
   * So neither an error nor many tries at the same moment give one for free.
   */
  public Try count(Connection connection, UUID subject) throws SQLException {
    var limit = SettingValues.count(connection, Setting.WRONG_EMAILED_CODE_TRIES);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_code SET tries = tries + 1
            WHERE reply_inbox_id = ? AND ended_at IS NULL AND expires_at > ? AND tries < ?
            RETURNING id, code_hash, key_version, tries\
            """)) {
      change.setObject(1, subject);
      change.setObject(2, clock.instant().atOffset(ZoneOffset.UTC));
      change.setInt(3, limit);
      try (var answer = change.executeQuery()) {
        var found = new ArrayList<Hashed>();
        var most = 0;
        var fewest = Integer.MAX_VALUE;
        while (answer.next()) {
          found.add(
              new Hashed(
                  Purpose.CONFIRM_REPLY_INBOX,
                  answer.getObject(1, UUID.class),
                  answer.getBytes(2),
                  answer.getInt(3)));
          most = Math.max(most, answer.getInt(4));
          fewest = Math.min(fewest, answer.getInt(4));
        }
        return found.isEmpty()
            ? new Try(status(connection, subject).state(), List.of(), 0, true)
            : new Try(CodeState.WORKS, List.copyOf(found), most, fewest >= limit);
      }
    }
  }

  /**
   * After the try was counted, and that was saved.
   *
   * @param digits from {@link #digitsIn}
   */
  public boolean isRight(Try counted, String digits) {
    return rightOne(counted.codes(), digits).isPresent();
  }

  /** Two can have the same digits by chance. Then the first one is used up. */
  public Optional<Hashed> rightOne(List<Hashed> codes, String digits) {
    return codes.stream()
        .filter(code ->
            keys.hashOfCode(code.purpose().name(), code.id(), digits, code.keyVersion())
                .filter(hash -> MessageDigest.isEqual(hash, code.hash()))
                .isPresent())
        .findFirst();
  }

  /**
   * The same for a typed Reference, always with the same work: so many codes are compared as can be
   * open at all, whether there are any or not, and also after the right one. More can't be open,
   * because a code lasts less than an hour, and so many are sent in one.
   */
  public Optional<Hashed> rightOneByReference(List<Hashed> codes, String digits) {
    Hashed right = null;
    for (var place = 0; place < Math.max(MOST_OPEN, codes.size()); place++) {
      var code = place < codes.size() ? codes.get(place) : NONE;
      if (MessageDigest.isEqual(hashOf(code, digits), code.hash()) && right == null) {
        right = code;
      }
    }
    return Optional.ofNullable(right);
  }

  /** Not private, so that a test can count these. */
  protected byte[] hashOf(Hashed code, String digits) {
    return keys.hashOfCode(code.purpose().name(), code.id(), digits, code.keyVersion())
        // The key of this code is gone, so it can't be the right one.
        .or(() -> keys.hashOfCode(code.purpose().name(), code.id(), digits, keys.current()))
        .orElseThrow();
  }

  /**
   * Those that can't be used and don't count for the limit any more. While an address waits that
   * can't get an email, its code stays, because that is known only with the email. A code for a
   * link stays longer, so that a late report about its email isn't lost. What somebody holds at
   * this moment goes the next time, so nobody waits.
   */
  public static void deleteOld(Connection connection, Instant now) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            WITH held AS (SELECT id FROM core.access_code c
              WHERE made_at <= CASE WHEN grant_id IS NULL THEN ?::timestamptz ELSE ?::timestamptz END
                AND (expires_at <= ? OR ended_at IS NOT NULL)
                AND (grant_id IS NOT NULL OR NOT EXISTS (
                  SELECT FROM core.email e
                  WHERE e.access_code_id = c.id AND e.report IN ('NO_MAILBOX', 'COMPLAINT')))
              FOR UPDATE OF c SKIP LOCKED)
            DELETE FROM core.access_code c USING held WHERE c.id = held.id\
            """)) {
      change.setObject(1, now.minus(HOUR).atOffset(ZoneOffset.UTC));
      change.setObject(2, now.minus(FOR_REPORTS).atOffset(ZoneOffset.UTC));
      change.setObject(3, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
