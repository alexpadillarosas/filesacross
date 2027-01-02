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
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

/**
 * The email that warns a practice before files are deleted that nobody confirmed (FR-26). It says
 * for which Request and when, and nothing else: no name, no file, and not how many.
 *
 * <p>It is about the Delivery. A later one takes the place of an earlier one. The deletion doesn't
 * wait for it: {@link UnconfirmedRecords} only asks when it was written.
 */
@ApplicationScoped
public class DeletionWarnings implements ModuleEmails {

  private final Outbox outbox;
  private final History history;
  private final Clock clock;

  public DeletionWarnings(Outbox outbox, History history, Clock clock) {
    this.outbox = outbox;
    this.history = history;
    this.clock = clock;
  }

  /** In the transaction that wrote down that it was due. Everything of the Request is held. */
  void add(Connection connection, RecordEnd one, boolean isLast) throws SQLException {
    var now = clock.instant();
    note(connection, one, isLast);
    Outbox.remove(connection, Subject.endingFiles(one.delivery()));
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
                Letter.date(one.day(connection, now))),
            RequestEmails.WORDS),
        one.deletion(now));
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
        change.setObject(place++, clock.instant().atOffset(ZoneOffset.UTC));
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
    var found = RecordEnd.of(connection, delivery, clock.instant());
    return found.isPresent()
        && !found.get().isStoppedSince()
        && (found.get().end().equals(found.get().lastWarnedFor())
            || found.get().end().equals(found.get().firstWarnedFor()));
  }

  /** Nobody misses one that wasn't right any more. */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    if (isRight(connection, email.subject())) {
      recordNotDelivered(connection, email);
    }
  }

  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (EndNotices.isNotDelivered(kind) && !EndNotices.isNotDelivered(before)) {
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
