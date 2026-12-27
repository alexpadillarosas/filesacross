package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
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
 * practice, entry of the Directory (only for sending), SigningPack, Request, and the form that is
 * open for the pack.
 *
 * <p>The status table says what is possible at all. Two things depend on the signature too, which
 * is the moment when the first Request of a pack becomes ready to send: only what is signed is
 * ready to be sent or was sent, and only what isn't signed can wait for the signature again. What
 * the story that opens Requests again (FR-23) must still add: that {@code send_by} isn't over, the
 * way back to {@link Status#NEW_FROM_WEBSITE} for one that Staff hadn't checked, and that check.
 *
 * <p>The end of each clock is stored when the clock starts (AD-11). {@link Deadlines} looks for
 * those that are over.
 */
@ApplicationScoped
public class RequestLifecycle {

  /** So many References in use one after the other can't be chance. */
  private static final int MOST_TRIES = 20;

  private final History history;
  private final Clock clock;
  private final References references;
  private final Grants grants;
  private final UploadLinks links;
  private final Outbox outbox;

  public RequestLifecycle(
      History history,
      Clock clock,
      References references,
      Grants grants,
      UploadLinks links,
      Outbox outbox) {
    this.outbox = outbox;
    this.history = history;
    this.links = links;
    this.grants = grants;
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
    var signBy = first == Status.WAITING_FOR_SIGNATURE ? signBy(connection) : null;
    // Another practice can have the same Reference, which only the database sees.
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, sign_by)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (reference) DO NOTHING\
            """)) {
      change.setObject(1, id);
      change.setObject(2, pack);
      change.setObject(3, entry);
      change.setString(5, first.name());
      change.setObject(6, now);
      change.setObject(7, now);
      change.setObject(8, signBy, Types.TIMESTAMP_WITH_TIMEZONE);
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
   * Moves one Request on. For {@link Status#SENT}, whoever asks makes the link and the email in the
   * same transaction. It goes to the address that is the confirmed one now.
   *
   * @param reason for closing it, or null
   * @throws StatusRefusedException when the status table doesn't have this change. Then nothing was
   *     changed
   * @throws NotReadyToSendException when something must be done before it can be sent. As above
   * @throws SignatureTooOldException when it wasn't sent in time. As above
   * @throws NewerRequestException when a closed one would be the second to its Old Practice. As
   *     above
   */
  public void change(
      Connection connection, Actor actor, UUID request, Status to, ClosedReason reason)
      throws SQLException {
    change(connection, actor, request, to, reason, null);
  }

  /**
   * Staff close one, and say why. As above. When they don't believe that this person is the
   * Patient, that is so for the whole pack: a check of the Patient ends, and nothing of it is sent
   * until somebody records another one.
   */
  void close(Connection connection, Actor actor, UUID request, StaffClosing why)
      throws SQLException {
    change(connection, actor, request, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF, why);
    if (why.choice() == CloseChoice.NOT_BELIEVED) {
      var pack = RequestRows.packOf(connection, request).orElseThrow();
      // An older page doesn't say it, so nobody can record a check there.
      PackRows.raiseVersion(connection, pack);
      PatientChecks.endBecause(
          connection,
          history,
          actor,
          PackRows.read(connection, pack).orElseThrow(),
          PatientCheckState.NOT_BELIEVED);
    }
  }

  private void change(
      Connection connection,
      Actor actor,
      UUID request,
      Status to,
      ClosedReason reason,
      StaffClosing why)
      throws SQLException {
    var pack =
        RequestRows.packOf(connection, request)
            .orElseThrow(() -> new IllegalArgumentException("This practice has no such Request"));
    if (to == Status.SENT) {
      Addresses.hold(connection, RequestRows.entryOf(connection, request).orElseThrow());
    }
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
    var address = to == Status.SENT ? addressFor(connection, pack, request) : null;
    if (isReopened && hasAnother(connection, request)) {
      throw new NewerRequestException();
    }
    if (before.status() == Status.WAITING_FOR_SIGNATURE
        && to == Status.READY_TO_SEND
        && !isSigned) {
      sign(connection, pack, clock.instant());
    }
    if (to == Status.READY_TO_SEND
        && (before.status() == Status.WAITING_FOR_SIGNATURE
            || before.status() == Status.NEW_FROM_WEBSITE)) {
      nameOnForm(connection, request);
    }
    // One that stays where it is has been there since then.
    var since = before.status() == to ? before.since() : clock.instant().atOffset(ZoneOffset.UTC);
    var wasWaiting = before.status() == Status.WAITING_FOR_SIGNATURE;
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request SET status = ?, status_since = ?, closed_reason = ?,
              closed_choice = ?, closed_note = ?, sign_by = ?, send_by = ?, delete_at = ?,
              warned_at = CASE WHEN ? THEN NULL ELSE warned_at END, sent_to = coalesce(?, sent_to),
              sending_version = sending_version + (sending_at IS NOT NULL)::int, sending_at = NULL,
              sending_by = NULL, sending_to = NULL, sending_next = NULL, sending_tries = 0,
              not_sent = NULL
            WHERE id = ?\
            """)) {
      change.setString(1, to.name());
      change.setObject(2, since);
      change.setString(3, reason == null ? null : reason.name());
      change.setString(4, why == null ? null : why.choice().name());
      change.setString(5, why == null ? null : why.note());
      change.setObject(
          6,
          to == Status.WAITING_FOR_SIGNATURE ? signBy(connection) : null,
          Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(
          7,
          to == Status.READY_TO_SEND && before.sendBy() == null
              ? sendBy(connection, pack)
              : before.sendBy(),
          Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(
          8,
          wasWaiting && to == Status.CLOSED ? deleteAt(connection) : null,
          Types.TIMESTAMP_WITH_TIMEZONE);
      // One that is opened again later is warned about again.
      change.setBoolean(9, to == Status.CLOSED);
      change.setString(10, address);
      change.setObject(11, request);
      change.executeUpdate();
    }
    if (before.status() == Status.READY_TO_SEND) {
      Outbox.remove(connection, Outbox.Subject.endingRequest(request));
    }
    if (to.isFinished()) {
      // Nobody can send files for it any more, and an email that hasn't left brings a dead link.
      links.endFor(connection, request);
      outbox.removeWaiting(connection, Outbox.Subject.request(request));
    }
    if (isReopened || wasWaiting && to.isFinished()) {
      // A form that is open names other Old Practices.
      PackRows.raiseVersion(connection, pack);
    }
    var details = new ArrayList<>(List.of(Detail.changed(Detail.Name.STATUS, before.status(), to)));
    if (reason != null) {
      details.add(Detail.of(Detail.Name.REASON, reason));
    }
    if (why != null) {
      details.add(Detail.of(Detail.Name.CHOICE, why.choice()));
    }
    history.record(
        connection,
        HistoryEvent.REQUEST_STATUS_CHANGED,
        actor,
        request,
        details.toArray(Detail[]::new));
    if (wasWaiting && to.isFinished() && holdWaiting(connection, pack).isEmpty()) {
      // Nothing is left to sign.
      grants.endFor(connection, pack, actor);
    }
  }

  /** Where it goes. Everything that it needs is held, and is asked here for the last time. */
  private String addressFor(Connection connection, UUID pack, UUID request) throws SQLException {
    var conditions =
        SendingConditions.of(
            connection, PackRows.read(connection, pack).orElseThrow(), request, clock.instant());
    if (conditions.missing().contains(MissingForSending.SIGNATURE_TOO_OLD)) {
      throw new SignatureTooOldException();
    }
    if (!conditions.missing().isEmpty()) {
      throw new NotReadyToSendException(conditions.missing());
    }
    return conditions.address();
  }

  /**
   * The signature names its Old Practice: one that was just given, or the one on the website, which
   * Staff have checked. The database takes this only between the signature and the new status. When
   * two entries of the Directory are merged, the one that stays must get the same.
   */
  private static void nameOnForm(Connection connection, UUID request) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.signed_recipient (pack_id, entry_id)
            SELECT pack_id, entry_id FROM transfers.request WHERE id = ? ON CONFLICT DO NOTHING\
            """)) {
      change.setObject(1, request);
      change.executeUpdate();
    }
  }

  /**
   * Somebody pressed "Send". The status stays until it has left. Whoever calls this and the next
   * two holds everything as for {@link Status#SENT}, and found it ready to be sent.
   */
  void startSending(
      Connection connection, UUID person, UUID request, Instant at, String to, boolean isUrgent)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request SET sending_version = sending_version + 1, sending_at = ?,
              sending_next = ?, sending_tries = 0, sending_by = ?, sending_to = ?, is_urgent = ?,
              not_sent = NULL
            WHERE id = ?\
            """)) {
      change.setObject(1, at.atOffset(ZoneOffset.UTC));
      change.setObject(2, at.atOffset(ZoneOffset.UTC));
      change.setObject(3, person);
      change.setString(4, to);
      change.setBoolean(5, isUrgent);
      change.setObject(6, request);
      change.executeUpdate();
    }
    history.record(connection, HistoryEvent.SENDING_STARTED, Actor.person(person), request);
  }

  void undoSending(Connection connection, UUID person, UUID request) throws SQLException {
    endSending(connection, request, null);
    history.record(connection, HistoryEvent.SENDING_UNDONE, Actor.person(person), request);
  }

  /** Something that it needs had ended when it should leave. The page says what. */
  void stopSending(Connection connection, UUID request, NotSent why) throws SQLException {
    endSending(connection, request, why);
    history.record(
        connection,
        HistoryEvent.SENDING_STOPPED,
        Actor.JOB,
        request,
        Detail.of(Detail.Name.REASON, why));
  }

  /**
   * We couldn't send it, by a fault of ours. It is still about to leave, and everybody can undo it.
   *
   * @param next when it is tried again
   */
  void delaySending(Connection connection, UUID request, Instant next) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request SET sending_next = ?, sending_tries = sending_tries + 1
            WHERE id = ?\
            """)) {
      change.setObject(1, next.atOffset(ZoneOffset.UTC));
      change.setObject(2, request);
      change.executeUpdate();
    }
  }

  private static void endSending(Connection connection, UUID request, NotSent why)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request SET sending_version = sending_version + 1, sending_at = NULL,
              sending_by = NULL, sending_to = NULL, sending_next = NULL, sending_tries = 0,
              not_sent = ?
            WHERE id = ?\
            """)) {
      change.setString(1, why == null ? null : why.name());
      change.setObject(2, request);
      change.executeUpdate();
    }
  }

  private OffsetDateTime signBy(Connection connection) throws SQLException {
    return after(connection, clock.instant(), Setting.REQUEST_TO_SIGN);
  }

  private static OffsetDateTime sendBy(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT signed_at FROM transfers.signing_pack WHERE id = ?")) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        answer.next();
        var signedAt = answer.getObject(1, OffsetDateTime.class).toInstant();
        return after(connection, signedAt, Setting.REQUEST_TO_SEND);
      }
    }
  }

  private OffsetDateTime deleteAt(Connection connection) throws SQLException {
    return after(connection, clock.instant(), Setting.UNSIGNED_REQUEST_KEPT);
  }

  private static OffsetDateTime after(Connection connection, Instant start, Setting setting)
      throws SQLException {
    return TimeZones.after(connection, start, SettingValues.period(connection, setting))
        .atOffset(ZoneOffset.UTC);
  }

  /** An email says now that the time of this one is nearly over. It is held already. */
  void noteWarned(Connection connection, UUID request) throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE transfers.request SET warned_at = ? WHERE id = ?")) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, request);
      change.executeUpdate();
    }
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

  /**
   * @param sendBy null until the pack was signed
   */
  private record Held(
      Status status, OffsetDateTime since, ClosedReason reason, OffsetDateTime sendBy) {}

  private static Held hold(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT status, status_since, closed_reason, send_by FROM transfers.request
            WHERE id = ? FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        var reason = answer.getString(3);
        return new Held(
            Status.valueOf(answer.getString(1)),
            answer.getObject(2, OffsetDateTime.class),
            reason == null ? null : ClosedReason.valueOf(reason),
            answer.getObject(4, OffsetDateTime.class));
      }
    }
  }
}
