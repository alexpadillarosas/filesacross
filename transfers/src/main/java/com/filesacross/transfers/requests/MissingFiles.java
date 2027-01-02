package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.gate.Action;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A link that goes on after a Record arrived without one of its files, only for adding what is
 * missing: what it allows, until when, and what its page lists.
 */
final class MissingFiles {

  /**
   * Everything that somebody can do with such a link once it is open. Whatever isn't here is
   * refused, also what a later story adds: the files that the practice has can't be opened, changed
   * or removed with it, and neither the form nor an answer belongs to it.
   */
  private static final Set<Action> ALLOWED =
      EnumSet.of(
          Action.GO_ON_WITH_LINK,
          Action.SEE_UPLOADS,
          Action.UPLOAD_FILE,
          Action.REMOVE_UPLOAD,
          Action.SEND_RECORDS,
          Action.TAKE_BACK_UPLOADS,
          Action.CONFIRM_FILE,
          Action.LEAVE_OUT_UPLOAD);

  /** The same once its time is over, while what was sent before is being checked. */
  private static final Set<Action> ALLOWED_AFTER_ITS_TIME =
      EnumSet.of(
          Action.GO_ON_WITH_LINK, Action.SEE_UPLOADS, Action.CONFIRM_FILE, Action.LEAVE_OUT_UPLOAD);

  /** Whoever adds something late still finds the rest there. */
  private static final Duration BEFORE_DELETION = Duration.ofDays(1);

  /** So often something can arrive with one link after the first time. */
  static final int MOST_TIMES = 20;

  private MissingFiles() {}

  /** Whether a link allows this. Every other link leaves it to the gate. */
  static boolean allows(Link link, Action action) {
    return !link.isForAdding()
        || (link.isTimeOver() ? ALLOWED_AFTER_ITS_TIME : ALLOWED).contains(action);
  }

  /**
   * Until when something can be added to a Record that arrives now, by the calendar of the
   * practice. Null when there is no time for it: then nothing stands in the way of the Record.
   *
   * @param deleted when the files that arrived are deleted
   */
  static Instant until(Connection connection, Instant now, Instant deleted) throws SQLException {
    return until(
        TimeZones.zone(connection),
        SettingValues.period(connection, Setting.INCOMPLETE_LINK),
        now,
        deleted);
  }

  static Instant until(ZoneId zone, Period time, Instant now, Instant deleted) {
    var day = now.atZone(zone).toLocalDate().plus(time);
    var latest = deleted.minus(BEFORE_DELETION);
    while (day.atTime(LastTime.LAST_MINUTE).atZone(zone).toInstant().isAfter(latest)) {
      day = day.minusDays(1);
    }
    var end = day.atTime(LastTime.LAST_MINUTE).atZone(zone).toInstant();
    return end.isAfter(now) ? end : null;
  }

  /**
   * Whether Staff must be warned first: what they want ends the link, and a missing file that was
   * sent is being checked, which the practice would never get. The one question for everything that
   * ends it. The Request is held.
   *
   * @param shown when the files were sent that the page warned about, or null without a warning.
   *     Others that were sent since aren't known, so the person is asked again
   */
  static boolean needsWarning(Connection connection, UUID request, Instant shown)
      throws SQLException {
    if (RequestRows.statusOf(connection, request) != Status.RECEIVED
        || FilesStage.of(connection, request) != FilesStage.CHECKING) {
      return false;
    }
    return !DeliveryRows.sent(connection, request).orElseThrow().sent().at().equals(shown);
  }

  /**
   * What Staff see of it, or null when nobody can add anything any more, nothing added is being
   * checked and nothing that was added got lost.
   *
   * @param link the one of the Request that hasn't ended, or null
   * @param state of that link, or null without one
   */
  static OpenedRequest.Adding forStaff(
      Connection connection, UUID request, Link link, LinkState state, Instant now)
      throws SQLException {
    var isForAdding = link != null && link.isForAdding();
    var sent = DeliveryRows.sent(connection, request).orElse(null);
    var isChecked =
        isForAdding && FilesStage.of(connection, request) == FilesStage.CHECKING && sent != null;
    // Its link ended while it was checked, so the practice never gets it, and nothing else says so.
    var isLost = !isChecked && sent != null && !isReleased(connection, request, sent.id());
    var canAdd = isForAdding && !state.isOver() && !link.isTimeOver();
    if (!canAdd && !isChecked && !isLost) {
      return null;
    }
    var last = canAdd ? LastTime.of(link.until(), TimeZones.zone(connection), now) : null;
    return new OpenedRequest.Adding(
        last,
        canAdd && (state == LinkState.LOCKED || state == LinkState.ON_HOLD) ? state : null,
        isChecked ? sent.sent().at() : null,
        isChecked ? countOf(connection, sent.id()) : 0,
        ReleaseRows.rounds(connection, request).stream()
            .findFirst()
            .map(round -> round.leftOut().size())
            .orElse(0),
        isLost);
  }

  private static boolean isReleased(Connection connection, UUID request, UUID delivery)
      throws SQLException {
    return ReleaseRows.rounds(connection, request).stream()
        .anyMatch(round -> round.delivery().equals(delivery));
  }

  /** Also those that weren't accepted, as long as nobody said to go on without them. */
  private static int countOf(Connection connection, UUID delivery) throws SQLException {
    var refused =
        RefusedFiles.of(connection, delivery).stream().filter(file -> !file.isLeftOut()).count();
    return IncomingFiles.progress(connection, delivery).there() + Math.toIntExact(refused);
  }

  /** What the practice got with one link, the first time first. */
  private record Arrived(DeliveryRows.Row row, List<RefusedWhy> leftOut) {}

  /** Only what came with this link: an earlier one can have gone to another mailbox. */
  private static List<Arrived> arrivedWith(Connection connection, UUID request, Link link)
      throws SQLException {
    var released =
        ReleaseRows.rounds(connection, request).stream()
            .collect(Collectors.toMap(ReleaseRows.Round::delivery, ReleaseRows.Round::leftOut));
    return DeliveryRows.of(connection, request).reversed().stream()
        .filter(row -> released.containsKey(row.id()) && !row.sent().at().isBefore(link.madeAt()))
        .map(row -> new Arrived(row, released.get(row.id())))
        .toList();
  }

  /**
   * All that is added with one link together has the limits of one sending. Otherwise whoever has
   * the link could go on for as long as it works: nobody at the practice opens the next time.
   *
   * @param deliveries those that arrived after the first one
   */
  record Added(List<UUID> deliveries, int files, long size) {

    private static final Added NOTHING = new Added(List.of(), 0, 0);

    /** Nothing for every link but one that is only for missing files. */
    static Added of(Connection connection, UUID request, Link link) throws SQLException {
      if (!link.isForAdding()) {
        return NOTHING;
      }
      var deliveries =
          arrivedWith(connection, request, link).stream()
              .skip(1)
              .map(arrived -> arrived.row().id())
              .toList();
      var total = IncomingFiles.total(connection, deliveries);
      return new Added(deliveries, total.files(), total.size());
    }

    /** What is left of the limits. */
    IncomingFiles.Limits leftOf(IncomingFiles.Limits limits) {
      return new IncomingFiles.Limits(
          Math.max(0, limits.size() - size),
          Math.max(0, limits.files() - files),
          limits.endings(),
          limits.partSize(),
          limits.unsentHours());
    }

    /** Whether no other file can be added with this link, whatever is removed first. */
    boolean isFull(IncomingFiles.Limits limits) {
      return deliveries.size() >= MOST_TIMES || size >= limits.size() || files >= limits.files();
    }
  }

  /**
   * What the page of such a link lists.
   *
   * @param isFull as {@link Added#isFull}
   */
  static ShownDelivery.Adding shown(
      Connection connection, UUID request, Link link, boolean isFull, Instant now)
      throws SQLException {
    var sent = new ArrayList<ShownDelivery.SentFile>();
    var leftOut = new ArrayList<RefusedFiles.Shown>();
    for (var arrived : arrivedWith(connection, request, link)) {
      var row = arrived.row();
      for (var file : ReleasedFiles.received(connection, row.id())) {
        sent.add(new ShownDelivery.SentFile(file.name(), file.size(), row.sent().at()));
      }
      RefusedFiles.of(connection, row.id()).stream()
          .filter(file -> file.isLeftOut() && file.why().makesIncomplete())
          .forEach(leftOut::add);
    }
    return new ShownDelivery.Adding(
        LastTime.of(link.until(), TimeZones.zone(connection), now),
        sent,
        leftOut,
        isFull,
        PackRows.wanted(connection, request).orElse(null));
  }

  /**
   * What whoever added something hears once the link is over.
   *
   * @param leftOut why each file is missing, of everything that came with this link. Empty unless
   *     it is {@link AddingEnding#INCOMPLETE}
   */
  record Ended(AddingEnding ending, List<RefusedWhy> leftOut) {}

  static Ended endOf(Connection connection, UUID request, Link link) throws SQLException {
    var all = arrivedWith(connection, request, link);
    var missing = all.stream().flatMap(arrived -> arrived.leftOut().stream()).toList();
    return !all.getLast().leftOut().isEmpty()
        ? new Ended(AddingEnding.INCOMPLETE, missing)
        : new Ended(missing.size() == 1 ? AddingEnding.COMPLETE : AddingEnding.ADDED, List.of());
  }
}
