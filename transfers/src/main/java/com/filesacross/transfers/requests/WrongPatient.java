package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.files.ReleasedFiles.Held;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.WrongPatientResult.Asked;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Blocks received files that aren't the Patient's, or of which nobody can tell, and asks the Old
 * Practice for the right ones (FR-27). Somebody says it of each file that the practice still has,
 * whenever it came.
 *
 * <p>Blocking never waits for anything. It happens in every status, and no address, limit or check
 * of the practice is in its way: those only decide whether the new request leaves at once. When it
 * doesn't, somebody asks later with {@link #ask}, after they saw the address.
 *
 * <p>From the end of the transaction on, nobody gets a link to such a file. {@link
 * com.filesacross.core.files.BlockedFiles} then moves and deletes them. Nothing undoes it.
 */
@ApplicationScoped
public class WrongPatient {

  private static final Logger LOG = Logger.getLogger(WrongPatient.class);

  /** For the log. */
  private static final String WHAT = "Blocking files of somebody else";

  private final Transactions transactions;
  private final Sendings sendings;
  private final RequestLifecycle lifecycle;
  private final BlockedNotices notices;
  private final History history;
  private final OutsideLog log;
  private final Gate gate;
  private final Clock clock;

  public WrongPatient(
      Transactions transactions,
      Sendings sendings,
      RequestLifecycle lifecycle,
      BlockedNotices notices,
      History history,
      OutsideLog log,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.sendings = sendings;
    this.lifecycle = lifecycle;
    this.notices = notices;
    this.history = history;
    this.log = log;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * @param answer null when nobody chose one that we know
   */
  public record Answered(UUID file, FileAnswer answer) {}

  /**
   * What the page showed when somebody pressed.
   *
   * @param newest the newest Delivery of which it showed a file
   * @param answers about each file
   * @param address of the Old Practice, or null when it showed none
   * @param endsAdditions when those were sent that it said are being checked and will be deleted,
   *     or null without such a warning
   */
  public record Shown(UUID newest, List<Answered> answers, String address, Instant endsAdditions) {}

  /**
   * Counts once, however often it comes.
   *
   * @param press made by the page before its first try, and the same with each repeat
   */
  public WrongPatientResult block(
      PracticeScope scope, SignedIn who, UUID request, Shown shown, UUID press) {
    var answers = new TreeMap<UUID, FileAnswer>();
    for (var one : shown.answers()) {
      if (one.answer() == null || answers.put(one.file(), one.answer()) != null) {
        return new WrongPatientResult.AnswersMissing();
      }
    }
    if (!answers.isEmpty() && answers.values().stream().noneMatch(FileAnswer::blocks)) {
      return new WrongPatientResult.NothingToBlock();
    }
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection -> block(connection, who, request, shown, answers, press));
  }

  private WrongPatientResult block(
      Connection connection,
      SignedIn who,
      UUID request,
      Shown shown,
      Map<UUID, FileAnswer> answers,
      UUID press)
      throws SQLException {
    PracticeLock.hold(connection, clock, who, Action.BLOCK_FILES);
    // Nobody can have sent anything for it, and it has no entry that could be held.
    if (RequestRows.isFromWebsite(connection, request)) {
      return new WrongPatientResult.FilesChanged();
    }
    var found = Sendings.hold(connection, request);
    // The time of the session can have ended in the wait.
    PracticeLock.check(connection, clock, who, Action.BLOCK_FILES);
    if (found.isEmpty()) {
      return new WrongPatientResult.NotFound();
    }
    var before = BlockedRows.ofPress(connection, request, press);
    if (before.isPresent()) {
      return before.get().by().equals(who.person()) && before.get().answers().equals(answers)
          ? outcome(connection, who, request, before.get(), shown.address())
          : new WrongPatientResult.FilesChanged();
    }
    var rounds = ReleaseRows.holdRounds(connection, request);
    var held =
        ReleasedFiles.holdAll(
            connection, rounds.stream().map(ReleaseRows.Round::delivery).toList());
    var newest =
        rounds.stream()
            .map(ReleaseRows.Round::delivery)
            .filter(delivery -> held.stream().anyMatch(file -> file.subject().equals(delivery)))
            .findFirst();
    if (newest.isEmpty()
        || !newest.get().equals(shown.newest())
        || held.size() != answers.size()
        || !held.stream().map(Held::id).allMatch(answers::containsKey)) {
      return new WrongPatientResult.FilesChanged();
    }
    if (MissingFiles.needsWarning(connection, request, shown.endsAdditions())) {
      return new WrongPatientResult.AdditionsRunning();
    }
    var now = found.get();
    var moment = clock.instant();
    var actor = Actor.person(who.person());
    var blocked = held.stream().filter(file -> answers.get(file.id()).blocks()).toList();
    ReleasedFiles.block(
        connection,
        blocked,
        moment,
        TimeZones.after(
            connection, moment, SettingValues.period(connection, Setting.WRONG_PATIENT_KEPT)));
    var isReceived = now.status() == Status.RECEIVED;
    if (isReceived) {
      // A new link takes its place, now or later.
      lifecycle.endAdding(connection, actor, request, false);
    }
    var isOpen = now.status() != null && !now.status().isFinished();
    var id = Ids.next(moment);
    var event =
        new BlockedRows.Event(
            id,
            who.person(),
            moment,
            answers,
            notices.add(connection, id, request, isOpen, !isReceived));
    var afterRound = lastRound(connection, request, rounds, now.status());
    BlockedRows.add(connection, request, event, afterRound, press, held);
    for (var file : held) {
      history.recordAt(
          connection,
          moment,
          HistoryEvent.FILE_ANSWERED,
          actor,
          request,
          Detail.of(Detail.Name.CHOICE, answers.get(file.id())),
          Detail.of(Detail.Name.NUMBER, file.number()),
          Detail.of(Detail.Name.ROUND, roundOf(rounds, file)),
          Detail.file(file.id()));
    }
    if (isOpen) {
      FilesAsked.add(
          connection,
          Ids.next(moment),
          request,
          afterRound,
          FilesAsked.Kind.REPLACEMENT,
          null,
          who.person(),
          press,
          moment);
    }
    if (isReceived && whyNot(connection, who, request, shown.address(), moment).isNothing()) {
      sendings.leave(connection, actor, who.person(), request, moment);
    }
    for (var file : blocked) {
      log.add(connection, OutsideEntry.Kind.FILE_BLOCKED, request, file.id());
    }
    LOG.infof("%d files of the Request %s were blocked", blocked.size(), request);
    return outcome(connection, who, request, event, shown.address());
  }

  private static int roundOf(List<ReleaseRows.Round> rounds, Held file) {
    return rounds.stream()
        .filter(round -> round.delivery().equals(file.subject()))
        .findFirst()
        .orElseThrow()
        .round();
  }

  /**
   * After which one the right files can come. What is being checked now was sent before anybody
   * asked for them, so it isn't the answer.
   */
  private static int lastRound(
      Connection connection, UUID request, List<ReleaseRows.Round> rounds, Status status)
      throws SQLException {
    return status == Status.BEING_CHECKED
        ? DeliveryRows.newestRound(connection, request)
        : rounds.getFirst().round();
  }

  /**
   * @param missing as in {@link WrongPatientResult.Done}, and so is the next one
   */
  private record WhyNot(List<NotSent> missing, Instant nextAt) {
    private boolean isNothing() {
      return missing.isEmpty() && nextAt == null;
    }
  }

  /**
   * What is in the way of asking the Old Practice now.
   *
   * @param address that the person saw. Nothing goes to another one
   */
  private WhyNot whyNot(
      Connection connection, SignedIn who, UUID request, String address, Instant moment)
      throws SQLException {
    var pack =
        PackRows.read(connection, RequestRows.packOf(connection, request).orElseThrow())
            .orElseThrow();
    var conditions = SendingConditions.of(connection, pack, request, moment);
    var missing =
        NotSent.all(
            conditions,
            gate.decide(Sessions.callerNow(connection, who, moment), Action.SEND_REQUEST_AGAIN));
    if (missing.isEmpty() && !conditions.address().equals(address)) {
      missing = List.of(NotSent.ADDRESS_CHANGED);
    }
    return new WhyNot(missing, sendings.waitUntil(connection, request).orElse(null));
  }

  private WrongPatientResult outcome(
      Connection connection, SignedIn who, UUID request, BlockedRows.Event event, String address)
      throws SQLException {
    var isTold = BlockedRows.told(connection, event.id()).contains(BlockedReader.OLD_PRACTICE);
    var downloadedBy =
        History.whoDid(
            connection,
            request,
            HistoryEvent.FILE_DOWNLOADED,
            event.answers().entrySet().stream()
                .filter(one -> one.getValue().blocks())
                .map(Map.Entry::getKey)
                .toList());
    if (FilesAsked.waits(connection, request)) {
      var why = whyNot(connection, who, request, address, clock.instant());
      return new WrongPatientResult.Done(
          Asked.WAITS, why.missing(), why.nextAt(), isTold, downloadedBy);
    }
    return new WrongPatientResult.Done(
        asked(connection, request, event), List.of(), null, isTold, downloadedBy);
  }

  private Asked asked(Connection connection, UUID request, BlockedRows.Event event)
      throws SQLException {
    if (BlockedRows.wasSentSince(connection, request, event.at())) {
      return Asked.SENT;
    }
    return BlockedRows.isOpen(connection, event.id()) && notices.canUseLink(connection, request)
        ? Asked.OPEN_LINK
        : Asked.NOT_ASKED;
  }

  /**
   * Asks the Old Practice for the right files, after something was in the way when others were
   * blocked. Again, because the answer was lost or a colleague did the same, it changes nothing.
   *
   * @param address that the page showed
   * @param endsAdditions as in {@link Shown}
   */
  public MoreFilesResult ask(
      PracticeScope scope, SignedIn who, UUID request, String address, Instant endsAdditions) {
    return LimitedTime.run(
        transactions,
        scope,
        "Asking for the right files",
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.SEND_REQUEST_AGAIN);
          if (RequestRows.isFromWebsite(connection, request)) {
            return new MoreFilesResult.ChangedMeanwhile();
          }
          var found = Sendings.hold(connection, request);
          PracticeLock.check(connection, clock, who, Action.SEND_REQUEST_AGAIN);
          if (found.isEmpty()) {
            return new MoreFilesResult.NotFound();
          }
          if (!FilesAsked.waits(connection, request)) {
            var status = found.get().status();
            return status != null
                    && status.isWaitingForAnswer()
                    && FilesAsked.openKind(connection, request).orElse(null)
                        == FilesAsked.Kind.REPLACEMENT
                ? new MoreFilesResult.Done()
                : new MoreFilesResult.ChangedMeanwhile();
          }
          var moment = clock.instant();
          var why = whyNot(connection, who, request, address, moment);
          if (!why.missing().isEmpty()) {
            return why.missing().equals(List.of(NotSent.ADDRESS_CHANGED))
                ? new MoreFilesResult.AddressChanged()
                : new MoreFilesResult.NotReady();
          }
          if (why.nextAt() != null) {
            return new MoreFilesResult.Limit(why.nextAt());
          }
          // Files that were being checked when others were blocked can have left one out.
          if (MissingFiles.needsWarning(connection, request, endsAdditions)) {
            return new MoreFilesResult.AdditionsRunning();
          }
          sendings.leave(connection, Actor.person(who.person()), who.person(), request, moment);
          return new MoreFilesResult.Done();
        });
  }
}
