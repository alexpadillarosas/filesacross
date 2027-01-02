package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

/**
 * The email that warns a practice before files are deleted that nobody confirmed (FR-26). It says
 * for which Request and when, and nothing else: no name, no file, and not how many.
 *
 * <p>It is about the Delivery. A later one takes the place of an earlier one that still waits. The
 * deletion waits until the last one has left: see {@link RecordEnd}.
 */
@ApplicationScoped
public class DeletionWarnings implements ModuleEmails {

  /**
   * A last warning leaves at least so long before the deletion. One that waited for longer is given
   * up, and then {@link UnconfirmedRecords} writes another one with the day that is right then.
   */
  private static final Duration LEAST_TIME = Duration.ofHours(12);

  private final Outbox outbox;
  private final History history;
  private final Clock clock;

  public DeletionWarnings(Outbox outbox, History history, Clock clock) {
    this.outbox = outbox;
    this.history = history;
    this.clock = clock;
  }

  /**
   * In the transaction that wrote down that it was due. Everything of the Request is held. An
   * earlier one that left stays in the outbox, so that it is still heard of when it comes back.
   */
  void add(Connection connection, RecordEnd one, boolean isLast) throws SQLException {
    note(connection, one, isLast);
    removeWaiting(connection, one.delivery());
    outbox.addWithoutAddress(
        connection,
        Subject.endingFiles(one.delivery()),
        Wordings.letter(
            connection,
            Template.FILES_DELETED_SOON,
            Map.of(
                Field.REFERENCE,
                RequestRows.referenceOf(connection, one.request()),
                Field.DATE,
                Letter.date(one.day(connection))),
            RequestEmails.WORDS),
        isLast ? one.deletion().minus(LEAST_TIME) : one.deletion());
  }

  private void note(Connection connection, RecordEnd one, boolean isLast) throws SQLException {
    try (var change =
        connection.prepareStatement(
            isLast
                ? "UPDATE transfers.delivery SET last_warned_for = ?, last_warned_at = ? WHERE id = ?"
                : "UPDATE transfers.delivery SET first_warned_for = ? WHERE id = ?")) {
      var place = 1;
      change.setObject(place++, one.end().atOffset(ZoneOffset.UTC));
      if (isLast) {
        // As exact as the IDs of emails, by which it is found again.
        change.setObject(
            place++, one.now().truncatedTo(ChronoUnit.MILLIS).atOffset(ZoneOffset.UTC));
      }
      change.setObject(place, one.delivery());
      change.executeUpdate();
    }
  }

  /** Its files go, so nobody needs to hear of their end. */
  void removeWaiting(Connection connection, UUID delivery) throws SQLException {
    outbox.removeWaiting(connection, Subject.endingFiles(delivery));
  }

  @Override
  public Letter.Words words() {
    return RequestEmails.WORDS;
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.FILES_DELETED_SOON;
  }

  /**
   * While its files are there, and the day that it names is still the right one. After a suspension
   * it isn't, and then {@link UnconfirmedRecords} adds another one.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    return isRight(connection, email.subject()) ? Validity.YES : Validity.NO;
  }

  private boolean isRight(Connection connection, UUID delivery) throws SQLException {
    return RecordEnd.of(connection, delivery, clock.instant())
        .filter(one -> one.isLastWarned() || isFirst(one))
        .isPresent();
  }

  /**
   * Whether the first warning is the one that counts now. Also after a last one, when the time of
   * that was made shorter since then: the first one can come after it.
   */
  private static boolean isFirst(RecordEnd one) {
    return one.end().equals(one.firstWarnedFor())
        && (!one.end().equals(one.lastWarnedFor()) || !one.isWarnedInTime());
  }

  /**
   * Nobody misses one that wasn't right any more. After a last one another one is written, and when
   * none ever leaves, the deletion itself says so.
   */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    if (RecordEnd.of(connection, email.subject(), clock.instant())
        .filter(DeletionWarnings::isFirst)
        .isPresent()) {
      recordNotDelivered(connection, email);
    }
  }

  /** Not once the files were confirmed, or when the day has moved. */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (EndNotices.isNotDelivered(kind)
        && !EndNotices.isNotDelivered(before)
        && isRight(connection, email.subject())) {
      recordNotDelivered(connection, email);
    }
  }

  private void recordNotDelivered(Connection connection, Sent email) throws SQLException {
    var request = DeliveryRows.requestOf(connection, email.subject());
    if (request.isPresent()) {
      history.record(
          connection, HistoryEvent.DELETION_WARNING_NOT_DELIVERED, Actor.JOB, request.get());
    }
  }
}
