package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThatCode;

import com.filesacross.transfers.requests.DeliveryWork;
import java.time.Clock;
import org.junit.jupiter.api.Test;

class DeliveryScheduleTest {

  /**
   * What the schedule runs never throws, also no Error. Otherwise it would never run again, and
   * everything that was sent would stay as it is until the next start.
   */
  @Test
  void aRunThatFailsIsNotTheLastOne() {
    for (var why : new Throwable[] {new IllegalStateException("x"), new StackOverflowError()}) {
      var schedule =
          new DeliverySchedule(
              new DeliveryWork(null, null, null, null, null, null, null, Clock.systemUTC()) {
                @Override
                public void runDue() {
                  if (why instanceof Error error) {
                    throw error;
                  }
                  throw (RuntimeException) why;
                }
              });
      assertThatCode(schedule::run).doesNotThrowAnyException();
    }
  }
}
