package com.filesacross.server.database;

import com.filesacross.server.config.Settings;
import org.flywaydb.core.Flyway;

/** Updates the database structure, with the role that owns it. */
public final class Migrations {

  private Migrations() {}

  public static void run(Settings settings) {
    run(
        settings.get(Settings.DB_URL),
        settings.get(Settings.MIGRATION_DB_USER),
        settings.get(Settings.MIGRATION_DB_PASSWORD));
  }

  public static void run(String url, String user, String password) {
    Flyway.configure()
        .dataSource(url, user, password)
        .locations("classpath:db/migration")
        // Flyway's own list of migrations lives apart from the modules, where the application
        // can't read it.
        .defaultSchema("migrations")
        .createSchemas(true)
        .cleanDisabled(true)
        .validateMigrationNaming(true)
        .load()
        .migrate();
  }
}
