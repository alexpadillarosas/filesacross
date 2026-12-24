package com.filesacross.server;

import com.filesacross.core.log.ErrorSummary;
import com.filesacross.server.config.Settings;
import com.filesacross.server.config.UnsafeSettingsException;
import com.filesacross.server.database.Migrations;
import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.annotations.QuarkusMain;
import java.time.ZoneOffset;
import java.util.TimeZone;

/**
 * Starts the server, or with the argument {@code migrate} only updates the database structure and
 * stops. The two use different database roles, so the running server never needs the password that
 * can change the structure.
 */
@QuarkusMain
public class Main {

  public static void main(String... arguments) {
    TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.UTC));
    var settings = Settings.fromEnvironment();
    try {
      if (arguments.length == 0) {
        settings.checkForServer();
        Quarkus.run();
      } else if (arguments.length == 1 && arguments[0].equals("migrate")) {
        settings.checkForMigration();
        migrate(settings);
      } else {
        stop("Unknown command. Use no argument to start the server, or: migrate");
      }
    } catch (UnsafeSettingsException e) {
      stop(e.getMessage());
    }
  }

  /** Says what kind of error it was, without its message: that can name the server and the user. */
  private static void migrate(Settings settings) {
    try {
      Migrations.run(settings);
    } catch (RuntimeException e) {
      stop("The database structure could not be updated: " + ErrorSummary.of(e));
    }
  }

  private static void stop(String reason) {
    System.err.println(reason);
    System.exit(1);
  }
}
