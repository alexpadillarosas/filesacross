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

  /**
   * What was sent isn't sent any more, and only the Old Practice can do something about it.
   *
   * @param isTimeOver whether its link doesn't open any more, so that it can only phone. Nothing
   *     else can arrive then, so this is the last email, and no number of earlier ones counts
   */
  void tellReturn(Connection connection, UUID request, ReturnedWhy why, boolean isTimeOver)
      throws SQLException {
    if (isTimeOver && isOfJob(why)) {
      RequestEmails.addWithoutLink(
          connection, outbox, Subject.goneFiles(request), Template.FILES_GONE, request, until());
      return;
    }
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

  /**
   * Whatever waits says something that isn't so any more. Only that files are gone stays true when
   * the time of the Request is over, and nothing else says it.
   *
   * @param closing why the Request is closed by this, or null
   */
  void removeWaiting(Connection connection, UUID request, ClosedReason closing)
      throws SQLException {
    if (closing != ClosedReason.EXPIRED) {
      outbox.removeWaiting(connection, Subject.goneFiles(request));
    }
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
  public String wordsOf(Field field) {
    return field == Field.ARRIVED_BEFORE ? RequestEmails.arrivedBefore() : "";
  }

  @Override
  public boolean isFor(Template template) {
    return switch (template) {
      case FILES_NEED_ANSWER,
          FILES_NOT_ACCEPTED,
          FILES_DELETED,
          FILES_GONE,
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
    if (email.template() != Template.FILES_GONE
        && LinkConditions.isOver(connection, gate, links, request, clock.instant())) {
      // The others say that the link of the Request is the way to go on.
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
          canSendAgain(connection, request, status)
              && isReturned(connection, request, ReturnedWhy.ALL_REFUSED);
      case FILES_DELETED ->
          canSendAgain(connection, request, status)
              && (isReturned(connection, request, ReturnedWhy.NO_ANSWER)
                  || isReturned(connection, request, ReturnedWhy.NOT_CHECKED));
      case FILES_GONE -> isGone(connection, request, status);
      default -> {
        var sent = DeliveryRows.sent(connection, request);
        if (FilesStage.of(connection, request) != FilesStage.CHECKING || sent.isEmpty()) {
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

  /** Also a missing file that was added after the Record arrived. */
  private static boolean canSendAgain(Connection connection, UUID request, Status status)
      throws SQLException {
    return status == Status.OPENED
        || status == Status.RECEIVED && FilesStage.of(connection, request) == FilesStage.OPEN;
  }

  /**
   * Until somebody sends it again or ends it in another way, which says something else and removes
   * this one. Closing deletes the draft that came back, so then only the reason is left to ask.
   */
  private boolean isGone(Connection connection, UUID request, Status status) throws SQLException {
    return switch (status) {
      case OPENED ->
          links.newest(connection, request).filter(UploadLinks.Link::isTimeOver).isPresent()
              && DeliveryRows.returned(connection, request)
                  .filter(returned -> isOfJob(returned.why()))
                  .isPresent();
      case CLOSED -> RequestRows.closedReasonOf(connection, request) == ClosedReason.EXPIRED;
      // A missing file that was added in time and ended later. The link ends with it.
      case RECEIVED ->
          links
              .newest(connection, request)
              .filter(link -> link.isForAdding() && link.isTimeOver())
              .isPresent();
      case null, default -> false;
    };
  }

  /** Not what the Old Practice did itself. Whoever did it knows. */
  private static boolean isOfJob(ReturnedWhy why) {
    return why != ReturnedWhy.REPLACING && !why.isBySender();
  }

  /**
   * The same for files that were sent and came back.
   *
   * @param subject of the email while the link works. After its time, another one says it
   */
  static EndNotices.Told toldOfReturn(
      Connection connection, UUID request, Subject subject, Instant since) throws SQLException {
    var gone = Outbox.stateOf(connection, Subject.goneFiles(request), since);
    return gone.isPresent() ? EndNotices.toldOf(gone.get()) : toldOf(connection, subject, since);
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
