package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.SendingAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * The one answer to whether a Request can be sent, and where to (FR-9). Only what the gate asks of
 * the practice isn't in it. It is asked for the page, when somebody presses "Send", and last by
 * {@link RequestLifecycle} in the transaction that sends. Only that one counts, because it holds
 * the practice, the entry of the Directory, the pack and the Request, so nothing of this can
 * change.
 *
 * @param missing everything at once, the first reason first. Empty doesn't mean that anybody has
 *     signed: only the status says so
 * @param address of the Old Practice, or null when it has none that can be used
 */
record SendingConditions(Set<MissingForSending> missing, String address) {

  static SendingConditions of(Connection connection, SigningPack pack, UUID request, Instant now)
      throws SQLException {
    var missing = EnumSet.noneOf(MissingForSending.class);
    missing.addAll(pack.missing());
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.entry_id, r.send_by, r.status = 'READY_TO_SEND', EXISTS (
              SELECT FROM transfers.signed_recipient n
              WHERE (n.pack_id, n.entry_id) = (r.pack_id, r.entry_id))
            FROM transfers.request r WHERE r.id = ?\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        var sendBy = answer.getObject(2, OffsetDateTime.class);
        // Also before the job has closed it. What was sent before can be sent again later.
        if (answer.getBoolean(3) && sendBy != null && !now.isBefore(sendBy.toInstant())) {
          missing.add(MissingForSending.SIGNATURE_TOO_OLD);
        }
        if (!answer.getBoolean(4)) {
          missing.add(MissingForSending.NEW_SIGNATURE);
        }
        return switch (Addresses.of(connection, answer.getObject(1, UUID.class), now)) {
          case SendingAddress.Confirmed(var email) -> new SendingConditions(missing, email);
          case SendingAddress.None why -> {
            missing.add(MissingForSending.of(why));
            yield new SendingConditions(missing, null);
          }
        };
      }
    }
  }
}
