package com.filesacross.transfers.requests;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.Grants;
import com.filesacross.core.access.LinkVisits;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.settings.OpenWork;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * The only writer of Requests and their status (AD-5). A build test finds any other one. Everything
 * happens in the transaction of whoever asks, who has asked the gate. Locks are taken in the order
 * practice, entry of the Directory (only for sending, moving and choosing), SigningPack, Request,
 * and the form that is open for the pack.
 *
 * <p>The status table says what is possible at all. Two things depend on the signature too, which
 * is the moment when the first Request of a pack becomes ready to send: only what is signed is
 * ready to be sent or was sent, and only what isn't signed can wait for the signature again. A
 * signature on paper is for one Request alone, and the others of its pack still wait. Whether a
 * closed one can be opened again, and to where, only {@link Reopening} says.
 *
 * <p>The end of each clock is stored when the clock starts (AD-11). {@link Deadlines} looks for
 * those that are over.
 */
@ApplicationScoped
public class RequestLifecycle {

  private static final Logger LOG = Logger.getLogger(RequestLifecycle.class);

  /** So many References in use one after the other can't be chance. */
  private static final int MOST_TRIES = 20;

  /** From now, for a deadline that was given and is changed (as in V20). */
  static final Duration SOONEST = Duration.ofDays(7);

  /** Deadlines in one transaction, so that the practice isn't held for long. */
  static final int MOST_AT_ONCE = 200;

  /** The same for links, each of which takes longer. */
  static final int MOST_LINKS_AT_ONCE = 50;

  private final History history;
  private final Clock clock;
  private final References references;
  private final Grants grants;
  private final UploadLinks links;
  private final AccessCodes codes;
  private final Outbox outbox;
  private final EndNotices notices;
  private final FileNotices fileNotices;
  private final OutsideLog log;
  private final DraftEnd drafts;
  private final PaperScans scans;
  private final ReminderPlans plans;
  private final PatientMessages messages;

  public RequestLifecycle(
      History history,
      Clock clock,
      References references,
      Grants grants,
      UploadLinks links,
      AccessCodes codes,
      Outbox outbox,
      EndNotices notices,
      FileNotices fileNotices,
      OutsideLog log,
      DraftEnd drafts,
      PaperScans scans,
      ReminderPlans plans,
      PatientMessages messages) {
    this.messages = messages;
    this.plans = plans;
    this.drafts = drafts;
    this.scans = scans;
    this.notices = notices;
    this.fileNotices = fileNotices;
    this.log = log;
    this.codes = codes;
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
    start(connection, actor, pack, entries, List.of(), first);
  }

  /**
   * The same for what somebody signed on the public page. Staff must check each before anything can
   * be sent.
   *
   * @param typed those that they only wrote, which the pack has already
   */
  void startFromWebsite(
      Connection connection, UUID pack, Collection<UUID> entries, Collection<UUID> typed)
      throws SQLException {
    start(connection, Actor.VISITOR, pack, entries, typed, Status.NEW_FROM_WEBSITE);
  }

  private void start(
      Connection connection,
      Actor actor,
      UUID pack,
      Collection<UUID> entries,
      Collection<UUID> typed,
      Status first)
      throws SQLException {
    if (!StatusTable.allows(null, first, null)) {
      throw new StatusRefusedException(null, first);
    }
    PackRows.hold(connection, pack);
    // What was signed names no other Old Practice. One from the website is signed already.
    // No form on paper names one that is added afterwards either.
    if (first == Status.WAITING_FOR_SIGNATURE
        ? isFrozen(connection, pack)
        : !isSigned(connection, pack)) {
      throw new StatusRefusedException(null, first);
    }
    for (var entry : entries) {
      begin(connection, actor, pack, entry, null, first);
    }
    for (var one : typed) {
      begin(connection, actor, pack, null, one, first);
    }
  }

  private void begin(
      Connection connection, Actor actor, UUID pack, UUID entry, UUID typed, Status first)
      throws SQLException {
    var id = Ids.next(clock.instant());
    insert(connection, id, pack, entry, typed, first);
    history.record(
        connection,
        HistoryEvent.REQUEST_STATUS_CHANGED,
        actor,
        id,
        Detail.changed(Detail.Name.STATUS, null, first));
  }

  /**
   * @param entry or null, when there is only what the Patient wrote
   * @param typed that, or null
   */
  private void insert(
      Connection connection, UUID id, UUID pack, UUID entry, UUID typed, Status first)
      throws SQLException {
    var start = clock.instant();
    var now = start.atOffset(ZoneOffset.UTC);
    var signBy = first == Status.WAITING_FOR_SIGNATURE ? signBy(connection, start) : null;
    // Another practice can have the same Reference, which only the database sees.
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, sign_by, typed_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (reference) DO NOTHING\
            """)) {
      change.setObject(1, id);
      change.setObject(2, pack);
      change.setObject(3, entry);
      change.setString(5, first.name());
      change.setObject(6, now);
      change.setObject(7, now);
      change.setObject(8, signBy, Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(9, typed);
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
    change(connection, actor, request, to, reason, null, null, null, false, ForPatient.NEWS);
  }

  /** Whether the Patient, or whoever signed, can hear of a change. */
  private enum ForPatient {
    /** {@link PatientMessages} decides. */
    NEWS,
    /** Somebody only changed the form, and the Patient sees that when signing it. */
    EDIT
  }

  /**
   * Staff take an Old Practice off a form that nobody has signed. The Request closes as above, but
   * that is no news about it, so nobody is told, neither by email nor in a call.
   */
  void takeOffForm(Connection connection, Actor actor, UUID request) throws SQLException {
    change(
        connection,
        actor,
        request,
        Status.CLOSED,
        ClosedReason.CLOSED_BY_STAFF,
        null,
        null,
        null,
        false,
        ForPatient.EDIT);
  }

  /**
   * Staff close one, and say why. As above. When they don't believe that this person is the
   * Patient, that is so for the whole pack: a check of the Patient ends, and nothing of it is sent
   * until somebody records another one.
   */
  void close(Connection connection, Actor actor, UUID request, StaffClosing why)
      throws SQLException {
    change(
        connection,
        actor,
        request,
        Status.CLOSED,
        ClosedReason.CLOSED_BY_STAFF,
        why,
        null,
        null,
        false,
        ForPatient.NEWS);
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
      // Also without a check that counts, because the backup can still have one.
      log.add(connection, OutsideEntry.Kind.PERSON_NOT_BELIEVED, pack);
    }
  }

  /**
   * An Old Practice answered something else than the Record. What it wrote isn't in the History,
   * and nobody passes it on here.
   */
  void answer(Connection connection, UUID request, AnswerKind kind) throws SQLException {
    change(
        connection,
        Actor.VISITOR,
        request,
        kind.status(),
        null,
        null,
        kind,
        null,
        false,
        ForPatient.NEWS);
  }

  /**
   * Until when its sender can add what is missing, when a Delivery arrives now of which something
   * was left out. The first time begins with this, and the next ones don't make it longer.
   *
   * @param deleted when the files that arrive now are deleted
   * @return null when nothing can be added any more
   */
  Instant canAddUntil(Connection connection, UUID request, Instant now, Instant deleted)
      throws SQLException {
    var link = links.current(connection, request);
    if (link.isEmpty()) {
      return null;
    }
    if (!link.get().isForAdding()) {
      return MissingFiles.until(connection, now, deleted);
    }
    return link.get().isTimeOver() ? null : link.get().until();
  }

  /** Whether nobody can use the link of a Request until somebody at the practice unlocks it. */
  boolean isLocked(Connection connection, UUID request) throws SQLException {
    return links.current(connection, request).filter(link -> link.lockedAt() != null).isPresent();
  }

  /**
   * The practice got what was sent: the Record, or a file that was missing from it. That changes
   * the status only the first time. Afterwards the Request is at Received since then, and the
   * History says only what arrived.
   *
   * @param addUntil as {@link #canAddUntil} says it, or null when nothing was left out. Then the
   *     link ends, and nobody sees any more why files weren't accepted
   */
  void receive(Connection connection, UUID request, Instant now, Instant addUntil)
      throws SQLException {
    var goesOn = addUntil != null;
    if (RequestRows.statusOf(connection, request) != Status.RECEIVED) {
      change(
          connection,
          Actor.JOB,
          request,
          Status.RECEIVED,
          null,
          null,
          null,
          null,
          goesOn,
          ForPatient.NEWS);
      if (!goesOn) {
        drafts.forgetAll(connection, request);
      }
    } else if (goesOn) {
      fileNotices.removeWaiting(connection, request, null);
    } else {
      endAdding(connection, Actor.JOB, request, true);
    }
    if (goesOn) {
      var link = links.current(connection, request).orElseThrow();
      if (!link.isForAdding()) {
        links.openForAdding(
            connection, links.hold(connection, link.id()).orElseThrow(), now, addUntil);
      }
    }
  }

  /**
   * Nobody can add a missing file any more, whatever the reason: the link ends, and with it
   * everything that was added and that the practice doesn't have, sent or not, and the names of
   * what was left out. What arrived isn't touched. {@link #change} does the same with each status
   * after Received. The practice and the pack are held, and it is safe to repeat.
   *
   * @param keepsVisits as for every link that ends because files arrived
   */
  void endAdding(Connection connection, Actor actor, UUID request, boolean keepsVisits)
      throws SQLException {
    endLink(connection, request, keepsVisits);
    // All but that files are gone, which stays true and is said by nothing else.
    fileNotices.removeWaiting(connection, request, ClosedReason.EXPIRED);
    drafts.endAdded(connection, actor, request);
  }

  /** "Send records". A missing file is checked while its Request stays where it is. */
  void noteFilesSent(Connection connection, UUID request) throws SQLException {
    moveFiles(connection, Actor.VISITOR, request, Status.BEING_CHECKED);
  }

  /** What was sent is a draft again. As above. */
  void noteFilesBack(Connection connection, Actor actor, UUID request) throws SQLException {
    moveFiles(connection, actor, request, Status.OPENED);
  }

  private void moveFiles(Connection connection, Actor actor, UUID request, Status to)
      throws SQLException {
    if (RequestRows.statusOf(connection, request) == Status.RECEIVED) {
      // As with a change of the status: what waits says how it was before.
      fileNotices.removeWaiting(connection, request, null);
    } else {
      change(connection, actor, request, to, null);
    }
  }

  /**
   * Its Record arrived another way, so it is Complete. {@link Arrivals} has asked whether that may
   * be. Only this way, the Old Practice hears that nothing more is needed: when somebody confirmed
   * its files, it gets a receipt instead.
   */
  void arrive(Connection connection, Actor actor, UUID request, Route route) throws SQLException {
    change(
        connection,
        actor,
        request,
        Status.COMPLETE,
        null,
        null,
        null,
        route,
        false,
        ForPatient.NEWS);
  }

  /**
   * @param why what Staff said when they close it, or null
   * @param answer of an Old Practice, or null
   * @param route how the Record arrived, or null unless that completes it
   * @param goesOn whether the link stays, so that a missing file can be added. Only for {@link
   *     Status#RECEIVED}
   */
  private void change(
      Connection connection,
      Actor actor,
      UUID request,
      Status to,
      ClosedReason reason,
      StaffClosing why,
      AnswerKind answer,
      Route route,
      boolean goesOn,
      ForPatient forPatient)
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
    var isOnPaper = PaperFormRows.has(connection, request);
    var isSigned = isOnPaper || isSigned(connection, pack);
    if (before.status() == Status.COMPLETE && !isSigned) {
      throw new StatusRefusedException(before.status(), to);
    }
    if (isReopened) {
      refuseUnlessOpenedTo(connection, request, to);
    }
    var address = to == Status.SENT ? addressFor(connection, pack, request) : null;
    // The entry is held, so the address stays. Its mark can still change, when somebody confirms
    // the same mailbox again for another entry. Then the email is stopped before it leaves.
    var mark =
        to == Status.SENT
            ? Addresses.markOf(connection, RequestRows.entryOf(connection, request).orElseThrow())
            : null;
    if (before.status() == Status.WAITING_FOR_SIGNATURE
        && to == Status.READY_TO_SEND
        && !isSigned) {
      sign(connection, pack, clock.instant());
    }
    if (to == Status.READY_TO_SEND
        && !isOnPaper
        && (before.status() == Status.WAITING_FOR_SIGNATURE
            || before.status() == Status.NEW_FROM_WEBSITE)) {
      nameOnForm(connection, request);
    }
    // One that stays where it is has been there since then, but each sending begins again.
    var now = clock.instant();
    var stays = before.status() == to && to != Status.SENT;
    var since = stays ? before.since() : now.atOffset(ZoneOffset.UTC);
    var wasWaiting = before.status() == Status.WAITING_FOR_SIGNATURE;
    // The first opening changes nothing for the reminders. Everything else after which the Old
    // Practice has something to do gives it the whole time again.
    var isFirstOpening = before.status() == Status.SENT && to == Status.OPENED;
    var isRemindedAnew = to == Status.SENT || to == Status.OPENED && !isFirstOpening;
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request SET status = ?, status_since = ?, closed_reason = ?,
              closed_choice = ?, closed_note = ?, sign_by = ?, send_by = ?, delete_at = ?,
              warned_at = CASE WHEN ? THEN NULL ELSE warned_at END, sent_to = coalesce(?, sent_to),
              sent_mark = coalesce(?, sent_mark),
              address_noted = CASE WHEN ? = 'SENT' THEN NULL ELSE address_noted END,
              sent_urgent = CASE WHEN ? = 'SENT' THEN is_urgent ELSE sent_urgent END,
              is_urgent = is_urgent AND NOT ?,
              sending_version = sending_version + (sending_at IS NOT NULL)::int, sending_at = NULL,
              sending_by = NULL, sending_to = NULL, sending_next = NULL, sending_tries = 0,
              not_sent = NULL,
              remind_from = CASE WHEN ? THEN ?::timestamptz
                WHEN ? THEN coalesce(remind_from, status_since) END,
              reminders_ran_out_at = CASE WHEN NOT ? THEN reminders_ran_out_at END,
              remind_on = NULL, arrived_by = coalesce(?, arrived_by),
              arrived_at = coalesce(?, arrived_at)
            WHERE id = ?\
            """)) {
      change.setString(1, to.name());
      change.setObject(2, since);
      change.setString(3, reason == null ? null : reason.name());
      change.setString(4, why == null ? null : why.choice().name());
      change.setString(5, why == null ? null : why.note());
      change.setObject(
          6,
          to == Status.WAITING_FOR_SIGNATURE ? signBy(connection, now) : null,
          Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(
          7,
          to == Status.READY_TO_SEND && before.sendBy() == null
              ? sendBy(connection, request)
              : before.sendBy(),
          Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(
          8,
          wasWaiting && to == Status.CLOSED ? deleteAt(connection) : null,
          Types.TIMESTAMP_WITH_TIMEZONE);
      // One that is opened again later is warned about again.
      change.setBoolean(9, to == Status.CLOSED);
      change.setString(10, address);
      change.setObject(11, mark, Types.OTHER);
      change.setString(12, to.name());
      change.setString(13, to.name());
      // It was for the time before. Whoever sends it again chooses again.
      change.setBoolean(14, isReopened);
      change.setBoolean(15, isRemindedAnew);
      change.setObject(16, now.atOffset(ZoneOffset.UTC));
      change.setBoolean(17, isFirstOpening);
      change.setBoolean(18, isRemindedAnew);
      // Both stay afterwards. The moment is that of the status, so that nobody takes a later end
      // for this one.
      change.setString(19, route == null ? null : route.name());
      change.setObject(20, route == null ? null : since, Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(21, request);
      change.executeUpdate();
    }
    if (before.status() == Status.READY_TO_SEND) {
      Outbox.remove(connection, Outbox.Subject.endingRequest(request));
    }
    if (before.status() == Status.CANNOT_UPLOAD || before.status() == Status.REFUSED) {
      // It goes on, so an email that still waits would call Staff to nothing.
      for (var given : AnswerRows.of(connection, request)) {
        outbox.removeWaiting(connection, Outbox.Subject.answer(given.id()));
      }
    }
    if (before.status() != to) {
      fileNotices.removeWaiting(connection, request, reason);
    }
    if (endsFiles(to)) {
      endLink(connection, request, false);
      // Of an address that was replaced it stays right: the Request ends on the same day.
      Outbox.remove(connection, Outbox.Subject.endingLink(request));
      if (to == Status.SENT) {
        // It was sent, ended and opened before, so what waits would say something wrong. What has
        // left stays, because it can still come back.
        outbox.removeWaiting(connection, Outbox.Subject.endedRequest(request));
        outbox.removeWaiting(connection, Outbox.Subject.arrivedRequest(request));
      }
    } else if (to == Status.RECEIVED) {
      if (goesOn) {
        stopAsking(connection, request);
      } else {
        endLink(connection, request, true);
      }
      // It says that the link is about to end without anything having arrived.
      Outbox.remove(connection, Outbox.Subject.endingLink(request));
    } else {
      if (to == Status.BEING_CHECKED
          && outbox.removeWaiting(connection, Outbox.Subject.endingLink(request))) {
        // It says that nothing has arrived. When the files come back, the practice is warned then.
        forgetWarning(connection, request);
      }
      // It would come after an answer, or say that nobody has opened the link.
      ReminderRows.removeWaiting(connection, outbox, history, clock.instant(), request);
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
    if (answer != null) {
      details.add(Detail.of(Detail.Name.CHOICE, answer));
    }
    if (route != null) {
      details.add(Detail.of(Detail.Name.CHOICE, route));
    }
    // Before the History has this end, because it says whether there was one before.
    var isToldByEmail =
        (reason == ClosedReason.WITHDRAWN
                || reason == ClosedReason.CLOSED_BY_STAFF
                || route != null)
            && notices.tellingOf(connection, request) == EndNotices.Telling.EMAIL;
    history.record(
        connection,
        HistoryEvent.REQUEST_STATUS_CHANGED,
        actor,
        request,
        details.toArray(Detail[]::new));
    if (endsFiles(to)) {
      drafts.end(connection, actor, request);
    }
    if (wasWaiting && !stays) {
      // Nobody can confirm it any more. What was confirmed is another file.
      scans.end(connection, request);
    }
    if (wasWaiting && to.isFinished() && holdWaiting(connection, pack).isEmpty()) {
      // Nothing is left to sign.
      grants.endFor(connection, pack, actor);
      outbox.removeWaiting(connection, Outbox.Subject.formToSign(pack));
    }
    if (to == Status.WAITING_FOR_SIGNATURE) {
      // The form names one more now, as when somebody adds it, so it must be emailed again.
      grants.endEmailed(connection, pack, Grants.EndReason.CHANGED, actor);
      outbox.removeWaiting(connection, Outbox.Subject.formToSign(pack));
    }
    if (isToldByEmail) {
      if (route == null) {
        notices.add(connection, request);
      } else {
        notices.addArrived(connection, request, before.status() == Status.BEING_CHECKED);
      }
    }
    // The only place. Before the log outside, because its lock comes last.
    switch (forPatient) {
      case NEWS -> messages.add(connection, request, to, reason);
      case EDIT -> messages.dropWaiting(connection, request);
    }
    if (isReopened) {
      // Otherwise a restored database closes it again, or deletes it when nobody had signed.
      log.add(connection, OutsideEntry.Kind.REQUEST_REOPENED, request);
    }
    if (reason == ClosedReason.WITHDRAWN
        || reason == ClosedReason.CLOSED_BY_STAFF
        || reason == ClosedReason.EXPIRED) {
      // The others that a job closes need none: after a restore, it closes them again. One whose
      // link had expired could be sent again until then.
      log.add(
          connection,
          switch (reason) {
            case WITHDRAWN -> OutsideEntry.Kind.REQUEST_WITHDRAWN;
            case EXPIRED -> OutsideEntry.Kind.REQUEST_EXPIRED;
            default -> OutsideEntry.Kind.REQUEST_CLOSED;
          },
          request);
    }
    if (route != null) {
      // Otherwise a restored database has its link again, and reminds the Old Practice.
      log.add(connection, OutsideEntry.Kind.REQUEST_ARRIVED, request);
    }
  }

  /**
   * The statuses after which nobody can add or send anything with the link that there was, and
   * nothing waits any more that was sent with it. After Received, a link can be there for a missing
   * file, so each status that follows that one belongs here.
   */
  private static boolean endsFiles(Status to) {
    return switch (to) {
      case SENT, REFUSED, NOT_COLLECTED, COMPLETE, CLOSED -> true;
      case WAITING_FOR_SIGNATURE,
          NEW_FROM_WEBSITE,
          READY_TO_SEND,
          OPENED,
          CANNOT_UPLOAD,
          BEING_CHECKED,
          RECEIVED ->
          false;
    };
  }

  /** The same rule as for the page and the button, so nobody gets around it, and no job. */
  private void refuseUnlessOpenedTo(Connection connection, UUID request, Status to)
      throws SQLException {
    switch (Reopening.of(connection, request, clock.instant()).orElseThrow()) {
      case Reopening.Possible(var right, _) when right == to -> {}
      case Reopening.Refused(var why, _, _) when why == NotReopened.SIGNATURE_TOO_OLD ->
          throw new SignatureTooOldException();
      case Reopening.Refused(var why, _, _) when why == NotReopened.NEWER_REQUEST ->
          throw new NewerRequestException();
      default -> throw new StatusRefusedException(Status.CLOSED, to);
    }
  }

  /**
   * Nobody can send files for it any more. So nothing opens it from now on: no code, also one that
   * is on its way, no browser that has it open or is remembered, and no typed Reference. An email
   * that hasn't left would bring a dead link. Each sending makes a new one, after what was there
   * ended here. A pause and a chosen day belong to the link, so they end too, and nothing in the
   * History says it apart.
   *
   * @param keepsVisits whether a browser that has it open can still hear what came of it, and
   *     nothing else: see {@link ReleaseNews}
   */
  private void endLink(Connection connection, UUID request, boolean keepsVisits)
      throws SQLException {
    // Before it ends, because afterwards nobody finds it. Whoever makes another one holds the pack.
    var current = links.current(connection, request);
    if (current.isPresent()) {
      var link = links.hold(connection, current.get().id()).orElseThrow();
      if (keepsVisits) {
        LinkVisits.forgetBrowsers(connection, link);
      } else {
        LinkVisits.endAll(connection, link);
      }
      codes.end(connection, AccessCodes.Purpose.OPEN_LINK, link.id());
    }
    links.endFor(connection, request);
    stopAsking(connection, request);
  }

  /** The Old Practice sent something, or can't any more. So no email asks it for the Record. */
  private void stopAsking(Connection connection, UUID request) throws SQLException {
    outbox.removeWaiting(connection, Outbox.Subject.request(request));
    ReminderRows.removeWaiting(connection, outbox, history, clock.instant(), request);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request SET paused_until = NULL, pause_reason = NULL, remind_on = NULL
            WHERE id = ? AND num_nonnulls(paused_until, remind_on) > 0\
            """)) {
      change.setObject(1, request);
      change.executeUpdate();
    }
  }

  /**
   * Writes in the History what became of the address that it was sent to: whether somebody wants to
   * replace it, whether that is over, or whether it was replaced. Then what is left of its link
   * ends too, although nothing has worked since. It says each thing once, and only what is so now,
   * so it doesn't matter how late this is or how often. The practice is held.
   *
   * <p>The entry isn't held, because every practice would wait for each of these. A mark that is
   * another one never comes back, and a hold that begins or ends now is noted the next time.
   */
  void noteAddress(Connection connection, UUID request) throws SQLException {
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return;
    }
    PackRows.hold(connection, pack.get());
    AddressNote before;
    boolean isReplaced;
    boolean isProposed;
    var at = clock.instant();
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.address_noted, NOT EXISTS (
                SELECT FROM transfers.directory_address a WHERE a.entry_id = r.entry_id
                  AND (a.mark = r.sent_mark OR transfers.is_confirmed_again(r.sent_mark, a.mark))),
              r.entry_id IN (%s)
            FROM transfers.request r WHERE r.id = ?
              AND (r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED')
                OR r.status = 'RECEIVED' AND %s)
            FOR NO KEY UPDATE OF r\
            """
                .formatted(Addresses.ON_HOLD, FilesStage.IS_FOR_ADDING))) {
      question.setObject(1, at.atOffset(ZoneOffset.UTC));
      question.setObject(2, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return;
        }
        before = Known.of(AddressNote.class, answer.getString(1));
        isReplaced = answer.getBoolean(2);
        isProposed = answer.getBoolean(3);
      }
    }
    AddressNote now;
    if (isReplaced) {
      now = AddressNote.REPLACED;
    } else if (!isProposed) {
      now = null;
    } else if (before != null) {
      // What was said when it began stays true, whatever became of the link meanwhile.
      now = before;
    } else {
      now =
          RequestRows.isOnHold(connection, request, at)
              ? AddressNote.ON_HOLD
              : AddressNote.NOT_HELD;
    }
    if (before == now) {
      return;
    }
    if (now == AddressNote.REPLACED) {
      if (RequestRows.statusOf(connection, request) == Status.RECEIVED) {
        // Nothing else would come after it, as a new sending does for one that hasn't arrived.
        endAdding(connection, Actor.JOB, request, false);
      } else {
        endLink(connection, request, false);
      }
    }
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.request SET address_noted = ? WHERE id = ?")) {
      change.setString(1, now == null ? null : now.name());
      change.setObject(2, request);
      change.executeUpdate();
    }
    drafts.forgetIfReplaced(connection, request);
    if (now == AddressNote.NOT_HELD || now == null && before == AddressNote.NOT_HELD) {
      return;
    }
    history.record(
        connection,
        switch (now) {
          case null -> HistoryEvent.ADDRESS_HOLD_ENDED;
          case ON_HOLD -> HistoryEvent.ADDRESS_ON_HOLD;
          case NOT_HELD -> throw new IllegalStateException("There is nothing to say");
          case REPLACED -> HistoryEvent.ADDRESS_REPLACED;
        },
        Actor.JOB,
        request);
  }

  /** What the History of a Request said last about its address. Nothing while all is well. */
  private enum AddressNote {
    ON_HOLD,
    /** Its link had ended or was locked when the hold began, so there is nothing to say. */
    NOT_HELD,
    REPLACED
  }

  /**
   * The Super Admin said that both entries are the same Old Practice, so the Requests of one
   * SigningPack go from the one that was merged to the one that stays. Nobody signs again. What was
   * signed still names the old entry, so the Request keeps that. The database checks all of it.
   *
   * <p>One stays where it is when another open one of the same form goes there already: Staff
   * decide which of the two they close. So do all of them when the form was signed, but doesn't say
   * yet that it names the old entry, because Staff haven't accepted it from the website.
   *
   * <p>The practice and both entries are held. It can be repeated.
   */
  void moveTo(Connection connection, UUID pack, UUID from, UUID to) throws SQLException {
    PackRows.hold(connection, pack);
    var isSigned = isSigned(connection, pack);
    var isNamed = isNamed(connection, pack, from);
    var changesForm = false;
    for (var one : holdForMove(connection, pack, from)) {
      var hasForm = one.isOnPaper() || isSigned;
      if (hasForm && !one.isOnPaper() && !isNamed) {
        continue;
      }
      if (one.wasSent()) {
        // Nothing is ever sent to an entry that waits, and the database refuses to move it.
        LOG.errorf("Request %s was sent to an entry that was merged, so it isn't moved", one.id());
        continue;
      }
      if (one.isOpen() && isOpenFor(connection, pack, to)) {
        continue;
      }
      try (var change =
          connection.prepareStatement(
              """
              UPDATE transfers.request SET entry_id = ?, named_as = ?, not_sent = NULL,
                sending_version = sending_version + 1
              WHERE id = ?\
              """)) {
        change.setObject(1, to);
        change.setObject(2, hasForm ? from : null, Types.OTHER);
        change.setObject(3, one.id());
        change.executeUpdate();
      }
      history.record(connection, HistoryEvent.RECIPIENT_MERGED, Actor.JOB, one.id());
      // The form doesn't name one that was closed.
      changesForm |= one.isOpen() && !hasForm;
    }
    if (changesForm) {
      // A form that is open names the old entry.
      PackRows.raiseVersion(connection, pack);
    }
  }

  private record ToMove(UUID id, boolean isOpen, boolean wasSent, boolean isOnPaper) {}

  private static List<ToMove> holdForMove(Connection connection, UUID pack, UUID from)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.id, r.status <> 'CLOSED', num_nonnulls(r.sent_to, r.sending_at) > 0,
              EXISTS (SELECT FROM transfers.paper_form f WHERE f.request_id = r.id)
            FROM transfers.request r WHERE (r.pack_id, r.entry_id) = (?, ?)
            ORDER BY r.id FOR NO KEY UPDATE OF r\
            """)) {
      question.setObject(1, pack);
      question.setObject(2, from);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<ToMove>();
        while (answer.next()) {
          found.add(
              new ToMove(
                  answer.getObject(1, UUID.class),
                  answer.getBoolean(2),
                  answer.getBoolean(3),
                  answer.getBoolean(4)));
        }
        return found;
      }
    }
  }

  private static boolean isNamed(Connection connection, UUID pack, UUID entry) throws SQLException {
    return hasRow(
        connection,
        "SELECT FROM transfers.signed_recipient WHERE (pack_id, entry_id) = (?, ?)",
        pack,
        entry);
  }

  private static boolean isOpenFor(Connection connection, UUID pack, UUID entry)
      throws SQLException {
    return hasRow(
        connection,
        """
        SELECT FROM transfers.request WHERE (pack_id, entry_id) = (?, ?) AND status <> 'CLOSED'\
        """,
        pack,
        entry);
  }

  private static boolean hasRow(Connection connection, String sql, UUID pack, UUID entry)
      throws SQLException {
    try (var question = connection.prepareStatement(sql)) {
      question.setObject(1, pack);
      question.setObject(2, entry);
      try (var answer = question.executeQuery()) {
        return answer.next();
      }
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
   * the entry is merged with another one later, this stays as it is: see {@link #moveTo}.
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

  private static OffsetDateTime signBy(Connection connection, Instant start) throws SQLException {
    return after(connection, start, Setting.REQUEST_TO_SIGN);
  }

  /** Of a Request that was signed, on a screen or on paper. */
  static OffsetDateTime sendBy(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT coalesce("
                + PaperFormRows.SIGNED_AT
                + """
                , p.signed_at)
                FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
                WHERE r.id = ?\
                """)) {
      question.setObject(1, request);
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

  /** How many wait for what this setting gives a time for, and still have some of it. */
  int countOpen(Connection connection, Setting setting) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT count(*) FROM (" + openWith(setting) + ") open")) {
      question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getInt(1);
      }
    }
  }

  /**
   * Those whose deadline of this setting counts, with its start, its end as it is stored, and as it
   * is: the time to sign is longer by the time that the practice was suspended. Not one that is
   * over, which only waits for the job to close it, or that an older release gave no end. For a
   * link, four more columns say what keeps it from ending sooner.
   */
  private static String openWith(Setting setting) {
    return switch (setting) {
      case REQUEST_TO_SIGN ->
          """
          SELECT r.id, r.pack_id, r.status_since, r.sign_by, e.real_end
          FROM transfers.request r, (SELECT ?::timestamptz AS moment) now,
            core.end_with_stops(r.status_since, r.sign_by, moment) AS e (real_end)
          WHERE r.status = 'WAITING_FOR_SIGNATURE' AND e.real_end > moment\
          """;
      case REQUEST_TO_SEND ->
          """
          SELECT r.id, r.pack_id, coalesce(%s, p.signed_at), r.send_by, r.send_by
          FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
          WHERE r.status = 'READY_TO_SEND' AND r.send_by > ?\
          """
              .formatted(PaperFormRows.SIGNED_AT);
      // Its newest one, which works or can again. Not one that the next sending is about to end.
      case UPLOAD_LINK ->
          """
          SELECT r.id, r.pack_id, g.made_at, g.expires_at, e.real_end,
            coalesce(r.link_end_set_at >= g.made_at, false), r.paused_until, %s, d.state
          FROM transfers.request r JOIN transfers.directory_entry d ON d.id = r.entry_id
            JOIN core.access_grant g ON g.subject_id = r.id AND g.purpose = 'UPLOAD'
              AND g.ended_at IS NULL
            CROSS JOIN (SELECT ?::timestamptz AS moment) now
            CROSS JOIN LATERAL core.end_with_stops(g.made_at, g.expires_at, moment, g.basis)
              AS e (real_end)
          WHERE %s AND r.sending_at IS NULL AND e.real_end > moment\
          """
              .formatted(ReminderRows.STILL_ASKED_ON, LinkDeadlines.CAN_EXPIRE_SQL);
      default -> throw new IllegalArgumentException(setting + " gives open Requests no deadline");
    };
  }

  /**
   * What keeps a link from ending sooner.
   *
   * @param isSetByPerson whether somebody of the practice gave this link more time
   * @param pausedUntil or null, and so is the next one
   * @param askedOn the day of a reminder that the Old Practice asked for
   */
  private record OfLink(
      boolean isSetByPerson, LocalDate pausedUntil, LocalDate askedOn, AustralianState state) {}

  /**
   * @param stored its end without the time that the practice was suspended
   * @param link null unless it is about the time of a link
   */
  private record Open(
      UUID id, UUID pack, Instant started, Instant stored, Instant end, OfLink link) {
    static Open of(ResultSet answer, Setting setting) throws SQLException {
      return new Open(
          answer.getObject(1, UUID.class),
          answer.getObject(2, UUID.class),
          answer.getObject(3, OffsetDateTime.class).toInstant(),
          answer.getObject(4, OffsetDateTime.class).toInstant(),
          answer.getObject(5, OffsetDateTime.class).toInstant(),
          setting == Setting.UPLOAD_LINK
              ? new OfLink(
                  answer.getBoolean(6),
                  answer.getObject(7, LocalDate.class),
                  answer.getObject(8, LocalDate.class),
                  AustralianState.valueOf(answer.getString(9)))
              : null);
    }

    /** With the times of its link as it was found while it was held. */
    Open with(UploadLinks.Link held) {
      return new Open(id, pack, held.madeAt(), held.storedEnd(), held.until(), link);
    }

    /**
     * All of it lies between the start and now, so it is the same for every end that isn't over.
     */
    Duration suspended() {
      return Duration.between(stored, end);
    }
  }

  /**
   * What a new value means for each one, with the other settings of now.
   *
   * @param longest how long a link may work at most
   * @param afterPause for how many days it works after a pause
   * @param warning how long before its end the practice is told
   * @param hour of the reminders
   */
  private record NewTime(
      Period time,
      ZoneId zone,
      Instant now,
      Period longest,
      int afterPause,
      Period warning,
      int hour) {

    static NewTime of(Connection connection, Setting setting, int value, Instant now)
        throws SQLException {
      return new NewTime(
          SettingValues.periodOf(setting, value),
          TimeZones.zone(connection),
          now,
          SettingValues.period(connection, Setting.LONGEST_LINK),
          SettingValues.period(connection, Setting.LINK_AFTER_PAUSE).getDays(),
          SettingValues.period(connection, Setting.UPLOAD_LINK_WARNING),
          SettingValues.count(connection, Setting.REMINDER_HOUR));
    }

    Instant endOf(Open one) {
      var wanted = TimeZones.after(zone, one.started(), time).plus(one.suspended());
      return one.link() == null
          ? newEnd(wanted, one.end(), now)
          : endOfLink(one, one.link(), wanted);
    }

    /**
     * As for the others, and never longer than any link may work. What a person gave it stays. A
     * sooner end leaves the time that {@link LinkEnds#soonest} wants.
     */
    private Instant endOfLink(Open one, OfLink link, Instant wanted) {
      var end = one.end();
      if (link.isSetByPerson() && wanted.isBefore(end)) {
        return end;
      }
      var ends = endsOf(one);
      var next = earlier(newEnd(wanted, end, now), later(ends.longestEnd(), end));
      if (!next.isBefore(end)) {
        return next;
      }
      var soonest = ends.soonest(now, warning, link.pausedUntil(), link.askedOn());
      return later(next, earlier(soonest, end));
    }

    /** Of its link, as it is now. */
    LinkEnds endsOf(Open one) {
      return new LinkEnds(
          one.started(),
          one.end(),
          one.suspended(),
          longest,
          afterPause,
          zone,
          ReminderTimes.in(one.link().state(), hour));
    }

    private static Instant earlier(Instant one, Instant other) {
      return one.isBefore(other) ? one : other;
    }

    private static Instant later(Instant one, Instant other) {
      return one.isAfter(other) ? one : other;
    }

    boolean givesAnotherDay(Open one) {
      return !dayOf(endOf(one)).equals(dayOf(one.end()));
    }

    LocalDate dayOf(Instant moment) {
      return LocalDate.ofInstant(moment, zone);
    }

    /** The same from another moment on. */
    NewTime at(Instant moment) {
      return new NewTime(time, zone, moment, longest, afterPause, warning, hour);
    }
  }

  /**
   * Because a person wants a new value to count for what is open, too. The practice is held. None
   * ends sooner than {@link #SOONEST} because of it, unless it would have done so anyway. Only what
   * gets another day is changed, so one that began with the new value stays as it is, and it can be
   * repeated until nothing is left.
   */
  OpenWork.Part changeDeadlines(Connection connection, Actor actor, Setting setting, int value)
      throws SQLException {
    var now = clock.instant();
    var wanted = NewTime.of(connection, setting, value, now);
    var isForLinks = setting == Setting.UPLOAD_LINK;
    var most = isForLinks ? MOST_LINKS_AT_ONCE : MOST_AT_ONCE;
    var found = new ArrayList<Open>();
    try (var question =
        connection.prepareStatement(openWith(setting) + " ORDER BY r.pack_id, r.id")) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        while (found.size() <= most && answer.next()) {
          var one = Open.of(answer, setting);
          if (wanted.givesAnotherDay(one)) {
            found.add(one);
          }
        }
      }
    }
    var changed = 0;
    var shared = isForLinks && !found.isEmpty() ? ReminderPlans.Shared.of(connection) : null;
    for (var one : found.subList(0, Math.min(found.size(), most))) {
      PackRows.hold(connection, one.pack());
      if (changeDeadline(connection, actor, setting, one.id(), wanted, shared)) {
        changed++;
      }
    }
    return new OpenWork.Part(changed, found.size() > most);
  }

  /**
   * @param shared for the reminders, or null when it isn't about links
   */
  private boolean changeDeadline(
      Connection connection,
      Actor actor,
      Setting setting,
      UUID request,
      NewTime wanted,
      ReminderPlans.Shared shared)
      throws SQLException {
    Open one;
    try (var question =
        connection.prepareStatement(openWith(setting) + " AND r.id = ? FOR NO KEY UPDATE OF r")) {
      question.setObject(1, wanted.now().atOffset(ZoneOffset.UTC));
      question.setObject(2, request);
      try (var answer = question.executeQuery()) {
        // It went on meanwhile.
        if (!answer.next()) {
          return false;
        }
        one = Open.of(answer, setting);
      }
    }
    if (one.link() != null) {
      return changeLink(connection, actor, one, wanted, shared);
    }
    if (!wanted.givesAnotherDay(one)) {
      return false;
    }
    var next = wanted.endOf(one);
    moveDeadline(connection, setting, one, next);
    recordDeadline(connection, actor, one, wanted, next);
    return true;
  }

  private void recordDeadline(
      Connection connection, Actor actor, Open one, NewTime wanted, Instant next)
      throws SQLException {
    history.record(
        connection,
        HistoryEvent.REQUEST_DEADLINE_CHANGED,
        actor,
        one.id(),
        Detail.changed(Detail.Name.DEADLINE, wanted.dayOf(one.end()), wanted.dayOf(next)));
  }

  /**
   * False when it ended meanwhile or keeps its day. A hold that goes on adds time at every moment,
   * so what was read before the link was held would take some of it away.
   */
  private boolean changeLink(
      Connection connection, Actor actor, Open found, NewTime wanted, ReminderPlans.Shared shared)
      throws SQLException {
    var current = links.current(connection, found.id());
    var held =
        current.isEmpty()
            ? Optional.<UploadLinks.Link>empty()
            : links.hold(connection, current.get().id());
    if (held.isEmpty() || held.get().isOver()) {
      return false;
    }
    var one = found.with(held.get());
    var fromNow = wanted.at(clock.instant());
    if (!fromNow.givesAnotherDay(one)) {
      return false;
    }
    var next = fromNow.endOf(one);
    moveLink(connection, held.get(), fromNow.endsOf(one), next, shared);
    recordDeadline(connection, actor, one, fromNow, next);
    return true;
  }

  private static void moveDeadline(Connection connection, Setting setting, Open one, Instant next)
      throws SQLException {
    var isToSign = setting == Setting.REQUEST_TO_SIGN;
    try (var change =
        connection.prepareStatement(
            isToSign
                ? "UPDATE transfers.request SET sign_by = ? WHERE id = ?"
                // The practice is warned again, about the new day.
                : "UPDATE transfers.request SET send_by = ?, warned_at = NULL WHERE id = ?")) {
      // Without that time, which is added whenever it is read.
      change.setObject(1, next.minus(one.suspended()).atOffset(ZoneOffset.UTC));
      change.setObject(2, one.id());
      change.executeUpdate();
    }
    if (!isToSign) {
      Outbox.remove(connection, Outbox.Subject.endingRequest(one.id()));
    }
  }

  /**
   * The only place where the end of a link moves. The practice is warned again, about the new day.
   * With a later one, the usual reminders that had run out come back, as far as they can.
   * Everything is held.
   *
   * @param link as it was found while it was held
   * @param ends of this link, from the same moment
   * @param shared for the reminders
   */
  private void moveLink(
      Connection connection,
      UploadLinks.Link link,
      LinkEnds ends,
      Instant next,
      ReminderPlans.Shared shared)
      throws SQLException {
    var request = link.subject();
    if (next.isAfter(link.until())) {
      renewReminders(connection, request, ends, shared);
    }
    links.moveEnd(connection, link, next);
    Outbox.remove(connection, Outbox.Subject.endingLink(request));
    forgetWarning(connection, request);
  }

  /**
   * @param ends of the link before it moves
   */
  private void renewReminders(
      Connection connection, UUID request, LinkEnds ends, ReminderPlans.Shared shared)
      throws SQLException {
    if (!ReminderRows.hasChosenOrRunOut(connection, request)) {
      // Nothing was missed, and nothing has to begin again.
      return;
    }
    var plan = plans.of(connection, request, shared);
    if (plan.isEmpty()) {
      return;
    }
    var startsAgain = ReminderPlans.canStartAgain(connection, request, plan.get(), ends);
    if (plan.get().missedOn() != null) {
      // Otherwise a longer link would bring a reminder for a day that is over.
      dropChosen(connection, request, plan.get());
    }
    if (startsAgain) {
      startRemindersAgain(connection, request);
    }
  }

  /** No email has said when its link ends, or what it said isn't so any more. */
  private static void forgetWarning(Connection connection, UUID request) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.request SET link_warned_for = NULL WHERE id = ?")) {
      change.setObject(1, request);
      change.executeUpdate();
    }
  }

  /**
   * @param wanted by the new value
   * @param end so far. One that is over stays over
   */
  static Instant newEnd(Instant wanted, Instant end, Instant now) {
    if (!end.isAfter(now)) {
      return end;
    }
    var soonest = now.plus(SOONEST);
    if (wanted.isAfter(end)) {
      return wanted.isAfter(soonest) ? wanted : soonest;
    }
    // What would end before that anyway isn't made longer by a shorter time.
    var latest = end.isBefore(soonest) ? end : soonest;
    return wanted.isAfter(latest) ? wanted : latest;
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
   * The same for a link, with the end that the email is about, as it is stored with the link. The
   * History says it, so that the practice can see that it was told.
   *
   * @param day on which the time is over, as the email says it
   */
  void noteLinkWarned(Connection connection, UUID request, Instant storedEnd, LocalDate day)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.request SET link_warned_at = ?, link_warned_for = ? WHERE id = ?")) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, storedEnd.atOffset(ZoneOffset.UTC));
      change.setObject(3, request);
      change.executeUpdate();
    }
    history.record(
        connection,
        HistoryEvent.LINK_END_WARNED,
        Actor.JOB,
        request,
        Detail.changed(Detail.Name.DEADLINE, null, day));
  }

  /**
   * The time after the last reminder is over, and nobody answered. It is held already.
   *
   * @param areWanted whether the practice sends any
   */
  void noteRanOut(Connection connection, UUID request, boolean areWanted) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.request SET reminders_ran_out_at = ? WHERE id = ?")) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, request);
      change.executeUpdate();
    }
    history.record(
        connection,
        areWanted ? HistoryEvent.REMINDERS_RAN_OUT : HistoryEvent.ANSWER_TIME_OVER,
        Actor.JOB,
        request);
  }

  /**
   * No usual reminder comes before this day. One that waits is removed, and doesn't count. One that
   * the Old Practice asked for still comes. {@link ReminderDates} has checked the day, and holds
   * everything.
   *
   * @param before the day of a pause that lasts, or null
   * @param reason or null. It goes nowhere else, and never in the History
   * @param startsAgain whether those that have run out come back, because its link gets longer
   */
  void pause(
      Connection connection,
      Actor actor,
      UUID request,
      LocalDate before,
      LocalDate until,
      String reason,
      boolean startsAgain)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request
            SET paused_until = ?, pause_reason = ?,
              reminders_ran_out_at = CASE WHEN NOT ? THEN reminders_ran_out_at END
            WHERE id = ?\
            """)) {
      change.setObject(1, until);
      change.setString(2, reason);
      change.setBoolean(3, startsAgain);
      change.setObject(4, request);
      change.executeUpdate();
    }
    ReminderRows.removeUsualWaiting(connection, outbox, history, clock.instant(), request);
    history.record(
        connection,
        HistoryEvent.REMINDERS_PAUSED,
        actor,
        request,
        Detail.changed(Detail.Name.DEADLINE, before, until));
  }

  /** Before its day. It brings no reminder sooner than without the pause. */
  void endPause(Connection connection, Actor actor, UUID request, LocalDate before)
      throws SQLException {
    forgetPause(connection, request);
    history.record(
        connection,
        HistoryEvent.PAUSE_ENDED,
        actor,
        request,
        Detail.changed(Detail.Name.DEADLINE, before, null));
  }

  /** With its reason, which nobody can see any more once its day has come. It is held already. */
  void forgetPause(Connection connection, UUID request) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.request SET paused_until = NULL, pause_reason = NULL WHERE id = ?")) {
      change.setObject(1, request);
      change.executeUpdate();
    }
  }

  /**
   * The reminder that the Old Practice asked for can't come any more. Then no other one can come
   * either, so Staff must phone. Everything is held.
   */
  void dropChosen(Connection connection, UUID request, ReminderPlan plan) throws SQLException {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    boolean hadRunOut;
    try (var change =
        connection.prepareStatement(
            """
            UPDATE transfers.request r SET remind_on = NULL,
              reminders_ran_out_at = CASE WHEN ? THEN coalesce(r.reminders_ran_out_at, ?)
                ELSE r.reminders_ran_out_at END
            FROM transfers.request before WHERE r.id = ? AND before.id = r.id
            RETURNING before.reminders_ran_out_at IS NOT NULL\
            """)) {
      change.setBoolean(1, plan.hasRunOut());
      change.setObject(2, now);
      change.setObject(3, request);
      try (var answer = change.executeQuery()) {
        answer.next();
        hadRunOut = answer.getBoolean(1);
      }
    }
    var day = plan.missedOn();
    if (!day.isAfter(plan.today()) && !ReminderRows.wasMadeFor(connection, request, day)) {
      history.record(
          connection,
          HistoryEvent.REMINDER_NEVER_LEFT,
          Actor.JOB,
          request,
          Detail.changed(Detail.Name.DEADLINE, null, day));
    }
    if (plan.hasRunOut() && !hadRunOut && plan.shown().most() == 0) {
      history.record(connection, HistoryEvent.ANSWER_TIME_OVER, Actor.JOB, request);
    }
  }

  /**
   * The Old Practice wants to be reminded on this day. Whatever waits is removed, so no other one
   * comes before it. Those that have run out stay so. As with a pause, {@link ReminderDates} has
   * checked the day.
   *
   * @param before the day that was chosen and is still to come, or null
   */
  void chooseReminder(Connection connection, UUID request, LocalDate before, LocalDate day)
      throws SQLException {
    try (var change =
        connection.prepareStatement("UPDATE transfers.request SET remind_on = ? WHERE id = ?")) {
      change.setObject(1, day);
      change.setObject(2, request);
      change.executeUpdate();
    }
    ReminderRows.removeWaiting(connection, outbox, history, clock.instant(), request);
    history.record(
        connection,
        HistoryEvent.REMINDER_CHOSEN,
        Actor.VISITOR,
        request,
        Detail.changed(Detail.Name.DEADLINE, before, day));
  }

  /**
   * The only way for a person to give an Upload Link more time. It stays the same link, for whoever
   * has it. The practice is warned again before the new end. The practice, the pack, the Request
   * and the link are held.
   *
   * @param link as it was found while it was held
   * @param ends of this link, from the same moment
   * @param newEnd with everything that was added for a suspension or a hold until now
   * @param zone in which the page showed both days to that person
   * @throws IllegalArgumentException when the link is over, or would work too long, or no longer
   *     than before. Then nothing was changed
   */
  void extendLink(
      Connection connection,
      Actor actor,
      UploadLinks.Link link,
      LinkEnds ends,
      Instant newEnd,
      ZoneId zone)
      throws SQLException {
    if (newEnd.isAfter(ends.longestEnd())) {
      throw new IllegalArgumentException("No link may work that long");
    }
    if (!newEnd.isAfter(link.until())) {
      throw new IllegalArgumentException("More time is a later end");
    }
    moveLink(connection, link, ends, newEnd, ReminderPlans.Shared.of(connection));
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.request SET link_end_set_at = ? WHERE id = ?")) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, link.subject());
      change.executeUpdate();
    }
    history.record(
        connection,
        HistoryEvent.LINK_EXTENDED,
        actor,
        link.subject(),
        Detail.changed(
            Detail.Name.DEADLINE,
            LocalDate.ofInstant(ends.end(), zone),
            LocalDate.ofInstant(newEnd, zone)));
  }

  /** A longer link brings back the usual reminders that had run out. It is held already. */
  void startRemindersAgain(Connection connection, UUID request) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.request SET reminders_ran_out_at = NULL WHERE id = ?")) {
      change.setObject(1, request);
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
    outbox.removeWaiting(connection, Outbox.Subject.formToSign(pack));
    for (var request : waiting) {
      change(connection, actor, request, Status.READY_TO_SEND, null);
    }
  }

  /**
   * One Request was signed on paper, so this one is ready to be sent, and nothing else of its pack
   * changes. Every way to sign the others on a screen ends, because the form that is open there
   * names this one, too. Staff then show another code, or email another link. The pack is held, and
   * so are its Requests.
   *
   * @param form that is the only one of this Request from now on
   */
  void signOnPaper(
      Connection connection, Actor actor, UUID pack, UUID request, PaperFormRows.Confirmed form)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE transfers.signing_pack SET frozen_at = ? WHERE id = ? AND frozen_at IS NULL")) {
      change.setObject(1, form.at().atOffset(ZoneOffset.UTC));
      change.setObject(2, pack);
      change.executeUpdate();
    }
    PaperFormRows.add(connection, request, form);
    change(connection, actor, request, Status.READY_TO_SEND, null);
    // A form that is open names it.
    PackRows.raiseVersion(connection, pack);
    grants.endFor(connection, pack, Grants.EndReason.SIGNED_ON_PAPER, actor);
    outbox.removeWaiting(connection, Outbox.Subject.formToSign(pack));
  }

  private static boolean isFrozen(Connection connection, UUID pack) throws SQLException {
    return isTrue(
        connection, "SELECT frozen_at IS NOT NULL FROM transfers.signing_pack WHERE id = ?", pack);
  }

  /** On a screen. */
  private static boolean isSigned(Connection connection, UUID pack) throws SQLException {
    return isTrue(
        connection, "SELECT signed_at IS NOT NULL FROM transfers.signing_pack WHERE id = ?", pack);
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
  record Held(Status status, OffsetDateTime since, ClosedReason reason, OffsetDateTime sendBy) {}

  /** Whoever changes one holds its pack before. It stays as it is until the transaction ends. */
  static Held hold(Connection connection, UUID request) throws SQLException {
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
