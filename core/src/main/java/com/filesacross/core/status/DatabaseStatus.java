package com.filesacross.core.status;

import com.filesacross.core.log.ErrorSummary;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/** Tells whether the database answers, and never waits longer than {@link #LONGEST_WAIT}. */
@ApplicationScoped
public class DatabaseStatus {

  static final Duration LONGEST_WAIT = Duration.ofSeconds(2);

  private static final Logger LOG = Logger.getLogger(DatabaseStatus.class);

  private final DataSource dataSource;
  private CompletableFuture<Void> question;
  private long askedAt;
  private boolean answering = true;

  public DatabaseStatus(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  public boolean isAnswering() {
    try {
      currentQuestion().get(LONGEST_WAIT.toMillis(), TimeUnit.MILLISECONDS);
      noteAnswer();
      return true;
    } catch (ExecutionException e) {
      noteProblem(e.getCause());
      return false;
    } catch (TimeoutException e) {
      noteProblem(e);
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /**
   * Callers share one open question, so a silent database doesn't collect a waiting thread for each
   * of them. After the longest wait a new one is asked, because the old one may hang on a
   * connection that was lost.
   */
  private synchronized CompletableFuture<Void> currentQuestion() {
    var now = System.nanoTime();
    if (question == null || question.isDone() || now - askedAt >= LONGEST_WAIT.toNanos()) {
      question = new CompletableFuture<>();
      askedAt = now;
      var asked = question;
      Thread.ofVirtual().start(() -> ask(asked));
    }
    return question;
  }

  private void ask(CompletableFuture<Void> asked) {
    try (var connection = dataSource.getConnection()) {
      if (!connection.isValid((int) LONGEST_WAIT.toSeconds())) {
        throw new SQLException("not valid", "08006");
      }
      asked.complete(null);
    } catch (SQLException | RuntimeException e) {
      asked.completeExceptionally(e);
    }
  }

  private synchronized void noteAnswer() {
    if (!answering) {
      answering = true;
      LOG.info("The database answers again");
    }
  }

  private synchronized void noteProblem(Throwable problem) {
    if (answering) {
      answering = false;
      LOG.warnf("The database doesn't answer: %s", ErrorSummary.of(problem));
    }
  }
}
