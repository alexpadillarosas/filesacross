package com.filesacross.server.web;

import com.filesacross.core.signin.Networks;
import jakarta.enterprise.context.ApplicationScoped;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * How often visitors from one address may call in a minute. Everybody in a waiting room shares one
 * address, and fifty open forms ask 600 times already, so this is twice as many. It only keeps a
 * flood away from the database, which Staff need too. Around the end of a minute, up to twice as
 * many can come within a shorter time, which does no harm.
 *
 * <p>It is no setting, because reading one takes the connection that this protects. Everything is
 * in memory, and always takes the same room, however many addresses call: two of them can share a
 * counter, and only the key, which is a new one with each start, says which ones do.
 */
@ApplicationScoped
class CallLimit {

  static final int CALLS_PER_MINUTE = 1200;

  private static final int COUNTERS = 1 << 16;
  private static final int MINUTE = 60_000;

  private final Mac hash = newHash();
  private final Clock clock;

  private short[] counters = new short[COUNTERS];
  private long minute;

  CallLimit(Clock clock) {
    this.clock = clock;
  }

  private static Mac newHash() {
    var key = new byte[32];
    new SecureRandom().nextBytes(key);
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac;
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException(e); // every Java has it, and accepts every such key
    }
  }

  /** So many seconds later, everybody can call again. */
  long secondsUntilNext() {
    return (MINUTE - Math.floorMod(clock.millis(), MINUTE) + 999) / 1000;
  }

  /** Counts this call. False when there were too many before it in this minute. */
  synchronized boolean allows(InetAddress address) {
    var now = Math.floorDiv(clock.millis(), MINUTE);
    if (now != minute) {
      minute = now;
      counters = new short[COUNTERS];
    }
    var counter = ByteBuffer.wrap(hash.doFinal(Networks.bytesOf(address))).getInt() & COUNTERS - 1;
    if (counters[counter] >= CALLS_PER_MINUTE) {
      return false;
    }
    counters[counter]++;
    return true;
  }

  /** For tests, which all call within the same minute. */
  synchronized void forget() {
    counters = new short[COUNTERS];
  }
}
