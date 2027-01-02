package com.filesacross.core.status;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class DatabaseStatusTest {

  interface Opener {
    Connection open() throws Exception;
  }

  @Test
  void saysYesWhenTheDatabaseAnswers() {
    assertThat(new DatabaseStatus(dataSource(() -> connection(true))).isAnswering()).isTrue();
  }

  @Test
  void saysNoWhenTheConnectionNoLongerWorks() {
    assertThat(new DatabaseStatus(dataSource(() -> connection(false))).isAnswering()).isFalse();
  }

  @Test
  void saysNoWhenTheDatabaseRefusesConnections() {
    var status =
        new DatabaseStatus(
            dataSource(() -> {
              throw new SQLException("refused");
            }));

    assertThat(status.isAnswering()).isFalse();
  }

  @Test
  void saysNoWhenAskingFailsUnexpectedly() {
    var status =
        new DatabaseStatus(
            dataSource(() -> {
              throw new IllegalStateException("broken");
            }));

    assertThat(status.isAnswering()).isFalse();
  }

  @Test
  void givesUpOnASilentDatabaseAndSharesOneOpenQuestion() throws Exception {
    var opened = new AtomicInteger();
    var silence = new CountDownLatch(1);
    var status =
        new DatabaseStatus(
            dataSource(() -> {
              opened.incrementAndGet();
              silence.await();
              return connection(true);
            }));

    var started = System.nanoTime();
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = callers.submit(status::isAnswering);
      var second = callers.submit(status::isAnswering);
      assertThat(first.get()).isFalse();
      assertThat(second.get()).isFalse();
    }
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    assertThat(opened).hasValue(1);

    silence.countDown();
  }

  @Test
  void asksAgainWhenAnOldQuestionStillHangs() {
    var opened = new AtomicInteger();
    var silence = new CountDownLatch(1);
    var status =
        new DatabaseStatus(
            dataSource(() -> {
              if (opened.incrementAndGet() == 1) {
                silence.await();
              }
              return connection(true);
            }));

    assertThat(status.isAnswering()).isFalse();
    assertThat(status.isAnswering()).isTrue();

    silence.countDown();
  }

  @Test
  void logsOnlyAChangeAndNeverTheMessage() {
    var logged = new ArrayList<String>();
    var recorder =
        new Handler() {
          @Override
          public void publish(LogRecord entry) {
            logged.add(new SimpleFormatter().formatMessage(entry));
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    var logger = Logger.getLogger(DatabaseStatus.class.getName());
    logger.addHandler(recorder);
    try {
      var broken = new AtomicBoolean();
      var status =
          new DatabaseStatus(
              dataSource(() -> {
                if (broken.get()) {
                  throw new SQLException("invented detail", "08001");
                }
                return connection(true);
              }));
      status.isAnswering();
      assertThat(logged).isEmpty();
      broken.set(true);
      status.isAnswering();
      status.isAnswering();
      broken.set(false);
      status.isAnswering();
      status.isAnswering();
    } finally {
      logger.removeHandler(recorder);
    }

    assertThat(logged)
        .containsExactly(
            "The database doesn't answer: java.sql.SQLException SQLSTATE 08001",
            "The database answers again");
  }

  @Test
  void saysNoWhenInterruptedAndKeepsTheInterruption() {
    var silence = new CountDownLatch(1);
    var status =
        new DatabaseStatus(
            dataSource(() -> {
              silence.await();
              return connection(true);
            }));

    Thread.currentThread().interrupt();
    assertThat(status.isAnswering()).isFalse();
    assertThat(Thread.interrupted()).isTrue();

    silence.countDown();
  }

  private static DataSource dataSource(Opener opener) {
    return fake(DataSource.class, "getConnection", opener::open);
  }

  private static Connection connection(boolean valid) {
    return fake(Connection.class, "isValid", () -> valid);
  }

  private static <T> T fake(
      Class<T> type, String answered, java.util.concurrent.Callable<Object> answer) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, method, arguments) ->
                method.getName().equals(answered) ? answer.call() : null));
  }
}
