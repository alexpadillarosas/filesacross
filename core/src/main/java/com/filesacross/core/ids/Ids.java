package com.filesacross.core.ids;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.UUID;

/** Makes the IDs of everything inside the system: UUIDv7, which sort by the time they were made. */
public final class Ids {

  private static final SecureRandom RANDOM = new SecureRandom();

  private Ids() {}

  /** The lowest one of this moment, so that others can be compared with it. */
  public static UUID first(Instant at) {
    return new UUID(at.toEpochMilli() << 16 | 0x7000L, Long.MIN_VALUE);
  }

  /** When it was made, to the millisecond. */
  public static Instant madeAt(UUID id) {
    return Instant.ofEpochMilli(id.getMostSignificantBits() >>> 16);
  }

  public static UUID next(Instant now) {
    var timeAndVersion = now.toEpochMilli() << 16 | 0x7000L | RANDOM.nextInt(0x1000);
    var variant = RANDOM.nextLong() >>> 2 | Long.MIN_VALUE;
    return new UUID(timeAndVersion, variant);
  }
}
