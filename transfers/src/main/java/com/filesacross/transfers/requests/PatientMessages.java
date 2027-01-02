package com.filesacross.transfers.requests;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.identity.Identity;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tells the Patient, or whoever signed, what became of a Request (FR-24): by email, or in a call
 * when no email can. {@link RequestLifecycle} is the only one that asks for it, whatever changed a
 * Request, so nothing is told twice and nothing is forgotten.
 *
 * <p>An email names only this practice. It can reach a wrong person, so it says hardly more than
 * that somebody has a request here. Whatever can't be emailed becomes a call, and never a reason
 * why a Request can't change.
 */
@ApplicationScoped
public class PatientMessages implements ModuleEmails {

  static final Letter.Words WORDS =
      Letter.Words.beside(PatientMessages.class, "person-email.en-AU.properties");

  /** What an email calls the Request. Never how many there are. */
  static final String ONLY_ONE = "your request";

  static final String ONE_OF_SEVERAL = "one of your requests";

  /** Nobody waits for the first one before the email with the Request has left, also after days. */
  private static final Duration UNTIL_IT_LEFT = Duration.ofDays(36_500);

  private static final Duration DAY = Duration.ofHours(24);

  private static final List<HistoryEvent> EVENTS =
      List.of(HistoryEvent.PERSON_EMAILED, HistoryEvent.PERSON_NOT_EMAILED);

  /** What happens when a Request changes. */
  public enum Telling {
    /** Something else tells them, or nothing does. */
    NOBODY,
    /** They heard the same already, so they don't hear it again. */
    TOLD_BEFORE,
    EMAIL,
    CALL
  }

  /** For whom a message is. */
  public enum Reader {
    PATIENT,
    SIGNER,
    /** Nobody has signed, and somebody else than the Patient was going to. */
    EXPECTED_SIGNER
  }

  public record Told(Telling telling, Reader reader) {}

  /** Why an email told nobody. The names are stored. */
  public enum NotTold {
    /** It was no news any more when it could have left. */
    OVERTAKEN,
    /** It never left. */
    NOT_DELIVERED,
    CAME_BACK,
    /** It arrived. But nothing is emailed to that address any more. */
    MARKED_AS_SPAM
  }

  /**
   * What is known of a Request and its form.
   *
   * @param requests all of the same form, whatever their status
   * @param isOnlyOnPage whether it was signed on the public page and never sent
   * @param entries about the messages of all these Requests, the oldest first
   * @param calls about this Request, also those that are done
   */
  private record Facts(
      UUID request,
      UUID pack,
      List<UUID> requests,
      boolean isOnlyOnPage,
      PatientContact.Found found,
      Identity practice,
      List<History.Chosen> entries,
      List<Call> calls) {

    private Reader reader() {
      if (found.isSigner()) {
        return Reader.SIGNER;
      }
      return found.isStillToSign() ? Reader.EXPECTED_SIGNER : Reader.PATIENT;
    }

    /**
     * When this person was told of it, or somebody had to phone. Of an email that told nobody, only
     * the call counts that followed.
     */
    private List<Instant> toldAt(PatientMessage message) {
      var emailed = new ArrayList<Instant>();
      for (var entry : entries) {
        if (!entry.subject().equals(request) || !message.name().equals(entry.choice())) {
          continue;
        }
        if (entry.event() == HistoryEvent.PERSON_EMAILED) {
          emailed.add(entry.at());
        } else if (!NotTold.MARKED_AS_SPAM.name().equals(entry.reason()) && !emailed.isEmpty()) {
          emailed.removeLast();
        }
      }
      calls.stream().filter(call -> call.about() == message).map(Call::at).forEach(emailed::add);
      return emailed;
    }

    private boolean isToldSince(PatientMessage message, Instant since, int times) {
      return toldAt(message).stream().filter(at -> at.isAfter(since)).count() >= times;
    }

    private boolean isToldEver(PatientMessage message) {
      return !toldAt(message).isEmpty();
    }

    private boolean isCallOpen(PatientMessage message) {
      return calls.stream().anyMatch(call -> call.isOpen() && call.about() == message);
    }

    /** One that came back for another Request of the same form went to the same person. */
    private boolean hasOneComeBack() {
      return entries.stream()
          .anyMatch(entry ->
              NotTold.CAME_BACK.name().equals(entry.reason())
                  || NotTold.MARKED_AS_SPAM.name().equals(entry.reason()));
    }
  }

  private record Call(PatientMessage about, Instant at, boolean isOpen) {}

  private final Outbox outbox;
  private final PatientCalls calls;
  private final LinkKeys keys;
  private final History history;
  private final Clock clock;

  public PatientMessages(
      Outbox outbox, PatientCalls calls, LinkKeys keys, History history, Clock clock) {
    this.outbox = outbox;
    this.calls = calls;
    this.keys = keys;
    this.history = history;
    this.clock = clock;
  }

  /**
   * What the Patient hears of at all. Without a default, so that a new status or reason doesn't
   * compile before somebody decides.
   *
   * @param reason for closing it, or null
   * @return null when it is nothing
   */
  static PatientMessage dueFor(Status to, ClosedReason reason) {
    return switch (to) {
      case SENT -> PatientMessage.SENT;
      case COMPLETE -> PatientMessage.ARRIVED;
      case REFUSED -> PatientMessage.PROBLEM;
      case CLOSED ->
          switch (reason) {
            case EXPIRED, NOT_SENT_IN_TIME, CLOSED_BY_STAFF -> PatientMessage.PROBLEM;
            case WITHDRAWN -> PatientMessage.WITHDRAWN;
            case NOT_SIGNED, NOT_OUR_PATIENT -> null;
          };
      case WAITING_FOR_SIGNATURE,
          NEW_FROM_WEBSITE,
          READY_TO_SEND,
          OPENED,
          CANNOT_UPLOAD,
          BEING_CHECKED,
          RECEIVED,
          NOT_COLLECTED ->
          null;
    };
  }

  /**
   * Whether it can still be right at this status. An email about it is removed otherwise.
   *
   * @param status null when only a later release knows it
   */
  private static boolean canBeTrue(PatientMessage message, Status status) {
    return switch (message) {
      case ARRIVED, WITHDRAWN -> true;
      case PROBLEM -> status == Status.REFUSED || status == Status.CLOSED;
      case SENT ->
          status != null
              && switch (status) {
                case SENT, OPENED, CANNOT_UPLOAD, BEING_CHECKED, RECEIVED, NOT_COLLECTED -> true;
                case WAITING_FOR_SIGNATURE,
                    NEW_FROM_WEBSITE,
                    READY_TO_SEND,
                    REFUSED,
                    COMPLETE,
                    CLOSED ->
                    false;
              };
    };
  }

  /**
   * In the transaction that changed the Request, which the caller holds with its pack. Only {@link
   * RequestLifecycle} calls it, once for each change.
   *
   * @param reason for closing it, or null
   */
  void add(Connection connection, UUID request, Status to, ClosedReason reason)
      throws SQLException {
    var message = dueFor(to, reason);
    var facts = message == null ? null : factsOf(connection, request);
    var telling = facts == null ? Telling.NOBODY : tellingOf(connection, facts, message).telling();
    var isNews = telling == Telling.EMAIL || telling == Telling.CALL;
    for (var other : PatientMessage.values()) {
      if ((isNews || !canBeTrue(other, to))
          && outbox.endWaiting(connection, subjectOf(other, request))) {
        recordNotTold(connection, request, other, NotTold.OVERTAKEN);
      }
    }
    if (telling == Telling.CALL) {
      calls.add(connection, request, message);
    } else if (telling == Telling.EMAIL) {
      email(connection, facts, message);
    }
  }

  /**
   * What happens with each of these when it becomes due now, for whoever must decide. By the same
   * rule as above.
   */
  Map<PatientMessage, Told> tellingsOf(
      Connection connection, UUID request, Collection<PatientMessage> messages)
      throws SQLException {
    var tellings = new EnumMap<PatientMessage, Told>(PatientMessage.class);
    if (!messages.isEmpty()) {
      var facts = factsOf(connection, request);
      for (var message : messages) {
        tellings.put(message, tellingOf(connection, facts, message));
      }
    }
    return tellings;
  }

  private Told tellingOf(Connection connection, Facts facts, PatientMessage message)
      throws SQLException {
    var reader = facts.reader();
    if (message == PatientMessage.PROBLEM && facts.isOnlyOnPage()) {
      // Staff haven't sent it, so the story of these forms (7.5) has words of its own for that.
      return new Told(Telling.NOBODY, reader);
    }
    if (isToldBefore(connection, facts, message)) {
      // While nobody has phoned, they don't know it yet. There is only one call about it.
      return new Told(facts.isCallOpen(message) ? Telling.CALL : Telling.TOLD_BEFORE, reader);
    }
    var contact = facts.found().contact();
    var canBeEmailed =
        reader != Reader.EXPECTED_SIGNER
            && contact != null
            && contact.email() != null
            && facts.practice() != null
            && !facts.hasOneComeBack()
            && !FormEmailRows.isRefused(connection, keys.hashesOfAddress(contact.email()));
    return new Told(canBeEmailed ? Telling.EMAIL : Telling.CALL, reader);
  }

  private boolean isToldBefore(Connection connection, Facts facts, PatientMessage message)
      throws SQLException {
    return switch (message) {
      // Whoever knows that all has arrived needn't hear that it is asked for.
      case SENT -> facts.isToldEver(message) || facts.isToldEver(PatientMessage.ARRIVED);
      case ARRIVED -> facts.isToldEver(message);
      case PROBLEM ->
          facts.isToldSince(
              message,
              clock.instant().minus(DAY),
              SettingValues.count(connection, Setting.PROBLEM_MESSAGES_PER_DAY));
      case WITHDRAWN -> false;
    };
  }

  private void email(Connection connection, Facts facts, PatientMessage message)
      throws SQLException {
    var practice = facts.practice();
    outbox.addFromPractice(
        connection,
        subjectOf(message, facts.request()),
        Wordings.letter(
            connection,
            templateOf(message),
            Map.of(
                Field.PRACTICE_NAME,
                practice.name(),
                Field.PHONE,
                FormWords.grouped(practice.phone()),
                Field.WHICH,
                facts.requests().size() > 1 ? ONE_OF_SEVERAL : ONLY_ONE),
            WORDS),
        facts.found().contact().email(),
        new Outbox.FromPractice(
            new EmailSender.Sender(RequestEmails.senderOf(practice.name()), practice.replyInbox()),
            null),
        clock
            .instant()
            .plus(message == PatientMessage.SENT ? UNTIL_IT_LEFT : EndNotices.LONGEST_WAIT));
    history.record(
        connection,
        HistoryEvent.PERSON_EMAILED,
        Actor.JOB,
        facts.request(),
        Detail.of(Detail.Name.CHOICE, message),
        Detail.of(
            Detail.Name.SIGNER,
            facts.found().isSigner() ? SignedBy.SOMEONE_ELSE : SignedBy.PATIENT));
  }

  private static Subject subjectOf(PatientMessage message, UUID request) {
    return switch (message) {
      case SENT -> Subject.personSent(request);
      case ARRIVED -> Subject.personArrived(request);
      case PROBLEM -> Subject.personProblem(request);
      case WITHDRAWN -> Subject.personWithdrawn(request);
    };
  }

  static Template templateOf(PatientMessage message) {
    return switch (message) {
      case SENT -> Template.PERSON_SENT;
      case ARRIVED -> Template.PERSON_ARRIVED;
      case PROBLEM -> Template.PERSON_PROBLEM;
      case WITHDRAWN -> Template.PERSON_WITHDRAWN;
    };
  }

  private static PatientMessage messageOf(Template template) {
    return Arrays.stream(PatientMessage.values())
        .filter(message -> templateOf(message) == template)
        .findAny()
        .orElseThrow();
  }

  private static Facts factsOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.pack_id,
              ARRAY(SELECT o.id FROM transfers.request o WHERE o.pack_id = r.pack_id),
              r.sent_to IS NULL AND EXISTS (SELECT FROM transfers.signed_form f
                WHERE f.pack_id = r.pack_id AND f.device = 'PUBLIC_PAGE')
            FROM transfers.request r WHERE r.id = ?\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        var pack = answer.getObject(1, UUID.class);
        var requests = List.of((UUID[]) answer.getArray(2).getArray());
        var checked = Identities.standing(connection).lastChecked();
        return new Facts(
            request,
            pack,
            requests,
            answer.getBoolean(3),
            PatientContact.ofAll(connection, List.of(pack)).get(pack),
            checked == null ? null : checked.identity(),
            History.chosen(connection, requests, EVENTS),
            callsOf(connection, request));
      }
    }
  }

  private static List<Call> callsOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT about, made_at, told_at IS NULL FROM transfers.patient_call WHERE request_id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Call>();
        while (answer.next()) {
          found.add(
              new Call(
                  Known.of(PatientMessage.class, answer.getString(1)),
                  answer.getObject(2, OffsetDateTime.class).toInstant(),
                  answer.getBoolean(3)));
        }
        return found;
      }
    }
  }

  @Override
  public Letter.Words words() {
    return WORDS;
  }

  @Override
  public String wordsOf(Field field) {
    return field == Field.WHICH ? ONE_OF_SEVERAL : "";
  }

  @Override
  public boolean isFor(Template template) {
    return Arrays.stream(PatientMessage.values())
        .anyMatch(message -> templateOf(message) == template);
  }

  /**
   * Whether it is still news and still right. It also ends when the address isn't the one that it
   * must go to any more, or has marked something as spam since. Then {@link #neverLeft} asks
   * somebody to phone.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    var truth = truthOf(connection, email);
    if (truth != Validity.YES) {
      return truth;
    }
    var pack = RequestRows.packOf(connection, email.subject()).orElseThrow();
    var contact = PatientContact.ofAll(connection, List.of(pack)).get(pack).contact();
    return contact != null
            && recipient.equals(contact.email())
            && !FormEmailRows.isRefused(connection, keys.hashesOfAddress(recipient))
        ? Validity.YES
        : Validity.NO;
  }

  /** Not yet only for one that waits for the email with the Request. */
  private static Validity truthOf(Connection connection, Sent email) throws SQLException {
    var message = messageOf(email.template());
    var status = RequestRows.statusOf(connection, email.subject());
    if (!canBeTrue(message, status) || !isNewest(connection, email)) {
      return Validity.NO;
    }
    if (message != PatientMessage.SENT || status != Status.SENT) {
      return Validity.YES;
    }
    return Outbox.stateOf(connection, Subject.request(email.subject()))
        .map(PatientMessages::hasLeft)
        .orElse(Validity.NO);
  }

  private static Validity hasLeft(EmailState state) {
    return switch (state) {
      case NOT_SENT, TRYING_AGAIN -> Validity.WAIT;
      case SENT, DELIVERED, DELAYED, COMPLAINT -> Validity.YES;
      case NOT_TRIED, RETURNED, NO_MAILBOX, FAILED -> Validity.NO;
    };
  }

  /** Whether nothing else was told about the same Request since, also in no call. */
  private static boolean isNewest(Connection connection, Sent email) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT NOT EXISTS (SELECT FROM core.email e
                WHERE e.about_id = ? AND e.template = ANY (?) AND e.id > ?)
              AND NOT EXISTS (SELECT FROM transfers.patient_call c
                WHERE c.request_id = ? AND c.id > ?)\
            """)) {
      question.setObject(1, email.subject());
      question.setArray(
          2,
          connection.createArrayOf(
              "text",
              Arrays.stream(PatientMessage.values())
                  .map(message -> templateOf(message).name())
                  .toArray()));
      question.setObject(3, email.id());
      question.setObject(4, email.subject());
      question.setObject(5, email.id());
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getBoolean(1);
      }
    }
  }

  /**
   * Somebody must phone, unless it is no news any more. The Request isn't held: whoever changes it
   * waits for this email while it holds the Request.
   */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    var message = messageOf(email.template());
    var isNews = truthOf(connection, email) != Validity.NO;
    recordNotTold(
        connection, email.subject(), message, isNews ? NotTold.NOT_DELIVERED : NotTold.OVERTAKEN);
    if (isNews) {
      calls.add(connection, email.subject(), message);
    }
  }

  /**
   * One that came back becomes a call when it is the newest about this Request and still right.
   * After a mark as spam, nothing is emailed to this address by this practice any more, and no form
   * either.
   */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    var isSpam = kind == EmailReports.Kind.COMPLAINT;
    if (!isSpam && (!EndNotices.isNotDelivered(kind) || EndNotices.isNotDelivered(before))) {
      return;
    }
    // This email has left, so nobody who holds the Request waits for it.
    RequestLifecycle.hold(connection, email.subject());
    var message = messageOf(email.template());
    var isNews = truthOf(connection, email) != Validity.NO;
    if (isSpam) {
      refuseAddress(connection, email.subject(), message);
    }
    recordNotTold(
        connection,
        email.subject(),
        message,
        switch (kind) {
          case COMPLAINT -> NotTold.MARKED_AS_SPAM;
          case NOT_TRIED -> NotTold.NOT_DELIVERED;
          default -> NotTold.CAME_BACK;
        });
    if (isNews) {
      calls.add(connection, email.subject(), message);
    }
  }

  /** The outbox forgot where it went, but the History knows to whom. */
  private void refuseAddress(Connection connection, UUID request, PatientMessage message)
      throws SQLException {
    var pack =
        PackRows.read(connection, RequestRows.packOf(connection, request).orElseThrow())
            .orElseThrow();
    var isSigner = SignedBy.SOMEONE_ELSE.name().equals(readerOf(connection, request, message));
    var address =
        isSigner ? pack.signer() == null ? null : pack.signer().email() : pack.patient().email();
    if (address != null) {
      FormEmailRows.refuse(connection, keys.hashesOfAddress(address).getFirst(), clock.instant());
    }
  }

  private void recordNotTold(
      Connection connection, UUID request, PatientMessage message, NotTold why)
      throws SQLException {
    var details = new ArrayList<Detail>();
    details.add(Detail.of(Detail.Name.CHOICE, message));
    details.add(Detail.of(Detail.Name.REASON, why));
    var reader = Known.of(SignedBy.class, readerOf(connection, request, message));
    if (reader != null) {
      details.add(Detail.of(Detail.Name.SIGNER, reader));
    }
    history.record(
        connection,
        HistoryEvent.PERSON_NOT_EMAILED,
        Actor.JOB,
        request,
        details.toArray(Detail[]::new));
  }

  /** For whom the last email with this message was, or null. */
  private static String readerOf(Connection connection, UUID request, PatientMessage message)
      throws SQLException {
    return History.chosen(connection, List.of(request), List.of(HistoryEvent.PERSON_EMAILED))
        .stream()
        .filter(entry -> message.name().equals(entry.choice()))
        .reduce((_, later) -> later)
        .map(History.Chosen::signer)
        .orElse(null);
  }
}
