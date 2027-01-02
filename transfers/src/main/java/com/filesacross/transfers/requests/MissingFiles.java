package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.details.TimeZones;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.gate.Action;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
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

  /** Before midnight, so that the whole day counts, and no clock is changed then. */
  private static final LocalTime LAST_MINUTE = LocalTime.of(23, 59);

  /** Whoever adds something late still finds the rest there. */
  private static final Duration BEFORE_DELETION = Duration.ofDays(1);

  private MissingFiles() {}

  /** Whether a link allows this. Every other link leaves it to the gate. */
  static boolean allows(Link link, Action action) {
    return !link.isForAdding()
        || (link.isTimeOver() ? ALLOWED_AFTER_ITS_TIME : ALLOWED).contains(action);
  }

  /**
   * Until when something can be added to a Record that arrives now, by the calendar of the
   * practice.
   *
   * @param deleted when the files that arrived are deleted
   */
  static Instant until(Connection connection, Instant now, Instant deleted) throws SQLException {
    var zone = TimeZones.zone(connection);
    var day =
        now.atZone(zone)
            .toLocalDate()
            .plus(SettingValues.period(connection, Setting.INCOMPLETE_LINK));
    var latest = deleted.minus(BEFORE_DELETION);
    while (day.atTime(LAST_MINUTE).atZone(zone).toInstant().isAfter(latest)) {
      day = day.minusDays(1);
    }
    return day.atTime(LAST_MINUTE).atZone(zone).toInstant();
  }

  /**
   * Whether Staff must be warned first: what they want ends the link, and a missing file that was
   * sent is being checked, which the practice would never get. The one question for everything that
   * ends it. The Request is held.
   *
   * @param isKnown whether the person was told so, and goes on all the same
   */
  static boolean needsWarning(Connection connection, UUID request, boolean isKnown)
      throws SQLException {
    return !isKnown
        && RequestRows.statusOf(connection, request) == Status.RECEIVED
        && FilesStage.of(connection, request) == FilesStage.CHECKING;
  }

  /**
   * What Staff see of it, or null when nobody can add anything now and nothing added is being
   * checked.
   *
   * @param isOver whether its link never opens again
   */
  static OpenedRequest.Adding forStaff(
      Connection connection, UUID request, Link link, boolean isOver) throws SQLException {
    var sent =
        FilesStage.of(connection, request) == FilesStage.CHECKING
            ? DeliveryRows.sent(connection, request).orElse(null)
            : null;
    var canAdd = !isOver && !link.isTimeOver();
    return !canAdd && sent == null
        ? null
        : new OpenedRequest.Adding(
            !canAdd ? null : lastDay(connection, link),
            sent == null ? null : sent.sent().at(),
            sent == null ? 0 : countOf(connection, sent.id()));
  }

  /** By the calendar of the practice, as the receipt says it. */
  private static LocalDate lastDay(Connection connection, Link link) throws SQLException {
    return LocalDate.ofInstant(link.until(), TimeZones.zone(connection));
  }

  /** Also those that weren't accepted, as long as nobody said to go on without them. */
  private static int countOf(Connection connection, UUID delivery) throws SQLException {
    var refused =
        RefusedFiles.of(connection, delivery).stream().filter(file -> !file.isLeftOut()).count();
    return IncomingFiles.progress(connection, delivery).there() + Math.toIntExact(refused);
  }

  /**
   * What the page of such a link lists. Only what came with this link: an earlier one can have gone
   * to another mailbox.
   */
  static ShownDelivery.Adding shown(Connection connection, UUID request, Link link)
      throws SQLException {
    var sent = new ArrayList<ShownDelivery.SentFile>();
    var leftOut = new ArrayList<RefusedFiles.Shown>();
    var released =
        ReleaseRows.rounds(connection, request).stream()
            .map(ReleaseRows.Round::delivery)
            .collect(Collectors.toSet());
    for (var row : DeliveryRows.of(connection, request).reversed()) {
      if (released.contains(row.id()) && !row.sent().at().isBefore(link.madeAt())) {
        for (var file : ReleasedFiles.received(connection, row.id())) {
          sent.add(new ShownDelivery.SentFile(file.name(), file.size(), row.sent().at()));
        }
        RefusedFiles.of(connection, row.id()).stream()
            .filter(file -> file.isLeftOut() && file.why().makesIncomplete())
            .forEach(leftOut::add);
      }
    }
    return new ShownDelivery.Adding(
        lastDay(connection, link),
        sent,
        leftOut,
        PackRows.wanted(connection, request).orElse(null));
  }
}
