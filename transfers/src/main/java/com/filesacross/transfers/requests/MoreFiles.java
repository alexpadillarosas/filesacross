package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.names.TypedText;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Asks an Old Practice for more files, when something is missing in what it sent, or when nobody
 * confirmed that in time (FR-26). The same Request goes back to {@link Status#SENT} with a new
 * link, so nobody has to sign again. What the practice has already stays, each with its own end.
 *
 * <p>It leaves at once, without the seconds in which a sending can be undone: what Staff wrote and
 * the new link are one step, and the page says before what will happen.
 *
 * <p>Locks are taken as in {@link Sendings}.
 */
@ApplicationScoped
public class MoreFiles {

  /** The same as in the database. */
  public static final int LONGEST = 1000;

  /** As for a note: longer than any typed text that could still fit once it is tidy. */
  private static final int LONGEST_TYPED = 10 * LONGEST;

  /** For the log. */
  private static final String WHAT = "Asking for more files";

  private final Transactions transactions;
  private final Sendings sendings;
  private final History history;
  private final Clock clock;

  public MoreFiles(Transactions transactions, Sendings sendings, History history, Clock clock) {
    this.transactions = transactions;
    this.sendings = sendings;
    this.history = history;
    this.clock = clock;
  }

  /**
   * What the page showed when somebody pressed.
   *
   * @param since when it got that status
   * @param newest the last that the practice got, or null when it got nothing
   * @param asked the ID of the last time that somebody asked for more files, or null
   * @param address of the Old Practice
   * @param endsAdditions when those were sent that it said are being checked and will be deleted,
   *     or null without such a warning
   */
  public record Shown(
      Status status,
      Instant since,
      UUID newest,
      UUID asked,
      String address,
      Instant endsAdditions) {}

  /**
   * Counts once, however often it comes.
   *
   * @param typed what is missing, or null. It goes only to the page behind the new link, and is
   *     written nowhere when it is refused
   * @param press made by the page before its first try, and the same with each repeat
   */
  public MoreFilesResult ask(
      PracticeScope scope, SignedIn who, UUID request, Shown shown, String typed, UUID press) {
    if (typed != null && typed.length() > LONGEST_TYPED) {
      return new MoreFilesResult.MessageTooLong();
    }
    var message = TypedText.clean(typed);
    if (message.isEmpty()) {
      return new MoreFilesResult.MessageMissing();
    }
    if (message.codePointCount(0, message.length()) > LONGEST) {
      return new MoreFilesResult.MessageTooLong();
    }
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.SEND_REQUEST_AGAIN);
          if (RequestRows.isFromWebsite(connection, request)) {
            return new MoreFilesResult.ChangedMeanwhile();
          }
          var found = Sendings.hold(connection, request);
          // The time of the session can have ended in the wait.
          PracticeLock.check(connection, clock, who, Action.SEND_REQUEST_AGAIN);
          if (found.isEmpty()) {
            return new MoreFilesResult.NotFound();
          }
          var before = FilesAsked.ofPress(connection, request, press);
          if (before.isPresent()) {
            return before.get().equals(new FilesAsked.Pressed(who.person(), message))
                ? new MoreFilesResult.Done()
                : new MoreFilesResult.ChangedMeanwhile();
          }
          var now = found.get();
          if (!canAskAt(now.status()) || now.status() != shown.status()) {
            return new MoreFilesResult.ChangedMeanwhile();
          }
          PracticeLock.check(connection, clock, who, actionAt(now.status()));
          var newest = ReleaseRows.rounds(connection, request).stream().findFirst();
          if (!newest
              .map(ReleaseRows.Round::delivery)
              .equals(Optional.ofNullable(shown.newest()))) {
            return new MoreFilesResult.FilesChanged();
          }
          // Somebody can have asked since, and then the rest came another way: nothing new is here,
          // but what the old page asked for isn't missing any more.
          if (!RequestRows.sinceOf(connection, request).equals(shown.since())
              || !FilesAsked.newest(connection, request)
                  .equals(Optional.ofNullable(shown.asked()))) {
            return new MoreFilesResult.ChangedMeanwhile();
          }
          var moment = clock.instant();
          var pack = PackRows.read(connection, now.pack()).orElseThrow();
          var conditions = SendingConditions.of(connection, pack, request, moment);
          if (!pack.isSigned(pack.request(request)) || !conditions.missing().isEmpty()) {
            return new MoreFilesResult.NotReady();
          }
          if (!conditions.address().equals(shown.address())) {
            return new MoreFilesResult.AddressChanged();
          }
          var wait = sendings.waitUntil(connection, request);
          if (wait.isPresent()) {
            return new MoreFilesResult.Limit(wait.get());
          }
          // The new link takes the place of the one with which they were sent.
          if (MissingFiles.needsWarning(connection, request, shown.endsAdditions())) {
            return new MoreFilesResult.AdditionsRunning();
          }
          var actor = Actor.person(who.person());
          FilesAsked.add(
              connection,
              Ids.next(moment),
              request,
              newest.map(ReleaseRows.Round::round).orElse(0),
              message,
              who.person(),
              press,
              moment);
          history.record(connection, HistoryEvent.MORE_FILES_ASKED, actor, request);
          sendings.leave(connection, actor, who.person(), request, moment);
          return new MoreFilesResult.Done();
        });
  }

  /**
   * Whether the Old Practice has nothing to do any more and the Request isn't closed. One that was
   * refused or is still open is sent again instead.
   *
   * @param status null when only a later release knows it
   */
  static boolean canAskAt(Status status) {
    return status == Status.RECEIVED || status == Status.NOT_COLLECTED || status == Status.COMPLETE;
  }

  /**
   * What asking is for the gate. Only the status says which, and never whoever asks.
   *
   * @param status one in which somebody {@link #canAskAt}
   */
  static Action actionAt(Status status) {
    return status == Status.COMPLETE
        ? Action.ASK_FOR_FILES_AFTER_COMPLETE
        : Action.SEND_REQUEST_AGAIN;
  }
}
