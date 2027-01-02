package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideLog;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.SendingAddress;
import jakarta.enterprise.context.ApplicationScoped;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The email that brings a Request to its Old Practice. It never says whom the Request is about
 * (Q-12): the Old Practice sees that only behind the link. Its words are here, because core knows
 * no trade.
 */
@ApplicationScoped
public class RequestEmails implements ModuleEmails {

  static final Letter.Words WORDS =
      Letter.Words.beside(RequestEmails.class, "request-email.en-AU.properties");

  private static final String URGENT = WORDS.line("urgent") + " ";
  private static final String NO_USB = WORDS.line("no-usb") + " ";

  /** What the Old Practice reads first when it is asked for the Record. */
  private static final String FIRST = WORDS.line("so-far.first");

  /** The same when it is asked for more files. Never what is missing. */
  private static final String MORE = WORDS.line("so-far.more");

  /** Of the name of a practice in UTF-8. With the rest, it still fits in one header of an email. */
  private static final int LONGEST_NAME = 100;

  /**
   * The least time that the Old Practice has when the email arrives. Every length that a practice
   * can choose for its links is at least twice as long. One that waited longer never leaves.
   */
  static final Duration LEAST_TIME = Duration.ofDays(7);

  private final Outbox outbox;
  private final UploadLinks links;
  private final History history;
  private final OutsideLog log;
  private final Clock clock;

  public RequestEmails(
      Outbox outbox, UploadLinks links, History history, OutsideLog log, Clock clock) {
    this.log = log;
    this.clock = clock;
    this.outbox = outbox;
    this.links = links;
    this.history = history;
  }

  /**
   * In the transaction that sent the Request, with where it goes. The practice is what was checked
   * last, never what somebody typed since. The database kept where this link goes when it was made,
   * so that a report about this email is about the right address, also after a later sending.
   *
   * @param grant of its Upload Link, which works until then
   */
  void add(Connection connection, UUID request, UUID grant, Instant until) throws SQLException {
    var practice = Identities.standing(connection).lastChecked().identity();
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.SO_FAR, FilesAsked.isOpen(connection, request) ? MORE : FIRST);
    try (var question =
        connection.prepareStatement(
            "SELECT reference, is_urgent, sent_to FROM transfers.request WHERE id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        values.putAll(
            values(
                practice.name(),
                practice.phone(),
                answer.getString(1),
                answer.getBoolean(2),
                isUsbRefused(connection)));
        outbox.addFromPractice(
            connection,
            Outbox.Subject.request(request),
            Wordings.letter(connection, Template.REQUEST, values, WORDS),
            answer.getString(3),
            new Outbox.FromPractice(
                new EmailSender.Sender(senderOf(practice.name()), practice.replyInbox()), grant),
            until.minus(LEAST_TIME));
      }
    }
  }

  /**
   * Another email about a Request, to where it went last, and from the practice as above. It names
   * the practice and the Request, and nothing else.
   */
  static void addWithoutLink(
      Connection connection,
      Outbox outbox,
      Outbox.Subject subject,
      Template template,
      UUID request,
      Instant until)
      throws SQLException {
    addWithoutLink(connection, outbox, subject, template, request, Map.of(), until);
  }

  /**
   * @param more what only this kind says, in words of ours
   */
  static void addWithoutLink(
      Connection connection,
      Outbox outbox,
      Outbox.Subject subject,
      Template template,
      UUID request,
      Map<Field, String> more,
      Instant until)
      throws SQLException {
    var practice = Identities.standing(connection).lastChecked().identity();
    var values = new EnumMap<Field, String>(Field.class);
    values.put(Field.PRACTICE_NAME, practice.name());
    values.put(Field.PHONE, FormWords.grouped(practice.phone()));
    values.put(Field.REFERENCE, RequestRows.referenceOf(connection, request));
    if (template.fields().contains(Field.ARRIVED_BEFORE)) {
      // At Received, these can only be files that were added to others.
      values.put(
          Field.ARRIVED_BEFORE,
          RequestRows.statusOf(connection, request) == Status.RECEIVED ? arrivedBefore() : "");
    }
    values.putAll(more);
    outbox.addFromPractice(
        connection,
        subject,
        Wordings.letter(connection, template, values, WORDS),
        RequestRows.sentToOf(connection, request),
        new Outbox.FromPractice(
            new EmailSender.Sender(senderOf(practice.name()), practice.replyInbox()), null),
        until);
  }

  static String arrivedBefore() {
    return WORDS.line("arrived-before");
  }

  /** The one answer for the email and for the page behind its link (FR-18). */
  static boolean isUsbRefused(Connection connection) throws SQLException {
    return SettingValues.choice(connection, Setting.NO_USB_STICKS) == 1;
  }

  /** Of both emails with a link. How it stands, each of them says itself. */
  static Map<Field, String> values(
      String practice, String phone, String reference, boolean isUrgent, boolean isUsbRefused) {
    return Map.of(
        Field.PRACTICE_NAME,
        practice,
        Field.PHONE,
        FormWords.grouped(phone),
        Field.REFERENCE,
        reference,
        Field.URGENT,
        isUrgent ? URGENT : "",
        Field.USB,
        isUsbRefused ? NO_USB : "");
  }

  /**
   * What the mail program shows as the sender, beside our own address. That it comes through us is
   * never cut off, so a name that is too long ends after a whole word, or in a word when too little
   * would stay.
   */
  static String senderOf(String practice) {
    var name = Letter.withoutLinks(practice);
    if (name.getBytes(StandardCharsets.UTF_8).length > LONGEST_NAME) {
      var bytes = 0;
      var end = 0;
      while (bytes <= LONGEST_NAME) {
        var character = name.codePointAt(end);
        bytes += Character.toString(character).getBytes(StandardCharsets.UTF_8).length;
        end += bytes <= LONGEST_NAME ? Character.charCount(character) : 0;
      }
      var space = name.lastIndexOf(' ', end);
      name = name.substring(0, space >= end / 2 ? space : end).strip();
    }
    return name + WORDS.line("sender");
  }

  @Override
  public Letter.Words words() {
    return WORDS;
  }

  @Override
  public String wordsOf(Field field) {
    return field == Field.SO_FAR ? FIRST : exampleOf(field);
  }

  static String exampleOf(Field field) {
    return switch (field) {
      case URGENT -> URGENT;
      case USB -> NO_USB;
      default -> "";
    };
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.REQUEST;
  }

  /**
   * Only as long as the Request is as it was when it was sent: another address, another link or
   * another status ends this email. While nobody knows whether the Old Practice is there twice, or
   * somebody wants to replace its address, it waits.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT entry_id, sent_mark FROM transfers.request
            WHERE id = ? AND status = 'SENT' AND sent_to = ?\
            """)) {
      question.setObject(1, email.subject());
      question.setString(2, recipient);
      try (var answer = question.executeQuery()) {
        if (!answer.next() || !links.isLive(connection, email.grant(), email.subject())) {
          return Validity.NO;
        }
        return stateOf(
            connection,
            answer.getObject(1, UUID.class),
            answer.getObject(2, UUID.class),
            clock.instant());
      }
    }
  }

  /**
   * Whether an email can go now to the address that a Request was sent to.
   *
   * @param mark of that address when it was sent
   */
  static Validity stateOf(Connection connection, UUID entry, UUID mark, Instant now)
      throws SQLException {
    var current = Addresses.now(connection, entry, now);
    if (!mark.equals(current.mark())) {
      return Validity.NO;
    }
    return switch (current.address()) {
      case SendingAddress.Confirmed _ -> Validity.YES;
      case SendingAddress.None.POSSIBLE_DUPLICATE, SendingAddress.None.CHANGE_PROPOSED ->
          Validity.WAIT;
      case SendingAddress.None.NOT_CONFIRMED,
          SendingAddress.None.WAITS_FOR_SECOND_PERSON,
          SendingAddress.None.RETURNED,
          SendingAddress.None.COMPLAINT,
          SendingAddress.None.MERGED,
          SendingAddress.None.REJECTED ->
          Validity.NO;
    };
  }

  /** Not when the Request ended meanwhile, because then nobody waits for it. */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    if (!isNewest(connection, email.grant())) {
      return;
    }
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.request WHERE id = ? AND status = 'SENT'")) {
      question.setObject(1, email.subject());
      try (var answer = question.executeQuery()) {
        if (answer.next()) {
          history.record(
              connection, HistoryEvent.SENT_EMAIL_NEVER_LEFT, Actor.JOB, email.subject());
        }
      }
    }
  }

  /** What the History says about the email of a sending that isn't the last one. */
  enum WhichSending {
    EARLIER
  }

  /**
   * When it came back or was marked as spam, nobody sends anything to that address any more. It is
   * the one that this email went to, whatever was sent since. When somebody confirmed it again
   * meanwhile, or the Old Practice has another one, the address of now stays as it is.
   */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (kind == EmailReports.Kind.NOT_TRIED) {
      if (isNewest(connection, email.grant())) {
        neverLeft(connection, email);
      } else {
        history.record(
            connection,
            HistoryEvent.SENT_EMAIL_NEVER_LEFT,
            Actor.JOB,
            email.subject(),
            Detail.of(Detail.Name.CHOICE, WhichSending.EARLIER));
      }
      return;
    }
    stop(
        connection,
        email.subject(),
        email.grant(),
        isNewest(connection, email.grant()),
        null,
        before,
        kind);
  }

  /**
   * What a report about an email with the link of a sending means for the address that it went to.
   *
   * @param isNewest whether that is the last sending of the Request
   * @param reminder that the email is, or null for the one that brought the Request
   */
  void stop(
      Connection connection,
      UUID request,
      UUID grant,
      boolean isNewest,
      ReminderRows.Reminder reminder,
      EmailReports.Kind before,
      EmailReports.Kind kind)
      throws SQLException {
    var isComplaint = kind == EmailReports.Kind.COMPLAINT;
    // The provider can report first that it came back, and then that there is no such mailbox.
    var isNews = isComplaint || before == null || !Addresses.stopsAddress(before);
    if (!Addresses.stopsAddress(kind) || !isNews) {
      return;
    }
    var details = new ArrayList<Detail>();
    if (!isNewest) {
      details.add(Detail.of(Detail.Name.CHOICE, WhichSending.EARLIER));
    }
    if (reminder != null) {
      details.add(reminder.which());
    }
    history.record(
        connection,
        isComplaint ? HistoryEvent.SENT_EMAIL_MARKED_AS_SPAM : HistoryEvent.SENT_EMAIL_CAME_BACK,
        Actor.JOB,
        request,
        details.toArray(Detail[]::new));
    var sending = sendingOf(connection, grant, reminder == null ? null : reminder.madeAt());
    if (sending.isPresent()) {
      for (var stopped : Addresses.stop(connection, sending.get(), isComplaint)) {
        log.add(connection, OutsideEntry.Kind.ADDRESS_STOPPED, stopped.entry(), stopped.mark());
      }
    }
  }

  /** Nothing for an old one of which nobody knows where it went. */
  private static Optional<Addresses.Sending> sendingOf(
      Connection connection, UUID grant, Instant at) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT entry_id, address, mark, sent_at FROM transfers.request_sending
            WHERE grant_id = ?\
            """)) {
      question.setObject(1, grant);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Addresses.Sending(
                    answer.getObject(1, UUID.class),
                    answer.getString(2),
                    answer.getObject(3, UUID.class),
                    at == null ? answer.getObject(4, OffsetDateTime.class).toInstant() : at))
            : Optional.empty();
      }
    }
  }

  private static boolean isNewest(Connection connection, UUID grant) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT NOT EXISTS (SELECT FROM core.email newer
              WHERE newer.about_id = e.about_id AND newer.template = e.template AND newer.id > e.id)
            FROM core.email e WHERE e.grant_id = ? AND e.template = 'REQUEST'\
            """)) {
      question.setObject(1, grant);
      try (var answer = question.executeQuery()) {
        return answer.next() && answer.getBoolean(1);
      }
    }
  }
}
