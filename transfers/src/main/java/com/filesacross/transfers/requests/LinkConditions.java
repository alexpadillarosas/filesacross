package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.SendingAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * The one answer to whether an Upload Link can be used now. It is asked again with every use: when
 * the link is opened, before a code is sent, when one is entered, and with everything that a visit
 * does. It says nothing about the Patient.
 *
 * <p>The hold of a Request (Story 3.9) and a Frozen one belong here too: as {@link
 * LinkState#ON_HOLD}, with the name of the practice.
 *
 * @param practice who asks for the Record, as it was checked last. Null while the practice is
 *     suspended: then the page says only "on hold" (G-10)
 * @param address the confirmed one that the link went to. Only while the link works
 * @param basis stands for that confirmation, and only what was opened with the same one counts
 */
record LinkConditions(LinkState state, Practice practice, String address, UUID basis) {

  private LinkConditions(LinkState state, Practice practice) {
    this(state, practice, null, null);
  }

  /**
   * @param phone as people write it
   */
  record Practice(String name, String phone) {}

  /** Those in which the Old Practice still has something to do or to look at. */
  private static final Set<Status> OPEN =
      EnumSet.of(Status.SENT, Status.OPENED, Status.CANNOT_UPLOAD, Status.BEING_CHECKED);

  boolean works() {
    return state == LinkState.WORKS;
  }

  static LinkConditions of(Connection connection, Gate gate, Link link) throws SQLException {
    var state = PracticeStates.current(connection);
    var holder = new Caller.GrantHolder(link.id(), GrantPurpose.UPLOAD, state, false);
    if (gate.decide(holder, Action.OPEN_LINK) != Decision.ALLOWED) {
      return new LinkConditions(LinkState.ON_HOLD, null);
    }
    var identity = Identities.standing(connection).lastChecked().identity();
    var practice = new Practice(identity.name(), FormWords.grouped(identity.phone()));
    var request = Sent.of(connection, link.subject());
    // Before anything about this link, because it is so for every link that the Request ever had.
    // Which of the two it was isn't said, so nobody learns that the Patient changed their mind.
    if (request.reason() == ClosedReason.WITHDRAWN
        || request.reason() == ClosedReason.CLOSED_BY_STAFF) {
      return new LinkConditions(LinkState.STOPPED, practice);
    }
    if (link.isOver() || !OPEN.contains(request.status())) {
      return new LinkConditions(LinkState.ENDED, practice);
    }
    // First, so that a later confirmation never gets the visits of this one.
    var basis = Addresses.markOf(connection, request.entry());
    return switch (Addresses.of(connection, request.entry())) {
      case SendingAddress.Confirmed(var now) when now.equals(request.to()) ->
          link.lockedAt() == null
              ? new LinkConditions(LinkState.WORKS, practice, now, basis)
              : new LinkConditions(LinkState.LOCKED, practice);
      case SendingAddress.None.POSSIBLE_DUPLICATE ->
          new LinkConditions(
              link.lockedAt() == null ? LinkState.ON_HOLD : LinkState.LOCKED, practice);
      default -> new LinkConditions(LinkState.ENDED, practice);
    };
  }

  /**
   * @param status null when only a later release knows it
   * @param reason why it is closed, or null
   */
  private record Sent(UUID entry, Status status, String to, ClosedReason reason) {

    private static Sent of(Connection connection, UUID request) throws SQLException {
      try (var question =
          connection.prepareStatement(
              "SELECT entry_id, status, sent_to, closed_reason FROM transfers.request WHERE id = ?")) {
        question.setObject(1, request);
        try (var answer = question.executeQuery()) {
          return answer.next()
              ? new Sent(
                  answer.getObject(1, UUID.class),
                  Known.of(Status.class, answer.getString(2)),
                  answer.getString(3),
                  Known.of(ClosedReason.class, answer.getString(4)))
              : new Sent(null, null, null, null);
        }
      }
    }
  }
}
