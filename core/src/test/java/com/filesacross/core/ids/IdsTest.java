package com.filesacross.core.ids;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

class IdsTest {

  private static final Instant NOW = Instant.parse("2026-12-24T01:02:03.456Z");

  @Test
  void areVersion7AndHoldTheTime() {
    var id = Ids.next(NOW);

    assertThat(id.version()).isEqualTo(7);
    assertThat(id.variant()).isEqualTo(2);
    assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
  }

  @Test
  void sortByTimeAndAreNeverTheSame() {
    assertThat(Ids.next(NOW).toString()).isLessThan(Ids.next(NOW.plusMillis(1)).toString());
    var made = new HashSet<>();
    for (var count = 0; count < 1000; count++) {
      made.add(Ids.next(NOW));
    }
    assertThat(made).hasSize(1000);
  }
}
