package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** A day that somebody typed for a reminder, and what never says why reminders are paused. */
class TypedDayTest {

  private static final LocalDate FIRST = LocalDate.parse("2027-01-05");
  private static final LocalDate LAST = LocalDate.parse("2027-02-05");

  @ParameterizedTest
  @CsvSource({
    ", MISSING",
    "' ', MISSING",
    "soon, NO_SUCH_DAY",
    "31/1/2026, TOO_EARLY",
    "4/1/2027, TOO_EARLY",
    "5/1/2027,",
    "5/2/2027,",
    "6/2/2027, TOO_LATE"
  })
  void itIsOneOfTheseDays(String typed, WrongDay wrong) {
    assertThat(TypedDay.of(typed).wrongWithin(FIRST, LAST)).isEqualTo(wrong);
  }

  /**
   * Nothing looks through a long text. Otherwise this one would be missing, because it is empty.
   */
  @Test
  void aLongTextIsNoDay() {
    assertThat(TypedDay.of(" ".repeat(100)).wrong()).isEqualTo(WrongDay.MISSING);
    assertThat(TypedDay.of(" ".repeat(101)).wrong()).isEqualTo(WrongDay.NO_SUCH_DAY);
    assertThat(TypedDay.of("5/1/2027" + " ".repeat(101)).wrong()).isEqualTo(WrongDay.NO_SUCH_DAY);
  }

  @Test
  void whatCanGetIntoALogNeverSaysWhy() {
    var reason = "Invented words about a move";
    assertThat(
            Stream.of(
                    new ReminderDates.Wish("5/1/2027", reason, FIRST, LAST),
                    new RequestRows.Pause(FIRST, reason, true),
                    new OpenedRequest.Reminders(
                        1,
                        4,
                        Instant.EPOCH,
                        null,
                        null,
                        FIRST,
                        reason,
                        null,
                        null,
                        null,
                        true,
                        true))
                .map(Object::toString))
        .noneMatch(text -> text.contains("Invented"));
  }
}
