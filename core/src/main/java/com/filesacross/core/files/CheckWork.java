package com.filesacross.core.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.database.Lookups;
import com.filesacross.core.database.Lookups.Due;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.FileCheck.Question;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * Has each file that the scanner passed looked into, one at a time over all practices (AD-8). What
 * can't be decided after some tries is refused: a file never waits without an end, and never goes
 * on without an answer. No file holds up those of others.
 *
 * <p>One thread at a time runs it. What it remembers itself may be lost with the server.
 */
@ApplicationScoped
public class CheckWork {

  private static final Logger LOG = Logger.getLogger(CheckWork.class);

  /** Then what can't be decided is refused. */
  static final int MOST_TRIES = 3;

  /** After a try without an answer. */
  static final Duration NEXT_TRY = Duration.ofMinutes(10);

  /** When it couldn't even begin, which says nothing about the file. */
  static final Duration NOT_NOW = Duration.ofMinutes(5);

  /** So many different files in a row without an answer, and the check itself is the problem. */
  static final int ALERT_AFTER = 3;

  private final Transactions transactions;
  private final IncomingFiles files;
  private final FileCheck check;
  private final LateAlert alerts;
  private final Gate gate;
  private final Clock clock;

  /** Those whose rows couldn't be read or written, and until when the others have their turn. */
  private final Map<UUID, Instant> leftAlone = new HashMap<>();

  /** Those without an answer since the last one with it. */
  private final Set<UUID> unanswered = new HashSet<>();

  private Instant pausedUntil = Instant.MIN;
  private UUID lastSubject;
  private boolean hasBegun;

  private volatile boolean isStopping;

  public CheckWork(
      Transactions transactions,
      IncomingFiles files,
      FileCheck check,
      LateAlert alerts,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.files = files;
    this.check = check;
    this.alerts = alerts;
    this.gate = gate;
    this.clock = clock;
  }

  /** No other file is begun. The one that is looked into doesn't lose a try when it is cut off. */
  public void stop() {
    isStopping = true;
  }

  public void runDue() {
    if (!hasBegun) {
      freeWhatWasTaken();
    }
    while (!isStopping && runOne()) {
      // the next one
    }
  }

  /**
   * An earlier server can have ended during a check. Once that is ended too, nobody has to wait for
   * its time. When nobody can say so, this is asked again at the next run, and until then it waits.
   */
  private void freeWhatWasTaken() {
    var taken =
        transactions.run(
            PracticeScope.NONE, connection -> Lookups.takenFiles(connection, clock.instant()));
    if (!taken.isEmpty()) {
      if (!check.endAll()) {
        return;
      }
      taken.forEach(this::giveFree);
    }
    hasBegun = true;
  }

  /** False when nothing is due, or nothing can be looked into now. */
  private boolean runOne() {
    var now = clock.instant();
    if (now.isBefore(pausedUntil)) {
      return false;
    }
    leftAlone.values().removeIf(until -> !until.isAfter(now));
    var due =
        transactions.run(
            PracticeScope.NONE,
            connection -> Lookups.dueCheck(connection, now, lastSubject, leftAlone.keySet()));
    if (due.isEmpty()) {
      return false;
    }
    try {
      lookInto(due.get());
    } catch (RuntimeException e) {
      leftAlone.put(due.get().id(), clock.instant().plus(NEXT_TRY));
      LOG.errorf(
          "The check of the file %s failed, and others go on: %s",
          due.get().id(), ErrorSummary.of(e));
    }
    return true;
  }

  private void lookInto(Due due) {
    var question = transactions.run(due.scope(), connection -> take(connection, due));
    if (question.isEmpty()) {
      // Something else happened to it since. It isn't due any more.
      return;
    }
    Answer answer;
    var isPerhapsRunning = false;
    try {
      answer = check.look(question.get());
    } catch (TemporarilyUnavailableException e) {
      // By the stop of the server. What follows is short, and needs the database.
      Thread.interrupted();
      LOG.errorf("The check of the file %s was cut off: %s", due.id(), ErrorSummary.of(e));
      // The program can still be at work, so its time runs on, and with it that of all others.
      isPerhapsRunning = true;
      answer = isStopping ? new Answer.NotNow() : new Answer.Nothing();
    }
    if (answer instanceof Answer.NotNow) {
      // The next one would only find the same.
      pausedUntil = clock.instant().plus(NOT_NOW);
    }
    try {
      note(due, question.get(), answer, isPerhapsRunning);
    } catch (RuntimeException e) {
      if (!isPerhapsRunning) {
        // So that only this one waits.
        giveFree(due);
      }
      throw e;
    }
    if (!isStopping) {
      count(due, answer);
    }
  }

  /** The Super Admin hears at once of a check that doesn't work, and not only after an hour. */
  private void count(Due due, Answer answer) {
    switch (answer) {
      case Answer.Passed _, Answer.Refused _, Answer.TimeOver _ -> unanswered.clear();
      case Answer.Nothing _, Answer.NoRoom _, Answer.NotNow _ -> unanswered.add(due.id());
    }
    if (unanswered.size() >= ALERT_AFTER) {
      unanswered.clear();
      transactions.run(
          PracticeScope.PLATFORM,
          connection -> {
            alerts.send(connection, LateAlert.Kind.CHECK_LATE, ALERT_AFTER);
            return null;
          });
    }
  }

  /** The try counts before it begins, so whatever happens to this server, there are never more. */
  private Optional<Question> take(Connection connection, Due due) throws SQLException {
    askTheGate(connection);
    var now = clock.instant();
    var file = ArrivedFile.hold(connection, due.id()).orElse(null);
    if (file == null || file.state() != IncomingState.CHECKING) {
      return Optional.empty();
    }
    if (file.checkTries() >= MOST_TRIES) {
      // The server ended during the last one.
      files.refuse(connection, file, RefusedWhy.NOT_SCANNABLE, null);
      return Optional.empty();
    }
    lastSubject = file.subject();
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET check_tries = check_tries + 1, taken_until = ?
            WHERE id = ?\
            """)) {
      change.setObject(1, now.plus(check.longest()).atOffset(ZoneOffset.UTC));
      change.setObject(2, file.id());
      change.executeUpdate();
    }
    var inside = EnumSet.noneOf(FileKind.class);
    for (var kind : FileKind.values()) {
      if (kind.isAccepted(connection)) {
        inside.add(kind);
      }
    }
    if (inside.isEmpty()) {
      // Nobody can add a file any more. Those that are there go on by what they are.
      inside.addAll(EnumSet.allOf(FileKind.class));
    }
    // The search in PDFs needs the most of the program. So the last try goes without it: a right
    // file isn't refused because the search can't bear it, and a person is asked. What a known form
    // says is compared each time.
    var isLast = file.checkTries() + 1 >= MOST_TRIES;
    var wanted = file.isRecord() ? files.wanted(connection, file.subject()) : null;
    return Optional.of(
        new Question(
            file.storedName(),
            file.tag(),
            file.size(),
            FileKind.of(file.name()).orElseThrow(),
            inside,
            SettingValues.bytes(connection, Setting.UNPACKED_SIZE),
            SettingValues.count(connection, Setting.UNPACKED_FILES),
            SettingValues.count(connection, Setting.UNPACKED_LEVELS),
            SettingValues.time(connection, Setting.CHECK_TIME),
            isLast ? 0 : SettingValues.count(connection, Setting.SEARCHED_PAGES),
            SettingValues.count(connection, Setting.SEARCHED_LETTERS),
            wanted));
  }

  private void askTheGate(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.CHECK_UPLOADS) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses to check files");
    }
  }

  /**
   * @param isPerhapsRunning whether the content can still be on the disk
   */
  private void note(Due due, Question question, Answer answer, boolean isPerhapsRunning) {
    transactions.run(
        due.scope(),
        connection -> {
          askTheGate(connection);
          var file = ArrivedFile.hold(connection, due.id()).orElse(null);
          if (file == null) {
            return null;
          }
          if (!isPerhapsRunning) {
            // Also of one that ended meanwhile, so that the others needn't wait for it.
            giveFree(connection, file);
          }
          if (file.state() == IncomingState.CHECKING && question.tag().equals(file.tag())) {
            decide(connection, file, answer);
          }
          LOG.infof(
              "The check of the file %s says %s", due.id(), answer.getClass().getSimpleName());
          return null;
        });
  }

  private void decide(Connection connection, ArrivedFile file, Answer answer) throws SQLException {
    switch (answer) {
      case Answer.Passed(var compared) -> pass(connection, file, compared);
      case Answer.Refused(var why, var inner) ->
          files.refuse(connection, file, why, cleaned(inner));
      case Answer.TimeOver() -> {
        // One more try, for when the computer was slow, and never a third one.
        if (file.checkTries() >= MOST_TRIES) {
          files.refuse(connection, file, RefusedWhy.TOO_MUCH, null);
        } else {
          tryAgain(connection, file, MOST_TRIES - 1, clock.instant().plus(NEXT_TRY));
        }
      }
      case Answer.Nothing() -> {
        if (file.checkTries() >= MOST_TRIES) {
          files.refuse(connection, file, RefusedWhy.NOT_SCANNABLE, null);
        } else {
          tryAgain(connection, file, file.checkTries(), clock.instant().plus(NEXT_TRY));
        }
      }
      case Answer.NoRoom _, Answer.NotNow _ -> {
        // After an ordered stop, nothing speaks against the start.
        var next = isStopping ? clock.instant() : clock.instant().plus(NOT_NOW);
        tryAgain(connection, file, Math.max(0, file.checkTries() - 1), next);
      }
    }
  }

  /** As a typed name. One that can't be shown isn't: the reason is right without it. */
  private static String cleaned(String inner) {
    var name = TypedName.clean(inner);
    return name.isEmpty() || TypedName.isTooLong(name) ? null : name;
  }

  private void giveFree(Due due) {
    transactions.run(
        due.scope(),
        connection -> {
          askTheGate(connection);
          var file = ArrivedFile.hold(connection, due.id());
          if (file.isPresent()) {
            giveFree(connection, file.get());
          }
          return null;
        });
  }

  private static void giveFree(Connection connection, ArrivedFile file) throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.incoming_file SET taken_until = NULL WHERE id = ?")) {
      change.setObject(1, file.id());
      change.executeUpdate();
    }
  }

  /**
   * It is safe. Only one that is certainly about the right person goes on by itself, and what is no
   * record, because nobody is there that it must be about.
   *
   * @param compared null when it wasn't, and then nobody knows whose it is
   */
  private void pass(Connection connection, ArrivedFile file, Compared compared)
      throws SQLException {
    var result = compared == null && file.isRecord() ? Compared.NOT_FOUND : compared;
    var next =
        result == null || result == Compared.MATCHED
            ? IncomingState.CLEARED
            : IncomingState.NEEDS_CONFIRMATION;
    try (var change =
        connection.prepareStatement(
            """
            UPDATE core.incoming_file SET state = ?, compared = ?, asked_at = ?
            WHERE id = ? AND state = 'CHECKING' AND etag = ?\
            """)) {
      change.setString(1, next.name());
      change.setString(2, result == null ? null : result.name());
      change.setObject(
          3,
          next == IncomingState.NEEDS_CONFIRMATION
              ? clock.instant().atOffset(ZoneOffset.UTC)
              : null,
          Types.TIMESTAMP_WITH_TIMEZONE);
      change.setObject(4, file.id());
      change.setString(5, file.tag());
      change.executeUpdate();
    }
    if (next == IncomingState.CLEARED) {
      RefusedFiles.isRight(connection, file.id());
    }
  }

  private static void tryAgain(Connection connection, ArrivedFile file, int tries, Instant next)
      throws SQLException {
    try (var change =
        connection.prepareStatement(
            "UPDATE core.incoming_file SET check_tries = ?, next_check = ? WHERE id = ?")) {
      change.setInt(1, tries);
      change.setObject(2, next.atOffset(ZoneOffset.UTC));
      change.setObject(3, file.id());
      change.executeUpdate();
    }
  }
}
