package com.filesacross.server.email;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.transfers.requests.Sendings;
import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jboss.logging.Logger;

/**
 * Runs the work that nobody waits for, one after the other in one thread. What is due stands in the
 * database, so nothing is lost when the server stops.
 */
@ApplicationScoped
public class Schedule {

  private static final Logger LOG = Logger.getLogger(Schedule.class);

  /** Time for the email that is being sent. */
  private static final Duration LONGEST_STOP = Duration.ofSeconds(25);

  private final ScheduledExecutorService thread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("work").factory());

  private final Sendings sendings;
  private final EmailWorker emails;
  private final CleanUp cleanUp;

  Schedule(Sendings sendings, EmailWorker emails, CleanUp cleanUp) {
    this.sendings = sendings;
    this.emails = emails;
    this.cleanUp = cleanUp;
  }

  /** Tests call the work themselves, at the moment that they choose. */
  void start(@Observes StartupEvent event, LaunchMode mode) {
    if (mode != LaunchMode.TEST) {
      // Before the emails, so that what is sent here leaves at once.
      repeat("Sending Requests", sendings::runDue, Duration.ofSeconds(5));
      repeat("Sending emails", emails::sendDue, Duration.ofSeconds(5));
      repeat("Reading reports about emails", emails::readReports, Duration.ofMinutes(1));
      repeat("Cleaning up", cleanUp::runDue, Duration.ofMinutes(1));
    }
  }

  void repeat(String name, Runnable work, Duration pause) {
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
    thread.shutdown();
    if (!thread.awaitTermination(LONGEST_STOP.toSeconds(), TimeUnit.SECONDS)) {
      thread.shutdownNow();
    }
  }
}
