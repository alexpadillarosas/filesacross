package com.filesacross.core.files;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class IncomingStateTest {

  /**
   * Whatever ends a link or a Request gives up what was not released. What a practice has received
   * never goes that way.
   */
  @ParameterizedTest
  @CsvSource({
    "UPLOADING, true",
    "SCANNING, true",
    "CHECKING, true",
    "NEEDS_CONFIRMATION, true",
    "CLEARED, true",
    "PASSED, false",
    "REMOVING, false"
  })
  void whatAPracticeHasDoesNotEndWithTheLink(IncomingState state, boolean ends) {
    assertThat(state.endsWithItsSubject()).isEqualTo(ends);
  }

  /** So that a new state gets a line above. */
  @ParameterizedTest
  @EnumSource(IncomingState.class)
  void noOtherStateIsKnown(IncomingState state) {
    assertThat(state.name())
        .isIn(
            "UPLOADING",
            "SCANNING",
            "CHECKING",
            "NEEDS_CONFIRMATION",
            "CLEARED",
            "PASSED",
            "REMOVING");
  }
}
