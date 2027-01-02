package com.filesacross.core.access;

import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Links;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.signin.SecretToken;
import jakarta.enterprise.context.ApplicationScoped;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Upload Links (AD-12): each is a grant for exactly one Request, with a stored end. Unlike what
 * {@link Grants} makes, it comes by email, opening it never uses it up ({@link LinkVisits} says who
 * has it open), and it goes on when the person who sent it leaves the practice. Its end moves by
 * the time that the practice is suspended meanwhile, or that what the link stands on is held up,
 * which only {@code core.end_of_link} works out, and can be moved with {@link #moveEnd}. Once a
 * Record arrived without one of its files, a link can go on only for adding that, for a time of its
 * own ({@link #openForAdding}). The database has only the hash of its token. {@link LinkKeys} makes
 * the token again when the email is sent.
 *
 * <p>Whoever calls this holds the subject.
 */
@ApplicationScoped
public class UploadLinks {

  /** SQL: when the time of the grant "g" is over, at a "moment". */
  public static final String END_SQL =
      """
      core.end_of_link(g.made_at, g.expires_at, g.adding_from, g.adding_until, moment, g.basis)\
      """;

  /** Our own tokens are shorter. */
  private static final int LONGEST_TOKEN = 100;

  private final LinkKeys keys;
  private final Links links;
  private final Clock clock;

  public UploadLinks(LinkKeys keys, Links links, Clock clock) {
    this.keys = keys;
    this.links = links;
    this.clock = clock;
  }

  /**
   * A new one. The last one for the same subject stops working.
   *
   * @param person who sends it
   * @param until its end, as it is stored
   * @param basis what it stands on, such as one confirmation of an address
   * @return the grant, which is no secret
   */
  public UUID make(Connection connection, UUID subject, UUID person, Instant until, UUID basis)
      throws SQLException {
    end(connection, subject, Grants.EndReason.REPLACED);
    var now = clock.instant();
    var grant = Ids.next(now);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
              made_at, expires_at, basis)
            VALUES (?, 'UPLOAD', ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, grant);
      change.setObject(2, subject);
      change.setBytes(3, SecretToken.hash(keys.token(grant, keys.current())));
      change.setInt(4, keys.current());
      change.setObject(5, person);
      change.setObject(6, now.atOffset(ZoneOffset.UTC));
      change.setObject(7, until.atOffset(ZoneOffset.UTC));
      change.setObject(8, basis, Types.OTHER);
      change.executeUpdate();
    }
    return grant;
  }

  /** What it was for can't be done any more. Nothing happens when there is none. */
  public void endFor(Connection connection, UUID subject) throws SQLException {
    end(connection, subject, Grants.EndReason.NOT_POSSIBLE);
  }

  private void end(Connection connection, UUID subject, Grants.EndReason reason)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET ended_at = ?, end_reason = ?
            WHERE subject_id = ? AND purpose = 'UPLOAD' AND ended_at IS NULL\
            """)) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setString(2, reason.name());
      change.setObject(3, subject);
      change.executeUpdate();
    }
  }

  /**
   * A link as a visitor or Staff find it.
   *
   * @param id of its grant, which is no secret
   * @param subject what it is for
   * @param isEnded whether another one took its place, or it isn't possible any more
   * @param isTimeOver whether its time is over, also when it had ended before
   * @param until when its time is or was over, with the time that the practice was suspended or its
   *     basis held up
   * @param stops that time, which is in no stored end
   * @param madeAt nothing that happened before has to do with it
   * @param lockedAt null unless it is locked
   * @param unlockedAt when that was undone the last time, or null
   * @param codesSent so many, ever
   * @param basis as in {@link #make}
   * @param moves how often its end was moved, ever
   * @param isForAdding whether it is only for adding missing files. Then its time began later than
   *     the link, and nobody moves its end
   */
  public record Link(
      UUID id,
      UUID subject,
      boolean isEnded,
      boolean isTimeOver,
      Instant until,
      Duration stops,
      Instant madeAt,
      Instant lockedAt,
      Instant unlockedAt,
      int codesSent,
      UUID basis,
      int moves,
      boolean isForAdding) {

    /** For whichever of the two reasons. */
    public boolean isOver() {
      return isEnded || isTimeOver;
    }

    /** When its time is over without what was added, as it is stored. */
    public Instant storedEnd() {
      return until.minus(stops);
    }
  }

  /** Of which practice a link is, whatever became of it. */
  public static Optional<PracticeScope> scopeOf(Transactions transactions, String token) {
    return token.isEmpty() || token.length() > LONGEST_TOKEN
        ? Optional.empty()
        : transactions.run(
            PracticeScope.NONE,
            connection -> Lookups.accessGrant(connection, SecretToken.hash(token)));
  }

  /**
   * The same for its ID.
   *
   * @param grant or null
   */
  public static Optional<PracticeScope> scopeOf(Transactions transactions, UUID grant) {
    return transactions.run(PracticeScope.NONE, connection -> Lookups.grant(connection, grant));
  }

  /** Until the transaction ends. The practice, if it is held, and the subject come before. */
  public Optional<Link> hold(Connection connection, String token) throws SQLException {
    return link(connection, "token_hash = ?", SecretToken.hash(token), true);
  }

  /** As above. */
  public Optional<Link> hold(Connection connection, UUID grant) throws SQLException {
    return link(connection, "id = ?", grant, true);
  }

  /** Without holding it, only to see what must be held before it. */
  public Optional<Link> find(Connection connection, String token) throws SQLException {
    return link(connection, "token_hash = ?", SecretToken.hash(token), false);
  }

  public Optional<Link> find(Connection connection, UUID grant) throws SQLException {
    return link(connection, "id = ?", grant, false);
  }

  /** The one that nothing replaced or ended, also when it is locked or its time is over. */
  public Optional<Link> current(Connection connection, UUID subject) throws SQLException {
    return link(connection, "ended_at IS NULL AND subject_id = ?", subject, false);
  }

  /** The one that was made last, whatever became of it. */
  public Optional<Link> newest(Connection connection, UUID subject) throws SQLException {
    return link(
        connection,
        """
        id = (SELECT id FROM core.access_grant WHERE purpose = 'UPLOAD' AND subject_id = ?
          ORDER BY made_at DESC, ended_at DESC NULLS FIRST LIMIT 1)\
        """,
        subject,
        false);
  }

  private Optional<Link> link(Connection connection, String which, Object value, boolean isHeld)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id, subject_id, ended_at IS NOT NULL, real_end <= moment, real_end, made_at,
              locked_at, unlocked_at, codes_sent, basis, coalesce(adding_until, expires_at),
              times_extended, adding_from IS NOT NULL
            FROM core.access_grant, (SELECT ?::timestamptz AS moment) now,
              core.end_of_link(made_at, expires_at, adding_from, adding_until, moment, basis)
                AS e (real_end)
            WHERE purpose = 'UPLOAD' AND\s\
            """
                + which
                + (isHeld ? " FOR NO KEY UPDATE OF access_grant" : ""))) {
      question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      if (value instanceof byte[] hash) {
        question.setBytes(2, hash);
      } else {
        question.setObject(2, value);
      }
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var until = moment(answer.getObject(5, OffsetDateTime.class));
        return Optional.of(
            new Link(
                answer.getObject(1, UUID.class),
                answer.getObject(2, UUID.class),
                answer.getBoolean(3),
                answer.getBoolean(4),
                until,
                Duration.between(moment(answer.getObject(11, OffsetDateTime.class)), until),
                moment(answer.getObject(6, OffsetDateTime.class)),
                moment(answer.getObject(7, OffsetDateTime.class)),
                moment(answer.getObject(8, OffsetDateTime.class)),
                answer.getInt(9),
                answer.getObject(10, UUID.class),
                answer.getInt(12),
                answer.getBoolean(13)));
      }
    }
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  /**
   * The same link works until another moment, which is still to come. Nothing else of it changes:
   * whoever has it open or is remembered keeps their own end, and one that is locked stays so. The
   * database refuses an earlier end that is less than a week after it was made. The subject and the
   * link are held.
   *
   * @param link as it was found while it was held
   * @param newEnd with everything that was added for a suspension or a hold until now
   */
  public void moveEnd(Connection connection, Link link, Instant newEnd) throws SQLException {
    if (link.isForAdding()
        || link.isOver()
        || newEnd.equals(link.until())
        || !newEnd.isAfter(clock.instant())) {
      throw new IllegalArgumentException("Only the end of a link that works can move");
    }
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET expires_at = ?, times_extended = times_extended + 1
            WHERE id = ? AND purpose = 'UPLOAD' AND ended_at IS NULL\
            """)) {
      // Without that time, which is added whenever it is read.
      change.setObject(1, newEnd.minus(link.stops()).atOffset(ZoneOffset.UTC));
      change.setObject(2, link.id());
      if (change.executeUpdate() != 1) {
        throw new IllegalStateException("The link ended while it was held");
      }
    }
  }

  /**
   * From now on the link is only for adding missing files, until then. This happens once, and the
   * database refuses it a second time. Whoever has it open or is remembered stays so, and one that
   * is locked, too. The subject and the link are held.
   *
   * @param link as it was found while it was held, also when its time was over
   * @param until without what is added for a suspension or a hold, which counts from now on
   */
  public void openForAdding(Connection connection, Link link, Instant now, Instant until)
      throws SQLException {
    if (link.isForAdding() || link.isEnded() || !until.isAfter(now)) {
      throw new IllegalArgumentException("A link gets time for missing files only once");
    }
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.access_grant SET adding_from = ?, adding_until = ?
            WHERE id = ? AND purpose = 'UPLOAD' AND ended_at IS NULL\
            """)) {
      change.setObject(1, now.atOffset(ZoneOffset.UTC));
      change.setObject(2, until.atOffset(ZoneOffset.UTC));
      change.setObject(3, link.id());
      if (change.executeUpdate() != 1) {
        throw new IllegalStateException("The link ended while it was held");
      }
    }
  }

  /** Another code was sent for it. */
  public static void countCode(Connection connection, Link link) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.access_grant SET codes_sent = codes_sent + 1 WHERE id = ?")) {
      change.setObject(1, link.id());
      change.executeUpdate();
    }
  }

  /** Whether this grant is the one that works now for this subject. */
  public boolean isLive(Connection connection, UUID grant, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.access_grant, (SELECT ?::timestamptz AS moment) now
            WHERE id = ? AND subject_id = ? AND purpose = 'UPLOAD' AND ended_at IS NULL
              AND core.end_of_link(made_at, expires_at, adding_from, adding_until, moment, basis) > moment\
            """)) {
      question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      question.setObject(2, grant);
      question.setObject(3, subject);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
    }
  }

  /**
   * Whether this server makes exactly the token that the grant was made with. Otherwise the key is
   * missing or another one, and the link would open nothing.
   *
   * @param version of its key
   * @param hash of the token, as it is stored
   */
  public boolean canMake(UUID grant, int version, byte[] hash) {
    return keys.has(version)
        && MessageDigest.isEqual(hash, SecretToken.hash(keys.token(grant, version)));
  }

  /** The same for a grant that is there. */
  public boolean canMake(Connection connection, UUID grant) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT key_version, token_hash FROM core.access_grant WHERE id = ?")) {
      question.setObject(1, grant);
      try (var answer = question.executeQuery()) {
        return answer.next() && canMake(grant, answer.getInt(1), answer.getBytes(2));
      }
    }
  }

  /**
   * The link itself, only for the email that is sent at this moment. It belongs in no database and
   * no log.
   *
   * @param version of its key
   */
  public String linkOf(UUID grant, int version) {
    return links.toUpload(keys.token(grant, version));
  }
}
