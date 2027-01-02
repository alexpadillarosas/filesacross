package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.server.testing.DoubleEntries;
import com.filesacross.server.testing.DoubleEntries.Use;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/**
 * What the database itself says about a decision on an entry of the Directory, and about a Request
 * that goes to another one, whatever a program tries (Story 3.11).
 */
@ServerTest
class EntryDecisionRulesTest {

  private static final String DECIDED_ONCE = "directory_entry_decided_once";
  private static final String STAYS_NORMAL = "directory_entry_same_as_normal";
  private static final String IN_USE = "directory_entry_in_use";
  private static final String MOVED = "request_moved_by_decision";

  @Inject Transactions transactions;
  @Inject SignInHelper helper;
  @Inject TwoPractices practices;
  @Inject DoubleEntries entries;

  private Both both;
  private UUID normal;
  private UUID waiting;

  /** Of the first practice, for {@link #waiting}. Nobody has signed. */
  private UUID request;

  @BeforeEach
  void oneThatWaits() {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    normal = entries.add(both.one(), "Middle Street Clinic", false);
    waiting = entries.add(both.other(), "Middle St Medical", true);
    request = requestFor(waiting, "QQQ-QQQ");
  }

  private UUID requestFor(UUID entry, String reference) {
    return UUID.fromString(
        helper
            .asAdministrator(
                """
                INSERT INTO transfers.request (id, pack_id, entry_id, reference, status,
                  status_since, created_at, practice_id)
                SELECT gen_random_uuid(), pack_id, '%s', '%s', status, status_since, created_at,
                  practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
                """
                    .formatted(entry, reference, both.one().request()))
            .getFirst());
  }

  private int change(PracticeScope scope, String sql) {
    return transactions.run(
        scope,
        connection -> {
          try (var statement = connection.createStatement()) {
            return statement.executeUpdate(sql);
          }
        });
  }

  private int decide(PracticeScope scope, UUID entry, String what) {
    return change(
        scope, "UPDATE transfers.directory_entry SET %s WHERE id = '%s'".formatted(what, entry));
  }

  private int move(String what) {
    return change(
        PracticeScope.of(both.one().id()),
        "UPDATE transfers.request SET %s WHERE id = '%s'".formatted(what, request));
  }

  private void assertRefused(PracticeScope scope, UUID entry, String what, String rule) {
    assertThatThrownBy(() -> decide(scope, entry, what))
        .as(what)
        .satisfies(error -> assertThat(ruleOf(error)).isEqualTo(rule));
  }

  private void assertStays(String what) {
    assertThatThrownBy(() -> move(what))
        .as(what)
        .satisfies(error -> assertThat(ruleOf(error)).isEqualTo(MOVED));
  }

  /** The name of the rule by which the database refused. */
  private static String ruleOf(Throwable error) {
    var cause = error;
    while (cause != null && !(cause instanceof PSQLException)) {
      cause = cause.getCause();
    }
    return cause instanceof PSQLException refused && refused.getServerErrorMessage() != null
        ? refused.getServerErrorMessage().getConstraint()
        : null;
  }

  private static String same(UUID staying) {
    return "same_as = '%s'".formatted(staying);
  }

  // Who decides

  /** Only the Super Admin as himself: not a practice, not one who helps it, and no job. */
  @Test
  void onlyThePlatformDecides() {
    for (var scope :
        List.of(
            PracticeScope.NONE,
            PracticeScope.of(both.one().id()),
            PracticeScope.of(both.other().id()),
            PracticeScope.helping(both.other().id()))) {
      for (var what : List.of("needs_approval = false", same(normal), "is_rejected = true")) {
        try {
          assertThat(decide(scope, waiting, what)).isZero();
        } catch (RuntimeException e) {
          // The trigger of Story 6.3 says no before the policy does.
          assertThat(scope).isEqualTo(PracticeScope.helping(both.other().id()));
        }
      }
    }
    assertThat(entries.stateOf(waiting)).isEqualTo("WAITS");
    assertThat(decide(PracticeScope.PLATFORM, waiting, same(normal))).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"needs_approval = false", "SAME", "is_rejected = true"})
  void aDecisionNeverChanges(String first) {
    var decision = first.equals("SAME") ? same(normal) : first;
    assertThat(decide(PracticeScope.PLATFORM, waiting, decision)).isEqualTo(1);
    var state = entries.stateOf(waiting);
    for (var next :
        List.of(
            "needs_approval = false, same_as = NULL, is_rejected = false",
            "needs_approval = true, same_as = NULL, is_rejected = false",
            "needs_approval = true, same_as = NULL, is_rejected = true",
            "needs_approval = true, is_rejected = false, " + same(both.one().directoryEntry()))) {
      assertRefused(PracticeScope.PLATFORM, waiting, next, DECIDED_ONCE);
    }
    assertThat(entries.stateOf(waiting)).isEqualTo(state);
  }

  /** One that everybody uses is never marked, merged or rejected (D-89). */
  @Test
  void aNormalEntryIsNeverDecidedAbout() {
    for (var what :
        List.of(
            "needs_approval = true",
            "needs_approval = true, is_rejected = true",
            "needs_approval = true, " + same(both.one().directoryEntry()))) {
      assertRefused(PracticeScope.PLATFORM, normal, what, DECIDED_ONCE);
    }
  }

  @Test
  void aDecisionIsOneOfThree() {
    for (var what :
        List.of(
            "needs_approval = true",
            "is_rejected = true, " + same(normal),
            "needs_approval = false, is_rejected = true",
            "needs_approval = false, " + same(normal))) {
      assertRefused(PracticeScope.PLATFORM, waiting, what, DECIDED_ONCE);
    }
  }

  /** CHAIN: every way is one step long. */
  @Test
  void onlyANormalOneStays() {
    var other = entries.add(both.one(), "Middle Street Rooms", true);
    for (var staying : List.of(other, waiting, UUID.randomUUID())) {
      assertRefused(PracticeScope.PLATFORM, waiting, same(staying), STAYS_NORMAL);
    }
    decide(PracticeScope.PLATFORM, other, same(normal));
    assertRefused(PracticeScope.PLATFORM, waiting, same(other), STAYS_NORMAL);
    var rejected = entries.add(both.one(), "Middle Street House", true);
    decide(PracticeScope.PLATFORM, rejected, "is_rejected = true");
    assertRefused(PracticeScope.PLATFORM, waiting, same(rejected), STAYS_NORMAL);
  }

  /** Each of the three alone is enough. */
  @ParameterizedTest
  @EnumSource(Use.class)
  void oneThatWasUsedIsNeverMerged(Use use) {
    entries.use(use, waiting, request);
    assertRefused(PracticeScope.PLATFORM, waiting, same(normal), IN_USE);
    assertThat(decide(PracticeScope.PLATFORM, waiting, "is_rejected = true")).isEqualTo(1);
  }

  /** Never a "no", because that would say that it can be merged. */
  @Test
  void onlyThePlatformAsksWhetherSomethingWasSent() {
    var question = "SELECT transfers.was_sent_to('%s')".formatted(waiting);
    assertThat(found(PracticeScope.PLATFORM, question)).containsExactly("f");
    entries.use(Use.SENDING, waiting, request);
    assertThat(found(PracticeScope.PLATFORM, question)).containsExactly("t");
    for (var scope :
        List.of(
            PracticeScope.NONE,
            PracticeScope.of(both.one().id()),
            PracticeScope.helping(both.one().id()))) {
      assertThatThrownBy(() -> found(scope, question))
          .rootCause()
          .hasMessageContaining("Only the Super Admin learns");
    }
  }

  @Test
  void aNewEntryHasNoDecision() {
    for (var decision : List.of("'%s', false".formatted(normal), "NULL, true")) {
      assertThatThrownBy(() ->
              helper.asAdministrator(
                  """
                  INSERT INTO transfers.directory_entry (id, name, suburb, state, phone,
                    listing, needs_approval, same_as, is_rejected)
                  VALUES (gen_random_uuid(), 'A', 'B', 'NSW', '0255501010',
                    'https://listing.example', true, %s)\
                  """
                      .formatted(decision)))
          .satisfies(error -> assertThat(ruleOf(error)).isEqualTo("directory_entry_new"));
    }
  }

  // Where a Request goes

  @Test
  void withoutADecisionARequestStaysWhereItIs() {
    var to = "entry_id = '%s'";
    assertStays(to.formatted(normal));
    decide(PracticeScope.PLATFORM, waiting, "is_rejected = true");
    assertStays(to.formatted(normal));
  }

  @Test
  void aDecisionMovesItOnlyToTheOneThatStays() {
    decide(PracticeScope.PLATFORM, waiting, same(normal));
    assertStays("entry_id = '%s'".formatted(both.one().directoryEntry()));
    // Nobody has signed, so no form names another one.
    assertStays("entry_id = '%s', named_as = '%s'".formatted(normal, waiting));
    assertStays("named_as = '%s'".formatted(waiting));
    assertThat(move("entry_id = '%s'".formatted(normal))).isEqualTo(1);
    // And never back.
    assertStays("entry_id = '%s'".formatted(waiting));
  }

  @Test
  void aSignedOneAlwaysSaysWhatItsFormNames() {
    decide(PracticeScope.PLATFORM, waiting, same(normal));
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.signing_pack SET signed_at = now(), frozen_at = now()
          WHERE id = '%1$s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(both.one().signingPack()));
    // The form names nobody yet, as one from the website that Staff haven't accepted.
    assertStays("entry_id = '%s'".formatted(normal));
    assertStays("entry_id = '%s', named_as = '%s'".formatted(normal, waiting));
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
          VALUES ('%s', '%s', '%s');
        SET session_replication_role = DEFAULT\
        """
            .formatted(both.one().signingPack(), waiting, both.one().id()));
    assertStays("entry_id = '%s'".formatted(normal));
    assertStays("entry_id = '%s', named_as = '%s'".formatted(normal, normal));
    assertThat(move("entry_id = '%s', named_as = '%s'".formatted(normal, waiting))).isEqualTo(1);
    // Nothing takes the name away again.
    assertStays("named_as = NULL");
    assertStays("entry_id = '%s', named_as = NULL".formatted(both.one().directoryEntry()));
  }

  /** What was sent stays with the clinic that got it, and so does what is about to be. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "sent_to = 'a@old.example', sent_mark = gen_random_uuid()",
        "status = 'READY_TO_SEND', sending_at = now(), sending_to = 'a@old.example', sending_by = gen_random_uuid(),"
            + " sending_next = now()"
      })
  void whatWasSentNeverMoves(String sent) {
    helper.asAdministrator(
        "SET session_replication_role = replica; UPDATE transfers.request SET %s WHERE id = '%s';"
                .formatted(sent, request)
            + " UPDATE transfers.directory_entry SET same_as = '%s' WHERE id = '%s';"
                .formatted(normal, waiting)
            + " SET session_replication_role = DEFAULT");
    assertStays("entry_id = '%s'".formatted(normal));
  }

  @Test
  void aNewRequestWasNeverMoved() {
    assertThatThrownBy(() ->
            helper.asAdministrator(
                """
                INSERT INTO transfers.request (id, pack_id, entry_id, named_as, reference,
                  status, status_since, created_at, practice_id)
                SELECT gen_random_uuid(), pack_id, '%s', entry_id, 'QQQ-RRR', status,
                  status_since, created_at, practice_id
                FROM transfers.request WHERE id = '%s'\
                """
                    .formatted(normal, request)))
        .satisfies(error -> assertThat(ruleOf(error)).isEqualTo(MOVED));
  }

  // What crosses practices

  private List<String> found(PracticeScope scope, String sql) {
    return transactions.run(
        scope,
        connection -> {
          try (var question = connection.prepareStatement(sql);
              var answer = question.executeQuery()) {
            var found = new ArrayList<String>();
            while (answer.next()) {
              found.add(answer.getString(1));
            }
            return found;
          }
        });
  }

  private List<String> waitingIn(PracticeScope scope) {
    return found(scope, "SELECT found_id FROM transfers.list_waiting_entries(NULL, NULL, 10)");
  }

  @Test
  void onlyThePlatformHearsWhoAddedWhatWaits() {
    assertThat(waitingIn(PracticeScope.PLATFORM)).containsExactly(waiting.toString());
    for (var scope :
        List.of(
            PracticeScope.NONE,
            PracticeScope.of(both.other().id()),
            PracticeScope.helping(both.other().id()))) {
      assertThat(waitingIn(scope)).isEmpty();
    }
  }

  private List<String> behind(PracticeScope scope) {
    return found(
        scope,
        """
        SELECT concat_ws(' ', found_id, found_added_by, found_confirmed_by)
        FROM transfers.who_is_behind(ARRAY['%s'::uuid])\
        """
            .formatted(normal));
  }

  /** Who added an entry and who confirmed its address of now, whatever happened to it before. */
  @Test
  void onlyThePlatformHearsWhoIsBehindAnEntry() {
    var first = both.one().id();
    var second = both.other().id();
    var added = normal + " " + first;
    assertThat(behind(PracticeScope.PLATFORM)).containsExactly(added);
    practices.confirmAddress(both.one(), normal);
    assertThat(behind(PracticeScope.PLATFORM)).containsExactly(added + " " + first);
    practices.replaceAddress(both.other(), normal, "new@middle.example");
    assertThat(behind(PracticeScope.PLATFORM)).containsExactly(added + " " + second);
    // What was reversed doesn't count, so it is the one before it again.
    practices.reverseAddress(normal);
    assertThat(behind(PracticeScope.PLATFORM)).containsExactly(added + " " + first);
    for (var scope :
        List.of(
            PracticeScope.NONE,
            PracticeScope.of(first),
            PracticeScope.of(second),
            PracticeScope.helping(first))) {
      assertThat(behind(scope)).isEmpty();
    }
  }

  // The update

  /**
   * V35 stops where an entry that waits was used, because its rules rely on that. The owner runs
   * it, who sees the rows of the practices only without FORCE.
   */
  @ParameterizedTest
  @EnumSource(Use.class)
  void theUpdateStopsWhereOneThatWaitsWasUsed(Use use) throws Exception {
    String migration;
    try (var file =
        getClass().getResourceAsStream("/db/migration/V35__approve_possible_duplicates.sql")) {
      migration = new String(file.readAllBytes(), StandardCharsets.UTF_8);
    }
    var look = migration.substring(0, migration.indexOf("ALTER TABLE transfers.directory_entry"));
    // Nothing is wrong here yet.
    runAsOwner(look);
    entries.use(use, waiting, request);
    assertThatThrownBy(() -> runAsOwner(look))
        .isInstanceOf(PSQLException.class)
        .hasMessageContaining("An entry that waits for a decision has an address");
  }

  private void runAsOwner(String sql) throws SQLException {
    try (var connection = helper.ownerDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      try {
        statement.execute(sql);
      } finally {
        connection.rollback();
      }
    }
  }
}
