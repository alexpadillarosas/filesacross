package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import org.junit.jupiter.api.Test;

class RunningTriesTest {

  private final RunningTries running = new RunningTries();

  /** Each one runs inside the one before, so all of them run at the same moment. */
  private String nested(int count) {
    return count == 0 ? "done" : running.run(new byte[] {1}, () -> nested(count - 1));
  }

  @Test
  void fiveOfOneAddressRunAtOnceAndNotSix() {
    assertThat(nested(5)).isEqualTo("done");
    assertThatThrownBy(() -> nested(6)).isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void anotherAddressHasItsOwnPlaces() {
    running.run(
        new byte[] {2}, () -> running.run(new byte[] {2}, () -> assertThat(nested(5)).isNotNull()));
  }

  @Test
  void nothingIsKeptAfterwardsWhateverHappened() {
    assertThatThrownBy(() -> nested(6)).isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() ->
            running.run(
                new byte[] {3},
                () -> {
                  throw new IllegalStateException("invented");
                }))
        .hasMessage("invented");
    assertThat(running.addresses()).isZero();
    assertThat(nested(5)).isEqualTo("done");
  }
}
