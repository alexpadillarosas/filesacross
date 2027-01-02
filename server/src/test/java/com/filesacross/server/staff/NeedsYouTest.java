package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RemindedRequests.moment;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.EmailedForm;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SeenTasks;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TaskWays;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.NeedsYou;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.ReadingPlaces;
import com.filesacross.transfers.requests.TaskReason;
import jakarta.inject.Inject;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.jboss.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Everything that waits for somebody is listed once, for whoever can do it, and goes by itself
 * (Story 5.6, FR-21). {@link TaskWays} has how each reason comes and goes.
 */
@ServerTest
class NeedsYouTest {

  private static final Logger LOG = Logger.getLogger(NeedsYouTest.class);
  private static final Duration SECOND = Duration.ofSeconds(1);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject EmailedForm emailed;
  @Inject TaskWays ways;
  @Inject SeenTasks seen;
  @Inject DataSource database;
  @Inject ReadingPlaces places;
  @Inject Gate gate;

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private void sameEverywhere(Practice practice) {
    for (var role : List.of("STAFF", "PRACTICE_ADMIN")) {
      seen.areTheSameEverywhere(practice, practices.person(practice, role));
    }
  }

  private List<String> reasonsOf(Sent which) {
    return seen.reasons(which.practice(), "request-" + which.request());
  }

  private void change(String sql) {
    helper.asAdministrator("SET LOCAL session_replication_role = replica; " + sql);
  }

  // EACH_REASON

  @ParameterizedTest
  @EnumSource(TaskReason.class)
  void eachReasonComesAndGoesByItself(TaskReason reason) {
    var waiting = ways.begin(reason);
    var practice = waiting.practice();

    var rows = seen.of(practice);
    assertThat(rows.getList("tasks.id")).containsExactly(waiting.task());
    assertThat(rows.getList("tasks[0].reasons.reason")).containsExactly(reason.name());
    assertThat(rows.getString("tasks[0].step")).isEqualTo(reason.step().name());
    assertThat(rows.getBoolean("tasks[0].call")).isEqualTo(reason.call() != null);
    assertThat(rows.getString("tasks[0].reasons[0].about"))
        .isEqualTo(reason.call() == null ? null : reason.call().name());
    assertThat(rows.getString("tasks[0].request")).isEqualTo(waiting.request());
    sameEverywhere(practice);

    waiting.isSolved();

    assertThat(seen.ids(practice)).isEmpty();
    sameEverywhere(practice);
  }

  /** Nothing is there before, so nothing but the reason itself brought its row. */
  @Test
  void nothingWaitsAtFirst() {
    ways.begin();
    all.sent();
    all.opened();
    for (var practice : List.of(all.one(), all.two())) {
      assertThat(seen.ids(practice)).isEmpty();
      sameEverywhere(practice);
    }
  }

  // SEVERAL, and what a row says

  @Test
  void severalReasonsAreOneRow() {
    ways.begin();
    var which = all.sent();
    ways.lock(which);
    clock.stopAt(moment("2027-02-16T12:00"));
    var other = practices.person(all.two(), "STAFF");
    ways.propose(all.two(), other, which.entry(), which.address(), "new@middle.example");

    var rows = seen.of(all.one());
    assertThat(rows.getList("tasks.id")).containsExactly("request-" + which.request());
    assertThat(reasonsOf(which)).containsExactly("LOCKED", "CHANGE_PROPOSED", "NOT_OPENED");
    assertThat(rows.getString("tasks[0].step")).isEqualTo("PHONE_OLD_PRACTICE");
    assertThat(rows.getString("tasks[0].phone")).startsWith("02555");
    // Neither who, nor since when, nor what.
    assertThat(seen.ask(all.one(), practices.person(all.one(), "STAFF"), "needs-you").asString())
        .doesNotContain("new@middle.example", all.two().name(), other.email(), "T01:", "T02:");
    sameEverywhere(all.one());
  }

  /** Only three fields can hold something about a Patient, so a page can leave them out. */
  @Test
  void whatIsAboutAPatientStandsApart() {
    ways.begin();
    var which = all.opened();
    change(
        "UPDATE transfers.signing_pack SET patient_name = '%s', patient_phone = '%s'"
            .formatted(remember("Mia Invented-Waiting"), remember("0491570157")));
    ways.tell(which, PatientMessage.PROBLEM);
    ways.answer(which, "CANNOT_SEND");
    List<Map<String, Object>> rows = seen.of(all.one()).getList("tasks");
    assertThat(rows)
        .extracting(row -> row.get("id"))
        .containsExactlyInAnyOrder("request-" + which.request(), "patient-" + which.request());
    for (var row : rows) {
      var isToPatient = row.get("id").equals("patient-" + which.request());
      assertThat(row).containsEntry("patient", "Mia Invented-Waiting");
      assertThat(row.get("callName")).isEqualTo(isToPatient ? "Mia Invented-Waiting" : null);
      assertThat(row.get("phone").equals("0491570157")).isEqualTo(isToPatient);
      row.keySet().removeAll(List.of("patient", "callName", "phone"));
      assertThat(row.toString()).doesNotContain("Mia", "0491", "1970", "patient.example");
    }
  }

  // ORDER

  /** Urgent ones, then the nearest day that isn't over, then the oldest. */
  @Test
  void theyStandInTheOrderInWhichToDoThem() {
    ways.begin();
    var urgentLater = refused("2027-01-20", true, "2026-12-03T00:00:00Z");
    var urgentWithout = refused(null, true, "2026-12-01T00:00:00Z");
    var today = refused("2026-12-24", false, "2026-12-09T00:00:00Z");
    var tomorrow = refused("2026-12-25", false, "2026-12-08T00:00:00Z");
    var yesterday = refused("2026-12-23", false, "2026-12-02T00:00:00Z");
    var without = refused(null, false, "2026-12-04T00:00:00Z");
    // The same in everything, so their IDs say which is first.
    var equal =
        List.of(
                refused(null, false, "2026-12-05T00:00:00Z"),
                refused(null, false, "2026-12-05T00:00:00Z"),
                refused(null, false, "2026-12-05T00:00:00Z"))
            .stream()
            .sorted()
            .toList();
    var expected =
        List.of(
            urgentLater,
            urgentWithout,
            today,
            tomorrow,
            yesterday,
            without,
            equal.get(0),
            equal.get(1),
            equal.get(2));
    clock.stopAt(moment("2026-12-24T23:59:59"));
    for (var time = 0; time < 2; time++) {
      assertThat(seen.ids(all.one())).isEqualTo(expected);
    }
    // Midnight at the practice, and the day of one of them is over.
    clock.forward(SECOND);
    assertThat(seen.ids(all.one()))
        .containsExactly(
            urgentLater,
            urgentWithout,
            tomorrow,
            yesterday,
            without,
            equal.get(0),
            equal.get(1),
            equal.get(2),
            today);
  }

  /** Gives the ID of its row. Each has a form of its own. */
  private String refused(String appointment, boolean isUrgent, String created) {
    var request = UUID.randomUUID();
    change(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
          someone_else_signs, form_id, prepared_by, prepared_at, appointment_date, practice_id)
        VALUES ('%1$s', 'Mia Invented', '1970-02-03', 'mia@patient.example', false,
          gen_random_uuid(), '%2$s', '%3$s', %4$s, '%5$s');
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, sent_to, sent_mark, sent_urgent)
        SELECT '%1$s', '%1$s', '%6$s', '999-' || (222 + 111 * (count(*) %% 7)), 'REFUSED', '%3$s',
          '%3$s', '%5$s', 'a@old.example', gen_random_uuid(), %7$s FROM transfers.request\
        """
            .formatted(
                request,
                all.one().practiceAdmin(),
                created,
                appointment == null ? "NULL" : "'" + appointment + "'",
                all.one().id(),
                all.entry("NSW"),
                isUrgent));
    return "request-" + request;
  }

  // WEEKDAYS

  /** WEEKDAYS: three whole weekdays, by the calendar of the practice that asks. */
  @Test
  void whatNobodyOpensIsACallAfterThreeWeekdays() {
    ways.begin();
    clock.stopAt(moment("2027-01-08T15:00")); // a Friday
    var which = all.sent();
    clock.stopAt(moment("2027-01-13T15:00:09"));
    assertThat(reasonsOf(which)).isEmpty();
    clock.forward(SECOND);
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
    // Another number of days counts at once.
    all.set(Setting.NOT_OPENED_CALL, 4);
    assertThat(reasonsOf(which)).isEmpty();
    all.set(Setting.NOT_OPENED_CALL, 1);
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
  }

  /** While its reminders are paused, and while nobody could open it, nobody phones. */
  @Test
  void aPauseAndAHoldKeepItAway() {
    ways.begin();
    var which = all.sent();
    clock.stopAt(moment("2026-12-30T12:00:10"));
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");
    all.pause(which, "2027-01-04");
    assertThat(reasonsOf(which)).isEmpty();
    clock.stopAt(moment("2027-01-04T12:00"));
    assertThat(reasonsOf(which)).containsExactly("NOT_OPENED");

    ways.begin();
    var held = all.sent();
    all.held(held.entry(), "2026-12-25T12:00", "2026-12-27T12:00");
    clock.stopAt(moment("2026-12-29T12:00:11"));
    assertThat(reasonsOf(held)).isEmpty();
    clock.stopAt(moment("2026-12-31T12:00:11"));
    assertThat(reasonsOf(held)).containsExactly("NOT_OPENED");
  }

  // ROLE, OWN_CALL

  /**
   * Whoever phoned or proposed can't be the second person, and neither can another role of them.
   */
  @ParameterizedTest
  @EnumSource(names = {"SECOND_CALL", "DECIDE_CHANGE"})
  void whoeverDidItDoesNotSeeIt(TaskReason reason) {
    var waiting = ways.begin(reason);
    var practice = waiting.practice();
    var admin = practices.person(practice, "PRACTICE_ADMIN");
    var staff = practices.person(practice, "STAFF");
    assertThat(seen.ids(practice, admin)).isEmpty();
    assertThat(seen.ids(practice, staff)).containsExactly(waiting.task());
    // Nobody else in the world has it either.
    assertThat(seen.ids(all.two())).isEmpty();
    assertThat(seen.of(practice, staff).getString("tasks[0].entry.id")).isNotNull();
    assertThat(seen.ask(practice, staff, "needs-you").asString())
        .doesNotContain(admin.email(), admin.id().toString(), "second.example\"");
    change("UPDATE core.person SET role = 'STAFF' WHERE id = '%s'".formatted(admin.id()));
    change("UPDATE core.person SET role = 'PRACTICE_ADMIN' WHERE id = '%s'".formatted(staff.id()));
    assertThat(seen.ids(practice, admin)).isEmpty();
    assertThat(seen.ids(practice, staff)).containsExactly(waiting.task());
  }

  // STOPPED

  /** What the server would refuse isn't shown, and everything else stays. */
  @ParameterizedTest
  @CsvSource({"switched off", "not checked"})
  void onlyWhatCanBeDoneIsThere(String what) {
    ways.begin(TaskReason.TO_SEND);
    var locked = all.sent();
    ways.lock(locked);
    assertThat(seen.ids(all.one())).hasSize(2);
    if (what.equals("switched off")) {
      practices.switchOff(all.one());
    } else {
      change("UPDATE core.practice SET phone = NULL WHERE id = '%s'".formatted(all.one().id()));
      change("DELETE FROM core.practice_check WHERE practice_id = '%s'".formatted(all.one().id()));
    }
    assertThat(seen.ids(all.one())).containsExactly("request-" + locked.request());
    sameEverywhere(all.one());
  }

  @Test
  void aSuspendedPracticeSeesNothing() {
    ways.begin(TaskReason.LOCKED);
    var staff = practices.person(all.one(), "STAFF");
    practices.suspend(all.one());
    for (var what : List.of("needs-you", "needs-you/mark")) {
      seen.ask(all.one(), staff, what)
          .then()
          .statusCode(403)
          .body("code", equalTo("practice-suspended"));
    }
  }

  // FORM_OF_THREE, WAITS_FOR_OTHERS, ABOUT_TO_LEAVE

  @Test
  void aFormForThreeOldPracticesIsOneRow() {
    var waiting = ways.begin(TaskReason.FORM_RETURNED);
    var practice = waiting.practice();
    change(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, sign_by, practice_id)
        SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQR', status, status_since,
          created_at + interval '1 hour', sign_by, practice_id FROM transfers.request WHERE id = '%s'\
        """
            .formatted(all.entry("NSW"), waiting.request()));
    assertThat(seen.ids(practice)).containsExactly(waiting.task());
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM transfers.request WHERE pack_id = '%s'"
                    .formatted(emailed.pack())))
        .containsExactly("3");
    sameEverywhere(practice);
  }

  /** Nobody can send it before somebody else decided, so only that is a task. */
  @Test
  void whatWaitsForAnotherPersonIsNoTaskYet() {
    var waiting = ways.begin(TaskReason.TO_SEND);
    change(
        """
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id, name, suburb, state)
        SELECT r.pack_id, r.entry_id, r.practice_id, d.name, d.suburb, d.state
        FROM transfers.request r JOIN transfers.directory_entry d ON d.id = r.entry_id
        WHERE r.id = '%s' ON CONFLICT DO NOTHING\
        """
            .formatted(waiting.request()));
    var entry =
        UUID.fromString(
            all.ask(
                "SELECT entry_id FROM transfers.request WHERE id = '%s'"
                    .formatted(waiting.request())));
    var admin = practices.person(all.one(), "PRACTICE_ADMIN");
    var proposed =
        ways.propose(all.one(), admin, entry, RemindedRequests.MAILBOX, "next@middle.example");
    assertThat(seen.ids(all.one())).containsExactly("change-" + proposed);
    assertThat(seen.ids(all.one(), admin)).isEmpty();
    sameEverywhere(all.one());
    ways.decideChange(all.one(), proposed);
    assertThat(seen.ids(all.one())).containsExactly(waiting.task());
    assertThat(seen.ids(all.one(), admin)).containsExactly(waiting.task());
    sameEverywhere(all.one());
  }

  @Test
  void whatIsAboutToLeaveNeedsNobody() {
    ways.begin();
    var which = all.opened();
    ways.answer(which, "CANNOT_SEND");
    assertThat(reasonsOf(which)).containsExactly("REFUSED");
    all.press(all.one(), which.request(), "send-again", which.address()).then().statusCode(204);
    assertThat(seen.ids(all.one())).isEmpty();
    sameEverywhere(all.one());
    var staff = practices.person(all.one(), "STAFF");
    postIn(
            practices.sessionOf(staff),
            RemindedRequests.path(which, "undo"),
            Map.of(
                "pressedBy",
                staff.email(),
                "version",
                Integer.valueOf(
                    all.ask(
                        "SELECT sending_version FROM transfers.request WHERE id = '%s'"
                            .formatted(which.request())))))
        .then()
        .statusCode(204);
    assertThat(reasonsOf(which)).containsExactly("REFUSED");
    sameEverywhere(all.one());
  }

  // The mark

  @Test
  void theMarkChangesWithWhatIsShownAndWithNothingElse() {
    ways.begin();
    var staff = practices.person(all.one(), "STAFF");
    var which = all.sent();
    var empty = seen.mark(all.one(), staff);
    assertThat(seen.mark(all.one(), staff)).isEqualTo(empty);
    // Something happens that isn't a task, and something in another practice.
    all.openAgain(which);
    var entry = all.entry("NSW");
    practices.confirmAddress(all.two(), entry, "desk@other.example");
    var other = all.send(all.two(), entry);
    ways.lock(other);
    assertThat(seen.ids(all.two())).hasSize(1);
    assertThat(seen.mark(all.one(), staff)).isEqualTo(empty);

    ways.lock(which);
    var locked = seen.mark(all.one(), staff);
    assertThat(locked).isNotEqualTo(empty);
    // "Tomorrow" is another day after midnight.
    clock.stopAt(moment("2026-12-25T00:00"));
    var next = seen.mark(all.one(), staff);
    assertThat(next).isNotEqualTo(locked);
    change(
        "UPDATE transfers.signing_pack SET patient_name = 'Mia Invented-Corrected' WHERE id = '%s'"
            .formatted(all.one().signingPack()));
    assertThat(seen.mark(all.one(), staff)).isNotEqualTo(next);
  }

  // MANY

  /**
   * As in a real practice, where most of it needs nobody: 5,000 open here and 5,000 elsewhere, each
   * with its link, and 300 that need somebody, for each of five reasons.
   */
  @Test
  void amongManyItIsFast() {
    helper.makeTablesNew();
    ways.begin();
    for (var practice : List.of(all.one(), all.two())) {
      var entry = all.entry("NSW");
      practices.confirmAddress(practice, entry, "records.%s@old.example".formatted(entry));
      addMany(practice, entry);
    }
    helper.asAdministrator(
        "ANALYZE transfers.request, transfers.signing_pack, transfers.patient_call,"
            + " core.access_grant");
    var staff = practices.person(all.one(), "STAFF");
    var session = practices.sessionOf(staff);
    // A server that has just started is slower, and that is another question.
    assertThat(seen.ids(all.one(), staff)).hasSize(300).doesNotHaveDuplicates();
    for (var what : List.of("needs-you", "needs-you/mark", "requests/list")) {
      var path = "/api/staff/practices/%s/%s".formatted(all.one().id(), what);
      var start = System.nanoTime();
      var answer =
          what.endsWith("list")
              ? postIn(session, path, Map.of("list", "OPEN"))
              : SignInHelper.getIn(session, path);
      var time = Duration.ofNanos(System.nanoTime() - start);
      answer.then().statusCode(200);
      LOG.infof("%s among 5,000 took %d ms", what, time.toMillis());
      assertThat(time).as(what).isLessThan(Duration.ofSeconds(2));
    }

    var statements = statements(staff.id(), session);
    change(
        """
        UPDATE transfers.request SET status = 'OPENED', reminders_ran_out_at = NULL
        WHERE practice_id = '%1$s' AND status <> 'OPENED' OR reminders_ran_out_at IS NOT NULL;
        DELETE FROM transfers.patient_call WHERE id NOT IN (
          SELECT id FROM transfers.patient_call WHERE practice_id = '%1$s' LIMIT 3)\
        """
            .formatted(all.one().id()));
    assertThat(seen.ids(all.one(), staff)).hasSize(3);
    assertThat(statements(staff.id(), session)).isEqualTo(statements);
  }

  private void addMany(Practice practice, UUID entry) {
    change(
        """
        CREATE TEMP TABLE many AS SELECT gen_random_uuid() AS id, n, '%4$s' ||
            string_agg(substr('23456789', ((n / (8 ^ digit)::int) %% 8) + 1, 1), '' ORDER BY digit) AS digits
          FROM generate_series(1, 5000) n, generate_series(0, 4) digit GROUP BY n;
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
          patient_phone, someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
        SELECT id, 'Mia Invented-Many ' || n, '1970-02-03', 'mia@patient.example', '0491570006', false,
          gen_random_uuid(), '%1$s', '2026-12-20T01:00:00Z', '%2$s' FROM many;
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, sent_to, sent_mark, reminders_ran_out_at)
        SELECT id, id, '%3$s', left(digits, 3) || '-' || right(digits, 3),
          CASE WHEN n <= 60 THEN 'REFUSED' WHEN n <= 120 THEN 'CANNOT_UPLOAD'
            WHEN n <= 180 THEN 'READY_TO_SEND' ELSE 'OPENED' END,
          '2026-12-21T01:00:00Z', '2026-12-20T01:00:00Z'::timestamptz - n * interval '1 second', '%2$s',
          a.address, a.mark, CASE WHEN n BETWEEN 181 AND 240 THEN TIMESTAMPTZ '2026-12-23T01:00:00Z' END
        FROM many, transfers.directory_address a WHERE a.entry_id = '%3$s';
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
          made_at, expires_at, practice_id, basis)
        SELECT gen_random_uuid(), 'UPLOAD', id, sha256(id::text::bytea), 1, '%1$s',
          '2026-12-21T01:00:00Z', '2027-02-21T01:00:00Z', '%2$s', gen_random_uuid() FROM many;
        INSERT INTO transfers.patient_call (id, practice_id, request_id, about, made_at)
        SELECT gen_random_uuid(), '%2$s', id, 'SENT', '2026-12-23T01:00:00Z' FROM many
        WHERE n BETWEEN 241 AND 300;
        DROP TABLE many\
        """
            .formatted(
                practice.practiceAdmin(), practice.id(), entry, practice == all.one() ? "3" : "4"));
  }

  /** So many questions to the database does one question about the tasks need. */
  private int statements(UUID person, String session) {
    var count = new AtomicInteger();
    var counting =
        (DataSource)
            Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (_, method, arguments) -> {
                  var connection = (Connection) method.invoke(database, arguments);
                  return Proxy.newProxyInstance(
                      Connection.class.getClassLoader(),
                      new Class<?>[] {Connection.class},
                      (_, called, with) -> {
                        if (called.getName().equals("prepareStatement")) {
                          count.incrementAndGet();
                        }
                        return called.invoke(connection, with);
                      });
                });
    new NeedsYou(places, new Transactions(counting), gate, clock)
        .of(PracticeScope.of(all.one().id()), SignedIn.with(person, session));
    assertThat(count.get()).isPositive();
    return count.get();
  }

  /** Nobody else waits longer because two people look at it all day. */
  @Test
  void onePersonHasOnlyTwoAtOnce() throws Exception {
    ways.begin(TaskReason.LOCKED);
    var staff = practices.person(all.one(), "STAFF");
    var session = practices.sessionOf(staff);
    var path = "/api/staff/practices/%s/needs-you".formatted(all.one().id());
    Callable<Integer> ask = () -> SignInHelper.getIn(session, path).statusCode();
    var answers =
        helper.whileAllWait(
            "LOCK TABLE transfers.signing_pack IN ACCESS EXCLUSIVE MODE",
            List.of(ask, ask),
            () ->
                SignInHelper.getIn(session, path + "/mark")
                    .then()
                    .statusCode(503)
                    .body("code", equalTo("temporarily-unavailable")));
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
  }

  /** To look at it leaves no entry, because the numbers in it are for everybody's work. */
  @Test
  void toLookIsNotRecorded() {
    ways.begin(TaskReason.LOCKED);
    var before = helper.history();
    seen.ids(all.one());
    assertThat(helper.history()).isEqualTo(before);
  }
}
