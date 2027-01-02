package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.UploadOwner;
import com.filesacross.core.files.Wanted;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * Gives up the files of an Old Practice that the practice never received (AD-7). They end with what
 * they were sent for, and also when the Request is sent again: the next link can go to another
 * mailbox, and its reader must see nothing of what somebody else added.
 */
@ApplicationScoped
public class DraftEnd implements UploadOwner {

  private static final Logger LOG = Logger.getLogger(DraftEnd.class);

  /** A sender who tries the same file many times doesn't fill the History. */
  static final Duration NOTED_AGAIN = Duration.ofHours(24);

  private final IncomingFiles files;
  private final UploadLinks links;
  private final History history;
  private final Clock clock;

  public DraftEnd(IncomingFiles files, UploadLinks links, History history, Clock clock) {
    this.files = files;
    this.links = links;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Every file of this Request that the practice doesn't have, added or sent, the draft, and why
   * files weren't accepted. Never one that was released. The Request and its practice are held, and
   * it is safe to repeat.
   *
   * <p>{@link RequestLifecycle} calls this with each status that ends them. Whoever gives a Request
   * a new link without a change of its status must call it in the same transaction.
   */
  void end(Connection connection, Actor actor, UUID request) throws SQLException {
    endFiles(connection, actor, request);
    DeliveryRows.deleteDraft(connection, request);
  }

  /**
   * The same for what was added to a Record that the practice has. Why it came back stays, so that
   * Staff hear why they never got what they perhaps waited for. {@link #end} deletes that, too.
   */
  void endAdded(Connection connection, Actor actor, UUID request) throws SQLException {
    endFiles(connection, actor, request);
    if (DeliveryRows.returned(connection, request).isEmpty()) {
      DeliveryRows.deleteDraft(connection, request);
    }
  }

  private void endFiles(Connection connection, Actor actor, UUID request) throws SQLException {
    var given = 0;
    for (var delivery : DeliveryRows.of(connection, request)) {
      given += files.endAll(connection, delivery.id());
      // After the files, so that nothing that the scanner says meanwhile leaves a name behind.
      RefusedFiles.forget(connection, delivery.id());
    }
    record(connection, actor, request, given);
  }

  /**
   * Once the address was replaced, its link never opens again, so nobody can see any more why files
   * weren't accepted, and their names go. Not of what is sent: its checks still count there, and
   * {@link DeliveryWork} looks at the link when they end. The files themselves have their time.
   *
   * <p>{@link #forgetIfOver} does the same when the time of the link is over. The Request is held,
   * or one of its files.
   */
  void forgetIfReplaced(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM transfers.request r
            WHERE r.id = ? AND r.address_noted = 'REPLACED' AND NOT %s\
            """
                .formatted(FilesStage.IS_CHECKED))) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return;
        }
      }
    }
    forgetAll(connection, request);
  }

  /**
   * The same once the time of the link is over and nobody can finish any more, which is so when the
   * last file of the draft goes. The Request itself is closed a little later, and then {@link #end}
   * does it in any case. While its practice is suspended it isn't closed, so {@link LinkDeadlines}
   * calls this then. The Request is held, or one of its files.
   */
  void forgetIfOver(Connection connection, UUID request) throws SQLException {
    var status = RequestRows.statusOf(connection, request);
    var link = links.newest(connection, request);
    if (FilesStage.of(connection, request) != FilesStage.CHECKING
        && link.isPresent()
        && link.get().isTimeOver()
        && !Finishing.is(connection, request, status, link.get(), clock.instant())) {
      forgetAll(connection, request);
    }
  }

  /** Nobody can see them any more. The Request is held, or one of its files. */
  void forgetAll(Connection connection, UUID request) throws SQLException {
    var released =
        ReleaseRows.rounds(connection, request).stream()
            .map(ReleaseRows.Round::delivery)
            .collect(Collectors.toSet());
    for (var delivery : DeliveryRows.of(connection, request)) {
      // What a check says at this moment comes before this, or finds that it was replaced. Nothing
      // is said any more about what the practice has, and "Right patient" can hold those files.
      if (!released.contains(delivery.id())) {
        IncomingFiles.hold(connection, delivery.id());
      }
      RefusedFiles.forget(connection, delivery.id());
    }
  }

  /** What was signed never changes, so nothing is held for it. Never whoever signed for them. */
  @Override
  public Optional<Wanted> wanted(Connection connection, UUID delivery) throws SQLException {
    var request = DeliveryRows.requestOf(connection, delivery);
    return request.isEmpty() ? Optional.empty() : PackRows.wanted(connection, request.get());
  }

  @Override
  public void refused(Connection connection, UUID delivery, RefusedWhy why) throws SQLException {
    var request = DeliveryRows.requestOf(connection, delivery);
    if (request.isPresent()) {
      if (why.isAboutAnother()
          && DeliveryRows.draft(connection, request.get()).filter(delivery::equals).isPresent()) {
        noteAboutAnother(connection, request.get(), why);
      }
      forgetIfReplaced(connection, request.get());
      forgetIfOver(connection, request.get());
    }
  }

  /**
   * Staff hear nothing else of what isn't sent yet. But here their own Request can be wrong. What
   * was sent is written down by {@link DeliveryWork}.
   */
  private void noteAboutAnother(Connection connection, UUID request, RefusedWhy why)
      throws SQLException {
    var now = clock.instant();
    var last =
        History.lastWith(connection, HistoryEvent.FILES_REFUSED, request, RefusedWhy.ABOUT_ANOTHER);
    if (last.isEmpty() || !now.isBefore(last.get().plus(NOTED_AGAIN))) {
      history.record(
          connection,
          HistoryEvent.FILES_REFUSED,
          Actor.JOB,
          request,
          Detail.of(Detail.Name.FILES, 1),
          Detail.of(Detail.Name.REASON, why));
    }
  }

  @Override
  public void gaveUp(Connection connection, UUID delivery, int files) throws SQLException {
    var request = DeliveryRows.requestOf(connection, delivery);
    if (request.isPresent()) {
      // Nobody went on with the files, so nobody needs the name of somebody else's.
      RefusedFiles.forgetNotTheirs(connection, delivery);
      if (DeliveryRows.of(connection, request.get()).stream()
          .anyMatch(row -> row.id().equals(delivery) && !row.isDraft())) {
        // Somebody sent them and was told that they are being checked.
        LOG.errorf(
            "%d files of the delivery %s waited too long for their checks and were given up",
            files, delivery);
      }
      record(connection, Actor.JOB, request.get(), files);
      forgetIfOver(connection, request.get());
    }
  }

  private void record(Connection connection, Actor actor, UUID request, int files)
      throws SQLException {
    if (files > 0) {
      history.record(
          connection,
          HistoryEvent.UNSENT_FILES_DELETED,
          actor,
          request,
          Detail.of(Detail.Name.FILES, files));
    }
  }
}
