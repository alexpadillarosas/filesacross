package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.files.FilePurpose;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.FileVault.NewFile;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Optional;
import java.util.UUID;

/**
 * The receipt that an Old Practice gets once the practice has what it sent (FR-19). The email holds
 * all of it. The same words are stored as a file with their hash, and below them who sent the
 * files: that name is typed by whoever sent them, so it isn't in the email (D-22, open).
 *
 * <p>It names nobody whom the Request is about, and no file. {@link ReleaseWork} calls this. The
 * email is about the Delivery, so there is one for each, and it stays true whatever becomes of the
 * Request.
 */
@ApplicationScoped
public class Receipts implements ModuleEmails {

  /** Later, nobody waits for it any more. The time runs on while the practice is suspended. */
  static final Duration LONGEST_WAIT = Duration.ofDays(7);

  private final Outbox outbox;
  private final UploadLinks links;
  private final FileVault files;
  private final History history;
  private final Clock clock;

  public Receipts(Outbox outbox, UploadLinks links, FileVault files, History history, Clock clock) {
    this.outbox = outbox;
    this.links = links;
    this.files = files;
    this.history = history;
    this.clock = clock;
  }

  /**
   * One receipt that nobody has got yet.
   *
   * @param stored the letter as one text, with the name of the sender
   */
  record Written(Letter letter, String stored) {

    /** Nothing of what it says. */
    @Override
    public String toString() {
      return "A receipt";
    }
  }

  /**
   * From what is so at this moment. Whoever calls this holds the Delivery, which was sent.
   *
   * @param count how many files the practice gets
   * @param addUntil until when the sender can add what was left out, or null when nobody can now
   */
  static Written write(
      Connection connection,
      UUID request,
      ShownDelivery.Sent sent,
      int count,
      boolean isComplete,
      LastTime addUntil)
      throws SQLException {
    var practice = Identities.standing(connection).lastChecked().identity();
    var zone = TimeZones.zone(connection);
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.BUSINESS_NAME, businessOf(connection, request));
    values.put(Field.PRACTICE_NAME, practice.name());
    values.put(Field.PHONE, FormWords.grouped(practice.phone()));
    values.put(Field.REFERENCE, RequestRows.referenceOf(connection, request));
    values.put(Field.SENT_AT, Letter.moment(sent.at(), zone));
    values.put(Field.NUMBER_OF_FILES, Integer.toString(count));
    if (!isComplete) {
      values.put(
          Field.UNTIL,
          addUntil == null
              ? RequestEmails.WORDS.line("nothing-to-do")
              : stillOpen(addUntil, zone, values.get(Field.REFERENCE)));
    }
    var letter =
        Wordings.letter(
            connection,
            isComplete ? Template.SENDING_RECEIPT : Template.SENDING_RECEIPT_INCOMPLETE,
            values,
            RequestEmails.WORDS);
    return new Written(
        letter,
        "%s\n\n%s\n\n%s %s\n"
            .formatted(
                letter.subject(),
                letter.body().strip(),
                RequestEmails.WORDS.line("sent-by"),
                sent.senderName()));
  }

  /** That the link of the Request still works for what is missing. The link itself isn't here. */
  private static String stillOpen(LastTime until, ZoneId zone, String reference) {
    var words = RequestEmails.WORDS;
    return words
        .line("still-open")
        .formatted(
            until.at() == null
                ? words.line("still-open.day").formatted(Letter.date(until.day()))
                : Letter.moment(until.at(), zone),
            reference);
  }

  private static String businessOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT d.name FROM transfers.request r JOIN transfers.directory_entry d ON d.id = r.entry_id
            WHERE r.id = ?\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getString(1);
      }
    }
  }

  /** Nothing when too many were begun for this Delivery within an hour and never kept. */
  Optional<NewFile> begin(Connection connection, UUID delivery, Written receipt)
      throws SQLException {
    return files.begin(
        connection,
        FilePurpose.RECEIPT,
        delivery,
        receipt.stored().getBytes(StandardCharsets.UTF_8));
  }

  /** Outside a transaction. */
  void store(NewFile file) {
    files.store(file);
  }

  /**
   * In the transaction that releases the files. The address is the one that the Request went to,
   * and {@link ReleaseWork} found that it still is the right one.
   *
   * @return false when it was stored too long ago. Then everything must be undone
   */
  boolean give(
      Connection connection,
      UUID request,
      UUID delivery,
      Written receipt,
      NewFile file,
      boolean isComplete)
      throws SQLException {
    if (!keep(connection, request, delivery, "SENDING", file, clock.instant())) {
      return false;
    }
    var practice = Identities.standing(connection).lastChecked().identity();
    outbox.addFromPractice(
        connection,
        Subject.sentFiles(delivery, isComplete),
        receipt.letter(),
        RequestRows.sentToOf(connection, request),
        new Outbox.FromPractice(
            new EmailSender.Sender(RequestEmails.senderOf(practice.name()), practice.replyInbox()),
            null),
        clock.instant().plus(LONGEST_WAIT));
    return true;
  }

  /**
   * Of each kind, a Delivery has one.
   *
   * @param kind as the database names it
   * @param at when that happened of which it is the receipt
   * @return as {@link #give}
   */
  boolean keep(
      Connection connection, UUID request, UUID delivery, String kind, NewFile file, Instant at)
      throws SQLException {
    if (!files.keep(connection, file)) {
      return false;
    }
    try (var change =
        connection.prepareStatement(
            """
            INSERT INTO transfers.receipt (id, request_id, delivery_id, kind, file_id, made_at)
            VALUES (?, ?, ?, ?, ?, ?)\
            """)) {
      change.setObject(1, Ids.next(at));
      change.setObject(2, request);
      change.setObject(3, delivery);
      change.setString(4, kind);
      change.setObject(5, file.id());
      change.setObject(6, at.atOffset(ZoneOffset.UTC));
      change.executeUpdate();
    }
    return true;
  }

  @Override
  public Letter.Words words() {
    return RequestEmails.WORDS;
  }

  @Override
  public String wordsOf(Field field) {
    return field == Field.UNTIL
        ? stillOpen(new LastTime(LocalDate.of(2027, 2, 28), null), ZoneOffset.UTC, "7KQ-4TX")
        : "";
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.SENDING_RECEIPT || template == Template.SENDING_RECEIPT_INCOMPLETE;
  }

  /**
   * It says what happened, so it leaves whatever became of the Request. Only the address counts:
   * nobody else may get it.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    var request = DeliveryRows.requestOf(connection, email.subject());
    if (request.isEmpty()) {
      return Validity.NO;
    }
    var mark = RequestRows.markOf(connection, request.get());
    return mark == null || !recipient.equals(RequestRows.sentToOf(connection, request.get()))
        ? Validity.NO
        : RequestEmails.stateOf(
            connection,
            RequestRows.entryOf(connection, request.get()).orElseThrow(),
            mark,
            clock.instant());
  }

  /**
   * It can have waited until nobody can add anything any more. Then it mustn't ask for it. The
   * stored receipt stays as it was given.
   */
  @Override
  public Optional<Letter> wordsNow(Connection connection, Sent email) throws SQLException {
    if (email.template() != Template.SENDING_RECEIPT_INCOMPLETE) {
      return Optional.empty();
    }
    var request = DeliveryRows.requestOf(connection, email.subject()).orElseThrow();
    if (links.current(connection, request).filter(Link::isForAdding).isPresent()) {
      return Optional.empty();
    }
    var rounds = ReleaseRows.rounds(connection, request);
    // One for each of them, and in the same order.
    var received = History.endedFiles(connection, request, HistoryEvent.FILES_RECEIVED);
    var place = rounds.stream().map(ReleaseRows.Round::delivery).toList().indexOf(email.subject());
    var sent =
        DeliveryRows.of(connection, request).stream()
            .filter(row -> row.id().equals(email.subject()))
            .findFirst();
    if (place < 0 || rounds.size() != received.size() || sent.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        write(connection, request, sent.get().sent(), received.get(place).files(), false, null)
            .letter());
  }

  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    recordNotDelivered(connection, email, ReceiptKind.SENDING);
  }

  /** It stops no address, as every email but the one with the Request itself. */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (EndNotices.isNotDelivered(kind) && !EndNotices.isNotDelivered(before)) {
      recordNotDelivered(connection, email, ReceiptKind.SENDING);
    }
  }

  /** An entry without a kind is about the first one, because at first there was no other. */
  void recordNotDelivered(Connection connection, Sent email, ReceiptKind kind) throws SQLException {
    var request = DeliveryRows.requestOf(connection, email.subject());
    if (request.isPresent()) {
      history.record(
          connection,
          HistoryEvent.RECEIPT_NOT_DELIVERED,
          Actor.JOB,
          request.get(),
          kind == ReceiptKind.SENDING
              ? new Detail[0]
              : new Detail[] {Detail.of(Detail.Name.CHOICE, kind)});
    }
  }
}
