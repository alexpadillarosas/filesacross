package com.filesacross.server.files;

import com.filesacross.core.files.CheckWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.log.ErrorSummary;
import com.filesacross.server.aws.ScanHelper;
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
 * Reads what the virus scanner says, and looks into files, each in a thread of its own: one file
 * can take many minutes, and the results of others mustn't wait for that.
 */
@ApplicationScoped
public class CheckSchedule {

  private static final Logger LOG = Logger.getLogger(CheckSchedule.class);

  /** Somebody looks at the page meanwhile, so it is short. */
  private static final Duration PAUSE = Duration.ofSeconds(5);

  /** Longer than one question to the scanner with its wait, so none is cut off. */
  static final Duration LONGEST_STOP = ScanHelper.LONGEST_QUESTION.plusSeconds(3);

  /** For what is written down after a check was cut off. */
  static final Duration LAST_WORDS = Duration.ofSeconds(3);

  private final ScheduledExecutorService scanning =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("scans").factory());
  private final ScheduledExecutorService checking =
      Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("checks").factory());

  private final ScanWork scans;
  private final CheckWork checks;

  CheckSchedule(ScanWork scans, CheckWork checks) {
    this.scans = scans;
    this.checks = checks;
  }

  /** Tests call the work themselves, at the moment that they choose. */
  void start(@Observes StartupEvent event, LaunchMode mode) {
    if (mode != LaunchMode.TEST) {
      begin(scanning, "Reading results of the virus scanner", scans::runDue);
      begin(checking, "Looking into files", checks::runDue);
    }
  }

  private static void begin(ScheduledExecutorService thread, String name, Runnable work) {
    thread.scheduleWithFixedDelay(
        () -> run(name, work), 0, PAUSE.toMillis(), TimeUnit.MILLISECONDS);
  }

  static void run(String name, Runnable work) {
    try {
      work.run();
    } catch (Throwable e) {
      // An Error too: without this, the work would never run again.
      LOG.errorf("%s failed: %s", name, ErrorSummary.of(e));
    }
  }

  /** A check can take far longer than a stop may, so it is cut off, and no try is lost by that. */
  void stop(@Observes ShutdownEvent event) throws InterruptedException {
    scans.stop();
    checks.stop();
    scanning.shutdown();
    checking.shutdownNow();
    if (!scanning.awaitTermination(LONGEST_STOP.toMillis(), TimeUnit.MILLISECONDS)) {
      scanning.shutdownNow();
    }
    checking.awaitTermination(LAST_WORDS.toMillis(), TimeUnit.MILLISECONDS);
  }
}
