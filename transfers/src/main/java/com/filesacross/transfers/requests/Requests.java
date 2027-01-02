package com.filesacross.transfers.requests;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.people.Names;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.Openings.Opening;
import com.filesacross.transfers.requests.RequestPage.OpenOrFinished;
import com.filesacross.transfers.requests.RequestPage.Place;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Shows Requests to the people of their practice, and keeps who opened one. The gate has already
 * said that this is allowed.
 */
@ApplicationScoped
public class Requests {

  /** In one part of a list. */
  static final int MOST = 50;

  /** Of reading one that changes all the time. Nothing changes it so often. */
  private static final int MOST_TRIES = 5;

  /** Of what somebody types into the search, before the spaces and signs are taken out. */
  private static final int LONGEST_TEXT = 2000;

  /** With more open ones, a practice gets only the list, without a mark. */
  static final int MOST_AT_ONCE = 2000;

  /** Whoever reads all open ones. A person can have the Map and the list open. */
  private final RunningTries<UUID> ofPerson = new RunningTries<>(2);

  /** All of these and those of {@link NeedsYou} together. */
  private final ReadingPlaces places;

  private final Transactions transactions;
  private final RequestAnswers answers;
  private final EndNotices notices;
  private final PatientMessages messages;
  private final ReminderPlans reminders;
  private final LinkExtensions extensions;
  private final UploadSwitch uploads;
  private final LinkKeys keys;
  private final Gate gate;
  private final Clock clock;

  public Requests(
      ReadingPlaces places,
      Transactions transactions,
      RequestAnswers answers,
      EndNotices notices,
      PatientMessages messages,
      ReminderPlans reminders,
      LinkExtensions extensions,
      UploadSwitch uploads,
      LinkKeys keys,
      Gate gate,
      Clock clock) {
    this.places = places;
    this.notices = notices;
    this.messages = messages;
    this.reminders = reminders;
    this.extensions = extensions;
    this.uploads = uploads;
    this.keys = keys;
    this.answers = answers;
    this.transactions = transactions;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * @param after where the part before ended, or null for the first one
   */
  public RequestPage list(PracticeScope scope, SignedIn who, OpenOrFinished which, Place after) {
    return which == OpenOrFinished.OPEN && after == null
        ? withPlace(scope, who, () -> firstOpen(scope, who))
        : show(
            scope,
            who,
            Action.SEE_REQUEST,
            connection -> {
              var viewer = viewer(connection, who);
              if (which == OpenOrFinished.OPEN) {
                return RequestRows.open(connection, viewer, after.day(), after, MOST);
              }
              var page = RequestRows.finished(connection, viewer, after, MOST);
              return after == null
                  ? page.with(EndedMeanwhile.find(connection, viewer.now()), null, null)
                  : page;
            });
  }

  private RequestPage firstOpen(PracticeScope scope, SignedIn who) {
    return show(
        scope,
        who,
        Action.SEE_REQUEST,
        connection -> {
          var viewer = viewer(connection, who);
          var whole = whole(connection, viewer);
          return whole
              .first()
              .with(
                  EndedMeanwhile.find(connection, viewer.now()),
                  whole.isTooMany() ? null : OpenMark.of(whole.all(), askAgain(connection)),
                  whole.isTooMany()
                      ? null
                      : (int) whole.all().stream().filter(ListedRequest::isToSendAgain).count());
        });
  }

  /**
   * Every open one at once, for whoever must place them all. Its mark alone answers whether
   * anything changed.
   */
  public OpenRequestsNow allOpen(PracticeScope scope, SignedIn who) {
    return withPlace(
        scope,
        who,
        () ->
            show(
                scope,
                who,
                Action.SEE_REQUEST,
                connection -> {
                  var whole = whole(connection, viewer(connection, who));
                  var askAgain = askAgain(connection);
                  return new OpenRequestsNow(
                      whole.all(),
                      whole.isTooMany()
                          ? OpenMark.ofTooMany(askAgain)
                          : OpenMark.of(whole.all(), askAgain));
                }));
  }

  /**
   * The Requests that fit, open and finished ones, the best first. It writes nothing down, and
   * nobody but the page of whoever asks learns the words.
   */
  public FoundRequests search(PracticeScope scope, SignedIn who, SearchQuestion question) {
    // Before anything is done with it, because no name is so long.
    if (question.text().length() > LONGEST_TEXT) {
      return FoundRequests.ofTooLong(Duration.ofSeconds(Setting.OPEN_LIST_REFRESH.startingValue()));
    }
    return ofPerson.run(
        who.person(),
        () ->
            places.runOther(
                scope,
                () ->
                    show(
                        scope,
                        who,
                        Action.SEE_REQUEST,
                        connection ->
                            RequestSearch.search(
                                connection,
                                viewer(connection, who),
                                question,
                                askAgain(connection)))));
  }

  /** Refuses one too many before it takes a connection, so that others still get theirs. */
  private <T> T withPlace(PracticeScope scope, SignedIn who, Supplier<T> work) {
    return ofPerson.run(who.person(), () -> places.run(scope, work));
  }

  private Viewer viewer(Connection connection, SignedIn who) throws SQLException {
    return Viewer.of(connection, gate, who, clock.instant());
  }

  private static RequestRows.Whole whole(Connection connection, Viewer viewer) throws SQLException {
    return RequestRows.whole(connection, viewer, MOST, MOST_AT_ONCE);
  }

  private static Duration askAgain(Connection connection) throws SQLException {
    return SettingValues.time(connection, Setting.OPEN_LIST_REFRESH);
  }

  /**
   * Everything about one, with the newest part of its History, for a person who is recorded in the
   * same transaction. {@link #openPack} shows the details of its Patient too, and records it too.
   *
   * @param page as in {@link OpeningRows#record}
   */
  public OpenResult<OpenedRequest> open(
      PracticeScope scope, SignedIn who, UUID request, UUID page) {
    return openOne(
        scope,
        who,
        request,
        page,
        null,
        (connection, found, history) -> {
          var pack = PackRows.read(connection, found.pack()).orElseThrow();
          // One moment for everything that the page says.
          var viewer = viewer(connection, who);
          var now = viewer.now();
          var zone = viewer.zone();
          var one =
              pack.requests().stream()
                  .filter(other -> other.id().equals(request))
                  .findAny()
                  .orElseThrow();
          var returned =
              one.status() != null
                      && (one.status().isWaitingForAnswer() || one.status() == Status.RECEIVED)
                  ? DeliveryRows.returned(connection, request).orElse(null)
                  : null;
          var arrival = RequestRows.arrival(connection, request);
          var rounds = RecordDownloads.rounds(connection, request, clock.instant());
          var arriving = arriving(connection, one, rounds);
          return new OpenedRequest(
              one,
              pack,
              found.since(),
              RequestRows.days(found.since(), zone, viewer.today()),
              found.why(),
              Reopening.of(connection, request, now)
                  .map(rule -> OpenedRequest.Reopen.of(rule, pack, one.id(), zone))
                  .orElse(null),
              stop(connection, pack, one, viewer),
              one.status() == Status.RECEIVED || arriving != null && arriving.isPossible()
                  ? messages
                      .tellingsOf(connection, request, List.of(PatientMessage.ARRIVED))
                      .get(PatientMessage.ARRIVED)
                  : null,
              arrival.isPresent()
                  ? notices.toldOfArrival(connection, request)
                  : isStopped(one) ? notices.toldOf(connection, request) : null,
              (isStopped(one) || arrival.isPresent())
                  && History.statusBefore(connection, request)
                      .filter(Status.BEING_CHECKED.name()::equals)
                      .isPresent(),
              arriving,
              arrival.isEmpty()
                  ? null
                  : new OpenedRequest.OtherArrival(
                      arrival.get().route(),
                      arrival.get().at(),
                      History.newest(connection, request, HistoryEvent.REQUEST_STATUS_CHANGED)
                          .map(History.Done::actorName)
                          .orElse(null),
                      notices.isToldOfEnd(connection, request)),
              sentOthers(pack, one),
              one.status() != null && one.status().canBeSent()
                  ? sending(connection, who, pack, one, now)
                  : null,
              sent(connection, request, now),
              FilesStage.of(connection, request) == FilesStage.CHECKING
                  ? checked(connection, request, now)
                  : null,
              one.status() == Status.RECEIVED ? received(connection, request) : null,
              one.status() == Status.RECEIVED
                  ? extensions.addingOf(connection, request, now)
                  : null,
              rounds,
              one.status() == Status.COMPLETE && arrival.isEmpty()
                  ? History.newest(connection, request, HistoryEvent.RECEIVED_FILES_CONFIRMED)
                      .map(entry -> new OpenedRequest.Confirmed(entry.at(), entry.actorName()))
                      .orElse(null)
                  : null,
              one.status() == Status.COMPLETE
                  ? List.of()
                  : History.endedFiles(connection, request, HistoryEvent.UNCONFIRMED_FILES_DELETED),
              MoreFiles.canAskAt(one.status())
                  ? askingForMore(connection, who, pack, one, now)
                  : null,
              FilesAsked.all(connection, request),
              notAccepted(connection, request, returned),
              deleted(connection, request, returned),
              returned != null && returned.why().isBySender() ? returned.why() : null,
              returned != null && returned.why() == ReturnedWhy.NOT_THEIRS
                  ? countOf(returned.refused())
                  : new TreeMap<>(),
              perhapsWrong(connection, request, one.status()),
              AnswerRows.of(connection, request),
              answers.resumeOf(connection, request, one.status()),
              extensions.timeOf(connection, request, one.status(), now).orElse(null),
              one.status() == Status.WAITING_FOR_SIGNATURE
                  ? FormEmailRows.address(connection, pack.id())
                  : null,
              history,
              Notes.newest(connection, request),
              needs(connection, viewer, pack, request));
        });
  }

  /** From the same place as the lists, so the page says the same. */
  private OpenedRequest.Waiting needs(
      Connection connection, Viewer viewer, SigningPack pack, UUID request) throws SQLException {
    var listed = RequestRows.withIds(connection, viewer, List.of(request)).get(request);
    var contact =
        listed.needs().keys(CallAbout.PATIENT).isEmpty()
            ? null
            : PatientContact.ofAll(connection, List.of(request)).get(request);
    var versions = new EnumMap<CallAbout, String>(CallAbout.class);
    for (var about : CallAbout.values()) {
      var version = listed.needs().version(keys, request, about);
      if (version != null) {
        versions.put(about, version);
      }
    }
    return new OpenedRequest.Waiting(
        listed.needs(),
        versions,
        contact == null || contact.contact() == null ? null : contact.contact().name(),
        contact != null && contact.isSigner(),
        contact != null && contact.isStillToSign(),
        contact == null || contact.contact() == null ? null : contact.contact().phone(),
        CallsAgain.first(viewer.today()),
        CallsAgain.last(connection, viewer.today()),
        Identities.nameForEmails(connection));
  }

  /** The Delivery that the sender works on now, sent or not. */
  private static SortedMap<RefusedWhy, Integer> perhapsWrong(
      Connection connection, UUID request, Status status) throws SQLException {
    if (status == null
        || !status.isWaitingForAnswer()
            && status != Status.BEING_CHECKED
            // Also a missing file that is added to what the practice has.
            && (status != Status.RECEIVED
                || FilesStage.of(connection, request) == FilesStage.NONE)) {
      return new TreeMap<>();
    }
    var newest = DeliveryRows.of(connection, request).stream().findFirst();
    return newest.isPresent()
        ? RefusedFiles.waitForStaff(connection, newest.get().id())
        : new TreeMap<>();
  }

  private static boolean isStopped(SigningPack.Request one) {
    return one.reason() == ClosedReason.WITHDRAWN || one.reason() == ClosedReason.CLOSED_BY_STAFF;
  }

  private OpenedRequest.Sending sending(
      Connection connection, SignedIn who, SigningPack pack, SigningPack.Request one, Instant now)
      throws SQLException {
    var conditions = SendingConditions.of(connection, pack, one.id(), now);
    if (conditions.isDone(one.status(), RequestRows.markOf(connection, one.id()))) {
      return null;
    }
    var missing = missing(connection, who, conditions, Sendings.actionAt(one.status()), now);
    var others = others(connection, pack, one);
    try (var question =
        connection.prepareStatement(
            """
            SELECT sending_version, is_urgent, not_sent, sending_at, sending_by, sending_to
            FROM transfers.request WHERE id = ?\
            """)) {
      question.setObject(1, one.id());
      try (var answer = question.executeQuery()) {
        answer.next();
        return new OpenedRequest.Sending(
            answer.getInt(1),
            conditions.address(),
            conditions.confirmedOn(),
            missing,
            answer.getBoolean(2)
                && (one.status() == Status.READY_TO_SEND || answer.getObject(4) != null),
            pending(connection, answer, now),
            Known.of(NotSent.class, answer.getString(3)),
            others,
            uploads.isOn());
      }
    }
  }

  /** Other open Requests for the same Patient to the same Old Practice. */
  private static List<ExistingRequest> others(
      Connection connection, SigningPack pack, SigningPack.Request one) throws SQLException {
    return PackRows.existing(
        connection, pack.patient(), List.of(one.oldPractice().id()), pack.id());
  }

  /**
   * @param action that it is for the gate
   */
  private List<NotSent> missing(
      Connection connection, SignedIn who, SendingConditions conditions, Action action, Instant now)
      throws SQLException {
    var missing = new ArrayList<>(conditions.missing().stream().map(NotSent::of).toList());
    // What the gate says is about the practice, and comes last, because it can take days.
    var refused = NotSent.of(gate.decide(Sessions.callerNow(connection, who, now), action));
    if (refused != null) {
      missing.add(refused);
    }
    return missing;
  }

  private OpenedRequest.AskingForMore askingForMore(
      Connection connection, SignedIn who, SigningPack pack, SigningPack.Request one, Instant now)
      throws SQLException {
    var conditions = SendingConditions.of(connection, pack, one.id(), now);
    var isLastTime =
        Reopening.afterClosing(connection, one.id(), Sendings.endOfLink(connection, now))
            .filter(Reopening.Refused.class::isInstance)
            .map(Reopening.Refused.class::cast)
            .filter(refused -> refused.why() == NotReopened.SIGNATURE_TOO_OLD)
            .isPresent();
    return new OpenedRequest.AskingForMore(
        ReleaseRows.released(connection, one.id()).map(ReleaseRows.Released::delivery).orElse(null),
        conditions.address(),
        conditions.confirmedOn(),
        missing(connection, who, conditions, MoreFiles.actionAt(one.status()), now),
        others(connection, pack, one),
        isLastTime);
  }

  private OpenedRequest.Checked checked(Connection connection, UUID request, Instant now)
      throws SQLException {
    var sent = DeliveryRows.sent(connection, request);
    if (sent.isEmpty()) {
      return null;
    }
    var progress = DeliveryProgress.of(connection, request, sent.get(), now);
    var asked = sent.get().questionToldAt();
    return new OpenedRequest.Checked(
        sent.get().sent().at(),
        progress.questions(),
        progress.hasQuestion() && asked != null
            ? FileNotices.toldOf(connection, Outbox.Subject.filesToAnswer(request), asked)
            : null);
  }

  /** Only how many. {@link RecordDownloads#rounds} has the files themselves. */
  private static OpenedRequest.Received received(Connection connection, UUID request)
      throws SQLException {
    for (var round : ReleaseRows.rounds(connection, request)) {
      var files = ReleasedFiles.of(connection, round.delivery());
      // One whose files were deleted is over, also when it is the newest: each has its own time.
      if (!files.isEmpty()) {
        return new OpenedRequest.Received(round.at(), files.size(), countOf(round.leftOut()));
      }
    }
    return null;
  }

  /** Until others are sent. What is in the draft now isn't said, and changes nothing here. */
  private static OpenedRequest.NotAccepted notAccepted(
      Connection connection, UUID request, DeliveryRows.Returned returned) throws SQLException {
    if (returned == null || returned.why() != ReturnedWhy.ALL_REFUSED) {
      return null;
    }
    return new OpenedRequest.NotAccepted(
        countOf(returned.refused()),
        FileNotices.toldOfReturn(
            connection, request, Outbox.Subject.refusedFiles(request), returned.at()));
  }

  /** Last is null, for every reason that this release doesn't know. */
  static SortedMap<RefusedWhy, Integer> countOf(List<RefusedWhy> refused) {
    var reasons = new TreeMap<RefusedWhy, Integer>(Comparator.nullsLast(Comparator.naturalOrder()));
    refused.forEach(why -> reasons.merge(why, 1, Integer::sum));
    return reasons;
  }

  /** As above. */
  private static OpenedRequest.Deleted deleted(
      Connection connection, UUID request, DeliveryRows.Returned returned) throws SQLException {
    return returned != null
            && (returned.why() == ReturnedWhy.NO_ANSWER
                || returned.why() == ReturnedWhy.NOT_CHECKED)
        ? new OpenedRequest.Deleted(
            returned.why(),
            FileNotices.toldOfReturn(
                connection, request, Outbox.Subject.deletedFiles(request), returned.at()))
        : null;
  }

  private OpenedRequest.Pending pending(Connection connection, ResultSet answer, Instant now)
      throws SQLException {
    var at = answer.getObject(4, OffsetDateTime.class);
    if (at == null) {
      return null;
    }
    var by = answer.getObject(5, UUID.class);
    var left = Duration.between(now, at);
    return new OpenedRequest.Pending(
        Names.of(connection, List.of(by)).get(by),
        answer.getString(6),
        left.isNegative() ? Duration.ZERO : left);
  }

  /** Also after a later status, because the page still says where it went. */
  private OpenedRequest.Sent sent(Connection connection, UUID request, Instant now)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT sent_to, coalesce(sent_urgent, is_urgent), "
                + RequestRows.LOCKED_AT
                + ", "
                + RequestRows.ADDRESS_NEWS
                + ", "
                + RequestRows.EMAIL_STATE
                + ", "
                + RequestRows.REMINDED_ON
                + " FROM transfers.request r WHERE id = ? AND sent_to IS NOT NULL")) {
      question.setObject(1, now.atOffset(ZoneOffset.UTC));
      question.setObject(2, now.atOffset(ZoneOffset.UTC));
      question.setObject(3, request);
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return null;
        }
        var lockedAt = answer.getObject(3, OffsetDateTime.class);
        return new OpenedRequest.Sent(
            answer.getString(1),
            answer.getBoolean(2),
            EmailState.valueOf(answer.getString(5)),
            answer.getObject(6, LocalDate.class),
            lockedAt == null ? null : lockedAt.toInstant(),
            Known.of(AddressNews.class, answer.getString(4)),
            reminders.shown(connection, request).orElse(null),
            earlier(connection, request));
      }
    }
  }

  /**
   * Every sending but that of the present link, which is the last one that was made. One that was
   * opened again has no present link, so there the last one belongs to them. The newest is first.
   * Without an email, that one was removed before it could leave.
   */
  private static List<OpenedRequest.EarlierSending> earlier(Connection connection, UUID request)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT s.address, s.sent_at, %s FROM transfers.request_sending s
              LEFT JOIN core.email e ON e.grant_id = s.grant_id AND e.template = 'REQUEST'
              JOIN transfers.request r ON r.id = s.request_id
            WHERE s.request_id = ? AND (r.status = 'READY_TO_SEND' OR s.grant_id <> (
              SELECT g.id FROM core.access_grant g WHERE g.subject_id = s.request_id AND g.purpose = 'UPLOAD'
              ORDER BY g.made_at DESC, g.id DESC LIMIT 1))
            ORDER BY s.sent_at DESC, s.grant_id DESC LIMIT ?\
            """
                .formatted(EmailState.SQL))) {
      question.setObject(1, request);
      question.setInt(2, MOST);
      try (var answer = question.executeQuery()) {
        var earlier = new ArrayList<OpenedRequest.EarlierSending>();
        while (answer.next()) {
          earlier.add(
              new OpenedRequest.EarlierSending(
                  answer.getString(1),
                  answer.getObject(2, OffsetDateTime.class).toInstant(),
                  Known.of(EmailState.class, answer.getString(3))));
        }
        return earlier;
      }
    }
  }

  private OpenedRequest.Stop stop(
      Connection connection, SigningPack pack, SigningPack.Request one, Viewer viewer)
      throws SQLException {
    if (!RequestStops.canBeStopped(one.status(), ClosedReason.CLOSED_BY_STAFF)) {
      return null;
    }
    var canWithdraw = RequestStops.canBeStopped(one.status(), ClosedReason.WITHDRAWN);
    var tellings =
        messages.tellingsOf(
            connection, one.id(), List.of(PatientMessage.WITHDRAWN, PatientMessage.PROBLEM));
    return new OpenedRequest.Stop(
        pack.stillAsked().size() - 1,
        SettingValues.period(connection, Setting.UNSIGNED_REQUEST_KEPT).getDays(),
        canWithdraw,
        notices.tellingOf(connection, one.id()),
        canWithdraw ? tellings.get(PatientMessage.WITHDRAWN) : null,
        tellings.get(PatientMessage.PROBLEM),
        Reopening.afterClosing(connection, one.id(), viewer.now())
            .map(rule -> OpenedRequest.Reopen.of(rule, pack, one.id(), viewer.zone()))
            .orElse(null));
  }

  private OpenedRequest.Arriving arriving(
      Connection connection, SigningPack.Request one, List<RecordDownloads.Round> rounds)
      throws SQLException {
    if (!Arrivals.canArrive(one.status(), RequestRows.sentToOf(connection, one.id()) != null)) {
      return null;
    }
    var telling = notices.tellingOf(connection, one.id());
    return new OpenedRequest.Arriving(
        telling,
        telling == EndNotices.Telling.NOBODY ? notices.toldBefore(connection, one.id()) : null,
        Arrivals.heldUntil(rounds).orElse(null));
  }

  private static List<SigningPack.Request> sentOthers(SigningPack pack, SigningPack.Request one) {
    return pack.requests().stream()
        .filter(other -> !other.id().equals(one.id()))
        .filter(other -> other.status() != null && other.status().isAfterSending())
        .filter(other -> RequestStops.canBeStopped(other.status(), ClosedReason.CLOSED_BY_STAFF))
        .toList();
  }

  /**
   * An older part of the History, and nothing else, so that it says nothing newer than the page.
   *
   * @param page the one that shows it
   * @param before the entry after which to go on
   */
  public OpenResult<HistoryPart> openHistory(
      PracticeScope scope, SignedIn who, UUID request, UUID page, UUID before) {
    return openOne(scope, who, request, page, before, (_, _, history) -> history);
  }

  /**
   * Older notes, and nothing else. They count as opening the Request, too.
   *
   * @param page the one that shows them
   * @param before the note after which to go on, also when it was deleted meanwhile
   */
  public OpenResult<NotesPart> openNotes(
      PracticeScope scope, SignedIn who, UUID request, UUID page, UUID before) {
    return show(
        scope,
        who,
        Action.SEE_REQUEST,
        connection -> {
          if (RequestRows.hold(connection, request).isEmpty()) {
            return new OpenResult.NotFound<>();
          }
          var at = NoteRows.addedAt(connection, request, before);
          if (at.isEmpty()) {
            return new OpenResult.NoSuchPlace<>();
          }
          var wait = OpeningRows.record(connection, clock, who, List.of(request), page);
          return wait.isPresent()
              ? new OpenResult.Limit<>(wait.get())
              : new OpenResult.Opened<>(
                  NoteRows.part(connection, request, before, at.get(), Notes.MOST));
        });
  }

  /** What is shown of one. */
  @FunctionalInterface
  private interface Shown<T> {
    T of(Connection connection, RequestRows.Found found, HistoryPart history) throws SQLException;
  }

  private <T> OpenResult<T> openOne(
      PracticeScope scope, SignedIn who, UUID request, UUID page, UUID before, Shown<T> shown) {
    return show(
        scope,
        who,
        Action.SEE_REQUEST,
        connection -> {
          var found = RequestRows.hold(connection, request);
          if (found.isEmpty()) {
            return new OpenResult.NotFound<>();
          }
          var about = historyOf(connection, request, found.get());
          if (before != null && !History.has(connection, about, before)) {
            return new OpenResult.NoSuchPlace<>();
          }
          var wait = OpeningRows.record(connection, clock, who, List.of(request), page);
          if (wait.isPresent()) {
            return new OpenResult.Limit<>(wait.get());
          }
          // Again, because its status can have changed in the wait.
          var now = RequestRows.hold(connection, request).orElseThrow();
          for (var tries = 1; ; tries++) {
            var entries = History.about(connection, about, before, MOST + 1);
            var names = ConfirmationRows.names(connection, request);
            var history =
                new HistoryPart(
                    entries.stream()
                        .limit(MOST)
                        .map(entry -> RequestHistoryEntry.of(entry, names))
                        .toList(),
                    entries.size() > MOST);
            var opened = shown.of(connection, now, history);
            var after = RequestRows.hold(connection, request).orElseThrow();
            // Each question sees what was kept until then. So when it was sent, or something else
            // became of it, between two of them, the parts don't belong together: all of them
            // again.
            if (after.version().equals(now.version()) || tries == MOST_TRIES) {
              return new OpenResult.Opened<>(opened);
            }
            now = after;
          }
        });
  }

  /**
   * Its own entries, and those of its SigningPack from the one that made it. What happened to the
   * others before that isn't about this one.
   */
  private static History.About historyOf(
      Connection connection, UUID request, RequestRows.Found found) throws SQLException {
    var from = History.lastUntil(connection, found.pack(), found.createdAt());
    return new History.About(request, found.pack(), from.orElse(found.createdAt()));
  }

  /**
   * The form of a SigningPack. It shows the same about the Patient as each of its Requests, so it
   * counts as opening all of them.
   *
   * @param page as in {@link OpeningRows#record}
   */
  public OpenResult<SigningPack> openPack(PracticeScope scope, SignedIn who, UUID pack, UUID page) {
    return show(
        scope,
        who,
        Action.SEE_REQUEST,
        connection -> {
          var requests = RequestRows.holdAll(connection, pack);
          if (requests.isEmpty()) {
            return new OpenResult.NotFound<>();
          }
          var wait = OpeningRows.record(connection, clock, who, requests, page);
          return wait.isPresent()
              ? new OpenResult.Limit<>(wait.get())
              : new OpenResult.Opened<>(
                  PackRows.withClosings(
                      connection, PackRows.read(connection, pack).orElseThrow(), clock.instant()));
        });
  }

  /**
   * Who opened one, for a Practice Admin.
   *
   * @param before the opening after which to go on, or null for the newest
   */
  public OpenResult<Openings> openings(
      PracticeScope scope, SignedIn who, UUID request, UUID before) {
    return show(
        scope,
        who,
        Action.SEE_WHO_OPENED_REQUEST,
        connection -> {
          if (RequestRows.hold(connection, request).isEmpty()) {
            return new OpenResult.NotFound<>();
          }
          if (before != null && !OpeningRows.has(connection, request, before)) {
            return new OpenResult.NoSuchPlace<>();
          }
          var rows = OpeningRows.openings(connection, request, before, MOST + 1);
          var names =
              Names.of(connection, rows.stream().map(OpeningRows.OpeningRow::person).toList());
          return new OpenResult.Opened<>(
              new Openings(
                  rows.stream()
                      .limit(MOST)
                      .map(row -> new Opening(row.id(), names.get(row.person()), row.at()))
                      .toList(),
                  rows.size() > MOST));
        });
  }

  /**
   * Asks the gate again at the end, after every wait. Whoever was removed or got another role
   * meanwhile, or whose practice was suspended, sees nothing, and nothing is recorded.
   */
  private <T> T show(PracticeScope scope, SignedIn who, Action action, Transactions.Work<T> work) {
    return LimitedTime.run(
        transactions,
        scope,
        "Showing Requests",
        connection -> {
          var shown = work.run(connection);
          PracticeLock.check(connection, clock, who, action);
          return shown;
        });
  }
}
