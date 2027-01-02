package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * NOT_OPENED: how long something waited, in full weekdays at the practice. 4 January 2027 is a
 * Monday.
 */
class WeekdaysTest {

  private static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");

  @ParameterizedTest
  @CsvSource({
    // Monday at ten to Thursday at ten.
    "2027-01-04T10:00, 2027-01-07T10:00, 3",
    // Over a weekend: Friday at three to Wednesday at three.
    "2027-01-08T15:00, 2027-01-13T15:00, 3",
    "2027-01-08T15:00, 2027-01-11T15:00, 1",
    "2027-01-07T15:00, 2027-01-13T15:00, 4",
    "2027-01-04T10:00, 2027-01-18T10:00, 10",
    // What was sent on a weekend begins with Monday.
    "2027-01-09T15:00, 2027-01-14T00:00, 3",
    "2027-01-10T23:59, 2027-01-14T00:00, 3",
    "2027-01-11T00:00, 2027-01-14T00:00, 3",
    // And what is over with Friday is over on the weekend, but not before.
    "2027-01-06T00:00, 2027-01-09T00:00, 3"
  })
  void itIsOverAtThisMomentAndNotBefore(LocalDateTime sent, LocalDateTime over, int count) {
    assertThat(isOver(sent, over, count)).isTrue();
    assertThat(isOver(sent, over.minusNanos(1_000), count)).isFalse();
    assertThat(isOver(sent, over.plusDays(1), count)).isTrue();
  }

  /** Nothing passes on a Saturday or Sunday. */
  @ParameterizedTest
  @CsvSource({
    "2027-01-06T10:00, 2027-01-09T00:00",
    "2027-01-06T10:00, 2027-01-09T18:00",
    "2027-01-06T10:00, 2027-01-10T23:59",
    "2027-01-06T10:00, 2027-01-11T09:59"
  })
  void theWeekendAddsNothing(LocalDateTime sent, LocalDateTime now) {
    assertThat(isOver(sent, now, 3)).isFalse();
    assertThat(isOver(sent, now, 2)).isTrue();
  }

  /** The clocks change on Sunday 4 April and Sunday 3 October, and the time of day stays. */
  @ParameterizedTest
  @CsvSource({"2027-04-02T10:00, 2027-04-07T10:00", "2027-10-01T10:00, 2027-10-06T10:00"})
  void theClocksChangeInBetween(LocalDateTime sent, LocalDateTime over) {
    assertThat(isOver(sent, over, 3)).isTrue();
    assertThat(isOver(sent, over.minusMinutes(1), 3)).isFalse();
  }

  private static boolean isOver(LocalDateTime sent, LocalDateTime now, int count) {
    return !at(sent).isAfter(Weekdays.before(at(now), SYDNEY, count));
  }

  private static Instant at(LocalDateTime there) {
    return there.atZone(SYDNEY).toInstant();
  }

  /** What lies on a weekend counts for nothing. */
  @ParameterizedTest
  @CsvSource({
    "2027-01-04T10:00, 2027-01-04T12:30, PT2H30M",
    "2027-01-08T15:00, 2027-01-11T09:00, PT18H",
    "2027-01-09T00:00, 2027-01-11T00:00, PT0S",
    "2027-01-04T10:00, 2027-01-18T10:00, PT240H"
  })
  void onlyTheWeekdaysOfATimeCount(LocalDateTime from, LocalDateTime to, Duration time) {
    assertThat(Weekdays.between(at(from), at(to), SYDNEY)).isEqualTo(time);
    assertThat(Weekdays.between(at(from), Weekdays.back(at(to), time, SYDNEY), SYDNEY)).isZero();
  }

  @ParameterizedTest
  @CsvSource({
    "2027-01-11T09:00, PT18H, 2027-01-08T15:00",
    "2027-01-10T12:00, PT1H, 2027-01-08T23:00",
    "2027-01-11T00:00, PT1H, 2027-01-08T23:00",
    "2027-01-18T10:00, PT240H, 2027-01-04T10:00",
    "2027-01-10T12:00, PT0S, 2027-01-10T12:00"
  })
  void goingBackLeavesOutTheWeekends(LocalDateTime now, Duration time, LocalDateTime then) {
    assertThat(Weekdays.back(at(now), time, SYDNEY)).isEqualTo(at(then));
  }
}
