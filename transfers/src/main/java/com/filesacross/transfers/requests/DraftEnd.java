package com.filesacross.transfers.requests;

import com.filesacross.core.files.IncomingFiles;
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
   * Every file of this Request that the practice doesn't have, added or sent, and the draft. Never
   * one that was released. The Request and its practice are held, and it is safe to repeat.
   *
   * <p>{@link RequestLifecycle} calls this with each status that ends them. Whoever gives a Request
   * a new link without a change of its status must call it in the same transaction.
   */
  void end(Connection connection, Actor actor, UUID request) throws SQLException {
    var given = 0;
    for (var delivery : DeliveryRows.of(connection, request)) {
      given += files.endAll(connection, delivery.id());
    }
    DeliveryRows.deleteDraft(connection, request);
    record(connection, actor, request, given);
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
