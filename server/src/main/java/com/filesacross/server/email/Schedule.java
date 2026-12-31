package com.filesacross.server.email;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.core.outside.OutsideWork;
import com.filesacross.transfers.requests.ChangeWork;
import com.filesacross.transfers.requests.EntryMoves;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.Reminders;
import com.filesacross.transfers.requests.Sendings;
import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jboss.logging.Logger;

/**
 * Runs the work that nobody waits for, one after the other in one thread. What is due stands in the
 * database, so nothing is lost when the server stops.
 *
 * <p>Typed References have a thread of their own, because somebody waits for that code, and many
 * emails can keep the other one for a minute. So has the log outside the database, because its
 * store can be slow, and no code may wait for that. And so have the reminders of Requests, because
 * on some mornings there are many.
 */
@ApplicationScoped
public class Schedule {

  private static final Logger LOG = Logger.getLogger(Schedule.class);

  /** Time for what is under way, in all threads together. */
  private static final Duration LONGEST_STOP = Duration.ofSeconds(25);

  private final ScheduledExecutorService thread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("work").factory());

  private final ScheduledExecutorService referenceThread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("references").factory());

  private final ScheduledExecutorService outsideThread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("outside").factory());

  private final ScheduledExecutorService reminderThread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("reminders").factory());

  private final Sendings sendings;
  private final EmailWorker emails;
  private final CleanUp cleanUp;
  private final ChangeWork changes;
  private final ReferenceWork references;
  private final OutsideWork outside;
  private final EntryMoves moves;
  private final Reminders reminders;

  Schedule(
      Sendings sendings,
      EmailWorker emails,
      CleanUp cleanUp,
      ChangeWork changes,
      ReferenceWork references,
      OutsideWork outside,
      EntryMoves moves,
      Reminders reminders) {
    this.moves = moves;
    this.reminders = reminders;
    this.outside = outside;
    this.changes = changes;
    this.sendings = sendings;
    this.emails = emails;
    this.cleanUp = cleanUp;
    this.references = references;
  }

  /** Tests call the work themselves, at the moment that they choose. */
  void start(@Observes StartupEvent event, LaunchMode mode) {
    if (mode != LaunchMode.TEST) {
      // Before the emails, so that what is sent here leaves at once.
      repeat("Sending Requests", sendings::runDue, Duration.ofSeconds(5));
      repeat("Sending emails", emails::sendDue, Duration.ofSeconds(5));
      repeat("Moving Requests to another entry", moves::runDue, Duration.ofSeconds(5));
      repeat("Reading reports about emails", emails::readReports, Duration.ofMinutes(1));
      repeat("Looking at changed addresses", changes::runDue, Duration.ofMinutes(1));
      repeat("Cleaning up", cleanUp::runDue, Duration.ofMinutes(1));
      repeatBeside("Looking at References", references::runDue, Duration.ofSeconds(2));
      repeatOutside(
          "Writing the log outside the database", outside::runDue, Duration.ofSeconds(10));
      repeatReminders("Reminding Old Practices", reminders::runDue, Duration.ofMinutes(1));
    }
  }

  void repeat(String name, Runnable work, Duration pause) {
    repeat(thread, name, work, pause);
  }

  /** In the other thread. */
  void repeatBeside(String name, Runnable work, Duration pause) {
    repeat(referenceThread, name, work, pause);
  }

  /** In the third one. */
  void repeatOutside(String name, Runnable work, Duration pause) {
    repeat(outsideThread, name, work, pause);
  }

  /** In the fourth one. */
  void repeatReminders(String name, Runnable work, Duration pause) {
    repeat(reminderThread, name, work, pause);
  }

  private static void repeat(
      ScheduledExecutorService thread, String name, Runnable work, Duration pause) {
    thread.scheduleWithFixedDelay(
        () -> {
          try {
            work.run();
          } catch (Throwable e) {
            // An Error too: without this, the work would never run again.
            LOG.errorf("%s failed: %s", name, ErrorSummary.of(e));
          }
        },
        0,
        pause.toMillis(),
        TimeUnit.MILLISECONDS);
  }

  void stop(@Observes ShutdownEvent event) throws InterruptedException {
    sendings.stop();
    emails.stop();
    changes.stop();
    moves.stop();
    references.stop();
    outside.stop();
    reminders.stop();
    thread.shutdown();
    referenceThread.shutdown();
    outsideThread.shutdown();
    reminderThread.shutdown();
    // All have been told already, so they end at the same time, and this waits for the latest one.
    var end = System.nanoTime() + LONGEST_STOP.toNanos();
    for (var one : List.of(thread, referenceThread, outsideThread, reminderThread)) {
      if (!one.awaitTermination(end - System.nanoTime(), TimeUnit.NANOSECONDS)) {
        one.shutdownNow();
      }
    }
  }
}
