package com.filesacross.core.status;

import jakarta.enterprise.context.ApplicationScoped;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;

/** Tells whether the database answers, and never waits longer than {@link #LONGEST_WAIT}. */
@ApplicationScoped
public class DatabaseStatus {

  static final Duration LONGEST_WAIT = Duration.ofSeconds(2);

  private final DataSource dataSource;
  private CompletableFuture<Boolean> question;

  public DatabaseStatus(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  public boolean isAnswering() {
    try {
      return currentQuestion().get(LONGEST_WAIT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException | ExecutionException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** Callers share one open question, so a silent database never collects waiting threads. */
  private synchronized CompletableFuture<Boolean> currentQuestion() {
    if (question == null || question.isDone()) {
      question = CompletableFuture.supplyAsync(this::ask, task -> Thread.ofVirtual().start(task));
    }
    return question;
  }

  private boolean ask() {
    try (var connection = dataSource.getConnection()) {
      return connection.isValid((int) LONGEST_WAIT.toSeconds());
    } catch (SQLException e) {
      return false;
    }
  }
}
