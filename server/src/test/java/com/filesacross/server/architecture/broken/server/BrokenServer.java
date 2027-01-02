package com.filesacross.server.architecture.broken.server;

import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.files.UploadStore;
import com.filesacross.server.architecture.broken.server.files.LocalScanStore;
import com.filesacross.server.email.RecordingEmailSender;
import com.filesacross.server.files.LocalFileStore;
import io.agroal.api.AgroalDataSource;
import java.nio.file.Path;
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
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Function;
import javax.sql.DataSource;
import org.postgresql.ds.PGSimpleDataSource;
import software.amazon.invented.InventedClient;

/**
 * Breaks these rules on purpose: AWS outside the adapters, time without the shared clock,
 * connections of its own, emails without the outbox, files without the vault, the stand-in for
 * scans, and uploads without the one that knows them.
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

  Function<Email, String> sendsWithoutTheOutbox(EmailSender sender, Email email) {
    sender.send(email);
    return new RecordingEmailSender(Path.of(""))::send;
  }

  Object reachesFilesWithoutTheVault(FileStore store, UUID name, Clock clock) {
    store.add(Place.EVIDENCE, name, new byte[0]);
    new LocalFileStore(Path.of(""), clock).remove(Place.EVIDENCE, name);
    store.lock(Place.EVIDENCE, name);
    return store.read(Place.EVIDENCE, name, 1);
  }

  Object choosesTheStandInForScans() {
    return new LocalScanStore();
  }

  Object reachesUploadsWithoutTheirKeeper(UploadStore store, UUID name) {
    store.cancel(name, null);
    return store.sign(name, "", 1, 1, new byte[0]);
  }

  Object usesTheSharedClock(Clock clock) {
    return LocalDate.now(clock);
  }
}
