package com.filesacross.transfers.requests;

import com.filesacross.core.TemporarilyUnavailableException;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * How often one link can make the store of incoming files be asked in a minute without sending
 * anything new. A signature that was given takes one off, so whoever really sends many small files
 * never gets here. It stops only a program that asks the same again and again.
 *
 * <p>Only in memory, and forgotten each minute, as the limit for the calls from one address.
 */
final class StoreQuestions {

  static final int PER_MINUTE = 60;

  private static final long MINUTE = Duration.ofMinutes(1).toMillis();

  private final Clock clock;
  private final Map<UUID, Integer> asked = new HashMap<>();
  private long minute;

  StoreQuestions(Clock clock) {
    this.clock = clock;
  }

  /** Counts one, or refuses it. The page tries it again later. */
  synchronized void ask(UUID link) {
    forgetOldOnes();
    var count = asked.getOrDefault(link, 0);
    if (count >= PER_MINUTE) {
      throw new TemporarilyUnavailableException("One link asks about its uploads too often");
    }
    asked.put(link, count + 1);
  }

  synchronized void gaveSignature(UUID link) {
    forgetOldOnes();
    asked.computeIfPresent(link, (_, count) -> count == 1 ? null : count - 1);
  }

  private void forgetOldOnes() {
    var now = Math.floorDiv(clock.millis(), MINUTE);
    if (now != minute) {
      minute = now;
      asked.clear();
    }
  }
}
