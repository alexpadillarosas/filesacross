package com.filesacross.server.files;

import com.filesacross.core.log.ErrorSummary;
import com.filesacross.transfers.requests.DeliveryWork;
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
 * Looks after what old practices sent, in a thread of its own: neither the store nor a check that
 * takes long may keep their questions back.
 */
@ApplicationScoped
public class DeliverySchedule {

  private static final Logger LOG = Logger.getLogger(DeliverySchedule.class);

  private static final Duration PAUSE = Duration.ofSeconds(30);

  /** Longer than one delivery may wait for a lock. What is cut off, the database undoes. */
  static final Duration LONGEST_STOP = Duration.ofSeconds(7);

  private final ScheduledExecutorService thread =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("deliveries").factory());

  private final DeliveryWork work;

  DeliverySchedule(DeliveryWork work) {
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
      LOG.errorf("Looking after what was sent failed: %s", ErrorSummary.of(e));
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
