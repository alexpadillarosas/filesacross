package com.filesacross.server.email;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.files.LocalFileStore;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

  /** One that every limit has forgotten, with the row of its network. */
  private void oldTry(String id) {
    helper.asAdministrator(
        """
        INSERT INTO core.reference_try
        VALUES ('%1$s', 'CODE', 'CCC-CCC', sha256('browser'), sha256('network'), '%2$s', '%2$s');
        INSERT INTO core.network_try VALUES ('%1$s', sha256('network'), '%2$s')\
        """
            .formatted(id, clock.instant().minus(Duration.ofDays(2))));
  }

  private List<String> triesLeft(String table) {
    return helper.asAdministrator("SELECT id FROM core.%s ORDER BY id".formatted(table));
  }

  /** Somebody opens a Request and takes back what was typed for it, which can be several rows. */
  @Test
  void theCleanUpNeverWaitsForTriesThatSomebodyTakesBack() throws SQLException {
    var held = "00000000-0000-4000-8000-000000000001";
    oldTry(held);
    oldTry("00000000-0000-4000-8000-000000000002");
    helper.whileHeld(
        """
        DELETE FROM core.reference_try WHERE id = '%1$s';
        DELETE FROM core.network_try WHERE id = '%1$s'\
        """
            .formatted(held),
        cleanUp::runDue);
    assertThat(triesLeft("reference_try")).containsExactly(held);
    assertThat(triesLeft("network_try")).containsExactly(held);
    // The practices were cleaned all the same. The next run finds what is left.
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.job WHERE done_at IS NOT NULL"))
        .containsExactly("2");
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(triesLeft("reference_try")).isEmpty();
    assertThat(triesLeft("network_try")).isEmpty();
  }

  /** Such as a visitor of any practice, whose right code with the link is taken back. */
  @Test
  void noPracticeIsHeldWhileTheCleanUpWaitsForWhatAllShare() throws Exception {
    helper.asAdministrator(
        "INSERT INTO core.network_try VALUES (gen_random_uuid(), sha256('network'), '%s')"
            .formatted(clock.instant().minus(Duration.ofDays(2))));
    helper.whileOneWaits(
        "SELECT 1 FROM core.network_try FOR UPDATE",
        () -> {
          cleanUp.runDue();
          return null;
        },
        () ->
            assertThat(helper.asAdministrator("SELECT name FROM core.practice FOR UPDATE NOWAIT"))
                .hasSize(2));
    assertThat(triesLeft("network_try")).isEmpty();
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

  /** Wrong codes are counted for a day, and a report about the email of a code can come late. */
  @Test
  void whatAnUploadLinkLeavesBehindIsRemoved() {
    helper.asAdministrator(
        "INSERT INTO core.network_try VALUES (gen_random_uuid(), sha256('network'), '%s')"
            .formatted(clock.instant()));
    helper.asAdministrator(
        "INSERT INTO core.reference_try VALUES (gen_random_uuid(), 'CODE', 'CCC-CCC',"
            + " sha256('browser'), sha256('network'), '%1$s', '%1$s')".formatted(clock.instant()));
    // Twice the longest block: the first try of a block still counts at its end.
    clock.forward(Duration.ofHours(8).minusSeconds(1));
    cleanUp.runDue();
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.network_try"))
        .containsExactly("1");
    // It was to stay open for a day. The clean-up gives it the time of the setting, so it ends now.
    assertThat(rowsOf("link_visit")).containsExactly("1", "1");
    clock.forward(Duration.ofHours(15).plusSeconds(1));
    cleanUp.runDue();
    assertThat(rowsOf("link_visit")).containsExactly("0", "0");
    for (var table : List.of("remembered_browser", "link_try")) {
      assertThat(rowsOf(table)).as(table).containsExactly("1", "1");
    }
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.network_try"))
        .containsExactly("0");
    // Those with a Reference count for the lock of a link too, so for a day.
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.reference_try"))
        .containsExactly("1");
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.reference_try"))
        .containsExactly("0");
    for (var table : List.of("remembered_browser", "link_try")) {
      assertThat(rowsOf(table)).as(table).containsExactly("0", "0");
    }
    assertThat(rowsOf("access_code")).containsExactly("1", "1");
    // A report about its email doesn't keep it for ever, as it does for a Reply Inbox.
    helper.asAdministrator(
        """
        INSERT INTO core.email (id, template, access_code_id, state, message_id, report, valid_until,
          due_at, practice_id)
        SELECT gen_random_uuid(), 'UPLOAD_CODE', id, 'SENT', id::text, 'COMPLAINT', expires_at,
          made_at, practice_id FROM core.access_code WHERE purpose = 'OPEN_LINK'\
        """);
    clock.forward(Duration.ofDays(30));
    cleanUp.runDue();
    assertThat(rowsOf("access_code")).containsExactly("0", "0");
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
    // Those last as long as the Request.
    helper.asAdministrator(
        "DELETE FROM core.access_grant WHERE purpose IN ('UPLOAD', 'SIGN_BY_EMAIL')");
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

  /** One shorter time can't be used now. Everything else of that practice is done all the same. */
  @Test
  void aTimeThatCannotBeShortenedStopsNothingElse() throws SQLException {
    practices.nothingIsSigned();
    unfinishedFile(both.one(), "STORING", "2026-12-24T01:00:00Z");
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('invitation.length', 1), ('reset-link.length', 1)");
    helper.asAdministrator(
        """
        UPDATE core.invitation SET expires_at = sent_at + interval '7 days',
          times_sent = times_sent + 1\
        """);
    clock.forward(Duration.ofHours(8));
    helper.whileHeld(
        "SELECT 1 FROM core.invitation WHERE practice_id = '%s' FOR UPDATE"
            .formatted(both.one().id()),
        cleanUp::runDue);
    assertThat(
            helper.asAdministrator(
                """
                SELECT extract(day FROM i.expires_at - i.sent_at) FROM core.invitation i
                  JOIN core.practice p ON p.id = i.practice_id ORDER BY p.name\
                """))
        .containsExactly("7", "1");
    // The sessions and the links are over, and no file is left.
    assertThat(rowsOf("session")).containsExactly("0", "0");
    assertThat(rowsOf("set_up_link")).containsExactly("0", "0");
    assertThat(StoredFiles.names()).isEmpty();
    assertThat(helper.asAdministrator("SELECT count(done_at) FROM core.job")).containsExactly("2");
  }

  /** The same for the platform, which comes first. */
  @Test
  void whatFailsForTheSuperAdminStopsNoPractice() throws SQLException {
    helper.signedIn(helper.account());
    helper.asAdministrator("INSERT INTO core.setting VALUES ('session.length', 1)");
    clock.forward(Duration.ofHours(2));
    helper.whileHeld(
        "SELECT 1 FROM core.session WHERE practice_id IS NULL FOR UPDATE", cleanUp::runDue);
    assertThat(rowsOf("session")).containsExactly("0", "0");
    assertThat(
            helper.asAdministrator(
                """
                SELECT expires_at - started_at > interval '1 hour' FROM core.session
                WHERE practice_id IS NULL\
                """))
        .containsExactly("t");
  }

  // Visits of public pages, which strangers make as they like (Story 7.2)

  private void oldVisits(TwoPractices.Practice practice, int count) {
    helper.asAdministrator(
        """
        INSERT INTO core.page_visit (id, page_id, token_hash, started_at, ends_at, practice_id)
        SELECT gen_random_uuid(), '%1$s', sha256(number::text::bytea), '%3$s'::timestamptz
          - interval '2 h', '%3$s'::timestamptz - interval '1 h', '%2$s'
        FROM generate_series(1, %4$d) number\
        """
            .formatted(practice.publicPage(), practice.id(), clock.instant(), count));
  }

  /** Before each row that is deleted, for this practice alone. */
  private void onDelete(String table, TwoPractices.Practice practice, String statement) {
    helper.asAdministrator(
        """
        CREATE FUNCTION public.on_delete() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN %s; RETURN OLD; END $$;
        CREATE TRIGGER on_delete BEFORE DELETE ON core.%s FOR EACH ROW
          WHEN (OLD.practice_id = '%s') EXECUTE FUNCTION public.on_delete()\
        """
            .formatted(statement, table, practice.id()));
  }

  private void nothingOnDelete() {
    helper.asAdministrator("DROP FUNCTION public.on_delete CASCADE");
  }

  /** Each part is a transaction of its own. */
  @Test
  void manyOldVisitsGoInParts() {
    oldVisits(both.one(), 5_003);
    helper.asAdministrator(
        """
        CREATE TABLE public.part (number bigint, rows bigint);
        CREATE FUNCTION public.note_part() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER AS
          $$ BEGIN
            INSERT INTO public.part SELECT txid_current(), count(*) FROM gone HAVING count(*) > 0;
            RETURN NULL;
          END $$;
        CREATE TRIGGER note_part AFTER DELETE ON core.page_visit
          REFERENCING OLD TABLE AS gone FOR EACH STATEMENT EXECUTE FUNCTION public.note_part()\
        """);
    try {
      cleanUp.runDue();
      assertThat(
              helper.asAdministrator(
                  "SELECT sum(rows) FROM public.part GROUP BY number ORDER BY number"))
          .containsExactly("5000", "3");
    } finally {
      helper.asAdministrator("DROP FUNCTION public.note_part CASCADE");
      helper.asAdministrator("DROP TABLE public.part");
    }
    // The one that each practice has open stays.
    assertThat(rowsOf("page_visit")).containsExactly("1", "1");
  }

  @Test
  void oldVisitsThatCannotGoStopNothingElse() {
    oldVisits(both.one(), 2);
    oldVisits(both.other(), 2);
    helper.asAdministrator("UPDATE core.session SET expires_at = started_at + interval '1 second'");
    clock.forward(Duration.ofMinutes(1));
    onDelete("page_visit", both.one(), "RAISE EXCEPTION 'invented'");
    try {
      cleanUp.runDue();
    } finally {
      nothingOnDelete();
    }
    assertThat(rowsOf("page_visit")).containsExactly("3", "1");
    assertThat(rowsOf("session")).containsExactly("0", "0");
    assertThat(helper.asAdministrator("SELECT count(done_at) FROM core.job")).containsExactly("2");
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(rowsOf("page_visit")).containsExactly("0", "0");
  }

  @Test
  void oldVisitsGoAlsoWhenTheRestOfTheCleanUpFails() {
    oldVisits(both.one(), 2);
    helper.asAdministrator("UPDATE core.session SET expires_at = started_at + interval '1 second'");
    clock.forward(Duration.ofMinutes(1));
    onDelete("session", both.one(), "RAISE EXCEPTION 'invented'");
    try {
      cleanUp.runDue();
    } finally {
      nothingOnDelete();
    }
    assertThat(rowsOf("session")).containsExactly("2", "0");
    assertThat(rowsOf("page_visit")).containsExactly("1", "1");
  }

  @Test
  void nobodyHoldsThePracticeWhileItsOldVisitsGo() throws Exception {
    oldVisits(both.one(), 2);
    onDelete("page_visit", both.one(), "PERFORM pg_advisory_xact_lock(72)");
    try {
      helper.whileOneWaits(
          "SELECT pg_advisory_xact_lock(72)",
          () -> {
            cleanUp.runDue();
            return null;
          },
          () ->
              assertThat(helper.asAdministrator("SELECT name FROM core.practice FOR UPDATE NOWAIT"))
                  .hasSize(2));
    } finally {
      nothingOnDelete();
    }
    assertThat(rowsOf("page_visit")).containsExactly("1", "1");
  }

  // Files that nothing belongs to (Story 2.9). What happens to one that is just being linked is in
  // SignedFormsTest.

  private String unfinishedFile(TwoPractices.Practice practice, String state, String deleteAt) {
    var name = UUID.randomUUID().toString();
    StoredFiles.put(name, new byte[] {1});
    helper.asAdministrator(
        """
        INSERT INTO core.stored_file (id, purpose, subject_id, stored_name, hash, size, made_at,
          state, delete_at, practice_id)
        VALUES (gen_random_uuid(), 'SIGNED_FORM', gen_random_uuid(), '%s', sha256('a'), 1, now(),
          '%s', '%s', '%s')\
        """
            .formatted(name, state, deleteAt, practice.id()));
    return name;
  }

  @Test
  void filesThatNothingBelongsToAreRemovedInEveryPractice() {
    practices.nothingIsSigned();
    unfinishedFile(both.one(), "STORING", "2026-12-24T01:00:00Z");
    // An earlier run was stopped in between, before or after the file itself was gone.
    unfinishedFile(both.other(), "REMOVING", "2026-12-24T00:00:00Z");
    StoredFiles.remove(unfinishedFile(both.other(), "REMOVING", "2026-12-24T00:00:00Z"));
    var later = unfinishedFile(both.one(), "STORING", "2026-12-24T01:00:01Z");
    practices.suspend(both.other());

    cleanUp.runDue();
    assertThat(StoredFiles.names()).containsExactly(later);
    assertThat(rowsOf("stored_file")).containsExactly("1", "0");
  }

  @Test
  void oneFileThatCannotBeRemovedStopsNoOther() {
    practices.nothingIsSigned();
    var stuck = unfinishedFile(both.one(), "STORING", "2026-12-24T00:00:00Z");
    unfinishedFile(both.one(), "STORING", "2026-12-24T00:30:00Z");
    unfinishedFile(both.other(), "STORING", "2026-12-24T00:30:00Z");
    var folder = new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC());
    QuarkusMock.installMockForType(
        new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC()) {
          @Override
          public void remove(Place place, UUID name) {
            if (name.toString().equals(stuck)) {
              throw new TemporarilyUnavailableException("The invented store is down");
            }
            folder.remove(place, name);
          }
        },
        FileStore.class);
    cleanUp.runDue();
    assertThat(StoredFiles.names()).containsExactly(stuck);
    assertThat(rowsOf("stored_file")).containsExactly("1", "0");

    QuarkusMock.installMockForType(folder, FileStore.class);
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(StoredFiles.names()).isEmpty();
  }

  /** Emails use the same thread, so a slow store never holds them up for long. */
  @Test
  void aSlowStoreGetsOnlyAMinute() {
    practices.nothingIsSigned();
    for (var count = 0; count < 5; count++) {
      unfinishedFile(both.one(), "STORING", "2026-12-24T00:00:00Z");
      unfinishedFile(both.other(), "STORING", "2026-12-24T00:00:00Z");
    }
    var folder = new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC());
    QuarkusMock.installMockForType(
        new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC()) {
          @Override
          public void remove(Place place, UUID name) {
            clock.forward(Duration.ofSeconds(25));
            folder.remove(place, name);
          }
        },
        FileStore.class);
    cleanUp.runDue();
    assertThat(StoredFiles.names()).hasSize(7);
    // The rest of the clean-up is done all the same.
    assertThat(helper.asAdministrator("SELECT count(done_at) FROM core.job")).containsExactly("2");
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    clock.forward(Duration.ofHours(1));
    cleanUp.runDue();
    assertThat(StoredFiles.names()).isEmpty();
  }

  private int stored(List<String> names) {
    return (int) StoredFiles.names().stream().filter(names::contains).count();
  }

  /**
   * Files that never go, and a store that takes long to say so. The others still have their turn.
   */
  @Test
  void filesThatCannotBeRemovedHoldUpNoOther() {
    practices.nothingIsSigned();
    var stuck = new ArrayList<String>();
    var others = new ArrayList<String>();
    for (var practice : List.of(both.one(), both.other())) {
      for (var count = 0; count < 5; count++) {
        stuck.add(unfinishedFile(practice, "STORING", "2026-12-24T00:00:00Z"));
      }
      others.add(unfinishedFile(practice, "STORING", "2026-12-24T00:30:00Z"));
    }
    var folder = new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC());
    QuarkusMock.installMockForType(
        new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC()) {
          @Override
          public void remove(Place place, UUID name) {
            clock.forward(Duration.ofSeconds(25));
            if (stuck.contains(name.toString())) {
              throw new TemporarilyUnavailableException("The invented store is down");
            }
            folder.remove(place, name);
          }
        },
        FileStore.class);
    for (var run = 0; run < 8; run++) {
      cleanUp.runDue();
      clock.forward(Duration.ofHours(1));
    }
    assertThat(stored(others)).isZero();
    assertThat(stored(stuck)).isEqualTo(10);
  }

  /** Whatever goes wrong with a file, and not only a store that is down. */
  @Test
  void aFileThatFailsInAnotherWayStopsNoOther() {
    practices.nothingIsSigned();
    var stuck = unfinishedFile(both.one(), "STORING", "2026-12-24T00:00:00Z");
    var other = unfinishedFile(both.one(), "STORING", "2026-12-24T00:30:00Z");
    var folder = new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC());
    QuarkusMock.installMockForType(
        new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC()) {
          @Override
          public void remove(Place place, UUID name) {
            if (name.toString().equals(stuck)) {
              throw new IllegalStateException("invented");
            }
            folder.remove(place, name);
          }
        },
        FileStore.class);
    cleanUp.runDue();
    assertThat(StoredFiles.names()).containsExactly(stuck).doesNotContain(other);
  }
}
