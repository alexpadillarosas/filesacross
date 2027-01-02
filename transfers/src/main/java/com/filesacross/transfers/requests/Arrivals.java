package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff record that the Record arrived another way, such as on paper. That completes its Request
 * and stops everything that is open for it. Nobody can undo it, but {@link MoreFiles} can ask
 * again.
 *
 * <p>Files that the practice has are never deleted by it. Those that are still being checked are,
 * and only after somebody has read that.
 */
@ApplicationScoped
public class Arrivals {

  private static final String IS_HELD =
      """
      SELECT EXISTS (SELECT FROM transfers.delivery d
        WHERE d.request_id = ? AND d.released_at IS NOT NULL AND %s)\
      """
          .formatted(ReleasedFiles.hasOneToOpen("d.id"));

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final EndNotices notices;
  private final Clock clock;

  public Arrivals(
      Transactions transactions, RequestLifecycle lifecycle, EndNotices notices, Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.notices = notices;
    this.clock = clock;
  }

  /**
   * What the page showed when the person decided.
   *
   * @param since when it got that status
   * @param telling what the Old Practice would hear
   * @param asked the ID of the last time that somebody asked for more files, or null
   */
  public record Shown(Status status, Instant since, EndNotices.Telling telling, UUID asked) {}

  /** Counts once, however often it comes. */
  public ArrivalResult record(
      PracticeScope scope, SignedIn who, UUID request, Shown shown, Route route) {
    return LimitedTime.run(
        transactions,
        scope,
        "Recording an arrival",
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.RECORD_ARRIVED_ANOTHER_WAY);
          var found = hold(connection, request);
          if (found.isEmpty()) {
            return new ArrivalResult.NotFound();
          }
          var now = found.get();
          if (now.isArrived()) {
            // Again, because the answer was lost, or a colleague did the same.
            return now.route() == route
                ? new ArrivalResult.Done()
                : new ArrivalResult.ChangedMeanwhile();
          }
          if (now.status() == Status.RECEIVED) {
            return new ArrivalResult.Received();
          }
          if (!canArrive(now.status(), now.wasSent())
              || !isAsShown(connection, request, now, shown)
              // Otherwise nobody would phone an Old Practice that no email tells.
              || notices.tellingOf(connection, request) != shown.telling()) {
            return new ArrivalResult.ChangedMeanwhile();
          }
          if (isHeld(connection, request)) {
            return new ArrivalResult.FilesHeld();
          }
          lifecycle.arrive(connection, Actor.person(who.person()), request, route);
          return new ArrivalResult.Done();
        });
  }

  /**
   * Only once it was sent, and until its files are here (D-29 and D-54, open). One that is ready to
   * send was sent when somebody opened it again. The status table allows more, so this is the only
   * place that says it.
   *
   * @param status null when only a later release knows it
   */
  static boolean canArrive(Status status, boolean wasSent) {
    return switch (status) {
      case null -> false;
      case SENT, OPENED, CANNOT_UPLOAD, REFUSED, BEING_CHECKED -> true;
      case READY_TO_SEND -> wasSent;
      case WAITING_FOR_SIGNATURE, NEW_FROM_WEBSITE, RECEIVED, NOT_COLLECTED, COMPLETE, CLOSED ->
          false;
    };
  }

  /**
   * Whether the practice has files that somebody can still confirm. Once the Request is Complete,
   * nobody could, and they would be deleted unread (D-28, open). One in which a virus was found
   * doesn't count, because nobody can confirm it anyway.
   */
  static boolean isHeld(Connection connection, UUID request) throws SQLException {
    try (var question = connection.prepareStatement(IS_HELD)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /**
   * Whether the person has read what is so now. The same is said of most steps after sending. But
   * files that are being checked are deleted, and somebody must have read that about these files
   * and not about earlier ones. And what an old page showed answers nothing that was asked since.
   */
  private static boolean isAsShown(Connection connection, UUID request, Held now, Shown shown)
      throws SQLException {
    if (!FilesAsked.newest(connection, request).equals(Optional.ofNullable(shown.asked()))) {
      return false;
    }
    if (now.status() == Status.READY_TO_SEND || now.status() == Status.BEING_CHECKED) {
      return now.status() == shown.status() && now.since().equals(shown.since());
    }
    return shown.status().isAfterSending()
        && History.turns(connection, request, Status.CLOSED, shown.since()).outOf() == 0;
  }

  /**
   * @param isArrived whether it was completed this way, and nothing came after it
   * @param route the last one, or null
   */
  private record Held(
      Status status, Instant since, boolean wasSent, boolean isArrived, Route route) {}

  private static Optional<Held> hold(Connection connection, UUID request) throws SQLException {
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return Optional.empty();
    }
    PackRows.hold(connection, pack.get());
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.status, r.status_since, r.sent_to IS NOT NULL, %s, r.arrived_by
            FROM transfers.request r WHERE r.id = ? FOR NO KEY UPDATE\
            """
                .formatted(RequestRows.IS_ARRIVED))) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Held(
                    Known.of(Status.class, answer.getString(1)),
                    answer.getObject(2, OffsetDateTime.class).toInstant(),
                    answer.getBoolean(3),
                    answer.getBoolean(4),
                    Known.of(Route.class, answer.getString(5))))
            : Optional.empty();
      }
    }
  }
}
