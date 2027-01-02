package com.filesacross.core.invitations;

import com.filesacross.core.ids.Ids;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.UUID;

/**
 * Who said that we may email them about FilesAcross (D-26, open). Only a yes is kept, with the
 * words that it answered, the address and the time. Nothing reads it yet, and nothing is ever sent
 * for it: whoever builds the first such email brings the link to unsubscribe with it.
 */
public final class InvitationAnswers {

  /**
   * The question as the page shows it. Each change of its words is a new one here. A test compares
   * them with the page.
   */
  public enum Wording {
    FIRST("May we email you about FilesAcross?");

    private final String text;

    Wording(String text) {
      this.text = text;
    }

    public String text() {
      return text;
    }
  }

  private InvitationAnswers() {}

  /**
   * A second one for the same subject changes nothing.
   *
   * @param subject what it was asked after
   */
  public static void keep(
      Connection connection, UUID subject, Wording wording, String address, Instant now)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO core.invitation_answer (id, subject_id, wording, language, address, said_at)
            VALUES (?, ?, ?, 'en-AU', ?, ?) ON CONFLICT (subject_id) DO NOTHING\
            """)) {
      change.setObject(1, Ids.next(now));
      change.setObject(2, subject);
      change.setString(3, wording.text());
      change.setString(4, address.toLowerCase(Locale.ROOT));
      change.setObject(5, now.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
  }
}
