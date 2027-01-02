package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import org.junit.jupiter.api.Test;

class RunningTriesTest {

  private final RunningTries<Integer> running = new RunningTries<>(5);

  /** Each one runs inside the one before, so all of them run at the same moment. */
  private String nested(int count) {
    return count == 0 ? "done" : running.run(1, () -> nested(count - 1));
  }

  @Test
  void fiveOfOneAddressRunAtOnceAndNotSix() {
    assertThat(nested(5)).isEqualTo("done");
    assertThatThrownBy(() -> nested(6)).isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void anotherAddressHasItsOwnPlaces() {
    running.run(2, () -> running.run(2, () -> assertThat(nested(5)).isNotNull()));
  }

  @Test
  void nothingIsKeptAfterwardsWhateverHappened() {
    assertThatThrownBy(() -> nested(6)).isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() ->
            running.run(
                3,
                () -> {
                  throw new IllegalStateException("invented");
                }))
        .hasMessage("invented");
    assertThat(running.keys()).isZero();
    assertThat(nested(5)).isEqualTo("done");
  }
}
