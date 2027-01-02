package com.filesacross.server.files;

import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.server.aws.S3UploadStore;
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
 * Removes incoming files in a thread of its own, because the store can be slow, and no email and no
 * code may wait for that ({@link com.filesacross.server.email.Schedule}).
 */
@ApplicationScoped
public class RemovalSchedule {

  private static final Logger LOG = Logger.getLogger(RemovalSchedule.class);

  /** A file that was given up is asked for within a minute. */
  private static final Duration PAUSE = Duration.ofSeconds(30);

  /** Longer than one question to the store with its wait, so none is cut off. */
  static final Duration LONGEST_STOP = S3UploadStore.LONGEST_QUESTION.plusSeconds(3);

  private final ScheduledExecutorService thread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("removals").factory());

  private final RemovalWork work;

  RemovalSchedule(RemovalWork work) {
    this.work = work;
  }

  /** Tests call the work themselves, at the moment that they choose. */
  void start(@Observes StartupEvent event, LaunchMode mode) {
    if (mode != LaunchMode.TEST) {
      thread.scheduleWithFixedDelay(this::run, 0, PAUSE.toMillis(), TimeUnit.MILLISECONDS);
    }
  }

  void run() {
    try {
      work.runDue();
    } catch (Throwable e) {
      // An Error too: without this, the work would never run again.
      LOG.errorf("Removing incoming files failed: %s", ErrorSummary.of(e));
    }
  }

  void stop(@Observes ShutdownEvent event) throws InterruptedException {
    work.stop();
    thread.shutdown();
    if (!thread.awaitTermination(LONGEST_STOP.toMillis(), TimeUnit.MILLISECONDS)) {
      thread.shutdownNow();
    }
  }
}
