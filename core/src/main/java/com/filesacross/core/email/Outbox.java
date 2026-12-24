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
   * An encrypted link.
   *
   * @param email the ID of the email that it is for. It can be opened only for that one
   */
  public record ClosedLink(UUID email, byte[] closed) {}

  private final SecretBox secretBox;
  private final Clock clock;

  public Outbox(SecretBox secretBox, Clock clock) {
    this.secretBox = secretBox;
    this.clock = clock;
  }

  /** The first step, before the transaction, because it may call another service. */
  public ClosedLink close(String link) {
    var email = Ids.next(clock.instant());
    return new ClosedLink(email, secretBox.close(link.getBytes(StandardCharsets.UTF_8), email));
  }

  String open(ClosedLink link) {
    return new String(secretBox.open(link.closed(), link.email()), StandardCharsets.UTF_8);
  }

  /**
   * @param validUntil the end of the link. After it, the email isn't sent any more
   */
  public void add(
      Connection connection,
      UUID invitation,
      Letter letter,
      String recipient,
      ClosedLink link,
      Instant validUntil)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.email (id, template, invitation_id, recipient, subject, body,
              closed_link, valid_until, due_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, link.email());
      change.setString(2, letter.template().name());
      change.setObject(3, invitation);
      change.setString(4, recipient);
      change.setString(5, letter.subject());
      change.setString(6, letter.body());
      change.setBytes(7, link.closed());
      change.setObject(8, validUntil.atOffset(ZoneOffset.UTC));
      change.setObject(9, clock.instant().atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }

  /** Its invitation ended or gets another email. Nothing of it stays, also when it waits. */
  public static void remove(Connection connection, UUID invitation) throws SQLException {
    try (var change =
        connection.prepareStatement("DELETE FROM core.email WHERE invitation_id = ?")) {
      change.setObject(1, invitation);
      change.executeUpdate();
    }
  }
}
