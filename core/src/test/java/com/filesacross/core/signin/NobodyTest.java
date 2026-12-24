package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.encryption.SecretBox;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class NobodyTest {

  private final CountDownLatch asked = new CountDownLatch(1);
  private final CountDownLatch answers = new CountDownLatch(1);
  private final SecretBox slow =
      new SecretBox() {
        @Override
        public byte[] close(byte[] secret, UUID owner) {
          asked.countDown();
          try {
            answers.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return secret;
        }

        @Override
        public byte[] open(byte[] closed, UUID owner) {
          return closed;
        }
      };
  private final Nobody nobody =
      new Nobody(slow, new Passwords(), Clock.systemUTC(), Duration.ofMillis(50));

  @Test
  void nobodyWaitsLongWhileTheFirstOneIsStillBeingMade() throws Exception {
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = callers.submit(nobody::get);
      asked.await();
      assertThatThrownBy(nobody::get).isInstanceOf(TemporarilyUnavailableException.class);

      answers.countDown();
      // Only then ask again, because a busy computer can need longer than the short wait above.
      var made = first.get();
      assertThat(nobody.get()).isSameAs(made);
    }
  }

  @Test
  void anInterruptionIsKept() {
    Thread.currentThread().interrupt();
    assertThatThrownBy(nobody::get).isInstanceOf(TemporarilyUnavailableException.class);
    assertThat(Thread.interrupted()).isTrue();
  }
}
