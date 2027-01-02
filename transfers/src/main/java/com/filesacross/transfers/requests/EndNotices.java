package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Outbox.Departure;
import com.filesacross.core.email.Outbox.Subject;
import com.filesacross.core.email.Template;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The email that tells an Old Practice that a Request has ended, so that it sends nothing any more.
 * It says neither whom the Request is about nor why it ended. Only whoever can have got the Request
 * hears of it, at the address that the Request went to, and only while that address is still the
 * right one.
 *
 * <p>When the Record arrived another way, another email says that nothing more is needed, by the
 * same rules. It doesn't say how it arrived.
 */
@ApplicationScoped
public class EndNotices implements ModuleEmails {

  /** Later, it is no news any more. The time runs on while the practice is suspended. */
  static final Duration LONGEST_WAIT = Duration.ofDays(7);

  private static final String UNUSED_FILES = RequestEmails.WORDS.line("unused-files");

  /** The ends that the Old Practice hears of. */
  private static final List<ClosedReason> TOLD_ENDS =
      List.of(ClosedReason.WITHDRAWN, ClosedReason.CLOSED_BY_STAFF);

  /**
   * What becomes of telling the Old Practice when Staff end a Request now, or record that its
   * Record arrived another way.
   */
  public enum Telling {
    /** Nothing has left, so it knows nothing of the Request. */
    NOBODY,
    EMAIL,
    /** Its address isn't the right one any more, so only a call can tell it. */
    PHONE,
    /** Nobody knows whether the email with the link has left, so somebody must ask in a call. */
    PHONE_UNSURE,
    /** The newest email hasn't left, but an earlier one can have, perhaps to another address. */
    PHONE_EARLIER,
    /** It was told of an end before this one, but that email never arrived. */
    PHONE_NOT_TOLD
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
   * In the transaction that ended the Request, after its other emails were removed, and only for
   * {@link Telling#EMAIL} before the History had this end. Whether the Request really reached
   * somebody is asked again when this leaves, because the email with it can be on its way at this
   * moment.
   */
  void add(Connection connection, UUID request) throws SQLException {
    RequestEmails.addWithoutLink(
        connection,
        outbox,
        Subject.endedRequest(request),
        Template.REQUEST_ENDED,
        request,
        clock.instant().plus(LONGEST_WAIT));
  }

  /**
   * As above, in the transaction that completed the Request because its Record arrived.
   *
   * @param hadFiles whether files were being checked. They are deleted, and whoever sent them must
   *     not think that these are the ones that arrived
   */
  void addArrived(Connection connection, UUID request, boolean hadFiles) throws SQLException {
    RequestEmails.addWithoutLink(
        connection,
        outbox,
        Subject.arrivedRequest(request),
        Template.REQUEST_ARRIVED,
        request,
        Map.of(Field.UNUSED_FILES, hadFiles ? UNUSED_FILES : ""),
        clock.instant().plus(LONGEST_WAIT));
  }

  /**
   * For one that hasn't ended. Each link is told of only one end: when Staff open a Request again
   * and end it before it was sent, the email about the first end has left or still waits, or
   * somebody was asked to phone. When that email never arrived, somebody is asked now. That its
   * time was over, nobody has told it. And when nothing has left since the Old Practice heard that
   * the Record arrived, it still knows that it has nothing to send.
   */
  Telling tellingOf(Connection connection, UUID request) throws SQLException {
    return switch (reachOf(connection, request)) {
      case NOTHING -> Telling.NOBODY;
      // Also a second time: nothing says whether somebody was asked, or an email was dropped.
      case UNKNOWN -> Telling.PHONE_UNSURE;
      case ONLY_EARLIER ->
          isStillKnown(connection, request) ? Telling.NOBODY : Telling.PHONE_EARLIER;
      case PERHAPS, NEWEST -> {
        var ended = lastEnd(connection, request);
        if (ended.isPresent()) {
          yield hasFailedSince(connection, request, ended.get())
              ? Telling.PHONE_NOT_TOLD
              : Telling.NOBODY;
        }
        yield isStillUsed(connection, request) ? Telling.EMAIL : Telling.PHONE;
      }
    };
  }

  /**
   * What became of telling the Old Practice before, when {@link #tellingOf} says that it hears
   * nothing now. Null when it never got the Request.
   */
  Told toldBefore(Connection connection, UUID request) throws SQLException {
    return arrivalNews(connection, request).isPresent()
        ? toldOfArrival(connection, request)
        : toldOf(connection, request, Subject.endedRequest(request));
  }

  /**
   * The email about an arrival that is right for the last link that the Old Practice can have. That
   * is so when it was made after that link, or when no email with a link has left since. It is the
   * only one of its kind that says anything of now: an earlier one was about an earlier link.
   */
  private Optional<Outbox.Made> arrivalNews(Connection connection, UUID request)
      throws SQLException {
    var news = Outbox.newestOf(connection, Subject.arrivedRequest(request));
    var newest = links.newest(connection, request);
    if (news.isEmpty() || newest.isEmpty()) {
      return Optional.empty();
    }
    var isAfterLink = news.get().id().compareTo(Ids.first(newest.get().madeAt())) >= 0;
    return isAfterLink
            || reachOf(connection, request) == Reach.ONLY_EARLIER
                && outbox.departureAfter(connection, request, news.get().id()) == Departure.NONE
        ? news
        : Optional.empty();
  }

  /** Whether the Old Practice has heard, or still hears, that the Record arrived. */
  private boolean isStillKnown(Connection connection, UUID request) throws SQLException {
    return arrivalNews(connection, request)
        .filter(news -> toldOf(news.state()) != Told.NOT_TOLD)
        .isPresent();
  }

  /**
   * When Staff ended it the last time since it was sent the last time, if they did. An arrival
   * doesn't count here: nothing but another sending comes after it.
   */
  private Optional<Instant> lastEnd(Connection connection, UUID request) throws SQLException {
    var newest = links.newest(connection, request);
    return newest.isEmpty()
        ? Optional.empty()
        : History.lastWith(connection, HistoryEvent.REQUEST_STATUS_CHANGED, request, TOLD_ENDS)
            .filter(ended -> !ended.isBefore(newest.get().madeAt()));
  }

  /** Later ends had nobody to tell, or asked somebody to phone. So only what came after counts. */
  private static boolean hasFailedSince(Connection connection, UUID request, Instant ended)
      throws SQLException {
    return History.nthLast(connection, request, List.of(HistoryEvent.ENDED_EMAIL_NOT_DELIVERED), 1)
        .filter(failed -> !failed.isBefore(ended))
        .isPresent();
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
    return reachOf(connection, request) == Reach.ONLY_EARLIER && isStillKnown(connection, request)
        ? null
        : toldOf(connection, request, Subject.endedRequest(request));
  }

  /**
   * The same for one whose Record arrived another way. What became of the email about it comes
   * first. Without one, whoever had to phone after an earlier end of the same link still has to, so
   * it says what became of that: see {@link #isToldOfEnd}.
   */
  Told toldOfArrival(Connection connection, UUID request) throws SQLException {
    var news = arrivalNews(connection, request);
    if (news.isPresent() && reachOf(connection, request) == Reach.ONLY_EARLIER) {
      // It went with the link before.
      return toldOf(news.get().state());
    }
    return isToldOfEnd(connection, request)
        ? toldOf(connection, request, Subject.endedRequest(request))
        : toldOf(connection, request, Subject.arrivedRequest(request));
  }

  /**
   * Whether the Old Practice was told, or had to be, that the Request ended, before its Record
   * arrived. Then no email says that it arrived.
   */
  boolean isToldOfEnd(Connection connection, UUID request) throws SQLException {
    return arrivalNews(connection, request).isEmpty() && lastEnd(connection, request).isPresent();
  }

  private Told toldOf(Connection connection, UUID request, Subject subject) throws SQLException {
    var newest = links.newest(connection, request);
    // One about an earlier end, before the Request was sent again, stays there too.
    var state =
        newest.isEmpty()
            ? Optional.<EmailState>empty()
            : Outbox.stateOf(connection, subject, newest.get().madeAt());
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
  public String wordsOf(Field field) {
    return field == Field.UNUSED_FILES ? UNUSED_FILES : "";
  }

  @Override
  public boolean isFor(Template template) {
    return template == Template.REQUEST_ENDED || template == Template.REQUEST_ARRIVED;
  }

  @Override
  public Validity validity(Connection connection, Sent email, String recipient)
      throws SQLException {
    if (isSentAgain(connection, email)
        // One about an arrival can still be there when the Request went to another address since.
        || email.template() == Template.REQUEST_ARRIVED
            && !recipient.equals(RequestRows.sentToOf(connection, email.subject()))) {
      return Validity.NO;
    }
    return switch (reachOf(connection, email.subject())) {
      case NOTHING, UNKNOWN -> Validity.NO;
      case ONLY_EARLIER ->
          // Only one about an arrival can be right for an earlier link: see arrivalNews.
          email.template() == Template.REQUEST_ARRIVED && isStillUsed(connection, email.subject())
              ? Validity.YES
              : Validity.NO;
      case PERHAPS -> Validity.WAIT;
      case NEWEST -> isStillUsed(connection, email.subject()) ? Validity.YES : Validity.NO;
    };
  }

  /**
   * One that was just being sent when the Request was sent again stays, and isn't tried again. An
   * old one about an arrival stays old, also when there is another arrival later.
   */
  private boolean isSentAgain(Connection connection, Sent email) throws SQLException {
    if (email.template() == Template.REQUEST_ARRIVED) {
      // Also once what came after it is complete, because that has a receipt.
      return !RequestRows.isArrived(connection, email.subject())
          || arrivalNews(connection, email.subject())
              .filter(news -> news.id().equals(email.id()))
              .isEmpty();
    }
    var status = RequestRows.statusOf(connection, email.subject());
    return status != null && status.isAfterSending();
  }

  /** Not when the Old Practice never got the Request, because then it needn't hear of its end. */
  @Override
  public void neverLeft(Connection connection, Sent email) throws SQLException {
    if (!isSentAgain(connection, email)
        && (hasLeft(connection, email.subject())
            || email.template() == Template.REQUEST_ARRIVED
                && reachOf(connection, email.subject()) == Reach.ONLY_EARLIER)) {
      recordNotDelivered(connection, email);
    }
  }

  /**
   * It stops no address. Only what became of the email with the Request itself does, and the
   * database accepts nothing else. One about an arrival that was asked for again since says nothing
   * about a later end, so nobody is told of it.
   */
  @Override
  public void reported(
      Connection connection, Sent email, EmailReports.Kind before, EmailReports.Kind kind)
      throws SQLException {
    if (isNotDelivered(kind)
        && !isNotDelivered(before)
        && (email.template() != Template.REQUEST_ARRIVED || !isSentAgain(connection, email))) {
      recordNotDelivered(connection, email);
    }
  }

  private void recordNotDelivered(Connection connection, Sent email) throws SQLException {
    history.record(connection, HistoryEvent.ENDED_EMAIL_NOT_DELIVERED, Actor.JOB, email.subject());
  }

  static boolean isNotDelivered(EmailReports.Kind kind) {
    return kind == EmailReports.Kind.NOT_TRIED
        || kind == EmailReports.Kind.RETURNED
        || kind == EmailReports.Kind.NO_MAILBOX;
  }
}
