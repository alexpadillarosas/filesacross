package com.filesacross.core.status;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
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
  void givesUpOnASilentDatabaseAndSharesOneOpenQuestion() {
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
    assertThat(status.isAnswering()).isFalse();
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
    assertThat(status.isAnswering()).isFalse();
    assertThat(opened).hasValue(1);

    silence.countDown();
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
