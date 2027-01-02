package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PasswordsTest {

  private static final String INVENTED = "an invented password";

  private final Passwords passwords = new Passwords();

  @Test
  void usesTheValuesOfOwaspAndANewSaltEachTime() {
    var first = passwords.hash(INVENTED);

    assertThat(first).startsWith("$argon2id$v=19$m=19456,t=2,p=1$").doesNotContain(INVENTED);
    assertThat(passwords.hash(INVENTED)).isNotEqualTo(first);
    assertThat(passwords.matches(INVENTED, first)).isTrue();
    assertThat(passwords.matches(INVENTED + " ", first)).isFalse();
    assertThat(passwords.matches("", first)).isFalse();
  }

  /** A known answer of the reference program, with other values than ours. */
  @Test
  void isRealArgon2AndReadsTheValuesOfTheStoredHash() {
    var base64 = Base64.getEncoder().withoutPadding();
    var stored =
        "$argon2id$v=19$m=65536,t=2,p=1$"
            + base64.encodeToString("somesalt".getBytes())
            + "$"
            + base64.encodeToString(
                HexFormat.of()
                    .parseHex("09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7"));

    assertThat(passwords.matches("password", stored)).isTrue();
    assertThat(passwords.matches("passwort", stored)).isFalse();
  }

  @Test
  void anUnknownFormIsAnErrorAndNotAWrongPassword() {
    assertThatThrownBy(() -> passwords.matches(INVENTED, "$2b$10$invented"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("invented");
  }

  @Test
  void theSameLettersTypedInTwoWaysAreTheSamePassword() {
    var stored = passwords.hash("caf\u00e9 invented");

    assertThat(passwords.matches("cafe\u0301 invented", stored)).isTrue();
    assertThat(Passwords.lengthOf("cafe\u0301")).isEqualTo(4);
    assertThat(Passwords.lengthOf("\uD83D\uDE00")).isEqualTo(1);
  }

  @Test
  void aLengthAboveTheLimitIsTooLong() {
    assertThat(Passwords.isTooLong("a".repeat(128))).isFalse();
    assertThat(Passwords.isTooLong("\uD83D\uDE00".repeat(128))).isFalse();
    assertThat(Passwords.isTooLong("a".repeat(129))).isTrue();
    assertThat(Passwords.isTooLong("a".repeat(5_000_000))).isTrue();
  }

  @Test
  void onlyAFewAreHashedAtOnceAndTheOthersWait() throws Exception {
    var running = new AtomicInteger();
    var most = new AtomicInteger();
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var count = 0; count < 12; count++) {
        callers.submit(() ->
            passwords.withPlace(() -> {
              most.accumulateAndGet(running.incrementAndGet(), Math::max);
              pause();
              return running.decrementAndGet();
            }));
      }
    }
    assertThat(most).hasValue(3);
  }

  private static void pause() {
    try {
      Thread.sleep(20);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  void givesUpWhenTheWaitIsTooLong() throws Exception {
    var impatient = new Passwords(Duration.ofMillis(50));
    var release = new CountDownLatch(1);
    var taken = new CountDownLatch(3);
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      for (var count = 0; count < 3; count++) {
        callers.submit(() ->
            impatient.withPlace(() -> {
              taken.countDown();
              try {
                return release.await(10, java.util.concurrent.TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                return false;
              }
            }));
      }
      taken.await();
      assertThatThrownBy(() -> impatient.hash(INVENTED))
          .isInstanceOf(TemporarilyUnavailableException.class);
      release.countDown();
    }
    assertThat(impatient.hash(INVENTED)).startsWith("$argon2id$");
  }

  @Test
  void anInterruptionIsKept() {
    Thread.currentThread().interrupt();
    assertThatThrownBy(() -> passwords.hash(INVENTED))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThat(Thread.interrupted()).isTrue();
  }
}
