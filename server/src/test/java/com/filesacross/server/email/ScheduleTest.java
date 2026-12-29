package com.filesacross.server.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.Sendings;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ScheduleTest {

  private static Sendings noSendings() {
    return new Sendings(null, null, null, null, null, Clock.systemUTC());
  }

  private static ReferenceWork noReferences() {
    return new ReferenceWork(null, null, null, null, Clock.systemUTC());
  }

  private static EmailWorker noEmails() {
    return new EmailWorker(null, null, null, null, null, null, null, null, Clock.systemUTC());
  }

  /**
   * Also after an Error. Otherwise one bad moment of the database would end all emails until the
   * next start.
   */
  @Test
  void workThatFailsIsTriedAgain() throws InterruptedException {
    var schedule = new Schedule(noSendings(), noEmails(), null, noReferences());
    var tries = new CountDownLatch(4);
    schedule.repeat(
        "Invented work",
        () -> {
          tries.countDown();
          if (tries.getCount() == 1) {
            throw new StackOverflowError("invented");
          }
          throw new IllegalStateException("invented");
        },
        Duration.ofMillis(1));
    assertThat(tries.await(10, TimeUnit.SECONDS)).isTrue();
    schedule.stop(null);
  }

  @Test
  void stoppingWaitsForTheWorkUnderWay() throws InterruptedException {
    var schedule = new Schedule(noSendings(), noEmails(), null, noReferences());
    var started = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    schedule.repeat(
        "Invented work",
        () -> {
          started.countDown();
          try {
            Thread.sleep(200);
            finished.countDown();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        },
        Duration.ofHours(1));
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
    schedule.stop(null);
    assertThat(finished.getCount()).isZero();
  }

  /** Somebody waits for the code that the second one sends. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theSecondThreadGoesOnWhileTheFirstIsBusyAndStoppingWaitsForBoth(boolean isFirstSlower)
      throws InterruptedException {
    var schedule = new Schedule(noSendings(), noEmails(), null, noReferences());
    var busy = new CountDownLatch(1);
    var beside = new CountDownLatch(3);
    var stopping = new CountDownLatch(1);
    var finished = new CountDownLatch(2);
    Consumer<Boolean> finish =
        isSlower -> {
          try {
            stopping.await();
            Thread.sleep(isSlower ? 600 : 50);
            finished.countDown();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        };
    schedule.repeat(
        "Invented work",
        () -> {
          busy.countDown();
          finish.accept(isFirstSlower);
        },
        Duration.ofHours(1));
    assertThat(busy.await(10, TimeUnit.SECONDS)).isTrue();
    schedule.repeatBeside(
        "Other invented work",
        () -> {
          beside.countDown();
          if (beside.getCount() == 0) {
            finish.accept(!isFirstSlower);
          }
        },
        Duration.ofMillis(1));
    assertThat(beside.await(10, TimeUnit.SECONDS)).isTrue();
    stopping.countDown();
    schedule.stop(null);
    assertThat(finished.getCount()).isZero();
  }

  /** The worker hears of it before the wait for it begins. */
  @Test
  void stoppingTellsTheWorkerFirst() throws InterruptedException {
    var stopped = new AtomicBoolean();
    var sendingsStopped = new AtomicBoolean();
    var sendings =
        new Sendings(null, null, null, null, null, Clock.systemUTC()) {
          @Override
          public void stop() {
            sendingsStopped.set(true);
          }
        };
    var referencesStopped = new AtomicBoolean();
    var references =
        new ReferenceWork(null, null, null, null, Clock.systemUTC()) {
          @Override
          public void stop() {
            referencesStopped.set(true);
          }
        };
    var worker =
        new EmailWorker(null, null, null, null, null, null, null, null, Clock.systemUTC()) {
          @Override
          public void stop() {
            stopped.set(true);
          }
        };
    var schedule = new Schedule(sendings, worker, null, references);
    var started = new CountDownLatch(1);
    schedule.repeat(
        "Invented work",
        () -> {
          started.countDown();
          while (!stopped.get()) {
            Thread.onSpinWait();
          }
        },
        Duration.ofHours(1));
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
    schedule.stop(null);
    assertThat(stopped).isTrue();
    assertThat(sendingsStopped).isTrue();
    assertThat(referencesStopped).isTrue();
  }
}
