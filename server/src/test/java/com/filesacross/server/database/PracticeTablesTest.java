package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import jakarta.inject.Inject;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Q-3 and Q-4: the database itself keeps practices apart. Nothing here uses a filter of the
 * application, and every table is found in the database.
 */
@ServerTest
class PracticeTablesTest {

  @Inject Transactions transactions;
  @Inject DataSource dataSource;
  @Inject SignInHelper helper;
  @Inject TwoPractices practices;
  @Inject TestClock clock;

  private Both both;

  @BeforeEach
  void twoPracticesAndTheSuperAdmin() {
    helper.startEmpty();
    helper.signedIn(helper.account());
    both = practices.add();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  @Test
  void everyTableIsKeptApart() throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection()) {
      assertThat(PracticeTables.problems(connection)).isEmpty();
      assertThat(PracticeTables.owned(connection)).contains("core.person", "core.session");
    }
  }

  /** NEW_TABLE: what the test above says about a table that misses something. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '"',
      textBlock =
          """
          CREATE TABLE core.new_one (id uuid) | core.new_one needs a practice_id, or a reason
          CREATE TABLE transfers.new_one (practice_id uuid NOT NULL) | transfers.new_one needs ENABLE and FORCE
          CREATE TABLE core.new_one (practice_id uuid NOT NULL); ALTER TABLE core.new_one ENABLE ROW LEVEL SECURITY; CREATE POLICY own ON core.new_one USING (practice_id = core.current_practice()) | core.new_one needs ENABLE and FORCE
          CREATE TABLE core.new_one (practice_id uuid NOT NULL); ALTER TABLE core.new_one ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY; CREATE POLICY own ON core.new_one USING (true) | core.new_one needs exactly the policy
          CREATE POLICY more ON core.session FOR SELECT TO filesacross_app USING (true) | core.session needs exactly the policy
          CREATE TABLE core.new_one (practice_id uuid NOT NULL, person_id uuid REFERENCES core.person) | core.new_one links to core.person without the practice
          CREATE TABLE core.new_one (practice_id uuid, session_id uuid, UNIQUE (session_id, practice_id)); ALTER TABLE core.session ADD UNIQUE (id, practice_id); ALTER TABLE core.new_one ADD FOREIGN KEY (session_id, practice_id) REFERENCES core.session (id, practice_id) | core.new_one links to core.session without the practice
          CREATE TABLE core.new_one (person_id uuid REFERENCES core.person) | core.new_one links to core.person, so it needs a practice_id too
          CREATE VIEW core.new_one AS SELECT * FROM core.person | core.new_one is no plain table
          CREATE TABLE public.new_one (id uuid) | public.new_one needs a practice_id, or a reason
          CREATE SCHEMA other; CREATE TABLE other.new_one (practice_id uuid NOT NULL REFERENCES core.practice) | other.new_one needs ENABLE and FORCE
          CREATE SCHEMA other; CREATE VIEW other.new_one AS SELECT * FROM core.person | other.new_one is no plain table
          CREATE TABLE other_one (practice_id uuid NOT NULL REFERENCES core.practice, person_id uuid REFERENCES core.person) | public.other_one links to core.person without the practice
          ALTER TABLE core.session ADD other_id uuid | core.session.other_id needs a foreign key, or a reason
          ALTER TABLE core.session ADD others uuid[] | core.session.others needs a foreign key, or a reason
          CREATE TABLE core.new_one (practice_id uuid NOT NULL) | core.new_one.practice_id needs a foreign key, or a reason
          ALTER TABLE core.session ADD other_id uuid REFERENCES core.practice | core.session links to core.practice from other_id
          ALTER TABLE core.practice DROP CONSTRAINT practice_id_check | core.practice needs a CHECK that its practice isn't
          ALTER TABLE core.session DROP CONSTRAINT session_practice_id_check | core.session needs a CHECK that its practice isn't
          """)
  void aTableThatMissesSomethingIsNamed(String change, String words) throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      statement.execute(change);
      assertThat(PracticeTables.problems(connection))
          .anySatisfy(problem -> assertThat(problem).contains(words));
      connection.rollback();
    }
  }

  @Test
  void aTableWithEverythingIsAccepted() throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      statement.execute(
          """
          ALTER TABLE core.person ADD UNIQUE (id, practice_id);
          CREATE TABLE transfers.new_one (practice_id uuid NOT NULL REFERENCES core.practice,
            person_id uuid, FOREIGN KEY (person_id, practice_id) REFERENCES core.person (id, practice_id));
          ALTER TABLE transfers.new_one ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
          CREATE POLICY own ON transfers.new_one USING (practice_id = core.current_practice())\
          """);
      assertThat(PracticeTables.problems(connection)).isEmpty();
      connection.rollback();
    }
  }

  @Test
  void theSchemasAreExactlyThese() throws SQLException {
    var sql =
        "SELECT nspname FROM pg_namespace WHERE " + PracticeTables.OUR_SCHEMAS + " ORDER BY 1";
    assertThat(helper.asAdministrator(sql)).containsExactly("core", "public", "transfers");
    assertThat(after("CREATE SCHEMA other", sql))
        .containsExactly("core", "other", "public", "transfers");
  }

  /** What a question answers after a change, which is undone again. */
  private List<String> after(String change, String sql) throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      statement.execute(change);
      var rows = PracticeTables.rows(connection, sql);
      connection.rollback();
      return rows;
    }
  }

  /** No statement here names a practice. Tried with the server's role and with the owner's. */
  @Test
  void aTransactionReadsOnlyItsOwnPractice() throws SQLException {
    for (var role : List.of(transactions, new Transactions(helper.ownerDatabase()))) {
      for (var table : tables()) {
        var column = table.equals(PracticeTables.PRACTICE) ? "id" : "practice_id";
        for (var practice : List.of(both.one(), both.other())) {
          assertThat(readAs(role, PracticeScope.of(practice.id()), table, column))
              .as("What practice %s reads in %s. Add a row to TwoPractices", practice.name(), table)
              .containsExactly(practice.id().toString());
        }
        assertThat(readAs(role, PracticeScope.NONE, table, column)).as(table).isEmpty();
        assertThat(readAs(role, PracticeScope.PLATFORM, table, column))
            .as(table)
            .isSubsetOf("none");
      }
      assertThat(readAs(role, PracticeScope.PLATFORM, "core.person", "practice_id"))
          .containsExactly("none");
    }
  }

  private static List<String> readAs(
      Transactions role, PracticeScope scope, String table, String column) {
    return rowsAs(
        role, scope, "SELECT DISTINCT coalesce(%s::text, 'none') FROM %s".formatted(column, table));
  }

  /**
   * The owner may add rows to every table, so only the policies can refuse these. The server's role
   * is tried where it may add rows at all.
   */
  @Test
  void aTransactionAddsNothingToAnotherPractice() throws SQLException {
    var owner = new Transactions(helper.ownerDatabase());
    var serverAddsTo =
        tables().stream()
            .filter(table ->
                helper
                    .asAdministrator(
                        "SELECT has_table_privilege('filesacross_app', '%s', 'INSERT')"
                            .formatted(table))
                    .equals(List.of("t")))
            .toList();
    assertThat(serverAddsTo).contains("core.practice", "core.session", "core.history");
    for (var table : tables()) {
      var column = table.equals(PracticeTables.PRACTICE) ? "id" : "practice_id";
      var columns =
          helper
              .asAdministrator(
                  """
                  SELECT string_agg(quote_ident(attname), ', ') FROM pg_attribute
                  WHERE attrelid = '%s'::regclass AND attnum > 0 AND NOT attisdropped
                    AND attgenerated = ''\
                  """
                      .formatted(table))
              .getFirst();
      var row =
          helper
              .asAdministrator(
                  "SELECT to_jsonb(t) FROM %s t WHERE %s = '%s' LIMIT 1"
                      .formatted(table, column, both.other().id()))
              .getFirst();
      var insert =
          "INSERT INTO %s (%s) SELECT %s FROM jsonb_populate_record(NULL::%s, '%s')"
              .formatted(table, columns, columns, table, row.replace("'", "''"));
      for (var scope :
          List.of(PracticeScope.NONE, PracticeScope.PLATFORM, PracticeScope.of(both.one().id()))) {
        assertRefusedByAPolicy(table, () -> execute(owner, scope, insert));
        if (serverAddsTo.contains(table)) {
          assertRefusedByAPolicy(table, () -> execute(transactions, scope, insert));
        }
      }
    }
  }

  @Test
  void aTransactionChangesNothingOfAnotherPractice() {
    var other = both.other().id();
    var scope = PracticeScope.of(both.one().id());
    assertThat(
            execute(
                transactions,
                scope,
                "DELETE FROM core.session WHERE practice_id = '" + other + "'"))
        .isZero();
    assertThat(
            execute(
                transactions,
                scope,
                "UPDATE core.person SET password_hash = NULL WHERE practice_id = '" + other + "'"))
        .isZero();
    assertThat(execute(transactions, PracticeScope.NONE, "DELETE FROM core.session")).isZero();
  }

  /** Q-3: also for whoever sees every row. The last one names no practice at all. */
  @Test
  void aRowCannotPointAtAPersonOfAnotherPractice() {
    var staff =
        helper
            .asAdministrator(
                "SELECT id FROM core.person WHERE role = 'STAFF' AND practice_id = '%s'"
                    .formatted(both.other().id()))
            .getFirst();
    var strongest = new Transactions(helper.administratorDatabase());
    for (var practice : List.of("'" + both.one().id() + "'", "NULL")) {
      assertThatThrownBy(() ->
              execute(
                  strongest,
                  PracticeScope.NONE,
                  """
                  INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at, practice_id)
                  VALUES (gen_random_uuid(), sha256('new'), '%s', now(), now() + interval '1 hour', %s)\
                  """
                      .formatted(staff, practice)))
          .cause()
          .isInstanceOfSatisfying(
              SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23503"));
    }
  }

  /** POOL_REUSE: one connection for everything, also after work that failed. */
  @Test
  void aConnectionKeepsNothingOfThePracticeBefore() throws SQLException {
    try (var real = dataSource.getConnection()) {
      var one = new Transactions(alwaysGiving(real));
      var first = PracticeScope.of(both.one().id());
      assertThat(practiceNow(one, first)).containsExactly(both.one().id().toString());
      assertThat(practiceNow(one, PracticeScope.NONE)).isEmpty();
      assertThat(practiceNow(one, PracticeScope.of(both.other().id())))
          .containsExactly(both.other().id().toString());

      assertThatThrownBy(() ->
              one.run(
                  first,
                  _ -> {
                    throw new IllegalStateException("invented");
                  }))
          .hasMessage("invented");
      // Also when somebody goes round the only way to the database.
      assertThat(PracticeTables.rows(real, "SELECT practice_id FROM core.session")).isEmpty();
      assertThat(practiceNow(one, PracticeScope.NONE)).isEmpty();
    }
  }

  private static List<String> practiceNow(Transactions one, PracticeScope scope) {
    return rowsAs(one, scope, "SELECT DISTINCT practice_id FROM core.session");
  }

  private static DataSource alwaysGiving(Connection real) {
    var kept =
        (Connection)
            Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (_, method, arguments) -> {
                  try {
                    return method.getName().equals("close") ? null : method.invoke(real, arguments);
                  } catch (InvocationTargetException e) {
                    throw e.getCause();
                  }
                });
    return (DataSource)
        Proxy.newProxyInstance(
            DataSource.class.getClassLoader(),
            new Class<?>[] {DataSource.class},
            (_, _, _) -> kept);
  }

  private static final String FUNCTIONS =
      "SELECT %s FROM pg_proc p JOIN pg_namespace n ON n.oid = pronamespace WHERE %s AND "
          + PracticeTables.OUR_SCHEMAS
          + " ORDER BY 1";

  /** Q-4: the only ways across practices, with every column that they give. */
  @Test
  void theLookupFunctionsAreExactlyThese() throws SQLException {
    var sql =
        FUNCTIONS.formatted(
            "p.oid::regprocedure || ' -> ' || pg_get_function_result(p.oid)", "prosecdef");
    assertThat(
            after(
                "CREATE FUNCTION public.more() RETURNS int LANGUAGE sql SECURITY DEFINER RETURN 1",
                sql))
        .contains("more() -> integer");
    assertThat(helper.asAdministrator(sql))
        .containsExactly(
            "core.find_due_clean_ups(timestamp with time zone) -> TABLE(found_practice_id uuid)",
            "core.find_due_emails(timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_invitation(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_open_invitations(text,timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_person(text) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_practices(uuid,text) -> TABLE(found_practice_id uuid, same_form boolean)",
            "core.find_practice(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_remembered_computer(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_sent_email(text) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_session(bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_set_up_link(bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.list_practices() -> TABLE(found_practice_id uuid, found_name text, found_abn text,"
                + " found_products text[], found_created_at timestamp with time zone)");
    assertThat(
            helper.asAdministrator(
                FUNCTIONS.formatted(
                    "DISTINCT concat_ws(' ', proowner::regrole, proconfig, proacl)", "prosecdef")))
        .containsExactly(
            "filesacross_lookup {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_lookup=X/filesacross_lookup,filesacross_app=X/filesacross_lookup}");
    assertThat(
            helper.asAdministrator(
                FUNCTIONS.formatted("p.oid::regprocedure::text", "NOT prosecdef")))
        .containsExactly("core.current_practice()", "core.is_platform()");
  }

  @Test
  void theRoleOfTheLookupsReadsExactlyTheseColumns() throws SQLException {
    var sql =
        """
        SELECT concat_ws(' ', nspname || '.' || table_name, privilege_type,
          string_agg(column_name, ' ' ORDER BY column_name))
        FROM information_schema.column_privileges JOIN pg_namespace ON nspname = table_schema
        WHERE grantee IN ('filesacross_lookup', 'PUBLIC') AND \
        """
            + PracticeTables.OUR_SCHEMAS
            + " GROUP BY nspname, table_name, privilege_type ORDER BY 1";
    assertThat(
            after("CREATE TABLE public.more (id int); GRANT SELECT ON public.more TO PUBLIC", sql))
        .contains("public.more SELECT id");
    assertThat(helper.asAdministrator(sql))
        .containsExactly(
            "core.email SELECT due_at id message_id practice_id state",
            "core.invitation SELECT email expires_at id practice_id state",
            "core.job SELECT due_at practice_id type",
            "core.person SELECT email id practice_id",
            "core.practice SELECT abn created_at form_id id name",
            "core.practice_product SELECT practice_id product switched_on",
            "core.remembered_computer SELECT id practice_id",
            "core.session SELECT id practice_id token_hash",
            "core.set_up_link SELECT id practice_id token_hash");
    assertThat(
            helper.asAdministrator(
                """
                SELECT nspname FROM pg_namespace
                WHERE has_schema_privilege('filesacross_lookup', oid, 'CREATE')\
                """))
        .isEmpty();
  }

  @Test
  void onlyThePlatformGetsTheListOfPractices() {
    var sql = "SELECT found_name FROM core.list_practices() ORDER BY 1";
    assertThat(rowsAs(transactions, PracticeScope.PLATFORM, sql))
        .containsExactly(both.one().name(), both.other().name());
    for (var scope : List.of(PracticeScope.NONE, PracticeScope.of(both.one().id()))) {
      assertThat(rowsAs(transactions, scope, sql)).isEmpty();
    }
  }

  private List<String> tables() throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection()) {
      var tables = new ArrayList<>(PracticeTables.owned(connection));
      tables.add(PracticeTables.PRACTICE);
      return tables;
    }
  }

  private static List<String> rowsAs(Transactions role, PracticeScope scope, String sql) {
    return role.run(scope, connection -> PracticeTables.rows(connection, sql));
  }

  private static int execute(Transactions role, PracticeScope scope, String sql) {
    return role.run(
        scope,
        connection -> {
          try (var statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
          }
        });
  }

  private static void assertRefusedByAPolicy(String table, ThrowingCallable work) {
    assertThatThrownBy(work)
        .as(table)
        .isInstanceOf(DatabaseException.class)
        .cause()
        .hasMessageContaining("row-level security policy");
  }

  /** A database that already holds a Super Admin, from before there were practices. */
  @Test
  void anExistingSuperAdminKeepsTheSessionAndTheHistory() throws SQLException {
    var database = helper.administratorDatabase();
    var name = "before_practices";
    helper.asAdministrator("DROP DATABASE IF EXISTS " + name);
    helper.asAdministrator("CREATE DATABASE " + name);
    helper.asAdministrator(
        "GRANT CONNECT, CREATE ON DATABASE " + name + " TO filesacross_migrator");
    database.setDatabaseName(name);
    var owner = helper.ownerDatabase();
    owner.setDatabaseName(name);
    try {
      Migrations.until("3", owner);
      var person = UUID.randomUUID();
      var strongest = new Transactions(database);
      execute(
          strongest,
          PracticeScope.NONE,
          """
          INSERT INTO core.person (id, email, role, created_at)
            VALUES ('%1$s', 'robin@clinic.example', 'SUPER_ADMIN', now());
          INSERT INTO core.set_up_link (id, person_id, token_hash, made_at, expires_at)
            VALUES (gen_random_uuid(), '%1$s', sha256('a'), now(), now() + interval '1 hour');
          INSERT INTO core.session (id, person_id, token_hash, started_at, expires_at)
            VALUES (gen_random_uuid(), '%1$s', sha256('a'), now(), now() + interval '1 hour');
          INSERT INTO core.remembered_computer
            VALUES (gen_random_uuid(), '%1$s', sha256('a'), now(), now() + interval '1 hour');
          INSERT INTO core.recovery_code VALUES ('%1$s', sha256('a'), gen_random_uuid(), now());
          INSERT INTO core.history
            VALUES (gen_random_uuid(), 'SIGNED_IN', now(), 'PERSON', '%1$s', '%1$s', '{}')\
          """
              .formatted(person));

      Migrations.until("latest", owner);

      var tables =
          List.of(
              "person",
              "set_up_link",
              "session",
              "remembered_computer",
              "recovery_code",
              "history");
      for (var table : tables) {
        var sql = "SELECT count(*) FROM core." + table;
        assertThat(rowsAs(new Transactions(owner), PracticeScope.PLATFORM, sql))
            .as(table)
            .containsExactly("1");
      }
      // The links still work: with the person, everything about the sign-in goes.
      execute(strongest, PracticeScope.NONE, "DELETE FROM core.person");
      assertThat(rowsAs(strongest, PracticeScope.NONE, "SELECT 1 FROM core.session")).isEmpty();
    } finally {
      helper.asAdministrator("DROP DATABASE " + name + " WITH (FORCE)");
    }
  }
}
