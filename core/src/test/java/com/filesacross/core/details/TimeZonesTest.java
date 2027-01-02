package com.filesacross.core.details;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TimeZonesTest {

  @Test
  void eachOneExistsOnce() {
    assertThat(ZoneId.getAvailableZoneIds()).containsAll(TimeZones.ALL);
    assertThat(TimeZones.ALL).doesNotHaveDuplicates();
  }

  @Test
  void theUsualOneOfEachStateCanBeChosen() {
    assertThat(TimeZones.ALL)
        .containsAll(
            Arrays.stream(AustralianState.values()).map(AustralianState::usualTimeZone).toList());
  }

  /** DAYLIGHT_SAVING: only one of the two changes its clocks. */
  @ParameterizedTest
  @CsvSource({
    "QLD, 2027-01-15T02:00:00Z, 2027-01-15T12:00",
    "QLD, 2027-07-15T02:00:00Z, 2027-07-15T12:00",
    "NSW, 2027-01-15T02:00:00Z, 2027-01-15T13:00",
    "NSW, 2027-07-15T02:00:00Z, 2027-07-15T12:00"
  })
  void theClocksOfAStateAreRight(AustralianState state, Instant moment, String local) {
    assertThat(moment.atZone(ZoneId.of(state.usualTimeZone())).toLocalDateTime())
        .hasToString(local);
  }
}
