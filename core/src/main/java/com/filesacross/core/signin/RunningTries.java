package com.filesacross.core.signin;

import com.filesacross.core.TemporarilyUnavailableException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Lets each visitor address, or each practice, have only a few slow requests running at the same
 * moment, so that one of them leaves places for the others. Only in memory, and only while a
 * request runs: there are never more entries than running requests.
 *
 * @param <K> whose requests are counted together
 */
public final class RunningTries<K> {

  private final Map<K, Integer> running = new ConcurrentHashMap<>();
  private final int atOnce;

  public RunningTries(int atOnce) {
    this.atOnce = atOnce;
  }

  /** Nothing waits here: one too many is refused at once, before it takes anything. */
  public <T> T run(K key, Supplier<T> work) {
    var number = new int[1];
    running.compute(
        key,
        (_, count) -> {
          number[0] = count == null ? 1 : count + 1;
          return number[0] > atOnce ? count : Integer.valueOf(number[0]);
        });
    if (number[0] > atOnce) {
      throw new TemporarilyUnavailableException("Too many requests of one kind are running");
    }
    try {
      return work.get();
    } finally {
      running.computeIfPresent(key, (_, count) -> count == 1 ? null : count - 1);
    }
  }

  int keys() {
    return running.size();
  }
}
