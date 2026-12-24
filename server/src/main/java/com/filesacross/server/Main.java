package com.filesacross.server;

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
        Migrations.run(settings);
      } else {
        stop("Unknown command. Use no argument to start the server, or: migrate");
      }
    } catch (UnsafeSettingsException e) {
      stop(e.getMessage());
    }
  }

  private static void stop(String reason) {
    System.err.println(reason);
    System.exit(1);
  }
}
