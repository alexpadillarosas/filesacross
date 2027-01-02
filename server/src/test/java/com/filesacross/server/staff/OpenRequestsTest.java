package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.NoNulls.fieldsOf;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** What the Map gets, and the question whether anything changed (Story 8.2). */
@ServerTest
class OpenRequestsTest {

  private static final String PATIENT = remember("Mia Invented-Mapped");
  private static final String ADDRESS = remember("records.mapped@oldpractice.example");

  /** Each fact that both views show. */
  private static final List<String> SHARED =
      List.of("id", "reference", "patient", "status", "aboutToLeave", "locked", "onHold");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;

  private Both both;
  private Person staff;
  private String session;
  private int number;

  @BeforeEach
  void twoPractices() {
    helper.makeTablesNew();
    helper.startEmpty();
    both = practices.add();
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    helper.asAdministrator(
        "TRUNCATE core.history, transfers.request_opening, transfers.request_answer,"
            + " transfers.delivery, transfers.receipt, transfers.file_confirmation,"
            + " transfers.request_note, transfers.request_note_deletion,"
            + " transfers.call_again, transfers.patient_call,"
            + " transfers.files_asked, transfers.request,"
            + " transfers.typed_recipient,"
            + " transfers.request_sending, transfers.request_reminder, transfers.signed_form,"
            + " transfers.signed_recipient, transfers.signing_pack, transfers.signer, transfers.signer_check,"
            + " transfers.paper_signer_check, transfers.paper_form, transfers.paper_print,"
            + " transfers.form_email,"
            + " transfers.patient_check");
    number = 0;
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String path(Practice practice, String what) {
    return "/api/staff/practices/%s/requests/%s".formatted(practice.id(), what);
  }

  /** Without the rules for the next status, which are tested elsewhere. */
  private void change(String sql) {
    helper.asAdministrator(
        "SET session_replication_role = replica; %s; SET session_replication_role = DEFAULT"
            .formatted(sql));
  }

  private String add(Practice practice, UUID entry, Status status) {
    var pack = UUID.randomUUID();
    var request = UUID.randomUUID().toString();
    number++;
    var reference = "%06d".formatted(222_222 + number).replace('0', 'C').replace('1', 'D');
    change(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
          someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
        VALUES ('%1$s', '%2$s', '1970-02-03', 'mia@patient.example', false, gen_random_uuid(), '%3$s',
          '2026-12-20T01:00:00Z', '%4$s');
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, closed_reason, sent_to, sent_mark)
        VALUES ('%5$s', '%1$s', '%6$s', '%7$s', '%8$s', '2026-12-21T01:00:00Z', '2026-12-20T01:00:00Z',
          '%4$s', %9$s, '%10$s', coalesce((SELECT mark FROM transfers.directory_address
            WHERE entry_id = '%6$s'), gen_random_uuid()))\
        """
            .formatted(
                pack,
                remember(PATIENT + " " + number),
                practice.practiceAdmin(),
                practice.id(),
                request,
                entry,
                reference.substring(0, 3) + "-" + reference.substring(3),
                status,
                status == Status.CLOSED ? "'WITHDRAWN'" : "NULL",
                ADDRESS));
    return request;
  }

  private String add(Status status) {
    return add(both.one(), both.one().directoryEntry(), status);
  }

  private void confirmAddress(UUID entry) {
    change(
        """
        DELETE FROM transfers.directory_address WHERE entry_id = '%1$s';
        INSERT INTO transfers.directory_address (entry_id, address) VALUES ('%1$s', '%2$s')\
        """
            .formatted(entry, ADDRESS));
  }

  private void lock(String request) {
    link(request, true);
  }

  /** For an hour. */
  private void link(String request, boolean isLocked) {
    change(
        """
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
          made_at, expires_at, locked_at, practice_id, basis)
        VALUES (gen_random_uuid(), 'UPLOAD', '%s', sha256('%s'), 1, '%s', '%s', '%s', %s, '%s',
          gen_random_uuid())\
        """
            .formatted(
                request,
                "invented " + request,
                both.one().practiceAdmin(),
                clock.instant(),
                clock.instant().plus(Duration.ofHours(1)),
                isLocked ? "'" + clock.instant() + "'" : "NULL",
                both.one().id()));
  }

  private void press(String request) {
    change(
        """
        UPDATE transfers.request SET sending_at = '%1$s', sending_next = '%1$s', sending_by = '%2$s',
          sending_to = '%3$s' WHERE id = '%4$s'\
        """
            .formatted(clock.instant(), staff.id(), ADDRESS, request));
  }

  private void holdLinksTo(UUID entry) {
    change(
        "UPDATE transfers.directory_entry SET needs_approval = true WHERE id = '%s'"
            .formatted(entry));
  }

  private JsonPath map() {
    var answer = getIn(session, path(both.one(), "open"));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private String mark() {
    var answer = getIn(session, path(both.one(), "open/mark"));
    answer.then().statusCode(200);
    return answer.jsonPath().getString("mark");
  }

  private JsonPath list(Map<String, Object> after) {
    var question = new HashMap<String, Object>(Map.of("list", "OPEN"));
    if (after != null) {
      question.put("after", after);
    }
    var answer = postIn(session, path(both.one(), "list"), question);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private List<Map<String, Object>> wholeList() {
    var rows = new ArrayList<Map<String, Object>>();
    Map<String, Object> after = null;
    do {
      var part = list(after);
      rows.addAll(part.getList("requests"));
      after = part.getMap("next");
    } while (after != null);
    return rows;
  }

  /** What both views say, one row for each Request. */
  @SuppressWarnings("unchecked")
  private static List<List<Object>> shared(List<Map<String, Object>> rows) {
    return rows.stream()
        .map(row -> {
          var facts = new ArrayList<Object>();
          SHARED.forEach(fact -> {
            assertThat(row).containsKey(fact);
            facts.add(row.get(fact));
          });
          var old = (Map<String, Object>) row.get("oldPractice");
          facts.addAll(Arrays.asList(old.get("name"), old.get("suburb"), old.get("state")));
          return (List<Object>) facts;
        })
        .toList();
  }

  /** SAME: every open status and every condition, more than one part of the List holds. */
  @Test
  void theMapAndTheListShowTheSame() {
    var open = Stream.of(Status.values()).filter(status -> !status.isFinished()).toList();
    assertThat(open).hasSize(10);
    var entry = both.one().directoryEntry();
    var held = both.other().directoryEntry();
    confirmAddress(entry);
    confirmAddress(held);
    holdLinksTo(held);
    for (var status : open) {
      for (int count = 0; count < 6; count++) {
        add(status);
      }
      lock(add(status));
      link(add(both.one(), held, status), false);
    }
    press(add(Status.READY_TO_SEND));
    add(Status.COMPLETE);
    add(Status.CLOSED);
    add(both.other(), entry, Status.SENT);

    var rows = map().<Map<String, Object>>getList("requests");
    assertThat(rows).hasSize(81);
    assertThat(shared(rows)).isEqualTo(shared(wholeList()));
    assertThat(rows.stream().map(row -> row.get("status")).distinct())
        .containsExactlyInAnyOrderElementsOf(open.stream().map(Enum::name).toList());
    for (var condition : List.of("aboutToLeave", "locked", "onHold")) {
      assertThat(rows.stream().map(row -> row.get(condition)).distinct())
          .as(condition)
          .containsExactlyInAnyOrder(true, false);
    }
    // Only while the Old Practice has something to do, and with a link that could work.
    assertThat(
            rows.stream().filter(row -> (boolean) row.get("onHold")).map(row -> row.get("status")))
        .containsExactlyInAnyOrder("SENT", "OPENED", "CANNOT_UPLOAD", "BEING_CHECKED");
    // From the same question, so also with the same mark.
    assertThat(map().getString("now.mark"))
        .isEqualTo(list(null).getString("now.mark"))
        .isEqualTo(mark());
  }

  /** As the Old Practice hears it: a link that is over or locked says that, and not "on hold". */
  @Test
  void onlyALinkThatCouldWorkIsOnHold() {
    var entry = both.one().directoryEntry();
    confirmAddress(entry);
    holdLinksTo(entry);
    var without = add(Status.SENT);
    var locked = add(Status.SENT);
    link(locked, true);
    var ended = add(Status.OPENED);
    link(ended, false);
    change(
        "UPDATE core.access_grant SET ended_at = '%s', end_reason = 'NOT_POSSIBLE' WHERE subject_id = '%s'"
            .formatted(clock.instant(), ended));
    var held = add(Status.OPENED);
    link(held, false);
    assertThat(map().getList("requests.findAll { it.onHold }.id")).containsExactly(held);
    assertThat(map().getList("requests.findAll { it.locked }.id")).containsExactly(locked);
    assertThat(map().getList("requests.id")).contains(without);
    clock.forward(Duration.ofHours(2));
    assertThat(map().getList("requests.findAll { it.onHold }.id")).isEmpty();
  }

  @Test
  void aRowHasOnlyWhatTheMapShows() {
    var id = add(Status.SENT);
    var answer = getIn(session, path(both.one(), "open"));
    answer
        .then()
        .statusCode(200)
        .body("requests", hasSize(1))
        .body("requests[0].id", equalTo(id))
        .body("requests[0].oldPractice.id", equalTo(both.one().directoryEntry().toString()));
    assertThat(answer.jsonPath().getMap("requests[0]"))
        .containsOnlyKeys(
            "id",
            "reference",
            "patient",
            "oldPractice",
            "status",
            "aboutToLeave",
            "locked",
            "onHold",
            "needsAction",
            "newestRound",
            "addedAt");
    assertThat(answer.jsonPath().getMap("requests[0].oldPractice"))
        .containsOnlyKeys("id", "name", "suburb", "state");
    assertThat(fieldsOf(RequestResource.OpenRequestAnswer.class))
        .containsExactlyInAnyOrder(
            "id",
            "reference",
            "patient",
            "oldPractice",
            "status",
            "aboutToLeave",
            "locked",
            "onHold",
            "needsAction",
            "newestRound",
            "addedAt");
    assertThat(fieldsOf(RequestResource.OpenPlaceAnswer.class))
        .containsExactlyInAnyOrder("id", "name", "suburb", "state", "typedIn");
    assertThat(withoutIds(answer.asString())).doesNotContain("1970", "patient.example", ADDRESS);
    var question = getIn(session, path(both.one(), "open/mark"));
    assertThat(question.jsonPath().getMap("")).containsOnlyKeys("mark", "askAgainSeconds");
    assertThat(question.asString()).doesNotContain(PATIENT, id);
  }

  /** EMPTY, also with finished ones, and beside another practice. */
  @Test
  void finishedOnesAndThoseOfOthersAreNotThere() {
    var empty = mark();
    add(Status.COMPLETE);
    add(Status.CLOSED);
    add(both.other(), both.one().directoryEntry(), Status.SENT);
    assertThat(map().getList("requests")).isEmpty();
    assertThat(mark()).isEqualTo(empty);
    for (var what : List.of("open", "open/mark")) {
      getIn(session, path(both.other(), what))
          .then()
          .statusCode(404)
          .body("code", equalTo("not-found"));
    }
  }

  record Changed(String what, String sql) {
    @Override
    public String toString() {
      return what;
    }
  }

  static Stream<Changed> changes() {
    return Stream.of(
        new Changed("status", "UPDATE transfers.request SET status = 'OPENED' WHERE id = '%s'"),
        new Changed(
            "since",
            "UPDATE transfers.request SET status_since = status_since + interval '1 second' WHERE id = '%s'"),
        new Changed("finished", "UPDATE transfers.request SET status = 'COMPLETE' WHERE id = '%s'"),
        new Changed("gone", "DELETE FROM transfers.request WHERE id = '%s'"),
        new Changed(
            "name",
            "UPDATE transfers.signing_pack SET patient_name = 'Mia Invented-Renamed' WHERE id = (SELECT pack_id FROM transfers.request WHERE id = '%s')"),
        new Changed(
            "appointment",
            "UPDATE transfers.signing_pack SET appointment_date = '2027-01-05' WHERE id = (SELECT pack_id FROM transfers.request WHERE id = '%s')"),
        new Changed(
            "name of the Old Practice",
            "UPDATE transfers.directory_entry SET name = 'Invented Renamed Medical' WHERE id = (SELECT entry_id FROM transfers.request WHERE id = '%s')"),
        new Changed(
            "state",
            "UPDATE transfers.directory_entry SET state = CASE state WHEN 'TAS' THEN 'WA' ELSE 'TAS' END WHERE id = (SELECT entry_id FROM transfers.request WHERE id = '%s')"),
        new Changed(
            "first note",
            """
            INSERT INTO transfers.request_note (id, request_id, text, author, press, added_at,
              practice_id)
            SELECT gen_random_uuid(), r.id, 'Invented', prepared_by, gen_random_uuid(), now(),
              r.practice_id
            FROM transfers.request r JOIN transfers.signing_pack p ON p.id = pack_id
            WHERE r.id = '%s'\
            """),
        new Changed(
            "pause", "UPDATE transfers.request SET paused_until = '2027-01-08' WHERE id = '%s'"),
        new Changed(
            "suburb",
            "UPDATE transfers.directory_entry SET suburb = 'Elsewhere' WHERE id = (SELECT entry_id FROM transfers.request WHERE id = '%s')"));
  }

  /** MOVES: whatever a view shows. */
  @ParameterizedTest
  @MethodSource("changes")
  void theMarkIsAnotherOneAfterEachChange(Changed changed) {
    var id = add(Status.SENT);
    var before = mark();
    assertThat(mark()).isEqualTo(before);
    change(changed.sql().formatted(id));
    assertThat(mark()).isNotEqualTo(before);
  }

  /** Whatever happens to it, so that this never changes the mark in place of something else. */
  private void needsSomebody(String request) {
    change(
        """
        INSERT INTO transfers.patient_call (id, practice_id, request_id, about, made_at)
        VALUES (gen_random_uuid(), '%s', '%s', 'SENT', '%s')\
        """
            .formatted(both.one().id(), request, clock.instant()));
  }

  /**
   * What is known of an email goes away with "sent", so that alone would change the mark as well.
   */
  @Test
  void theMarkIsAnotherOneAfterTheStatusAlone() {
    var id = add(Status.OPENED);
    needsSomebody(id);
    var before = mark();
    change("UPDATE transfers.request SET status = 'REFUSED' WHERE id = '%s'".formatted(id));
    assertThat(mark()).isNotEqualTo(before);
  }

  /** Only an opened one can have such a day. The Map shows neither, and the list shows both. */
  @Test
  void theMarkIsAnotherOneAfterTheOldPracticeChoseADay() {
    var id = add(Status.OPENED);
    var before = mark();
    change("UPDATE transfers.request SET remind_on = '2027-01-08' WHERE id = '%s'".formatted(id));
    assertThat(mark()).isNotEqualTo(before);
  }

  /** "Send" and "Undo" of a Request that was there, and what came of its email. */
  @Test
  void theMarkFollowsSendingAndTheEmail() {
    var id = add(Status.READY_TO_SEND);
    needsSomebody(id);
    var before = mark();
    press(id);
    assertThat(mark()).isNotEqualTo(before);
    change(
        """
        UPDATE transfers.request SET sending_at = NULL, sending_next = NULL, sending_by = NULL,
          sending_to = NULL, sending_version = sending_version + 1 WHERE id = '%s'\
        """
            .formatted(id));
    assertThat(mark()).isEqualTo(before);

    var sent = add(Status.SENT);
    needsSomebody(sent);
    change(
        """
        INSERT INTO core.email (id, practice_id, template, state, valid_until, due_at, message_id,
          about_id, grant_id)
        VALUES (gen_random_uuid(), '%s', 'REQUEST', 'SENT', '%2$s', '%2$s', 'invented-mapped', '%3$s',
          gen_random_uuid())\
        """
            .replace("%s", "%1$s")
            .formatted(both.one().id(), clock.instant(), sent));
    var accepted = mark();
    change("UPDATE core.email SET report = 'DELAYED' WHERE about_id = '%s'".formatted(sent));
    assertThat(mark()).isNotEqualTo(accepted);
  }

  @Test
  void theMarkIsAnotherOneAfterALockANewOneAndMidnight() {
    confirmAddress(both.one().directoryEntry());
    var id = add(Status.SENT);
    var marks = new ArrayList<>(List.of(mark()));
    lock(id);
    marks.add(mark());
    // The link is over by then, and so is its lock. The list says that its time is over.
    clock.forward(Duration.ofHours(2));
    assertThat(map().getList("requests.locked")).containsExactly(false);
    assertThat(list(null).getList("requests.linkOver")).containsExactly(true);
    marks.add(mark());
    press(add(Status.READY_TO_SEND));
    marks.add(mark());
    clock.forward(Duration.ofHours(24));
    session = practices.sessionOf(staff);
    marks.add(mark());
    assertThat(marks).doesNotHaveDuplicates();
  }

  @Test
  void theMarkIsAnotherOneWhenALinkIsHeld() {
    var entry = both.one().directoryEntry();
    confirmAddress(entry);
    link(add(Status.OPENED), false);
    var before = mark();
    holdLinksTo(entry);
    assertThat(map().getList("requests.onHold")).containsExactly(true);
    assertThat(mark()).isNotEqualTo(before);
  }

  /** The entry is shared, so a change that isn't shown would tell of somebody else. */
  @Test
  void nobodyLearnsWhatOthersDoWithTheSameOldPractice() {
    var entry = both.one().directoryEntry();
    confirmAddress(entry);
    add(Status.OPENED);
    var before = mark();
    var shown = map().getMap("");
    add(both.other(), entry, Status.SENT);
    change(
        """
        UPDATE transfers.directory_entry SET phone = '0255507777',
          listing = 'https://other.example/' WHERE id = '%s'\
        """
            .formatted(entry));
    change(
        "UPDATE transfers.directory_address SET confirmed_on = '2026-12-01' WHERE entry_id = '%s'"
            .formatted(entry));
    assertThat(mark()).isEqualTo(before);
    assertThat(map().getMap("")).isEqualTo(shown);
  }

  /** The list says that the address is another one, so whoever has it open must hear of it. */
  @Test
  void theMarkIsAnotherOneAfterTheAddressChanged() {
    var entry = both.one().directoryEntry();
    confirmAddress(entry);
    needsSomebody(add(Status.OPENED));
    var before = mark();
    assertThat(list(null).getList("requests.addressNews")).containsOnlyNulls();
    confirmAddress(entry);
    assertThat(list(null).getList("requests.addressNews")).containsExactly("REPLACED");
    assertThat(mark()).isNotEqualTo(before);
  }

  /** The session ends when it would have ended without any question. */
  @Test
  void askingNeverKeepsSomebodySignedIn() {
    var ends = "SELECT expires_at FROM core.session WHERE person_id = '%s'".formatted(staff.id());
    var before = helper.asAdministrator(ends);
    assertThat(before).isNotEmpty();
    for (int hour = 0; hour < 7; hour++) {
      clock.forward(Duration.ofHours(1));
      mark();
      map();
    }
    assertThat(helper.asAdministrator(ends)).isEqualTo(before);
    clock.forward(Duration.ofHours(1));
    for (var what : List.of("open", "open/mark")) {
      getIn(session, path(both.one(), what))
          .then()
          .statusCode(401)
          .body("code", equalTo("not-signed-in"));
    }
  }

  @Test
  void whileThePracticeIsSuspendedNothingIsShown() {
    add(Status.SENT);
    practices.suspend(both.one());
    for (var what : List.of("open", "open/mark")) {
      var answer = getIn(session, path(both.one(), what));
      answer.then().statusCode(403).body("code", equalTo("practice-suspended"));
      assertThat(answer.asString()).doesNotContain(PATIENT, "mark\"");
    }
  }

  @Test
  void theSuperAdminNeverGetsThemAlsoNotWhileHelping() {
    add(Status.SENT);
    var superAdmin = helper.signedIn(helper.account());
    var help = SignInHelper.startHelping(superAdmin, both.one().id());
    for (var what : List.of("open", "open/mark")) {
      var path = path(both.one(), what);
      getIn(superAdmin, path).then().statusCode(404).body("code", equalTo("not-found"));
      SignInHelper.callHelping(superAdmin, help, "GET", path, null)
          .then()
          .statusCode(404)
          .body("code", equalTo("not-found"));
    }
  }

  @Test
  void howOftenThePageAsksIsASetting() {
    assertThat(map().getInt("now.askAgainSeconds")).isEqualTo(15);
    helper.asAdministrator(
        "INSERT INTO core.setting (key, value) VALUES ('%s', 40)"
            .formatted(Setting.OPEN_LIST_REFRESH.key()));
    assertThat(map().getInt("now.askAgainSeconds")).isEqualTo(40);
    assertThat(list(null).getInt("now.askAgainSeconds")).isEqualTo(40);
    getIn(session, path(both.one(), "open/mark"))
        .then()
        .statusCode(200)
        .body("askAgainSeconds", equalTo(40));
  }

  /** Only the beginning of the open ones is asked about again. */
  @Test
  void otherPartsOfAListHaveNoMark() {
    for (int count = 0; count < 51; count++) {
      add(Status.SENT);
    }
    var first = list(null);
    assertThat(first.getString("now.mark")).isNotBlank();
    assertThat(list(first.getMap("next")).getString("now")).isNull();
    postIn(session, path(both.one(), "list"), Map.of("list", "FINISHED"))
        .then()
        .statusCode(200)
        .body("now", equalTo(null));
  }

  @Test
  void nothingIsKeptByTheBrowser() {
    add(Status.SENT);
    for (var what : List.of("open", "open/mark")) {
      getIn(session, path(both.one(), what))
          .then()
          .statusCode(200)
          .header("Cache-Control", "no-store");
    }
  }

  private Callable<Integer> asks(Practice practice, String asking, String what) {
    return () ->
        (what.equals("list")
                ? postIn(asking, path(practice, what), Map.of("list", "OPEN"))
                : getIn(asking, path(practice, what)))
            .statusCode();
  }

  private void isRefused(Practice practice, String asking) {
    for (var what : List.of("open", "open/mark")) {
      getIn(asking, path(practice, what))
          .then()
          .statusCode(503)
          .body("code", equalTo("temporarily-unavailable"));
    }
    postIn(asking, path(practice, "list"), Map.of("list", "OPEN")).then().statusCode(503);
  }

  /** The three questions share their places. What reads only one part isn't counted. */
  @Test
  void onePersonHasOnlyTwoAtOnce() throws Exception {
    add(Status.SENT);
    var again = practices.sessionOf(staff);
    var works = List.of(asks(both.one(), session, "list"), asks(both.one(), again, "open/mark"));
    var answers =
        helper.whileAllWait(
            "LOCK TABLE transfers.signing_pack IN ACCESS EXCLUSIVE MODE",
            works,
            () -> isRefused(both.one(), session));
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
    assertThat(map().getList("requests")).hasSize(1);
    postIn(session, path(both.one(), "list"), Map.of("list", "FINISHED")).then().statusCode(200);
  }

  @Test
  void theWholeServerHasOnlyEightAtOnce() throws Exception {
    var works = new ArrayList<Callable<Integer>>();
    for (var practice : List.of(both.one(), both.other())) {
      for (var role : List.of("STAFF", "PRACTICE_ADMIN")) {
        var asking = practices.sessionOf(practices.person(practice, role));
        works.add(asks(practice, asking, "open"));
        works.add(asks(practice, asking, "list"));
      }
    }
    // The places of one practice are no more than half of all, so the ninth is of a third one.
    var third = practices.add(remember("Invented Practice Three"), remember("98999999903"));
    var asking = practices.sessionOf(practices.person(third, "STAFF"));
    // The first answer that a test reads takes longer, and the eight would wait for that too.
    getIn(asking, path(both.one(), "open"))
        .then()
        .statusCode(404)
        .body("code", equalTo("not-found"));
    var answers =
        helper.whileAllWait(
            "LOCK TABLE transfers.signing_pack IN ACCESS EXCLUSIVE MODE",
            works,
            () -> isRefused(third, asking));
    assertThat(answers).hasSize(8);
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
    getIn(asking, path(third, "open")).then().statusCode(200);
  }

  /** With References that no other Request has. */
  private void addMany(int count) {
    change(
        """
        CREATE TEMP TABLE many AS SELECT gen_random_uuid() AS pack,
            (row_number() OVER (ORDER BY free.n))::int AS n, digits
          FROM (SELECT n, '3' || string_agg(substr('23456789', ((n / (8 ^ digit)::int) %% 8) + 1, 1),
                '' ORDER BY digit) AS digits
              FROM generate_series(1, %1$s + (SELECT count(*) FROM transfers.request)::int) n,
                generate_series(0, 4) digit GROUP BY n) free
          WHERE NOT EXISTS (SELECT FROM transfers.request r
            WHERE r.reference = left(digits, 3) || '-' || right(digits, 3))
          ORDER BY free.n LIMIT %1$s;
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
          someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
        SELECT pack, 'Mia Invented-Mapped ' || n, '1970-02-03', 'mia@patient.example', false,
          gen_random_uuid(), '%2$s', '2026-12-20T01:00:00Z', '%3$s' FROM many;
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, sent_to, sent_mark)
        SELECT gen_random_uuid(), pack, '%4$s', left(digits, 3) || '-' || right(digits, 3), 'OPENED',
          '2026-12-21T01:00:00Z', '2026-12-20T01:00:00Z', '%3$s', '%5$s',
          coalesce((SELECT mark FROM transfers.directory_address WHERE entry_id = '%4$s'),
            gen_random_uuid()) FROM many;
        DROP TABLE many\
        """
            .formatted(
                count,
                both.one().practiceAdmin(),
                both.one().id(),
                both.one().directoryEntry(),
                ADDRESS));
    // A real database does this by itself within about a minute.
    helper.asAdministrator("ANALYZE transfers.signing_pack, transfers.request");
  }

  /** Nothing is cut in silence: the server says that there are too many, and the list goes on. */
  @Test
  void aboveTwoThousandThereIsOnlyTheList() {
    addMany(2000);
    assertThat(map().getList("requests")).hasSize(2000);
    assertThat(mark()).isEqualTo(list(null).getString("now.mark")).isNotNull();
    var one = add(Status.OPENED);
    var answer = map();
    assertThat(answer.getList("requests")).isEmpty();
    assertThat(answer.getString("now.mark")).isNull();
    assertThat(answer.getInt("now.askAgainSeconds")).isEqualTo(15);
    assertThat(mark()).isNull();
    var first = list(null);
    assertThat(first.getList("requests")).hasSize(50);
    assertThat(first.getMap("next")).isNotNull();
    assertThat(first.getMap("now")).isNull();
    assertThat(wholeList()).hasSize(2001);
    change("DELETE FROM transfers.request WHERE id = '%s'".formatted(one));
    assertThat(map().getList("requests")).hasSize(2000);
    assertThat(mark()).isNotNull();
  }
}
