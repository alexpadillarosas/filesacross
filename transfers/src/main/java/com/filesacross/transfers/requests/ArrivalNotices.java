package com.filesacross.transfers.requests;

import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The email that tells a practice that files have arrived (FR-25). It says for which Request and
 * until when they stay, and nothing else: no name, no file, not from whom and not how many.
 *
 * <p>It is about the Delivery, so there is one for each. {@link ReleaseWork} adds it in the
 * transaction that releases the files, so it exists exactly when they do.
 */
@ApplicationScoped
public class ArrivalNotices implements ModuleEmails {

  /** Later, the page has said it long ago. The time runs on while the practice is suspended. */
  static final Duration LONGEST_WAIT = Duration.ofDays(7);

  private final Outbox outbox;
  private final History history;
  private final Clock clock;

  public ArrivalNotices(Outbox outbox, History history, Clock clock) {
    this.outbox = outbox;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Nothing when the practice has no Reply Inbox that was checked. The page says it all the same.
   */
  void tell(Connection connection, UUID delivery) throws SQLException {
    if (Identities.inboxForNotices(connection).isEmpty()) {
      return;
    }
    outbox.addWithoutAddress(
        connection,
        Subject.arrivedFiles(delivery),
        letter(connection, RecordEnd.of(connection, delivery, clock.instant()).orElseThrow()),
        clock.instant().plus(LONGEST_WAIT));
  }

  private Letter letter(Connection connection, RecordEnd one) throws SQLException {
    return Wordings.letter(
        connection,
        Template.RECORD_ARRIVED,
        Map.of(
            Field.REFERENCE,
            RequestRows.referenceOf(connection, one.request()),
            Field.DATE,
            Letter.date(one.day(connection, clock.instant()))),
        RequestEmails.WORDS);
  }

  /** It can have waited for the end of a suspension, and then the files stay longer. */
  @Override
  public Optional<Letter> wordsNow(Connection connection, Sent email) throws SQLException {
    var found =
        RecordEnd.of(connection, email.subject(), clock.instant())
            .filter(one -> !one.end().equals(one.stored()));
    return found.isEmpty() ? Optional.empty() : Optional.of(letter(connection, found.get()));
  }

  @Override
  public Letter.Words words() {
    return RequestEmails.WORDS;
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.RECORD_ARRIVED;
  }

  /**
   * While there is one to download, and nobody has downloaded any. Nobody signs in for files that
   * are gone or blocked, and whoever downloaded one knows that they are here.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    return isNeeded(connection, email.subject()) ? Validity.YES : Validity.NO;
  }

  private static boolean isNeeded(Connection connection, UUID delivery) throws SQLException {
    var files = ReleasedFiles.received(connection, delivery);
    return files.stream().anyMatch(file -> !file.isBlocked())
        && files.stream().allMatch(file -> file.firstDownloadedAt() == null);
  }

  /** Nobody misses one that wasn't needed any more. */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    if (isNeeded(connection, email.subject())) {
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
          connection, HistoryEvent.ARRIVAL_EMAIL_NOT_DELIVERED, Actor.JOB, request.get());
    }
  }
}
