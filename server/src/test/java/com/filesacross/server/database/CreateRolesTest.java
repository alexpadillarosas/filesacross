package com.filesacross.server.database;

import static com.filesacross.server.testing.TestDatabase.APP;
import static com.filesacross.server.testing.TestDatabase.APP_PASSWORD;
import static com.filesacross.server.testing.TestDatabase.DISPOSAL;
import static com.filesacross.server.testing.TestDatabase.DISPOSAL_PASSWORD;
import static com.filesacross.server.testing.TestDatabase.MIGRATOR;
import static com.filesacross.server.testing.TestDatabase.MIGRATOR_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.server.testing.TestDatabase;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** infra/database/create-roles.sh can run again on a database in use. It needs its own one. */
class CreateRolesTest {

  @Test
  void aSecondRunChangesOnlyThePasswords() throws Exception {
    try (var database = new TestDatabase()) {
      database.start();
      // As in a database from before these roles: an update runs the script first, then migrates.
      try (var connection = database.asAdministrator();
          var statement = connection.createStatement()) {
        statement.execute("DROP ROLE filesacross_lookup");
        statement.execute("DROP ROLE filesacross_support");
        statement.execute(
            "REVOKE ALL ON DATABASE %s FROM filesacross_disposal"
                .formatted(connection.getCatalog()));
        statement.execute("DROP ROLE filesacross_disposal");
      }
      database.createRolesAgain(MIGRATOR_PASSWORD, APP_PASSWORD, DISPOSAL_PASSWORD);
      database.migrate();
      var before = rights(database);

      database.createRolesAgain(
          "another-migrator-password", "another-app-password", "another-disposal-password");

      assertThat(rights(database)).isEqualTo(before).hasSizeGreaterThan(5);
      connect(database, MIGRATOR, "another-migrator-password");
      connect(database, APP, "another-app-password");
      connect(database, DISPOSAL, "another-disposal-password");
      assertRefused(database, MIGRATOR, MIGRATOR_PASSWORD);
      assertRefused(database, APP, APP_PASSWORD);
      assertRefused(database, DISPOSAL, DISPOSAL_PASSWORD);
    }
  }

  /** As when somebody migrates without running the script of the same release first. */
  @Test
  void withoutTheRoleOfTheSupportViewTheMigrationSaysWhatToDoAndChangesNothing() throws Exception {
    try (var database = new TestDatabase()) {
      database.start();
      try (var connection = database.asAdministrator();
          var statement = connection.createStatement()) {
        statement.execute("DROP ROLE filesacross_support");
      }
      assertThatThrownBy(database::migrate)
          .hasStackTraceContaining(
              "The database role filesacross_support is missing, so nothing was changed.")
          .hasStackTraceContaining("Run infra/database/create-roles.sh of this release");
      assertThat(supportFunctions(database)).isZero();
      database.createRolesAgain(MIGRATOR_PASSWORD, APP_PASSWORD, DISPOSAL_PASSWORD);
      database.migrate();
      assertThat(supportFunctions(database)).isPositive();
    }
  }

  private static long supportFunctions(TestDatabase database) throws SQLException {
    try (var connection = database.asAdministrator();
        var statement = connection.createStatement();
        var answer =
            statement.executeQuery("SELECT count(*) FROM pg_proc WHERE proname LIKE 'support%'")) {
      answer.next();
      return answer.getLong(1);
    }
  }

  private static void connect(TestDatabase database, String user, String password)
      throws SQLException {
    DriverManager.getConnection(database.url(), user, password).close();
  }

  private static void assertRefused(TestDatabase database, String user, String password) {
    assertThatThrownBy(() -> connect(database, user, password))
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("28P01"));
  }

  /** Everything the script decides, except the passwords. */
  private static List<String> rights(TestDatabase database) throws SQLException {
    var rows = new ArrayList<String>();
    try (var connection = database.asAdministrator();
        var statement = connection.createStatement();
        var results =
            statement.executeQuery(
                """
                SELECT 'role ' || (to_jsonb(r) - 'rolpassword')::text FROM pg_roles r
                  WHERE rolname LIKE 'filesacross%'
                UNION ALL SELECT 'member ' || m::text FROM pg_auth_members m
                UNION ALL SELECT 'database ' || datacl::text FROM pg_database
                  WHERE datname = current_database()
                UNION ALL SELECT concat('schema ', nspname, nspowner, nspacl) FROM pg_namespace
                UNION ALL SELECT 'setting ' || s::text FROM pg_db_role_setting s
                ORDER BY 1\
                """)) {
      while (results.next()) {
        rows.add(results.getString(1));
      }
    }
    return rows;
  }
}
