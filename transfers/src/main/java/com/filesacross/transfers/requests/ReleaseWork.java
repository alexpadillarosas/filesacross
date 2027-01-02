package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.ModuleEmails.Validity;
import com.filesacross.core.files.FileVault.NewFile;
import com.filesacross.core.files.LateAlert;
import com.filesacross.core.files.RecordStore.Copied;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.files.ReleasedFiles.Ready;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Releases what an Old Practice sent to the practice, all of it or nothing (AD-7, AD-17). Copying
 * can take long, so it happens outside every transaction, and nothing counts afterwards that was
 * found before it:
 *
 * <ol>
 *   <li>One transaction asks whether the Delivery may be released, and says that copies can exist.
 *   <li>Each file is copied to the store of the Records, only as the one that was scanned.
 *   <li>The receipt is written and stored.
 *   <li>One transaction asks everything again and releases all of it: the files, the status, the
 *       end of the link, the History, the receipt and its email.
 * </ol>
 *
 * <p>When the last one says no, every copy is deleted. A stop anywhere leaves a Delivery of which
 * copies can exist, and the next run finds it: {@code transfers.find_releasable_deliveries}. Only
 * one run at a time works on one Delivery, also with two servers, because one could delete the
 * copies while the other releases them. It says so until a moment that it moves on before each
 * question to the store, and releases only what is still its own.
 *
 * <p>A large Delivery can take hours, and nobody else may wait for it. So a few are open at a time,
 * and each gets one question to the store in turn. They stay open from one round to the next, which
 * costs nothing but memory: after a stop, the next server begins them again. Two threads wouldn't
 * be enough, because two large ones would hold up everybody all the same.
 *
 * <p>Neither the time of the link nor its lock matters: the files were sent before.
 */
@ApplicationScoped
public class ReleaseWork {

  private static final Logger LOG = Logger.getLogger(ReleaseWork.class);

  /** For the log. */
  private static final String WHAT = "The release of a delivery";

  /** So many are open at a time. One of them waits for the others between two of its questions. */
  static final int AT_ONCE = 3;

  /**
   * For two clocks that differ a little, for the pause between two rounds, and for what happens
   * between two questions.
   */
  private static final Duration MARGIN = Duration.ofMinutes(3);

  /** Until one that passed everything, but waits for the end of a hold, is looked at again. */
  static final Duration LOOK_AGAIN = Duration.ofMinutes(15);

  /** After the first failure. Each next one doubles it. */
  static final Duration FIRST_PAUSE = Duration.ofMinutes(1);

  static final Duration LONGEST_PAUSE = Duration.ofHours(1);

  /** Then something must be wrong, and the Super Admin hears of it. */
  static final Duration TOO_LONG = Duration.ofHours(1);

  /** The same for received files whose time is over. */
  static final Duration END_TOO_LATE = Duration.ofHours(24);

  /** After this, no question is begun. What is open goes on in the next round. */
  static final Duration LONGEST_ROUND = Duration.ofMinutes(10);

  /**
   * A question that failed after so long got no answer at all. Then the next ones would probably
   * wait as long, so the round ends.
   */
  static final Duration NO_ANSWER = Duration.ofMinutes(1);

  private final Transactions transactions;
  private final ReleasedFiles files;
  private final Receipts receipts;
  private final ArrivalNotices arrivals;
  private final RequestLifecycle lifecycle;
  private final History history;
  private final LateAlert alerts;
  private final Gate gate;
  private final Clock clock;

  /** Whoever is first has its turn. Only the one thread that calls {@link #runDue} uses it. */
  private final Deque<Run> open = new ArrayDeque<>();

  /** Which Delivery was looked at last, so that each round goes on where the last one ended. */
  private UUID last;

  private volatile boolean isStopping;

  public ReleaseWork(
      Transactions transactions,
      ReleasedFiles files,
      Receipts receipts,
      ArrivalNotices arrivals,
      RequestLifecycle lifecycle,
      History history,
      LateAlert alerts,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.receipts = receipts;
    this.arrivals = arrivals;
    this.lifecycle = lifecycle;
    this.history = history;
    this.alerts = alerts;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * The question to the store that is under way is finished, and nothing else begins. What is open
   * is left to the next server by {@link #runDue}, also when that is called only after this.
   */
  public void stop() {
    isStopping = true;
  }

  /** Which practice it belongs to is the first thing to know about it. */
  private record Due(UUID delivery, PracticeScope scope) {}

  /** One round. One that fails doesn't keep the others back. Not for two threads at a time. */
  public void runDue() {
    if (!isStopping) {
      // First this: what follows can take long, or fail.
      alertLate();
      goRound();
    }
    if (isStopping) {
      letGo();
    }
  }

  private void goRound() {
    var end = clock.instant().plus(LONGEST_ROUND);
    var round = new Round();
    while (!isStopping && clock.instant().isBefore(end)) {
      if (open.size() < AT_ONCE) {
        var next = round.next();
        if (next != null) {
          var run = tryToBegin(next);
          if (run != null) {
            open.add(run);
          }
          continue;
        }
      }
      var run = open.poll();
      if (run == null) {
        return;
      }
      var asked = clock.instant();
      var is = step(run);
      if (is == Step.MORE) {
        open.add(run);
      } else if (is == Step.FAILED && !clock.instant().isBefore(asked.plus(NO_ANSWER))) {
        LOG.errorf("The store doesn't answer, so the others wait for the next round");
        return;
      }
    }
  }

  /** Looks once at everything that is due, from where the last round ended. */
  private final class Round {
    private final Deque<Due> found = new ArrayDeque<>();
    private final Set<UUID> seen = new HashSet<>();
    private boolean isFromTheStart = last == null;

    /** Null when nothing else is due. */
    private Due next() {
      while (true) {
        for (var one = found.poll(); one != null; one = found.poll()) {
          last = one.delivery();
          if (seen.add(last)) {
            return one;
          }
        }
        found.addAll(due(last));
        if (found.isEmpty()) {
          last = null;
          if (isFromTheStart) {
            return null;
          }
          isFromTheStart = true;
        }
      }
    }
  }

  /** Before an update of the server. The next one needn't wait for the end of these runs then. */
  private void letGo() {
    for (var run = open.poll(); run != null; run = open.poll()) {
      try {
        stop(run, run.tries, null);
      } catch (RuntimeException e) {
        LOG.errorf(
            "The delivery %s couldn't be left to the next: %s", run.delivery(), ErrorSummary.of(e));
      }
    }
  }

  private List<Due> due(UUID after) {
    return run(
        PracticeScope.PLATFORM,
        connection -> {
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT found_id, found_practice_id
                  FROM transfers.find_releasable_deliveries(?, ?)\
                  """)) {
            question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
            question.setObject(2, after, Types.OTHER);
            try (var answer = question.executeQuery()) {
              var found = new ArrayList<Due>();
              while (answer.next()) {
                found.add(
                    new Due(
                        answer.getObject(1, UUID.class),
                        PracticeScope.of(answer.getObject(2, UUID.class))));
              }
              return found;
            }
          }
        });
  }

  private void alertLate() {
    try {
      run(
          PracticeScope.PLATFORM,
          connection -> {
            try (var question =
                connection.prepareStatement(
                    "SELECT found_kind, found_count FROM transfers.count_late_releases(?)")) {
              question.setObject(1, clock.instant().minus(TOO_LONG).atOffset(ZoneOffset.UTC));
              try (var answer = question.executeQuery()) {
                while (answer.next()) {
                  alerts.send(
                      connection, LateAlert.Kind.valueOf(answer.getString(1)), answer.getLong(2));
                }
              }
            }
            return null;
          });
    } catch (RuntimeException e) {
      LOG.errorf("Looking for releases that take too long failed: %s", ErrorSummary.of(e));
    }
    try {
      run(
          PracticeScope.PLATFORM,
          connection -> {
            alertLateEnds(connection);
            return null;
          });
    } catch (RuntimeException e) {
      LOG.errorf("Looking for files that are over failed: %s", ErrorSummary.of(e));
    }
  }

  /** {@link UnconfirmedRecords} only knows one practice, and can itself be what fails. */
  private void alertLateEnds(Connection connection) throws SQLException {
    try (var question = connection.prepareStatement("SELECT transfers.count_late_ends(?)")) {
      question.setObject(1, clock.instant().minus(END_TOO_LATE).atOffset(ZoneOffset.UTC));
      try (var answer = question.executeQuery()) {
        answer.next();
        if (answer.getLong(1) > 0) {
          alerts.send(connection, LateAlert.Kind.END_LATE, answer.getLong(1));
        }
      }
    }
  }

  /** One run, as far as it is. */
  private static final class Run {
    private final UUID id;
    private final Due due;

    /** What it copies. */
    private final List<Ready> files;

    /** How often others have failed before. */
    private final int tries;

    private int copied;

    /** What it still deletes, as soon as nothing can be released. Until then null. */
    private Deque<UUID> copies;

    private Run(UUID id, Due due, List<Ready> files, int tries) {
      this.id = id;
      this.due = due;
      this.files = files;
      this.tries = tries;
    }

    private UUID delivery() {
      return due.delivery();
    }

    private PracticeScope scope() {
      return due.scope();
    }
  }

  private enum Step {
    MORE,
    /** Released, without copies, or taken by another run. */
    DONE,
    FAILED
  }

  private Run tryToBegin(Due due) {
    try {
      return run(due.scope(), connection -> begin(connection, due));
    } catch (RuntimeException e) {
      LOG.errorf(
          "The release of the delivery %s couldn't begin: %s", due.delivery(), ErrorSummary.of(e));
    }
    try {
      run(
          due.scope(),
          connection -> {
            var tries = ReleaseRows.tries(connection, due.delivery());
            var now = clock.instant();
            ReleaseRows.couldNotBegin(
                connection, due.delivery(), tries + 1, now, now.plus(pauseAfter(tries)));
            return null;
          });
    } catch (RuntimeException e) {
      LOG.errorf("The delivery %s is tried again at once: %s", due.delivery(), ErrorSummary.of(e));
    }
    return null;
  }

  /** At most one question to the store of the Records. */
  private Step step(Run run) {
    try {
      return run.copies == null ? copyNext(run) : removeNext(run);
    } catch (RuntimeException e) {
      var pause = pauseAfter(run.tries);
      LOG.errorf(
          "The delivery %s couldn't be released, and is tried again after %s: %s",
          run.delivery(), pause, ErrorSummary.of(e));
      try {
        stop(run, run.tries + 1, clock.instant().plus(pause));
      } catch (RuntimeException again) {
        LOG.errorf(
            "The delivery %s waits for the end of its run: %s",
            run.delivery(), ErrorSummary.of(again));
      }
      return Step.FAILED;
    }
  }

  static Duration pauseAfter(int tries) {
    var pause = FIRST_PAUSE.multipliedBy(1L << Math.min(tries, 6));
    return pause.compareTo(LONGEST_PAUSE) < 0 ? pause : LONGEST_PAUSE;
  }

  private void stop(Run run, int tries, Instant next) {
    run(
        run.scope(),
        connection -> {
          ReleaseRows.stop(connection, run.delivery(), run.id, tries, next);
          return null;
        });
  }

  /** Whether a Delivery may be released at this moment. */
  private enum May {
    YES,
    /** It passed everything. But the practice is suspended, or the address isn't usable now. */
    NOT_NOW,
    NO
  }

  /**
   * @param request null when the Delivery is gone
   * @param sent null when it isn't what was sent last
   * @param files all of it, or nothing when one of them still waits
   */
  private record Asked(May may, UUID request, DeliveryRows.Row sent, List<Ready> files) {
    private static final Asked GONE = new Asked(May.NO, null, null, List.of());
  }

  /** Everything that it depends on stays as it is found here until the transaction ends. */
  private Asked ask(Connection connection, UUID delivery) throws SQLException {
    PracticeLock.hold(connection);
    var request = DeliveryRows.requestOf(connection, delivery).orElse(null);
    if (request == null) {
      return Asked.GONE;
    }
    var entry = RequestRows.entryOf(connection, request).orElseThrow();
    Addresses.hold(connection, entry);
    PackRows.hold(connection, RequestRows.packOf(connection, request).orElseThrow());
    RequestLifecycle.hold(connection, request);
    var newest =
        DeliveryRows.of(connection, request).stream()
            .findFirst()
            .filter(row -> row.id().equals(delivery) && !row.isDraft());
    if (newest.isEmpty() || FilesStage.of(connection, request) != FilesStage.CHECKING) {
      return new Asked(May.NO, request, null, List.of());
    }
    // From here on, whatever a check says comes after this.
    var ready = ReleasedFiles.ready(connection, delivery);
    if (ready.isEmpty() || RefusedFiles.open(connection, delivery).count() > 0) {
      return new Asked(May.NO, request, newest.get(), List.of());
    }
    var worker = new Caller.Worker(PracticeStates.current(connection));
    var isUsable =
        gate.decide(worker, Action.RELEASE_RECORDS) == Decision.ALLOWED
            && RequestEmails.stateOf(
                    connection, entry, RequestRows.markOf(connection, request), clock.instant())
                == Validity.YES;
    return new Asked(isUsable ? May.YES : May.NOT_NOW, request, newest.get(), ready);
  }

  /** The first step. Null when there is nothing to do. */
  private Run begin(Connection connection, Due due) throws SQLException {
    var asked = ask(connection, due.delivery());
    var now = clock.instant();
    // Another server can have been faster.
    var before = ReleaseRows.hold(connection, due.delivery()).filter(row -> row.isDue(now));
    if (asked.request() == null || before.isEmpty()) {
      return null;
    }
    if (asked.may() != May.YES) {
      if (before.get().since() == null) {
        if (asked.may() == May.NOT_NOW) {
          ReleaseRows.lookAgain(connection, due.delivery(), now.plus(LOOK_AGAIN));
        }
        return null;
      }
      var worker = new Caller.Worker(PracticeStates.current(connection));
      if (gate.decide(worker, Action.REMOVE_UNSENT_UPLOADS) != Decision.ALLOWED) {
        throw new IllegalStateException("The gate refuses to remove copies");
      }
    }
    var run =
        new Run(
            UUID.randomUUID(),
            due,
            asked.may() == May.YES ? asked.files() : List.of(),
            before.get().tries());
    ReleaseRows.begin(connection, due.delivery(), run.id, asked.may() == May.YES, now, nextEnd());
    if (asked.may() != May.YES) {
      findCopies(connection, run);
    }
    return run;
  }

  /** After its own question and one of each other one. */
  private Instant nextEnd() {
    return clock.instant().plus(longestOwned(files.longestCopy()));
  }

  /** Once nobody heard of a run for so long, another one can begin. */
  public static Duration longestOwned(Duration longestCopy) {
    return longestCopy.multipliedBy(AT_ONCE).plus(MARGIN);
  }

  /** Before each question to a store. */
  private ReleaseRows.Turn turnOf(Run run) {
    return run(
        run.scope(), connection -> ReleaseRows.goOn(connection, run.delivery(), run.id, nextEnd()));
  }

  private Step copyNext(Run run) {
    switch (turnOf(run)) {
      case NOT_OURS -> {
        return Step.DONE;
      }
      case NOT_WANTED -> {
        return beginRemoval(run);
      }
      case YES -> {}
    }
    if (run.copied == run.files.size()) {
      return release(run);
    }
    var file = run.files.get(run.copied);
    var copied = files.copy(file);
    if (copied == Copied.YES) {
      run.copied++;
      return Step.MORE;
    }
    refuse(run, file, copied);
    return beginRemoval(run);
  }

  /** Every copy is there. */
  private Step release(Run run) {
    // Once more when something that the receipt says changed meanwhile, such as a name.
    for (var tries = 0; tries < 2; tries++) {
      var prepared = run(run.scope(), connection -> prepare(connection, run));
      if (prepared == null) {
        return beginRemoval(run);
      }
      receipts.store(prepared.file());
      switch (run(run.scope(), connection -> finish(connection, run, prepared))) {
        case RELEASED, NOT_OURS -> {
          return Step.DONE;
        }
        case NO -> {
          return beginRemoval(run);
        }
        case OTHER_WORDS -> {}
      }
    }
    throw new TemporarilyUnavailableException("The words of a receipt changed twice");
  }

  /**
   * Where it arrived, there is another object now than the one that was scanned, or none. That is
   * right when nobody wants the file any more and it was deleted. Only otherwise it was exchanged.
   */
  private void refuse(Run run, Ready file, Copied copied) {
    var isExchanged =
        run(
            run.scope(),
            connection -> {
              ask(connection, run.delivery());
              return files.refuse(connection, file);
            });
    if (isExchanged) {
      LOG.errorf("The file %s isn't the one that was scanned: %s", file.id(), copied);
    }
  }

  private record Prepared(Receipts.Written receipt, NewFile file) {}

  /** What came of the last step. */
  private enum Outcome {
    RELEASED,
    /** It can't be released now, so the copies must go. */
    NO,
    /** It isn't the turn of this run any more. Whoever comes next finds everything as it is. */
    NOT_OURS,
    /** The receipt says something that isn't so any more. */
    OTHER_WORDS
  }

  /** The third step. Null when nothing can be released any more. */
  private Prepared prepare(Connection connection, Run run) throws SQLException {
    var delivery = run.delivery();
    var asked = ask(connection, delivery);
    if (asked.may() != May.YES || !asked.files().equals(run.files)) {
      return null;
    }
    var leftOut = leftOut(connection, delivery);
    var now = clock.instant();
    var addUntil = addUntil(connection, asked.request(), leftOut, now, deletedOn(connection, now));
    var receipt = write(connection, asked, leftOut, addUntil, now);
    return new Prepared(
        receipt,
        receipts
            .begin(connection, delivery, receipt)
            .orElseThrow(
                () -> new TemporarilyUnavailableException("Too many receipts were begun")));
  }

  private Receipts.Written write(
      Connection connection, Asked asked, List<RefusedWhy> leftOut, Instant addUntil, Instant now)
      throws SQLException {
    // While the link is locked, nobody can add anything, and Staff must unlock it first.
    var isUsable = addUntil != null && !lifecycle.isLocked(connection, asked.request());
    return Receipts.write(
        connection,
        asked.request(),
        asked.sent().sent(),
        asked.files().size(),
        leftOut.isEmpty(),
        isUsable ? LastTime.of(addUntil, TimeZones.zone(connection), now) : null);
  }

  /** By the calendar of the practice, and fixed from now on, whatever somebody chooses later. */
  private static Instant deletedOn(Connection connection, Instant now) throws SQLException {
    return TimeZones.after(
        connection, now, SettingValues.period(connection, Setting.UNCONFIRMED_RECORD));
  }

  /** Until when the sender can add what was left out. Null when nothing was, or nobody can. */
  private Instant addUntil(
      Connection connection, UUID request, List<RefusedWhy> leftOut, Instant now, Instant deletedOn)
      throws SQLException {
    return leftOut.isEmpty() ? null : lifecycle.canAddUntil(connection, request, now, deletedOn);
  }

  /** Why each file is missing that the sender left out. D-24, open: see makesIncomplete. */
  private static List<RefusedWhy> leftOut(Connection connection, UUID delivery)
      throws SQLException {
    return RefusedFiles.of(connection, delivery).stream()
        .filter(file -> file.isLeftOut() && file.why().makesIncomplete())
        .map(RefusedFiles.Shown::why)
        .sorted()
        .toList();
  }

  /**
   * The fourth step: all of it or nothing. Exactly what was copied is released, and nothing when
   * anything is different by now.
   */
  private Outcome finish(Connection connection, Run run, Prepared prepared) throws SQLException {
    var delivery = run.delivery();
    var asked = ask(connection, delivery);
    if (asked.may() != May.YES || !asked.files().equals(run.files)) {
      return Outcome.NO;
    }
    var leftOut = leftOut(connection, delivery);
    var request = asked.request();
    var now = clock.instant();
    var end = deletedOn(connection, now);
    var addUntil = addUntil(connection, request, leftOut, now, end);
    // Also when the day changed until which something can be added.
    if (!write(connection, asked, leftOut, addUntil, now).equals(prepared.receipt())) {
      return Outcome.OTHER_WORDS;
    }
    // What was refused and left out since the last look of the other job.
    DeliveryWork.noteRefused(connection, history, request, delivery);
    if (!ReleaseRows.release(connection, delivery, run.id, leftOut, now)) {
      return Outcome.NOT_OURS;
    }
    ReleasedFiles.release(connection, asked.files(), now, end);
    lifecycle.receive(connection, request, now, addUntil);
    history.record(
        connection,
        HistoryEvent.FILES_RECEIVED,
        Actor.JOB,
        request,
        Detail.of(Detail.Name.FILES, asked.files().size()),
        Detail.of(Detail.Name.NUMBER, leftOut.size()));
    if (!receipts.give(
        connection, request, delivery, prepared.receipt(), prepared.file(), leftOut.isEmpty())) {
      throw new TemporarilyUnavailableException("A receipt was stored too long ago");
    }
    arrivals.tell(connection, delivery);
    return Outcome.RELEASED;
  }

  /** Nothing can be released now, so every copy goes. */
  private Step beginRemoval(Run run) {
    run(
        run.scope(),
        connection -> {
          ReleaseRows.beginRemoval(connection, run.delivery(), run.id, clock.instant());
          findCopies(connection, run);
          return null;
        });
    return Step.MORE;
  }

  /** Those of given-up files too: one can still be written at this moment. */
  private static void findCopies(Connection connection, Run run) throws SQLException {
    run.copies = new ArrayDeque<>(ReleasedFiles.notReleased(connection, run.delivery()));
  }

  /**
   * Everything that isn't released goes from the store of the Records. Only then is it written down
   * that no copy is left. {@link com.filesacross.core.files.RemovalWork} deletes those of given-up
   * files once more.
   */
  private Step removeNext(Run run) {
    if (turnOf(run) == ReleaseRows.Turn.NOT_OURS) {
      return Step.DONE;
    }
    var copy = run.copies.peek();
    if (copy != null) {
      files.removeCopy(copy);
      run.copies.remove();
      return Step.MORE;
    }
    run(
        run.scope(),
        connection -> {
          ReleaseRows.noCopiesLeft(connection, run.delivery(), run.id);
          return null;
        });
    return Step.DONE;
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
