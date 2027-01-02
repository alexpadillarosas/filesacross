package com.filesacross.transfers.requests;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * The one rule about whether a closed Request can be opened again, and to where (FR-23). The page,
 * the button and {@link RequestLifecycle} all ask it. It changes nothing.
 *
 * <p>What is still missing for sending it stops nothing here, because "Send" asks for that. The
 * last day for sending stays the one that was stored when it was signed, also when the setting
 * changed while it was closed: a change "also for what is open" is only for what is open then.
 */
sealed interface Reopening {

  /**
   * @param to the last status that it had before it was sent
   * @param until from when on its signature is too old for sending it. When nobody has signed it,
   *     when it is deleted, or null while it isn't closed
   */
  record Possible(Status to, Instant until) implements Reopening {}

  /**
   * @param until from when on its signature was too old, for {@link NotReopened#SIGNATURE_TOO_OLD}.
   *     For every other one, when it is deleted, or null when that isn't known
   * @param other only for {@link NotReopened#NEWER_REQUEST}
   */
  record Refused(NotReopened why, Instant until, Other other) implements Reopening {}

  /** The Request that goes to the same Old Practice. */
  record Other(UUID id, String reference) {}

  /**
   * The day on which an unsigned one is deleted is only named. Until that has really happened, it
   * can be opened.
   *
   * @return nothing unless it is closed
   */
  static Optional<Reopening> of(Connection connection, UUID request, Instant now)
      throws SQLException {
    return of(connection, request, now, false);
  }

  /**
   * The answer for one that isn't closed, if Staff close it now. So what they read before that is
   * what happens then.
   *
   * @return nothing when it is closed
   */
  static Optional<Reopening> afterClosing(Connection connection, UUID request, Instant now)
      throws SQLException {
    return of(connection, request, now, true);
  }

  private static Optional<Reopening> of(
      Connection connection, UUID request, Instant now, boolean isOpen) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.pack_id,
              CASE WHEN r.status = 'CLOSED' THEN r.closed_reason ELSE 'CLOSED_BY_STAFF' END,
              r.only_waited, p.signed_at IS NOT NULL OR f.request_id IS NOT NULL, r.send_by, r.delete_at,
              EXISTS (SELECT FROM transfers.signed_recipient n
                WHERE (n.pack_id, n.entry_id) = (r.pack_id, coalesce(r.named_as, r.entry_id)))
                OR f.request_id IS NOT NULL
            FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
              LEFT JOIN transfers.paper_form f ON f.request_id = r.id
            WHERE r.id = ? AND (r.status <> 'CLOSED') = ?\
            """)) {
      question.setObject(1, request);
      question.setBoolean(2, isOpen);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(of(connection, request, answer, now)) : Optional.empty();
      }
    }
  }

  private static Reopening of(Connection connection, UUID request, ResultSet row, Instant now)
      throws SQLException {
    var isSigned = row.getBoolean(4);
    var deleted = moment(row, 6);
    var reason = Known.of(ClosedReason.class, row.getString(2));
    var refused = of(reason);
    if (refused != null) {
      return new Refused(refused, deleted, null);
    }
    if (isSigned && row.getBoolean(3)) {
      return new Refused(NotReopened.NOT_ON_FORM, deleted, null);
    }
    var until = deleted;
    if (isSigned) {
      var stored = moment(row, 5);
      until = stored == null ? RequestLifecycle.sendBy(connection, request).toInstant() : stored;
      // The same moment as for sending it.
      if (!now.isBefore(until)) {
        return new Refused(NotReopened.SIGNATURE_TOO_OLD, until, null);
      }
    }
    var other = another(connection, request);
    if (other.isPresent()) {
      return new Refused(NotReopened.NEWER_REQUEST, deleted, other.get());
    }
    // The name on the form is written when Staff accept it, also one from the website.
    var to =
        !isSigned
            ? Status.WAITING_FOR_SIGNATURE
            : row.getBoolean(7) ? Status.READY_TO_SEND : Status.NEW_FROM_WEBSITE;
    // Such as one whose link expired and that no form names. Nobody knows what that is.
    return StatusTable.allows(Status.CLOSED, to, reason)
        ? new Possible(to, until)
        : new Refused(NotReopened.UNKNOWN, deleted, null);
  }

  /** Null for the two that can be opened. */
  private static NotReopened of(ClosedReason reason) {
    return switch (reason) {
      case EXPIRED, CLOSED_BY_STAFF -> null;
      case WITHDRAWN -> NotReopened.WITHDRAWN;
      case NOT_OUR_PATIENT -> NotReopened.NOT_OUR_PATIENT;
      case NOT_SIGNED -> NotReopened.NOT_SIGNED;
      case NOT_SENT_IN_TIME -> NotReopened.NOT_SENT_IN_TIME;
      case null -> NotReopened.UNKNOWN;
    };
  }

  /**
   * Another one of the pack to the same Old Practice that isn't closed. Two entries are the same
   * one as soon as somebody said so, also before their Requests have moved.
   */
  private static Optional<Other> another(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT o.id, o.reference FROM transfers.request r
              JOIN transfers.directory_entry d ON d.id = r.entry_id
              JOIN transfers.request o ON o.pack_id = r.pack_id AND o.id <> r.id AND o.status <> 'CLOSED'
              JOIN transfers.directory_entry e ON e.id = o.entry_id
                AND coalesce(e.same_as, e.id) = coalesce(d.same_as, d.id)
            WHERE r.id = ? ORDER BY o.id DESC LIMIT 1\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(new Other(answer.getObject(1, UUID.class), answer.getString(2)))
            : Optional.empty();
      }
    }
  }

  private static Instant moment(ResultSet row, int column) throws SQLException {
    var moment = row.getObject(column, OffsetDateTime.class);
    return moment == null ? null : moment.toInstant();
  }
}
