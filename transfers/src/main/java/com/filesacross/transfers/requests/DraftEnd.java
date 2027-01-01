package com.filesacross.transfers.requests;

import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.UploadOwner;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Gives up the files of an Old Practice that the practice never received (AD-7). They end with what
 * they were sent for, and also when the Request is sent again: the next link can go to another
 * mailbox, and its reader must see nothing of what somebody else added.
 */
@ApplicationScoped
public class DraftEnd implements UploadOwner {

  private static final Logger LOG = Logger.getLogger(DraftEnd.class);

  private final IncomingFiles files;
  private final History history;

  public DraftEnd(IncomingFiles files, History history) {
    this.files = files;
    this.history = history;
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
    var given = 0;
    for (var delivery : DeliveryRows.of(connection, request)) {
      given += files.endAll(connection, delivery.id());
      // After the files, so that nothing that the scanner says meanwhile leaves a name behind.
      RefusedFiles.forget(connection, delivery.id());
    }
    DeliveryRows.deleteDraft(connection, request);
    record(connection, actor, request, given);
  }

  /**
   * Once the address was replaced, its link never opens again, so nobody can see any more why files
   * weren't accepted, and their names go. Not of what is sent: its checks still count there, and
   * {@link DeliveryWork} looks at the link when they end. The files themselves have their time.
   *
   * <p>The end of a link by its time doesn't do this yet. Story 5.3 brings that end, and must call
   * this then. The Request is held, or one of its files.
   */
  void forgetIfReplaced(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT 1 FROM transfers.request
            WHERE id = ? AND address_noted = 'REPLACED' AND status <> 'BEING_CHECKED'\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return;
        }
      }
    }
    for (var delivery : DeliveryRows.of(connection, request)) {
      // What a check says at this moment comes before this, or finds that it was replaced.
      IncomingFiles.hold(connection, delivery.id());
      RefusedFiles.forget(connection, delivery.id());
    }
  }

  @Override
  public void refused(Connection connection, UUID delivery) throws SQLException {
    var request = DeliveryRows.requestOf(connection, delivery);
    if (request.isPresent()) {
      forgetIfReplaced(connection, request.get());
    }
  }

  @Override
  public void gaveUp(Connection connection, UUID delivery, int files) throws SQLException {
    var request = DeliveryRows.requestOf(connection, delivery);
    if (request.isPresent()) {
      if (DeliveryRows.of(connection, request.get()).stream()
          .anyMatch(row -> row.id().equals(delivery) && !row.isDraft())) {
        // Somebody sent them and was told that they are being checked.
        LOG.errorf(
            "%d files of the delivery %s waited too long for their checks and were given up",
            files, delivery);
      }
      record(connection, Actor.JOB, request.get(), files);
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
