package com.filesacross.transfers.requests;

import com.filesacross.core.files.UploadOwner;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

/** Writes down that blocked files were deleted because their days were over. */
@ApplicationScoped
public class BlockedEnd implements UploadOwner {

  private final History history;
  private final Clock clock;

  public BlockedEnd(History history, Clock clock) {
    this.history = history;
    this.clock = clock;
  }

  @Override
  public void endedBlocked(Connection connection, UUID delivery, List<UUID> files)
      throws SQLException {
    var request = DeliveryRows.requestOf(connection, delivery);
    if (request.isPresent()) {
      BlockedRows.noteDeleted(connection, files, clock.instant());
      history.record(
          connection,
          HistoryEvent.BLOCKED_FILES_DELETED,
          Actor.JOB,
          request.get(),
          Detail.of(Detail.Name.FILES, files.size()));
    }
  }

  /** {@link DraftEnd} writes down what the practice never had. */
  @Override
  public void gaveUp(Connection connection, UUID delivery, int files) {}
}
