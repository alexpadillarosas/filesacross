package com.filesacross.server.testing;

import com.filesacross.server.database.Migrations;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;
import org.rnorth.ducttape.unreliables.Unreliables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** A throwaway PostgreSQL of the production version, set up with the same script (Q-10). */
public final class TestDatabase implements AutoCloseable {

  public static final String MIGRATOR = "filesacross_migrator";
  public static final String MIGRATOR_PASSWORD = "dev-only-migrator-password";
  public static final String APP = "filesacross_app";
  public static final String LOOKUP = "filesacross_lookup";
  public static final String SUPPORT = "filesacross_support";
  public static final String APP_PASSWORD = "dev-only-app-password";
  public static final String DISPOSAL = "filesacross_disposal";
  public static final String DISPOSAL_PASSWORD = "dev-only-disposal-password";

  /** Sees every row, so that a test can compare. Nothing in the product uses such a role. */
  public static final String ADMINISTRATOR = "postgres";

  public static final String ADMINISTRATOR_PASSWORD = "dev-only-administrator-password";

  // The version is the same as in compose.yaml. scripts/check-versions.mjs compares them.
  @SuppressWarnings("resource")
  private final PostgreSQLContainer container =
      new PostgreSQLContainer("postgres:18.7")
          .withDatabaseName("filesacross")
          .withUsername(ADMINISTRATOR)
          .withPassword(ADMINISTRATOR_PASSWORD)
          .withEnv("FILESACROSS_MIGRATION_DB_PASSWORD", MIGRATOR_PASSWORD)
          .withEnv("FILESACROSS_DB_PASSWORD", APP_PASSWORD)
          .withEnv("FILESACROSS_DISPOSAL_DB_PASSWORD", DISPOSAL_PASSWORD)
          .withCopyFileToContainer(
              MountableFile.forHostPath(Path.of("../infra/database/create-roles.sh"), 0755),
              "/docker-entrypoint-initdb.d/create-roles.sh");

  /** Starts the database with its roles, without any structure. */
  public TestDatabase start() {
    container.start();
    // Its log says that it is ready, but on a busy computer Docker passes connections on only
    // later.
    Unreliables.retryUntilSuccess(
        60,
        TimeUnit.SECONDS,
        () -> {
          asAdministrator().close();
          return true;
        });
    return this;
  }

  public TestDatabase migrate() {
    Migrations.run(url(), MIGRATOR, MIGRATOR_PASSWORD);
    return this;
  }

  /** Runs the script again with other passwords, as an administrator does in production. */
  public void createRolesAgain(String migratorPassword, String appPassword, String disposalPassword)
      throws IOException, InterruptedException {
    var result =
        container.execInContainer(
            "env",
            "FILESACROSS_MIGRATION_DB_PASSWORD=" + migratorPassword,
            "FILESACROSS_DB_PASSWORD=" + appPassword,
            "FILESACROSS_DISPOSAL_DB_PASSWORD=" + disposalPassword,
            "/docker-entrypoint-initdb.d/create-roles.sh");
    if (result.getExitCode() != 0) {
      throw new IllegalStateException(result.getStderr());
    }
  }

  public Connection asAdministrator() throws SQLException {
    return DriverManager.getConnection(url(), ADMINISTRATOR, ADMINISTRATOR_PASSWORD);
  }

  public String url() {
    return "jdbc:postgresql://%s:%d/filesacross"
        .formatted(container.getHost(), container.getFirstMappedPort());
  }

  /** Makes the database silent: connections stay open and nothing answers. */
  public void freeze() {
    container.getDockerClient().pauseContainerCmd(container.getContainerId()).exec();
  }

  public void unfreeze() {
    container.getDockerClient().unpauseContainerCmd(container.getContainerId()).exec();
  }

  @Override
  public void close() {
    container.stop();
  }
}
