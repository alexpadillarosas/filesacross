package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.details.AustralianState;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** When an Old Practice is reminded (FR-10). In 2027 the clocks change on 4 April and 3 October. */
class ReminderTimesTest {

  private static final ReminderTimes SYDNEY = ReminderTimes.in(AustralianState.NSW, 9);
  private static final ReminderTimes PERTH = ReminderTimes.in(AustralianState.WA, 9);

  /** A Thursday in summer. Darwin and Adelaide are half an hour beside the others. */
  @ParameterizedTest
  @CsvSource({
    "NSW, 2027-01-06T22:00:00Z",
    "ACT, 2027-01-06T22:00:00Z",
    "VIC, 2027-01-06T22:00:00Z",
    "TAS, 2027-01-06T22:00:00Z",
    "QLD, 2027-01-06T23:00:00Z",
    "SA, 2027-01-06T22:30:00Z",
    "NT, 2027-01-06T23:30:00Z",
    "WA, 2027-01-07T01:00:00Z"
  })
  void theMorningIsTheOneOfTheOldPractice(AustralianState state, Instant nine) {
    var times = ReminderTimes.in(state, 9);
    assertThat(times.minutesOver(nine.minusMillis(1))).isEmpty();
    assertThat(times.minutesOver(nine)).hasValue(0);
    assertThat(times.dayOf(nine)).isEqualTo("2027-01-07");
    assertThat(times.end(nine.minus(Duration.ofDays(5)), 5)).isEqualTo(nine);
    assertThat(times.tooLate(times.dayOf(nine))).isEqualTo(nine.plus(Duration.ofHours(3)));
    assertThat(times.startOfDay(nine)).isEqualTo(nine.minus(Duration.ofHours(9)));
  }

  /** From the hour until half past eleven, and never at a weekend. */
  @ParameterizedTest
  @CsvSource({
    "2027-01-06T21:59:59.999Z, -1",
    "2027-01-06T22:00:00Z, 0",
    "2027-01-06T22:00:59Z, 0",
    "2027-01-07T00:00:00Z, 120",
    "2027-01-07T00:29:59.999Z, 149",
    "2027-01-07T00:30:00Z, -1",
    "2027-01-07T01:00:00Z, -1",
    // Saturday and Sunday there, and then Monday, which is still Sunday in UTC.
    "2027-01-08T22:30:00Z, -1",
    "2027-01-09T22:30:00Z, -1",
    "2027-01-10T22:30:00Z, 30"
  })
  void theyAreMadeOnlyInTheMorning(Instant now, int minutes) {
    assertThat(SYDNEY.minutesOver(now).orElse(-1)).isEqualTo(minutes);
  }

  /** A morning is over at the same minute whichever day of the year it is. */
  @ParameterizedTest
  @EnumSource(AustralianState.class)
  void everyWeekdayOfTheYearHasOneMorning(AustralianState state) {
    var times = ReminderTimes.in(state, 9);
    var minutes = 0;
    for (var day = LocalDate.of(2027, 1, 1); day.getYear() == 2027; day = day.plusDays(1)) {
      var begins = day.atTime(9, 0).atZone(times.zone()).toInstant();
      assertThat(times.minutesOver(begins).isPresent())
          .as(day.toString())
          .isEqualTo(day.getDayOfWeek().getValue() < 6);
      minutes += times.minutesOver(begins.plus(Duration.ofMinutes(149))).orElse(0);
      assertThat(times.minutesOver(begins.plus(Duration.ofMinutes(150)))).isEmpty();
    }
    assertThat(minutes).isEqualTo(261 * 149);
  }

  /** Both changes lie between. Five days by the calendar, and then 9 am by the clock there. */
  @ParameterizedTest
  @CsvSource({
    "NSW, 2027-03-31T05:00:00Z, 2027-04-04T23:00:00Z",
    "QLD, 2027-03-31T05:00:00Z, 2027-04-04T23:00:00Z",
    "SA, 2027-03-31T05:00:00Z, 2027-04-04T23:30:00Z",
    "NT, 2027-03-31T05:00:00Z, 2027-04-04T23:30:00Z",
    "WA, 2027-03-31T05:00:00Z, 2027-04-05T01:00:00Z",
    "NSW, 2027-09-29T05:00:00Z, 2027-10-03T22:00:00Z",
    "QLD, 2027-09-29T05:00:00Z, 2027-10-03T23:00:00Z",
    "SA, 2027-09-29T05:00:00Z, 2027-10-03T22:30:00Z",
    "NT, 2027-09-29T05:00:00Z, 2027-10-03T23:30:00Z",
    "WA, 2027-09-29T05:00:00Z, 2027-10-04T01:00:00Z"
  })
  void aChangeOfTheClocksMovesNothing(AustralianState state, Instant from, Instant end) {
    var times = ReminderTimes.in(state, 9);
    assertThat(times.end(from, 5)).isEqualTo(end);
    assertThat(times.isNow(end, end.minusMillis(1), null)).isFalse();
    assertThat(times.isNow(end, end, null)).isTrue();
    assertThat(times.next(end, from, null)).isEqualTo(times.dayOf(end));
  }

  /** On the mornings of the changes themselves nothing leaves, because they are Sundays. */
  @Test
  void theShortestAndTheLongestTimeAreDaysOfTheCalendar() {
    var from = Instant.parse("2027-03-08T13:30:00Z"); // Tuesday 9 March, 0:30 am, in Sydney
    assertThat(SYDNEY.end(from, 2)).isEqualTo("2027-03-10T22:00:00Z");
    assertThat(SYDNEY.end(from, 30)).isEqualTo("2027-04-07T23:00:00Z");
    // Still Monday in Perth.
    assertThat(PERTH.end(from, 2)).isEqualTo("2027-03-10T01:00:00Z");
    assertThat(PERTH.end(from, 30)).isEqualTo("2027-04-07T01:00:00Z");
  }

  /**
   * In Sydney. The end, what the clock says, the day of the last one, and the day of the next one.
   */
  @ParameterizedTest
  @CsvSource({
    // It is still to come: Thursday, Saturday, Sunday.
    "2027-01-06T22:00:00Z, 2027-01-04T00:00:00Z, , 2027-01-07",
    "2027-01-08T22:00:00Z, 2027-01-04T00:00:00Z, , 2027-01-11",
    "2027-01-09T22:00:00Z, 2027-01-04T00:00:00Z, , 2027-01-11",
    // Later by a hold: at 11:29, at 11:30, in the evening, on Friday evening.
    "2027-01-07T00:29:00Z, 2027-01-04T00:00:00Z, , 2027-01-07",
    "2027-01-07T00:30:00Z, 2027-01-04T00:00:00Z, , 2027-01-08",
    "2027-01-07T09:00:00Z, 2027-01-04T00:00:00Z, , 2027-01-08",
    "2027-01-08T09:00:00Z, 2027-01-04T00:00:00Z, , 2027-01-11",
    // The server was off: back at 10:30, at 11:45, on Sunday.
    "2026-12-20T22:00:00Z, 2027-01-06T23:30:00Z, , 2027-01-07",
    "2026-12-20T22:00:00Z, 2027-01-07T00:45:00Z, , 2027-01-08",
    "2026-12-20T22:00:00Z, 2027-01-10T02:00:00Z, , 2027-01-11",
    // One of the same day never left, or one of a Friday.
    "2026-12-20T22:00:00Z, 2027-01-06T23:30:00Z, 2027-01-07, 2027-01-08",
    "2026-12-20T22:00:00Z, 2027-01-07T23:30:00Z, 2027-01-08, 2027-01-11",
    "2026-12-20T22:00:00Z, 2027-01-07T23:30:00Z, 2027-01-07, 2027-01-08"
  })
  void theNextOneComesOnTheNextWeekday(Instant end, Instant now, LocalDate last, LocalDate day) {
    assertThat(SYDNEY.next(end, now, last)).isEqualTo(day);
    assertThat(SYDNEY.isNow(end, now, last))
        .isEqualTo(
            !now.isBefore(end)
                && SYDNEY.minutesOver(now).isPresent()
                && SYDNEY.dayOf(now).equals(day));
  }

  @Test
  void neverTwoOnOneDay() {
    var end = Instant.parse("2027-01-06T22:00:00Z");
    var now = end.plus(Duration.ofHours(1));
    assertThat(SYDNEY.isNow(end, now, null)).isTrue();
    assertThat(SYDNEY.isNow(end, now, LocalDate.of(2027, 1, 6))).isTrue();
    assertThat(SYDNEY.isNow(end, now, LocalDate.of(2027, 1, 7))).isFalse();
  }

  @ParameterizedTest
  @CsvSource({"8, 180", "9, 120", "10, 60", "11, 15"})
  void aLaterMorningHasLessTime(int hour, int minutes) {
    assertThat(ReminderTimes.spread(hour)).isEqualTo(minutes);
    var begins = LocalDate.of(2027, 1, 7).atTime(hour, 0).atZone(SYDNEY.zone()).toInstant();
    var times = ReminderTimes.in(AustralianState.NSW, hour);
    // All of it lies before the end of the time in which they are made.
    assertThat(times.minutesOver(begins.plus(Duration.ofMinutes(minutes - 1))))
        .hasValue(minutes - 1);
  }

  /** For a day that somebody chose: the first weekday from it, by the clock there (Story 5.2). */
  @ParameterizedTest
  @CsvSource({
    "NSW, 2027-01-15, 2027-01-15, 2027-01-14T22:00:00Z",
    "NSW, 2027-01-16, 2027-01-18, 2027-01-17T22:00:00Z",
    "NSW, 2027-01-17, 2027-01-18, 2027-01-17T22:00:00Z",
    // Both changes of the clocks are on a Sunday.
    "NSW, 2027-04-03, 2027-04-05, 2027-04-04T23:00:00Z",
    "NSW, 2027-10-02, 2027-10-04, 2027-10-03T22:00:00Z",
    "SA, 2027-04-03, 2027-04-05, 2027-04-04T23:30:00Z",
    "SA, 2027-10-02, 2027-10-04, 2027-10-03T22:30:00Z",
    "WA, 2027-10-02, 2027-10-04, 2027-10-04T01:00:00Z",
    "NT, 2027-10-02, 2027-10-04, 2027-10-03T23:30:00Z",
    "QLD, 2027-10-02, 2027-10-04, 2027-10-03T23:00:00Z"
  })
  void aChosenDayBeginsOnItsFirstWeekday(
      AustralianState state, LocalDate day, LocalDate weekday, Instant nine) {
    var times = ReminderTimes.in(state, 9);
    assertThat(ReminderTimes.weekdayFrom(day)).isEqualTo(weekday);
    assertThat(times.morningOf(weekday)).isEqualTo(nine);
    var from = times.morningOf(day);
    assertThat(times.isNow(from, nine, null)).isTrue();
    assertThat(times.isNow(from, nine.minusSeconds(1), null)).isFalse();
    assertThat(times.next(from, from, null)).isEqualTo(weekday);
  }
}
