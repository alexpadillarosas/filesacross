package com.filesacross.server.database;

import com.filesacross.server.config.Settings;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;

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
    var database = new PGSimpleDataSource();
    database.setUrl(url);
    database.setUser(user);
    database.setPassword(password);
    until("latest", database);
  }

  /**
   * @param version the last one that runs. Tests stop earlier, to try the next ones on old data
   */
  static void until(String version, DataSource database) {
    Flyway.configure()
        .dataSource(database)
        .target(version)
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
