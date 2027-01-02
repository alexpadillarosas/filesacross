package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The emails that say that somebody blocked received files: to the Old Practice, to the practice
 * itself, and to the Super Admin (FR-27). Each says for which Request, and nothing else: no name,
 * no file, not how many, not who did it and not what they answered.
 *
 * <p>When the Request goes back to the Old Practice at the same moment, that email says it, so
 * there is none of these to it.
 */
@ApplicationScoped
public class BlockedNotices implements ModuleEmails {

  /** Later, the page has said it long ago. The time runs on while the practice is suspended. */
  static final Duration LONGEST_WAIT = Duration.ofDays(7);

  private static final String OPEN_LINK = RequestEmails.WORDS.line("blocked.open-link");
  private static final String NOTHING_TO_DO = RequestEmails.WORDS.line("blocked.nothing-to-do");

  private final Outbox outbox;
  private final UploadLinks links;
  private final History history;
  private final Gate gate;
  private final Clock clock;

  public BlockedNotices(Outbox outbox, UploadLinks links, History history, Gate gate, Clock clock) {
    this.outbox = outbox;
    this.links = links;
    this.history = history;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * In the transaction that blocks the files, before the Request goes back to the Old Practice.
   *
   * @param isOpen whether the Old Practice is to send something in their place
   * @param isForOldPractice false when the Request goes back to it, now or later
   * @return for whom there is one now. The Old Practice gets none while its address isn't the
   *     confirmed one or is on hold, and then somebody must phone it
   */
  List<BlockedReader> add(
      Connection connection, UUID event, UUID request, boolean isOpen, boolean isForOldPractice)
      throws SQLException {
    var told = new ArrayList<BlockedReader>();
    var until = clock.instant().plus(LONGEST_WAIT);
    if (isForOldPractice && stateOf(connection, request) == Validity.YES) {
      var practice = Identities.standing(connection).lastChecked().identity();
      outbox.addFromPractice(
          connection,
          Subject.blockedFiles(event),
          letter(connection, request, isOpen),
          RequestRows.sentToOf(connection, request),
          new Outbox.FromPractice(
              new EmailSender.Sender(
                  RequestEmails.senderOf(practice.name()), practice.replyInbox()),
              null),
          until);
      told.add(BlockedReader.OLD_PRACTICE);
    }
    var reference = Map.of(Field.REFERENCE, RequestRows.referenceOf(connection, request));
    if (Identities.inboxForNotices(connection).isPresent()) {
      outbox.addWithoutAddress(
          connection,
          Subject.blockedFilesForPractice(event),
          Wordings.letter(
              connection, Template.FILES_BLOCKED_FOR_PRACTICE, reference, RequestEmails.WORDS),
          until);
      told.add(BlockedReader.NEW_PRACTICE);
    }
    outbox.addWithoutAddress(
        connection,
        Subject.blockedFilesForSuperAdmin(event),
        Wordings.letter(
            connection, Template.FILES_BLOCKED_FOR_SUPER_ADMIN, reference, RequestEmails.WORDS),
        until);
    told.add(BlockedReader.SUPER_ADMIN);
    return told;
  }

  private Letter letter(Connection connection, UUID request, boolean isOpen) throws SQLException {
    var practice = Identities.standing(connection).lastChecked().identity();
    return Wordings.letter(
        connection,
        Template.FILES_BLOCKED,
        Map.of(
            Field.PRACTICE_NAME,
            practice.name(),
            Field.PHONE,
            FormWords.grouped(practice.phone()),
            Field.REFERENCE,
            RequestRows.referenceOf(connection, request),
            Field.WHAT_NOW,
            isOpen && canUseLink(connection, request) ? OPEN_LINK : NOTHING_TO_DO),
        RequestEmails.WORDS);
  }

  /** Whether the Old Practice can open the page of the Request now. */
  boolean canUseLink(Connection connection, UUID request) throws SQLException {
    var link = links.newest(connection, request);
    return link.isPresent()
        && LinkConditions.of(connection, gate, link.get(), clock.instant()).works();
  }

  /** Whether an email can go to where the Request went last. */
  private Validity stateOf(Connection connection, UUID request) throws SQLException {
    var mark = RequestRows.markOf(connection, request);
    return mark == null
        ? Validity.NO
        : RequestEmails.stateOf(
            connection,
            RequestRows.entryOf(connection, request).orElseThrow(),
            mark,
            clock.instant());
  }

  @Override
  public Letter.Words words() {
    return RequestEmails.WORDS;
  }

  @Override
  public String wordsOf(Field field) {
    return field == Field.WHAT_NOW ? OPEN_LINK : "";
  }

  @Override
  public boolean isFor(Template template) {
    return readerOf(template) != null;
  }

  private static BlockedReader readerOf(Template template) {
    return switch (template) {
      case FILES_BLOCKED -> BlockedReader.OLD_PRACTICE;
      case FILES_BLOCKED_FOR_PRACTICE -> BlockedReader.NEW_PRACTICE;
      case FILES_BLOCKED_FOR_SUPER_ADMIN -> BlockedReader.SUPER_ADMIN;
      default -> null;
    };
  }

  /** What happened stays true. Only the address of the Old Practice can be another one by now. */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    var request = BlockedRows.requestOf(connection, email.subject());
    if (request.isEmpty()) {
      return Validity.NO;
    }
    if (email.template() != Template.FILES_BLOCKED) {
      return Validity.YES;
    }
    return recipient.equals(RequestRows.sentToOf(connection, request.get()))
        ? stateOf(connection, request.get())
        : Validity.NO;
  }

  /** It can have waited, and the link that it names can be over or answered by now. */
  @Override
  public Optional<Letter> wordsNow(Connection connection, Sent email) throws SQLException {
    if (email.template() != Template.FILES_BLOCKED) {
      return Optional.empty();
    }
    var request = BlockedRows.requestOf(connection, email.subject()).orElseThrow();
    return Optional.of(
        letter(connection, request, BlockedRows.isOpen(connection, email.subject())));
  }

  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    recordNotDelivered(connection, email);
  }

  /** It stops no address, as every email but the one with the Request itself. */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (EndNotices.isNotDelivered(kind) && !EndNotices.isNotDelivered(before)) {
      recordNotDelivered(connection, email);
    }
  }

  private void recordNotDelivered(Connection connection, Sent email) throws SQLException {
    var request = BlockedRows.requestOf(connection, email.subject());
    if (request.isPresent()) {
      history.record(
          connection,
          HistoryEvent.BLOCKED_EMAIL_NOT_DELIVERED,
          Actor.JOB,
          request.get(),
          Detail.of(Detail.Name.CHOICE, readerOf(email.template())));
    }
  }
}
