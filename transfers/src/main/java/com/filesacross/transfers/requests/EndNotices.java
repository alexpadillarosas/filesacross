package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Departure;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The email that tells an Old Practice that a Request has ended, so that it sends nothing any more.
 * It says neither whom the Request is about nor why it ended. Only whoever can have got the Request
 * hears of it, at the address that the Request went to, and only while that address is still the
 * right one.
 */
@ApplicationScoped
public class EndNotices implements ModuleEmails {

  /** Later, it is no news any more. The time runs on while the practice is suspended. */
  static final Duration LONGEST_WAIT = Duration.ofDays(7);

  /** What becomes of telling the Old Practice when Staff end a Request now. */
  public enum Telling {
    /** Nothing has left, so it knows nothing of the Request. */
    NOBODY,
    EMAIL,
    /** Its address isn't the right one any more, so only a call can tell it. */
    PHONE,
    /** Nobody knows whether the email with the link has left, so somebody must ask in a call. */
    PHONE_UNSURE,
    /** The newest email hasn't left, but an earlier one can have, perhaps to another address. */
    PHONE_EARLIER
  }

  /** What became of it since. */
  public enum Told {
    WAITING,
    EMAILED,
    NOT_TOLD,
    /** As {@link Telling#PHONE_UNSURE}. */
    UNSURE
  }

  /** What the Old Practice can have of the Request. Only the newest sending gets a notice. */
  private enum Reach {
    NOTHING,
    /** The newest email is perhaps on its way at this moment. */
    PERHAPS,
    UNKNOWN,
    ONLY_EARLIER,
    NEWEST
  }

  private final Outbox outbox;
  private final UploadLinks links;
  private final History history;
  private final Clock clock;

  public EndNotices(Outbox outbox, UploadLinks links, History history, Clock clock) {
    this.links = links;
    this.outbox = outbox;
    this.history = history;
    this.clock = clock;
  }

  /**
   * In the transaction that ended the Request, after its other emails were removed. Whether the
   * Request really reached somebody is asked again when this leaves, because the email with it can
   * be on its way at this moment.
   */
  void add(Connection connection, UUID request) throws SQLException {
    if (tellingOf(connection, request) != Telling.EMAIL) {
      return;
    }
    var practice = Identities.standing(connection).lastChecked().identity();
    outbox.addFromPractice(
        connection,
        Subject.endedRequest(request),
        Wordings.letter(
            connection,
            Template.REQUEST_ENDED,
            Map.of(
                Field.PRACTICE_NAME,
                practice.name(),
                Field.PHONE,
                FormWords.grouped(practice.phone()),
                Field.REFERENCE,
                RequestRows.referenceOf(connection, request)),
            RequestEmails.WORDS),
        sentTo(connection, request),
        new Outbox.FromPractice(
            new EmailSender.Sender(RequestEmails.senderOf(practice.name()), practice.replyInbox()),
            null),
        clock.instant().plus(LONGEST_WAIT));
  }

  Telling tellingOf(Connection connection, UUID request) throws SQLException {
    return switch (reachOf(connection, request)) {
      case NOTHING -> Telling.NOBODY;
      case UNKNOWN -> Telling.PHONE_UNSURE;
      case ONLY_EARLIER -> Telling.PHONE_EARLIER;
      case PERHAPS, NEWEST -> isStillUsed(connection, request) ? Telling.EMAIL : Telling.PHONE;
    };
  }

  private Reach reachOf(Connection connection, UUID request) throws SQLException {
    var newest = links.newest(connection, request);
    if (newest.isEmpty()) {
      return Reach.NOTHING;
    }
    // Whoever opened or answered it has it, also when the outbox never learned that it left.
    var isKnown =
        History.nthLast(connection, request, List.of(HistoryEvent.LINK_OPENED), 1)
            .filter(opened -> !opened.isBefore(newest.get().madeAt()))
            .isPresent();
    if (isKnown || wasOpened(RequestRows.statusOf(connection, request))) {
      return Reach.NEWEST;
    }
    // A reminder brings the same link, so it can be the one that arrived.
    return switch (outbox.departureOf(connection, request, newest.get().id())) {
      case LEFT -> Reach.NEWEST;
      case PERHAPS -> Reach.PERHAPS;
      case UNKNOWN -> Reach.UNKNOWN;
      case NONE ->
          outbox.departureOf(connection, request, null) == Departure.NONE
              ? Reach.NOTHING
              : Reach.ONLY_EARLIER;
    };
  }

  private static boolean wasOpened(Status status) {
    return status != null && status != Status.SENT && status.isAfterSending();
  }

  /** Of one that Staff ended, or null when there was nobody to tell. */
  Told toldOf(Connection connection, UUID request) throws SQLException {
    var state = Outbox.stateOf(connection, Subject.endedRequest(request));
    if (state.isPresent() && toldOf(state.get()) != Told.WAITING) {
      return toldOf(state.get());
    }
    return switch (reachOf(connection, request)) {
      case NOTHING -> null;
      case UNKNOWN -> Told.UNSURE;
      case PERHAPS -> state.isPresent() ? Told.WAITING : Told.UNSURE;
      case ONLY_EARLIER -> Told.NOT_TOLD;
      case NEWEST -> state.isPresent() ? Told.WAITING : Told.NOT_TOLD;
    };
  }

  static Told toldOf(EmailState state) {
    return switch (state) {
      case NOT_SENT, TRYING_AGAIN -> Told.WAITING;
      // Whoever marked it as spam has got it.
      case SENT, DELIVERED, DELAYED, COMPLAINT -> Told.EMAILED;
      case NOT_TRIED, RETURNED, NO_MAILBOX, FAILED -> Told.NOT_TOLD;
    };
  }

  private boolean hasLeft(Connection connection, UUID request) throws SQLException {
    return reachOf(connection, request) == Reach.NEWEST;
  }

  private static String sentTo(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT sent_to FROM transfers.request WHERE id = ?")) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next() ? answer.getString(1) : null;
      }
    }
  }

  /**
   * Whether the address that it went to is still the right one. The entry isn't held: here it would
   * come after the SigningPack, and this is asked again.
   */
  private static boolean isStillUsed(Connection connection, UUID request) throws SQLException {
    var entry = RequestRows.entryOf(connection, request);
    return entry.isPresent()
        && Addresses.isStillUsed(connection, entry.get(), RequestRows.markOf(connection, request));
  }

  @Override
  public Letter.Words words() {
    return RequestEmails.WORDS;
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.REQUEST_ENDED;
  }

  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    return switch (reachOf(connection, email.subject())) {
      case NOTHING, UNKNOWN, ONLY_EARLIER -> Validity.NO;
      case PERHAPS -> Validity.WAIT;
      case NEWEST -> isStillUsed(connection, email.subject()) ? Validity.YES : Validity.NO;
    };
  }

  /** Not when the Old Practice never got the Request, because then it needn't hear of its end. */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    if (hasLeft(connection, email.subject())) {
      recordNotDelivered(connection, email);
    }
  }

  /**
   * It stops no address. Only what became of the email with the Request itself does, and the
   * database accepts nothing else.
   */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (isNotDelivered(kind) && !isNotDelivered(before)) {
      recordNotDelivered(connection, email);
    }
  }

  private void recordNotDelivered(Connection connection, Sent email) throws SQLException {
    history.record(connection, HistoryEvent.ENDED_EMAIL_NOT_DELIVERED, Actor.JOB, email.subject());
  }

  private static boolean isNotDelivered(EmailReports.Kind kind) {
    return kind == EmailReports.Kind.NOT_TRIED
        || kind == EmailReports.Kind.RETURNED
        || kind == EmailReports.Kind.NO_MAILBOX;
  }
}
