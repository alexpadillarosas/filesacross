package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.gate.Gate;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The emails about files that an Old Practice sent and that can't go on by themselves (FR-17). They
 * say which Request it is, and nothing about the files. Those to the Old Practice go where the
 * Request went, and only while that is still its confirmed address.
 *
 * <p>Each one is about how things are now, so every change of the status ends all that wait, and
 * each is asked again before it leaves. When one of them comes back, that stops no address: only
 * the email with the Request itself does, and the database accepts nothing else.
 */
@ApplicationScoped
public class FileNotices implements ModuleEmails {

  /**
   * To the Old Practice for one Request within 24 hours: so many that ask something, and so many of
   * all the others. Whoever sends refused files again and again would otherwise get one each time,
   * in the name of the practice. The page still says everything, and Staff see that no email left.
   */
  static final int MOST_A_DAY = 5;

  private static final Duration DAY = Duration.ofDays(1);

  private final Outbox outbox;
  private final UploadLinks links;
  private final Gate gate;
  private final Clock clock;

  public FileNotices(Outbox outbox, UploadLinks links, Gate gate, Clock clock) {
    this.outbox = outbox;
    this.links = links;
    this.gate = gate;
    this.clock = clock;
  }

  /** Some weren't accepted, or somebody must say whose they are, and nobody has answered. */
  void ask(Connection connection, UUID request) throws SQLException {
    // One that still waits would say the same.
    endQuestion(connection, request);
    tellSender(connection, Subject.filesToAnswer(request), Template.FILES_NEED_ANSWER, request);
  }

  /** Nothing is asked any more. */
  void endQuestion(Connection connection, UUID request) throws SQLException {
    outbox.removeWaiting(connection, Subject.filesToAnswer(request));
  }

  /**
   * The checks take long.
   *
   * @param isAsked whether the Old Practice must answer something. Then it doesn't read that it
   *     needn't do anything, and only the practice hears of it
   */
  void tellDelay(Connection connection, UUID request, boolean isAsked) throws SQLException {
    if (!isAsked) {
      tellSender(connection, Subject.delayedCheck(request), Template.CHECK_DELAYED, request);
    }
    outbox.addWithoutAddress(
        connection,
        Subject.delayedCheckForPractice(request),
        Wordings.letter(
            connection,
            Template.CHECK_DELAYED_FOR_PRACTICE,
            Map.of(Field.REFERENCE, RequestRows.referenceOf(connection, request)),
            RequestEmails.WORDS),
        until());
  }

  /** What was sent isn't sent any more, and only the Old Practice can do something about it. */
  void tellReturn(Connection connection, UUID request, ReturnedWhy why) throws SQLException {
    switch (why) {
      case REPLACING, NOT_THEIRS, CANCELLED -> {
        // Whoever did it knows.
      }
      case ALL_REFUSED ->
          tellSender(
              connection, Subject.refusedFiles(request), Template.FILES_NOT_ACCEPTED, request);
      case NO_ANSWER, NOT_CHECKED ->
          tellSender(connection, Subject.deletedFiles(request), Template.FILES_DELETED, request);
    }
  }

  private void tellSender(Connection connection, Subject subject, Template template, UUID request)
      throws SQLException {
    var alike =
        template == Template.FILES_NEED_ANSWER
            ? List.of(subject)
            : List.of(
                Subject.refusedFiles(request),
                Subject.deletedFiles(request),
                Subject.delayedCheck(request));
    if (Outbox.countSince(connection, alike, clock.instant().minus(DAY)) >= MOST_A_DAY) {
      return;
    }
    RequestEmails.addWithoutLink(connection, outbox, subject, template, request, until());
  }

  /** As long as any file can stay. Before that, what it is about has ended or was said again. */
  private Instant until() {
    return clock.instant().plus(IncomingFiles.LONGEST_KEPT);
  }

  /** Whatever waits says something that isn't so any more. */
  void removeWaiting(Connection connection, UUID request) throws SQLException {
    for (var subject :
        List.of(
            Subject.filesToAnswer(request),
            Subject.refusedFiles(request),
            Subject.deletedFiles(request),
            Subject.delayedCheck(request),
            Subject.delayedCheckForPractice(request))) {
      outbox.removeWaiting(connection, subject);
    }
  }

  @Override
  public Letter.Words words() {
    return RequestEmails.WORDS;
  }

  @Override
  public boolean isFor(Template template) {
    return switch (template) {
      case FILES_NEED_ANSWER,
          FILES_NOT_ACCEPTED,
          FILES_DELETED,
          CHECK_DELAYED,
          CHECK_DELAYED_FOR_PRACTICE ->
          true;
      default -> false;
    };
  }

  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    var request = email.subject();
    if (!isStillSo(connection, email.template(), request)) {
      return Validity.NO;
    }
    if (email.template() == Template.CHECK_DELAYED_FOR_PRACTICE) {
      // Also while the address of the Old Practice is on hold: the practice can always read it.
      return Validity.YES;
    }
    if (LinkConditions.isOver(connection, gate, links, request, clock.instant())) {
      // It says that the link of the Request is the way to go on.
      return Validity.NO;
    }
    var mark = RequestRows.markOf(connection, request);
    return mark == null || !recipient.equals(RequestRows.sentToOf(connection, request))
        ? Validity.NO
        : RequestEmails.stateOf(
            connection,
            RequestRows.entryOf(connection, request).orElseThrow(),
            mark,
            clock.instant());
  }

  private boolean isStillSo(Connection connection, Template template, UUID request)
      throws SQLException {
    var status = RequestRows.statusOf(connection, request);
    return switch (template) {
      case FILES_NOT_ACCEPTED ->
          status == Status.OPENED && isReturned(connection, request, ReturnedWhy.ALL_REFUSED);
      case FILES_DELETED ->
          status == Status.OPENED
              && (isReturned(connection, request, ReturnedWhy.NO_ANSWER)
                  || isReturned(connection, request, ReturnedWhy.NOT_CHECKED));
      default -> {
        var sent = DeliveryRows.sent(connection, request);
        if (status != Status.BEING_CHECKED || sent.isEmpty()) {
          yield false;
        }
        var progress = DeliveryProgress.of(connection, request, sent.get(), clock.instant());
        yield switch (template) {
          case FILES_NEED_ANSWER -> progress.hasQuestion();
          // It says that there is nothing to do.
          case CHECK_DELAYED -> progress.files().checking() > 0 && !progress.hasQuestion();
          default -> progress.files().checking() > 0;
        };
      }
    };
  }

  /**
   * Whether the Old Practice heard of what the page of the Request says. An email about an earlier
   * time that something was sent doesn't count, also when it said the same.
   *
   * @param since when this was so for the first time
   */
  static EndNotices.Told toldOf(Connection connection, Subject subject, Instant since)
      throws SQLException {
    return Outbox.stateOf(connection, subject, since)
        .map(EndNotices::toldOf)
        .orElse(EndNotices.Told.NOT_TOLD);
  }

  private static boolean isReturned(Connection connection, UUID request, ReturnedWhy why)
      throws SQLException {
    return DeliveryRows.returned(connection, request)
        .filter(returned -> returned.why() == why)
        .isPresent();
  }

  /** The page of the Request says whether the Old Practice was told. */
  @Override
  public void neverLeft(Connection connection, Sent email) {}

  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind) {}
}
