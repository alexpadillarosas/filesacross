package com.filesacross.server.files;

import com.filesacross.core.log.ErrorSummary;
import com.filesacross.transfers.requests.ReleaseWork;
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
 * Releases what passed every check to its practice, in a thread of its own: copying a large file
 * takes long, and nothing else may wait for it.
 */
@ApplicationScoped
public class ReleaseSchedule {

  private static final Logger LOG = Logger.getLogger(ReleaseSchedule.class);

  private static final Duration PAUSE = Duration.ofSeconds(30);

  /**
   * Longer than one release may wait for a lock. A copy that is cut off is made again: the next
   * server finds the Delivery once the time of this run is over.
   */
  static final Duration LONGEST_STOP = Duration.ofSeconds(7);

  private final ScheduledExecutorService thread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("releases").factory());

  private final ReleaseWork work;

  ReleaseSchedule(ReleaseWork work) {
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
      LOG.errorf("Releasing what was sent failed: %s", ErrorSummary.of(e));
    }
  }

  void stop(@Observes ShutdownEvent event) throws InterruptedException {
    work.stop();
    // Leaves what is open between two rounds to the next server.
    thread.execute(this::run);
    thread.shutdown();
    if (!thread.awaitTermination(LONGEST_STOP.toMillis(), TimeUnit.MILLISECONDS)) {
      thread.shutdownNow();
    }
  }
}
