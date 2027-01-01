package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What the email, both pages and the link itself say about the end of an emailed link. */
class FormLinkTimeTest {

  private static final Instant END = Instant.parse("2027-01-07T01:00:00Z");
  private static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");

  /** D-35: the earlier one of the link and of the time to sign. */
  @ParameterizedTest
  @CsvSource({
    "2027-01-06T01:00:00Z, 2027-01-06T01:00:00Z",
    "2027-01-08T01:00:00Z, 2027-01-07T01:00:00Z",
    "2027-01-07T01:00:00Z, 2027-01-07T01:00:00Z",
    ", 2027-01-07T01:00:00Z"
  })
  void theEarlierEndCounts(Instant signBy, Instant expected) {
    assertThat(FormLinkTime.of(END, signBy, SYDNEY).end()).isEqualTo(expected);
  }

  /**
   * The last whole day on which it works, in the zone of the practice, around every change of time.
   * Whoever comes in the evening of that day isn't too late.
   */
  @ParameterizedTest
  @CsvSource({
    // Midnight in summer is 13:00 in UTC, and a link that ends then doesn't work on the new day.
    "2027-01-07T01:00:00Z, Australia/Sydney, 2027-01-06",
    "2027-01-07T12:59:59Z, Australia/Sydney, 2027-01-06",
    "2027-01-07T13:00:00Z, Australia/Sydney, 2027-01-07",
    "2027-01-07T13:00:00.001Z, Australia/Sydney, 2027-01-07",
    // Summer time ends on 4 April and begins on 3 October 2027.
    "2027-04-03T13:00:00Z, Australia/Sydney, 2027-04-03",
    "2027-04-04T13:59:59Z, Australia/Sydney, 2027-04-03",
    "2027-04-04T14:00:00Z, Australia/Sydney, 2027-04-04",
    "2027-10-02T14:00:00Z, Australia/Sydney, 2027-10-02",
    "2027-10-03T12:59:59Z, Australia/Sydney, 2027-10-02",
    "2027-10-03T13:00:00Z, Australia/Sydney, 2027-10-03",
    "2027-01-07T15:59:59Z, Australia/Perth, 2027-01-06",
    "2027-01-07T16:00:00Z, Australia/Perth, 2027-01-07"
  })
  void theLastWholeDayIsThatOfThePractice(Instant end, ZoneId zone, LocalDate day) {
    var earlier = end.minus(Duration.ofDays(10));
    assertThat(new FormLinkTime(end, zone).lastDay(earlier)).isEqualTo(day);
  }

  /** When no whole day is left, it is today, and never a day that is over. */
  @ParameterizedTest
  @CsvSource({
    "2027-01-05T12:59:59Z, 2027-01-06",
    "2027-01-06T12:59:59Z, 2027-01-06",
    "2027-01-06T13:00:00Z, 2027-01-07",
    "2027-01-07T00:59:00Z, 2027-01-07"
  })
  void onItsLastDayItIsToday(Instant now, LocalDate day) {
    assertThat(new FormLinkTime(END, SYDNEY).lastDay(now)).isEqualTo(day);
  }

  @Test
  void itIsOverAtItsEndAndSoonForThreeDaysBefore() {
    var time = new FormLinkTime(END, SYDNEY);
    assertThat(time.isOver(END.minusMillis(1))).isFalse();
    assertThat(time.isOver(END)).isTrue();
    assertThat(time.endsSoon(END.minus(Duration.ofDays(3)))).isFalse();
    assertThat(time.endsSoon(END.minus(Duration.ofDays(3)).plusMillis(1))).isTrue();
    assertThat(time.endsSoon(END.minusMillis(1))).isTrue();
    assertThat(time.endsSoon(END)).isFalse();
  }
}
