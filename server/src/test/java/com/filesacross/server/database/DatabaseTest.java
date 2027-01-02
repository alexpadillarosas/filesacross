package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.TestDatabase;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The structure and roles of the shared test database (AD-3, Q-6, Q-10, Q-11). */
@ServerTest
class DatabaseTest {

  @Inject DataSource dataSource;

  @Inject Clock clock;

  @ConfigProperty(name = "filesacross.db.url")
  String url;

  @Test
  void isTheProductionVersion() throws SQLException {
    assertThat(asApplication("SHOW server_version")).singleElement().asString().startsWith("18.7");
  }

  @Test
  void theApplicationUsesItsOwnWeakRole() throws SQLException {
    assertThat(asApplication("SELECT current_user")).containsExactly(TestDatabase.APP);
    assertThat(
            asApplication(
                """
                SELECT rolname FROM pg_roles
                WHERE rolname IN ('filesacross_app', 'filesacross_disposal', 'filesacross_migrator')
                  AND rolcanlogin
                  AND NOT (rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb OR rolreplication)
                ORDER BY rolname\
                """))
        .containsExactly(TestDatabase.APP, TestDatabase.DISPOSAL, TestDatabase.MIGRATOR);
    assertThat(
            asApplication(
                "SELECT roleid::regrole::text FROM pg_auth_members"
                    + " WHERE member IN ('filesacross_app'::regrole, 'filesacross_disposal'::regrole)"))
        .isEmpty();
  }

  /** Not even a migration sees what it may see without asking for that role. */
  @Test
  void nobodySignsInWithTheRoleOfTheLookups() throws SQLException {
    assertThat(
            asApplication(
                """
                SELECT rolname FROM pg_roles WHERE rolname = 'filesacross_lookup'
                  AND NOT (rolcanlogin OR rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb
                    OR rolreplication)\
                """))
        .containsExactly(TestDatabase.LOOKUP);
    assertThat(
            asApplication(
                """
                SELECT concat_ws(' ', member::regrole, inherit_option, set_option, admin_option)
                FROM pg_auth_members WHERE roleid = 'filesacross_lookup'::regrole\
                """))
        .containsExactly("filesacross_migrator f t f");
  }

  /** As above. Its functions can read the name of a patient. */
  @Test
  void nobodySignsInWithTheRoleOfTheSupportView() throws SQLException {
    assertThat(
            asApplication(
                """
                SELECT rolname FROM pg_roles WHERE rolname = 'filesacross_support'
                  AND NOT (rolcanlogin OR rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb
                    OR rolreplication)\
                """))
        .containsExactly(TestDatabase.SUPPORT);
    assertThat(
            asApplication(
                """
                SELECT concat_ws(' ', roleid::regrole, member::regrole, inherit_option, set_option,
                  admin_option)
                FROM pg_auth_members
                WHERE 'filesacross_support'::regrole IN (roleid, member)\
                """))
        .containsExactly("filesacross_support filesacross_migrator f t f");
  }

  @Test
  void theApplicationAndTheDeletionOwnNothing() throws SQLException {
    assertThat(
            asApplication(
                "SELECT objid::text FROM pg_shdepend WHERE deptype = 'o' AND refobjid IN"
                    + " ('filesacross_app'::regrole, 'filesacross_disposal'::regrole)"))
        .isEmpty();
    assertThat(
            asApplication(
                "SELECT nspname || ' ' || nspowner::regrole FROM pg_namespace"
                    + " WHERE nspname !~ '^pg_' ORDER BY nspname"))
        .containsExactly(
            "core filesacross_migrator",
            "information_schema postgres",
            "migrations filesacross_migrator",
            "public pg_database_owner",
            "transfers filesacross_migrator");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "CREATE TABLE core.anything (id int)",
        "CREATE TABLE transfers.anything (id int)",
        "CREATE TABLE public.anything (id int)",
        "CREATE TEMPORARY TABLE anything (id int)",
        "CREATE SCHEMA anything",
        "DROP SCHEMA core",
        "SELECT * FROM migrations.flyway_schema_history",
        "SET ROLE filesacross_migrator",
        "SET ROLE filesacross_disposal"
      })
  void theApplicationCannotChangeTheStructure(String statement) {
    assertThatThrownBy(() -> asApplication(statement))
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("42501"));
  }

  @Test
  void migratingAgainChangesNothing() {
    assertThatCode(() -> Migrations.run(url, TestDatabase.MIGRATOR, TestDatabase.MIGRATOR_PASSWORD))
        .doesNotThrowAnyException();
  }

  @Test
  void everythingRunsInUtc() throws SQLException {
    assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
    assertThat(TimeZone.getDefault().getRawOffset()).isZero();
    assertThat(asApplication("SHOW timezone")).singleElement().isIn("UTC", "GMT", "Etc/UTC");
    assertThat(
            asApplication(
                "SELECT setconfig::text FROM pg_db_role_setting s JOIN pg_database d"
                    + " ON d.oid = s.setdatabase WHERE d.datname = current_database()"))
        .containsExactly("{TimeZone=UTC}");
  }

  /** For our questions it takes longer than the answer. */
  @Test
  void noQuestionIsCompiled() throws SQLException {
    assertThat(asApplication("SHOW jit")).containsExactly("off");
  }

  @Test
  void theRolesDoNotShareAPassword() {
    for (var role : List.of(TestDatabase.MIGRATOR, TestDatabase.DISPOSAL)) {
      assertThatThrownBy(() -> DriverManager.getConnection(url, role, TestDatabase.APP_PASSWORD))
          .isInstanceOf(SQLException.class);
    }
  }

  private List<String> asApplication(String statement) throws SQLException {
    try (var connection = dataSource.getConnection()) {
      return run(connection, statement);
    }
  }

  private static List<String> run(Connection connection, String sql) throws SQLException {
    var rows = new ArrayList<String>();
    try (var statement = connection.createStatement()) {
      if (statement.execute(sql)) {
        try (var results = statement.getResultSet()) {
          while (results.next()) {
            rows.add(results.getString(1));
          }
        }
      }
    }
    return rows;
  }
}
