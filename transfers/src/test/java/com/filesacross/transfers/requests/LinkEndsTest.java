package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.details.AustralianState;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Which days fit a link, and how long it can work (FR-20). In 2027 the clocks change on 4 April and
 * 3 October, but not in Queensland, Western Australia and the Northern Territory.
 */
class LinkEndsTest {

  private static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");

  /** By the clock of the Old Practice. */
  private static LinkEnds endingAt(AustralianState state, String local) {
    var times = ReminderTimes.in(state, 9);
    var end = LocalDateTime.parse(local).atZone(times.zone()).toInstant();
    return ends(times, end.minus(Duration.ofDays(60)), end, Duration.ZERO, 180, 14);
  }

  private static LinkEnds ends(
      ReminderTimes times, Instant madeAt, Instant end, Duration stops, int longest, int after) {
    return new LinkEnds(madeAt, end, stops, Period.ofDays(longest), after, SYDNEY, times);
  }

  /** Whoever asks for more is refused before anything is written. */
  @Test
  void nobodyExtendsALinkBeyondItsLongestLife() {
    var ends = endingAt(AustralianState.NSW, "2027-03-07T12:00");
    var lifecycle =
        new RequestLifecycle(null, null, null, null, null, null, null, null, null, null, null);
    assertThatThrownBy(
            () -> lifecycle.extendLink(null, null, null, ends, ends.longestEnd().plusMillis(1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("that long");
  }

  /**
   * A reminder can leave until noon, and leaves the Old Practice two days. In the week of Monday 1
   * March.
   */
  @ParameterizedTest
  @CsvSource({
    "2027-03-07T11:59, 2027-03-04",
    "2027-03-07T12:00, 2027-03-05",
    // All of these are Fridays, because neither day of the weekend has a morning of its own.
    "2027-03-08T00:00, 2027-03-05",
    "2027-03-08T08:00, 2027-03-05",
    "2027-03-09T12:00, 2027-03-05",
    "2027-03-10T00:00, 2027-03-05",
    "2027-03-10T11:59, 2027-03-05",
    "2027-03-10T12:00, 2027-03-08",
    "2027-03-10T23:59, 2027-03-08"
  })
  void theLatestDayLeavesTimeForItsMorning(String end, LocalDate latest) {
    var ends = endingAt(AustralianState.NSW, end);
    assertThat(ends.latestWithoutExtending()).isEqualTo(latest);
    assertThat(ends.fits(latest)).isTrue();
    assertThat(ends.fits(latest.plusDays(1))).isFalse();
    assertThat(latest).isBefore(ends.lastDay());
  }

  /** For each day of a year, in each state: a day fits exactly when its first weekday does. */
  @ParameterizedTest
  @EnumSource(AustralianState.class)
  void aDayFitsWhenItsFirstWeekdayDoes(AustralianState state) {
    var times = ReminderTimes.in(state, 9);
    for (var day = LocalDate.of(2027, 1, 1); day.getYear() == 2027; day = day.plusDays(1)) {
      var ends = endingAt(state, day + "T12:00");
      for (var before = 0; before < 8; before++) {
        var one = day.minusDays(before);
        assertThat(ends.fits(one))
            .as(one + " with a link until " + day)
            .isEqualTo(times.fits(ends.end(), ReminderTimes.weekdayFrom(one)));
      }
      // The whole last day counts, also when the clocks change on it.
      var last = ends.endOf(day);
      assertThat(times.dayOf(last)).isEqualTo(day);
      assertThat(times.dayOf(last.plusSeconds(60))).isEqualTo(day.plusDays(1));
    }
  }

  /** After each pause for which it is extended, the link works longer than before. */
  @ParameterizedTest
  @ValueSource(ints = {7, 14, 30})
  void anExtensionIsAlwaysLater(int after) {
    var times = ReminderTimes.in(AustralianState.SA, 9);
    for (var day = LocalDate.of(2027, 1, 1); day.getYear() == 2027; day = day.plusDays(1)) {
      var end = day.atTime(23, 59).atZone(times.zone()).toInstant();
      var ends = ends(times, end.minus(Duration.ofDays(60)), end, Duration.ZERO, 180, after);
      var first = ends.latestWithoutExtending().plusDays(1);
      assertThat(first.getDayOfWeek()).isNotEqualTo(DayOfWeek.MONDAY.minus(1));
      assertThat(ends.endOf(ends.lastDayAfter(first))).isAfter(end);
    }
  }

  /** From Friday 1 January at 3 pm in Sydney. */
  @ParameterizedTest
  @CsvSource({
    // 180 days later is 30 June, and there the clocks have changed since.
    "NSW, 180, 14, 2027-06-30T05:00:00Z, 2027-06-15",
    "SA, 180, 14, 2027-06-30T05:00:00Z, 2027-06-15",
    "QLD, 180, 14, 2027-06-30T05:00:00Z, 2027-06-15",
    "WA, 180, 14, 2027-06-30T05:00:00Z, 2027-06-15",
    "NT, 180, 7, 2027-06-30T05:00:00Z, 2027-06-22",
    "NSW, 180, 30, 2027-06-30T05:00:00Z, 2027-05-30",
    "NSW, 60, 14, 2027-03-02T04:00:00Z, 2027-02-26"
  })
  void theLatestPauseEndsBeforeTheLongestLife(
      AustralianState state, int longest, int after, Instant longestEnd, LocalDate latest) {
    var times = ReminderTimes.in(state, 9);
    var madeAt = Instant.parse("2027-01-01T04:00:00Z");
    var end = Instant.parse("2027-03-02T04:00:00Z");
    var ends = ends(times, madeAt, end, Duration.ZERO, longest, after);
    assertThat(ends.longestEnd()).isEqualTo(longestEnd);
    assertThat(ends.latestForPause()).isEqualTo(latest);
    if (!ends.fits(latest)) {
      assertThat(ends.endOf(ends.lastDayAfter(latest))).isBeforeOrEqualTo(longestEnd);
      assertThat(ends.endOf(ends.lastDayAfter(latest.plusDays(1)))).isAfter(longestEnd);
    }
  }

  /** What was added for a suspension or a hold is added to the longest life too, once. */
  @Test
  void whatWasHeldUpIsAdded() {
    var times = ReminderTimes.in(AustralianState.NSW, 9);
    var madeAt = Instant.parse("2027-01-01T04:00:00Z");
    var stops = Duration.ofDays(3);
    var end = Instant.parse("2027-03-02T04:00:00Z").plus(stops);
    var ends = ends(times, madeAt, end, stops, 180, 14);
    assertThat(ends.longestEnd()).isEqualTo("2027-07-03T05:00:00Z");
    assertThat(ends.latestForPause()).isEqualTo("2027-06-18");
  }

  /** One that works to the last minute of its longest life has that day for itself. */
  @Test
  void theLastMinuteCounts() {
    var times = ReminderTimes.in(AustralianState.NSW, 9);
    var madeAt = LocalDateTime.parse("2027-01-01T23:59").atZone(SYDNEY).toInstant();
    var ends = ends(times, madeAt, madeAt.plus(Duration.ofDays(60)), Duration.ZERO, 180, 14);
    assertThat(ends.latestForPause()).isEqualTo("2027-06-16");
    assertThat(ends.endOf(ends.lastDayAfter(ends.latestForPause()))).isEqualTo(ends.longestEnd());
  }
}
