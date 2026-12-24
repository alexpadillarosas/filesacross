package com.filesacross.server.architecture.broken.server;

import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Calendar;
import java.util.Date;
import software.amazon.invented.InventedClient;

/** Breaks two rules on purpose: AWS outside the adapters, and time without the shared clock. */
public class BrokenServer {

  InventedClient client;

  Object[] readsTheTimeItself() {
    return new Object[] {
      Instant.now(),
      LocalDate.now(ZoneId.of("Australia/Sydney")),
      LocalDateTime.now(),
      Clock.systemUTC(),
      InstantSource.system(),
      System.currentTimeMillis(),
      Calendar.getInstance(),
      new Date()
    };
  }

  Object usesTheSharedClock(Clock clock) {
    return LocalDate.now(clock);
  }
}
