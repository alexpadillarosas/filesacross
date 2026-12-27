package com.filesacross.core.access;

import com.filesacross.core.email.Links;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.signin.SecretToken;
import jakarta.enterprise.context.ApplicationScoped;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Upload Links (AD-12): each is a grant for exactly one Request, with a stored end. Unlike what
 * {@link Grants} makes, it comes by email, opening it never uses it up, and it goes on when the
 * person who sent it leaves the practice. The database has only the hash of its token. {@link
 * LinkKeys} makes the token again when the email is sent.
 *
 * <p>Whoever calls this holds the subject.
 */
@ApplicationScoped
public class UploadLinks {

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
   * @return the grant, which is no secret
   */
  public UUID make(Connection connection, UUID subject, UUID person, Instant until)
      throws SQLException {
    end(connection, subject, Grants.EndReason.REPLACED);
    var now = clock.instant();
    var grant = Ids.next(now);
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
              made_at, expires_at)
            VALUES (?, 'UPLOAD', ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, grant);
      change.setObject(2, subject);
      change.setBytes(3, SecretToken.hash(keys.token(grant, keys.current())));
      change.setInt(4, keys.current());
      change.setObject(5, person);
      change.setObject(6, now.atOffset(ZoneOffset.UTC));
      change.setObject(7, until.atOffset(ZoneOffset.UTC));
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

  /** Whether this grant is the one that works now for this subject. */
  public boolean isLive(Connection connection, UUID grant, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM core.access_grant
            WHERE id = ? AND subject_id = ? AND purpose = 'UPLOAD' AND ended_at IS NULL
              AND expires_at > ?\
            """)) {
      question.setObject(1, grant);
      question.setObject(2, subject);
      question.setObject(3, clock.instant().atOffset(ZoneOffset.UTC));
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
