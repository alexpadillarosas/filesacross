package com.filesacross.transfers.requests;

import static com.filesacross.transfers.requests.ClosedReason.CLOSED_BY_STAFF;
import static com.filesacross.transfers.requests.ClosedReason.EXPIRED;
import static com.filesacross.transfers.requests.ClosedReason.NOT_OUR_PATIENT;
import static com.filesacross.transfers.requests.ClosedReason.NOT_SENT_IN_TIME;
import static com.filesacross.transfers.requests.ClosedReason.NOT_SIGNED;
import static com.filesacross.transfers.requests.ClosedReason.WITHDRAWN;
import static com.filesacross.transfers.requests.Status.BEING_CHECKED;
import static com.filesacross.transfers.requests.Status.CANNOT_UPLOAD;
import static com.filesacross.transfers.requests.Status.CLOSED;
import static com.filesacross.transfers.requests.Status.COMPLETE;
import static com.filesacross.transfers.requests.Status.NEW_FROM_WEBSITE;
import static com.filesacross.transfers.requests.Status.NOT_COLLECTED;
import static com.filesacross.transfers.requests.Status.OPENED;
import static com.filesacross.transfers.requests.Status.READY_TO_SEND;
import static com.filesacross.transfers.requests.Status.RECEIVED;
import static com.filesacross.transfers.requests.Status.REFUSED;
import static com.filesacross.transfers.requests.Status.SENT;
import static com.filesacross.transfers.requests.Status.WAITING_FOR_SIGNATURE;

import java.util.List;
import java.util.Set;

/**
 * The status table of the product requirements, as data (AD-5). Whatever isn't here is refused. The
 * database has the same rows in {@code transfers.allows_status}, and a test compares the two.
 */
public final class StatusTable {

  /**
   * @param from null for a new Request
   * @param reasons for closing it, or for which it was closed. Empty when neither is the case
   */
  public record Change(Status from, Status to, Set<ClosedReason> reasons) {}

  /** What can happen next. */
  public static final List<Change> ALL =
      List.of(
          to(null, WAITING_FOR_SIGNATURE),
          to(null, NEW_FROM_WEBSITE),
          to(WAITING_FOR_SIGNATURE, READY_TO_SEND),
          to(WAITING_FOR_SIGNATURE, COMPLETE),
          to(WAITING_FOR_SIGNATURE, CLOSED, WITHDRAWN, CLOSED_BY_STAFF, NOT_SIGNED),
          to(NEW_FROM_WEBSITE, READY_TO_SEND),
          to(NEW_FROM_WEBSITE, COMPLETE),
          to(NEW_FROM_WEBSITE, CLOSED, WITHDRAWN, CLOSED_BY_STAFF, NOT_OUR_PATIENT),
          to(READY_TO_SEND, SENT),
          to(READY_TO_SEND, COMPLETE),
          to(READY_TO_SEND, CLOSED, WITHDRAWN, CLOSED_BY_STAFF, NOT_SENT_IN_TIME),
          // Sent again, after a change of the email address.
          to(SENT, SENT),
          to(SENT, OPENED),
          to(SENT, COMPLETE),
          to(SENT, CLOSED, WITHDRAWN, CLOSED_BY_STAFF, EXPIRED),
          to(OPENED, SENT),
          to(OPENED, CANNOT_UPLOAD),
          to(OPENED, REFUSED),
          to(OPENED, BEING_CHECKED),
          to(OPENED, COMPLETE),
          to(OPENED, CLOSED, WITHDRAWN, CLOSED_BY_STAFF, EXPIRED),
          to(CANNOT_UPLOAD, SENT),
          to(CANNOT_UPLOAD, OPENED),
          to(CANNOT_UPLOAD, BEING_CHECKED),
          to(CANNOT_UPLOAD, COMPLETE),
          to(CANNOT_UPLOAD, CLOSED, WITHDRAWN, CLOSED_BY_STAFF, EXPIRED),
          to(REFUSED, SENT),
          to(REFUSED, COMPLETE),
          to(REFUSED, CLOSED, WITHDRAWN, CLOSED_BY_STAFF),
          to(BEING_CHECKED, SENT),
          to(BEING_CHECKED, OPENED),
          to(BEING_CHECKED, RECEIVED),
          to(BEING_CHECKED, COMPLETE),
          to(BEING_CHECKED, CLOSED, WITHDRAWN, CLOSED_BY_STAFF),
          // The Old Practice added files.
          to(RECEIVED, RECEIVED),
          to(RECEIVED, SENT),
          to(RECEIVED, NOT_COLLECTED),
          to(RECEIVED, COMPLETE),
          to(NOT_COLLECTED, SENT),
          to(NOT_COLLECTED, CLOSED, CLOSED_BY_STAFF),
          to(COMPLETE, SENT),
          // Opened again, never straight to Sent.
          to(CLOSED, WAITING_FOR_SIGNATURE, CLOSED_BY_STAFF),
          to(CLOSED, NEW_FROM_WEBSITE, CLOSED_BY_STAFF),
          to(CLOSED, READY_TO_SEND, CLOSED_BY_STAFF, EXPIRED));

  private StatusTable() {}

  private static Change to(Status from, Status to, ClosedReason... reasons) {
    return new Change(from, to, Set.of(reasons));
  }

  /**
   * @param from null for a new Request
   * @param reason for closing it, or for which it was closed. Null when neither is the case
   */
  public static boolean allows(Status from, Status to, ClosedReason reason) {
    return ALL.stream()
        .anyMatch(change ->
            change.from() == from
                && change.to() == to
                && (reason == null
                    ? change.reasons().isEmpty()
                    : change.reasons().contains(reason)));
  }
}
