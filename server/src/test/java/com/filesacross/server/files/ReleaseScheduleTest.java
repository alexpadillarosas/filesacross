package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThatCode;

import com.filesacross.transfers.requests.ReleaseWork;
import java.time.Clock;
import org.junit.jupiter.api.Test;

class ReleaseScheduleTest {

  /**
   * What the schedule runs never throws, also no Error. Otherwise it would never run again, and no
   * practice would get what was sent until the next start.
   */
  @Test
  void aRunThatFailsIsNotTheLastOne() {
    for (var why : new Throwable[] {new IllegalStateException("x"), new StackOverflowError()}) {
      var schedule =
          new ReleaseSchedule(
              new ReleaseWork(null, null, null, null, null, null, null, null, Clock.systemUTC()) {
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
