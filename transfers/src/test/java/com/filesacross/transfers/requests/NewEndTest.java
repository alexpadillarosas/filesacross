package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What a new time does to a deadline that was given (Story 6.1). In days from now. */
class NewEndTest {

  private static final Instant NOW = Instant.parse("2026-12-24T01:00:00Z");

  @ParameterizedTest
  @CsvSource({
    // Shorter, and still far away.
    "20, 30, 20",
    "7, 30, 7",
    // Shorter, but never sooner than in 7 days.
    "6, 30, 7",
    "-40, 30, 7",
    // It would have ended sooner anyway, so a shorter time doesn't make it longer.
    "-40, 3, 3",
    "2, 3, 3",
    "3, 3, 3",
    // Longer.
    "30, 20, 30",
    "8, 3, 8",
    // Longer, and then not within the next days.
    "5, 3, 7",
    // What is over is never brought back.
    "30, 0, 0",
    "30, -1, -1",
    "-40, -1, -1"
  })
  void aGivenDeadlineIsNeverMovedTooClose(int wanted, int end, int expected) {
    var next = RequestLifecycle.newEnd(in(wanted), in(end), NOW);
    assertThat(next).isEqualTo(in(expected));

    // Repeated, also later, it changes nothing more.
    assertThat(RequestLifecycle.newEnd(in(wanted), next, NOW)).isEqualTo(next);
    assertThat(RequestLifecycle.newEnd(in(wanted), next, NOW.plus(Duration.ofDays(2))))
        .isEqualTo(next);
  }

  private static Instant in(int days) {
    return NOW.plus(Duration.ofDays(days));
  }
}
