package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Template;
import com.filesacross.core.gate.GrantPurpose;
import com.filesacross.core.settings.Running;
import com.filesacross.core.settings.Setting;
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
import java.util.Arrays;
import java.util.HashSet;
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
    helper.asAdministrator(
        """
        INSERT INTO core.practice_help (id, session_id, helped_practice_id, started_at, ends_at)
        SELECT gen_random_uuid(), id, '%s', started_at, expires_at FROM core.session
        WHERE practice_id IS NULL LIMIT 1\
        """
            .formatted(both.one().id()));
    for (var practice : List.of(both.one(), both.other())) {
      practices.confirmAddress(practice, practice.directoryEntry());
      practices.addReceipt(practice);
      practices.addPaperForm(practice);
    }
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
          CREATE TABLE core.new_one (practice_id uuid NOT NULL REFERENCES core.practice); ALTER TABLE core.new_one ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY; CREATE POLICY own ON core.new_one USING (practice_id = core.current_practice()) | core.new_one needs a reason in PracticeTables why it is closed
          CREATE POLICY helping ON core.stored_file USING (practice_id = core.helped_practice()) | core.stored_file needs exactly the policies for helping []
          CREATE POLICY helping ON transfers.request FOR SELECT USING (practice_id = core.helped_practice()) | transfers.request needs exactly the policies for helping []
          CREATE POLICY helping_too ON core.email FOR SELECT USING (practice_id = core.helped_practice()) | core.email needs exactly the policies for helping
          ALTER POLICY helping ON core.email USING (practice_id = core.helped_practice() AND template IN ('INVITATION', 'REQUEST')) | core.email needs exactly the policies for helping
          ALTER POLICY helping ON core.person USING (core.helped_practice() IS NOT NULL) | core.person needs exactly the policies for helping
          ALTER POLICY helping ON core.person USING (practice_id = core.helped_practice() OR practice_id IS NOT NULL) | core.person needs exactly the policies for helping
          CREATE POLICY helping_adds ON core.session FOR INSERT WITH CHECK (practice_id = core.helped_practice()) | core.session needs exactly the policies for helping
          DROP POLICY helping ON core.recovery_code; CREATE POLICY helping ON core.recovery_code USING (practice_id = core.helped_practice()) | core.recovery_code needs exactly the policies for helping
          DROP POLICY helping ON core.session | core.session needs exactly the policies for helping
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
      // Whoever adds it must still say that it stays closed while the Super Admin helps.
      assertThat(PracticeTables.problems(connection))
          .singleElement()
          .asString()
          .startsWith("transfers.new_one needs a reason in PracticeTables why it is closed");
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

  /**
   * AD-3: whoever helps a practice reaches its settings and accounts, and nothing else. The test
   * above shows that each of these tables has a row of that practice. Only the list of Old
   * Practices stays readable, because its search would lose its index: see the next test.
   */
  @Test
  void whoeverHelpsAPracticeSeesNothingOfRequestsOrPatients() throws SQLException {
    var all = new ArrayList<>(tables());
    all.addAll(PracticeTables.ONLY_PLATFORM);
    assertThat(all).filteredOn(table -> table.startsWith("transfers.")).hasSizeGreaterThan(9);
    // So that no table of transfers looks closed only because it is empty.
    addWhatIsLeftOfChanges();
    var ofTransfers =
        helper.asAdministrator(
            """
            SELECT table_schema || '.' || table_name FROM information_schema.tables
            WHERE table_schema = 'transfers' ORDER BY 1\
            """);
    assertThat(ofTransfers)
        .contains("transfers.directory_address")
        .allSatisfy(table ->
            assertThat(helper.asAdministrator("SELECT count(*) FROM " + table))
                .as("Rows of %s. Add one to TwoPractices", table)
                .isNotEqualTo(List.of("0")));
    for (var role : List.of(transactions, new Transactions(helper.ownerDatabase()))) {
      for (var practice : List.of(both.one(), both.other())) {
        var helping = PracticeScope.helping(practice.id());
        for (var table : all) {
          var column = table.equals(PracticeTables.PRACTICE) ? "id" : "practice_id";
          var seen = readAs(role, helping, table, column);
          if (PracticeTables.OPEN_WHILE_HELPING.containsKey(table)) {
            assertThat(seen).as(table).isSubsetOf(practice.id().toString());
          } else {
            assertThat(seen).as(table).isEmpty();
          }
          if (table.startsWith("transfers.")) {
            assertThat(seen).as(table).isEmpty();
          }
        }
        assertThat(readAs(role, helping, "core.person", "practice_id"))
            .containsExactly(practice.id().toString());
      }
    }
  }

  private void addWhatIsLeftOfChanges() {
    helper.asAdministrator(
        "INSERT INTO transfers.past_hold (entry_id, mark, began, ended)"
            + " SELECT id, gen_random_uuid(), now(), now() FROM transfers.directory_entry LIMIT 1");
    helper.asAdministrator(
        "INSERT INTO transfers.stopped_mailbox VALUES ('stopped@old.example', 'RETURNED')");
    helper.asAdministrator(
        "INSERT INTO transfers.renewed_mark VALUES (gen_random_uuid(), gen_random_uuid())");
  }

  @Test
  void theStoppedMailboxesAreClosedWhileHelping() {
    addWhatIsLeftOfChanges();
    var all = "SELECT address FROM transfers.stopped_mailbox";
    var own = both.one().id();
    for (var role : List.of(transactions, new Transactions(helper.ownerDatabase()))) {
      assertThat(rowsAs(role, PracticeScope.of(own), all)).containsExactly("stopped@old.example");
      assertThat(rowsAs(role, PracticeScope.helping(own), all)).isEmpty();
    }
  }

  /** The addresses belong to no practice, so nothing but this one policy hides them. */
  @Test
  void theAddressesOfOldPracticesAreClosedWhileHelping() {
    var all = "SELECT address FROM transfers.directory_address ORDER BY 1";
    var addresses = helper.asAdministrator(all);
    assertThat(addresses).hasSize(2);
    var own = both.one().id();
    var owner = new Transactions(helper.ownerDatabase());
    for (var role : List.of(transactions, owner)) {
      assertThat(rowsAs(role, PracticeScope.of(own), all)).isEqualTo(addresses);
      assertThat(rowsAs(role, PracticeScope.helping(own), all)).isEmpty();
    }
    for (var change :
        List.of(
            "UPDATE transfers.directory_address SET address = 'invented@old.example'",
            "DELETE FROM transfers.directory_address")) {
      assertThat(execute(owner, PracticeScope.helping(own), change)).as(change).isZero();
    }
    assertRefusedByAPolicy(
        "transfers.directory_address",
        () ->
            execute(
                owner,
                PracticeScope.helping(own),
                """
                INSERT INTO transfers.directory_address (entry_id, address)
                VALUES ('%s', 'invented@old.example')\
                """
                    .formatted(both.one().directoryEntry())));
    assertThat(helper.asAdministrator(all)).isEqualTo(addresses);
  }

  /** The only exception, which says nothing about any practice of ours or any Patient. */
  @Test
  void onlyTheListOfOldPracticesStaysReadableWhileHelping() {
    var helping = PracticeScope.helping(both.one().id());
    var shared =
        helper.asAdministrator(
            """
            SELECT table_schema || '.' || table_name FROM information_schema.tables
            WHERE table_schema = 'transfers' AND table_name NOT IN ('past_hold', 'renewed_mark') ORDER BY 1\
            """);
    // The application has no right to it at all, so nobody needs a policy.
    assertThatThrownBy(() -> rowsAs(transactions, helping, "SELECT '1' FROM transfers.past_hold"))
        .hasStackTraceContaining("permission denied");
    assertThat(shared)
        .filteredOn(table ->
            !rowsAs(transactions, helping, "SELECT '1' FROM " + table + " LIMIT 1").isEmpty())
        .containsExactly("transfers.directory_entry");
    // The reason: with a policy that asks something, this would read every entry.
    List<String> plan =
        transactions.run(
            PracticeScope.of(both.one().id()),
            connection -> {
              PracticeTables.rows(connection, "SELECT set_config('enable_seqscan', 'off', true)");
              return PracticeTables.rows(
                  connection,
                  "EXPLAIN SELECT id FROM transfers.directory_entry WHERE search_words LIKE '%norwood%'"
                      + " OR 'norwood' OPERATOR(transfers.<%) search_words");
            });
    assertThat(plan).anySatisfy(line -> assertThat(line).contains("directory_entry_search"));
    assertRefusedByAPolicy(
        "transfers.directory_entry",
        () ->
            execute(
                transactions,
                helping,
                """
                INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
                  needs_approval) VALUES (gen_random_uuid(), 'A', 'B', 'NSW', '0255501234',
                  'https://a.example', false)\
                """));
    var owner = new Transactions(helper.ownerDatabase());
    for (var change :
        List.of(
            "UPDATE transfers.directory_entry SET name = 'A'",
            "DELETE FROM transfers.directory_entry")) {
      assertThat(execute(owner, helping, change)).as(change).isZero();
    }
  }

  /** Also with the role that owns the tables, so only the policies can refuse it. */
  @Test
  void whoeverHelpsAPracticeChangesNothingElse() {
    var owner = new Transactions(helper.ownerDatabase());
    var own = both.one().id();
    var helping = PracticeScope.helping(own);
    for (var table : PracticeTables.CLOSED_WHILE_HELPING) {
      if (!PracticeTables.ONLY_PLATFORM.contains(table)) {
        assertRefusedByAPolicy(table, () -> execute(owner, helping, sameRow(table, own)));
      }
      assertThat(execute(owner, helping, "DELETE FROM " + table)).as(table).isZero();
      assertThat(
              execute(owner, helping, "UPDATE %s SET practice_id = practice_id".formatted(table)))
          .as(table)
          .isZero();
    }
    for (var table : PracticeTables.OPEN_WHILE_HELPING.keySet()) {
      assertRefusedByAPolicy(
          table, () -> execute(owner, helping, sameRow(table, both.other().id())));
      if (!table.equals(PracticeTables.PRACTICE)) {
        assertThat(
                execute(
                    owner,
                    helping,
                    "DELETE FROM %s WHERE practice_id = '%s'".formatted(table, both.other().id())))
            .as(table)
            .isZero();
      }
    }
  }

  /** An INSERT of a row that this practice has already. A policy is asked before a key. */
  private String sameRow(String table, UUID practice) {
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
                    .formatted(table, column, practice))
            .getFirst();
    return "INSERT INTO %s (%s) SELECT %s FROM jsonb_populate_record(NULL::%s, '%s')"
        .formatted(table, columns, columns, table, row.replace("'", "''"));
  }

  /**
   * Each table that is open is tried with each command, on rows of the practice itself. What the
   * mode doesn't need is refused, also to the role that owns the tables.
   */
  @Test
  void whoeverHelpsAPracticeHasOnlyTheCommandsThatAreNamed() {
    var owner = new Transactions(helper.ownerDatabase());
    var own = both.one().id();
    var helping = PracticeScope.helping(own);
    PracticeTables.OPEN_WHILE_HELPING.forEach((table, commands) -> {
      if (table.equals("core.history") || commands.equals(List.of("ALL"))) {
        return;
      }
      var isOpen = commands.stream().map(command -> command.split(" ")[0]).toList();
      var column = table.equals(PracticeTables.PRACTICE) ? "id" : "practice_id";
      if (!isOpen.contains("INSERT")) {
        assertRefusedByAPolicy(table, () -> execute(owner, helping, sameRow(table, own)));
      }
      if (!isOpen.contains("UPDATE")) {
        assertThat(execute(owner, helping, "UPDATE %s SET %s = %2$s".formatted(table, column)))
            .as("UPDATE of %s", table)
            .isZero();
      }
      if (!isOpen.contains("DELETE")) {
        assertThat(execute(owner, helping, "DELETE FROM " + table))
            .as("DELETE from %s", table)
            .isZero();
      }
    });
    for (var table :
        List.of(
            "session", "recovery_code", "remembered_computer", "access_grant", "visitor_session")) {
      assertThat(PracticeTables.OPEN_WHILE_HELPING.get("core." + table))
          .as(table)
          .noneMatch(command -> command.startsWith("INSERT") || command.startsWith("ALL"));
    }
  }

  /** The names in the policies are the ones that the program has, and each later one is decided. */
  @Test
  void eachKindOfGrantEmailAndWorkIsOpenOrClosedForAReason() {
    var signing =
        Arrays.stream(GrantPurpose.values())
            .filter(purpose -> purpose.device() != null)
            // Whoever has it is no visitor of the practice, and got it at their own address.
            .filter(purpose -> purpose != GrantPurpose.SIGN_BY_EMAIL)
            .map(Enum::name)
            .toList();
    for (var command : PracticeTables.OPEN_WHILE_HELPING.get("core.access_grant")) {
      assertThat(kindsIn(command)).containsExactlyInAnyOrderElementsOf(signing);
    }
    var emails = new HashSet<String>();
    PracticeTables.OPEN_WHILE_HELPING
        .get("core.email")
        .forEach(command -> emails.addAll(kindsIn(command)));
    assertThat(emails).doesNotContainAnyElementsOf(PracticeTables.EMAILS_CLOSED_WHILE_HELPING);
    emails.addAll(PracticeTables.EMAILS_CLOSED_WHILE_HELPING);
    assertThat(emails)
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(Template.values()).map(Enum::name).toList());
    assertThat(kindsIn(PracticeTables.OPEN_WHILE_HELPING.get("core.job").getFirst()))
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(Setting.values())
                .filter(Running::canCountForOpenWork)
                .map(Enum::name)
                .toList());
  }

  private static List<String> kindsIn(String command) {
    var words = List.of(command.split(" "));
    return words.subList(1, words.size());
  }

  /** What another business opened stays hidden, also when it were in the table of the signers. */
  @Test
  void aSessionOfAGrantForSomethingElseStaysHidden() {
    var own = both.one().id();
    var helping = PracticeScope.helping(own);
    var ofSigners = "SELECT count(*) FROM core.visitor_session";
    var before = rowsAs(transactions, helping, ofSigners);
    assertThat(before).isNotEqualTo(List.of("0"));
    helper.asAdministrator(
        """
        INSERT INTO core.visitor_session (id, grant_id, token_hash, started_at, ends_at, practice_id)
        VALUES (gen_random_uuid(), '%s', sha256('invented'), now(), now() + interval '1 day', '%s')\
        """
            .formatted(both.one().link(), own));
    assertThat(rowsAs(transactions, PracticeScope.of(own), ofSigners)).isNotEqualTo(before);
    assertThat(rowsAs(transactions, helping, ofSigners)).isEqualTo(before);
    assertThat(
            execute(
                transactions,
                helping,
                "DELETE FROM core.visitor_session WHERE grant_id = '%s'"
                    .formatted(both.one().link())))
        .isZero();
  }

  /** These tables are open, but not what they hold about Requests. */
  @Test
  void whoeverHelpsAPracticeSeesNoRowAboutARequest() {
    var own = both.one().id();
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, details, practice_id)
        SELECT gen_random_uuid(), type, now(), 'JOB', '{}', '%s'
        FROM unnest(ARRAY['REQUEST_STATUS_CHANGED', 'SIGNING_ENDED', 'LINK_OPENED', 'SIGNED_IN',
          'SETTING_APPLIED', 'ROLE_CHANGED', 'SOMETHING_LATER', 'SIGNED_FORM_COPY_SAVED',
          'SIGNED_FORM_NOT_READABLE', 'ENDED_EMAIL_NOT_DELIVERED',
          'NOTE_DELETED', 'RECORDS_SENT', 'UNSENT_FILES_DELETED', 'FILES_REFUSED', 'FILES_LEFT_OUT',
          'FILES_TAKEN_BACK', 'FILES_RETURNED', 'CHECK_DELAYED',
          'SIGNING_LINK_EMAILED', 'SIGNING_LINK_RETURNED',
          'FILES_CONFIRMED', 'FILE_NOT_THEIRS', 'SENT_FILE_REMOVED', 'FILES_RECEIVED',
          'RECEIPT_NOT_DELIVERED', 'FILE_DOWNLOADED', 'ARRIVAL_EMAIL_NOT_DELIVERED',
          'RECEIVED_FILES_CONFIRMED', 'UNCONFIRMED_FILES_DELETED',
          'DELETION_WARNING_NOT_DELIVERED',
          'CALL_AGAIN_CHOSEN', 'PERSON_TOLD', 'MORE_FILES_ASKED']) type\
        """
            .formatted(own));
    helper.asAdministrator(
        """
        INSERT INTO core.email (id, template, about_id, state, message_id, valid_until, due_at,
          practice_id)
        VALUES (gen_random_uuid(), 'REQUEST_ENDS_SOON', gen_random_uuid(), 'SENT', 'invented-1',
          now(), now(), '%s')\
        """
            .formatted(own));
    var helping = PracticeScope.helping(own);
    // How many Requests a new time was used for isn't told either.
    assertThat(
            rowsAs(transactions, PracticeScope.of(own), "SELECT DISTINCT type FROM core.history"))
        .contains("SETTING_APPLIED");
    assertThat(rowsAs(transactions, helping, "SELECT DISTINCT type FROM core.job")).isEmpty();
    assertThat(rowsAs(transactions, helping, "SELECT DISTINCT type FROM core.history"))
        .containsExactly("ROLE_CHANGED");
    assertThat(rowsAs(transactions, helping, "SELECT DISTINCT template FROM core.email"))
        .containsExactly("INVITATION");
    assertThat(rowsAs(transactions, helping, "SELECT DISTINCT purpose FROM core.access_code"))
        .containsExactly("CONFIRM_REPLY_INBOX");
    assertThat(rowsAs(transactions, helping, "SELECT DISTINCT purpose FROM core.access_grant"))
        .containsExactly("SIGN_ON_TABLET");
    assertThat(
            rowsAs(
                transactions,
                helping,
                """
                SELECT count(*) FROM core.visitor_session s
                WHERE NOT EXISTS (SELECT FROM core.access_grant g WHERE g.id = s.grant_id)\
                """))
        .containsExactly("0");
    assertRefusedByAPolicy(
        "core.history",
        () ->
            execute(
                transactions,
                helping,
                """
                INSERT INTO core.history (id, type, happened_at, actor_kind, details)
                VALUES (gen_random_uuid(), 'REQUEST_STATUS_CHANGED', now(), 'JOB', '{}')\
                """));
  }

  /** A connection that was used for this keeps nothing of it either. */
  @Test
  void nothingIsLeftOfTheHelpedPractice() throws SQLException {
    try (var real = dataSource.getConnection()) {
      var one = new Transactions(alwaysGiving(real));
      var helping = PracticeScope.helping(both.one().id());
      assertThat(practiceNow(one, helping)).containsExactly(both.one().id().toString());
      assertThat(practiceNow(one, PracticeScope.NONE)).isEmpty();
      assertThat(practiceNow(one, PracticeScope.of(both.other().id())))
          .containsExactly(both.other().id().toString());
      assertThat(PracticeTables.rows(real, "SELECT practice_id FROM core.session")).isEmpty();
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
      var insert = sameRow(table, both.other().id());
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
            // Only how many wait too long, over all practices.
            "core.count_late_files(timestamp with time zone,timestamp with time zone,timestamp with"
                + " time zone) -> TABLE(found_kind text, found_count bigint)",
            "core.find_access_grant(bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_due_check(timestamp with time zone,uuid,uuid[])"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_due_clean_ups(timestamp with time zone) -> TABLE(found_practice_id uuid)",
            "core.find_due_emails(timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_due_removals(timestamp with time zone) -> TABLE(found_practice_id uuid)",
            "core.find_due_scans(timestamp with time zone,integer)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_grant(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_incoming_file(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_invitation(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_open_invitations(text,timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_outside_entries(uuid[]) -> TABLE(found_id uuid, found_practice_id uuid,"
                + " found_count bigint, found_oldest timestamp with time zone)",
            "core.find_page_visit(uuid,bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_person(text) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_practice_help(bytea,uuid,timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid,"
                + " found_ends_at timestamp with time zone)",
            "core.find_practices(uuid,text) -> TABLE(found_practice_id uuid, same_form boolean)",
            "core.find_practice(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
            // Also for a page that is off, and for an address that looks the same. Whoever asks
            // says the
            // same for every reason.
            "core.find_public_page(text) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_remembered_computer(uuid) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_sent_email(text) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_session(bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_set_up_link(bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_super_admin(bytea,uuid,timestamp with time zone) -> TABLE(found_id uuid)",
            "core.find_taken_files(timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.find_visitor_session(bytea) -> TABLE(found_id uuid, found_practice_id uuid)",
            "core.held_spans(uuid,timestamp with time zone) -> TABLE(found_began timestamp with time"
                + " zone, found_ended timestamp with time zone)",
            "core.list_practice_checks() -> TABLE(found_practice_id uuid, is_complete boolean,"
                + " was_checked boolean, found_kinds text[], found_checked_by uuid[],"
                + " found_checked_at timestamp with time zone[], found_email_state text,"
                + " found_email_try_failed boolean, found_email_report text)",
            "core.list_practices() -> TABLE(found_practice_id uuid, found_name text, found_abn text,"
                + " found_products text[], found_created_at timestamp with time zone)",
            "core.list_practice_stops() -> TABLE(found_practice_id uuid, found_id uuid,"
                + " found_kind text, found_reason text, found_started_at timestamp with time zone,"
                + " found_started_by uuid, found_ended_at timestamp with time zone,"
                + " found_ended_by uuid)",
            // Only about a file of the practice in whose transaction it is called.
            "core.note_file_alert(uuid,text) -> void",
            // It says only whether an alert is due, and writes that it was made.
            "core.note_scan_alert(text,uuid,timestamp with time zone) -> boolean",
            // Not a way across practices: its role sees only the practice of the transaction.
            "core.number_outside_entry() -> trigger",
            // Which addresses nobody can take any more, and not whose they are.
            "core.taken_addresses(text[]) -> TABLE(found_address text)",
            // Only how many files it is about.
            "core.tell_file_alerts(text,uuid,timestamp with time zone) -> bigint",
            // Only how many wait too long, as above.
            "transfers.count_late_ends(timestamp with time zone) -> bigint",
            "transfers.count_late_releases(timestamp with time zone)"
                + " -> TABLE(found_kind text, found_count bigint)",
            // A number without any name. The program tells nobody.
            "transfers.count_reminders(text,timestamp with time zone) -> bigint",
            "transfers.entries_on_hold(timestamp with time zone) -> TABLE(found_entry_id uuid)",
            "transfers.find_due_changes(timestamp with time zone,uuid,uuid)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.find_due_deletions(timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.find_due_deliveries(timestamp with time zone,timestamp with time zone,timestamp"
                + " with time zone,timestamp with time zone,timestamp with time zone,uuid)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.find_due_sendings(timestamp with time zone)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.find_practices_to_move(uuid) -> TABLE(found_practice_id uuid)",
            "transfers.find_releasable_deliveries(timestamp with time zone,uuid)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.find_requests_to_remind(text[],date[],integer[],integer,"
                + "timestamp with time zone,uuid[],integer)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.find_requests_to_tidy(timestamp with time zone,uuid)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.find_request(text) -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.has_reversed_change(uuid) -> boolean",
            "transfers.is_confirmed_again(uuid,uuid) -> boolean",
            "transfers.is_mark_since(uuid,uuid) -> boolean",
            // It says only yes or no, about an address that whoever asks knows already.
            "transfers.is_report_of_now(uuid,text,timestamp with time zone,boolean) -> boolean",
            "transfers.is_same_person(uuid,uuid) -> boolean",
            // This one and those that remember a mailbox write what nobody else may write.
            "transfers.keep_hold() -> trigger",
            "transfers.list_address_changes(boolean,uuid,integer) -> TABLE(found_id uuid,"
                + " found_practice_id uuid, found_requests bigint, found_practices bigint)",
            "transfers.list_directory_calls(boolean,uuid,integer)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.list_waiting_entries(uuid,uuid,integer)"
                + " -> TABLE(found_id uuid, found_practice_id uuid)",
            "transfers.note_confirmed_again() -> trigger",
            "transfers.other_practice_waits_for(uuid,uuid,text) -> boolean",
            "transfers.practice_of_pending_change(uuid) -> uuid",
            // This one goes into the practice whose proposal ends, and gives nothing back.
            "transfers.reject_what_waits() -> trigger",
            "transfers.remember_late_report(text,text) -> void",
            "transfers.remember_stopped_mailbox() -> trigger",
            // The support view. The next ones that take an entry give nothing without it.
            "transfers.support_emails(uuid,integer) -> TABLE(found_template text, found_made_at"
                + " timestamp with time zone, found_state text)",
            "transfers.support_files(uuid,integer) -> TABLE(found_round integer, found_number"
                + " integer, found_state text, found_since timestamp with time zone, found_size"
                + " bigint, found_virus boolean, found_why text)",
            "transfers.support_find(uuid) -> TABLE(found_practice_id uuid)",
            "transfers.support_history(uuid,integer) -> TABLE(found_id uuid, found_type"
                + " text, found_at timestamp with time zone, found_by text, found_old_status text,"
                + " found_new_status text, found_reason text, found_old_day date, found_new_day"
                + " date, found_files integer, found_number integer, found_round integer,"
                + " found_days integer, found_wrong_tries integer)",
            "transfers.support_openings(uuid,integer) -> TABLE(found_id uuid, found_at"
                + " timestamp with time zone, found_by uuid, found_practice text, found_reference"
                + " text)",
            "transfers.support_problems(timestamp with time zone,timestamp with time"
                + " zone,timestamp with time zone,timestamp with time zone,timestamp with time"
                + " zone,timestamp with time zone,timestamp with time zone,timestamp with time"
                + " zone,timestamp with time zone,integer) ->"
                + " TABLE(found_id uuid, found_reference text, found_new_practice text,"
                + " found_old_practice text, found_kind text, found_since timestamp with time zone)",
            "transfers.support_request(uuid,timestamp with time zone) -> TABLE(found_id uuid, found_reference text,"
                + " found_new_practice text, found_old_practice text, found_status text,"
                + " found_status_since timestamp with time zone, found_made_at timestamp with time"
                + " zone, found_first_sent_at timestamp with time zone, found_patient_name text,"
                + " found_date_of_birth date, found_closed_reason text, found_not_sent text,"
                + " found_sign_by timestamp with time zone, found_send_by timestamp with time"
                + " zone, found_delete_at timestamp with time zone, found_suspended boolean)",
            "transfers.support_search(text,uuid,timestamp with time zone,uuid,integer) ->"
                + " TABLE(found_id uuid, found_reference text, found_new_practice text,"
                + " found_old_practice text, found_status text, found_status_since timestamp with"
                + " time zone, found_made_at timestamp with time zone, found_first_sent_at"
                + " timestamp with time zone)",
            "transfers.was_added_by(uuid,uuid) -> boolean",
            "transfers.was_sent_to(uuid) -> boolean",
            "transfers.who_is_behind(uuid[]) -> TABLE(found_id uuid, found_added_by uuid,"
                + " found_confirmed_by uuid, found_proof_id uuid)");
    assertThat(
            helper.asAdministrator(
                FUNCTIONS.formatted(
                    "DISTINCT concat_ws(' ', proowner::regrole, proconfig, proacl)", "prosecdef")))
        .containsExactly(
            // A trigger asks this one too.
            "filesacross_lookup {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_lookup=X/filesacross_lookup,filesacross_app=X/filesacross_lookup"
                + ",filesacross_migrator=X/filesacross_lookup}",
            "filesacross_lookup {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_lookup=X/filesacross_lookup,filesacross_app=X/filesacross_lookup}",
            // Only the command that deletes learns what is due.
            "filesacross_lookup {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_lookup=X/filesacross_lookup,filesacross_disposal=X/filesacross_lookup}",
            // It says whose proposal waits, so only a trigger asks it.
            "filesacross_lookup {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_lookup=X/filesacross_lookup,filesacross_migrator=X/filesacross_lookup}",
            // It demands its proof, as the trigger for the same table.
            "filesacross_migrator {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_migrator=X/filesacross_migrator,filesacross_app=X/filesacross_migrator}",
            // Nobody calls these. Each runs when its table changes.
            "filesacross_migrator {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_migrator=X/filesacross_migrator}",
            // The only ones that can give the name of a patient across practices.
            "filesacross_support {\"search_path=pg_catalog, pg_temp\"}"
                + " {filesacross_support=X/filesacross_support,filesacross_app=X/filesacross_support}");
    assertThat(
            helper.asAdministrator(
                FUNCTIONS.formatted("p.oid::regprocedure::text", "NOT prosecdef")))
        .containsExactly(
            "core.address_likeness(text)",
            "core.check_incoming_file()",
            "core.check_incoming_file_steps()",
            "core.check_practice_stop()",
            "core.check_public_page_address()",
            "core.check_stop()",
            "core.count_identity_change()",
            "core.count_reply_inbox_change()",
            "core.current_checks(uuid)",
            "core.current_practice()",
            "core.end_link_visits()",
            "core.end_with_stops(timestamp with time zone,timestamp with time zone,timestamp with time"
                + " zone)",
            "core.end_with_stops(timestamp with time zone,timestamp with time zone,timestamp with time"
                + " zone,uuid)",
            "core.helped_practice()",
            "core.is_platform()",
            "core.keep_passkeys_only()",
            "core.last_checked_identity(uuid)",
            "core.refuse_later_end()",
            "core.refuse_link_for_super_admin()",
            "core.refuse_use_undone()",
            "transfers.allows_status(text,text,text)",
            "transfers.check_address_call()",
            "transfers.check_address_change()",
            "transfers.check_address_problem()",
            "transfers.check_delivery()",
            "transfers.check_entry_decision()",
            "transfers.check_moved_request()",
            "transfers.check_note()",
            "transfers.check_note_deletion()",
            "transfers.check_paper_form()",
            "transfers.check_patient_call()",
            "transfers.check_signed_recipient()",
            "transfers.check_signed_request()",
            "transfers.check_status()",
            "transfers.check_whole_release()",
            "transfers.has_report(text,text)",
            "transfers.keep_ended_call()",
            "transfers.keep_never_left()",
            "transfers.keep_sending()",
            "transfers.keep_signed()",
            "transfers.looks_ready(uuid)",
            "transfers.may_be_forgotten(uuid)",
            "transfers.note_status()",
            "transfers.renew_address_mark()",
            "transfers.support_decision(text)",
            "transfers.support_emails_about(uuid)",
            "transfers.support_end(uuid,timestamp with time zone,timestamp with time zone,timestamp"
                + " with time zone)",
            "transfers.support_entry(uuid)",
            "transfers.support_number(jsonb)",
            "transfers.support_refusal(text)",
            "transfers.support_statuses(text)",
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
            "core.email SELECT about_id due_at id message_id practice_id practice_identity_id report state"
                + " template try_failed",
            "core.incoming_file SELECT asked_at cancelled_at check_tries checking_since delete_at finished_at"
                + " id next_check next_try original_gone_at passed_at practice_id removing_since"
                + " scan_asked_at scan_tries state stored_name subject_id taken_until",
            "core.invitation SELECT email expires_at id practice_id state",
            "core.job SELECT due_at practice_id type",
            "core.outside_counter SELECT line_id",
            "core.outside_entry SELECT happened_at id line_id number practice_id",
            "core.page_visit SELECT page_id practice_id token_hash",
            "core.person SELECT email id practice_id removed_at",
            "core.practice SELECT abn colour created_at form_id id identity_version name phone software"
                + " state time_zone",
            "core.practice_check SELECT checked_at checked_by identity_id kind practice_id",
            "core.practice_help SELECT ends_at helped_practice_id id session_id",
            "core.practice_identity SELECT abn id name phone practice_id reply_inbox version",
            "core.practice_product SELECT practice_id product switched_on",
            "core.practice_stop SELECT ended_at ended_by id kind practice_id reason started_at"
                + " started_by",
            "core.public_page_address SELECT likeness page_id practice_id",
            "core.refused_file SELECT left_out_at noted refused_at replaced_by subject_id",
            "core.remembered_computer SELECT id practice_id",
            "core.reply_inbox SELECT address practice_id state",
            "core.session SELECT expires_at id person_id practice_id step token_hash",
            "core.set_up_link SELECT id practice_id token_hash",
            "core.upload_start SELECT practice_id started_at",
            "core.visitor_session SELECT id practice_id token_hash",
            "transfers.address_change SELECT decide_by ended_at entry_id id new_address new_mark"
                + " old_mark platform_by practice_id proposed_at remind_at reminded_at restored_mark"
                + " reversed_at second_by_platform state",
            "transfers.delivery SELECT answered_at copy_next_at copy_until copying_since delay_told_at"
                + " id last_warned_at practice_id question_told_at released_at request_id round sent_at state"
                + " trying trying_since",
            "transfers.directory_addition SELECT added_at added_by entry_id practice_id",
            "transfers.directory_address SELECT address entry_id mark problem",
            "transfers.directory_call SELECT about_mark address called_at decided_by_platform"
                + " ended_at entry_id id practice_id state",
            "transfers.directory_entry SELECT id is_rejected needs_approval same_as state",
            "transfers.paper_form SELECT request_id",
            "transfers.past_hold SELECT began ended entry_id mark",
            "transfers.renewed_mark SELECT earlier_mark later_mark",
            "transfers.request SELECT address_noted delete_at entry_id id is_urgent pack_id paused_until practice_id"
                + " reference remind_from remind_on reminders_ran_out_at sending_next sent_mark sent_urgent status status_since",
            "transfers.request_reminder SELECT asked_on grant_id made_at made_on never_left_at request_id",
            "transfers.request_sending SELECT address entry_id grant_id mark practice_id request_id"
                + " sent_at",
            "transfers.signed_recipient SELECT entry_id pack_id",
            "transfers.signing_pack SELECT id signed_at");
    assertThat(
            helper.asAdministrator(
                """
                SELECT nspname FROM pg_namespace
                WHERE has_schema_privilege('filesacross_lookup', oid, 'CREATE')\
                """))
        .isEmpty();
  }

  /** No address, phone number, signer, file name or word that somebody typed. */
  @Test
  void theRoleOfTheSupportViewReadsExactlyTheseColumns() {
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', nspname || '.' || table_name, privilege_type,
                  string_agg(column_name, ' ' ORDER BY column_name))
                FROM information_schema.column_privileges
                  JOIN pg_namespace ON nspname = table_schema
                WHERE grantee IN ('filesacross_support', 'PUBLIC') AND \
                """
                    + PracticeTables.OUR_SCHEMAS
                    + " GROUP BY nspname, table_name, privilege_type ORDER BY 1"))
        .containsExactly(
            "core.access_code SELECT grant_id id",
            "core.access_grant SELECT id purpose subject_id",
            "core.email SELECT about_id access_code_id due_at id report state template"
                + " try_failed",
            "core.history SELECT actor_id actor_kind details happened_at id practice_id"
                + " subject_id type",
            "core.incoming_file SELECT asked_at cancelled_at checking_since delete_at"
                + " finished_at id number original_gone_at passed_at practice_id purpose"
                + " removing_since size started_at state subject_id virus_found_at",
            "core.person SELECT id practice_id role",
            "core.practice SELECT id name",
            "core.practice_stop SELECT ended_at kind practice_id started_at",
            "core.refused_file SELECT id left_out_at refused_at replaced_by size subject_id why",
            "core.stored_file SELECT changed_at id",
            "transfers.delivery SELECT id last_warned_at released_at request_id round"
                + " sent_at state trying trying_since",
            "transfers.directory_entry SELECT id name",
            "transfers.paper_form SELECT file_id request_id",
            "transfers.receipt SELECT file_id request_id",
            "transfers.request SELECT closed_reason created_at delete_at entry_id id"
                + " not_sent pack_id practice_id reference send_by sending_at sending_next sign_by"
                + " status status_since",
            "transfers.request_answer SELECT id request_id",
            "transfers.request_reminder SELECT id request_id",
            "transfers.request_sending SELECT request_id sent_at",
            "transfers.signed_form SELECT file_id pack_id",
            "transfers.signing_pack SELECT date_of_birth id patient_name");
    assertThat(
            helper.asAdministrator(
                """
                SELECT nspname FROM pg_namespace
                WHERE has_schema_privilege('filesacross_support', oid, 'CREATE')\
                """))
        .isEmpty();
    // Nor may it call a function that could tell it more.
    assertThat(
            helper.asAdministrator(
                FUNCTIONS.formatted(
                    "p.oid::regprocedure::text",
                    "has_function_privilege('filesacross_support', p.oid, 'EXECUTE')"
                        + " AND proowner <> 'filesacross_support'::regrole")))
        .containsExactly(
            "core.is_platform()",
            "transfers.looks_ready(uuid)",
            "transfers.support_decision(text)",
            "transfers.support_emails_about(uuid)",
            "transfers.support_end(uuid,timestamp with time zone,timestamp with time zone,timestamp"
                + " with time zone)",
            "transfers.support_entry(uuid)",
            "transfers.support_number(jsonb)",
            "transfers.support_refusal(text)",
            "transfers.support_statuses(text)");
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

  /** Otherwise work for one practice could keep the alert back for a day. */
  @Test
  void onlyThePlatformNotesAnAlert() {
    var sql = "SELECT core.note_scan_alert('SCAN_LATE', gen_random_uuid(), now())::text";
    for (var scope : List.of(PracticeScope.NONE, PracticeScope.of(both.one().id()))) {
      assertThatThrownBy(() -> rowsAs(transactions, scope, sql))
          .hasStackTraceContaining("Only the platform alerts itself");
    }
    assertThat(rowsAs(transactions, PracticeScope.PLATFORM, sql)).containsExactly("true");
    assertThat(rowsAs(transactions, PracticeScope.PLATFORM, sql)).containsExactly("false");
  }

  /** And nobody else takes away what the Super Admin wasn't told yet. */
  @Test
  void onlyThePlatformTellsWhatWasNotedAboutAFile() {
    var file = both.one().upload();
    var note = "SELECT core.note_file_alert('%s', 'RECORD_MISSING')::text".formatted(file);
    // No practice notes anything about a file of another one.
    for (var scope :
        List.of(PracticeScope.NONE, PracticeScope.PLATFORM, PracticeScope.of(both.other().id()))) {
      rowsAs(transactions, scope, note);
    }
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.file_alert")).containsExactly("0");
    rowsAs(transactions, PracticeScope.of(both.one().id()), note);
    rowsAs(transactions, PracticeScope.of(both.one().id()), note);
    assertThat(helper.asAdministrator("SELECT file_id || ' ' || kind FROM core.file_alert"))
        .containsExactly(file + " RECORD_MISSING");
    var tell = "SELECT core.tell_file_alerts('RECORD_MISSING', gen_random_uuid(), now())::text";
    for (var scope : List.of(PracticeScope.NONE, PracticeScope.of(both.one().id()))) {
      assertThatThrownBy(() -> rowsAs(transactions, scope, tell))
          .hasStackTraceContaining("Only the platform alerts itself");
    }
    assertThat(rowsAs(transactions, PracticeScope.PLATFORM, tell)).containsExactly("1");
    assertThat(rowsAs(transactions, PracticeScope.PLATFORM, tell)).containsExactly("0");
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.file_alert")).containsExactly("0");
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
            "UPDATE core.incoming_file SET state = 'REMOVING', removing_since = now(),"
                + " next_try = now(), cancelled_at = now() WHERE practice_id",
            "DELETE FROM core.incoming_file WHERE practice_id",
            "DELETE FROM core.upload_start WHERE practice_id",
            "DELETE FROM core.refused_file WHERE practice_id",
            "DELETE FROM transfers.receipt WHERE practice_id",
            "DELETE FROM core.invitation_answer WHERE practice_id",
            "DELETE FROM transfers.delivery WHERE practice_id",
            "DELETE FROM transfers.paper_signer_check WHERE practice_id",
            "DELETE FROM transfers.paper_form WHERE practice_id",
            "DELETE FROM transfers.request WHERE practice_id",
            "DELETE FROM transfers.signer_check WHERE practice_id",
            "DELETE FROM transfers.signer WHERE practice_id",
            "DELETE FROM transfers.signed_form WHERE practice_id",
            "DELETE FROM transfers.signed_recipient WHERE practice_id",
            "DELETE FROM core.stored_file WHERE practice_id",
            "DELETE FROM transfers.form_email WHERE practice_id",
            "DELETE FROM transfers.typed_recipient WHERE practice_id",
            "DELETE FROM transfers.signing_pack WHERE practice_id",
            "DELETE FROM transfers.directory_addition WHERE practice_id",
            "DELETE FROM transfers.directory_call WHERE practice_id",
            "DELETE FROM transfers.address_change WHERE practice_id",
            "DELETE FROM core.access_grant WHERE practice_id",
            "DELETE FROM core.person WHERE practice_id",
            "DELETE FROM core.history WHERE practice_id",
            "DELETE FROM core.outside_entry WHERE practice_id",
            "DELETE FROM transfers.form_spam_report WHERE practice_id",
            // Nobody else may ever get its address, so a practice with one can't be deleted before.
            "DELETE FROM core.public_page_address WHERE practice_id",
            "DELETE FROM core.public_page WHERE practice_id",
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
   * What was sent before Story 3.9 gets the mark of its address, and its link the same one. One
   * Request went to the address of now, and one to another one, which works no more. The release
   * before can still run beside it, and may make no link that stands on nothing.
   */
  @Test
  void whatWasSentBeforeGetsTheMarkOfItsAddress() throws SQLException {
    withOldDatabase(
        "31",
        (database, owner) -> {
          var strongest = new Transactions(database);
          execute(
              strongest,
              PracticeScope.NONE,
              """
              SET LOCAL session_replication_role = replica;
              INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)
              VALUES ('%1$s', 'A', 'A', '47999999901', gen_random_uuid(), now());
              INSERT INTO core.person (id, email, role, created_at, practice_id)
              VALUES ('%1$s', 'kim@clinic.example', 'STAFF', now(), '%1$s');
              INSERT INTO transfers.directory_entry
                (id, name, suburb, state, phone, listing, needs_approval)
              VALUES ('%1$s', 'A', 'B', 'NSW', '0255501234', 'https://a.example', false);
              INSERT INTO transfers.directory_address (entry_id, address)
              VALUES ('%1$s', 'now@old.example');
              INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
                created_at, practice_id, sent_to)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, gen_random_uuid(),
                '%1$s', reference, status, now(), now(), '%1$s', sent_to
              FROM (VALUES (1, 'CCC-222', 'SENT', 'now@old.example'),
                (2, 'DDD-222', 'SENT', 'before@old.example'),
                (3, 'FFF-222', 'READY_TO_SEND', NULL)) AS t (n, reference, status, sent_to);
              INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
                made_at, expires_at, ended_at, end_reason, practice_id)
              SELECT gen_random_uuid(), 'UPLOAD', id, sha256((id || over::text)::bytea), 1, '%1$s',
                now(), now() + interval '60 days', CASE WHEN over THEN now() END,
                CASE WHEN over THEN 'REPLACED' END, '%1$s'
              FROM transfers.request, (VALUES (true), (false)) AS o (over) WHERE sent_to IS NOT NULL\
              """
                  .formatted(both.one().id()));

          Migrations.until("latest", owner);

          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT concat_ws(' ', right(r.id::text, 1), g.id IS NOT NULL, r.sent_mark IS NOT NULL,
                        r.sent_mark IS NOT DISTINCT FROM a.mark, g.ended_at IS NULL,
                        g.basis IS NOT NULL, g.basis = r.sent_mark)
                      FROM transfers.request r JOIN transfers.directory_address a USING (entry_id)
                        LEFT JOIN core.access_grant g ON g.subject_id = r.id ORDER BY 1\
                      """))
              .containsExactly(
                  "1 t t t f f", "1 t t t t t t", "2 t t f f f", "2 t t f t t t", "3 f f f t f");
          assertThatThrownBy(() ->
                  execute(
                      strongest,
                      PracticeScope.NONE,
                      """
                      INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version,
                        made_by, made_at, expires_at, practice_id)
                      VALUES (gen_random_uuid(), 'UPLOAD', '00000000-0000-0000-0000-000000000003',
                        sha256('a'), 1, '%1$s', now(), now() + interval '60 days', '%1$s')\
                      """
                          .formatted(both.one().id())))
              .hasStackTraceContaining("access_grant_live_basis_check");
          try (var connection = database.getConnection()) {
            assertThat(PracticeTables.problems(connection)).isEmpty();
          }
        });
  }

  /**
   * What was sent before Story 3.10: where each link went is only known for the last one, and for
   * earlier ones with the same mark. Two entries with one mailbox are both stopped from now on.
   */
  @Test
  void whatWasSentBeforeKnowsWhereItWent() throws SQLException {
    withOldDatabase(
        "32",
        (database, owner) -> {
          var strongest = new Transactions(database);
          execute(
              strongest,
              PracticeScope.NONE,
              """
              SET LOCAL session_replication_role = replica;
              INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)
              VALUES ('%1$s', 'A', 'A', '47999999901', gen_random_uuid(), now());
              INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at, time_zone)
              VALUES ('%2$s', 'B', 'B', '98999999903', gen_random_uuid(), now(), 'Australia/Perth');
              INSERT INTO core.person (id, email, role, created_at, practice_id)
              VALUES ('%1$s', 'kim@clinic.example', 'STAFF', now(), '%1$s');
              INSERT INTO transfers.directory_entry
                (id, name, suburb, state, phone, listing, needs_approval)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, 'A' || n, 'B', 'NSW',
                '025550123' || n, 'https://a.example', false FROM generate_series(1, 6) AS n;
              INSERT INTO transfers.directory_address (entry_id, address, mark, problem)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, address,
                format('00000000-0000-0000-0000-0000000000a%%s', n)::uuid, problem
              FROM (VALUES (1, 'one@old.example', 'RETURNED'), (2, 'one@old.example', NULL),
                (3, 'three@old.example', NULL), (4, 'four@old.example', NULL),
                (5, 'five@old.example', NULL), (6, 'six@old.example', 'RETURNED'))
                AS t (n, address, problem);
              INSERT INTO transfers.stopped_mailbox VALUES ('six@old.example', 'COMPLAINT');
              INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
                called_by, called_at, ended_at, needs_second, state, practice_id)
              SELECT gen_random_uuid(), entry_id, gen_random_uuid(), '0255501233',
                'https://a.example', address, '%1$s', '2026-12-01T20:00:00Z', '2026-12-05T20:00:00Z',
                false, 'CONFIRMED', '%1$s'
              FROM transfers.directory_address WHERE problem IS NULL AND address <> 'one@old.example';
              INSERT INTO transfers.address_change (id, entry_id, form_id, phone, listing,
                old_address, new_address, old_mark, new_mark, proposed_by, proposed_at, remind_at,
                decide_by, state, ended_at, second_by, second_at, reversed_by, reversed_at,
                restored_mark, practice_id)
              SELECT gen_random_uuid(), entry::uuid, gen_random_uuid(), '0255501233',
                'https://a.example', old, new, gen_random_uuid(), new_mark::uuid, gen_random_uuid(),
                '2026-12-03T15:30:00Z', '2026-12-04T15:30:00Z', '2026-12-06T15:30:00Z', 'APPROVED',
                '2026-12-04T20:00:00Z', gen_random_uuid(), '2026-12-04T20:00:00Z',
                CASE WHEN back IS NOT NULL THEN gen_random_uuid() END,
                CASE WHEN back IS NOT NULL THEN '2026-12-05T00:00:00Z'::timestamptz END, back::uuid,
                '%2$s'
              FROM (VALUES
                ('00000000-0000-0000-0000-000000000004', 'before@old.example', 'four@old.example',
                  '00000000-0000-0000-0000-0000000000a4', NULL),
                ('00000000-0000-0000-0000-000000000005', 'five@old.example', 'wrong@old.example',
                  '00000000-0000-0000-0000-0000000000c5', '00000000-0000-0000-0000-0000000000a5'))
                AS t (entry, old, new, new_mark, back);
              INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
                created_at, practice_id, sent_to, sent_mark, is_urgent)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, gen_random_uuid(),
                '00000000-0000-0000-0000-000000000003', reference, status, now(), now(), '%1$s',
                sent_to, mark::uuid, true
              FROM (VALUES
                (1, 'CCC-222', 'SENT', 'three@old.example', '00000000-0000-0000-0000-0000000000a3'),
                (2, 'DDD-222', 'READY_TO_SEND', NULL, NULL),
                (3, 'FFF-222', 'REFUSED', 'three@old.example',
                  '00000000-0000-0000-0000-0000000000a3')) AS t (n, reference, status, sent_to, mark);
              INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
                made_at, expires_at, ended_at, end_reason, basis, practice_id)
              SELECT format('00000000-0000-0000-0000-0000000000b%%s', n)::uuid, 'UPLOAD',
                format('00000000-0000-0000-0000-00000000000%%s', request)::uuid,
                sha256(n::text::bytea), 1, '%1$s', now() + n * interval '1 minute',
                now() + interval '60 days', CASE WHEN n <> 3 THEN now() END,
                CASE WHEN n <> 3 THEN 'REPLACED' END, basis::uuid, '%1$s'
              FROM (VALUES (1, 1, '00000000-0000-0000-0000-0000000000a9'),
                (2, 1, '00000000-0000-0000-0000-0000000000a3'),
                (3, 1, '00000000-0000-0000-0000-0000000000a3'), (4, 3, NULL), (5, 3, NULL))
                AS t (n, request, basis)\
              """
                  .formatted(both.one().id(), both.other().id()));

          Migrations.until("latest", owner);

          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT concat_ws(' ', right(grant_id::text, 2), right(request_id::text, 1), address,
                        right(mark::text, 2), is_urgent) FROM transfers.request_sending ORDER BY 1\
                      """))
              .containsExactly(
                  "b2 1 three@old.example a3 t",
                  "b3 1 three@old.example a3 t",
                  // Ended before links had a mark, and still the last one of its Request.
                  "b5 3 three@old.example a3 t");
          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT concat_ws(' ', right(mark::text, 2), coalesce(problem, '-'),
                        coalesce(confirmed_on::text, '-')) FROM transfers.directory_address ORDER BY 1\
                      """))
              .containsExactly(
                  "a1 RETURNED -",
                  "a2 RETURNED -",
                  // The day of the call in Sydney, and of the proposal in Perth.
                  "a3 - 2026-12-02",
                  "a4 - 2026-12-03",
                  // It came back after a change that was wrong.
                  "a5 - -",
                  "a6 COMPLAINT -");
          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT coalesce(sent_urgent::text, '-') FROM transfers.request ORDER BY reference\
                      """))
              .containsExactly("true", "-", "true");
          theReleaseBeforeStillWorks(strongest);
          try (var connection = database.getConnection()) {
            assertThat(PracticeTables.problems(connection)).isEmpty();
          }
        });
  }

  /** What it does with its own SQL, which doesn't know the new table. */
  private void theReleaseBeforeStillWorks(Transactions strongest) {
    var practice = PracticeScope.of(both.one().id());
    var request = "00000000-0000-0000-0000-000000000002";
    execute(
        strongest,
        practice,
        """
        UPDATE transfers.request SET sent_to = 'three@old.example',
          sent_mark = '00000000-0000-0000-0000-0000000000a3' WHERE id = '%1$s';
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
          made_at, expires_at, basis, practice_id)
        VALUES ('00000000-0000-0000-0000-0000000000b6', 'UPLOAD', '%1$s', sha256('new'), 1, '%2$s',
          now(), now() + interval '60 days', '00000000-0000-0000-0000-0000000000a3', '%2$s');
        INSERT INTO core.email (id, template, about_id, grant_id, state, message_id, report,
          valid_until, due_at, practice_id)
        VALUES (gen_random_uuid(), 'REQUEST', '%1$s', '00000000-0000-0000-0000-0000000000b6', 'SENT',
          'invented-6', 'RETURNED', now(), now(), '%2$s')\
        """
            .formatted(request, both.one().id()));
    assertThat(
            rowsAs(
                strongest,
                practice,
                """
                SELECT concat_ws(' ', s.address, right(s.mark::text, 2), s.sent_at = g.made_at)
                FROM transfers.request_sending s JOIN core.access_grant g ON g.id = s.grant_id
                WHERE s.request_id = '%s'\
                """
                    .formatted(request)))
        .containsExactly("three@old.example a3 t");
    execute(
        strongest,
        practice,
        """
        UPDATE transfers.directory_address SET problem = 'RETURNED'
        WHERE entry_id = '00000000-0000-0000-0000-000000000003'\
        """);
    assertThat(
            rowsAs(
                strongest,
                practice,
                """
                SELECT problem FROM transfers.directory_address
                WHERE entry_id = '00000000-0000-0000-0000-000000000003'\
                """))
        .containsExactly("RETURNED");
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

  /**
   * What was released before Story 4.7 gets its number, of every practice, and also while it is
   * being removed. The owner of the table sees none of these rows by itself.
   */
  @Test
  void whatWasReleasedBeforeGetsItsNumber() throws SQLException {
    withOldDatabase(
        "45",
        (database, owner) -> {
          var strongest = new Transactions(database);
          execute(
              strongest,
              PracticeScope.NONE,
              """
              SET LOCAL session_replication_role = replica;
              INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)
              VALUES ('%1$s', 'A', 'A', '47999999901', gen_random_uuid(), now()),
                ('%2$s', 'B', 'B', '98999999903', gen_random_uuid(), now());
              INSERT INTO core.incoming_file (id, purpose, subject_id, stored_name, name, size,
                modified, part_size, state, started_at, finished_at, etag, delete_at, compared,
                passed_at, next_try, removing_since, practice_id)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, 'RECORD',
                format('00000000-0000-0000-0000-0000000000d%%s', about)::uuid, gen_random_uuid(),
                CASE WHEN state <> 'REMOVING' THEN 'a.pdf' END, 1, 1, 1, state,
                now() - later * interval '1 minute', now(), 'tag', now(), 'MATCHED',
                CASE WHEN state <> 'CLEARED' THEN now() END,
                CASE WHEN state <> 'CLEARED' THEN now() END,
                CASE WHEN state = 'REMOVING' THEN now() END, practice::uuid
              FROM (VALUES
                -- The one that was added first has the later ID.
                (1, 1, 'PASSED', 1, '%1$s'), (2, 1, 'PASSED', 2, '%1$s'),
                (3, 2, 'CLEARED', 1, '%1$s'),
                (4, 3, 'REMOVING', 2, '%2$s'), (5, 3, 'PASSED', 1, '%2$s'))
                AS t (n, about, state, later, practice)\
              """
                  .formatted(both.one().id(), both.other().id()));

          Migrations.until("latest", owner);

          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT concat_ws(' ', right(id::text, 1), coalesce(number::text, '-'),
                        first_downloaded_at IS NULL) FROM core.incoming_file ORDER BY 1\
                      """))
              .containsExactly("1 2 t", "2 1 t", "3 - t", "4 1 t", "5 2 t");
          try (var connection = database.getConnection()) {
            assertThat(PracticeTables.problems(connection)).isEmpty();
          }
        });
  }

  /**
   * What was released before Story 4.8 was never counted, so its time begins with the migration.
   * Nothing else moves.
   */
  @Test
  void whatWasReleasedBeforeGetsItsWholeTime() throws SQLException {
    withOldDatabase(
        "49",
        (database, owner) -> {
          var strongest = new Transactions(database);
          execute(
              strongest,
              PracticeScope.NONE,
              """
              SET LOCAL session_replication_role = replica;
              INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)
              VALUES ('%1$s', 'A', 'A', '47999999901', gen_random_uuid(), now()),
                ('%2$s', 'B', 'B', '98999999903', gen_random_uuid(), now());
              INSERT INTO core.incoming_file (id, purpose, subject_id, stored_name, name, size,
                modified, part_size, state, started_at, finished_at, etag, delete_at, compared,
                passed_at, next_try, number, practice_id)
              SELECT format('00000000-0000-0000-0000-00000000000%%s', n)::uuid, 'RECORD',
                gen_random_uuid(), gen_random_uuid(), 'a.pdf', 1, 1, 1, state,
                now() - interval '50 days', now() - interval '50 days', 'tag',
                now() - interval '20 days', 'MATCHED',
                CASE state WHEN 'PASSED' THEN now() - interval '40 days' END,
                CASE state WHEN 'PASSED' THEN now() END, CASE state WHEN 'PASSED' THEN 1 END,
                practice::uuid
              FROM (VALUES (1, 'PASSED', '%1$s'), (2, 'CLEARED', '%1$s'), (3, 'PASSED', '%2$s'))
                AS t (n, state, practice)\
              """
                  .formatted(both.one().id(), both.other().id()));

          Migrations.until("latest", owner);

          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      """
                      SELECT concat_ws(' ', right(id::text, 1),
                        delete_at BETWEEN now() + interval '29 days' AND now() + interval '30 days',
                        delete_at < now()) FROM core.incoming_file ORDER BY 1\
                      """))
              .containsExactly("1 t f", "2 f t", "3 t f");
          // The migration took it away for a moment.
          assertThat(
                  rowsAs(
                      strongest,
                      PracticeScope.NONE,
                      "SELECT relforcerowsecurity::text FROM pg_class WHERE oid = 'core.incoming_file'::regclass"))
              .containsExactly("true");
          try (var connection = database.getConnection()) {
            assertThat(PracticeTables.problems(connection)).isEmpty();
          }
        });
  }
}
