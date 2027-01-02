package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The one answer to when the next reminder of a Request is due, or why none comes, for the job and
 * for the page. It is worked out each time from what is stored and from the settings of now, so a
 * new value of a setting counts at once. It writes nothing.
 *
 * <p>A pause and a day that the Old Practice chose are weighed only here. That day goes before
 * everything that the practice wants: the number, and a pause. Until it has come, no other reminder
 * is due and none have run out. It brings that one reminder also after the usual ones have run out,
 * and they stay so. Once the link ends too soon for it, or can't be used again, the day is missed
 * and counts for nothing. A pause moves the usual ones later, and never sooner.
 */
@ApplicationScoped
public class ReminderPlans {

  private final UploadLinks links;
  private final Gate gate;
  private final Clock clock;

  public ReminderPlans(UploadLinks links, Gate gate, Clock clock) {
    this.links = links;
    this.gate = gate;
    this.clock = clock;
  }

  /** What stands in the Request and in its entry of the Directory. */
  private record Asked(
      Status status,
      Instant from,
      Instant ranOutAt,
      boolean isAboutToLeave,
      AustralianState state,
      UUID mark,
      String address,
      boolean isUrgent,
      String reference,
      LocalDate pausedUntil,
      LocalDate askedOn) {}

  /**
   * The reminders with one link.
   *
   * @param made without those that never left, and without what the Old Practice asked for
   * @param lastMade also of one that it asked for, and so are the next three
   * @param isWaiting whether one is about to leave
   * @param lastDay also of one that never left
   * @param sent of those that were made, without one that still waits
   * @param isFirstWaiting whether the email that brings the Request hasn't left yet
   */
  private record Made(
      int made,
      int sent,
      Instant lastMade,
      Instant lastSent,
      boolean isWaiting,
      LocalDate lastDay,
      boolean isFirstWaiting) {}

  /**
   * What is the same for every Request of a practice. Whoever works through many of them reads it
   * once, while the practice is held.
   *
   * @param hour when a morning begins
   * @param most how many reminders with one link
   * @param days between two of them
   */
  record Shared(LinkConditions.Asking asking, int hour, int most, int days) {
    static Shared of(Connection connection) throws SQLException {
      return new Shared(
          LinkConditions.Asking.of(connection),
          SettingValues.count(connection, Setting.REMINDER_HOUR),
          SettingValues.count(connection, Setting.REMINDERS),
          SettingValues.period(connection, Setting.REMINDER_INTERVAL).getDays());
    }
  }

  /**
   * Nothing when the Old Practice can't be reminded in this status, or there is no such Request.
   */
  Optional<ReminderPlan> of(Connection connection, UUID request) throws SQLException {
    return of(connection, request, Shared.of(connection));
  }

  Optional<ReminderPlan> of(Connection connection, UUID request, Shared shared)
      throws SQLException {
    var found = asked(connection, request);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    var asked = found.get();
    var now = clock.instant();
    var times = ReminderTimes.in(asked.state(), shared.hour());
    var most = shared.most();
    var link = links.current(connection, request).orElse(null);
    var made = made(connection, request, link == null ? null : link.id());
    var from =
        made.lastMade() != null && made.lastMade().isAfter(asked.from())
            ? made.lastMade()
            : asked.from();
    var days = shared.days();
    var usualEnd = withStops(connection, from, times.end(from, days), now, asked.mark());
    var state = stateOf(connection, shared.asking(), link, now);
    var isMissed =
        asked.askedOn() != null
            && isMissed(
                state,
                link,
                times,
                times.next(times.morningOf(asked.askedOn()), now, made.lastDay()));
    var askedOn = isMissed ? null : asked.askedOn();
    var isAsked = askedOn != null;
    // Nothing else can come either then. An address that was replaced says that by itself.
    var hasRunOut =
        asked.ranOutAt() != null
            || isMissed && state != NoReminder.ADDRESS && (most > 0 || !now.isBefore(usualEnd));
    var end = isAsked ? times.morningOf(askedOn) : afterPause(usualEnd, asked, times);
    var next = times.next(end, now, made.lastDay());
    var isKeyMissing = false;
    var why = state;
    if (hasRunOut && !isAsked && !made.isWaiting()) {
      var isNoneSent = made.made() == 0 && (link == null || !times.fits(link.until(), next));
      why = ranOut(most, isNoneSent && wasAskedInVain(connection, request, asked.from()));
    }
    if (why == null) {
      if (made.isWaiting()) {
        why = NoReminder.LEAVING;
      } else if (most == 0 && !isAsked) {
        why = NoReminder.NONE_WANTED;
      } else if (made.made() >= most && !isAsked || !times.fits(link.until(), next)) {
        why = NoReminder.LAST_SENT;
      } else if (!links.canMake(connection, link.id())) {
        isKeyMissing = true;
        why = NoReminder.NOT_POSSIBLE;
      }
    }
    return Optional.of(
        new ReminderPlan(
            made.made(),
            new OpenedRequest.Reminders(
                made.sent(),
                most,
                made.lastSent(),
                why == null || why == NoReminder.LAST_SENT ? next : null,
                why,
                isAhead(asked.pausedUntil(), times.dayOf(now)) ? asked.pausedUntil() : null,
                null,
                askedOn,
                null,
                null,
                state == null,
                null),
            end,
            isAsked ? null : usualEnd,
            days,
            !made.isFirstWaiting()
                && !asked.isAboutToLeave()
                && times.isNow(end, now, made.lastDay()),
            link,
            isKeyMissing,
            asked.address(),
            asked.isUrgent(),
            asked.status() == Status.OPENED,
            asked.reference(),
            times,
            now,
            askedOn,
            isMissed ? asked.askedOn() : null,
            hasRunOut,
            state == null,
            asked.isAboutToLeave()));
  }

  /**
   * Whether the reminder that the Old Practice asked for can't come any more. A hold or a
   * suspension adds its time to the link, so until its end nobody knows.
   *
   * @param state of the link, null while it works
   * @param next the first day on which that reminder could come
   */
  private static boolean isMissed(
      NoReminder state, Link link, ReminderTimes times, LocalDate next) {
    if (state == NoReminder.ON_HOLD || state == NoReminder.SUSPENDED) {
      return false;
    }
    return state == NoReminder.ADDRESS
        || state == NoReminder.LINK_OVER
        || !times.fits(link.until(), next);
  }

  /** Where only the one failed that the Old Practice asked for, nobody hears that they ran out. */
  private static NoReminder ranOut(int most, boolean isOnlyAskedOne) {
    if (most == 0) {
      return NoReminder.TIME_OVER;
    }
    return isOnlyAskedOne ? NoReminder.NOT_POSSIBLE : NoReminder.RAN_OUT;
  }

  /** Whether the Old Practice chose a day, and the History hasn't said since that they ran out. */
  private static boolean wasAskedInVain(Connection connection, UUID request, Instant from)
      throws SQLException {
    var chosen = History.nthLast(connection, request, List.of(HistoryEvent.REMINDER_CHOSEN), 1);
    if (chosen.isEmpty() || chosen.get().isBefore(from)) {
      return false;
    }
    return History.nthLast(connection, request, List.of(HistoryEvent.REMINDERS_RAN_OUT), 1)
        .filter(ranOut -> !ranOut.isBefore(chosen.get()))
        .isEmpty();
  }

  private static Instant afterPause(Instant usual, Asked asked, ReminderTimes times) {
    if (asked.pausedUntil() == null) {
      return usual;
    }
    var pause = times.morningOf(asked.pausedUntil());
    return pause.isAfter(usual) ? pause : usual;
  }

  /** Whether a pause until this day still lasts. */
  static boolean isAhead(LocalDate pausedUntil, LocalDate today) {
    return pausedUntil != null && pausedUntil.isAfter(today);
  }

  /**
   * For the page of the practice: with why somebody paused, and until when somebody can. While the
   * Old Practice has nothing to do, it is there only for a pause that goes on afterwards.
   */
  Optional<OpenedRequest.Reminders> shown(Connection connection, UUID request) throws SQLException {
    var found = of(connection, request);
    if (found.isEmpty()) {
      return onlyPause(connection, request);
    }
    var plan = found.get();
    var ends = endsForPause(connection, plan);
    var shown = plan.shown();
    return Optional.of(
        new OpenedRequest.Reminders(
            shown.sent(),
            shown.most(),
            shown.lastAt(),
            shown.nextOn(),
            shown.why(),
            shown.pausedUntil(),
            shown.pausedUntil() == null
                ? null
                : RequestRows.pauseOf(connection, request, plan.at())
                    .map(RequestRows.Pause::reason)
                    .orElse(null),
            shown.askedOn(),
            ends.isEmpty() ? null : plan.firstDay(),
            ends.map(LinkEnds::latestForPause).orElse(null),
            shown.linkWorks(),
            canGoOn(connection, request, plan, ends.orElse(null))));
  }

  private Optional<OpenedRequest.Reminders> onlyPause(Connection connection, UUID request)
      throws SQLException {
    var now = clock.instant();
    var pause = RequestRows.pauseOf(connection, request, now).filter(RequestRows.Pause::isAhead);
    var link = links.current(connection, request);
    if (pause.isEmpty() || link.isEmpty()) {
      return Optional.empty();
    }
    var made = made(connection, request, link.get().id());
    return Optional.of(
        new OpenedRequest.Reminders(
            made.sent(),
            SettingValues.count(connection, Setting.REMINDERS),
            made.lastSent(),
            null,
            null,
            pause.get().until(),
            pause.get().reason(),
            null,
            null,
            null,
            stateOf(connection, LinkConditions.Asking.of(connection), link.get(), now) == null,
            null));
  }

  /**
   * Whether usual reminders follow after a pause.
   *
   * @param ends or null when no pause is possible
   */
  private static boolean canGoOn(
      Connection connection, UUID request, ReminderPlan plan, LinkEnds ends) throws SQLException {
    if (ends == null || plan.made() >= plan.shown().most()) {
      return false;
    }
    return !plan.hasRunOut() && plan.shown().why() != NoReminder.LAST_SENT
        || canStartAgain(connection, request, plan, ends);
  }

  /**
   * Whether a longer link brings the usual reminders back: some of them are left, and none of them
   * fitted the link. Those whose time was over while the practice sent none never come back, as the
   * settings say.
   */
  static boolean canStartAgain(
      Connection connection, UUID request, ReminderPlan plan, LinkEnds ends) throws SQLException {
    return plan.made() < plan.shown().most()
        && ends.latestWithoutExtending().isBefore(plan.firstDay())
        && !wasTimeOver(connection, request);
  }

  /** Whether that was so the last time that they were over. Only the History knows. */
  private static boolean wasTimeOver(Connection connection, UUID request) throws SQLException {
    var timeOver = History.nthLast(connection, request, List.of(HistoryEvent.ANSWER_TIME_OVER), 1);
    return timeOver.isPresent()
        && asked(connection, request)
            .map(Asked::ranOutAt)
            .filter(ranOut -> !timeOver.get().isBefore(ranOut))
            .isPresent();
  }

  /**
   * How long the link works, when a pause is possible at all: the link can still be used, now or
   * later, no other sending is about to end it, and there is a day.
   */
  Optional<LinkEnds> endsForPause(Connection connection, ReminderPlan plan) throws SQLException {
    if (plan.isAboutToLeave() || isLinkOver(connection, plan)) {
      return Optional.empty();
    }
    var ends = LinkEnds.of(connection, plan.link(), plan.times());
    return ends.latestForPause().isBefore(plan.firstDay()) ? Optional.empty() : Optional.of(ends);
  }

  /** One that is locked or on hold can work again. One that is only being finished can't. */
  boolean isLinkOver(Connection connection, ReminderPlan plan) throws SQLException {
    return plan.link() == null
        || plan.link().isOver()
        || LinkConditions.of(connection, gate, plan.link(), plan.at()).state().isOver();
  }

  /**
   * What the Old Practice can choose, and what it chose. Nothing when it can't: not at Opened, or
   * no reminder could come. The link works, which whoever asks has found out.
   */
  Optional<ReminderChoice> choice(Connection connection, UUID request) throws SQLException {
    var found = of(connection, request);
    if (found.isEmpty()
        || !canChooseDay(connection, found.get())
        || found.get().link().isOver()
        || !links.canMake(connection, found.get().link().id())) {
      return Optional.empty();
    }
    var plan = found.get();
    // Only one that still comes. It does so also when a usual one is leaving at this moment.
    var isComing = plan.askedOn() != null;
    return Optional.of(
        new ReminderChoice(
            plan.firstDay(),
            lastToChoose(connection, plan),
            isComing ? plan.askedOn() : null,
            isComing
                ? Objects.requireNonNullElseGet(
                    plan.shown().nextOn(), () -> ReminderTimes.weekdayFrom(plan.askedOn()))
                : null));
  }

  /** Whether the words "Remind me on" stand on its page, but for a key that is missing. */
  static boolean canChooseDay(Connection connection, ReminderPlan plan) throws SQLException {
    return plan.wasOpened()
        && plan.link() != null
        && !plan.isAboutToLeave()
        && !lastToChoose(connection, plan).isBefore(plan.firstDay());
  }

  private static LocalDate lastToChoose(Connection connection, ReminderPlan plan)
      throws SQLException {
    var byLink = LinkEnds.of(connection, plan.link(), plan.times()).latestWithoutExtending();
    var bySetting =
        plan.today()
            .plusDays(SettingValues.period(connection, Setting.LATEST_CHOSEN_REMINDER).getDays());
    return byLink.isBefore(bySetting) ? byLink : bySetting;
  }

  /** Null while the link works. */
  private NoReminder stateOf(
      Connection connection, LinkConditions.Asking asking, Link link, Instant now)
      throws SQLException {
    if (link == null) {
      // In these statuses, only an address that was replaced ends it.
      return NoReminder.ADDRESS;
    }
    var conditions = LinkConditions.of(connection, gate, asking, link, now);
    return switch (conditions.state()) {
      case WORKS -> null;
      case LOCKED -> NoReminder.LOCKED;
      // Only then it names nobody.
      case ON_HOLD -> conditions.practice() == null ? NoReminder.SUSPENDED : NoReminder.ON_HOLD;
      // The last one is only for a missing file, of which no reminder says anything.
      case EXPIRED, FINISHING, ADDING -> NoReminder.LINK_OVER;
      // As above.
      case ENDED, STOPPED -> NoReminder.ADDRESS;
    };
  }

  private static Optional<Asked> asked(Connection connection, UUID request) throws SQLException {
    try (var question =
        connection.prepareStatement(
            // The release before wrote neither moment, and left old ones there when it sent it
            // again.
            """
            SELECT r.status, coalesce(greatest(r.remind_from, last.sent_at), r.status_since),
              CASE WHEN r.reminders_ran_out_at >= coalesce(last.sent_at, r.reminders_ran_out_at)
                THEN r.reminders_ran_out_at END,
              r.sending_at IS NOT NULL, e.state, r.sent_mark, r.sent_to,
              coalesce(r.sent_urgent, r.is_urgent), r.reference, r.paused_until, %s
            FROM transfers.request r JOIN transfers.directory_entry e ON e.id = r.entry_id
              CROSS JOIN LATERAL (SELECT max(s.sent_at) AS sent_at FROM transfers.request_sending s
                WHERE s.request_id = r.id) last
            WHERE r.id = ? AND r.status IN ('SENT', 'OPENED')\
            """
                .formatted(ReminderRows.STILL_ASKED_ON))) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Asked(
                    Status.valueOf(answer.getString(1)),
                    answer.getObject(2, OffsetDateTime.class).toInstant(),
                    momentOf(answer.getObject(3, OffsetDateTime.class)),
                    answer.getBoolean(4),
                    AustralianState.valueOf(answer.getString(5)),
                    answer.getObject(6, UUID.class),
                    answer.getString(7),
                    answer.getBoolean(8),
                    answer.getString(9),
                    answer.getObject(10, LocalDate.class),
                    answer.getObject(11, LocalDate.class)))
            : Optional.empty();
      }
    }
  }

  private static Made made(Connection connection, UUID request, UUID grant) throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT count(*) FILTER (WHERE counts AND NOT is_asked),
              count(*) FILTER (WHERE counts AND NOT is_asked AND NOT waits),
              max(made_at) FILTER (WHERE counts), max(made_at) FILTER (WHERE counts AND NOT waits),
              coalesce(bool_or(counts AND waits), false),
              (SELECT max(d.made_on) FROM transfers.request_reminder d WHERE d.request_id = ?),
              EXISTS (SELECT FROM core.email f
                WHERE f.grant_id = ? AND f.template = 'REQUEST' AND f.state = 'WAITING')
            FROM (SELECT m.made_at, m.never_left_at IS NULL AS counts, m.asked_on IS NOT NULL AS is_asked,
                EXISTS (SELECT FROM core.email e
                WHERE e.about_id = m.id AND e.template = 'REQUEST_REMINDER' AND e.state = 'WAITING')
                AS waits
              FROM transfers.request_reminder m WHERE m.grant_id = ?) each_one\
            """)) {
      question.setObject(1, request);
      question.setObject(2, grant, java.sql.Types.OTHER);
      question.setObject(3, grant, java.sql.Types.OTHER);
      try (var answer = question.executeQuery()) {
        answer.next();
        return new Made(
            answer.getInt(1),
            answer.getInt(2),
            momentOf(answer.getObject(3, OffsetDateTime.class)),
            momentOf(answer.getObject(4, OffsetDateTime.class)),
            answer.getBoolean(5),
            answer.getObject(6, LocalDate.class),
            answer.getBoolean(7));
      }
    }
  }

  private static Instant momentOf(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }

  /** Later by the time that the practice was suspended or the address held up meanwhile. */
  private static Instant withStops(
      Connection connection, Instant from, Instant end, Instant now, UUID mark)
      throws SQLException {
    try (var question = connection.prepareStatement("SELECT core.end_with_stops(?, ?, ?, ?)")) {
      question.setObject(1, from.atOffset(ZoneOffset.UTC));
      question.setObject(2, end.atOffset(ZoneOffset.UTC));
      question.setObject(3, now.atOffset(ZoneOffset.UTC));
      question.setObject(4, mark, java.sql.Types.OTHER);
      try (var answer = question.executeQuery()) {
        answer.next();
        return answer.getObject(1, OffsetDateTime.class).toInstant();
      }
    }
  }
}
