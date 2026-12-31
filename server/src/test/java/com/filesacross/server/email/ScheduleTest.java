package com.filesacross.server.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.outside.OutsideWork;
import com.filesacross.transfers.requests.ChangeWork;
import com.filesacross.transfers.requests.EntryMoves;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.Reminders;
import com.filesacross.transfers.requests.Sendings;
import io.quarkus.runtime.LaunchMode;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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

  private static ChangeWork noChanges() {
    return new ChangeWork(null, null, null, null, Clock.systemUTC()) {
      @Override
      public void runDue() {}
    };
  }

  private static Reminders noReminders() {
    return new Reminders(null, null, null, null, null, null, Clock.systemUTC()) {
      @Override
      public void runDue() {}
    };
  }

  private static OutsideWork noOutside() {
    return new OutsideWork(null, null, Clock.systemUTC());
  }

  private static EntryMoves noMoves() {
    return new EntryMoves(null, null, null, Clock.systemUTC());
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
    var schedule =
        new Schedule(
            noSendings(),
            noEmails(),
            null,
            noChanges(),
            noReferences(),
            noOutside(),
            noMoves(),
            noReminders());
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
    var schedule =
        new Schedule(
            noSendings(),
            noEmails(),
            null,
            noChanges(),
            noReferences(),
            noOutside(),
            noMoves(),
            noReminders());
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
    var schedule =
        new Schedule(
            noSendings(),
            noEmails(),
            null,
            noChanges(),
            noReferences(),
            noOutside(),
            noMoves(),
            noReminders());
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

  /**
   * Its store can be slow, and there can be many reminders. A code for somebody who waits must
   * leave meanwhile.
   */
  @Test
  void theLogOutsideTheDatabaseAndTheRemindersKeepNothingElseBack() throws InterruptedException {
    // Each by its name, because some of them come again while the test waits.
    var others =
        Stream.of("sendings", "emails", "reports", "references", "changes", "moves")
            .collect(Collectors.toMap(name -> name, _ -> new CountDownLatch(1)));
    var isWriting = new CountDownLatch(1);
    var areReminding = new CountDownLatch(1);
    var finished = new AtomicBoolean();
    var stopped = new CountDownLatch(1);
    var outside =
        new OutsideWork(null, null, Clock.systemUTC()) {
          @Override
          public void runDue() {
            isWriting.countDown();
            try {
              stopped.await();
              Thread.sleep(200);
              finished.set(true);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }

          @Override
          public void stop() {
            stopped.countDown();
          }
        };
    var emails =
        new EmailWorker(null, null, null, null, null, null, null, null, Clock.systemUTC()) {
          @Override
          public void sendDue() {
            await(isWriting);
            await(areReminding);
            others.get("emails").countDown();
          }

          @Override
          public void readReports() {
            await(isWriting);
            others.get("reports").countDown();
          }
        };
    var references =
        new ReferenceWork(null, null, null, null, Clock.systemUTC()) {
          @Override
          public void runDue() {
            await(isWriting);
            others.get("references").countDown();
          }
        };
    var sendings =
        new Sendings(null, null, null, null, null, Clock.systemUTC()) {
          @Override
          public void runDue() {
            others.get("sendings").countDown();
          }
        };
    var cleanUp =
        new CleanUp(null, null, null, null, null, null, null, null, null, null) {
          @Override
          public void runDue() {}
        };
    var changes =
        new ChangeWork(null, null, null, null, Clock.systemUTC()) {
          @Override
          public void runDue() {
            await(isWriting);
            others.get("changes").countDown();
          }
        };
    var moves =
        new EntryMoves(null, null, null, Clock.systemUTC()) {
          @Override
          public void runDue() {
            await(isWriting);
            others.get("moves").countDown();
          }
        };
    var remindersStopped = new CountDownLatch(1);
    var remindersFinished = new AtomicBoolean();
    var reminders =
        new Reminders(null, null, null, null, null, null, Clock.systemUTC()) {
          @Override
          public void runDue() {
            areReminding.countDown();
            await(remindersStopped);
            remindersFinished.set(true);
          }

          @Override
          public void stop() {
            remindersStopped.countDown();
          }
        };
    var schedule =
        new Schedule(sendings, emails, cleanUp, changes, references, outside, moves, reminders);
    schedule.start(null, LaunchMode.NORMAL);
    for (var each : others.entrySet()) {
      assertThat(each.getValue().await(10, TimeUnit.SECONDS)).as(each.getKey()).isTrue();
    }
    // On some mornings there are many, and these had not even ended their first run.
    assertThat(areReminding.await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(remindersFinished).isFalse();
    schedule.stop(null);
    assertThat(finished).isTrue();
    assertThat(remindersFinished).isTrue();
  }

  private static void await(CountDownLatch moment) {
    try {
      moment.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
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
    var outsideStopped = new AtomicBoolean();
    var outside =
        new OutsideWork(null, null, Clock.systemUTC()) {
          @Override
          public void stop() {
            outsideStopped.set(true);
          }
        };
    var changesStopped = new AtomicBoolean();
    var changes =
        new ChangeWork(null, null, null, null, Clock.systemUTC()) {
          @Override
          public void stop() {
            changesStopped.set(true);
          }
        };
    var movesStopped = new AtomicBoolean();
    var moves =
        new EntryMoves(null, null, null, Clock.systemUTC()) {
          @Override
          public void stop() {
            movesStopped.set(true);
          }
        };
    var remindersStopped = new AtomicBoolean();
    var reminders =
        new Reminders(null, null, null, null, null, null, Clock.systemUTC()) {
          @Override
          public void stop() {
            remindersStopped.set(true);
          }
        };
    var schedule =
        new Schedule(sendings, worker, null, changes, references, outside, moves, reminders);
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
    assertThat(changesStopped).isTrue();
    assertThat(movesStopped).isTrue();
    assertThat(referencesStopped).isTrue();
    assertThat(outsideStopped).isTrue();
    assertThat(remindersStopped).isTrue();
  }
}
