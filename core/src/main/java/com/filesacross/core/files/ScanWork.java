package com.filesacross.core.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.Lookups.Due;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.ScanResults.Result;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Takes in what the virus scanner says, asks again when it says nothing for too long, and tells the
 * Super Admin that files wait (AD-8, Q-14). A result only counts for exactly the object that
 * arrived. The same result twice, a late one, or one for another object changes nothing.
 *
 * <p>It holds only the row of the file, so whoever sends the files at this moment sees either all
 * of a result or nothing of it.
 */
@ApplicationScoped
public class ScanWork {

  private static final Logger LOG = Logger.getLogger(ScanWork.class);

  /** In one run. The rest waits in the queue. */
  static final Duration LONGEST_RUN = Duration.ofMinutes(1);

  /** After the scanner passed it. Then our own check doesn't work, or it is far too slow. */
  static final Duration CHECK_LATE = Duration.ofHours(1);

  private final Transactions transactions;
  private final IncomingFiles files;
  private final ScanResults results;
  private final LateAlert alerts;
  private final Gate gate;
  private final Clock clock;

  private volatile boolean isStopping;

  public ScanWork(
      Transactions transactions,
      IncomingFiles files,
      ScanResults results,
      LateAlert alerts,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.results = results;
    this.alerts = alerts;
    this.gate = gate;
    this.clock = clock;
  }

  /** What is under way is finished, and nothing else is begun. */
  public void stop() {
    isStopping = true;
  }

  /** None of the three keeps the others back: without the queue, the alert matters most. */
  public void runDue() {
    run("Reading results of the virus scanner", this::readResults);
    run("Asking for new scans", this::scanAgain);
    run("Looking for files that wait too long", this::alert);
  }

  private static void run(String name, Runnable work) {
    try {
      work.run();
    } catch (RuntimeException e) {
      LOG.errorf("%s failed: %s", name, ErrorSummary.of(e));
    }
  }

  private void readResults() {
    var end = clock.instant().plus(LONGEST_RUN);
    var isDone = false;
    while (!isDone && !isStopping && clock.instant().isBefore(end)) {
      // Those that stay in the queue are hidden there for a while, so this ends.
      var next = results.next();
      isDone = next.isEmpty();
      for (var result : next) {
        try {
          if (take(result)) {
            // Only now, so that a crash before this brings it again.
            results.remove(result);
          }
        } catch (RuntimeException e) {
          LOG.errorf("A result of the virus scanner couldn't be used: %s", ErrorSummary.of(e));
        }
      }
    }
  }

  /** False when it must come again. */
  private boolean take(Result result) {
    var found =
        transactions.run(
            PracticeScope.NONE,
            connection -> Lookups.incomingFile(connection, result.storedName()));
    // Of a file that is gone, or of something that was never ours.
    return found.isEmpty()
        || transactions.run(
            found.get().scope(), connection -> take(connection, found.get().id(), result));
  }

  private boolean take(Connection connection, UUID id, Result result) throws SQLException {
    askTheGate(connection);
    var file = ArrivedFile.hold(connection, id).orElse(null);
    if (file == null) {
      return true;
    }
    if (file.state() == IncomingState.UPLOADING) {
      // The scanner was faster than the page, which hasn't said yet that this is the whole file.
      return false;
    }
    // One that was given up before it arrived has none.
    if (!result.tag().equals(file.tag())) {
      LOG.warnf("The scan of the file %s was about another object", id);
      return true;
    }
    var verdict = ScanVerdict.of(result);
    if (file.state() == IncomingState.PASSED
        || file.state() == IncomingState.LOCKED
        || file.state() == IncomingState.REMOVING) {
      if (verdict == ScanVerdict.VIRUS) {
        noteLateVirus(connection, id);
      }
    } else if (verdict == ScanVerdict.VIRUS) {
      // Also after it passed before: the scanner learns new viruses every day.
      files.refuse(connection, file, RefusedWhy.VIRUS, null);
    } else if (file.state() == IncomingState.SCANNING) {
      if (verdict == ScanVerdict.PASSED) {
        beginCheck(connection, id);
      } else if (verdict.why() != null) {
        files.refuse(connection, file, verdict.why(), null);
      }
    }
    LOG.infof("The scan of the file %s says %s", id, verdict);
    return true;
  }

  /**
   * The practice has it, or had it until it was confirmed or blocked, or its time was over.
   * Somebody can have opened it, so the Super Admin hears of it. Nothing of one that the practice
   * never had.
   */
  private void noteLateVirus(Connection connection, UUID id) throws SQLException {
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET virus_found_at = ?
            WHERE id = ? AND passed_at IS NOT NULL AND virus_found_at IS NULL RETURNING practice_id\
            """)) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, id);
      try (var answer = change.executeQuery()) {
        if (answer.next()) {
          LateAlert.note(connection, LateAlert.Kind.VIRUS_AFTER_RELEASE, id);
          LOG.errorf(
              "The file %s has a virus, and the practice %s has it already",
              id, answer.getObject(1, UUID.class));
        }
      }
    }
  }

  private void beginCheck(Connection connection, UUID id) throws SQLException {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = 'CHECKING', checking_since = ?, next_check = ?
            WHERE id = ? AND state = 'SCANNING'\
            """)) {
      change.setObject(1, now);
      change.setObject(2, now);
      change.setObject(3, id);
      change.executeUpdate();
    }
  }

  private void askTheGate(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.CHECK_UPLOADS) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses to check files");
    }
  }

  private void scanAgain() {
    var due =
        transactions.run(
            PracticeScope.PLATFORM,
            connection ->
                Lookups.dueScans(
                    connection,
                    clock.instant().minus(SettingValues.time(connection, Setting.SCAN_LATE)),
                    SettingValues.count(connection, Setting.SCAN_TRIES)));
    for (var file : due) {
      if (isStopping) {
        return;
      }
      var storedName = transactions.run(file.scope(), connection -> noteScan(connection, file));
      if (storedName.isPresent()) {
        try {
          results.scanAgain(storedName.get());
        } catch (TemporarilyUnavailableException e) {
          // It counts, so nothing asks without an end. The others would only find out the same.
          LOG.errorf("A new scan of the file %s failed: %s", file.id(), ErrorSummary.of(e));
          return;
        }
      }
    }
  }

  /** Before anybody is asked, so that a crash costs one try and never brings one without an end. */
  private Optional<UUID> noteScan(Connection connection, Due file) throws SQLException {
    askTheGate(connection);
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET scan_asked_at = ?, scan_tries = scan_tries + 1
            WHERE id = ? AND state = 'SCANNING' RETURNING stored_name\
            """)) {
      change.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      change.setObject(2, file.id());
      try (var answer = change.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  private void alert() {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = clock.instant();
          var late =
              Lookups.lateFiles(
                  connection,
                  now.minus(SettingValues.time(connection, Setting.SCAN_LATE)),
                  now.minus(CHECK_LATE),
                  now.minus(RemovalWork.TOO_LONG));
          for (var one : late.entrySet()) {
            alerts.send(connection, LateAlert.Kind.valueOf(one.getKey()), one.getValue());
          }
          for (var kind : LateAlert.OF_ONE_FILE) {
            alerts.tell(connection, kind);
          }
          return null;
        });
  }
}
