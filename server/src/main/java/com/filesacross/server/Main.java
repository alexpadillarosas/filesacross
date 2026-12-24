package com.filesacross.server;

import com.filesacross.core.log.ErrorSummary;
import com.filesacross.server.account.AccountCommand;
import com.filesacross.server.config.Settings;
import com.filesacross.server.config.UnsafeSettingsException;
import com.filesacross.server.database.Migrations;
import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.annotations.QuarkusMain;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.time.ZoneOffset;
import java.util.TimeZone;

/**
 * Starts the server, or runs one command and stops:
 *
 * <ul>
 *   <li>{@code migrate} updates the database structure
 *   <li>{@code account} creates the Super Admin, and with {@code --reset} resets that sign-in
 * </ul>
 *
 * <p>The commands use another database role, so the running server never needs the password that
 * can change the structure or create the Super Admin.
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
      } else if (arguments[0].equals(AccountCommand.NAME)
          && (arguments.length == 1
              || arguments.length == 2 && arguments[1].equals(AccountCommand.RESET))) {
        settings.checkForAccount();
        account(settings, arguments.length == 2);
      } else {
        stop(
            "Unknown command. Use no argument to start the server, or: migrate, account,"
                + " account --reset");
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

  private static void account(Settings settings, boolean reset) {
    var in = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
    try {
      if (!AccountCommand.of(settings, in, System.out).run(reset)) {
        System.exit(1);
      }
    } catch (IOException | RuntimeException e) {
      stop("The account could not be changed: " + ErrorSummary.of(e));
    }
  }

  private static void stop(String reason) {
    System.err.println(reason);
    System.exit(1);
  }
}
