package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.Role;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.jboss.logging.Logger;

/**
 * Sends a Request to its Old Practice (FR-9), for the first time, or again after it was refused or
 * the address changed. "Send" only writes down when it leaves, so that anybody of the practice can
 * undo it. When the seconds are over, {@link #runDue} believes nothing from before: it asks every
 * condition again, and sends in the same transaction, or says why not.
 *
 * <p>Locks are taken in the order practice, entry of the Directory, SigningPack, Request.
 */
@ApplicationScoped
public class Sendings {

  private static final Logger LOG = Logger.getLogger(Sendings.class);

  /** For the log. */
  private static final String WHAT = "The sending of a Request";

  private static final Duration DAY = Duration.ofDays(1);

  /** So that the emails, which use the same thread, never wait long. */
  private static final Duration LONGEST_RUN = Duration.ofMinutes(1);

  /** After a try that failed by our own fault. The others come first. */
  private static final Duration NEXT_TRY = Duration.ofMinutes(1);

  /** Then somebody must hear of it. Only a try that could be written down counts. */
  private static final int MOST_TRIES = 10;

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final RequestEmails emails;
  private final UploadLinks links;
  private final Gate gate;
  private final Clock clock;
  private volatile boolean stopping;

  public Sendings(
      Transactions transactions,
      RequestLifecycle lifecycle,
      RequestEmails emails,
      UploadLinks links,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.emails = emails;
    this.links = links;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * It leaves in some seconds. Pressed twice, or again because the answer was lost, it is the same
   * sending.
   *
   * @param action {@link Action#SEND_REQUEST} for the first time, or {@link
   *     Action#SEND_REQUEST_AGAIN}. When the Request needs the other one, the page was an old one
   * @param address that the page showed
   * @param version as above, see {@link OpenedRequest.Sending}
   * @param confirmed the entry of the Directory that stays, when the person confirmed that they saw
   *     it beside the other one that the form names, or null. That is D-88, open: before it is sent
   *     the first time, and never told to the Patient
   */
  public SendingResult send(
      PracticeScope scope,
      SignedIn who,
      Action action,
      UUID request,
      String address,
      boolean isUrgent,
      int version,
      UUID confirmed) {
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection -> {
          PracticeLock.hold(connection, clock, who, action);
          // Also for one whose Patient only wrote which Old Practice it is, which has no entry.
          if (RequestRows.isFromWebsite(connection, request)) {
            return new SendingResult.NotChecked();
          }
          var found = hold(connection, request);
          // The time of the session can have ended in the wait.
          PracticeLock.check(connection, clock, who, action);
          if (found.isEmpty()) {
            return new SendingResult.NotFound();
          }
          var now = found.get();
          if (now.status() == null || now.status() == Status.WAITING_FOR_SIGNATURE) {
            return new SendingResult.ChangedMeanwhile();
          }
          if (now.status().isFinished()) {
            return new SendingResult.Ended();
          }
          if (!now.status().canBeSent()) {
            return new SendingResult.Sent();
          }
          var pack = PackRows.read(connection, now.pack()).orElseThrow();
          var conditions = SendingConditions.of(connection, pack, request, clock.instant());
          if (conditions.isDone(now.status(), now.sentMark())) {
            return now.status() == Status.SENT && now.wasSentLike(address, isUrgent)
                ? new SendingResult.Done()
                : new SendingResult.Sent();
          }
          if (action != actionAt(now.status())) {
            return new SendingResult.ChangedMeanwhile();
          }
          if (now.isPending() && now.isLike(address, isUrgent)) {
            return new SendingResult.Done();
          }
          if (now.isPending() || now.version() != version) {
            return new SendingResult.ChangedMeanwhile();
          }
          if (!conditions.missing().isEmpty()) {
            return new SendingResult.Missing(conditions.missing());
          }
          if (!conditions.address().equals(address)) {
            return new SendingResult.AddressChanged();
          }
          if (now.status() == Status.READY_TO_SEND
              && !now.entry().equals(RequestRows.entryOnForm(connection, request))
              && !now.entry().equals(confirmed)) {
            return new SendingResult.NotConfirmed();
          }
          var wait = waitUntil(connection, request);
          if (wait.isPresent()) {
            return new SendingResult.Limit(wait.get());
          }
          var at = clock.instant().plus(SettingValues.time(connection, Setting.TIME_TO_UNDO));
          lifecycle.startSending(connection, who.person(), request, at, address, isUrgent);
          return new SendingResult.Done();
        });
  }

  /**
   * What sending it is for the gate. The first time is new work, which can be stopped without
   * stopping what is open. Only the status says which it is, and never whoever asks.
   *
   * @param status one that {@link Status#canBeSent}
   */
  static Action actionAt(Status status) {
    return status == Status.READY_TO_SEND ? Action.SEND_REQUEST : Action.SEND_REQUEST_AGAIN;
  }

  /** The later end of both limits: of pressing, which stops programs, and of what has left. */
  Optional<Instant> waitUntil(Connection connection, UUID request) throws SQLException {
    var pressed =
        History.nthLast(
            connection,
            request,
            List.of(HistoryEvent.SENDING_STARTED),
            SettingValues.count(connection, Setting.SENDINGS_PER_DAY));
    var left =
        nthLastSent(connection, request, SettingValues.count(connection, Setting.SENT_PER_DAY));
    return Stream.of(pressed, left)
        .flatMap(Optional::stream)
        .max(Comparator.naturalOrder())
        .map(last -> last.plus(DAY))
        .filter(next -> clock.instant().isBefore(next));
  }

  /**
   * Whatever it was sent for: first, to another address, after an answer, or opened again. One
   * whose email was removed before it left, or that the provider never tried, doesn't count. One
   * that failed does, because it can have arrived all the same.
   */
  private static Optional<Instant> nthLastSent(Connection connection, UUID request, int place)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT s.sent_at FROM transfers.request_sending s
              JOIN core.email e ON e.grant_id = s.grant_id AND e.template = 'REQUEST'
            WHERE s.request_id = ? AND e.report IS DISTINCT FROM 'NOT_TRIED'
            ORDER BY s.sent_at DESC OFFSET ? LIMIT 1\
            """)) {
      question.setObject(1, request);
      question.setInt(2, place - 1);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(answer.getObject(1, OffsetDateTime.class).toInstant())
            : Optional.empty();
      }
    }
  }

  /**
   * Whoever of the practice pressed "Send", anybody else can undo it, also after the seconds until
   * it has really left.
   *
   * @param version of the sending that the page showed, so that a late answer never undoes a newer
   *     one
   */
  public SendingResult undo(PracticeScope scope, SignedIn who, UUID request, int version) {
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.UNDO_SENDING);
          if (RequestRows.isFromWebsite(connection, request)) {
            return new SendingResult.ChangedMeanwhile();
          }
          var found = hold(connection, request);
          PracticeLock.check(connection, clock, who, Action.UNDO_SENDING);
          if (found.isEmpty()) {
            return new SendingResult.NotFound();
          }
          var now = found.get();
          if (now.status() != null && now.status().isFinished()) {
            return new SendingResult.Ended();
          }
          if (now.status() == null || !now.status().canBeSent()) {
            return new SendingResult.Sent();
          }
          if (!now.isPending()) {
            // Again, because the answer was lost, or a colleague did it. Or it has left.
            return now.status().isWaitingForAnswer() && hasLeftSince(connection, request)
                ? new SendingResult.Sent()
                : new SendingResult.Done();
          }
          if (now.version() != version) {
            return new SendingResult.ChangedMeanwhile();
          }
          lifecycle.undoSending(connection, who.person(), request);
          return new SendingResult.Done();
        });
  }

  /**
   * Whether the last thing that came of "Send" is that it left, and not that it didn't. Each time
   * that it leaves, it gets another link.
   */
  private static boolean hasLeftSince(Connection connection, UUID request) throws SQLException {
    var ended = List.of(HistoryEvent.SENDING_UNDONE, HistoryEvent.SENDING_STOPPED);
    var stopped = History.nthLast(connection, request, ended, 1);
    try (var question =
        connection.prepareStatement(
            "SELECT max(made_at) FROM core.access_grant WHERE subject_id = ? AND purpose = 'UPLOAD'")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        var left = answer.getObject(1, OffsetDateTime.class);
        return stopped.isEmpty() || left != null && stopped.get().isBefore(left.toInstant());
      }
    }
  }

  /** The one under way is finished, and no other one begins. */
  public void stop() {
    stopping = true;
  }

  /**
   * Each one in its own transaction, so that none waits for another one's failure. It ends early
   * when the server stops or when it takes long. The rest stays due.
   */
  public void runDue() {
    var end = clock.instant().plus(LONGEST_RUN);
    var due = transactions.run(PracticeScope.NONE, this::due);
    for (var one : due) {
      if (stopping || !clock.instant().isBefore(end)) {
        return;
      }
      try {
        LimitedTime.run(
            transactions,
            one.scope(),
            WHAT,
            connection -> {
              act(connection, one.id());
              return null;
            });
      } catch (RuntimeException e) {
        // Nothing of it happened, so it is still due.
        LOG.errorf("Request %s couldn't be sent: %s", one.id(), ErrorSummary.of(e));
        noteFailure(one);
      }
    }
  }

  /**
   * When not even this works, the database is away, and that try doesn't count. After too many
   * tries it stops, in a transaction of its own: it is behind the others already, even when this
   * fails too.
   */
  private void noteFailure(Lookups.Due one) {
    try {
      var delayed = LimitedTime.run(transactions, one.scope(), WHAT, c -> delay(c, one.id()));
      if (delayed.isPresent() && delayed.get().tries() + 1 >= MOST_TRIES) {
        LimitedTime.run(
            transactions, one.scope(), WHAT, c -> giveUp(c, one.id(), delayed.get().version()));
      }
    } catch (RuntimeException e) {
      LOG.errorf(
          "That Request %s failed couldn't be written down: %s", one.id(), ErrorSummary.of(e));
    }
  }

  /** What it was before, or nothing when it was undone or sent again since it failed. */
  private Optional<Held> delay(Connection connection, UUID request) throws SQLException {
    PracticeLock.hold(connection);
    var now = clock.instant();
    var found = hold(connection, request);
    if (found.isEmpty() || !found.get().isPending() || now.isBefore(found.get().next())) {
      return Optional.empty();
    }
    lifecycle.delaySending(connection, request, now.plus(NEXT_TRY));
    return found;
  }

  private Void giveUp(Connection connection, UUID request, int version) throws SQLException {
    PracticeLock.hold(connection);
    var found = hold(connection, request);
    if (found.isPresent() && found.get().isPending() && found.get().version() == version) {
      lifecycle.stopSending(connection, request, NotSent.OUR_FAULT);
    }
    return null;
  }

  private List<Lookups.Due> due(Connection connection) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT found_id, found_practice_id FROM transfers.find_due_sendings(?)")) {
      question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Lookups.Due>();
        while (answer.next()) {
          found.add(
              new Lookups.Due(
                  answer.getObject(1, UUID.class),
                  PracticeScope.of(answer.getObject(2, UUID.class))));
        }
        return found;
      }
    }
  }

  private void act(Connection connection, UUID request) throws SQLException {
    PracticeLock.hold(connection);
    var found = hold(connection, request);
    if (found.isEmpty() || !found.get().isPending()) {
      return;
    }
    var now = found.get();
    var moment = clock.instant();
    if (moment.isBefore(now.next())) {
      // It was undone and sent again since the list was made.
      return;
    }
    var why = whyNot(connection, now, request, moment);
    if (why != null) {
      lifecycle.stopSending(connection, request, why);
      return;
    }
    leave(connection, Actor.JOB, now.by(), request, moment);
  }

  /**
   * It goes to the Old Practice now, with a new link that works for the whole time. Whoever asks
   * holds everything, and has asked every condition.
   *
   * @param by whose link it is
   */
  void leave(Connection connection, Actor actor, UUID by, UUID request, Instant moment)
      throws SQLException {
    lifecycle.change(connection, actor, request, Status.SENT, null);
    var until = endOfLink(connection, moment);
    var grant = links.make(connection, request, by, until, RequestRows.markOf(connection, request));
    emails.add(connection, request, grant, until);
    BlockedRows.noteAsked(connection, request);
  }

  /** When a link ends that is made at this moment. */
  static Instant endOfLink(Connection connection, Instant moment) throws SQLException {
    // The practice may have chosen more than the Super Admin allows since then.
    var days =
        Math.min(
            SettingValues.period(connection, Setting.UPLOAD_LINK).getDays(),
            SettingValues.period(connection, Setting.LONGEST_LINK).getDays());
    return TimeZones.after(connection, moment, Period.ofDays(days));
  }

  /** Null when nothing is in the way. */
  private NotSent whyNot(Connection connection, Held now, UUID request, Instant moment)
      throws SQLException {
    var sender = sender(connection, now.by());
    if (sender.isEmpty()) {
      return NotSent.SENDER_LEFT;
    }
    var refused = NotSent.of(gate.decide(sender.get(), actionAt(now.status())));
    if (refused != null) {
      return refused;
    }
    var pack = PackRows.read(connection, now.pack()).orElseThrow();
    var conditions = SendingConditions.of(connection, pack, request, moment);
    if (!conditions.missing().isEmpty()) {
      return NotSent.of(conditions.missing().iterator().next());
    }
    return conditions.address().equals(now.to()) ? null : NotSent.ADDRESS_CHANGED;
  }

  /** Whoever pressed, as they are now. They may have signed out, which changes nothing. */
  private static Optional<Caller> sender(Connection connection, UUID person) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT role FROM core.person WHERE id = ? AND removed_at IS NULL AND reset_at IS NULL")) {
      question.setObject(1, person);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Caller.Person(
                    person, Role.valueOf(answer.getString(1)), PracticeStates.current(connection)))
            : Optional.empty();
      }
    }
  }

  /**
   * @param status null when only a later release knows it
   * @param at when it leaves, or null when nobody has pressed. As with the next three
   * @param next when it is tried. Later than that, after a try that failed
   * @param sentTo where it went the last time, or null. As with the next two
   */
  record Held(
      UUID entry,
      UUID pack,
      Status status,
      int version,
      Instant at,
      Instant next,
      UUID by,
      String to,
      boolean isUrgent,
      String sentTo,
      UUID sentMark,
      boolean wasUrgent,
      int tries) {

    private boolean isPending() {
      return at != null;
    }

    /** What waits to leave. */
    private boolean isLike(String address, boolean urgent) {
      return address.equals(to) && isUrgent == urgent;
    }

    /** What left the last time. Whether to the same confirmation, somebody else must ask. */
    private boolean wasSentLike(String address, boolean urgent) {
      return address.equals(sentTo) && wasUrgent == urgent;
    }
  }

  /** With its entry of the Directory and its pack. The practice is held already. */
  static Optional<Held> hold(Connection connection, UUID request) throws SQLException {
    var entry = RequestRows.entryOf(connection, request);
    if (entry.isEmpty()) {
      return Optional.empty();
    }
    Addresses.hold(connection, entry.get());
    PackRows.hold(connection, RequestRows.packOf(connection, request).orElseThrow());
    try (var question =
        connection.prepareStatement(
            """
            SELECT pack_id, status, sending_version, sending_at, sending_by, sending_to, is_urgent,
              sent_to, sending_next, sending_tries, sent_mark, coalesce(sent_urgent, is_urgent)
            FROM transfers.request WHERE id = ? FOR NO KEY UPDATE\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Optional.empty();
        }
        var at = answer.getObject(4, OffsetDateTime.class);
        var next = answer.getObject(9, OffsetDateTime.class);
        return Optional.of(
            new Held(
                entry.get(),
                answer.getObject(1, UUID.class),
                Known.of(Status.class, answer.getString(2)),
                answer.getInt(3),
                at == null ? null : at.toInstant(),
                next == null ? null : next.toInstant(),
                answer.getObject(5, UUID.class),
                answer.getString(6),
                answer.getBoolean(7),
                answer.getString(8),
                answer.getObject(11, UUID.class),
                answer.getBoolean(12),
                answer.getInt(10)));
      }
    }
  }
}
