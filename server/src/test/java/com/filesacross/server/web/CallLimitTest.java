package com.filesacross.server.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.server.testing.TestClock;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CallLimitTest {

  private final TestClock clock = new TestClock();
  private final CallLimit calls = new CallLimit(clock);

  @BeforeEach
  void atTheBeginningOfAMinute() {
    clock.stopAt(Instant.parse("2026-12-24T01:00:00Z"));
  }

  private int allowed(String address, int times) {
    var count = 0;
    for (var time = 0; time < times; time++) {
      count += calls.allows(InetAddress.ofLiteral(address)) ? 1 : 0;
    }
    return count;
  }

  /** A waiting room has fifty forms open, and each asks twelve times a minute. As much is left. */
  @Test
  void everybodyBehindOneAddressCanGoOn() {
    assertThat(allowed("192.0.2.1", 2 * 50 * 12)).isEqualTo(1200);
    assertThat(allowed("192.0.2.1", 5)).isZero();
    clock.forward(Duration.ofMinutes(1).minusMillis(1));
    assertThat(allowed("192.0.2.1", 1)).isZero();
    clock.forward(Duration.ofMillis(1));
    assertThat(allowed("192.0.2.1", 1300)).isEqualTo(1200);
  }

  /** One IPv6 connection has more addresses than anybody could count. */
  @Test
  void aNetworkOfIpv6CountsAsOne() {
    assertThat(allowed("2001:db8:1:1::1", 800)).isEqualTo(800);
    assertThat(allowed("2001:db8:1:1:ffff::2", 800)).isEqualTo(400);
  }

  @Test
  void itSaysWhenTheNextMinuteBegins() {
    assertThat(calls.secondsUntilNext()).isEqualTo(60);
    clock.forward(Duration.ofSeconds(59).plusMillis(1));
    assertThat(calls.secondsUntilNext()).isEqualTo(1);
  }

  /**
   * Which addresses share a counter depends on a key that nobody knows, so nobody can look for one
   * that stops a chosen other one.
   */
  @Test
  void anotherStartSharesOtherCounters() {
    assertThat(sharing(calls)).isNotEqualTo(sharing(new CallLimit(clock)));
  }

  /** Those of many addresses that share a counter with one that is full. */
  private static java.util.Set<Integer> sharing(CallLimit limit) {
    for (var one = 0; one < 200; one++) {
      var full = InetAddress.ofLiteral("192.0.2." + one);
      for (var time = 0; time < CallLimit.CALLS_PER_MINUTE; time++) {
        limit.allows(full);
      }
    }
    var stopped = new java.util.HashSet<Integer>();
    for (var one = 0; one < 1 << 16; one++) {
      if (!limit.allows(InetAddress.ofLiteral("10.0." + (one >> 8) + "." + (one & 255)))) {
        stopped.add(one);
      }
    }
    assertThat(stopped).isNotEmpty();
    return stopped;
  }

  /** Two can share a counter, so this doesn't ask for all of them. */
  @Test
  void nearlyNoOtherAddressIsStopped() {
    allowed("192.0.2.1", 1300);
    var stopped = 0;
    for (var last = 0; last < 256; last++) {
      stopped += allowed("198.51.100." + last, 1) == 0 ? 1 : 0;
    }
    assertThat(stopped).isLessThan(5);
  }

  @Test
  void manyAtOnceAreCountedOneByOne() {
    var count = new AtomicInteger();
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var caller = 0; caller < 50; caller++) {
        callers.submit(() -> count.addAndGet(allowed("192.0.2.1", 40)));
      }
    }
    assertThat(count).hasValue(1200);
  }
}
