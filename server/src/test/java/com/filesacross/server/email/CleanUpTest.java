package com.filesacross.server.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Left over from Story 1.5: also in a practice where nobody signs in. */
@ServerTest
class CleanUpTest {

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject CleanUp cleanUp;

  private Both both;

  @BeforeEach
  void twoPractices() {
    helper.startEmpty();
    both = practices.add();
    helper.asAdministrator("DELETE FROM core.job");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  /** For each practice, in the order of their names. */
  private List<String> rowsOf(String table) {
    return helper.asAdministrator(
        "SELECT (SELECT count(*) FROM core.%s WHERE practice_id = p.id) FROM core.practice p"
                .formatted(table)
            + " ORDER BY name");
  }

  @Test
  void onlyWhatIsOverIsRemovedInEveryPractice() {
    cleanUp.runDue();
    assertThat(rowsOf("session")).containsExactly("2", "2");
    assertThat(rowsOf("remembered_computer")).containsExactly("2", "2");

    // Sessions last 8 hours here, and computers a day.
    clock.forward(Duration.ofHours(8));
    var newer = practices.sessionOf(both.one(), "STAFF", null);
    practices.suspend(both.other());
    cleanUp.runDue();
    assertThat(rowsOf("session")).containsExactly("1", "0");
    assertThat(helper.stateOf(newer)).isEqualTo("SIGNED_IN");
    assertThat(rowsOf("remembered_computer")).containsExactly("2", "2");

    clock.forward(Duration.ofHours(16));
    cleanUp.runDue();
    assertThat(rowsOf("remembered_computer")).containsExactly("0", "0");
  }

  @Test
  void eachPracticeHasItsOwnJobOnceAnHour() {
    cleanUp.runDue();
    var first =
        helper.asAdministrator("SELECT type || ' ' || (due_at - done_at)::text FROM core.job");
    assertThat(first).containsExactly("CLEAN_UP 01:00:00", "CLEAN_UP 01:00:00");

    helper.asAdministrator("UPDATE core.session SET expires_at = started_at + interval '1 second'");
    clock.forward(Duration.ofHours(1).minusSeconds(1));
    cleanUp.runDue();
    assertThat(rowsOf("session")).containsExactly("2", "2");
    clock.forward(Duration.ofSeconds(1));
    cleanUp.runDue();
    assertThat(rowsOf("session")).containsExactly("0", "0");
  }

  /**
   * Also the secret of an app that somebody began to connect. Those of people stay here, because
   * they work for a day.
   */
  @Test
  void linksOfInvitationsThatCannotBeUsedAreRemoved() {
    helper.asAdministrator(
        """
        INSERT INTO core.set_up_link (id, invitation_id, practice_id, token_hash,
          authenticator_secret, made_at, expires_at, used_at)
        SELECT gen_random_uuid(), i.id, i.practice_id, sha256((i.id || kind)::bytea),
          CASE kind WHEN 'used' THEN NULL ELSE '\\x01'::bytea END, i.sent_at,
          i.sent_at + CASE kind WHEN 'old' THEN interval '1 hour' ELSE interval '7 days' END,
          CASE kind WHEN 'used' THEN i.sent_at END
        FROM core.invitation i, unnest(ARRAY['open', 'used', 'old']) kind\
        """);
    clock.forward(Duration.ofHours(1).minusSeconds(1));
    cleanUp.runDue();
    assertThat(rowsOf("set_up_link")).containsExactly("4", "4");

    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(rowsOf("set_up_link")).containsExactly("3", "3");
    assertThat(
            helper.asAdministrator(
                """
                SELECT count(*) || ' ' || count(authenticator_secret) FROM core.set_up_link
                WHERE invitation_id IS NOT NULL\
                """))
        .containsExactly("2 2");
  }

  /** After a reset (Story 1.10). Nobody can use them any more, and the reset stays open. */
  @Test
  void linksOfPeopleThatCannotBeUsedAreRemoved() {
    helper.asAdministrator(
        "UPDATE core.set_up_link SET authenticator_secret = '\\x01' WHERE person_id IS NOT NULL");
    clock.forward(Duration.ofDays(1).minusSeconds(1));
    cleanUp.runDue();
    assertThat(rowsOf("set_up_link")).containsExactly("2", "2");
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(rowsOf("set_up_link")).containsExactly("0", "0");
  }

  /** Somebody ends several links at this moment, so the clean-up leaves them for the next run. */
  @Test
  void aLinkThatSomebodyHoldsIsLeftForTheNextRun() throws SQLException {
    helper.asAdministrator(
        """
        INSERT INTO core.set_up_link (id, invitation_id, practice_id, token_hash, made_at,
          expires_at)
        SELECT gen_random_uuid(), i.id, i.practice_id, sha256(i.id::text::bytea), i.sent_at,
          i.sent_at + interval '1 hour'
        FROM core.invitation i\
        """);
    clock.forward(Duration.ofHours(2));
    try (var connection = helper.administratorDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      statement.execute(
          "SELECT 1 FROM core.set_up_link WHERE invitation_id = '%s' FOR UPDATE"
              .formatted(both.one().invitation()));
      cleanUp.runDue();
      assertThat(rowsOf("set_up_link")).containsExactly("3", "2");
      connection.rollback();
    }
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(rowsOf("set_up_link")).containsExactly("2", "2");
  }

  /** A tablet that nobody used any more, and codes that nobody scanned (Story 2.4). */
  @Test
  void grantsOfVisitorsEndInTimeAndGoADayLater() throws SQLException {
    var own =
        "SELECT concat(end_reason, ' ', ended_at) FROM core.access_grant WHERE practice_id = ";
    var one = own + "'%s'".formatted(both.one().id());
    var other = own + "'%s'".formatted(both.other().id());
    helper.asAdministrator(
        """
        UPDATE core.access_grant SET opened_at = NULL, confirmed_at = NULL WHERE practice_id = '%s'\
        """
            .formatted(both.other().id()));
    helper.asAdministrator(
        "DELETE FROM core.visitor_session WHERE practice_id = '%s'".formatted(both.other().id()));
    helper.asAdministrator(
        "UPDATE core.visitor_session SET ends_at = started_at + interval '5 minutes'");
    helper.asAdministrator("TRUNCATE core.history");
    clock.forward(Duration.ofMinutes(5).minusSeconds(1));
    cleanUp.runDue();
    assertThat(helper.asAdministrator(one)).containsExactly(" ");
    assertThat(rowsOf("visitor_session")).containsExactly("1", "0");

    clock.forward(Duration.ofHours(1));
    helper.whileHeld(
        "SELECT 1 FROM core.access_grant WHERE practice_id = '%s' FOR UPDATE"
            .formatted(both.one().id()),
        cleanUp::runDue);
    assertThat(helper.asAdministrator(one)).containsExactly(" ");
    assertThat(helper.asAdministrator(other)).containsExactly("UNUSED 2026-12-24 01:10:00+00");

    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(helper.asAdministrator(one)).containsExactly("TIMED_OUT 2026-12-24 01:05:00+00");
    assertThat(rowsOf("visitor_session")).containsExactly("0", "0");
    assertThat(helper.history()).containsExactly("SIGNING_ENDED VISITOR TIMED_OUT");

    clock.forward(Duration.ofHours(21));
    cleanUp.runDue();
    assertThat(rowsOf("access_grant")).containsExactly("1", "1");
    clock.forward(Duration.ofHours(2));
    cleanUp.runDue();
    assertThat(rowsOf("access_grant")).containsExactly("0", "0");
  }

  /** One that fails is due again when its claim runs out, and the others don't wait for it. */
  @Test
  void aFailureInOnePracticeStopsNoOther() {
    clock.forward(Duration.ofHours(8));
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER fail BEFORE DELETE ON core.session FOR EACH ROW
          WHEN (OLD.practice_id = '%s') EXECUTE FUNCTION public.fail()\
        """
            .formatted(both.one().id()));
    try {
      cleanUp.runDue();
    } finally {
      helper.asAdministrator("DROP FUNCTION public.fail CASCADE");
    }
    assertThat(rowsOf("session")).containsExactly("2", "0");
    clock.forward(Duration.ofMinutes(5));
    cleanUp.runDue();
    assertThat(rowsOf("session")).containsExactly("0", "0");
  }
}
