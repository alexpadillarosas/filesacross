package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.Detail;
import com.filesacross.core.history.History;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.transfers.requests.RequestEvent;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * FR-31 and Q-57 in the database itself: in the support view, nobody reads anything about a
 * Patient, and no History, emails or files of a Request, without an entry that the same transaction
 * wrote. Nothing that comes back was typed by somebody. The Reference, both practices, the status
 * and the kinds of problems need no entry. The entry makes sure that every opening is in the log.
 * It is no protection against somebody who has the password of the database.
 */
@ServerTest
class SupportEntryTest {

  /**
   * What the two practices of the tests don't have. The role of these functions reads none of it.
   */
  private static final Set<String> WITHOUT_A_ROW =
      Set.of(
          "core.email_wording",
          "core.passkey",
          "core.practice_help",
          "core.setting",
          "core.setting_for_open_work",
          "transfers.directory_address",
          "transfers.stopped_mailbox");

  /** Each gives what belongs to the Request that an entry names. */
  private static final List<String> OF_AN_ENTRY =
      List.of(
          "SELECT to_jsonb(f)::text FROM transfers.support_request('%s', now()) f",
          "SELECT to_jsonb(f)::text FROM transfers.support_history('%s', 500) f",
          "SELECT to_jsonb(f)::text FROM transfers.support_emails('%s', 200) f",
          "SELECT to_jsonb(f)::text FROM transfers.support_files('%s', 200) f");

  private static final String PROBLEMS =
      "SELECT to_jsonb(f)::text FROM transfers.support_problems('infinity', 'infinity', 'infinity',"
          + " 'infinity', 'infinity', 'infinity', 'infinity', 'infinity', '-infinity', 500) f";

  private static final String WRITE =
      """
      INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
        practice_id) VALUES ('%s', '%s', now(), '%s', %s, '%s', '{}', %s)\
      """;

  @Inject Transactions transactions;
  @Inject History history;
  @Inject SignInHelper helper;
  @Inject TwoPractices practices;
  @Inject TestClock clock;

  private Both both;
  private UUID superAdmin;

  @BeforeEach
  void twoPracticesAndTheSuperAdmin() {
    helper.startEmpty();
    helper.account();
    superAdmin =
        UUID.fromString(
            helper
                .asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'")
                .getFirst());
    both = practices.add();
    for (var practice : List.of(both.one(), both.other())) {
      practices.addReceipt(practice);
      practices.addPaperForm(practice);
      helper.asAdministrator(
          """
          INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
            practice_id) VALUES (gen_random_uuid(), 'SENDING_STARTED', '%s', 'PERSON', '%s', '%s',
            '{}', '%s');
          INSERT INTO core.email (id, practice_id, template, about_id, state, message_id, valid_until,
            due_at) VALUES (gen_random_uuid(), '%4$s', 'RECORD_ARRIVED', '%5$s', 'SENT',
            'about-%5$s', '%1$s', '%1$s')\
          """
              .formatted(
                  clock.instant(),
                  practice.practiceAdmin(),
                  practice.request(),
                  practice.id(),
                  practice.delivery()));
    }
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** Otherwise every test here could be right because there is nothing. */
  @Test
  void withItsOwnEntryEachFunctionGivesTheRequest() {
    var given =
        transactions.run(
            PracticeScope.PLATFORM,
            connection ->
                all(
                    connection,
                    history.recordSupportOpening(
                        connection,
                        Actor.person(superAdmin),
                        both.one().request(),
                        both.one().id())));
    assertThat(given).hasSize(OF_AN_ENTRY.size()).allSatisfy(rows -> assertThat(rows).isNotEmpty());
    assertThat(given.toString())
        .contains(both.one().request().toString(), "Invented Patient " + both.one().signingPack())
        .doesNotContain(both.other().request().toString(), both.other().signingPack().toString());
  }

  @Test
  void withoutAnEntryNobodyReadsAnything() {
    var invented =
        List.of(
            UUID.randomUUID(),
            both.one().request(),
            both.one().historyEntry(),
            superAdmin,
            new UUID(0, 0));
    for (var scope : everyScope()) {
      for (var entry : invented) {
        assertNothing(scope, entry);
      }
      assertNothing(scope, null);
    }
  }

  /** Neither the next transaction nor the one that wrote it again. */
  @Test
  void anOldEntryOpensNothingAnyMore() {
    var old =
        transactions.run(
            PracticeScope.PLATFORM,
            connection ->
                history.recordSupportOpening(
                    connection, Actor.person(superAdmin), both.one().request(), both.one().id()));
    for (var scope : everyScope()) {
      assertNothing(scope, old);
    }
    // Nor beside a new one for another Request.
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          history.recordSupportOpening(
              connection, Actor.person(superAdmin), both.other().request(), both.other().id());
          assertThat(all(connection, old)).allSatisfy(rows -> assertThat(rows).isEmpty());
          return null;
        });
  }

  /**
   * It is there already while the other one still reads, because a statement sees what was saved.
   */
  @Test
  void theEntryOfAnotherTransactionOpensNothing() {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          // So that this one has a number of its own, too.
          history.recordSupportOpening(
              connection, Actor.person(superAdmin), both.other().request(), both.other().id());
          var theirs =
              new Transactions(helper.ownerDatabase())
                  .run(
                      PracticeScope.PLATFORM,
                      other ->
                          history.recordSupportOpening(
                              other,
                              Actor.person(superAdmin),
                              both.one().request(),
                              both.one().id()));
          assertThat(
                  PracticeTables.rows(
                      connection, "SELECT id FROM core.history WHERE id = '%s'".formatted(theirs)))
              .hasSize(1);
          assertThat(all(connection, theirs)).allSatisfy(rows -> assertThat(rows).isEmpty());
          return null;
        });
  }

  /** The rows of a savepoint have its number. So the product writes the entry outside any. */
  @Test
  void anEntryWithinASavepointOpensNothing() {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var point = connection.setSavepoint();
          var entry =
              history.recordSupportOpening(
                  connection, Actor.person(superAdmin), both.one().request(), both.one().id());
          assertThat(all(connection, entry)).allSatisfy(rows -> assertThat(rows).isEmpty());
          connection.releaseSavepoint(point);
          assertThat(all(connection, entry)).allSatisfy(rows -> assertThat(rows).isEmpty());
          return null;
        });
  }

  /** Of this transaction, but by somebody else, of another kind or of a practice. */
  @Test
  void anEntryThatIsNoOpeningByTheSuperAdminOpensNothing() {
    var request = both.one().request();
    var right = "SUPPORT_REQUEST_OPENED";
    var me = "'" + superAdmin + "'";
    for (var practiceAdmin : List.of(both.one().practiceAdmin(), UUID.randomUUID())) {
      assertNothingWith(right, "PERSON", "'" + practiceAdmin + "'", request);
    }
    assertNothingWith(right, "JOB", "NULL", request);
    assertNothingWith(right, "VISITOR", "NULL", request);
    assertNothingWith("PRACTICE_HELP_STARTED", "PERSON", me, request);
    assertNothingWith(right, "PERSON", me, UUID.randomUUID());
    // The pack and the practice aren't the Request.
    assertNothingWith(right, "PERSON", me, both.one().signingPack());
    assertNothingWith(right, "PERSON", me, both.one().id());
    var own = PracticeScope.of(both.one().id());
    transactions.run(
        own,
        connection -> {
          var entry = UUID.randomUUID();
          write(
              connection,
              WRITE.formatted(entry, right, "PERSON", me, request, "'" + both.one().id() + "'"));
          assertThat(all(connection, entry)).allSatisfy(rows -> assertThat(rows).isEmpty());
          return null;
        });
    // Nor can anybody in a practice write one that belongs to the platform.
    assertThatThrownBy(() ->
            transactions.run(
                own,
                connection -> {
                  write(
                      connection,
                      WRITE.formatted(UUID.randomUUID(), right, "PERSON", me, request, "NULL"));
                  return null;
                }))
        .hasStackTraceContaining("row-level security");
  }

  /** And when a mistake goes on into a practice with a right entry, it gives nothing there. */
  @Test
  void aRightEntryCountsOnlyForThePlatform() {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var entry =
              history.recordSupportOpening(
                  connection, Actor.person(superAdmin), both.one().request(), both.one().id());
          PracticeTables.rows(
              connection,
              "SELECT set_config('filesacross.practice', '%s', true)".formatted(both.one().id()));
          assertThat(all(connection, entry)).allSatisfy(rows -> assertThat(rows).isEmpty());
          return null;
        });
  }

  /**
   * Both conditions stand in {@code support_entry} itself, and not only in the functions that ask
   * it: for the platform alone, and only an entry that belongs to it.
   */
  @Test
  void theConditionsHoldByThemselves() throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection()) {
      connection.setAutoCommit(false);
      var me = "'" + superAdmin + "'";
      var right = UUID.randomUUID();
      var ofPractice = UUID.randomUUID();
      var type = "SUPPORT_REQUEST_OPENED";
      var request = both.one().request();
      write(connection, WRITE.formatted(right, type, "PERSON", me, request, "NULL"));
      write(
          connection,
          WRITE.formatted(ofPractice, type, "PERSON", me, request, "'" + both.one().id() + "'"));
      write(connection, "SET LOCAL ROLE filesacross_support");
      for (var scope : List.of("platform", both.one().id().toString(), "")) {
        PracticeTables.rows(
            connection, "SELECT set_config('filesacross.practice', '%s', true)".formatted(scope));
        var isPlatform = scope.equals("platform");
        assertThat(entryFor(connection, right)).isEqualTo(isPlatform ? request.toString() : null);
        assertThat(entryFor(connection, ofPractice)).isNull();
      }
      connection.rollback();
    }
  }

  private static String entryFor(Connection connection, UUID entry) throws SQLException {
    return PracticeTables.rows(connection, "SELECT transfers.support_entry('%s')".formatted(entry))
        .getFirst();
  }

  /** The lists need no entry, because they say nothing about a Patient. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT to_jsonb(f)::text FROM transfers.support_search(NULL, '%1$s', NULL, NULL, 50) f",
        "SELECT to_jsonb(f)::text FROM transfers.support_find('%2$s') f",
        PROBLEMS,
        "SELECT to_jsonb(f)::text FROM transfers.support_openings(NULL, 50) f"
      })
  void theListsAreOnlyForThePlatform(String sql) {
    helper.asAdministrator(
        "UPDATE core.stored_file SET changed_at = now(), looked_at = now()"
            + " WHERE purpose = 'SIGNED_FORM'");
    transactions.run(
        PracticeScope.PLATFORM,
        connection ->
            history.recordSupportOpening(
                connection, Actor.person(superAdmin), both.one().request(), both.one().id()));
    var question = sql.formatted(both.one().id(), both.one().request());
    assertThat(rowsIn(PracticeScope.PLATFORM, question))
        .isNotEmpty()
        .allSatisfy(row -> assertThat(row).doesNotContain("Invented Patient", "1961-04-23", "@"));
    for (var scope : everyScope()) {
      if (!scope.equals(PracticeScope.PLATFORM)) {
        assertThat(rowsIn(scope, question)).isEmpty();
      }
    }
  }

  /** With both or neither, a search could become a list of everything. */
  @Test
  void aSearchNeedsExactlyOneThingToLookFor() {
    var reference =
        helper.asAdministrator(
            "SELECT reference FROM transfers.request WHERE id = '%s'"
                .formatted(both.one().request()));
    var search = "SELECT found_id FROM transfers.support_search(%s, %s, NULL, NULL, 50)";
    var typed = "'" + reference.getFirst() + "'";
    var practice = "'" + both.one().id() + "'";
    assertThat(rowsIn(PracticeScope.PLATFORM, search.formatted(typed, "NULL")))
        .containsExactly(both.one().request().toString());
    assertThat(rowsIn(PracticeScope.PLATFORM, search.formatted(typed, practice))).isEmpty();
    assertThat(rowsIn(PracticeScope.PLATFORM, search.formatted("NULL", "NULL"))).isEmpty();
  }

  /**
   * What may come back from a column that somebody can write words into. Nothing else ever does.
   */
  private static final Map<String, Set<String>> MAY_COME_BACK =
      Map.of(
          "support_request",
          Set.of(
              "core.practice.name",
              "transfers.directory_entry.name",
              "transfers.signing_pack.patient_name"),
          "support_search",
          Set.of("core.practice.name", "transfers.directory_entry.name"),
          "support_problems",
          Set.of("core.practice.name", "transfers.directory_entry.name"),
          "support_openings",
          Set.of("core.practice.name"));

  /**
   * SEARCHED (Q-57). Every column of every table that can hold words gets a word of its own, and
   * every detail of the History, too. The columns come from the database, so a new one is covered
   * by itself. Only a column whose values are a closed list of the database, or a pattern of codes,
   * is left as it is: nobody can type into it.
   */
  @Test
  void noWordThatSomebodyTypedComesBack() throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection()) {
      connection.setAutoCommit(false);
      try {
        for (var event : RequestEvent.values()) {
          for (var subject : List.of(both.one().request(), both.one().signingPack())) {
            write(connection, entryWithEveryDetail(event, subject));
          }
        }
        var columns = writeAWordIntoEveryColumn(connection);
        assertThat(columns.values())
            .contains(
                "core.incoming_file.name",
                "core.refused_file.inner_name",
                "core.email.recipient",
                "transfers.request.closed_note",
                "transfers.request.pause_reason",
                "transfers.request_note.text",
                "transfers.signer.name",
                "transfers.signer.phone",
                "transfers.paper_form.signer_name",
                "transfers.files_asked.message",
                "transfers.typed_recipient.name",
                "transfers.signing_pack.patient_email",
                "core.person.name")
            .hasSizeGreaterThan(90);

        addAProblem(connection);
        write(connection, "SET LOCAL ROLE filesacross_app");
        PracticeTables.rows(
            connection, "SELECT set_config('filesacross.practice', 'platform', true)");
        var entry = UUID.randomUUID();
        write(
            connection,
            WRITE
                .replace("'{}'", "'{\"PRACTICE\": \"%s\"}'".formatted(both.one().id()))
                .formatted(
                    entry,
                    "SUPPORT_REQUEST_OPENED",
                    "PERSON",
                    "'" + superAdmin + "'",
                    both.one().request(),
                    "NULL"));
        for (var function : everyFunction(connection)) {
          var given = PracticeTables.rows(connection, callOf(function, entry)).toString();
          assertThat(given).as("What %s gives", function).isNotEqualTo("[]");
          assertThat(given).as("A detail in %s", function).doesNotContainIgnoringCase("qdetail");
          var came =
              Pattern.compile("qword(\\d+)x")
                  .matcher(given)
                  .results()
                  .map(one -> columns.get(Integer.valueOf(one.group(1))))
                  .collect(Collectors.toCollection(TreeSet::new));
          assertThat(came)
              .as("The columns whose words came back from %s", function)
              .isEqualTo(new TreeSet<>(MAY_COME_BACK.getOrDefault(function, Set.of())));
        }
      } finally {
        connection.rollback();
      }
    }
  }

  /** What a detail is called where it comes back, and a value for it that no other one has. */
  private static final Map<String, String> LISTED =
      Map.ofEntries(
          Map.entry("found_old_status", "QOLD_STATUS"),
          Map.entry("found_new_status", "QNEW_STATUS"),
          Map.entry("found_reason", "QREASON"),
          Map.entry("found_old_day", "2031-01-01"),
          Map.entry("found_new_day", "2031-01-02"),
          Map.entry("found_files", "31"),
          Map.entry("found_number", "32"),
          Map.entry("found_round", "33"),
          Map.entry("found_days", "34"),
          Map.entry("found_wrong_tries", "35"));

  /**
   * Codes in capital letters, numbers and days have the same shape in every detail. So each that
   * the code knows gets one of its own here, and only those of the list come back.
   */
  @Test
  void onlyTheListedDetailsLeaveTheDatabase() {
    var names = new TreeMap<String, String>();
    for (var name : everyNameOfADetail()) {
      names.put(
          name,
          name.length() % 2 == 0
              ? "\"QDETAIL_%s\"".formatted(name)
              : "{\"OLD\": \"QDETAIL_%1$s\", \"NEW\": \"2099-01-01\"}".formatted(name));
    }
    names.put("STATUS", "{\"OLD\": \"QOLD_STATUS\", \"NEW\": \"QNEW_STATUS\"}");
    names.put("DEADLINE", "{\"OLD\": \"2031-01-01\", \"NEW\": \"2031-01-02\"}");
    names.put("REASON", "\"QREASON\"");
    names.put("FILES", "31");
    names.put("NUMBER", "32");
    names.put("ROUND", "33");
    names.put("DAYS", "34");
    names.put("WRONG_TRIES", "35");
    names.put("MINUTES", "99");
    var details =
        names.entrySet().stream()
            .map(one -> "\"%s\": %s".formatted(one.getKey(), one.getValue()))
            .collect(Collectors.joining(", ", "{", "}"));
    for (var event : RequestEvent.values()) {
      helper.asAdministrator("DELETE FROM core.history WHERE type <> 'PRACTICE_CREATED'");
      helper.asAdministrator(
          """
          INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details, practice_id)
          VALUES (gen_random_uuid(), '%s', '%s', 'JOB', '%s', '%s', '%s')\
          """
              .formatted(event, clock.instant(), both.one().request(), details, both.one().id()));
      var expected = new TreeMap<String, String>();
      switch (event) {
        case NOTE_DELETED -> {
          // Nothing at all, already here.
          assertThat(historyOf(both.one().request())).isEmpty();
          continue;
        }
        case SIGNING_PACK_CHANGED,
            SIGNING_RETURNED,
            SIGNING_FINISHED,
            SIGNED_FORM_OPENED,
            SIGNED_FORM_CHANGED,
            SIGNED_FORM_COPY_SAVED,
            SIGNED_FORM_NOT_READABLE,
            SIGNER_CHECKED,
            SIGNER_CHECK_CORRECTED,
            PRIVATE_PERSON_CHECKED,
            PRIVATE_PERSON_CHECK_CHANGED,
            PRIVATE_PERSON_CHECK_WITHDRAWN,
            PRIVATE_PERSON_CHECK_ENDED,
            PRIVATE_PERSON_NOT_BELIEVED,
            FILES_CONFIRMED,
            FORM_PRINTED,
            PAPER_FORM_ATTACHED,
            PAPER_FORM_OPENED,
            PAPER_FORM_CONFIRMED -> {
          // Only that it happened.
        }
        default -> expected.putAll(LISTED);
      }
      if (event == RequestEvent.FILES_REFUSED) {
        // Only a reason of its own list.
        expected.remove("found_reason");
      }
      expected.put("found_type", event.name());
      expected.put("found_by", "ITSELF");
      assertThat(historyOf(both.one().request())).as(event.name()).isEqualTo(expected);
    }
  }

  /** Each column of the one entry that has a value, but not its ID and its moment. */
  private Map<String, String> historyOf(UUID request) {
    var found = new TreeMap<String, String>();
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var entry =
              history.recordSupportOpening(
                  connection, Actor.person(superAdmin), request, both.one().id());
          for (var row :
              PracticeTables.rows(
                  connection,
                  """
                  SELECT key || '=' || value FROM transfers.support_history('%s', 500) f,
                    jsonb_each_text(jsonb_strip_nulls(to_jsonb(f)))
                  WHERE key NOT IN ('found_id', 'found_at')\
                  """
                      .formatted(entry))) {
            var parts = row.split("=", 2);
            found.put(parts[0], parts[1]);
          }
          return null;
        });
    return found;
  }

  /**
   * SEARCHED, for what isn't text: a date, a number, a yes or no, an ID, also a code of a closed
   * list. Every column that the role of these functions can't read gets another value, and no
   * answer changes. {@link PracticeTablesTest} has the list of those that it can read.
   */
  @Test
  void nothingElseChangesAnAnswer() throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection()) {
      connection.setAutoCommit(false);
      var entry = UUID.randomUUID();
      write(
          connection,
          WRITE.formatted(
              entry,
              "SUPPORT_REQUEST_OPENED",
              "PERSON",
              "'" + superAdmin + "'",
              both.one().request(),
              "NULL"));
      write(connection, "SET LOCAL session_replication_role = replica");
      dropEveryRule(connection);
      addAProblem(connection);
      var before = answers(connection, entry);
      assertThat(before).allSatisfy((name, rows) -> assertThat(rows).as(name).isNotEmpty());
      var changed = 0;
      for (var column :
          PracticeTables.rows(
              connection,
              """
              SELECT format('%I.%I|%I|%s', nspname, relname, attname, atttypid::regtype)
              FROM pg_attribute a JOIN pg_class c ON c.oid = attrelid
                JOIN pg_namespace n ON n.oid = relnamespace
              WHERE relkind IN ('r', 'p') AND attnum > 0 AND NOT attisdropped
                AND attgenerated = '' AND nspname IN ('core', 'transfers')
                AND NOT has_column_privilege('filesacross_support', c.oid, attnum, 'SELECT')
              ORDER BY 1\
              """)) {
        var parts = column.split("\\|");
        var other =
            switch (parts[2]) {
              case "date", "timestamp with time zone" ->
                  "coalesce(%1$s, '2026-01-01') + interval '400 days'";
              case "boolean" -> "%1$s IS NOT TRUE";
              case "integer", "bigint", "smallint" -> "coalesce(%1$s, 0) + 7000";
              case "uuid" -> "gen_random_uuid()";
              case "bytea" -> "sha256(gen_random_uuid()::text::bytea)";
              case "jsonb" -> "jsonb_build_object('OTHER', gen_random_uuid())";
              case "text", "character varying" -> "'other ' || gen_random_uuid()";
              case "text[]" -> "ARRAY['other']";
              case "integer[]" -> "ARRAY[7001]";
              case "uuid[]" -> "ARRAY[gen_random_uuid()]";
              default -> throw new AssertionError("Say here how this one changes: " + column);
            };
        write(
            connection,
            "UPDATE %s SET %s = %s".formatted(parts[0], parts[1], other.formatted(parts[1])));
        changed++;
      }
      assertThat(changed).isGreaterThan(300);
      assertThat(answers(connection, entry)).isEqualTo(before);
      connection.rollback();
    }
  }

  /** Something for the list of problems. The rules about the values are gone already. */
  private void addAProblem(Connection connection) throws SQLException {
    write(
        connection,
        """
        UPDATE core.email SET about_id = '%1$s', template = 'FORM_TO_SIGN', report = 'RETURNED'
        WHERE id = (SELECT min(id::text)::uuid FROM core.email WHERE practice_id = '%2$s')\
        """
            .formatted(both.one().signingPack(), both.one().id()));
  }

  /** What each function gives the application now. */
  private Map<String, List<String>> answers(Connection connection, UUID entry) throws SQLException {
    write(connection, "SET LOCAL ROLE filesacross_app");
    PracticeTables.rows(connection, "SELECT set_config('filesacross.practice', 'platform', true)");
    var found = new LinkedHashMap<String, List<String>>();
    for (var function : everyFunction(connection)) {
      found.put(function, PracticeTables.rows(connection, callOf(function, entry)));
    }
    write(connection, "RESET ROLE");
    return found;
  }

  private static void dropEveryRule(Connection connection) throws SQLException {
    for (var rule :
        PracticeTables.rows(
            connection,
            """
            SELECT format('ALTER TABLE %s DROP CONSTRAINT %I', conrelid::regclass, conname)
            FROM pg_constraint k JOIN pg_namespace n ON n.oid = connamespace
            WHERE contype = 'c' AND nspname IN ('core', 'transfers')\
            """)) {
      write(connection, rule);
    }
  }

  /** Found in the database, so that a new one is tried, too. */
  private static List<String> everyFunction(Connection connection) throws SQLException {
    return PracticeTables.rows(
        connection,
        """
        SELECT proname FROM pg_proc WHERE proowner = 'filesacross_support'::regrole ORDER BY 1\
        """);
  }

  private String callOf(String function, UUID entry) {
    var arguments =
        switch (function) {
          case "support_request" -> "'" + entry + "', '" + clock.instant() + "'";
          case "support_emails", "support_files", "support_history" -> "'" + entry + "', 500";
          case "support_search" -> "NULL, '" + both.one().id() + "', NULL, NULL, 50";
          case "support_find" -> "'" + both.one().request() + "'";
          case "support_problems" -> "'infinity', ".repeat(8) + "'-infinity', 500";
          case "support_openings" -> "NULL, 50";
          default -> throw new AssertionError("Say here how this one is called: " + function);
        };
    return "SELECT to_jsonb(f)::text FROM transfers.%s(%s) f".formatted(function, arguments);
  }

  /** Every name that the code knows, and what nobody knows, each with words in every place. */
  private String entryWithEveryDetail(RequestEvent event, UUID subject) {
    var names = everyNameOfADetail();
    names.add("NEVER_KNOWN");
    var details =
        names.stream()
            .distinct()
            .map(name ->
                subject.equals(both.one().request())
                    ? "\"%1$s\": \"qdetail of %1$s\"".formatted(name)
                    : "\"%1$s\": {\"OLD\": \"qdetail of %1$s\", \"NEW\": \"Qdetail 2026-01-01\"}"
                        .formatted(name))
            .collect(Collectors.joining(", ", "{", "}"));
    return """
    INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details, practice_id)
    VALUES (gen_random_uuid(), '%s', '%s', 'VISITOR', '%s', '%s', '%s')\
    """
        .formatted(event, clock.instant(), subject, details, both.one().id());
  }

  private static List<String> everyNameOfADetail() {
    var names = new ArrayList<String>();
    for (var kind : List.of(Detail.Name.values(), Detail.OfPractice.values())) {
      Arrays.stream(kind).map(Enum::name).forEach(names::add);
    }
    Arrays.stream(Detail.OfCheck.values()).map(Enum::name).forEach(names::add);
    return names;
  }

  /**
   * Nothing is refused, because every rule about the values goes first. It is all undone again.
   *
   * @return the column of each word
   */
  private Map<Integer, String> writeAWordIntoEveryColumn(Connection connection)
      throws SQLException {
    write(connection, "SET LOCAL session_replication_role = replica");
    var columns =
        PracticeTables.rows(
            connection,
            """
            SELECT format('%I.%I|%I|%s', nspname, relname, attname, atttypid::regtype)
            FROM pg_attribute a JOIN pg_class c ON c.oid = attrelid
              JOIN pg_namespace n ON n.oid = relnamespace
            WHERE relkind IN ('r', 'p') AND attnum > 0 AND NOT attisdropped AND attgenerated = ''
              AND nspname IN ('core', 'transfers')
              AND atttypid IN ('text'::regtype, 'varchar'::regtype, 'bpchar'::regtype, 'text[]'::regtype,
                'json'::regtype, 'jsonb'::regtype)
              AND (nspname, relname, attname) <> ('core', 'history', 'details')
              AND NOT EXISTS (SELECT FROM pg_constraint k
                WHERE k.conrelid = c.oid AND k.contype = 'c' AND (
                  pg_get_constraintdef(k.oid) ~ ('^CHECK \\(\\(' || attname || ' (= ANY \\(|<@ )ARRAY\\[')
                  -- Codes in capital letters, and the Reference.
                  OR pg_get_constraintdef(k.oid) ~ ('^CHECK \\(\\(' || attname || ' ~ ''\\^\\[(A-Z|2-9CDF)')))
            ORDER BY 1\
            """);
    dropEveryRule(connection);
    var empty = new TreeSet<String>();
    var found = new LinkedHashMap<Integer, String>();
    for (var column : columns) {
      var parts = column.split("\\|");
      var number = found.size() + 1;
      // Each row another one, for what may be there only once.
      var word = "'qword%dx ' || replace(ctid::text, ',', '-')".formatted(number);
      var value =
          switch (parts[2]) {
            case "text[]" -> "ARRAY[%s]".formatted(word);
            case "json", "jsonb" -> "jsonb_build_object('WORD', %s)".formatted(word);
            default -> word;
          };
      try (var change = connection.createStatement()) {
        if (change.executeUpdate("UPDATE %s SET %s = %s".formatted(parts[0], parts[1], value))
            == 0) {
          empty.add(parts[0]);
        }
      }
      found.put(number, parts[0] + "." + parts[1]);
    }
    write(connection, "SET LOCAL session_replication_role = origin");
    // A table without a row proves nothing.
    assertThat(empty).as("The tables without a row").isEqualTo(WITHOUT_A_ROW);
    for (var table : empty) {
      assertThat(
              PracticeTables.rows(
                  connection,
                  "SELECT has_any_column_privilege('filesacross_support', '%s', 'SELECT')::text"
                      .formatted(table)))
          .as(table)
          .containsExactly("false");
    }
    return found;
  }

  private List<PracticeScope> everyScope() {
    return List.of(
        PracticeScope.PLATFORM,
        PracticeScope.NONE,
        PracticeScope.of(both.one().id()),
        PracticeScope.of(both.other().id()),
        PracticeScope.helping(both.one().id()));
  }

  private void assertNothingWith(String type, String kind, String actor, UUID subject) {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var entry = UUID.randomUUID();
          write(connection, WRITE.formatted(entry, type, kind, actor, subject, "NULL"));
          assertThat(all(connection, entry))
              .as("%s by %s %s about %s", type, kind, actor, subject)
              .allSatisfy(rows -> assertThat(rows).isEmpty());
          return null;
        });
  }

  private void assertNothing(PracticeScope scope, UUID entry) {
    List<List<String>> given = transactions.run(scope, connection -> all(connection, entry));
    assertThat(given).allSatisfy(rows -> assertThat(rows).isEmpty());
  }

  private static List<List<String>> all(Connection connection, UUID entry) throws SQLException {
    var given = new ArrayList<List<String>>();
    for (var function : OF_AN_ENTRY) {
      given.add(
          PracticeTables.rows(
              connection,
              entry == null ? function.replace("'%s'", "NULL") : function.formatted(entry)));
    }
    return given;
  }

  private List<String> rowsIn(PracticeScope scope, String sql) {
    return transactions.run(scope, connection -> PracticeTables.rows(connection, sql));
  }

  private static void write(Connection connection, String sql) throws SQLException {
    try (var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}
