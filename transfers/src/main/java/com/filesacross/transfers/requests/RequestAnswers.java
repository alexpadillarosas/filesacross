package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.RequestLinks.OpenVisit;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * An Old Practice answers that it doesn't send the Record now, or never (FR-18), and Staff let it
 * go on. Sending a refused Request again is in {@link Sendings}, and closing it in {@link
 * RequestStops}.
 *
 * <p>Whoever answers holds the practice, the pack and the link, as everybody does who changes
 * something about the Request. So of two answers, or of an answer and a withdrawal, one comes
 * first, and the other finds what the first one did.
 */
@ApplicationScoped
public class RequestAnswers {

  /** For the log. */
  private static final String WHAT = "An answer to a Request";

  /** The same as in the database. */
  static final int LONGEST_REASON = 500;

  /**
   * Emails within a day about answers to one Request that keep its link. Nobody needs as many,
   * because Staff must let the Old Practice go on before each next answer. The answer itself is
   * always kept. A refusal always tells the practice: before there can be another one, Staff must
   * send the Request again, which has a limit of its own.
   */
  static final int MOST_NOTICES = 5;

  private static final Duration DAY = Duration.ofDays(1);

  /** An email that waited longer has left too late to be news. The answer is on the screen. */
  private static final Duration LONGEST_WAIT = Duration.ofDays(7);

  private final Transactions transactions;
  private final RequestLinks visits;
  private final UploadLinks links;
  private final RequestLifecycle lifecycle;
  private final Outbox outbox;
  private final Gate gate;
  private final Clock clock;

  public RequestAnswers(
      Transactions transactions,
      RequestLinks visits,
      UploadLinks links,
      RequestLifecycle lifecycle,
      Outbox outbox,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.visits = visits;
    this.links = links;
    this.lifecycle = lifecycle;
    this.outbox = outbox;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * Counts once, however often it comes and from how many windows.
   *
   * @param visiting the token of the browser for this link
   * @param typed the reason, or null. When it is refused, it is written nowhere
   * @param press made by the page before its first try, and the same with each repeat
   */
  public AnswerResult answer(
      OpenVisit visit, String visiting, AnswerKind kind, String typed, UUID press) {
    var cleaned = TypedName.clean(typed);
    if (cleaned.codePointCount(0, cleaned.length()) > LONGEST_REASON) {
      return new AnswerResult.TooLong();
    }
    var reason = cleaned.isEmpty() ? null : cleaned;
    return run(
        visit.scope(),
        connection -> {
          PracticeLock.hold(connection);
          var link = links.find(connection, visit.caller().grant());
          if (link.isPresent()) {
            // Whoever changes a Request holds its pack, so its status stays as it is found below.
            PackRows.hold(
                connection, RequestRows.packOf(connection, link.get().subject()).orElseThrow());
          }
          var held = visits.held(connection, visit, visiting, Action.ANSWER_REQUEST);
          return held.isEmpty()
              ? new AnswerResult.NotOpen()
              : answer(connection, held.get(), kind, reason, press);
        });
  }

  private AnswerResult answer(
      Connection connection, RequestLinks.Held held, AnswerKind kind, String reason, UUID press)
      throws SQLException {
    var request = held.request();
    var current = AnswerRows.current(connection, request).orElse(null);
    var possible = possible(connection, held);
    // First, because Staff can have let it go on since this press was answered.
    var isRepeat = AnswerRows.hasPress(connection, request, press);
    if (isRepeat
        ? AnswerRows.ofPress(connection, request, press).filter(kind::equals).isPresent()
        : current == kind && reason == null) {
      return new AnswerResult.Done(current, possible);
    }
    if (isRepeat || !possible.contains(kind)) {
      return current == null
          ? new AnswerResult.ChangedMeanwhile()
          : new AnswerResult.AlreadyAnswered(current);
    }
    var now = clock.instant();
    var id = Ids.next(now);
    AnswerRows.add(connection, id, request, kind, reason, press, now);
    lifecycle.answer(connection, request, kind);
    if (kind.status() == Status.REFUSED || mayTell(connection, request, now)) {
      tell(connection, request, id, now);
    }
    return new AnswerResult.Done(kind, AnswerKind.possibleAt(kind.status()));
  }

  /** None once the time of the link is over: then whoever began can only finish. */
  static List<AnswerKind> possible(Connection connection, RequestLinks.Held held)
      throws SQLException {
    return held.isFinishing()
        ? List.of()
        : AnswerKind.possibleAt(RequestRows.statusOf(connection, held.request()));
  }

  /** The answer that was just kept counts, too. */
  private static boolean mayTell(Connection connection, UUID request, Instant now)
      throws SQLException {
    var kinds =
        Stream.of(AnswerKind.values()).filter(kind -> kind.status() != Status.REFUSED).toList();
    return AnswerRows.countSince(connection, request, kinds, now.minus(DAY)) <= MOST_NOTICES;
  }

  /** Which request it is, and nothing about the answer (G-16). */
  private void tell(Connection connection, UUID request, UUID answer, Instant now)
      throws SQLException {
    outbox.addWithoutAddress(
        connection,
        Outbox.Subject.answer(answer),
        Wordings.letter(
            connection,
            Template.REQUEST_ANSWERED,
            Map.of(Field.REFERENCE, RequestRows.referenceOf(connection, request))),
        now.plus(LONGEST_WAIT));
  }

  /**
   * Whether an answer whose own answer was lost did count. After one that ended the link, nothing
   * is open any more that could tell. Its words are the same for whatever it doesn't know. A link
   * that exists takes a little longer, but whoever has its ID has had the link.
   */
  public boolean wasAnswered(UUID grant, UUID press) {
    return UploadLinks.scopeOf(transactions, grant)
        .map(scope ->
            run(
                scope,
                connection -> {
                  var request = links.find(connection, grant).map(Link::subject);
                  return request.isPresent()
                      && AnswerRows.hasPress(connection, request.get(), press);
                }))
        .orElse(false);
  }

  /**
   * After an answer that left the link as it was, the Old Practice can go on with the same link,
   * until the same day.
   *
   * @param shown the answer that the page showed, so that nobody passes over a newer one
   */
  public ResumeResult resume(PracticeScope scope, SignedIn who, UUID request, UUID shown) {
    return run(
        scope,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.RESUME_REQUEST);
          var pack = RequestRows.packOf(connection, request);
          if (pack.isEmpty()) {
            return ResumeResult.NOT_FOUND;
          }
          PackRows.hold(connection, pack.get());
          // The time of the session can have ended in the wait.
          PracticeLock.check(connection, clock, who, Action.RESUME_REQUEST);
          var status = RequestRows.statusOf(connection, request);
          if (status != null && status.isFinished()) {
            return ResumeResult.ENDED;
          }
          var isNewest =
              AnswerRows.of(connection, request).stream()
                  .findFirst()
                  .filter(newest -> newest.id().equals(shown))
                  .isPresent();
          if (isNewest && status == Status.OPENED) {
            // Again, because the answer was lost, or a colleague did it.
            return ResumeResult.DONE;
          }
          // While it is about to be sent again, going on with the old link would stop that.
          if (!isNewest
              || status != Status.CANNOT_UPLOAD
              || RequestRows.isAboutToLeave(connection, request)) {
            return ResumeResult.CHANGED;
          }
          if (isLinkOver(stateOf(connection, request))) {
            return ResumeResult.LINK_ENDED;
          }
          lifecycle.change(connection, Actor.person(who.person()), request, Status.OPENED, null);
          return ResumeResult.DONE;
        });
  }

  /** Whoever finishes sends what is there, and needs nobody for that. */
  private static boolean isLinkOver(LinkState state) {
    return state.isOver() || state == LinkState.FINISHING;
  }

  /** One that is locked or on hold can work again, so it hasn't ended. */
  private LinkState stateOf(Connection connection, UUID request) throws SQLException {
    var link = links.current(connection, request);
    return link.isEmpty()
        ? LinkState.ENDED
        : LinkConditions.of(connection, gate, link.get(), clock.instant()).state();
  }

  /**
   * What the page of a Request says about "Resume", or null when it isn't the time for it.
   *
   * @param status of the Request, or null
   */
  OpenedRequest.Resume resumeOf(Connection connection, UUID request, Status status)
      throws SQLException {
    if (status != Status.CANNOT_UPLOAD || RequestRows.isAboutToLeave(connection, request)) {
      return null;
    }
    return new OpenedRequest.Resume(
        links.current(connection, request).map(Link::until).orElse(null),
        stateOf(connection, request));
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
