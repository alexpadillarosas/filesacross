package com.filesacross.server.architecture.broken.server;

import io.agroal.api.AgroalDataSource;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Calendar;
import java.util.Date;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.postgresql.ds.PGSimpleDataSource;
import software.amazon.invented.InventedClient;

/**
 * Breaks these rules on purpose: AWS outside the adapters, time without the shared clock, and
 * connections of its own.
 */
public class BrokenServer {

  InventedClient client;

  Object[] readsTheTimeItself() {
    return new Object[] {
      Instant.now(),
      LocalDate.now(ZoneId.of("Australia/Sydney")),
      LocalDateTime.now(),
      Clock.systemUTC(),
      InstantSource.system(),
      System.currentTimeMillis(),
      Calendar.getInstance(),
      new Date()
    };
  }

  Object[] opensItsOwnConnections(DataSource database, AgroalDataSource pool, Driver driver)
      throws SQLException {
    return new Object[] {
      database.getConnection(),
      pool.getConnection(),
      new PGSimpleDataSource().getConnection(),
      driver.connect("", null),
      DriverManager.getConnection(""),
      database.unwrap(AgroalDataSource.class)
    };
  }

  Callable<Connection> refersToOne(DataSource database) {
    return database::getConnection;
  }

  DataSource onlySaysWhere() {
    var database = new PGSimpleDataSource();
    database.setUrl("");
    database.setConnectTimeout(1);
    return database;
  }

  Object usesTheSharedClock(Clock clock) {
    return LocalDate.now(clock);
  }
}
