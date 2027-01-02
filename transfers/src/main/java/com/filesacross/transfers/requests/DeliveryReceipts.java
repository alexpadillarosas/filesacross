package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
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
import com.filesacross.core.files.FileVault.NewFile;
import com.filesacross.core.identity.Identities;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The receipt that both practices get once the files were confirmed (FR-19): for which Request, how
 * many, and when. It names nobody, no file and not who confirmed. What the Old Practice gets is
 * also stored, once for both. Nobody can open that on a page, because the emails hold all of it.
 *
 * <p>It is about the newest Delivery, so a later one gets a receipt of its own. {@link
 * RightPatient} calls this.
 */
@ApplicationScoped
public class DeliveryReceipts implements ModuleEmails {

  /**
   * @param confirmed the files that somebody confirmed
   * @param blocked those with a virus that was found late. Nobody confirmed them, and they are
   *     deleted too
   */
  record Count(int confirmed, int blocked) {

    private String blockedText() {
      return switch (blocked) {
        case 0 -> "";
        case 1 -> RequestEmails.WORDS.line("blocked-files.one");
        default -> RequestEmails.WORDS.line("blocked-files.many").formatted(blocked);
      };
    }
  }

  private final Receipts receipts;
  private final Outbox outbox;

  public DeliveryReceipts(Receipts receipts, Outbox outbox) {
    this.receipts = receipts;
    this.outbox = outbox;
  }

  /**
   * From what is so at this moment.
   *
   * @param count of the files
   */
  Receipts.Written write(Connection connection, UUID request, Count count, Instant at)
      throws SQLException {
    var values = values(connection, request, count, at);
    values.put(
        Field.PRACTICE_NAME, Identities.standing(connection).lastChecked().identity().name());
    var letter =
        Wordings.letter(connection, Template.DELIVERY_RECEIPT, values, RequestEmails.WORDS);
    return new Receipts.Written(
        letter, "%s\n\n%s\n".formatted(letter.subject(), letter.body().strip()));
  }

  private static Map<Field, String> values(
      Connection connection, UUID request, Count count, Instant at) throws SQLException {
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.REFERENCE, RequestRows.referenceOf(connection, request));
    values.put(Field.NUMBER_OF_FILES, Integer.toString(count.confirmed()));
    values.put(Field.BLOCKED_FILES, count.blockedText());
    values.put(Field.CONFIRMED_AT, Letter.moment(at, TimeZones.zone(connection)));
    return values;
  }

  NewFile begin(Connection connection, UUID delivery, Receipts.Written receipt)
      throws SQLException {
    return receipts
        .begin(connection, delivery, receipt)
        .orElseThrow(() -> new TemporarilyUnavailableException("Too many receipts were begun"));
  }

  /** Outside a transaction. */
  void store(NewFile file) {
    receipts.store(file);
  }

  /**
   * In the transaction that gives up the files.
   *
   * @throws TemporarilyUnavailableException when it was stored too long ago. Then everything is
   *     undone
   */
  void give(
      Connection connection,
      UUID request,
      UUID delivery,
      Receipts.Written receipt,
      NewFile file,
      Count count,
      Instant at)
      throws SQLException {
    if (!receipts.keep(connection, request, delivery, "DELIVERY", file, at)) {
      throw new TemporarilyUnavailableException("A receipt was stored too long ago");
    }
    var practice = Identities.standing(connection).lastChecked().identity();
    var end = at.plus(Receipts.LONGEST_WAIT);
    outbox.addFromPractice(
        connection,
        Subject.confirmedFiles(delivery),
        receipt.letter(),
        RequestRows.sentToOf(connection, request),
        new Outbox.FromPractice(
            new EmailSender.Sender(RequestEmails.senderOf(practice.name()), practice.replyInbox()),
            null),
        end);
    // Details that were checked always have a Reply Inbox, so there is one to send it to.
    outbox.addWithoutAddress(
        connection,
        Subject.confirmedFilesForPractice(delivery),
        Wordings.letter(
            connection,
            Template.DELIVERY_RECEIPT_COPY,
            values(connection, request, count, at),
            RequestEmails.WORDS),
        end);
  }

  /**
   * The newest Delivery of a Request that was there when its files were confirmed. It asks only for
   * the kind that a confirmation makes.
   */
  static Optional<UUID> newest(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT delivery_id FROM transfers.receipt WHERE request_id = ? AND kind = 'DELIVERY'
            ORDER BY made_at DESC, id DESC LIMIT 1\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.of(answer.getObject(1, UUID.class)) : Optional.empty();
      }
    }
  }

  @Override
  public Letter.Words words() {
    return RequestEmails.WORDS;
  }

  @Override
  public String wordsOf(Field field) {
    return field == Field.BLOCKED_FILES ? new Count(3, 2).blockedText() : "";
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.DELIVERY_RECEIPT || template == Template.DELIVERY_RECEIPT_COPY;
  }

  /** It says what happened, so it stays right. Only nobody else may get the one of the sender. */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    return email.template() == Template.DELIVERY_RECEIPT_COPY
        ? Validity.YES
        : receipts.validity(connection, email, recipient);
  }

  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    receipts.recordNotDelivered(connection, email, kindOf(email));
  }

  /** It stops no address, as every email but the one with the Request itself. */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (EndNotices.isNotDelivered(kind) && !EndNotices.isNotDelivered(before)) {
      receipts.recordNotDelivered(connection, email, kindOf(email));
    }
  }

  private static ReceiptKind kindOf(Sent email) {
    return email.template() == Template.DELIVERY_RECEIPT_COPY
        ? ReceiptKind.DELIVERY_COPY
        : ReceiptKind.DELIVERY;
  }
}
