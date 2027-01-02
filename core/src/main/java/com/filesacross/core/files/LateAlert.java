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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Tells the Super Admin that files wait or that something is wrong with them: one email for each
 * problem and day, and not one for each file. It says how many, and nothing about whose they are.
 */
@ApplicationScoped
public class LateAlert {

  private static final Logger LOG = Logger.getLogger(LateAlert.class);

  /** Whoever gets it later learns nothing: there is another one after a day. */
  static final Duration NEWS = Duration.ofDays(1);

  /** Of what is told only once. */
  private static final Duration ONCE = Duration.ofDays(7);

  /**
   * What happened to one file, and not that some wait. Each is written down where it happens, with
   * {@link #note}, and told once.
   */
  static final List<Kind> OF_ONE_FILE =
      List.of(Kind.FILE_EXCHANGED, Kind.VIRUS_AFTER_RELEASE, Kind.RECORD_MISSING);

  /** What can go wrong with files. The names are stored. */
  public enum Kind {
    SCAN_LATE(
        "1 uploaded file waits for the virus scanner, which gives no result."
            + " Until it is checked, nobody can open it. FilesAcross asks again by itself, but not"
            + " without an end.",
        "%d uploaded files wait for the virus scanner, which gives no result."
            + " Until they are checked, nobody can open them. FilesAcross asks again by itself, but"
            + " not without an end."),
    CHECK_LATE(
        "1 uploaded file waits for our own check of its contents, which gives"
            + " no answer. Until it is checked, nobody can open it. FilesAcross tries again by"
            + " itself, but not without an end.",
        "%d uploaded files wait for our own check of their contents, which gives"
            + " no answer. Until they are checked, nobody can open them. FilesAcross tries again by"
            + " itself, but not without an end."),
    REMOVAL_LATE(
        "1 uploaded file should have been deleted more than a day ago, and is"
            + " still there. Nobody can open it. FilesAcross tries again by itself.",
        "%d uploaded files should have been deleted more than a day ago, and are"
            + " still there. Nobody can open them. FilesAcross tries again by itself."),
    RELEASE_LATE(
        "1 set of files that an Old Practice sent passed every check, and has waited for more than an"
            + " hour to be stored for the New Practice. Until then, nobody can open it. FilesAcross"
            + " tries again by itself, but not without an end.",
        "%d sets of files that Old Practices sent passed every check, and have waited for more than"
            + " an hour to be stored for the New Practices. Until then, nobody can open them."
            + " FilesAcross tries again by itself, but not without an end."),
    COPY_REMOVAL_LATE(
        "1 set of files that an Old Practice sent was copied for the New Practice, and then it could"
            + " not be released, for example because the request was withdrawn. The copies should"
            + " have been deleted more than an hour ago, and are still there. Nobody can open them."
            + " FilesAcross tries again by itself.",
        "%d sets of files that Old Practices sent were copied for the New Practices, and then they"
            + " could not be released, for example because a request was withdrawn. The copies"
            + " should have been deleted more than an hour ago, and are still there. Nobody can open"
            + " them. FilesAcross tries again by itself."),
    FILE_EXCHANGED(
        "1 file that passed every check was not the same any more when it should have been stored for"
            + " the New Practice. It was refused, and the Old Practice was asked to send it again."
            + " This must never happen, so please look at who can write to the store.",
        "%d files that passed every check were not the same any more when they should have been"
            + " stored for the New Practice. They were refused, and the Old Practice was asked to"
            + " send them again. This must never happen, so please look at who can write to the"
            + " store."),
    VIRUS_AFTER_RELEASE(
        "The virus scanner now says that 1 file has a virus that it passed before. A New Practice"
            + " already has this file. FilesAcross doesn't delete it by itself. The log of the"
            + " server has the ID of the file and of the practice.",
        "The virus scanner now says that %d files have a virus that it passed before. New Practices"
            + " already have these files. FilesAcross doesn't delete them by itself. The log of the"
            + " server has the ID of each file and of its practice."),
    RECORD_MISSING(
        "1 file that a New Practice received was not in the store of received files any more."
            + " FilesAcross copies it there again from the file that the Old Practice sent, and"
            + " keeps that one until the copy is there. This must never happen, so please look at"
            + " the log of the server. Don't wait: the store deletes what an Old Practice sent 14 days"
            + " after it arrived.",
        "%d files that New Practices received were not in the store of received files any more."
            + " FilesAcross copies them there again from the files that the Old Practices sent, and"
            + " keeps those until the copies are there. This must never happen, so please look at"
            + " the log of the server. Don't wait: the store deletes what an Old Practice sent 14 days"
            + " after it arrived."),
    END_LATE(
        "1 file that a New Practice received should have been deleted more than a day ago, because"
            + " nobody confirmed it in time. It is still there, and the practice can still download"
            + " it. FilesAcross tries again by itself. The log of the server says why it failed.",
        "%d files that New Practices received should have been deleted more than a day ago, because"
            + " nobody confirmed them in time. They are still there, and the practices can still"
            + " download them. FilesAcross tries again by itself. The log of the server says why it"
            + " failed."),
    LOCK_LATE(
        "1 file that a New Practice blocked, because it may belong to another patient, should have"
            + " been moved to the store of blocked files at once, and is not there yet. Nobody gets a"
            + " new link to it. FilesAcross tries again by itself. The log of the server says why it"
            + " failed.",
        "%d files that New Practices blocked, because they may belong to other patients, should have"
            + " been moved to the store of blocked files at once, and are not there yet. Nobody gets"
            + " a new link to them. FilesAcross tries again by itself. The log of the server says why"
            + " it failed.");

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
  public void send(Connection connection, Kind kind, long count) throws SQLException {
    var now = clock.instant();
    var id = Ids.next(now);
    if (!isDue(connection, kind, id, now)) {
      return;
    }
    add(connection, kind, count, id, now.plus(NEWS));
  }

  /** In the transaction in which it happens, so that it is told even after a crash. */
  static void note(Connection connection, Kind kind, UUID file) throws SQLException {
    try (var question = connection.prepareStatement("SELECT core.note_file_alert(?, ?)")) {
      question.setObject(1, file);
      question.setString(2, kind.name());
      question.executeQuery().close();
    }
  }

  /**
   * In a transaction of the platform: everything of this kind that was noted and not told. What is
   * noted less than a day after an email about the same waits for the next one.
   */
  void tell(Connection connection, Kind kind) throws SQLException {
    var now = clock.instant();
    var id = Ids.next(now);
    long count;
    try (var question = connection.prepareStatement("SELECT core.tell_file_alerts(?, ?, ?)")) {
      question.setString(1, kind.name());
      question.setObject(2, id);
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        count = answer.getLong(1);
      }
    }
    if (count > 0) {
      add(connection, kind, count, id, now.plus(ONCE));
    }
  }

  private void add(Connection connection, Kind kind, long count, UUID id, Instant until)
      throws SQLException {
    // Also for when the email never arrives.
    LOG.errorf("The Super Admin must look at files: %s, %d", kind, count);
    outbox.addWithoutAddress(
        connection,
        Subject.lateFiles(id),
        Wordings.letter(
            connection, Template.SCANS_LATE, Map.of(Field.LATE_FILES, kind.words(count))),
        until);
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
