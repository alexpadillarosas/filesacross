package com.filesacross.server.architecture.broken.server;

import com.filesacross.core.access.Grants;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.history.History;
import com.filesacross.transfers.requests.Disposal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Breaks AD-6 on purpose: the running server deletes nothing for good. */
public class BrokenDeletion {

  void forget(Connection connection, UUID one) throws SQLException {
    History.delete(connection, List.of(one));
    Grants.delete(connection, one);
    Outbox.delete(connection, List.of(one));
  }

  void begin(Disposal disposal) {}
}
