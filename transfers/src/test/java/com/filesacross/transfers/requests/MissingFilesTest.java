package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Until when a missing file can be added, and how that is said (FR-22). */
class MissingFilesTest {

  private static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");

  /**
   * @param now when the Record arrives
   * @param deleted when it is deleted
   * @param end nothing when there is no time to add anything
   */
  @ParameterizedTest
  @CsvSource({
    "2027-01-11T10:00, 7, 2027-02-10T10:00, 2027-01-18T23:59",
    "2027-01-11T23:58, 7, 2027-02-10T23:58, 2027-01-18T23:59",
    "2027-01-11T00:00, 1, 2027-02-10T00:00, 2027-01-12T23:59",
    // The clocks change on 4 April, and the whole day counts.
    "2027-03-31T10:00, 7, 2027-04-30T10:00, 2027-04-07T23:59",
    "2027-03-28T10:00, 7, 2027-04-27T10:00, 2027-04-04T23:59",
    // A day before the files are deleted at the latest: the 17th at 10:00, so the 16th is the last.
    "2027-01-11T10:00, 14, 2027-01-18T10:00, 2027-01-16T23:59",
    "2027-01-11T10:00, 14, 2027-01-18T23:59, 2027-01-17T23:59",
    // Not enough is left for one day, and a Record never waits for that.
    "2027-01-11T10:00, 14, 2027-01-12T23:59, 2027-01-11T23:59",
    "2027-01-11T10:00, 14, 2027-01-12T23:58, ",
    "2027-01-11T23:59, 14, 2027-01-12T23:59, ",
    "2027-01-11T10:00, 14, 2027-01-11T11:00, "
  })
  void theLastDayIsAWholeOneAndNeverInThePast(
      LocalDateTime now, int days, LocalDateTime deleted, LocalDateTime end) {
    assertThat(
            MissingFiles.until(
                SYDNEY,
                Period.ofDays(days),
                now.atZone(SYDNEY).toInstant(),
                deleted.atZone(SYDNEY).toInstant()))
        .isEqualTo(end == null ? null : end.atZone(SYDNEY).toInstant());
  }

  /**
   * @param at the moment, only when it is said instead of the day
   */
  @ParameterizedTest
  @CsvSource({
    "2027-01-18T23:59, 2027-01-11T10:00, 2027-01-18, ",
    "2027-01-18T23:59, 2027-01-18T23:58, 2027-01-18, ",
    // After a hold of two hours, and of half a day.
    "2027-01-19T01:59, 2027-01-11T10:00, 2027-01-18, ",
    "2027-01-19T01:59, 2027-01-18T23:59, 2027-01-18, ",
    "2027-01-19T01:59, 2027-01-19T00:00, 2027-01-19, 2027-01-19T01:59",
    "2027-01-19T23:58, 2027-01-19T10:00, 2027-01-19, 2027-01-19T23:58",
    "2027-01-19T11:59:40, 2027-01-19T10:00, 2027-01-19, 2027-01-19T11:59"
  })
  void onlyAWholeDayIsNamed(LocalDateTime end, LocalDateTime now, LocalDate day, LocalDateTime at) {
    assertThat(LastTime.of(end.atZone(SYDNEY).toInstant(), SYDNEY, now.atZone(SYDNEY).toInstant()))
        .isEqualTo(new LastTime(day, at == null ? null : at.atZone(SYDNEY).toInstant()));
  }

  @Test
  void theDayIsTheOneOfThePractice() {
    var perth = ZoneId.of("Australia/Perth");
    var end = LocalDateTime.parse("2027-01-18T23:59").atZone(perth).toInstant();
    assertThat(LastTime.of(end, perth, end.minusSeconds(60)).day()).isEqualTo("2027-01-18");
  }
}
