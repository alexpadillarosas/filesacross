package com.filesacross.core.signin;

import com.filesacross.core.TemporarilyUnavailableException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Lets each visitor address have only a few tries running at the same moment, so that one address
 * leaves places for the others. Only in memory, and only while a try runs: there are never more
 * entries than running requests.
 */
final class RunningTries {

  static final int AT_ONCE = 5;

  private final Map<ByteBuffer, Integer> running = new ConcurrentHashMap<>();

  /**
   * @param addressKey from {@link Tries#keyOf(java.net.InetAddress)}
   */
  <T> T run(byte[] addressKey, Supplier<T> work) {
    var key = ByteBuffer.wrap(addressKey);
    var number = new int[1];
    running.compute(
        key,
        (_, count) -> {
          number[0] = count == null ? 1 : count + 1;
          return number[0] > AT_ONCE ? count : Integer.valueOf(number[0]);
        });
    if (number[0] > AT_ONCE) {
      throw new TemporarilyUnavailableException("Too many tries of one address are running");
    }
    try {
      return work.get();
    } finally {
      running.computeIfPresent(key, (_, count) -> count == 1 ? null : count - 1);
    }
  }

  int addresses() {
    return running.size();
  }
}
