package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** BECOMES_18. */
class AgeTest {

  @ParameterizedTest
  @CsvSource({
    "2008-12-24, 2026-12-23, true",
    "2008-12-24, 2026-12-24, false",
    "2008-12-24, 2026-12-25, false",
    // Not on 28 February, and in a leap year on the day itself.
    "2008-02-29, 2026-02-28, true",
    "2008-02-29, 2026-03-01, false",
    "2008-03-01, 2026-02-28, true",
    "2008-02-28, 2026-02-28, false",
    "2006-02-28, 2024-02-28, false",
    "2026-12-24, 2026-12-24, true",
    "1930-01-01, 2026-12-24, false"
  })
  void isJudgedOnTheDay(LocalDate born, LocalDate today, boolean isUnder18) {
    assertThat(Age.isUnder18(born, today)).isEqualTo(isUnder18);
  }
}
