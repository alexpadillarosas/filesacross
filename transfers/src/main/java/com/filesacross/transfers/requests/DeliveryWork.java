package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.UploadOwner;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.practices.PracticeStates;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.transfers.directory.Addresses;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.jboss.logging.Logger;

/**
 * Sees to it that no sent Delivery waits without an end (AD-7, AD-8): it asks the Old Practice
 * about files that weren't accepted and those that only a person can tell apart, says when the
 * checks take long, and makes it a draft again when it can't go on. What passed everything goes on
 * by itself: {@link ReleaseWork} releases it to the practice. When that can't be, because the
 * practice is suspended, the address on hold or the store away, it ends here when its oldest file
 * can't stay any longer.
 *
 * <p>Each Delivery has a transaction of its own that does one thing. Everything is written down
 * together, so a crash leaves nothing half done, and the next run finds the rest.
 */
@ApplicationScoped
public class DeliveryWork implements UploadOwner {

  private static final Logger LOG = Logger.getLogger(DeliveryWork.class);

  /** For the log. */
  private static final String WHAT = "A delivery of an old practice";

  /** The files stay so much longer than their Delivery, for when this work fails. */
  static final Duration NET = Duration.ofDays(1);

  /**
   * One that fails is due again with each run, which is every few seconds. The log says it once.
   */
  private static final Duration SAID_AGAIN = Duration.ofHours(1);

  /** Which practice it belongs to is the first thing to know about it. */
  private record Due(UUID delivery, UUID practice) {}

  private final Transactions transactions;
  private final RequestLifecycle lifecycle;
  private final IncomingFiles files;
  private final FileNotices notices;
  private final UploadLinks links;
  private final History history;
  private final Gate gate;
  private final Clock clock;

  /** When the log named each one that failed. Two runs can be at work at once. */
  private final Map<UUID, Instant> named = new ConcurrentHashMap<>();

  private volatile boolean stopping;

  public DeliveryWork(
      Transactions transactions,
      RequestLifecycle lifecycle,
      IncomingFiles files,
      FileNotices notices,
      UploadLinks links,
      History history,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.lifecycle = lifecycle;
    this.files = files;
    this.notices = notices;
    this.links = links;
    this.history = history;
    this.gate = gate;
    this.clock = clock;
  }

  /** The one under way is finished, and no other one begins. */
  public void stop() {
    stopping = true;
  }

  /** One that fails doesn't keep the others back, and is due again the next time. */
  public void runDue() {
    UUID last = null;
    for (var part = due(last); !part.isEmpty(); part = due(last)) {
      for (var one : part) {
        if (stopping) {
          return;
        }
        last = one.delivery();
        try {
          run(PracticeScope.of(one.practice()), connection -> look(connection, one.delivery()));
        } catch (RuntimeException e) {
          name(last, e);
        }
      }
    }
  }

  private void name(UUID delivery, RuntimeException why) {
    var now = clock.instant();
    // Those that work again, or are gone, aren't kept for ever.
    named.values().removeIf(at -> !now.isBefore(at.plus(SAID_AGAIN)));
    if (named.putIfAbsent(delivery, now) == null) {
      LOG.errorf("The delivery %s couldn't be looked at: %s", delivery, ErrorSummary.of(why));
    }
  }

  /**
   * After the server was away for days, an answer can still be allowed, or something else must be
   * said than that the files were given up. So each one is looked at before the net takes a file.
   */
  @Override
  public void beforeGivingUp() {
    runDue();
  }

  /** The net was faster all the same, because this work had failed. The next run says so. */
  @Override
  public void gaveUp(Connection connection, UUID delivery, int files) throws SQLException {
    DeliveryRows.addGivenUp(connection, delivery, files);
  }

  private List<Due> due(UUID after) {
    return run(
        PracticeScope.PLATFORM,
        connection -> {
          var now = clock.instant();
          try (var question =
              connection.prepareStatement(
                  """
                  SELECT found_id, found_practice_id
                  FROM transfers.find_due_deliveries(?, ?, ?, ?, ?, ?)\
                  """)) {
            question.setObject(1, now.atOffset(ZoneOffset.UTC));
            var place = 2;
            for (var setting :
                List.of(
                    Setting.LONGEST_CHECK,
                    Setting.CHECK_DELAY_TOLD,
                    Setting.QUESTION_EMAIL,
                    Setting.QUESTION_UNANSWERED)) {
              question.setObject(
                  place++,
                  now.minus(SettingValues.time(connection, setting)).atOffset(ZoneOffset.UTC));
            }
            question.setObject(place, after, Types.OTHER);
            try (var answer = question.executeQuery()) {
              var found = new ArrayList<Due>();
              while (answer.next()) {
                found.add(
                    new Due(answer.getObject(1, UUID.class), answer.getObject(2, UUID.class)));
              }
              return found;
            }
          }
        });
  }

  /** Nothing of what the search found counts here, because everything can have changed since. */
  private Void look(Connection connection, UUID delivery) throws SQLException {
    PracticeLock.hold(connection);
    var worker = new Caller.Worker(PracticeStates.current(connection));
    if (gate.decide(worker, Action.CHECK_UPLOADS) != Decision.ALLOWED) {
      throw new IllegalStateException("The gate refuses to go on with sent files");
    }
    var request = DeliveryRows.requestOf(connection, delivery).orElse(null);
    if (request == null) {
      return null;
    }
    Addresses.hold(connection, RequestRows.entryOf(connection, request).orElseThrow());
    PackRows.hold(connection, RequestRows.packOf(connection, request).orElseThrow());
    var sent =
        DeliveryRows.sent(connection, request)
            .filter(row -> row.id().equals(delivery))
            .orElse(null);
    if (sent == null || FilesStage.of(connection, request) != FilesStage.CHECKING) {
      return null;
    }
    // From here on, whatever a check says comes after this.
    IncomingFiles.hold(connection, delivery);
    noteRefused(connection, history, request, delivery);
    goOn(connection, request, sent);
    return null;
  }

  /**
   * What the History says about files that weren't accepted after they were sent. The Delivery
   * keeps the same, because its page for Staff goes on saying it whatever becomes of the draft.
   */
  static void noteRefused(Connection connection, History history, UUID request, UUID delivery)
      throws SQLException {
    for (var one : RefusedFiles.noteRefused(connection, delivery).entrySet()) {
      DeliveryRows.addRefused(connection, delivery, one.getKey(), one.getValue());
      history.record(
          connection,
          HistoryEvent.FILES_REFUSED,
          Actor.JOB,
          request,
          Detail.of(Detail.Name.FILES, one.getValue()),
          Detail.of(Detail.Name.REASON, one.getKey()));
    }
  }

  /** The first thing that is due, and nothing else. */
  private void goOn(Connection connection, UUID request, DeliveryRows.Row sent)
      throws SQLException {
    var now = clock.instant();
    var progress = DeliveryProgress.of(connection, request, sent, now);
    var why = progress.ending(now);
    if (why != null) {
      giveBack(connection, request, sent, why);
      return;
    }
    IncomingFiles.keepUntil(connection, sent.id(), progress.end().plus(NET));
    if (progress.files().checking() > 0
        && !sent.isDelayTold()
        && isOver(connection, Setting.CHECK_DELAY_TOLD, sent.sent().at(), now)) {
      DeliveryRows.noteDelayTold(connection, sent.id(), now);
      history.record(connection, HistoryEvent.CHECK_DELAYED, Actor.JOB, request);
      notices.tellDelay(connection, request, progress.hasQuestion());
      return;
    }
    var unasked = progress.hasQuestion() ? unasked(connection, sent) : null;
    if (unasked != null && isOver(connection, Setting.QUESTION_EMAIL, unasked, now)) {
      DeliveryRows.noteQuestionTold(connection, sent.id(), now);
      notices.ask(connection, request);
    }
  }

  /**
   * When the first question came that the Old Practice must still hear of by email, or null without
   * one. After an email, a later one is asked only when somebody has answered since: whoever
   * answers nothing gets one email.
   */
  private static Instant unasked(Connection connection, DeliveryRows.Row sent) throws SQLException {
    var told = sent.questionToldAt();
    if (told != null && (sent.answeredAt() == null || sent.answeredAt().isBefore(told))) {
      return null;
    }
    var refused = RefusedFiles.firstOpen(connection, sent.id(), told);
    var asked = IncomingFiles.firstAsked(connection, sent.id(), told);
    if (asked == null) {
      return refused;
    }
    if (asked.isBefore(sent.sent().at())) {
      asked = sent.sent().at();
    }
    return refused == null || asked.isBefore(refused) ? asked : refused;
  }

  private static boolean isOver(Connection connection, Setting time, Instant start, Instant now)
      throws SQLException {
    return !now.isBefore(start.plus(SettingValues.time(connection, time)));
  }

  private void giveBack(Connection connection, UUID request, DeliveryRows.Row sent, ReturnedWhy why)
      throws SQLException {
    var delivery = sent.id();
    var deleted = files.endAll(connection, delivery) + sent.givenUp();
    DeliveryRows.giveBack(connection, delivery, why, clock.instant());
    lifecycle.noteFilesBack(connection, Actor.JOB, request);
    history.record(
        connection,
        HistoryEvent.FILES_RETURNED,
        Actor.JOB,
        request,
        Detail.of(
            Detail.Name.FILES,
            why == ReturnedWhy.ALL_REFUSED
                ? DeliveryRows.countRefused(connection, delivery)
                : deleted),
        Detail.of(Detail.Name.REASON, why));
    // After the change, which ends every email about how things were before.
    var link = links.newest(connection, request);
    notices.tellReturn(connection, request, why, link.isPresent() && link.get().isTimeOver());
    if (why == ReturnedWhy.NO_ANSWER || why == ReturnedWhy.NOT_CHECKED) {
      // All of it was deleted, and nobody has to do anything about somebody else's file.
      RefusedFiles.forgetNotTheirs(connection, delivery);
    }
    if (LinkConditions.isOver(connection, gate, links, request, clock.instant())) {
      if (link.isPresent() && link.get().isForAdding()) {
        // A missing file that came back after the time to add it. Nobody can add another one.
        lifecycle.endAdding(connection, Actor.JOB, request, false);
      } else {
        // Nobody can open the page any more that shows their names.
        RefusedFiles.forget(connection, delivery);
      }
    }
  }

  private <T> T run(PracticeScope scope, Transactions.Work<T> work) {
    return LimitedTime.run(transactions, scope, WHAT, work);
  }
}
