package com.filesacross.transfers.requests;

import com.filesacross.core.access.UploadLinks.Link;
import java.time.Instant;
import java.time.LocalDate;

/**
 * How it stands with the reminders of one Request at one moment. See {@link ReminderPlans}.
 *
 * @param made so many count since it was sent the last time, also one that is about to leave, and
 *     never one that the Old Practice asked for
 * @param shown for the page
 * @param end of the time in which the Old Practice could have answered, or of a pause when that is
 *     later. For one that it asked for, the morning of its day
 * @param usualEnd the same without a pause, or null when the next one was asked for
 * @param interval that it was worked out with, in days
 * @param isNow whether the time is over, and something can be done about it at this moment
 * @param link or null when it has none
 * @param isKeyMissing whether nothing but this is in the way: the server can't make that link again
 * @param address that it was sent to
 * @param wasOpened whether the link was opened
 * @param askedOn the day that the Old Practice chose, when the next one is for that, or null
 * @param missedOn such a day whose reminder can't come any more, or null. Nothing else counts it,
 *     and {@link PastDays} removes it
 * @param hasRunOut whether the usual ones are over for good. One that was asked for still comes
 * @param linkWorks whether the link can be used now
 * @param isAboutToLeave whether somebody pressed "Send" again and it hasn't left
 */
record ReminderPlan(
    int made,
    OpenedRequest.Reminders shown,
    Instant end,
    Instant usualEnd,
    int interval,
    boolean isNow,
    Link link,
    boolean isKeyMissing,
    String address,
    boolean isUrgent,
    boolean wasOpened,
    String reference,
    ReminderTimes times,
    Instant at,
    LocalDate askedOn,
    LocalDate missedOn,
    boolean hasRunOut,
    boolean linkWorks,
    boolean isAboutToLeave) {

  boolean isDue() {
    return isNow && shown.why() == null;
  }

  /**
   * Whether the time after the last one that can come is over, also when that one was the Request
   * itself. While the link is locked, that waits until somebody unlocks it. While only its key is
   * missing, it waits as long as another one would still help: with the wrong keys for one morning,
   * the server would otherwise end the reminders of every practice for good.
   */
  boolean runsOut() {
    return isNow
        && !hasRunOut
        && shown.why() != null
        && switch (shown.why()) {
          case LAST_SENT, NONE_WANTED -> true;
          case NOT_POSSIBLE -> !isKeyMissing;
          // With a link whose time is over, the Request closes by itself.
          case LEAVING, RAN_OUT, TIME_OVER, LOCKED, ON_HOLD, SUSPENDED, ADDRESS, LINK_OVER -> false;
        };
  }

  /**
   * Whether nothing can be due today, unless a setting changes. What else happens adds time, but
   * for one thing: somebody ends or shortens a pause. So a pause is no reason. A day that the Old
   * Practice chooses always lies ahead.
   */
  boolean isLaterThanToday() {
    return times.dayOf(usualEnd == null ? end : usualEnd).isAfter(today());
  }

  /** The first day that Staff or the Old Practice can choose. */
  LocalDate firstDay() {
    return today().plusDays(1);
  }

  LocalDate today() {
    return times.dayOf(at);
  }
}
