package com.filesacross.server.config;

import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import java.time.Clock;

/** The one clock. Everything that needs "now" or "today" asks for it, so that tests can set it. */
public class ClockProducer {

  @Produces
  @Singleton
  Clock clock() {
    return shared();
  }

  /** Only for the commands that run without the server. */
  public static Clock shared() {
    return Clock.systemUTC();
  }
}
