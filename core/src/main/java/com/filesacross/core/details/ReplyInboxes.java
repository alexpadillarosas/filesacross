package com.filesacross.core.details;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.AccessCodes.CodeState;
import com.filesacross.core.access.AccessCodes.NewCode;
import com.filesacross.core.access.AccessCodes.Purpose;
import com.filesacross.core.access.AccessCodes.Try;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.PracticeOverview.NewInbox;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.Detail.OfPractice;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.ids.Ids;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.signin.EmailAddress;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The address that gets the replies to a practice. A new one is used only after somebody has
 * entered the code that was emailed to it. Until then, the one before stays in use. The gate has
 * already said that this is allowed.
 */
@ApplicationScoped
public class ReplyInboxes {

  private enum WhyRefused {
    WRONG,
    TOO_OLD,
    TOO_MANY_TRIES,
    /** For an address that isn't wanted any more. */
    REPLACED
  }

  /** Either the end of a try, or what its code must be compared with. */
  private record Begun(DetailsResult result, Try counted) {}

  /** One slow request at a time for each practice, so that many at once can't pass the checks. */
  private final RunningTries<UUID> running = new RunningTries<>(1);

  private final Transactions transactions;
  private final PracticeDetails details;
  private final AccessCodes codes;
  private final Identities identities;
  private final History history;
  private final Clock clock;

  public ReplyInboxes(
      Transactions transactions,
      PracticeDetails details,
      AccessCodes codes,
      Identities identities,
      History history,
      Clock clock) {
    this.transactions = transactions;
    this.details = details;
    this.codes = codes;
    this.identities = identities;
    this.history = history;
    this.clock = clock;
  }

  /**
   * Saves an address and sends it a code. With the address that is in use already, only a newer one
   * that waits is given up. With the one that waits already, a code is sent only when none works.
   *
   * @param seen the ID of the one that the page showed, or null when it showed none
   */
  public DetailsResult save(
      PracticeScope own, SignedIn who, UUID practice, UUID seen, String typedAddress) {
    var email = EmailAddress.of(typedAddress);
    if (email.isEmpty()) {
      return new DetailsResult.EmailWrong();
    }
    var address = email.get().value();
    return withCode(
        own,
        who,
        practice,
        (connection, code) -> save(connection, who.actor(), practice, seen, address, code));
  }

  /**
   * Another code for the same address.
   *
   * @param codesSent as the page showed it. When another one was sent since, by a try whose answer
   *     was lost or in another window, nothing more is sent
   */
  public DetailsResult sendAgain(
      PracticeScope own, SignedIn who, UUID practice, UUID inbox, int codesSent) {
    return withCode(
        own,
        who,
        practice,
        (connection, code) -> {
          var ended = unlessWaiting(connection, practice, inbox);
          if (ended != null) {
            return ended;
          }
          var now = details.read(connection, practice).orElseThrow();
          return now.newInbox().codesSent() == codesSent
              ? sendAnother(connection, who.actor(), practice, now.newInbox(), code)
              : new DetailsResult.Done(now);
        });
  }

  /** What to do in a transaction that holds the lock. */
  private interface Change {

    /**
     * @param code null when none is prepared yet
     * @return null when it needs one. Nothing has changed then
     */
    DetailsResult apply(Connection connection, NewCode code) throws SQLException;
  }

  /**
   * Prepares a code only when everything else is right, because that calls another service.
   * Meanwhile something can change, so with the code everything is checked again.
   */
  private DetailsResult withCode(PracticeScope own, SignedIn who, UUID practice, Change change) {
    return running.run(
        practice,
        () -> {
          var withoutCode = lockedForCode(own, who, connection -> change.apply(connection, null));
          if (withoutCode != null) {
            return withoutCode;
          }
          var code = codes.prepare(Purpose.CONFIRM_REPLY_INBOX);
          return lockedForCode(own, who, connection -> change.apply(connection, code));
        });
  }

  /** The gate has the same rule for everything here. */
  private <T> T locked(PracticeScope own, SignedIn who, Transactions.Work<T> work) {
    return transactions.run(
        own,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.CHANGE_REPLY_INBOX);
          return work.run(connection);
        });
  }

  /**
   * The same for whatever needs a code. The code for a suspended practice is never sent, so nothing
   * may wait for one. Its own people can't come this far, and whoever helps it can.
   */
  private <T> T lockedForCode(PracticeScope own, SignedIn who, Transactions.Work<T> work) {
    return locked(
        own,
        who,
        connection -> {
          if (PracticeStates.current(connection).suspended()) {
            throw new RefusedException(Decision.PRACTICE_SUSPENDED);
          }
          return work.run(connection);
        });
  }

  private DetailsResult save(
      Connection connection, Actor by, UUID practice, UUID seen, String address, NewCode code)
      throws SQLException {
    var before = details.read(connection, practice);
    if (before.isEmpty()) {
      return new DetailsResult.NotFound();
    }
    var shown = before.get();
    if (address.equals(shown.shownAddress())) {
      // Saved already, by a try whose answer was lost or by somebody with the same idea.
      return shown.newInbox() == null || canBeConfirmed(shown.newInbox())
          ? new DetailsResult.Done(shown)
          : sendAnother(connection, by, practice, shown.newInbox(), code);
    }
    if (!Objects.equals(seen, shown.shownInbox())) {
      return new DetailsResult.ChangedMeanwhile();
    }
    var inUse = shown.inbox() != null && address.equals(shown.inbox().address());
    if (!inUse) {
      var wait = codes.waitUntil(connection, Purpose.CONFIRM_REPLY_INBOX, null, null);
      if (wait.isPresent()) {
        return new DetailsResult.CodeLimit(wait.get());
      }
      if (code == null) {
        return null;
      }
    }
    if (shown.newInbox() != null) {
      giveUp(connection, shown.newInbox().id());
    }
    var subject = inUse ? shown.inbox().id() : Ids.next(clock.instant());
    if (!inUse) {
      InboxRows.add(connection, subject, address, clock.instant());
      codes.send(connection, Purpose.CONFIRM_REPLY_INBOX, subject, address, Map.of(), code);
    }
    history.record(
        connection,
        HistoryEvent.REPLY_INBOX_CHANGED,
        by,
        subject,
        Detail.changed(OfPractice.REPLY_INBOX, shown.shownAddress(), address));
    return done(connection, practice);
  }

  private static boolean canBeConfirmed(NewInbox waiting) {
    return waiting.code().state() == CodeState.WORKS && !isHopeless(waiting);
  }

  private static boolean isHopeless(NewInbox waiting) {
    return waiting.emailState() != null && waiting.emailState().isHopeless();
  }

  /** Null when it needs a code that isn't prepared yet. */
  private DetailsResult sendAnother(
      Connection connection, Actor by, UUID practice, NewInbox waiting, NewCode code)
      throws SQLException {
    if (isHopeless(waiting)) {
      return new DetailsResult.AddressHopeless();
    }
    var wait = codes.waitUntil(connection, Purpose.CONFIRM_REPLY_INBOX, null, null);
    if (wait.isPresent()) {
      return new DetailsResult.CodeLimit(wait.get());
    }
    if (code == null) {
      return null;
    }
    InboxRows.countCode(connection, waiting.id());
    codes.send(
        connection, Purpose.CONFIRM_REPLY_INBOX, waiting.id(), waiting.address(), Map.of(), code);
    history.record(connection, HistoryEvent.CODE_SENT_AGAIN, by, waiting.id());
    return done(connection, practice);
  }

  /**
   * Gives up an address that waits. The one in use stays. Also good when it was given up before,
   * but not when it is in use by now.
   */
  public DetailsResult withdraw(PracticeScope own, SignedIn who, UUID practice, UUID inbox) {
    return locked(
        own,
        who,
        connection -> {
          var before = details.read(connection, practice);
          var state = InboxRows.stateOf(connection, inbox);
          if (before.isEmpty() || state == null) {
            return new DetailsResult.NotFound();
          }
          if (state == InboxRows.State.CONFIRMED) {
            return new DetailsResult.ChangedMeanwhile();
          }
          if (state == InboxRows.State.WAITING) {
            var shown = before.get();
            giveUp(connection, inbox);
            history.record(
                connection,
                HistoryEvent.REPLY_INBOX_WITHDRAWN,
                who.actor(),
                inbox,
                Detail.changed(
                    OfPractice.REPLY_INBOX,
                    shown.newInbox().address(),
                    shown.inbox() == null ? null : shown.inbox().address()));
          }
          return done(connection, practice);
        });
  }

  /** Its codes stop working, and an email that still waits isn't sent. */
  private void giveUp(Connection connection, UUID inbox) throws SQLException {
    codes.end(connection, Purpose.CONFIRM_REPLY_INBOX, inbox);
    InboxRows.end(connection, inbox);
  }

  /** The try is counted first, then the code is compared, and only then something changes. */
  public DetailsResult confirm(
      PracticeScope own, SignedIn who, UUID practice, UUID inbox, String typedCode) {
    var digits = AccessCodes.digitsIn(typedCode);
    return running.run(
        practice,
        () -> {
          var begun =
              lockedForCode(
                  own, who, connection -> begin(connection, who.actor(), practice, inbox, digits));
          if (begun.result() != null) {
            return begun.result();
          }
          var right = codes.isRight(begun.counted(), digits.orElseThrow());
          return lockedForCode(
              own,
              who,
              connection -> {
                // The address can have changed while the code was compared.
                var ended = unlessWaitingForCode(connection, who.actor(), practice, inbox);
                if (ended != null) {
                  return ended;
                }
                return right
                    ? confirm(connection, who.actor(), practice, inbox)
                    : refuseWrong(connection, who.actor(), inbox, begun.counted());
              });
        });
  }

  private Begun begin(
      Connection connection, Actor by, UUID practice, UUID inbox, Optional<String> digits)
      throws SQLException {
    var ended = unlessWaitingForCode(connection, by, practice, inbox);
    if (ended != null) {
      return new Begun(ended, null);
    }
    if (digits.isEmpty()) {
      // Nobody guesses with something that can't be a code.
      return new Begun(new DetailsResult.WrongCode(), null);
    }
    var counted = codes.count(connection, inbox);
    return switch (counted.state()) {
      case WORKS -> new Begun(null, counted);
      case TOO_OLD -> {
        refuseOnce(connection, by, inbox, WhyRefused.TOO_OLD);
        yield new Begun(new DetailsResult.CodeTooOld(), null);
      }
      case TOO_MANY_TRIES -> {
        refuseOnce(connection, by, inbox, WhyRefused.TOO_MANY_TRIES);
        yield new Begun(new DetailsResult.TooManyTries(), null);
      }
    };
  }

  private DetailsResult refuseWrong(Connection connection, Actor by, UUID inbox, Try counted)
      throws SQLException {
    history.record(
        connection,
        HistoryEvent.CODE_REFUSED,
        by,
        inbox,
        Detail.of(Detail.Name.REASON, WhyRefused.WRONG),
        Detail.of(Detail.Name.WRONG_TRIES, counted.number()));
    return counted.last() ? new DetailsResult.TooManyTries() : new DetailsResult.WrongCode();
  }

  private DetailsResult confirm(Connection connection, Actor by, UUID practice, UUID inbox)
      throws SQLException {
    var before = details.read(connection, practice).orElseThrow();
    identities.beforeChange(connection, by, practice);
    if (before.inbox() != null) {
      InboxRows.end(connection, before.inbox().id());
    }
    codes.end(connection, Purpose.CONFIRM_REPLY_INBOX, inbox);
    InboxRows.confirm(connection, inbox, clock.instant());
    history.record(
        connection,
        HistoryEvent.REPLY_INBOX_CONFIRMED,
        by,
        inbox,
        Detail.changed(
            OfPractice.REPLY_INBOX,
            before.inbox() == null ? null : before.inbox().address(),
            before.newInbox().address()));
    return done(connection, practice);
  }

  /**
   * Null when it waits for its code. One that is confirmed already gives the same answer as
   * confirming it, because the answer to that can get lost.
   */
  private DetailsResult unlessWaiting(Connection connection, UUID practice, UUID inbox)
      throws SQLException {
    if (details.read(connection, practice).isEmpty()) {
      return new DetailsResult.NotFound();
    }
    return switch (InboxRows.stateOf(connection, inbox)) {
      case null -> new DetailsResult.NotFound();
      case WAITING -> null;
      case CONFIRMED -> done(connection, practice);
      case ENDED -> new DetailsResult.ChangedMeanwhile();
    };
  }

  /** As {@link #unlessWaiting}, for whoever enters a code. */
  private DetailsResult unlessWaitingForCode(
      Connection connection, Actor by, UUID practice, UUID inbox) throws SQLException {
    var ended = unlessWaiting(connection, practice, inbox);
    if (ended instanceof DetailsResult.ChangedMeanwhile) {
      refuseOnce(connection, by, inbox, WhyRefused.REPLACED);
    }
    return ended;
  }

  /** A try that can't succeed says nothing new when it is repeated. */
  private void refuseOnce(Connection connection, Actor by, UUID inbox, WhyRefused reason)
      throws SQLException {
    if (!History.has(connection, HistoryEvent.CODE_REFUSED, inbox, reason)) {
      history.record(
          connection, HistoryEvent.CODE_REFUSED, by, inbox, Detail.of(Detail.Name.REASON, reason));
    }
  }

  /** Read before the commit, so that a failure afterwards can't make a good change look bad. */
  private DetailsResult done(Connection connection, UUID practice) throws SQLException {
    return new DetailsResult.Done(details.read(connection, practice).orElseThrow());
  }
}
