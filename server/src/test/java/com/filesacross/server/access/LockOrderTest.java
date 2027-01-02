package com.filesacross.server.access;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.access.LinkVisits;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A suspension ends what is open with a link without holding the link, beside a visitor whose link
 * ends for another reason. Both take the rows in one order, so neither can wait for the other while
 * the other waits for it (carried over from Story 6.2).
 */
@ServerTest
class LockOrderTest {

  private static final String LOW = "00000000-0000-4000-8000-000000000001";
  private static final String HIGH = "ffffffff-ffff-4fff-bfff-ffffffffffff";

  /** In the order in which everybody takes them. */
  private static final List<String> TABLES =
      List.of("core.link_visit", "core.remembered_browser", "core.access_code");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject LinkDeadlines deadlines;

  private Practice practice;

  /** The row with the higher ID is the first one in the table, so only an order finds it last. */
  @BeforeEach
  void twoOfEach() {
    helper.startEmpty();
    practice = practices.add().one();
    practices.openLink(practice);
    TABLES.forEach(table -> helper.asAdministrator("DELETE FROM " + table));
    for (var id : List.of(HIGH, LOW)) {
      helper.asAdministrator(
          """
          INSERT INTO core.link_visit (id, grant_id, token_hash, basis, started_at, ends_at,
              practice_id)
            VALUES ('%1$s', '%2$s', sha256('%1$s'), gen_random_uuid(), '%3$s', '%4$s', '%5$s');
          INSERT INTO core.remembered_browser (id, grant_id, token_hash, basis, made_at, ends_at,
              practice_id)
            VALUES ('%1$s', '%2$s', sha256('%1$s'), gen_random_uuid(), '%3$s', '%4$s', '%5$s');
          INSERT INTO core.access_code (id, purpose, grant_id, code_hash, key_version, made_at,
              expires_at, practice_id)
            VALUES ('%1$s', 'OPEN_LINK', '%2$s', sha256('%1$s'), 1, '%3$s', '%4$s', '%5$s')\
          """
              .formatted(
                  id,
                  practice.link(),
                  clock.instant(),
                  clock.instant().plus(Duration.ofMinutes(20)),
                  practice.id()));
    }
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** Who ends everything that is open with a link. */
  private enum Who {
    SUSPENSION,
    VISITOR,
    /** The job, once the time to add a missing file is over. */
    DEADLINE
  }

  /** The practice has the files but one, and the time for that one is over. */
  private void timeToAddIsOver() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = 'RECEIVED' WHERE id = '%1$s';
        UPDATE core.access_grant SET made_at = '%3$s'::timestamptz - interval '9 days',
            adding_from = '%3$s'::timestamptz - interval '8 days', adding_until = '%3$s'
          WHERE id = '%2$s'\
        """
            .formatted(practice.request(), practice.link(), clock.instant()));
  }

  private Callable<Void> ends(Who who) {
    if (who == Who.DEADLINE) {
      timeToAddIsOver();
    }
    return () -> {
      if (who == Who.DEADLINE) {
        deadlines.run(PracticeScope.of(practice.id()), clock.instant().plus(Duration.ofMinutes(1)));
        return null;
      }
      if (who == Who.SUSPENSION) {
        // Not through the helper, which is one connection for everybody.
        try (var connection = helper.administratorDatabase().getConnection();
            var statement = connection.createStatement()) {
          statement.execute(
              "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
                  .formatted(practice.id()));
        }
        return null;
      }
      return transactions.run(
          PracticeScope.of(practice.id()),
          connection -> {
            // The Old Practice says no, which ends its link.
            for (var status : List.of(Status.OPENED, Status.REFUSED)) {
              lifecycle.change(connection, Actor.VISITOR, practice.request(), status, null);
            }
            return null;
          });
    };
  }

  private static String holding(String table, String id) {
    return "SELECT 1 FROM %s WHERE id = '%s' FOR UPDATE".formatted(table, id);
  }

  /** The rows that nobody holds, in the order of the tables. */
  private List<String> free() {
    var free = new ArrayList<String>();
    for (var table : TABLES) {
      helper
          .asAdministrator("SELECT id FROM " + table + " ORDER BY id FOR UPDATE SKIP LOCKED")
          .forEach(id -> free.add(table + " " + id));
    }
    return free;
  }

  /** While one waits for the first row that it needs, it holds none that comes later. */
  @ParameterizedTest
  @CsvSource({
    "SUSPENSION, core.link_visit",
    "SUSPENSION, core.remembered_browser",
    "SUSPENSION, core.access_code",
    "VISITOR, core.link_visit",
    "VISITOR, core.remembered_browser",
    "VISITOR, core.access_code",
    "DEADLINE, core.link_visit",
    "DEADLINE, core.remembered_browser",
    "DEADLINE, core.access_code"
  })
  void whoWaitsHoldsNothingThatComesLater(Who who, String table) throws Exception {
    var expected = new ArrayList<String>();
    expected.add(table + " " + HIGH);
    for (var later : TABLES.subList(TABLES.indexOf(table) + 1, TABLES.size())) {
      expected.add(later + " " + LOW);
      expected.add(later + " " + HIGH);
    }
    helper.whileOneWaits(
        holding(table, LOW), ends(who), () -> assertThat(free()).isEqualTo(expected));
    assertThat(open()).isEqualTo("000");
  }

  private String open() {
    return helper
        .asAdministrator(
            """
            SELECT (SELECT count(*) FROM core.link_visit) || ''
              || (SELECT count(*) FROM core.remembered_browser)
              || (SELECT count(*) FROM core.access_code WHERE ended_at IS NULL)\
            """)
        .getFirst();
  }

  /** Both at once, each of them first. */
  @ParameterizedTest
  @EnumSource(Who.class)
  void bothFinish(Who first) throws Exception {
    var second = first == Who.SUSPENSION ? Who.VISITOR : Who.SUSPENSION;
    for (var done :
        helper.whileLocked(holding("core.link_visit", LOW), ends(first), ends(second))) {
      done.get();
    }
    assertThat(open()).isEqualTo("000");
  }

  /** The clean-up waits for nobody, and so nobody can wait for it for long. */
  @Test
  void theCleanUpLeavesOutWhatSomebodyHolds() throws SQLException {
    clock.forward(Duration.ofDays(60));
    for (var table : TABLES) {
      helper.whileHeld(holding(table, LOW), () -> cleanUp());
      assertThat(helper.asAdministrator("SELECT id FROM " + table)).containsExactly(LOW);
      cleanUp();
      assertThat(helper.asAdministrator("SELECT id FROM " + table)).isEmpty();
      twoOfEachAgain();
    }
  }

  private void twoOfEachAgain() {
    twoOfEach();
    clock.forward(Duration.ofDays(60));
  }

  private void cleanUp() {
    transactions.run(PracticeScope.of(practice.id()), this::deleteOld);
  }

  private Void deleteOld(Connection connection) throws SQLException {
    LinkVisits.deleteOld(connection, clock.instant());
    AccessCodes.deleteOld(connection, clock.instant());
    return null;
  }
}
