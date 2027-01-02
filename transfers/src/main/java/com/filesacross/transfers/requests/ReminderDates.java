package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.requests.RequestLinks.OpenVisit;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff pause the reminders of a Request until a day, and an Old Practice chooses one day on which
 * it wants to be reminded (FR-20). Neither sends anything itself: {@link ReminderPlans} says what
 * follows from both. Ended in the morning, a pause can bring a reminder the same morning.
 *
 * <p>Locks are taken in the order practice, SigningPack, Request, link. The entry of the Directory
 * isn't held, because every practice would wait for it. An address that is replaced at the same
 * moment ends the link, and then its later end helps nobody.
 */
@ApplicationScoped
public class ReminderDates {

  /** For the log. */
  private static final String WHAT = "A day for the reminders of a Request";

  /** The same as in the database. */
  static final int LONGEST_REASON = 200;

  private static final Duration DAY = Duration.ofDays(1);

  private final Transactions transactions;
  private final ReminderPlans plans;
  private final RequestLinks visits;
  private final UploadLinks links;
  private final RequestLifecycle lifecycle;
  private final Clock clock;

  public ReminderDates(
      Transactions transactions,
      ReminderPlans plans,
      RequestLinks visits,
      UploadLinks links,
      RequestLifecycle lifecycle,
      Clock clock) {
    this.transactions = transactions;
    this.plans = plans;
    this.visits = visits;
    this.links = links;
    this.lifecycle = lifecycle;
    this.clock = clock;
  }

  /**
   * What Staff want.
   *
   * @param until as it was typed, or null
   * @param reason as above
   * @param shown the day of the pause on the page, or null when it showed none
   * @param extendTo the last day of the longer link that the person said yes to, or null
   */
  public record Wish(String until, String reason, LocalDate shown, LocalDate extendTo) {

    /** Never the reason, because this can get into a log. */
    @Override
    public String toString() {
      return "Wish " + shown;
    }
  }

  /** Starts a pause or changes it. The same again is done already, and extends nothing twice. */
  public PauseResult pause(PracticeScope scope, SignedIn who, UUID request, Wish wish) {
    var cleaned = TypedName.clean(wish.reason());
    if (cleaned.codePointCount(0, cleaned.length()) > LONGEST_REASON) {
      return new PauseResult.TooLong();
    }
    var reason = cleaned.isEmpty() ? null : cleaned;
    var until = TypedDay.of(wish.until());
    return run(
        scope,
        connection ->
            hold(connection, who, request)
                ? pause(connection, who, request, wish, until, reason)
                : new PauseResult.NotFound());
  }

  private PauseResult pause(
      Connection connection, SignedIn who, UUID request, Wish wish, TypedDay typed, String reason)
      throws SQLException {
    var status = RequestRows.statusOf(connection, request);
    if (status != null && status.isFinished()) {
      return new PauseResult.Ended();
    }
    var found = plans.of(connection, request);
    if (found.isEmpty() || found.get().isAboutToLeave()) {
      return new PauseResult.ChangedMeanwhile();
    }
    var plan = found.get();
    var before = plan.shown().pausedUntil();
    var until = typed.day();
    if (until != null
        && until.equals(before)
        && Objects.equals(
            reason,
            RequestRows.pauseOf(connection, request, plan.at())
                .map(RequestRows.Pause::reason)
                .orElse(null))) {
      // Again, because the answer was lost, or a colleague did it.
      return new PauseResult.Done();
    }
    if (!Objects.equals(before, wish.shown())) {
      return new PauseResult.ChangedMeanwhile();
    }
    if (plans.isLinkOver(connection, plan)) {
      return new PauseResult.LinkEnded();
    }
    var possible = plans.endsForPause(connection, plan);
    if (possible.isEmpty()) {
      return new PauseResult.ChangedMeanwhile();
    }
    var ends = possible.get();
    var wrong = typed.wrongWithin(plan.firstDay(), ends.latestForPause());
    if (wrong != null) {
      return new PauseResult.DayWrong(wrong, plan.firstDay(), ends.latestForPause());
    }
    var wait = waitUntil(connection, request, HistoryEvent.REMINDERS_PAUSED);
    if (wait.isPresent()) {
      return new PauseResult.Limit(wait.get());
    }
    var isTooShort = !ends.fits(until);
    var newEnd = ends.lastDayAfter(until);
    if (isTooShort && !newEnd.equals(wish.extendTo())) {
      var latest = ends.latestWithoutExtending();
      return new PauseResult.LinkTooShort(
          ends.lastDay(), newEnd, latest.isBefore(plan.firstDay()) ? null : latest);
    }
    var actor = Actor.person(who.person());
    var startsAgain = isTooShort && ReminderPlans.canStartAgain(connection, request, plan, ends);
    if (plan.missedOn() != null) {
      // Otherwise a longer link would bring a reminder for a day that is over.
      lifecycle.dropChosen(connection, request, plan);
    }
    lifecycle.pause(connection, actor, request, before, until, reason, startsAgain);
    if (isTooShort) {
      PracticeLock.check(connection, clock, who, Action.EXTEND_LINK);
      lifecycle.extendLink(
          connection, actor, plan.link(), ends, ends.endOf(newEnd), ends.times().zone());
    }
    return new PauseResult.Done();
  }

  /**
   * Before its day. It always works, whatever the status is and however often somebody paused. One
   * that is over is only removed.
   *
   * @param shown as above, so that nobody ends another pause than the one on the page
   */
  public PauseResult end(PracticeScope scope, SignedIn who, UUID request, LocalDate shown) {
    return run(
        scope,
        connection -> {
          if (!hold(connection, who, request)) {
            return new PauseResult.NotFound();
          }
          var stored = RequestRows.pauseOf(connection, request, clock.instant());
          if (stored.isEmpty()) {
            return new PauseResult.Done();
          }
          var before = stored.get();
          if (!before.isAhead()) {
            lifecycle.forgetPause(connection, request);
            return new PauseResult.Done();
          }
          if (!before.until().equals(shown)) {
            return new PauseResult.ChangedMeanwhile();
          }
          lifecycle.endPause(connection, Actor.person(who.person()), request, before.until());
          return new PauseResult.Done();
        });
  }

  /** Whether there is such a Request. Then everything is held that a person changes here. */
  private boolean hold(Connection connection, SignedIn who, UUID request) throws SQLException {
    PracticeLock.hold(connection, clock, who, Action.PAUSE_REMINDERS);
    if (!holdRest(connection, request)) {
      return false;
    }
    // The time of the session can have ended in the wait.
    PracticeLock.check(connection, clock, who, Action.PAUSE_REMINDERS);
    return true;
  }

  /** The same for whoever holds the practice already. */
  boolean holdRest(Connection connection, UUID request) throws SQLException {
    var pack = RequestRows.packOf(connection, request);
    if (pack.isEmpty()) {
      return false;
    }
    PackRows.hold(connection, pack.get());
    holdRequest(connection, request);
    var link = links.current(connection, request);
    if (link.isPresent()) {
      links.hold(connection, link.get().id());
    }
    return true;
  }

  /**
   * The Old Practice chooses the day of one reminder, or another day instead. It counts once,
   * however often it comes and from how many windows.
   *
   * @param visiting the token of the browser for this link
   * @param typed the day, or null
   */
  public ChosenDayResult choose(OpenVisit visit, String visiting, String typed) {
    var wanted = TypedDay.of(typed);
    return run(
        visit.scope(),
        connection -> {
          PracticeLock.hold(connection);
          var link = links.find(connection, visit.caller().grant());
          if (link.isPresent()) {
            PackRows.hold(
                connection, RequestRows.packOf(connection, link.get().subject()).orElseThrow());
            holdRequest(connection, link.get().subject());
          }
          var held = visits.held(connection, visit, visiting, Action.CHOOSE_REMINDER);
          return held.isEmpty()
              ? new ChosenDayResult.NotOpen()
              : choose(connection, held.get().request(), wanted);
        });
  }

  private ChosenDayResult choose(Connection connection, UUID request, TypedDay typed)
      throws SQLException {
    var possible = plans.choice(connection, request);
    if (possible.isEmpty()) {
      return new ChosenDayResult.ChangedMeanwhile();
    }
    var choice = possible.get();
    var day = typed.day();
    if (day != null && day.equals(choice.chosen())) {
      return new ChosenDayResult.Done(choice);
    }
    var wrong = typed.wrongWithin(choice.first(), choice.last());
    if (wrong != null) {
      return new ChosenDayResult.DayWrong(wrong, choice.first(), choice.last());
    }
    var wait = waitUntil(connection, request, HistoryEvent.REMINDER_CHOSEN);
    if (wait.isPresent()) {
      return new ChosenDayResult.Limit(wait.get());
    }
    lifecycle.chooseReminder(connection, request, choice.chosen(), day);
    // From the same moment as the check, so midnight never comes between the two.
    return new ChosenDayResult.Done(choice.with(day));
  }

  /** Each side has its own kind, so neither can use up what the other may do. */
  private Optional<Instant> waitUntil(Connection connection, UUID request, HistoryEvent event)
      throws SQLException {
    var most = SettingValues.count(connection, Setting.DATE_CHANGES_PER_DAY);
    return History.nthLast(connection, request, List.of(event), most)
        .map(last -> last.plus(DAY))
        .filter(next -> clock.instant().isBefore(next));
  }

  private static void holdRequest(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            "SELECT 1 FROM transfers.request WHERE id = ? FOR NO KEY UPDATE")) {
      question.setObject(1, request);
      question.execute();
    }
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
