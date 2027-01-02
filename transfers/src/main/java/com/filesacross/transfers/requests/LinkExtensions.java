package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.SignedIn;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.Optional;
import java.util.UUID;

/**
 * Staff give the link of a Request more time (FR-20). It stays the same link, and it never works
 * longer than any link may since it was made. What is over never comes back. All of it is asked
 * again under the locks: practice, pack, Request, link.
 */
@ApplicationScoped
public class LinkExtensions {

  /** For the log. */
  private static final String WHAT = "More time for a link";

  private final Transactions transactions;
  private final UploadLinks links;
  private final ReminderDates dates;
  private final RequestLifecycle lifecycle;
  private final Gate gate;
  private final Clock clock;

  public LinkExtensions(
      Transactions transactions,
      UploadLinks links,
      ReminderDates dates,
      RequestLifecycle lifecycle,
      Gate gate,
      Clock clock) {
    this.transactions = transactions;
    this.links = links;
    this.dates = dates;
    this.lifecycle = lifecycle;
    this.gate = gate;
    this.clock = clock;
  }

  /**
   * As long as the page said. Pressed twice, or after an answer that was lost, it counts once. With
   * every other end than the page showed, nothing is changed, so nobody gives more or less than
   * they saw.
   *
   * @param moves how often the end had moved, as the page showed it
   * @param until the day that the page offered
   */
  public ExtendResult extend(
      PracticeScope scope, SignedIn who, UUID request, int moves, LocalDate until) {
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection -> {
          PracticeLock.hold(connection, clock, who, Action.EXTEND_LINK);
          if (!dates.holdRest(connection, request)) {
            return ExtendResult.NOT_FOUND;
          }
          // The time of the session can have ended in the wait.
          PracticeLock.check(connection, clock, who, Action.EXTEND_LINK);
          return extend(connection, who, request, moves, until);
        });
  }

  private ExtendResult extend(
      Connection connection, SignedIn who, UUID request, int moves, LocalDate until)
      throws SQLException {
    var status = RequestRows.statusOf(connection, request);
    if (status != null && status.isFinished()) {
      return ExtendResult.ENDED;
    }
    if (!LinkDeadlines.CAN_EXPIRE.contains(status)
        || RequestRows.isAboutToLeave(connection, request)) {
      return ExtendResult.CHANGED;
    }
    var found = links.current(connection, request);
    if (found.isEmpty() || isOver(connection, found.get(), clock.instant())) {
      return ExtendResult.LINK_ENDED;
    }
    var link = found.get();
    var ends = LinkEnds.of(connection, link);
    if (link.moves() == moves + 1 && ends.dayOf(link.until()).equals(until)) {
      // Again, because the answer was lost, or a colleague did it.
      return ExtendResult.DONE;
    }
    if (link.moves() != moves) {
      return ExtendResult.CHANGED;
    }
    var time = time(connection);
    if (!ends.canBeExtended(time)) {
      return ExtendResult.LONGEST;
    }
    var newEnd = ends.extended(time);
    if (!ends.dayOf(newEnd).equals(until)) {
      return ExtendResult.CHANGED;
    }
    lifecycle.extendLink(
        connection, Actor.person(who.person()), link, ends, newEnd, ends.practice());
    return ExtendResult.DONE;
  }

  private static Period time(Connection connection) throws SQLException {
    return SettingValues.period(connection, Setting.UPLOAD_LINK_EXTENSION);
  }

  /** One that is locked or on hold can work again. One that is only being finished can't. */
  private boolean isOver(Connection connection, Link link, Instant now) throws SQLException {
    return link.isOver() || LinkConditions.of(connection, gate, link, now).state().isOver();
  }

  /** What Staff see of what is missing and of what was added, or null without anything of it. */
  OpenedRequest.Adding addingOf(Connection connection, UUID request, Instant now)
      throws SQLException {
    var link = links.current(connection, request).orElse(null);
    return MissingFiles.forStaff(
        connection,
        request,
        link,
        link == null ? null : LinkConditions.of(connection, gate, link, now).state(),
        now);
  }

  /**
   * What the page of a Request says about the time of its link. Nothing when that isn't what it
   * waits for, or while it is about to be sent again.
   *
   * @param status of the Request, or null
   */
  Optional<OpenedRequest.LinkTime> timeOf(
      Connection connection, UUID request, Status status, Instant now) throws SQLException {
    var newest = links.newest(connection, request);
    if (!LinkDeadlines.CAN_EXPIRE.contains(status)
        || newest.isEmpty()
        || RequestRows.isAboutToLeave(connection, request)) {
      return Optional.empty();
    }
    var link = newest.get();
    var ends = LinkEnds.of(connection, link);
    if (link.isTimeOver()) {
      return Optional.of(
          without(
              link,
              ends,
              Finishing.is(connection, request, status, link, now)
                  ? NoExtension.FINISHING
                  : NoExtension.OVER));
    }
    if (isOver(connection, link, now)) {
      return Optional.of(without(link, ends, NoExtension.NO_LINK));
    }
    var time = time(connection);
    var isOnHold = RequestRows.isOnHold(connection, request, now);
    if (!ends.canBeExtended(time)) {
      return Optional.of(
          new OpenedRequest.LinkTime(
              link.until(),
              ends.dayOf(link.until()),
              link.moves(),
              null,
              false,
              isOnHold,
              NoExtension.LONGEST));
    }
    var newEnd = ends.extended(time);
    var after = ends.movedTo(newEnd);
    return Optional.of(
        new OpenedRequest.LinkTime(
            link.until(),
            ends.dayOf(link.until()),
            link.moves(),
            ends.dayOf(newEnd),
            !after.canBeExtended(time),
            isOnHold,
            null));
  }

  private static OpenedRequest.LinkTime without(Link link, LinkEnds ends, NoExtension why) {
    return new OpenedRequest.LinkTime(
        link.until(), ends.dayOf(link.until()), link.moves(), null, false, false, why);
  }
}
