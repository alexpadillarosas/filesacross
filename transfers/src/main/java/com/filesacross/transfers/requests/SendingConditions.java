package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.SendingAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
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
 * @param mark stands for the confirmation of that address, or null
 * @param confirmedOn the day of it, or null
 */
record SendingConditions(
    Set<MissingForSending> missing, String address, UUID mark, LocalDate confirmedOn) {

  /**
   * Whether it was sent to exactly this confirmation of the address, and the Old Practice still has
   * something to do. Then nobody can send it again. That is D-15, open, and D-86: also when the
   * last email never arrived. The text of the address says nothing about it, because it is the same
   * one after somebody confirmed it again.
   *
   * @param sentMark of the address when it was sent the last time, or null
   */
  boolean isDone(Status status, UUID sentMark) {
    return status.isWaitingForAnswer() && address != null && mark.equals(sentMark);
  }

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
        var current = Addresses.now(connection, answer.getObject(1, UUID.class), now);
        return switch (current.address()) {
          case SendingAddress.Confirmed(var email) ->
              new SendingConditions(missing, email, current.mark(), current.confirmedOn());
          case SendingAddress.None why -> {
            missing.add(MissingForSending.of(why));
            yield new SendingConditions(missing, null, null, null);
          }
        };
      }
    }
  }
}
