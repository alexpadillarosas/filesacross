package com.filesacross.transfers.requests;

import java.time.LocalDate;

/**
 * When an Old Practice can be reminded because it wants that. All of these are days there. It says
 * nothing else about reminders, and nothing about what the practice does with them.
 *
 * @param first that can be chosen
 * @param last that can be chosen
 * @param chosen the day that somebody there chose, or null. Null again once that reminder was made
 * @param comesOn the weekday on which it comes, or null as above
 */
public record ReminderChoice(LocalDate first, LocalDate last, LocalDate chosen, LocalDate comesOn) {

  /** The same once this day was chosen, which is one of them. */
  ReminderChoice with(LocalDate day) {
    return new ReminderChoice(first, last, day, ReminderTimes.weekdayFrom(day));
  }
}
