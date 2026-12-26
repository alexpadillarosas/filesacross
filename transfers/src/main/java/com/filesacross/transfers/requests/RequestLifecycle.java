package com.filesacross.transfers.requests;

import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The only writer of Requests and their status (AD-5). A build test finds any other one. Everything
 * happens in the transaction of whoever asks, who has asked the gate. Locks are taken in the order
 * practice, SigningPack, Request.
 *
 * <p>The status table says what is possible at all. Two things depend on the signature too, which
 * is the moment when the first Request of a pack becomes ready to send: only what is signed is
 * ready to be sent or was sent, and only what isn't signed can wait for the signature again. What
 * the story that opens Requests again (FR-23) must still add: the 6 months in which a signature can
 * be used, the way back to {@link Status#NEW_FROM_WEBSITE} for one that Staff hadn't checked, and
 * that check.
 */
@ApplicationScoped
public class RequestLifecycle {

  /** So many References in use one after the other can't be chance. */
  private static final int MOST_TRIES = 20;

  private final History history;
  private final Clock clock;
  private final References references;

  public RequestLifecycle(History history, Clock clock, References references) {
    this.history = history;
    this.clock = clock;
    this.references = references;
  }

  /**
   * One new Request for each Old Practice, with its own Reference.
   *
   * @param entries of the Directory
   * @param first where they begin
   */
  public void start(
      Connection connection, Actor actor, UUID pack, Collection<UUID> entries, Status first)
      throws SQLException {
    if (!StatusTable.allows(null, first, null)) {
      throw new StatusRefusedException(null, first);
    }
    PackRows.hold(connection, pack);
    // What was signed names no other Old Practice. One from the website is signed already.
    if (isSigned(connection, pack) == (first == Status.WAITING_FOR_SIGNATURE)) {
      throw new StatusRefusedException(null, first);
    }
    for (var entry : entries) {
      var id = Ids.next(clock.instant());
      insert(connection, id, pack, entry, first);
      history.record(
          connection,
          HistoryEvent.REQUEST_STATUS_CHANGED,
          actor,
          id,
          Detail.changed(Detail.Name.STATUS, null, first));
    }
  }

  private void insert(Connection connection, UUID id, UUID pack, UUID entry, Status first)
      throws SQLException {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    // Another practice can have the same Reference, which only the database sees.
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (reference) DO NOTHING\
            """)) {
      change.setObject(1, id);
      change.setObject(2, pack);
      change.setObject(3, entry);
      change.setString(5, first.name());
      change.setObject(6, now);
      change.setObject(7, now);
      for (var tries = 0; tries < MOST_TRIES; tries++) {
        change.setString(4, references.next());
        if (change.executeUpdate() == 1) {
          return;
        }
      }
    }
    throw new IllegalStateException("No free Reference was found");
  }

  /**
   * Moves one Request on.
   *
   * @param reason for closing it, or null
   * @throws StatusRefusedException when the status table doesn't have this change. Then nothing was
   *     changed
   * @throws NotReadyToSendException when something must be done before it can be sent. As above
   * @throws NewerRequestException when a closed one would be the second to its Old Practice. As
   *     above
   */
  public void change(
      Connection connection, Actor actor, UUID request, Status to, ClosedReason reason)
      throws SQLException {
    var pack = packOf(connection, request);
    PackRows.hold(connection, pack);
    var before = hold(connection, request);
    if (!StatusTable.allows(before.status(), to, reason == null ? before.reason() : reason)
        || (reason != null) != (to == Status.CLOSED)) {
      throw new StatusRefusedException(before.status(), to);
    }
    var isReopened = before.status() == Status.CLOSED;
    var isSigned = isSigned(connection, pack);
    if (isReopened && to == Status.WAITING_FOR_SIGNATURE && isSigned
        || isReopened && to == Status.READY_TO_SEND && !isSigned
        || before.status() == Status.COMPLETE && !isSigned) {
      throw new StatusRefusedException(before.status(), to);
    }
    if (to == Status.SENT) {
      var missing = MissingForSending.of(connection, pack);
      if (!missing.isEmpty()) {
        throw new NotReadyToSendException(missing);
      }
    }
    if (isReopened && hasAnother(connection, request)) {
      throw new NewerRequestException();
    }
    if (before.status() == Status.WAITING_FOR_SIGNATURE
        && to == Status.READY_TO_SEND
        && !isSigned) {
      sign(connection, pack, clock.instant());
    }
    // One that stays where it is has been there since then.
    var since = before.status() == to ? before.since() : clock.instant().atOffset(ZoneOffset.UTC);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request SET status = ?, status_since = ?, closed_reason = ?
            WHERE id = ?\
            """)) {
      change.setString(1, to.name());
      change.setObject(2, since);
      change.setString(3, reason == null ? null : reason.name());
      change.setObject(4, request);
      change.executeUpdate();
    }
    if (isReopened || before.status() == Status.WAITING_FOR_SIGNATURE && to.isFinished()) {
      // A form that is open names other Old Practices.
      PackRows.raiseVersion(connection, pack);
    }
    var details = new ArrayList<>(List.of(Detail.changed(Detail.Name.STATUS, before.status(), to)));
    if (reason != null) {
      details.add(Detail.of(Detail.Name.REASON, reason));
    }
    history.record(
        connection,
        HistoryEvent.REQUEST_STATUS_CHANGED,
        actor,
        request,
        details.toArray(Detail[]::new));
  }

  /**
   * Holds those of a SigningPack that wait for its signature. Whoever signs does this before the
   * form of the visitor is held. The pack is held already.
   */
  List<UUID> holdWaiting(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT id FROM transfers.request WHERE pack_id = ? AND status = 'WAITING_FOR_SIGNATURE'
            ORDER BY id FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        var waiting = new ArrayList<UUID>();
        while (answer.next()) {
          waiting.add(answer.getObject(1, UUID.class));
        }
        return waiting;
      }
    }
  }

  /**
   * The pack was signed, so all of these are ready to be sent. The others of it have ended, and
   * stay as they are.
   *
   * @param waiting as {@link #holdWaiting} found them
   * @param signedAt as the Signed Form says it
   */
  void sign(Connection connection, Actor actor, UUID pack, List<UUID> waiting, Instant signedAt)
      throws SQLException {
    if (waiting.isEmpty() || isSigned(connection, pack)) {
      throw new IllegalStateException("Nothing waits for this signature");
    }
    sign(connection, pack, signedAt);
    for (var request : waiting) {
      change(connection, actor, request, Status.READY_TO_SEND, null);
    }
  }

  /** It never changes, so it can be read before anything is held. */
  private static UUID packOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT pack_id FROM transfers.request WHERE id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          throw new IllegalArgumentException("This practice has no such Request");
        }
        return answer.getObject(1, UUID.class);
      }
    }
  }

  private static boolean isSigned(Connection connection, UUID pack) throws SQLException {
    return isTrue(
        connection, "SELECT signed_at IS NOT NULL FROM transfers.signing_pack WHERE id = ?", pack);
  }

  /** Whether another Request of the pack is to the same Old Practice, and isn't closed. */
  private static boolean hasAnother(Connection connection, UUID request) throws SQLException {
    return isTrue(
        connection,
        """
        SELECT EXISTS (SELECT FROM transfers.request other
          WHERE (other.pack_id, other.entry_id) = (r.pack_id, r.entry_id) AND other.status <> 'CLOSED')
        FROM transfers.request r WHERE r.id = ?\
        """,
        request);
  }

  private static boolean isTrue(Connection connection, String sql, UUID id) throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  /** Once. From then on, the database refuses every change of what was signed. */
  private static void sign(Connection connection, UUID pack, Instant at) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.signing_pack SET signed_at = ? WHERE id = ?")) {
      change.setObject(1, at.atOffset(ZoneOffset.UTC));
      change.setObject(2, pack);
      change.executeUpdate();
    }
  }

  private record Held(Status status, OffsetDateTime since, ClosedReason reason) {}

  private static Held hold(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT status, status_since, closed_reason FROM transfers.request
            WHERE id = ? FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        var reason = answer.getString(3);
        return new Held(
            Status.valueOf(answer.getString(1)),
            answer.getObject(2, OffsetDateTime.class),
            reason == null ? null : ClosedReason.valueOf(reason));
      }
    }
  }
}
