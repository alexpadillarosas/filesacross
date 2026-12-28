package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.server.testing.PasskeyHelper;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Practice;
import jakarta.inject.Inject;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Q-3 and Q-4: the database itself keeps practices apart. Nothing here uses a filter of the
 * application, and every table is found in the database.
 */
@ServerTest
class PracticeTablesTest {

  @Inject Transactions transactions;
  @Inject DataSource dataSource;
  @Inject SignInHelper helper;
  @Inject PasskeyHelper passkeys;
  @Inject TwoPractices practices;
  @Inject TestClock clock;

  private Both both;

  @BeforeEach
  void twoPracticesAndTheSuperAdmin() {
    helper.startEmpty();
    passkeys.complete();
    passkeys.ask();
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
          CREATE POLICY more ON core.session TO filesacross_disposal USING (true) | core.session needs exactly the policy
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
      for (var table : PracticeTables.ONLY_PLATFORM) {
        for (var practice : List.of(both.one(), both.other())) {
          assertThat(readAs(role, PracticeScope.of(practice.id()), table, "practice_id"))
              .as(table)
              .isEmpty();
        }
        assertThat(readAs(role, PracticeScope.NONE, table, "practice_id")).as(table).isEmpty();
        assertThat(readAs(role, PracticeScope.PLATFORM, table, "practice_id"))
            .as(table)
            .containsExactly("none");
      }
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

  /** Neither to another practice, nor to the own one, nor to the platform. */
  @Test
  void aPracticeAddsNothingToATableOfThePlatform() {
    var owner = new Transactions(helper.ownerDatabase());
    for (var table : PracticeTables.ONLY_PLATFORM) {
      var id =
          "SELECT column_name FROM information_schema.key_column_usage WHERE constraint_name ="
              + " '%s_pkey'".formatted(table.substring("core.".length()));
      var key = helper.asAdministrator(id).getFirst();
      for (var role : List.of(owner, transactions)) {
        var own = both.one().id();
        for (var whose : List.of("'" + both.other().id() + "'", "NULL")) {
          assertRefusedByAPolicy(
              table, () -> execute(role, PracticeScope.of(own), copyOf(table, key, whose)));
        }
        assertThatThrownBy(
                () -> execute(role, PracticeScope.of(own), copyOf(table, key, "'" + own + "'")))
            .cause()
            .hasMessageContaining("_only_super_admin");
      }
    }
  }

  /** One row of the platform, as text, that says it belongs to somebody else. */
  private String copyOf(String table, String key, String practice) {
    var columns =
        helper
            .asAdministrator(
                """
                SELECT string_agg(quote_ident(attname), ', ') FROM pg_attribute
                WHERE attrelid = '%s'::regclass AND attnum > 0 AND NOT attisdropped
                  AND attgenerated = '' AND attname <> 'practice_id'\
                """
                    .formatted(table))
            .getFirst();
    var row =
        helper
            .asAdministrator(
                "SELECT to_jsonb(t) FROM %s t ORDER BY %s LIMIT 1".formatted(table, key))
            .getFirst();
    return "INSERT INTO %s (practice_id, %s) SELECT %s, %s FROM jsonb_populate_record(NULL::%s, '%s')"
        .formatted(table, columns, practice, columns, table, row.replace("'", "''"));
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
      "SELECT %s FROM pg_proc p JOIN pg_namespace n ON n.oid = pronamespace WHERE %s"
          // The functions of an extension belong to it. Which ones there are is tested below.
          + " AND NOT EXISTS (SELECT FROM pg_depend WHERE classid = 'pg_proc'::regclass"
          + " AND objid = p.oid AND deptype = 'e') AND "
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
            "core.find_access_grant(bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_due_clean_ups(timestamp with time zone) -> TABLE(found_practice_id uuid)",
            "core.find_due_emails(timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_grant(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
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
            "core.find_super_admin(bytea,uuid,timestamp with time zone) -> TABLE(found_id uuid)",
            "core.find_visitor_session(bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.list_practice_checks() -> TABLE(found_practice_id uuid, is_complete boolean,"
                + " was_checked boolean, found_kinds text[], found_checked_by uuid[],"
                + " found_checked_at timestamp with time zone[], found_email_state text,"
                + " found_email_try_failed boolean, found_email_report text)",
            "core.list_practices() -> TABLE(found_practice_id uuid, found_name text, found_abn text,"
                + " found_products text[], found_created_at timestamp with time zone)",
            "transfers.find_due_deletions(timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.find_due_sendings(timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.list_directory_calls(boolean,uuid,integer)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.was_added_by(uuid,uuid) -> boolean");
    assertThat(
            helper.asAdministrator(
                FUNCTIONS.formatted(
                    "DISTINCT concat_ws(' ', proowner::regrole, proconfig, proacl)", "prosecdef")))
        .containsExactly(
            "filesacross_lookup {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_lookup=X/filesacross_lookup,filesacross_app=X/filesacross_lookup}",
            // Only the command that deletes learns what is due.
            "filesacross_lookup {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_lookup=X/filesacross_lookup,filesacross_disposal=X/filesacross_lookup}");
    assertThat(
            helper.asAdministrator(
                FUNCTIONS.formatted("p.oid::regprocedure::text", "NOT prosecdef")))
        .containsExactly(
            "core.count_identity_change()",
            "core.count_reply_inbox_change()",
            "core.current_checks(uuid)",
            "core.current_practice()",
            "core.end_link_visits()",
            "core.is_platform()",
            "core.keep_passkeys_only()",
            "core.last_checked_identity(uuid)",
            "core.refuse_later_end()",
            "core.refuse_link_for_super_admin()",
            "transfers.allows_status(text,text,text)",
            "transfers.check_address_call()",
            "transfers.check_address_problem()",
            "transfers.check_signed_recipient()",
            "transfers.check_status()",
            "transfers.keep_ended_call()",
            "transfers.keep_signed()",
            "transfers.may_be_forgotten(uuid)",
            "transfers.note_status()",
            "transfers.renew_address_mark()",
            "transfers.words_of(text)");
  }

  @Test
  void theExtensionsAreExactlyThese() {
    assertThat(
            helper.asAdministrator(
                "SELECT extname || ' ' || extnamespace::regnamespace FROM pg_extension ORDER BY 1"))
        .containsExactly("pg_trgm transfers", "plpgsql pg_catalog");
    assertThat(
            helper.asAdministrator(
                """
                SELECT proname FROM pg_proc JOIN pg_depend ON objid = pg_proc.oid
                WHERE classid = 'pg_proc'::regclass AND deptype = 'e' AND prosecdef\
                """))
        .isEmpty();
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
            "core.access_grant SELECT id practice_id token_hash",
            "core.email SELECT due_at id message_id practice_id practice_identity_id report state"
                + " template try_failed",
            "core.invitation SELECT email expires_at id practice_id state",
            "core.job SELECT due_at practice_id type",
            "core.person SELECT email id practice_id removed_at",
            "core.practice SELECT abn colour created_at form_id id identity_version name phone software"
                + " state time_zone",
            "core.practice_check SELECT checked_at checked_by identity_id kind practice_id",
            "core.practice_identity SELECT abn id name phone practice_id reply_inbox version",
            "core.practice_product SELECT practice_id product switched_on",
            "core.remembered_computer SELECT id practice_id",
            "core.reply_inbox SELECT address practice_id state",
            "core.session SELECT expires_at id person_id practice_id step token_hash",
            "core.set_up_link SELECT id practice_id token_hash",
            "core.visitor_session SELECT id practice_id token_hash",
            "transfers.directory_addition SELECT added_by entry_id",
            "transfers.directory_address SELECT entry_id",
            "transfers.directory_call SELECT called_at entry_id id practice_id state",
            "transfers.request SELECT delete_at id practice_id sending_next status");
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
      assertThat(rowsAs(transactions, scope, "SELECT is_complete FROM core.list_practice_checks()"))
          .isEmpty();
    }
  }

  /** The two rules about checks see only what whoever asks can see. */
  @Test
  void theChecksOfAnotherPracticeAreNotFound() {
    var other = both.other().id();
    helper.asAdministrator(
        """
        UPDATE core.reply_inbox SET state = 'CONFIRMED', confirmed_at = now(),
          address = 'checked@clinic.example' WHERE practice_id = '%s'\
        """
            .formatted(other));
    helper.asAdministrator(
        "UPDATE core.practice SET phone = '0255509999' WHERE id = '%s'".formatted(other));
    helper.asAdministrator(
        """
        UPDATE core.practice_identity SET version =
          (SELECT identity_version FROM core.practice WHERE id = '%1$s') WHERE practice_id = '%1$s'\
        """
            .formatted(other));
    var sql = "SELECT found_kind FROM core.current_checks('%s')".formatted(other);

    assertThat(rowsAs(transactions, PracticeScope.of(other), sql)).containsExactly("CALL");
    for (var scope :
        List.of(PracticeScope.NONE, PracticeScope.PLATFORM, PracticeScope.of(both.one().id()))) {
      assertThat(rowsAs(transactions, scope, sql)).isEmpty();
    }
  }

  /**
   * Whoever changes one of the four details, and in whatever way, ends the checks: the version goes
   * up each time, also when the old value comes back. The server's role can't change an ABN at all.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          owner server | UPDATE core.practice SET name = 'Other' | UPDATE core.practice SET name = 'Before'
          owner server | UPDATE core.practice SET phone = '0255505678' | UPDATE core.practice SET phone = '0255501234'
          owner server | UPDATE core.practice SET phone = NULL | UPDATE core.practice SET phone = '0255501234'
          owner | UPDATE core.practice SET abn = '28999999902' | UPDATE core.practice SET abn = '47999999901'
          owner | UPDATE core.reply_inbox SET address = 'b@clinic.example' | UPDATE core.reply_inbox SET address = 'a@clinic.example'
          owner server | UPDATE core.reply_inbox SET state = 'ENDED' | UPDATE core.reply_inbox SET state = 'CONFIRMED'
          owner server | DELETE FROM core.reply_inbox | INSERT INTO core.reply_inbox (id, address, saved_at, state, confirmed_at) VALUES (gen_random_uuid(), 'a@clinic.example', now(), 'CONFIRMED', now())
          """)
  void eachChangeOfACheckedDetailIsCounted(String roles, String change, String back) {
    var id = both.one().id();
    helper.asAdministrator(
        """
        UPDATE core.practice SET name = 'Before', abn = '47999999901', phone = '0255501234'
        WHERE id = '%s'\
        """
            .formatted(id));
    helper.asAdministrator(
        """
        UPDATE core.reply_inbox SET address = 'a@clinic.example', state = 'CONFIRMED',
          confirmed_at = now() WHERE practice_id = '%s'\
        """
            .formatted(id));
    var ofOther = version(both.other());
    var connections =
        Map.of("owner", new Transactions(helper.ownerDatabase()), "server", transactions);
    for (var role : roles.split(" ")) {
      for (var one : List.of(change, back)) {
        var before = version(both.one());
        assertThat(execute(connections.get(role), PracticeScope.of(id), one)).as(one).isEqualTo(1);
        assertThat(version(both.one())).as(role + ": " + one).isEqualTo(before + 1);
      }
    }
    assertThat(version(both.other())).isEqualTo(ofOther);
  }

  @Test
  void theCountNeverGoesDownAndOtherChangesDontRaiseIt() {
    var scope = PracticeScope.of(both.one().id());
    var before = version(both.one());
    for (var change :
        List.of(
            "UPDATE core.practice SET name = name, phone = phone, colour = '#112233'",
            "UPDATE core.practice SET details_version = details_version + 1",
            "UPDATE core.reply_inbox SET codes_sent = codes_sent + 1",
            "UPDATE core.reply_inbox SET state = 'ENDED'",
            "INSERT INTO core.reply_inbox (id, address, saved_at)"
                + " VALUES (gen_random_uuid(), 'a@clinic.example', now())")) {
      assertThat(execute(transactions, scope, change)).as(change).isEqualTo(1);
    }
    assertThat(version(both.one())).isEqualTo(before);

    execute(transactions, scope, "UPDATE core.practice SET name = 'Other'");
    execute(transactions, scope, "UPDATE core.practice SET identity_version = 1");
    execute(transactions, scope, "UPDATE core.practice SET identity_version = 1, name = 'Third'");
    assertThat(version(both.one())).isEqualTo(before + 3);
  }

  private int version(Practice practice) {
    return Integer.parseInt(
        helper
            .asAdministrator(
                "SELECT identity_version FROM core.practice WHERE id = '%s'"
                    .formatted(practice.id()))
            .getFirst());
  }

  /** With nobody in it any more, and with a Reply Inbox in use, which is counted when it goes. */
  @Test
  void aPracticeThatIsDeletedTakesItsChecksAndReplyInboxWithIt() throws SQLException {
    var id = both.one().id();
    for (var statement :
        List.of(
            "UPDATE core.reply_inbox SET state = 'CONFIRMED', confirmed_at = now() WHERE practice_id",
            "DELETE FROM core.session WHERE practice_id",
            "DELETE FROM core.set_up_link WHERE practice_id",
            "DELETE FROM core.remembered_computer WHERE practice_id",
            "DELETE FROM core.recovery_code WHERE practice_id",
            "DELETE FROM core.practice_check WHERE practice_id",
            "DELETE FROM transfers.request WHERE practice_id",
            "DELETE FROM transfers.signer_check WHERE practice_id",
            "DELETE FROM transfers.signer WHERE practice_id",
            "DELETE FROM transfers.signed_form WHERE practice_id",
            "DELETE FROM transfers.signed_recipient WHERE practice_id",
            "DELETE FROM core.stored_file WHERE practice_id",
            "DELETE FROM transfers.signing_pack WHERE practice_id",
            "DELETE FROM transfers.directory_addition WHERE practice_id",
            "DELETE FROM transfers.directory_call WHERE practice_id",
            "DELETE FROM core.access_grant WHERE practice_id",
            "DELETE FROM core.person WHERE practice_id",
            "DELETE FROM core.history WHERE practice_id",
            "DELETE FROM core.practice WHERE id")) {
      helper.asAdministrator("%s = '%s'".formatted(statement, id));
    }
    for (var table : List.of("reply_inbox", "practice_identity")) {
      assertThat(helper.asAdministrator("SELECT DISTINCT practice_id FROM core." + table))
          .as(table)
          .containsExactly(both.other().id().toString());
    }
  }

  private List<String> tables() throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection()) {
      var tables = new ArrayList<>(PracticeTables.owned(connection));
      tables.removeAll(PracticeTables.ONLY_PLATFORM);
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

  private interface InOldDatabase {
    void run(PGSimpleDataSource administrator, PGSimpleDataSource owner) throws SQLException;
  }

  private void withOldDatabase(String version, InOldDatabase work) throws SQLException {
    var database = helper.administratorDatabase();
    var name = "older_release";
    helper.asAdministrator("DROP DATABASE IF EXISTS " + name);
    helper.asAdministrator("CREATE DATABASE " + name);
    helper.asAdministrator(
        "GRANT CONNECT, CREATE ON DATABASE " + name + " TO filesacross_migrator");
    database.setDatabaseName(name);
    var owner = helper.ownerDatabase();
    owner.setDatabaseName(name);
    try {
      Migrations.until(version, owner);
      work.run(database, owner);
    } finally {
      helper.asAdministrator("DROP DATABASE " + name + " WITH (FORCE)");
    }
  }

  /** A database that already holds a Super Admin, from before there were practices. */
  @Test
  void anExistingSuperAdminKeepsTheSessionAndTheHistory() throws SQLException {
    withOldDatabase("3", this::keepsTheSuperAdmin);
  }

  private void keepsTheSuperAdmin(PGSimpleDataSource database, PGSimpleDataSource owner)
      throws SQLException {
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
            "person", "set_up_link", "session", "remembered_computer", "recovery_code", "history");
    for (var table : tables) {
      var sql = "SELECT count(*) FROM core." + table;
      assertThat(rowsAs(new Transactions(owner), PracticeScope.PLATFORM, sql))
          .as(table)
          .containsExactly("1");
    }
    // The links still work: with the person, everything about the sign-in goes.
    execute(strongest, PracticeScope.NONE, "DELETE FROM core.person");
    assertThat(rowsAs(strongest, PracticeScope.NONE, "SELECT 1 FROM core.session")).isEmpty();
  }

  /** Emails call a practice from before by the name that the Super Admin gave it (AD-9). */
  @Test
  void anExistingPracticeKeepsItsFirstNameForEmails() throws SQLException {
    withOldDatabase(
        "6",
        (database, owner) -> {
          var strongest = new Transactions(database);
          execute(
              strongest,
              PracticeScope.NONE,
              """
              INSERT INTO core.practice (id, name, abn, form_id, created_at) VALUES
                ('%1$s', 'Typed Later', '47999999901', gen_random_uuid(), now()),
                ('%2$s', 'Never Changed', '28999999902', gen_random_uuid(), now());
              INSERT INTO core.history
                (id, type, happened_at, actor_kind, subject_id, details, practice_id) VALUES
                (gen_random_uuid(), 'PRACTICE_DETAILS_CHANGED', now(), 'VISITOR', '%1$s',
                  '{"NAME":{"OLD":"Second","NEW":"Typed Later"}}', '%1$s'),
                (gen_random_uuid(), 'PRACTICE_DETAILS_CHANGED', now() - interval '1 day', 'VISITOR',
                  '%1$s', '{"NAME":{"OLD":"First","NEW":"Second"}}', '%1$s'),
                (gen_random_uuid(), 'PRACTICE_DETAILS_CHANGED', now(), 'VISITOR', '%2$s',
                  '{"PHONE":{"OLD":null,"NEW":"0255501234"}}', '%2$s')\
              """
                  .formatted(both.one().id(), both.other().id()));

          Migrations.until("latest", owner);

          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      "SELECT name || ': ' || given_name FROM core.practice ORDER BY name"))
              .containsExactly("Never Changed: Never Changed", "Typed Later: First");
          try (var connection = database.getConnection()) {
            assertThat(PracticeTables.problems(connection)).isEmpty();
          }
        });
  }

  /**
   * Requests from before Story 2.8 get their ends too. What was closed long ago isn't deleted at
   * once, and what was signed never.
   */
  @Test
  void requestsFromBeforeGetTheirEnds() throws SQLException {
    withOldDatabase(
        "19",
        (database, owner) -> {
          var strongest = new Transactions(database);
          execute(
              strongest,
              PracticeScope.NONE,
              """
              INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at, time_zone)
              VALUES ('%1$s', 'A', 'A', '47999999901', gen_random_uuid(), now(), 'Australia/Sydney');
              INSERT INTO transfers.directory_entry
                (id, name, suburb, state, phone, listing, needs_approval)
              VALUES ('%1$s', 'A', 'B', 'NSW', '0255501234', 'https://a.example', false);
              INSERT INTO core.person (id, email, role, created_at, practice_id)
              VALUES ('%1$s', 'kim@clinic.example', 'STAFF', now(), '%1$s');
              INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_phone,
                someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, 'A', '1970-01-01',
                '0491570006', false, gen_random_uuid(), '%1$s', now(), '%1$s'
              FROM generate_series(1, 9) n;
              INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
                created_at, practice_id)
              SELECT id, id, '%1$s', translate('222-22' || right(id::text, 1), '15680', 'CFGHJ'),
                'WAITING_FOR_SIGNATURE', '2027-09-25T01:00:00Z', now(), '%1$s'
              FROM transfers.signing_pack;
              INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details,
                practice_id)
              SELECT gen_random_uuid(), 'REQUEST_STATUS_CHANGED', now(), 'VISITOR', id,
                '{"STATUS": {"OLD": null, "NEW": "WAITING_FOR_SIGNATURE"}}', '%1$s'
              FROM transfers.request;
              UPDATE transfers.signing_pack SET signed_at = '2027-08-31T01:00:00Z'
              WHERE right(id::text, 1) IN ('2', '3', '5');
              UPDATE transfers.signing_pack SET signed_at = '2019-08-31T01:00:00Z'
              WHERE right(id::text, 1) IN ('7', '8');
              UPDATE transfers.request SET status_since = '2020-01-01T00:00:00Z'
              WHERE right(id::text, 1) = '6';
              UPDATE transfers.request SET status = 'READY_TO_SEND'
              WHERE right(id::text, 1) IN ('2', '3', '7', '8');
              INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details,
                practice_id)
              SELECT gen_random_uuid(), 'REQUEST_STATUS_CHANGED', now(), 'VISITOR', id,
                '{"STATUS": {"OLD": "WAITING_FOR_SIGNATURE", "NEW": "READY_TO_SEND"}}', '%1$s'
              FROM transfers.request WHERE status = 'READY_TO_SEND';
              UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF',
                status_since = '2020-01-01T00:00:00Z' WHERE right(id::text, 1) IN ('3', '4', '5', '8')\
              """
                  .formatted(both.one().id()));

          Migrations.until("latest", owner);

          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT concat_ws(' ', right(id::text, 1), status, only_waited,
                        CASE WHEN sign_by = now_then + interval '7 days' THEN 'a week' ELSE sign_by::text END,
                        CASE WHEN send_by = now_then + interval '7 days' THEN 'a week' ELSE send_by::text END,
                        delete_at - closed_at)
                      FROM transfers.request,
                        (SELECT max(closed_at) AS now_then FROM transfers.request) m ORDER BY 1\
                      """))
              .containsExactly(
                  // Waits: 14 days by the clock on the wall, over the change to summer time.
                  "1 WAITING_FOR_SIGNATURE t 2027-10-09 00:00:00+00",
                  "2 READY_TO_SEND f 2028-02-29 00:00:00+00",
                  // Signed and then closed: it stays.
                  "3 CLOSED f 2028-02-29 00:00:00+00",
                  "4 CLOSED t 7 days",
                  // Closed before the others of its pack were signed.
                  "5 CLOSED t 7 days",
                  // Both were over already, so there is still a week for them.
                  "6 WAITING_FOR_SIGNATURE t a week",
                  "7 READY_TO_SEND f a week",
                  // Nothing gives more time to what has ended.
                  "8 CLOSED f 2020-02-29 00:00:00+00",
                  "9 WAITING_FOR_SIGNATURE t 2027-10-09 00:00:00+00");
          try (var connection = database.getConnection()) {
            assertThat(PracticeTables.problems(connection)).isEmpty();
          }
        });
  }

  /**
   * What was signed before Story 3.3 names its Old Practices too, and nothing else does. The first
   * pack has three Requests, and one of them was closed before the signature.
   */
  @Test
  void formsFromBeforeNameTheirOldPractices() throws SQLException {
    withOldDatabase(
        "22",
        (database, owner) -> {
          var strongest = new Transactions(database);
          execute(
              strongest,
              PracticeScope.NONE,
              """
              INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at, time_zone)
              VALUES ('%1$s', 'A', 'A', '47999999901', gen_random_uuid(), now(), 'Australia/Sydney');
              INSERT INTO core.person (id, email, role, created_at, practice_id)
              VALUES ('%1$s', 'kim@clinic.example', 'STAFF', now(), '%1$s');
              INSERT INTO transfers.directory_entry
                (id, name, suburb, state, phone, listing, needs_approval)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, 'Old ' || n, 'B',
                'NSW', '025550123' || n, 'https://a.example', false FROM generate_series(1, 3) n;
              INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_phone,
                someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, 'A', '1970-01-01',
                '0491570006', false, gen_random_uuid(), '%1$s', now(), '%1$s'
              FROM generate_series(1, 3) n;
              INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
                sign_by, created_at, practice_id)
              SELECT gen_random_uuid(), p.id, e.id,
                translate('222-2' || right(p.id::text, 1) || right(e.id::text, 1), '1', 'C'),
                'WAITING_FOR_SIGNATURE', now(), now(), now(), '%1$s'
              FROM transfers.signing_pack p CROSS JOIN transfers.directory_entry e
              WHERE right(p.id::text, 1) = '1' OR right(e.id::text, 1) = '1';
              UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF',
                sign_by = NULL WHERE right(pack_id::text, 1) = '1' AND right(entry_id::text, 1) = '3';
              UPDATE transfers.signing_pack SET signed_at = now() WHERE right(id::text, 1) IN ('1', '2');
              UPDATE transfers.request SET status = 'READY_TO_SEND', sign_by = NULL, send_by = now()
              WHERE status <> 'CLOSED' AND right(pack_id::text, 1) IN ('1', '2');
              UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF'
              WHERE right(pack_id::text, 1) = '2'\
              """
                  .formatted(both.one().id()));

          Migrations.until("latest", owner);

          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT concat_ws(' ', right(pack_id::text, 1), right(entry_id::text, 1),
                        practice_id) FROM transfers.signed_recipient ORDER BY 1\
                      """))
              .containsExactly(
                  "1 1 " + both.one().id(),
                  "1 2 " + both.one().id(),
                  // Signed and then closed.
                  "2 1 " + both.one().id());
          try (var connection = database.getConnection()) {
            assertThat(PracticeTables.problems(connection)).isEmpty();
          }
        });
  }

  /**
   * Codes from before Story 3.4 have a hash that nobody can compare any more. They end with their
   * emails, and another one can be asked for at once. That an address can't get emails is still
   * known.
   */
  @Test
  void codesFromBeforeEndAndWhatIsKnownOfTheAddressStays() throws SQLException {
    withOldDatabase(
        "23",
        (database, owner) -> {
          var strongest = new Transactions(database);
          var practice = both.one().id();
          execute(
              strongest,
              PracticeScope.NONE,
              """
              INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)
              VALUES ('%1$s', 'A', 'A', '47999999901', gen_random_uuid(), now());
              INSERT INTO core.reply_inbox (id, address, state, saved_at, practice_id)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid,
                'inbox' || n || '@clinic.example', state, now(), '%1$s'
              FROM (VALUES (1, 'WAITING')) AS t (n, state);
              INSERT INTO core.access_code (id, purpose, reply_inbox_id, code_hash, made_at,
                expires_at, practice_id)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, 'CONFIRM_REPLY_INBOX',
                '00000000-0000-0000-0000-000000000001', '$argon2id$old', now() - interval '1 minute',
                now() + interval '19 minutes', '%1$s' FROM generate_series(1, 5) n;
              INSERT INTO core.email (id, template, access_code_id, state, message_id, report,
                valid_until, due_at, practice_id)
              SELECT gen_random_uuid(), 'REPLY_INBOX_CODE',
                format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, 'SENT', 'm' || n, report,
                now(), now(), '%1$s'
              FROM (VALUES (1, NULL), (2, 'NO_MAILBOX'), (3, 'COMPLAINT'), (4, 'DELIVERED'))
                AS t (n, report);
              INSERT INTO core.email (id, template, access_code_id, recipient, subject, body,
                closed_link, valid_until, due_at, practice_id)
              VALUES (gen_random_uuid(), 'REPLY_INBOX_CODE', '00000000-0000-0000-0000-000000000005',
                'inbox1@clinic.example', 'a', 'b', 'c', now(), now(), '%1$s')\
              """
                  .formatted(practice));

          Migrations.until("latest", owner);

          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT concat_ws(' ', right(c.id::text, 1), report, c.ended_at IS NOT NULL,
                        num_nonnulls(code_hash, key_version))
                      FROM core.access_code c JOIN core.email e ON e.access_code_id = c.id ORDER BY 1\
                      """))
              .containsExactly("2 NO_MAILBOX t 0", "3 COMPLAINT t 0");
          assertThat(rowsAs(strongest, PracticeScope.NONE, "SELECT count(*)::text FROM core.email"))
              .containsExactly("2");
          // As the service counts them: neither of the two that stay is one that works.
          execute(
              strongest,
              PracticeScope.NONE,
              """
              INSERT INTO core.access_code (id, purpose, reply_inbox_id, code_hash, key_version,
                made_at, expires_at, practice_id)
              VALUES (gen_random_uuid(), 'CONFIRM_REPLY_INBOX',
                '00000000-0000-0000-0000-000000000001', sha256('new'), 1, now(),
                now() + interval '20 minutes', '%s')\
              """
                  .formatted(practice));
          try (var connection = database.getConnection()) {
            assertThat(PracticeTables.problems(connection)).isEmpty();
          }
        });
  }
}
