package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.SendingAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * The one answer to whether an Upload Link can be used now. It is asked again with every use: when
 * the link is opened, before a code is sent, when one is entered, and with everything that a visit
 * does. It says nothing about the Patient.
 *
 * <p>While somebody wants to replace the address, or nobody knows whether the Old Practice is there
 * twice, the link is {@link LinkState#ON_HOLD}, with the name of the practice. Nothing is stored
 * about that, and nothing that is open ends. So it goes on afterwards, unless the address was
 * replaced: then its mark is another one, and nothing of this link ever works again.
 *
 * @param practice who asks for the Record, as it was checked last. Null while the practice is
 *     suspended: then the page says only "on hold" (G-10)
 * @param address the confirmed one that the link went to. Only while {@link #works}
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

  /**
   * What is the same for every link of a practice. Whoever works through many of them reads it
   * once, while the practice is held.
   *
   * @param practice null when it was never checked, and then it can have no link that works
   */
  record Asking(PracticeState state, Practice practice) {
    static Asking of(Connection connection) throws SQLException {
      var state = PracticeStates.current(connection);
      var checked = Identities.standing(connection).lastChecked();
      return new Asking(
          state,
          checked == null
              ? null
              : new Practice(
                  checked.identity().name(), FormWords.grouped(checked.identity().phone())));
    }
  }

  /** Those in which the Old Practice still has something to do or to look at. */
  private static final Set<Status> OPEN =
      EnumSet.of(Status.SENT, Status.OPENED, Status.CANNOT_UPLOAD, Status.BEING_CHECKED);

  /**
   * Also for whoever only finishes, and for adding a missing file. What is new then, each action
   * must refuse by itself. {@link MissingFiles#allows} refuses the rest for the second one.
   */
  boolean works() {
    return state == LinkState.WORKS || state == LinkState.FINISHING || state == LinkState.ADDING;
  }

  /** What is left of a link that goes on after the Record arrived. */
  private static boolean isForMissingFiles(Link link, Status status) {
    return link.isForAdding() && status == Status.RECEIVED;
  }

  static LinkConditions of(Connection connection, Gate gate, Link link, Instant now)
      throws SQLException {
    return of(connection, gate, Asking.of(connection), link, now);
  }

  static LinkConditions of(Connection connection, Gate gate, Asking asking, Link link, Instant now)
      throws SQLException {
    var holder = new Caller.GrantHolder(link.id(), GrantPurpose.UPLOAD, asking.state(), false);
    if (gate.decide(holder, Action.OPEN_LINK) != Decision.ALLOWED) {
      return new LinkConditions(LinkState.ON_HOLD, null);
    }
    var practice = asking.practice();
    var request = Sent.of(connection, link.subject());
    // Before anything about this link, because it is so for every link that the Request ever had.
    // Which of the two it was isn't said, so nobody learns that the Patient changed their mind.
    if (request.reason() == ClosedReason.WITHDRAWN
        || request.reason() == ClosedReason.CLOSED_BY_STAFF
        // Nor that the Record arrived another way, and that is so for every earlier link too.
        || request.isArrived()) {
      return new LinkConditions(LinkState.STOPPED, practice);
    }
    // So for every link that it ever had, too.
    if (request.reason() == ClosedReason.EXPIRED) {
      return new LinkConditions(LinkState.EXPIRED, practice);
    }
    var isForMissingFiles = isForMissingFiles(link, request.status());
    if (link.isEnded() || !OPEN.contains(request.status()) && !isForMissingFiles) {
      return new LinkConditions(LinkState.ENDED, practice);
    }
    // By the clock alone. The job that closes the Request comes later, and changes nothing here.
    if (link.isTimeOver()
        && !Finishing.is(connection, link.subject(), request.status(), link, now)) {
      return new LinkConditions(LinkState.EXPIRED, practice);
    }
    // Both at once, so that a later confirmation never gets the visits of this one.
    var current = Addresses.now(connection, request.entry(), now);
    var basis = current.mark();
    if (basis == null || !basis.equals(request.mark())) {
      return new LinkConditions(LinkState.ENDED, practice);
    }
    return switch (current.address()) {
      case SendingAddress.Confirmed(var email) ->
          link.lockedAt() == null
              ? new LinkConditions(
                  link.isTimeOver()
                      ? LinkState.FINISHING
                      : isForMissingFiles ? LinkState.ADDING : LinkState.WORKS,
                  practice,
                  email,
                  basis)
              : new LinkConditions(LinkState.LOCKED, practice);
      case SendingAddress.None.POSSIBLE_DUPLICATE, SendingAddress.None.CHANGE_PROPOSED ->
          new LinkConditions(
              link.lockedAt() == null ? LinkState.ON_HOLD : LinkState.LOCKED, practice);
      case SendingAddress.None.NOT_CONFIRMED,
          SendingAddress.None.WAITS_FOR_SECOND_PERSON,
          SendingAddress.None.RETURNED,
          SendingAddress.None.COMPLAINT,
          // Nothing was ever sent to one of these two.
          SendingAddress.None.MERGED,
          SendingAddress.None.REJECTED ->
          new LinkConditions(LinkState.ENDED, practice);
    };
  }

  /** Whether nobody can open the newest link of a Request ever again. */
  static boolean isOver(
      Connection connection, Gate gate, UploadLinks links, UUID request, Instant now)
      throws SQLException {
    var newest = links.newest(connection, request);
    if (newest.isEmpty()) {
      return true;
    }
    return switch (of(connection, gate, newest.get(), now).state()) {
      case ENDED, STOPPED, EXPIRED -> true;
      case WORKS, LOCKED, ON_HOLD, FINISHING, ADDING -> false;
    };
  }

  /**
   * @param status null when only a later release knows it
   * @param mark of the address when it was sent
   * @param reason why it is closed, or null
   * @param isArrived whether it is Complete because its Record arrived another way
   */
  private record Sent(
      UUID entry, Status status, UUID mark, ClosedReason reason, boolean isArrived) {

    private static Sent of(Connection connection, UUID request) throws SQLException {
      try (var question =
          connection.prepareStatement(
              "SELECT r.entry_id, r.status, r.sent_mark, r.closed_reason, "
                  + RequestRows.IS_ARRIVED
                  + " FROM transfers.request r WHERE r.id = ?")) {
        question.setObject(1, request);
        try (var answer = question.executeQuery()) {
          return answer.next()
              ? new Sent(
                  answer.getObject(1, UUID.class),
                  Known.of(Status.class, answer.getString(2)),
                  answer.getObject(3, UUID.class),
                  Known.of(ClosedReason.class, answer.getString(4)),
                  answer.getBoolean(5))
              : new Sent(null, null, null, null, false);
        }
      }
    }
  }
}
