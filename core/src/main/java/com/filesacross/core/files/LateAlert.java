package com.filesacross.core.files;

import com.filesacross.core.email.Field;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.ids.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Tells the Super Admin that files wait: one email for each problem and day, and not one for each
 * file. It says how many, and nothing about whose they are.
 */
@ApplicationScoped
public class LateAlert {

  private static final Logger LOG = Logger.getLogger(LateAlert.class);

  /** Whoever gets it later learns nothing: there is another one after a day. */
  private static final Duration NEWS = Duration.ofDays(1);

  /** What files can wait for too long. The names are stored. */
  enum Kind {
    SCAN_LATE(
        "1 file that an Old Practice uploaded waits for the virus scanner, which gives no result."
            + " Until it is checked, nobody can open it. FilesAcross asks again by itself, but not"
            + " without an end.",
        "%d files that Old Practices uploaded wait for the virus scanner, which gives no result."
            + " Until they are checked, nobody can open them. FilesAcross asks again by itself, but"
            + " not without an end."),
    CHECK_LATE(
        "1 file that an Old Practice uploaded waits for our own check of its contents, which gives"
            + " no answer. Until it is checked, nobody can open it. FilesAcross tries again by"
            + " itself, but not without an end.",
        "%d files that Old Practices uploaded wait for our own check of their contents, which gives"
            + " no answer. Until they are checked, nobody can open them. FilesAcross tries again by"
            + " itself, but not without an end."),
    REMOVAL_LATE(
        "1 file that an Old Practice uploaded should have been deleted more than a day ago, and is"
            + " still there. Nobody can open it. FilesAcross tries again by itself.",
        "%d files that Old Practices uploaded should have been deleted more than a day ago, and are"
            + " still there. Nobody can open them. FilesAcross tries again by itself.");

    private final String one;
    private final String many;

    Kind(String one, String many) {
      this.one = one;
      this.many = many;
    }

    private String words(long count) {
      return count == 1 ? one : many.formatted(count);
    }
  }

  private final Outbox outbox;
  private final Clock clock;

  public LateAlert(Outbox outbox, Clock clock) {
    this.outbox = outbox;
    this.clock = clock;
  }

  /** In a transaction of the platform. Nothing happens when there was one in the last day. */
  void send(Connection connection, Kind kind, long count) throws SQLException {
    var now = clock.instant();
    var id = Ids.next(now);
    if (!isDue(connection, kind, id, now)) {
      return;
    }
    // Also for when the email never arrives.
    LOG.errorf("%d files wait too long: %s", count, kind);
    outbox.addWithoutAddress(
        connection,
        Subject.lateFiles(id),
        Wordings.letter(
            connection, Template.SCANS_LATE, Map.of(Field.LATE_FILES, kind.words(count))),
        now.plus(NEWS));
  }

  private static boolean isDue(Connection connection, Kind kind, UUID id, Instant now)
      throws SQLException {
    try (var question = connection.prepareStatement("SELECT core.note_scan_alert(?, ?, ?)")) {
      question.setString(1, kind.name());
      question.setObject(2, id);
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }
}
