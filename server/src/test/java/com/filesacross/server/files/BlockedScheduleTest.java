package com.filesacross.server.files;

import static org.assertj.core.api.Assertions.assertThatCode;

import com.filesacross.core.files.BlockedFiles;
import java.time.Clock;
import org.junit.jupiter.api.Test;

class BlockedScheduleTest {

  /**
   * What the schedule runs never throws, also no Error. Otherwise no blocked file would ever be
   * moved or deleted again until the next start.
   */
  @Test
  void aRunThatFailsIsNotTheLastOne() {
    for (var why : new Throwable[] {new IllegalStateException("x"), new StackOverflowError()}) {
      var schedule =
          new BlockedSchedule(
              new BlockedFiles(null, null, null, null, null, Clock.systemUTC()) {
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
