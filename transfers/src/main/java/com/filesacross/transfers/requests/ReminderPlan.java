package com.filesacross.transfers.requests;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * How it stands with the reminders of one Request at one moment. See {@link ReminderPlans}.
 *
 * @param made so many count since it was sent the last time, also one that is about to leave
 * @param shown for the page
 * @param end of the time in which the Old Practice could have answered
 * @param interval that it was worked out with, in days
 * @param isNow whether the time is over, and something can be done about it at this moment
 * @param link of its grant, or null when it has none
 * @param isKeyMissing whether nothing but this is in the way: the server can't make that link again
 * @param address that it was sent to
 * @param wasOpened whether the link was opened
 */
record ReminderPlan(
    int made,
    OpenedRequest.Reminders shown,
    Instant end,
    int interval,
    boolean isNow,
    UUID link,
    boolean isKeyMissing,
    String address,
    boolean isUrgent,
    boolean wasOpened,
    String reference,
    ReminderTimes times,
    Instant at) {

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
        && shown.why() != null
        && switch (shown.why()) {
          case LAST_SENT, NONE_WANTED -> true;
          case NOT_POSSIBLE -> !isKeyMissing;
          case LEAVING, RAN_OUT, TIME_OVER, LOCKED, ON_HOLD, SUSPENDED, ADDRESS -> false;
        };
  }

  /** Whether nothing can be due today, unless a setting changes. What else happens adds time. */
  boolean isLaterThanToday() {
    return times.dayOf(end).isAfter(today());
  }

  LocalDate today() {
    return times.dayOf(at);
  }
}
