package com.filesacross.server.files;

import com.filesacross.core.files.BlockedFiles;
import com.filesacross.core.log.ErrorSummary;
import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jboss.logging.Logger;

/**
 * Moves and ends blocked files in a thread of its own: a link that was given out just before works
 * until the file is moved, so no other copy or removal may hold that up.
 */
@ApplicationScoped
public class BlockedSchedule {

  private static final Logger LOG = Logger.getLogger(BlockedSchedule.class);

  /** When nobody wakes it, such as after a stop. */
  private static final Duration PAUSE = Duration.ofSeconds(10);

  /** A move that is cut off is made again by the next server. */
  static final Duration LONGEST_STOP = Duration.ofSeconds(7);

  private final ScheduledExecutorService thread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("blocked").factory());

  private final BlockedFiles work;
  private volatile boolean isRunning;

  BlockedSchedule(BlockedFiles work) {
    this.work = work;
  }

  /** Tests call the work themselves, at the moment that they choose. */
  void start(@Observes StartupEvent event, LaunchMode mode) {
    if (mode != LaunchMode.TEST) {
      isRunning = true;
      thread.scheduleWithFixedDelay(this::run, 0, PAUSE.toMillis(), TimeUnit.MILLISECONDS);
    }
  }

  /** Somebody has just blocked files. Call it after their transaction. */
  public void wake() {
    if (isRunning) {
      try {
        thread.execute(this::run);
      } catch (RejectedExecutionException _) {
        // The server stops. The next one finds them.
      }
    }
  }

  void run() {
    try {
      work.runDue();
    } catch (Throwable e) {
      // An Error too: without this, the work would never run again.
      LOG.errorf("Moving blocked files failed: %s", ErrorSummary.of(e));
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
