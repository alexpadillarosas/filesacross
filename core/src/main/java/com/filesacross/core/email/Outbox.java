package com.filesacross.core.email;

import com.filesacross.core.encryption.SecretBox;
import com.filesacross.core.ids.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * The only way to send an email (AD-9). It is added in the transaction of the change that it is
 * about, so there is never one without the other. {@link EmailWorker} sends it afterwards.
 */
@ApplicationScoped
public class Outbox {

  /**
   * An encrypted link or code: whatever gives access, and is readable only in the email itself.
   *
   * @param email the ID of the email that it is for. It can be opened only for that one
   */
  public record ClosedSecret(UUID email, byte[] closed) {}

  /** What an email is about. When that ends, the email goes too. */
  public record Subject(Kind kind, UUID id) {

    private enum Kind {
      INVITATION("invitation_id"),
      ACCESS_CODE("access_code_id"),
      CHECKED_DETAILS("practice_identity_id");

      private final String column;

      Kind(String column) {
        this.column = column;
      }
    }

    public static Subject invitation(UUID id) {
      return new Subject(Kind.INVITATION, id);
    }

    public static Subject accessCode(UUID id) {
      return new Subject(Kind.ACCESS_CODE, id);
    }

    /** The details of a practice as they were checked. */
    public static Subject checkedDetails(UUID id) {
      return new Subject(Kind.CHECKED_DETAILS, id);
    }
  }

  private final SecretBox secretBox;
  private final Clock clock;

  public Outbox(SecretBox secretBox, Clock clock) {
    this.secretBox = secretBox;
    this.clock = clock;
  }

  /** The first step, before the transaction, because it may call another service. */
  public ClosedSecret close(String secret) {
    var email = Ids.next(clock.instant());
    return new ClosedSecret(email, secretBox.close(secret.getBytes(StandardCharsets.UTF_8), email));
  }

  String open(ClosedSecret secret) {
    return new String(secretBox.open(secret.closed(), secret.email()), StandardCharsets.UTF_8);
  }

  /**
   * @param validUntil the end of the link or the code. After it, the email isn't sent any more
   */
  public void add(
      Connection connection,
      Subject subject,
      Letter letter,
      String recipient,
      ClosedSecret secret,
      Instant validUntil)
      throws SQLException {
    if (letter.template().secret() == null) {
      throw new IllegalArgumentException(letter.template() + " holds no secret");
    }
    insert(connection, secret.email(), subject, letter, recipient, secret.closed(), validUntil);
  }

  /**
   * To the Super Admin, without a link or a code. Who that is belongs to no practice, so it isn't
   * stored with the email.
   *
   * @param validUntil after it, the email isn't sent any more
   */
  public void addForSuperAdmin(
      Connection connection, Subject subject, Letter letter, Instant validUntil)
      throws SQLException {
    if (letter.template().audience() != Audience.SUPER_ADMIN) {
      throw new IllegalArgumentException(letter.template() + " is for somebody else");
    }
    insert(connection, Ids.next(clock.instant()), subject, letter, null, null, validUntil);
  }

  private void insert(
      Connection connection,
      UUID id,
      Subject subject,
      Letter letter,
      String recipient,
      byte[] closed,
      Instant validUntil)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.email (id, template, %s, recipient, subject, body,
              closed_link, valid_until, due_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)\
            """
                .formatted(subject.kind().column))) {
      change.setObject(1, id);
      change.setString(2, letter.template().name());
      change.setObject(3, subject.id());
      change.setString(4, recipient);
      change.setString(5, letter.subject());
      change.setString(6, letter.body());
      change.setBytes(7, closed);
      change.setObject(8, validUntil.atOffset(ZoneOffset.UTC));
      change.setObject(9, clock.instant().atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** Its subject ended or gets another email. Nothing of it stays, also when it waits. */
  public static void remove(Connection connection, Subject subject) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "DELETE FROM core.email WHERE %s = ?".formatted(subject.kind().column))) {
      change.setObject(1, subject.id());
      change.executeUpdate();
    }
  }
}
