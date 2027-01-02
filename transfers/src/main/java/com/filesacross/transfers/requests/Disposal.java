package com.filesacross.transfers.requests;

import com.filesacross.core.access.Grants;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * Deletes Requests that ended without a signature, for good (AD-6). Only the private command does
 * that, with a database role of its own, and never the running server. What stays of each is one
 * entry in the History of the practice, which says that there was one.
 *
 * <p>The application stores when each one is due, but that alone is never enough. What decides is
 * what the database itself noted: that it was never signed, and was closed at least 6 days ago. The
 * same rules bind that role too, whatever it is asked for. They look at the Request and the pack,
 * so everything about those two goes before them.
 */
public final class Disposal {

  /** The clean-up of the server tries every hour, so by then it needs somebody's help. */
  private static final Duration LONGEST_WAIT = Duration.ofDays(3);

  /** One whose time is over, unless something changed meanwhile. */
  public record Due(UUID request, PracticeScope practice) {}

  public enum Result {
    DELETED,
    /** It is open again, or was deleted by another run. */
    NOT_DUE,
    /** A form that was begun has a file, which the clean-up of the server must remove first. */
    WAITS_FOR_FILES,
    /** The same, for days. */
    WAITS_TOO_LONG,
    /** It is due, but the database doesn't let it go. Nothing was deleted. */
    IN_DOUBT
  }

  private final Transactions transactions;
  private final Gate gate;
  private final History history;
  private final Clock clock;

  public Disposal(Transactions transactions, Gate gate, History history, Clock clock) {
    this.transactions = transactions;
    this.gate = gate;
    this.history = history;
    this.clock = clock;
  }

  /** In every practice, the oldest first. */
  public List<Due> due(Caller.ServerCommand command) {
    var decision = gate.decide(command, Action.DELETE_UNSIGNED_REQUESTS);
    if (decision != Decision.ALLOWED) {
      throw new RefusedException(decision);
    }
    return transactions.run(
        PracticeScope.NONE,
        connection -> {
          try (var question =
              connection.prepareStatement(
                  "SELECT found_id, found_practice_id FROM transfers.find_due_deletions(?)")) {
            question.setObject(1, now());
            try (var answer = question.executeQuery()) {
              var due = new ArrayList<Due>();
              while (answer.next()) {
                due.add(
                    new Due(
                        answer.getObject(1, UUID.class),
                        PracticeScope.of(answer.getObject(2, UUID.class))));
              }
              return due;
            }
          }
        });
  }

  /** All of it or nothing, so it can stop at any moment and run again. */
  public Result delete(Due due) {
    return LimitedTime.run(
        transactions,
        due.practice(),
        "Deleting a Request",
        connection -> delete(connection, due.request()));
  }

  private Result delete(Connection connection, UUID request) throws SQLException {
    var found = RequestRows.packOf(connection, request);
    if (found.isEmpty()) {
      return Result.NOT_DUE;
    }
    var pack = found.get();
    PackRows.hold(connection, pack);
    var isLast = isLast(connection, pack);
    var decision = decide(connection, request, isLast ? pack : null);
    if (decision != Result.DELETED) {
      return decision;
    }
    var all = isLast ? List.of(request, pack) : List.of(request);
    if (isLast) {
      // First, because whoever ends one of them holds it and then adds an entry to the History.
      // Either that entry is there by now, or they find nothing to end.
      Grants.delete(connection, pack);
    }
    Outbox.delete(connection, all);
    History.delete(connection, all);
    deleteOne(connection, "DELETE FROM transfers.request WHERE id = ?", request);
    if (isLast) {
      deleteOne(connection, "DELETE FROM transfers.signing_pack WHERE id = ?", pack);
    }
    history.record(connection, HistoryEvent.REQUEST_DELETED, Actor.JOB, null);
    return Result.DELETED;
  }

  /** The others of the pack need the details of the Patient, whatever their status is. */
  private static boolean isLast(Connection connection, UUID pack) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT count(*) = 1 FROM transfers.request WHERE pack_id = ?")) {
      question.setObject(1, pack);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  /**
   * @param pack that goes with it, or null
   * @return {@link Result#DELETED} when it may be deleted now
   */
  private Result decide(Connection connection, UUID request, UUID pack) throws SQLException {
    boolean isLongDue;
    try (var question =
        connection.prepareStatement(
            """
            SELECT delete_at <= ? FROM transfers.request
            WHERE id = ? AND status = 'CLOSED' AND delete_at <= ? FOR UPDATE\
            """)) {
      question.setObject(1, now().minus(LONGEST_WAIT));
      question.setObject(2, request);
      question.setObject(3, now());
      try (var answer = question.executeQuery()) {
        if (!answer.next()) {
          return Result.NOT_DUE;
        }
        isLongDue = answer.getBoolean(1);
      }
    }
    // A statement of its own, which sees what was there when the row was held.
    if (!mayBeForgotten(connection, request) || pack != null && !mayBeForgotten(connection, pack)) {
      return Result.IN_DOUBT;
    }
    // A scan that somebody was confirming belongs to the Request.
    var files = EnumSet.of(FileVault.of(connection, request));
    if (pack != null) {
      files.add(FileVault.of(connection, pack));
    }
    if (files.contains(FileVault.Files.KEPT)) {
      return Result.IN_DOUBT;
    }
    if (files.contains(FileVault.Files.UNFINISHED)) {
      return isLongDue ? Result.WAITS_TOO_LONG : Result.WAITS_FOR_FILES;
    }
    return Result.DELETED;
  }

  private static boolean mayBeForgotten(Connection connection, UUID id) throws SQLException {
    try (var question = connection.prepareStatement("SELECT transfers.may_be_forgotten(?)")) {
      question.setObject(1, id);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }

  private static void deleteOne(Connection connection, String sql, UUID id) throws SQLException {
    try (var change = connection.prepareStatement(sql)) {
      change.setObject(1, id);
      if (change.executeUpdate() != 1) {
        // A rule of the database hid it. Everything is undone.
        throw new IllegalStateException("The database keeps what was to be deleted");
      }
    }
  }

  private OffsetDateTime now() {
    return clock.instant().atOffset(ZoneOffset.UTC);
  }
}
