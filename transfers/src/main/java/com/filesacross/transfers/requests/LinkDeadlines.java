package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.email.Field;
import com.filesacross.core.email.Letter;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.Template;
import com.filesacross.core.email.Wordings;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.identity.Identities;
import com.filesacross.core.jobs.TimedWork;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.Addresses;
import com.filesacross.transfers.directory.SendingAddress;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * Tells the practice before the time of an Upload Link is over, and closes its Request afterwards
 * (AD-10). As {@link Deadlines} does for what wasn't signed or sent: about once an hour, each
 * Request in a transaction of its own, which asks everything again under the locks.
 *
 * <p>The clock ends the link, and never this job. However late it is, the link has done nothing
 * since but let whoever had begun finish, and as long as that lasts, the Request stays open: see
 * {@link Finishing}. While a practice is suspended, nothing happens here, and the end moves by that
 * time, as it does for a hold.
 */
@ApplicationScoped
public class LinkDeadlines implements TimedWork {

  private static final Logger LOG = Logger.getLogger(LinkDeadlines.class);

  private static final String WHAT = "The time of a link";

  /** Those whose link can expire, and can be given more time. */
  static final Set<Status> CAN_EXPIRE =
      EnumSet.of(Status.SENT, Status.OPENED, Status.CANNOT_UPLOAD);

  /** SQL: the same for the Request "r". */
  static final String CAN_EXPIRE_SQL =
      CAN_EXPIRE.stream()
          .map(status -> "'" + status + "'")
          .collect(Collectors.joining(", ", "r.status IN (", ")"));

  /**
   * SQL: {@link #halfway} is over, for the Request "r" with the newest link "g" and its real end.
   * In seconds, because a day isn't always as long as another one.
   */
  static final String IS_HALFWAY_SQL =
      """
      2 * extract(epoch FROM moment) >= extract(epoch FROM greatest(g.made_at, r.link_end_set_at))
        + extract(epoch FROM e.real_end)\
      """;

  /** Between two emails about the same end, when the first one never went out. */
  private static final Duration NEXT_WARNING = Duration.ofDays(1);

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final UploadLinks links;
  private final ReminderPlans plans;
  private final Outbox outbox;
  private final DraftEnd drafts;
  private final Gate gate;
  private final Clock clock;

  public LinkDeadlines(
      Transactions transactions,
      RequestLifecycle lifecycle,
      UploadLinks links,
      ReminderPlans plans,
      Outbox outbox,
      DraftEnd drafts,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.links = links;
    this.plans = plans;
    this.outbox = outbox;
    this.drafts = drafts;
    this.gate = gate;
    this.clock = clock;
  }

  @Override
  public void run(PracticeScope practice, Instant end) {
    endAdding(practice, end);
    forgetNames(practice, end);
    for (var request : transactions.run(practice, this::candidates)) {
      if (!clock.instant().isBefore(end)) {
        return;
      }
      try {
        // Many of them only wait for their last day, and then nobody waits for this.
        if (LimitedTime.run(
            transactions, practice, WHAT, connection -> isAnythingDue(connection, request))) {
          LimitedTime.run(
              transactions,
              practice,
              WHAT,
              connection -> {
                act(connection, request);
                return null;
              });
        }
      } catch (RuntimeException e) {
        // The others don't wait for it, and it is due again in the next run.
        LOG.errorf(
            "The warning about the link of Request %s, or its end, failed: %s",
            request, ErrorSummary.of(e));
      }
    }
  }

  /**
   * Nobody can see any more why files weren't accepted once the time of the link is over and nobody
   * finishes. So their names go, also while the practice is suspended and its Requests stay open.
   */
  private void forgetNames(PracticeScope practice, Instant end) {
    for (var request : transactions.run(practice, this::withNames)) {
      if (!clock.instant().isBefore(end)) {
        return;
      }
      try {
        LimitedTime.run(
            transactions,
            practice,
            WHAT,
            connection -> {
              PracticeLock.hold(connection);
              var pack = RequestRows.packOf(connection, request);
              if (pack.isPresent()) {
                PackRows.hold(connection, pack.get());
                drafts.forgetIfOver(connection, request);
              }
              return null;
            });
      } catch (RuntimeException e) {
        // As below.
        LOG.errorf(
            "The names of files of Request %s couldn't be forgotten: %s",
            request, ErrorSummary.of(e));
      }
    }
  }

  /**
   * The time to add a missing file is over, or its link never opens again. Nobody could use it from
   * that moment on. This only cleans up, also while the practice is suspended. What was sent before
   * that goes on: {@link DeliveryWork} ends it when it can't arrive.
   */
  private void endAdding(PracticeScope practice, Instant end) {
    for (var request : transactions.run(practice, this::withTimeToAdd)) {
      if (!clock.instant().isBefore(end)) {
        return;
      }
      try {
        LimitedTime.run(
            transactions,
            practice,
            WHAT,
            connection -> {
              endAddingIfOver(connection, request);
              return null;
            });
      } catch (RuntimeException e) {
        // As below.
        LOG.errorf(
            "The time to add a missing file to Request %s couldn't be ended: %s",
            request, ErrorSummary.of(e));
      }
    }
  }

  private List<UUID> withTimeToAdd(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.REMOVE_UNSENT_UPLOADS) != Decision.ALLOWED) {
      return List.of();
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.id FROM core.access_grant g JOIN transfers.request r ON r.id = g.subject_id
            WHERE g.ended_at IS NULL AND g.adding_from IS NOT NULL ORDER BY r.id\
            """)) {
      return idsOf(question);
    }
  }

  private void endAddingIfOver(Connection connection, UUID request) throws SQLException {
    if (!isAddingOver(connection, request)) {
      return;
    }
    PracticeLock.hold(connection);
    // So nobody begins a hold that would have moved the end, and isn't seen here yet.
    Addresses.hold(connection, RequestRows.entryOf(connection, request).orElseThrow());
    PackRows.hold(connection, RequestRows.packOf(connection, request).orElseThrow());
    RequestLifecycle.hold(connection, request);
    if (isAddingOver(connection, request)) {
      lifecycle.endAdding(connection, Actor.JOB, request, false);
    }
  }

  /** One that never opens again is over at once. Only the time waits for what was sent before. */
  private boolean isAddingOver(Connection connection, UUID request) throws SQLException {
    var link = links.current(connection, request).filter(Link::isForAdding);
    return link.isPresent()
        && (LinkConditions.of(connection, gate, link.get(), clock.instant()).state().isOver()
            || link.get().isTimeOver()
                && FilesStage.of(connection, request) != FilesStage.CHECKING);
  }

  private List<UUID> withNames(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.REMOVE_UNSENT_UPLOADS) != Decision.ALLOWED) {
      return List.of();
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.id FROM transfers.request r
            WHERE %s AND EXISTS (SELECT FROM transfers.delivery v
                JOIN core.refused_file n ON n.subject_id = v.id WHERE v.request_id = r.id)
              AND (SELECT g.expires_at FROM core.access_grant g
                WHERE g.subject_id = r.id AND g.purpose = 'UPLOAD'
                ORDER BY g.made_at DESC, g.ended_at DESC NULLS FIRST LIMIT 1) <= ?
            ORDER BY r.id\
            """
                .formatted(CAN_EXPIRE_SQL))) {
      question.setObject(1, clock.instant().atOffset(ZoneOffset.UTC));
      return idsOf(question);
    }
  }

  private static List<UUID> idsOf(PreparedStatement question) throws SQLException {
    try (var answer = question.executeQuery()) {
      var found = new ArrayList<UUID>();
      while (answer.next()) {
        found.add(answer.getObject(1, UUID.class));
      }
      return found;
    }
  }

  private boolean isAllowed(Connection connection) throws SQLException {
    var worker = new Caller.Worker(PracticeStates.current(connection));
    return gate.decide(worker, Action.END_OVERDUE_REQUESTS) == Decision.ALLOWED;
  }

  /**
   * The soonest first. What is added for a suspension or a hold only makes an end later, so each
   * one that matters has a stored end before this moment. The newest link counts and not one that
   * still works: after its address was replaced, a Request has none, and ends on the same day.
   */
  private List<UUID> candidates(Connection connection) throws SQLException {
    if (!isAllowed(connection)) {
      return List.of();
    }
    try (var question =
        connection.prepareStatement(
            """
            SELECT r.id FROM transfers.request r
              CROSS JOIN LATERAL (SELECT g.expires_at FROM core.access_grant g
                WHERE g.subject_id = r.id AND g.purpose = 'UPLOAD'
                ORDER BY g.made_at DESC, g.ended_at DESC NULLS FIRST LIMIT 1) newest
            WHERE %s AND r.sending_at IS NULL AND newest.expires_at <= ?
            ORDER BY newest.expires_at, r.id\
            """
                .formatted(CAN_EXPIRE_SQL))) {
      question.setObject(1, warnedUntil(connection, clock.instant()).atOffset(ZoneOffset.UTC));
      return idsOf(question);
    }
  }

  /** The practice is told of every link that ends until this moment. */
  static Instant warnedUntil(Connection connection, Instant now) throws SQLException {
    return TimeZones.after(
        connection, now, SettingValues.period(connection, Setting.UPLOAD_LINK_WARNING));
  }

  /**
   * @param warnedAt when it was warned about last, or null
   * @param warnedFor about which end, as it was stored, or null
   * @param setAt when a person last gave a link more time, or null
   */
  private record Open(
      Status status,
      boolean isAboutToLeave,
      String reference,
      UUID entry,
      UUID mark,
      Instant warnedAt,
      Instant warnedFor,
      Instant setAt) {}

  private enum Due {
    NOTHING,
    WARNING,
    END
  }

  private boolean isAnythingDue(Connection connection, UUID request) throws SQLException {
    var open = read(connection, request, false);
    var link = links.newest(connection, request);
    return open.isPresent()
        && link.isPresent()
        && dueOf(connection, request, open.get(), link.get()) != Due.NOTHING;
  }

  private void act(Connection connection, UUID request) throws SQLException {
    PracticeLock.hold(connection);
    var entry = RequestRows.entryOf(connection, request);
    if (entry.isEmpty() || !isAllowed(connection)) {
      return;
    }
    // So nobody begins a hold that would have moved the end, and isn't seen here yet.
    Addresses.hold(connection, entry.get());
    PackRows.hold(connection, RequestRows.packOf(connection, request).orElseThrow());
    var open = read(connection, request, true).orElseThrow();
    var newest = links.newest(connection, request);
    if (newest.isEmpty()) {
      return;
    }
    var link = links.hold(connection, newest.get().id()).orElseThrow();
    switch (dueOf(connection, request, open, link)) {
      case NOTHING -> {}
      case WARNING -> warn(connection, request, open, link);
      case END -> {
        noteMissedDay(connection, request);
        lifecycle.change(connection, Actor.JOB, request, Status.CLOSED, ClosedReason.EXPIRED);
      }
    }
  }

  /**
   * The end of the Request removes the day that the Old Practice chose. If its reminder never left,
   * the History says so first, as {@link PastDays} does. Which of the two comes first in a clean-up
   * is open.
   */
  private void noteMissedDay(Connection connection, UUID request) throws SQLException {
    var plan = plans.of(connection, request);
    if (plan.isPresent() && plan.get().missedOn() != null) {
      lifecycle.dropChosen(connection, request, plan.get());
    }
  }

  private Due dueOf(Connection connection, UUID request, Open open, Link link) throws SQLException {
    // One that is about to be sent again gets a new link, or is looked at in the next run.
    if (!CAN_EXPIRE.contains(open.status()) || open.isAboutToLeave()) {
      return Due.NOTHING;
    }
    var now = clock.instant();
    if (link.isTimeOver()) {
      return Finishing.is(connection, request, open.status(), link, now) ? Due.NOTHING : Due.END;
    }
    return isWarningDue(connection, request, open, link, now)
            && !isOnHold(connection, open, now)
            && Identities.inboxForNotices(connection).isPresent()
        ? Due.WARNING
        : Due.NOTHING;
  }

  /**
   * Once for each end that is stored, or again after a day when the email never went out. A hold
   * moves the real end and not the stored one, so it asks for no other email.
   */
  private boolean isWarningDue(
      Connection connection, UUID request, Open open, Link link, Instant now) throws SQLException {
    if (link.until().isAfter(warnedUntil(connection, now))
        || now.isBefore(halfway(link, open.setAt()))) {
      return false;
    }
    return !link.storedEnd().equals(open.warnedFor())
        || open.warnedAt() != null
            && !now.isBefore(open.warnedAt().plus(NEXT_WARNING))
            && Outbox.hasFailed(connection, Outbox.Subject.endingLink(request));
  }

  /**
   * With a warning time that is longer than half of its life, a link is warned about only then, and
   * not when it is sent (G-22). The life begins anew when a person gives it more time.
   */
  static Instant halfway(Link link, Instant setAt) {
    var start = setAt != null && setAt.isAfter(link.madeAt()) ? setAt : link.madeAt();
    return start.plus(Duration.between(start, link.until()).dividedBy(2));
  }

  /** Then its day still moves. Also when it is locked. */
  private static boolean isOnHold(Connection connection, Open open, Instant now)
      throws SQLException {
    var current = Addresses.now(connection, open.entry(), now);
    return current.mark() != null
        && current.mark().equals(open.mark())
        && (current.address() == SendingAddress.None.POSSIBLE_DUPLICATE
            || current.address() == SendingAddress.None.CHANGE_PROPOSED);
  }

  /** It names the Request, and neither the Patient nor the Old Practice. */
  private void warn(Connection connection, UUID request, Open open, Link link) throws SQLException {
    var day = dayOf(link.until(), TimeZones.zone(connection));
    var subject = Outbox.Subject.endingLink(request);
    lifecycle.noteLinkWarned(connection, request, link.storedEnd(), day);
    Outbox.remove(connection, subject);
    outbox.addWithoutAddress(
        connection,
        subject,
        Wordings.letter(
            connection,
            Template.LINK_ENDS_SOON,
            Map.of(Field.REFERENCE, open.reference(), Field.DATE, Letter.date(day))),
        link.until());
  }

  private static LocalDate dayOf(Instant moment, ZoneId zone) {
    return LocalDate.ofInstant(moment, zone);
  }

  private static Optional<Open> read(Connection connection, UUID request, boolean isHeld)
      throws SQLException {
    try (var question =
        connection.prepareStatement(
            """
            SELECT status, sending_at IS NOT NULL, reference, entry_id, sent_mark, link_warned_at,
              link_warned_for, link_end_set_at
            FROM transfers.request WHERE id = ?\
            """
                + (isHeld ? " FOR NO KEY UPDATE" : ""))) {
      question.setObject(1, request);
      try (var answer = question.executeQuery()) {
        return answer.next()
            ? Optional.of(
                new Open(
                    Known.of(Status.class, answer.getString(1)),
                    answer.getBoolean(2),
                    answer.getString(3),
                    answer.getObject(4, UUID.class),
                    answer.getObject(5, UUID.class),
                    moment(answer.getObject(6, OffsetDateTime.class)),
                    moment(answer.getObject(7, OffsetDateTime.class)),
                    moment(answer.getObject(8, OffsetDateTime.class))))
            : Optional.empty();
      }
    }
  }

  private static Instant moment(OffsetDateTime stored) {
    return stored == null ? null : stored.toInstant();
  }
}
