package com.filesacross.server.testing;

import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Singleton;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

/** Takes the place of the shared clock in tests. It runs normally until a test sets it. */
@Alternative
@Priority(1)
@Singleton
public class TestClock extends Clock {

  private volatile Instant stopped;

  /** How often the time is still asked until it moves, and where it stands then. */
  private final AtomicInteger asksLeft = new AtomicInteger();

  private volatile Instant next;

  public void stopAt(Instant moment) {
    next = null;
    stopped = moment;
  }

  /** The time passes while something is under way: it is this moment after so many questions. */
  public void stopAt(Instant moment, int questions, Instant later) {
    stopAt(moment);
    asksLeft.set(questions);
    next = later;
  }

  public void forward(Duration time) {
    stopped = instant().plus(time);
  }

  public void runNormally() {
    next = null;
    stopped = null;
  }

  @Override
  public Instant instant() {
    if (next != null && asksLeft.getAndDecrement() <= 0) {
      stopped = next;
      next = null;
    }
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
