package com.filesacross.server.testing;

import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Singleton;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Takes the place of the shared clock in tests. It runs normally until a test sets it. */
@Alternative
@Priority(1)
@Singleton
public class TestClock extends Clock {

  private volatile Instant stopped;

  public void stopAt(Instant moment) {
    stopped = moment;
  }

  public void forward(Duration time) {
    stopped = instant().plus(time);
  }

  public void runNormally() {
    stopped = null;
  }

  @Override
  public Instant instant() {
    var moment = stopped;
    return moment == null ? Clock.systemUTC().instant() : moment;
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return Clock.fixed(instant(), zone);
  }
}
