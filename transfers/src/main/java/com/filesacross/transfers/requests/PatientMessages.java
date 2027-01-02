package com.filesacross.transfers.requests;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Ended;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.identity.Identity;
import com.filesacross.core.ids.Ids;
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
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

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

  /** What happens when a Request changes. */
  public enum PersonTelling {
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

  public record Told(PersonTelling telling, Reader reader) {}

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
   * @param isOnlyOnPage whether it was signed on the public page and never sent
   * @param signedAt when it was signed on a screen, or a form on paper was confirmed for this
   *     Request alone. Null before that
   * @param isSeveral whether the same form is for other Requests too, whatever became of them
   * @param emails about all of these Requests, the oldest first
   * @param calls about this Request, also those that are done
   * @param address of whoever is to hear of it, with each key. Empty without one
   */
  private record Facts(
      UUID request,
      boolean isOnlyOnPage,
      Instant signedAt,
      boolean isSeveral,
      PatientContact.Found found,
      Identity practice,
      List<Outbox.ToPerson> emails,
      List<Call> calls,
      List<byte[]> address) {

    private Reader reader() {
      if (found.isSigner()) {
        return Reader.SIGNER;
      }
      return found.isStillToSign() ? Reader.EXPECTED_SIGNER : Reader.PATIENT;
    }

    private boolean isToAddress(Outbox.ToPerson email) {
      return address.stream().anyMatch(one -> Arrays.equals(one, email.address()));
    }

    /**
     * Whether what was said at this moment was said to this kind of reader. Until somebody else
     * signs, everything is for the Patient, or for whoever was going to sign.
     */
    private boolean isSameReader(Instant at) {
      return !found.isSigner() || signedAt == null || !at.isBefore(signedAt);
    }

    /** When this person was told of it at this address or on the phone. One that waits is now. */
    private List<Instant> toldAt(PatientMessage message, Instant now) {
      var told = new ArrayList<Instant>();
      for (var email : emails) {
        if (email.about().equals(request)
            && email.template() == templateOf(message)
            && found.contact() != null
            && !found.isStillToSign()
            && isToAddress(email)
            && isSameReader(Ids.madeAt(email.id()))
            && counts(email, message)) {
          told.add(isWaiting(email) ? now : email.at());
        }
      }
      calls.stream()
          .filter(call -> call.about() == message && call.doneAt() != null)
          .filter(call -> isSameReader(call.madeAt()))
          .map(Call::doneAt)
          .forEach(told::add);
      return told;
    }

    /** Not when it told nobody, and not when a call took its place, because that counts itself. */
    private boolean counts(Outbox.ToPerson email, PatientMessage message) {
      return switch (email.state()) {
        case NOT_SENT, TRYING_AGAIN, SENT, DELIVERED, DELAYED -> true;
        case COMPLAINT -> !becameCall(email, message);
        case FAILED -> email.canHaveArrived() && !becameCall(email, message);
        case NOT_TRIED, RETURNED, NO_MAILBOX -> false;
      };
    }

    private boolean becameCall(Outbox.ToPerson email, PatientMessage message) {
      return calls.stream()
          .anyMatch(
              call -> call.about() == message && !call.madeAt().isBefore(Ids.madeAt(email.id())));
    }

    private boolean isCallOpen(PatientMessage message) {
      return calls.stream().anyMatch(call -> call.about() == message && call.doneAt() == null);
    }

    /** One for another Request of the same form went to the same person. */
    private boolean hasOneComeBack() {
      return emails.stream().anyMatch(email -> cameBack(email.state()) && isToAddress(email));
    }

    private static boolean cameBack(EmailState state) {
      return state == EmailState.RETURNED || state == EmailState.NO_MAILBOX;
    }
  }

  private static boolean isWaiting(Outbox.ToPerson email) {
    return email.state() == EmailState.NOT_SENT || email.state() == EmailState.TRYING_AGAIN;
  }

  /**
   * @param doneAt when somebody had phoned, or null
   */
  private record Call(UUID id, PatientMessage about, Instant madeAt, Instant doneAt) {}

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
   * In the transaction that changed the Request, which the caller holds with its pack. Only {@link
   * RequestLifecycle} calls it, once for each change.
   *
   * @param reason for closing it, or null
   */
  void add(Connection connection, UUID request, Status to, ClosedReason reason)
      throws SQLException {
    var message = PatientNews.dueFor(to, reason);
    var facts = message == null ? null : factsOf(connection, request);
    var telling =
        facts == null ? PersonTelling.NOBODY : tellingOf(connection, facts, message).telling();
    var isNews = telling == PersonTelling.EMAIL || telling == PersonTelling.CALL;
    endWaiting(connection, request, other -> isNews || !PatientNews.canBeTrue(other, to, reason));
    if (telling == PersonTelling.CALL) {
      calls.add(connection, request, message);
    } else if (telling == PersonTelling.EMAIL) {
      email(connection, facts, message);
    }
  }

  /** When a Request ends and nobody is to hear of it. As above. */
  void dropWaiting(Connection connection, UUID request) throws SQLException {
    endWaiting(connection, request, _ -> true);
  }

  private void endWaiting(Connection connection, UUID request, Predicate<PatientMessage> isOver)
      throws SQLException {
    for (var message : PatientMessage.values()) {
      // Of one that can have arrived, nobody can say that it told nobody.
      if (isOver.test(message)
          && outbox.endWaiting(connection, subjectOf(message, request)) == Ended.NEVER_LEFT) {
        recordNotTold(connection, request, message, NotTold.OVERTAKEN);
      }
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
      // However it ends. Staff haven't sent it, so the story of these forms (7.5) tells of every
      // end but a withdrawal, in words of its own.
      return new Told(PersonTelling.NOBODY, reader);
    }
    // While nobody has phoned, they don't know it yet. There is only one call about it, and never
    // an email beside it.
    if (facts.isCallOpen(message)) {
      return new Told(PersonTelling.CALL, reader);
    }
    if (isToldBefore(connection, facts, message)) {
      return new Told(PersonTelling.TOLD_BEFORE, reader);
    }
    var canBeEmailed =
        reader != Reader.EXPECTED_SIGNER
            && !facts.address().isEmpty()
            && facts.practice() != null
            && !facts.hasOneComeBack()
            && !FormEmailRows.isRefused(connection, facts.address())
            && Outbox.countToPerson(connection, facts.address(), clock.instant().minus(DAY))
                < FormEmails.MOST_TO_ONE_ADDRESS;
    return new Told(canBeEmailed ? PersonTelling.EMAIL : PersonTelling.CALL, reader);
  }

  private boolean isToldBefore(Connection connection, Facts facts, PatientMessage message)
      throws SQLException {
    var now = clock.instant();
    return switch (message) {
      // Whoever hears that all has arrived needn't hear that it was asked for.
      case SENT ->
          !facts.toldAt(message, now).isEmpty()
              || !facts.toldAt(PatientMessage.ARRIVED, now).isEmpty()
              || facts.isCallOpen(PatientMessage.ARRIVED);
      case ARRIVED -> !facts.toldAt(message, now).isEmpty();
      case PROBLEM ->
          facts.toldAt(message, now).stream().filter(at -> at.isAfter(now.minus(DAY))).count()
              >= SettingValues.count(connection, Setting.PROBLEM_MESSAGES_PER_DAY);
      case WITHDRAWN -> false;
    };
  }

  private void email(Connection connection, Facts facts, PatientMessage message)
      throws SQLException {
    var practice = facts.practice();
    outbox.addToPerson(
        connection,
        subjectOf(message, facts.request()),
        letter(connection, facts, message),
        facts.found().contact().email(),
        facts.address().getFirst(),
        new EmailSender.Sender(RequestEmails.senderOf(practice.name()), practice.replyInbox()),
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

  /** Nothing of a practice that was checked can be missing, because the database refuses it. */
  private static Letter letter(Connection connection, Facts facts, PatientMessage message)
      throws SQLException {
    return Wordings.letter(
        connection,
        templateOf(message),
        Map.of(
            Field.PRACTICE_NAME,
            facts.practice().name(),
            Field.PHONE,
            FormWords.grouped(facts.practice().phone()),
            Field.WHICH,
            facts.isSeveral() ? ONE_OF_SEVERAL : ONLY_ONE),
        WORDS);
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

  private Facts factsOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT ARRAY(SELECT o.id FROM transfers.request o WHERE o.pack_id = r.pack_id),
              r.sent_to IS NULL AND EXISTS (SELECT FROM transfers.signed_form f
                WHERE f.pack_id = r.pack_id AND f.device = 'PUBLIC_PAGE'),
              coalesce((SELECT f.confirmed_at FROM transfers.paper_form f WHERE f.request_id = r.id),
                p.signed_at)
            FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
            WHERE r.id = ?\
            """)) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        answer.next();
        var requests = List.of((UUID[]) answer.getArray(1).getArray());
        var signedAt = answer.getObject(3, OffsetDateTime.class);
        var found = PatientContact.ofAll(connection, List.of(request)).get(request);
        var checked = Identities.standing(connection).lastChecked();
        return new Facts(
            request,
            answer.getBoolean(2),
            signedAt == null ? null : signedAt.toInstant(),
            requests.size() > 1,
            found,
            checked == null ? null : checked.identity(),
            Outbox.toPersons(connection, requests),
            callsOf(connection, request),
            found.contact() == null || found.contact().email() == null
                ? List.of()
                : keys.hashesOfAddress(found.contact().email()));
      }
    }
  }

  private static List<Call> callsOf(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT id, about, made_at, told_at FROM transfers.patient_call WHERE request_id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        var found = new ArrayList<Call>();
        while (answer.next()) {
          var doneAt = answer.getObject(4, OffsetDateTime.class);
          found.add(
              new Call(
                  answer.getObject(1, UUID.class),
                  Known.of(PatientMessage.class, answer.getString(2)),
                  answer.getObject(3, OffsetDateTime.class).toInstant(),
                  doneAt == null ? null : doneAt.toInstant()));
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

  /** The phone number of now, because it can have waited for a long time. */
  @Override
  public Optional<Letter> wordsNow(Connection connection, Sent email) throws SQLException {
    var facts = factsOf(connection, email.subject());
    return facts.practice() == null
        ? Optional.empty()
        : Optional.of(letter(connection, facts, messageOf(email.template())));
  }

  /**
   * Whether it is still news and still right. It also ends when the address isn't the one that it
   * must go to any more, when somebody else is going to sign now, or when that address has marked
   * something as spam since. Then {@link #neverLeft} asks somebody to phone.
   */
  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    var truth = truthOf(connection, email);
    if (truth != Validity.YES) {
      return truth;
    }
    var request = email.subject();
    var found = PatientContact.ofAll(connection, List.of(request)).get(request);
    return !found.isStillToSign()
            && found.contact() != null
            && recipient.equals(found.contact().email())
            && !FormEmailRows.isRefused(connection, keys.hashesOfAddress(recipient))
        ? Validity.YES
        : Validity.NO;
  }

  /**
   * Not yet, only for one that waits until the email with the Request has left. When that one came
   * back or was removed, it waits for the next sending.
   */
  private static Validity truthOf(Connection connection, Sent email) throws SQLException {
    var message = messageOf(email.template());
    var status = RequestRows.statusOf(connection, email.subject());
    var reason = RequestRows.closedReasonOf(connection, email.subject());
    if (!PatientNews.canBeTrue(message, status, reason)
        || !isNewest(connection, email, status, reason)) {
      return Validity.NO;
    }
    var request = Outbox.stateOf(connection, Subject.request(email.subject())).orElse(null);
    return PatientNews.isTrue(message, status, reason, request) ? Validity.YES : Validity.WAIT;
  }

  /**
   * Whether nothing else was told about the same Request since that is still true, also in no call.
   * What never left told nobody.
   */
  private static boolean isNewest(
      Connection connection, Sent email, Status status, ClosedReason reason) throws SQLException {
    return Outbox.toPersons(connection, List.of(email.subject())).stream()
            .filter(other -> other.id().compareTo(email.id()) > 0)
            .filter(other -> other.state() != EmailState.FAILED)
            .noneMatch(other -> PatientNews.canBeTrue(messageOf(other.template()), status, reason))
        && callsOf(connection, email.subject()).stream()
            .filter(call -> call.id().compareTo(email.id()) > 0)
            .noneMatch(call ->
                call.about() != null && PatientNews.canBeTrue(call.about(), status, reason));
  }

  /**
   * Somebody must phone, unless it is no news any more. The Request isn't held: whoever changes it
   * waits for this email while it holds the Request.
   */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    var message = messageOf(email.template());
    if (truthOf(connection, email) != Validity.NO) {
      recordNotTold(connection, email.subject(), message, NotTold.NOT_DELIVERED);
      calls.add(connection, email.subject(), message);
    } else if (!rowOf(connection, email).canHaveArrived()) {
      recordNotTold(connection, email.subject(), message, NotTold.OVERTAKEN);
    }
  }

  private static Outbox.ToPerson rowOf(Connection connection, Sent email) throws SQLException {
    return Outbox.toPersons(connection, List.of(email.subject())).stream()
        .filter(one -> one.id().equals(email.id()))
        .findAny()
        .orElseThrow();
  }

  /**
   * One that came back becomes a call when it is the newest about this Request and still right.
   * After a mark as spam, nothing is emailed to this address by this practice any more, and no form
   * either.
   *
   * <p>The row of the email is held before the Request here. Whoever deletes the Request for good
   * holds them the other way round. Should both happen at once, the database stops one of them, and
   * that one happens again later: the clean-up in an hour, the report when it is read again.
   */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    var isSpam = kind == EmailReports.Kind.COMPLAINT;
    if (!isSpam && (!EndNotices.isNotDelivered(kind) || EndNotices.isNotDelivered(before))) {
      return;
    }
    RequestLifecycle.hold(connection, email.subject());
    var message = messageOf(email.template());
    var isNews = truthOf(connection, email) != Validity.NO;
    if (isSpam) {
      // Exactly where it went, whatever address the form has by now.
      FormEmailRows.refuse(connection, factsOf(connection, email.subject()).address().getFirst(), clock.instant());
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
