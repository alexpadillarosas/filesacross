package com.filesacross.server.staff;

import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.history.Actor;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.PageVisitor;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.EntryMoves;
import com.filesacross.transfers.requests.Reminders;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What Staff see of a form that somebody signed on the public page, and that nothing of it can be
 * sent before they have checked it, which comes with a later story (Story 7.4).
 */
@ServerTest
class WebsiteRequestTest {

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject CleanUp cleanUp;
  @Inject TwoPractices practices;
  @Inject EmailWorker emails;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Sendings sendings;
  @Inject Reminders reminders;
  @Inject EntryMoves moves;

  private Both both;
  private Person staff;
  private String session;

  /** To an Old Practice that its Patient only wrote, and to one of the Directory. */
  private String typed;

  private String listed;
  private UUID entry;
  private String address;
  private String pack;

  @BeforeEach
  void somebodySigned() {
    helper.startEmpty();
    both = practices.add();
    practices.checkCompletely(both.one(), "0255501199");
    practices.checkCompletely(both.other(), "0255501188");
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    entry = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
          needs_approval)
        VALUES ('%s', 'Kingfisher Medical', 'Dubbo', 'NSW', '0255507701',
          'https://listing.example/x', false)\
        """
            .formatted(entry));
    address = practices.confirmAddress(both.one(), entry);
    var visitor =
        PageVisitor.of(both.one(), practices, helper)
            .with(
                "oldPractices",
                List.of(
                    PageVisitor.typed("Brindlewick Rooms", "Parkes"),
                    PageVisitor.listed("Kingfisher Medical", "Dubbo")));
    visitor.confirm(emails);
    visitor.sign().then().statusCode(204);
    emails.sendDue();
    SentEmails.clear();
    typed = requestWhere("typed_id IS NOT NULL");
    listed = requestWhere("entry_id = '%s'".formatted(entry));
    pack = one("SELECT pack_id FROM transfers.request WHERE id = '%s'".formatted(typed));
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String requestWhere(String what) {
    return one("SELECT id FROM transfers.request WHERE status = 'NEW_FROM_WEBSITE' AND " + what);
  }

  private String path(String what) {
    return "/api/staff/practices/%s/%s".formatted(both.one().id(), what);
  }

  private Response post(String what, Object body) {
    return postIn(session, path(what), body);
  }

  private JsonPath open(String request) {
    var answer =
        post(
            "requests/%s/open".formatted(request),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** Everything about both Requests, and every link. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT r::text FROM transfers.request r WHERE pack_id = '%s'
        UNION ALL SELECT g::text FROM core.access_grant g
        UNION ALL SELECT d::text FROM transfers.request_sending d
        UNION ALL SELECT p::text FROM transfers.request_reminder p ORDER BY 1\
        """
            .formatted(pack));
  }

  private void assertNobodyGotAnything() {
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  // SEND_TRIED

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void nobodyOfThePracticeCanSendIt(boolean isTyped) {
    var request = isTyped ? typed : listed;
    putTheRestInOrder();
    var version =
        Integer.parseInt(
            one(
                "SELECT sending_version FROM transfers.request WHERE id = '%s'"
                    .formatted(request)));
    var me = staff.email();
    var before = everything();
    var presses = new LinkedHashMap<String, Map<String, Object>>();
    var sending =
        Map.<String, Object>of(
            "pressedBy", me, "address", address, "urgent", false, "version", version);
    presses.put("send", sending);
    presses.put("send-again", sending);
    presses.put("undo", Map.of("pressedBy", me, "version", version));
    presses.put("resume", Map.of("pressedBy", me, "answer", UUID.randomUUID()));
    presses.put("pause", Map.of("pressedBy", me, "until", "9/1/2027", "shownUntil", "2027-01-08"));
    presses.put("extend", Map.of("pressedBy", me, "shownUntil", "2027-01-08"));
    presses.put("unlock", Map.of("pressedBy", me));
    presses.forEach((what, body) -> {
      var answer = post("requests/%s/%s".formatted(request, what), body);
      assertThat(answer.statusCode()).as(what + " " + answer.asString()).isBetween(400, 499);
      assertThat(everything()).as(what).isEqualTo(before);
    });
    for (var what : List.of("send", "send-again")) {
      post("requests/%s/%s".formatted(request, what), sending)
          .then()
          .statusCode(409)
          .body("code", equalTo("request-not-ready"));
    }
    clock.forward(Duration.ofMinutes(5));
    sendings.runDue();
    assertThat(everything()).isEqualTo(before);
    assertNobodyGotAnything();
    // And nothing to send is shown.
    assertThat(open(request).getString("sending")).isNull();
  }

  /**
   * All that a Request needs before it can be sent, so that only its status stands in the way: the
   * check of the Patient, and the entry that the form names. Its address is confirmed already.
   */
  private void putTheRestInOrder() {
    practices.checkPatient(both.one(), UUID.fromString(pack));
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
          VALUES ('%s', '%s', '%s') ON CONFLICT DO NOTHING;
        SET session_replication_role = DEFAULT\
        """
            .formatted(pack, entry, both.one().id()));
  }

  private static final String SEND_NOW =
      """
      SET session_replication_role = replica;
      UPDATE transfers.request SET sending_at = '%1$s', sending_by = '%2$s',
        sending_to = '%3$s', sending_next = '%1$s' WHERE id = '%4$s';
      SET session_replication_role = DEFAULT\
      """;

  /** As if somebody had pressed "Send" after all: the database refuses it, and so does the job. */
  @Test
  void theJobRefusesOneThatIsAboutToLeave() {
    putTheRestInOrder();
    var send = SEND_NOW.formatted(clock.instant(), staff.id(), address, listed);
    var name = "request_sending_only_ready_check";
    assertThatThrownBy(() -> helper.asAdministrator("BEGIN; " + send + "; COMMIT"))
        .hasStackTraceContaining(name);
    helper.asAdministrator("ROLLBACK");
    helper.asAdministrator("SET session_replication_role = DEFAULT");
    var rule =
        one(
            "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = '%s'"
                .formatted(name));
    helper.asAdministrator("ALTER TABLE transfers.request DROP CONSTRAINT " + name);
    try {
      helper.asAdministrator(send);
      assertThat(one("SELECT count(*) FROM transfers.request WHERE sending_at IS NOT NULL"))
          .isEqualTo("1");
      clock.forward(Duration.ofMinutes(5));
      sendings.runDue();
      assertThat(statusOf(listed)).isEqualTo("NEW_FROM_WEBSITE");
      assertThat(
              one(
                  "SELECT count(*) FROM core.access_grant WHERE subject_id = '%s'"
                      .formatted(listed)))
          .isEqualTo("0");
      assertNobodyGotAnything();
    } finally {
      helper.asAdministrator(
          """
          SET session_replication_role = replica;
          UPDATE transfers.request SET sending_at = NULL, sending_by = NULL, sending_to = NULL,
            sending_next = NULL WHERE id = '%s';
          SET session_replication_role = DEFAULT\
          """
              .formatted(listed));
      helper.asAdministrator(
          "ALTER TABLE transfers.request ADD CONSTRAINT %s %s".formatted(name, rule));
    }
  }

  /**
   * Only with its SigningPack: nothing deletes one that was signed, and when something does, what
   * the Patient wrote goes too.
   */
  @Test
  void whatThePatientWroteGoesWithItsForm() {
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        DELETE FROM transfers.request WHERE pack_id = '%1$s';
        SET session_replication_role = DEFAULT;
        DELETE FROM transfers.signed_recipient WHERE pack_id = '%1$s';
        DELETE FROM transfers.signed_form WHERE pack_id = '%1$s';
        DELETE FROM transfers.signing_pack WHERE id = '%1$s'\
        """
            .formatted(pack));
    assertThat(
            one(
                "SELECT count(*) FROM transfers.typed_recipient WHERE pack_id = '%s'"
                    .formatted(pack)))
        .isEqualTo("0");
  }

  /** Weeks go by. */
  @Test
  void noJobSendsIt() {
    helper.asAdministrator("DELETE FROM core.email");
    for (var days : List.of(1, 7, 14, 30)) {
      clock.forward(Duration.ofDays(days));
      sendings.runDue();
      reminders.runDue();
      moves.runDue();
    }
    assertThat(
            helper.asAdministrator(
                "SELECT status FROM transfers.request WHERE pack_id = '%s'".formatted(pack)))
        .containsExactly("NEW_FROM_WEBSITE", "NEW_FROM_WEBSITE");
    assertThat(
            one(
                "SELECT count(*) FROM core.access_grant WHERE subject_id IN ('%s', '%s')"
                    .formatted(typed, listed)))
        .isEqualTo("0");
    assertNobodyGotAnything();
  }

  @Test
  void theLifecycleSendsNeither() {
    for (var to : List.of(Status.SENT, Status.OPENED, Status.RECEIVED)) {
      assertThatThrownBy(() -> move(listed, to)).isInstanceOf(StatusRefusedException.class);
    }
    for (var to : List.of(Status.OPENED, Status.RECEIVED)) {
      assertThatThrownBy(() -> move(typed, to)).isInstanceOf(StatusRefusedException.class);
    }
    // There is nobody to send it to, and that is asked for first.
    assertThatThrownBy(() -> move(typed, Status.SENT)).isInstanceOf(NoSuchElementException.class);
    // What nobody of the Directory is meant by can't even become ready.
    assertThatThrownBy(() -> move(typed, Status.READY_TO_SEND)).hasStackTraceContaining("violates");
    assertThat(statusOf(typed)).isEqualTo("NEW_FROM_WEBSITE");
    assertNobodyGotAnything();
  }

  private void move(String request, Status to) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection, Actor.person(staff.id()), UUID.fromString(request), to, null);
          return null;
        });
  }

  private String statusOf(String request) {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(request));
  }

  /** Whoever writes it, and behind the back of every trigger. */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"NEW_FROM_WEBSITE", "COMPLETE", "CLOSED"},
      mode = EnumSource.Mode.EXCLUDE)
  void theDatabaseItselfRefusesOneWithoutAnEntry(Status status) {
    assertThatThrownBy(() ->
            helper.asAdministrator(
                """
                BEGIN; SET LOCAL session_replication_role = replica;
                UPDATE transfers.request SET status = '%s' WHERE id = '%s'; COMMIT\
                """
                    .formatted(status, typed)))
        .hasStackTraceContaining("request_recipient_check");
    helper.asAdministrator("ROLLBACK");
    assertThat(statusOf(typed)).isEqualTo("NEW_FROM_WEBSITE");
  }

  @Test
  void itGetsNoEntryBehindTheBackOfStaff() {
    assertThatThrownBy(() ->
            helper.asAdministrator(
                "UPDATE transfers.request SET entry_id = '%s' WHERE id = '%s'"
                    .formatted(entry, typed)))
        .hasStackTraceContaining("Only a decision about its entry moves a Request");
  }

  /** A merge of the entry of one leaves both as they were signed. */
  @Test
  void aMergeSendsNothingAndChangesNoTypedOne() {
    var stays = UUID.randomUUID();
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
          needs_approval)
        VALUES ('%1$s', 'Kingfisher Clinic', 'Dubbo', 'NSW', '0255507702',
          'https://listing.example/y', false);
        UPDATE transfers.directory_entry SET needs_approval = true, same_as = '%1$s'
          WHERE id = '%2$s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(stays, entry));
    moves.runDue();
    assertThat(statusOf(listed)).isEqualTo("NEW_FROM_WEBSITE");
    assertThat(open(typed).getString("oldPractice.name")).isEqualTo("Brindlewick Rooms");
    assertNobodyGotAnything();
  }

  // What Staff see

  @Test
  void staffSeeWhatThePatientWrote() {
    var opened = open(typed);
    assertThat(opened.getString("status")).isEqualTo("NEW_FROM_WEBSITE");
    assertThat(opened.getString("oldPractice.name")).isEqualTo("Brindlewick Rooms");
    assertThat(opened.getString("oldPractice.suburb")).isEqualTo("Parkes");
    assertThat(opened.getString("oldPractice.state")).isNull();
    assertThat(opened.getString("oldPractice.phone")).isNull();
    assertThat(opened.getString("oldPractice.listing")).isNull();
    assertThat(opened.getString("oldPractice.email")).isNull();
    assertThat(opened.getBoolean("canCheckPatient")).isFalse();
    assertThat(open(listed).getString("oldPractice.state")).isEqualTo("NSW");
    assertThat(open(listed).getBoolean("canCheckPatient")).isFalse();

    post("requests/list", Map.of("list", "OPEN"))
        .then()
        .statusCode(200)
        .body(
            "requests.find { it.id == '%s' }.oldPractice.name".formatted(typed),
            equalTo("Brindlewick Rooms"))
        .body("requests.find { it.id == '%s' }.oldPractice.state".formatted(typed), nullValue())
        .body(
            "requests.find { it.id == '%s' }.oldPractice.state".formatted(listed), equalTo("NSW"));
    getIn(session, path("requests/open"))
        .then()
        .statusCode(200)
        .body(
            "requests.find { it.id == '%s' }.oldPractice.name".formatted(typed),
            equalTo("Brindlewick Rooms"))
        // Another form can have the same ID for another one.
        .body("requests.find { it.id == '%s' }.oldPractice.typedIn".formatted(typed), equalTo(pack))
        .body("requests.find { it.id == '%s' }.oldPractice.typedIn".formatted(listed), nullValue());
    post("signing-packs/%s/signed-form/open".formatted(pack), Map.of("openedBy", staff.email()))
        .then()
        .statusCode(200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Brindlewick", "brindlewick rooms", "Quillfeather"})
  void staffFindIt(String text) {
    var body = Map.of("text", text, "statuses", List.of());
    post("requests/search", body).then().statusCode(200).body("found.request.id", hasItem(typed));
    // Nobody else does.
    var other = practices.sessionOf(practices.person(both.other(), "STAFF"));
    postIn(other, "/api/staff/practices/%s/requests/search".formatted(both.other().id()), body)
        .then()
        .statusCode(200)
        .body("found", hasSize(0));
  }

  /** What a stranger wrote is shown to no other practice, and in no Directory. */
  @Test
  void aTypedOldPracticeIsInNoDirectory() {
    for (var practice : List.of(both.one(), both.other())) {
      var answer =
          postIn(
              practices.sessionOf(practices.person(practice, "STAFF")),
              "/api/staff/practices/%s/directory/search".formatted(practice.id()),
              Map.of("text", "Brindlewick"));
      answer.then().statusCode(200);
      assertThat(answer.asString()).doesNotContain("Brindlewick Rooms");
    }
    assertThat(one("SELECT count(*) FROM transfers.directory_entry WHERE name LIKE 'Brindlewick%'"))
        .isEqualTo("0");
  }

  /** STAFF_LIMIT: so many forms from outside, and Staff can still prepare their own. */
  @Test
  void whatStrangersSignUsesUpNothingOfTheStaff() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('new-request.per-day', 100)");
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        WITH packs AS (
          INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
            someone_else_signs, form_id, prepared_at, signed_at, frozen_at, practice_id)
          SELECT gen_random_uuid(), patient_name, date_of_birth, patient_email, false,
            gen_random_uuid(), prepared_at, signed_at, frozen_at, practice_id
          FROM transfers.signing_pack, generate_series(1, 500) WHERE id = '%s'
          RETURNING id, practice_id, signed_at)
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        SELECT gen_random_uuid(), id, '%s', translate(to_char(row_number() OVER (), 'FM000"-"000'),
          '0123456789', 'CDFGHJKMNP'), 'NEW_FROM_WEBSITE', signed_at, signed_at, practice_id
        FROM packs;
        SET session_replication_role = DEFAULT\
        """
            .formatted(pack, entry));
    post(
            "signing-packs",
            Map.of(
                "form",
                UUID.randomUUID(),
                "typedBy",
                staff.email(),
                "details",
                Map.of(
                    "name",
                    "Omar Tamsinworth",
                    "dateOfBirth",
                    "23/4/1961",
                    "email",
                    "omar@patient.example",
                    "someoneElseSigns",
                    false),
                "oldPractices",
                List.of(entry),
                "shown",
                List.of()))
        .then()
        .statusCode(200);
  }

  // What the Patient hears of it

  private List<String> newsAbout(String request) {
    return helper.asAdministrator(
        """
        SELECT template || ' ' || recipient FROM core.email
        WHERE about_id = '%1$s' AND template LIKE 'PERSON\\_%%'
        UNION ALL SELECT about FROM transfers.patient_call WHERE request_id = '%1$s'
        UNION ALL SELECT type FROM core.history WHERE subject_id = '%1$s' AND type LIKE 'PERSON\\_%%'\
        """
            .formatted(request));
  }

  private void end(String request, String how) {
    var page = open(request);
    var body = new HashMap<String, Object>();
    body.put("pressedBy", staff.email());
    body.put("status", page.getString("status"));
    body.put("since", page.getString("since"));
    body.put("telling", page.getString("stop.telling"));
    if (how.equals("close")) {
      body.put("choice", "NOT_NEEDED");
    }
    post("requests/%s/%s".formatted(request, how), body).then().statusCode(204);
  }

  /**
   * Somebody put it in order, and Staff never sent it. So nobody hears of a problem with it, and
   * the page says so before the press. That somebody withdrew it is told like any other.
   */
  @ParameterizedTest
  @ValueSource(strings = {"close", "withdraw"})
  void whoeverSignedOnThePageHearsOnlyOfAWithdrawal(String how) {
    move(listed, Status.READY_TO_SEND);
    var before = open(listed);
    assertThat(before.getString("stop.onClosing.telling")).isEqualTo("NOBODY");
    assertThat(before.getString("stop.onWithdrawal.telling")).isEqualTo("EMAIL");
    end(listed, how);
    if (how.equals("close")) {
      assertThat(newsAbout(listed)).isEmpty();
    } else {
      assertThat(newsAbout(listed))
          .containsExactlyInAnyOrder("PERSON_WITHDRAWN " + PageVisitor.ADDRESS, "PERSON_EMAILED");
    }
  }

  /** Also when its time is over after somebody put it in order. */
  @Test
  void oneThatWasNeverSentInTimeIsNoProblemOfThePatient() {
    move(listed, Status.READY_TO_SEND);
    clock.forward(Duration.ofDays(200));
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    assertThat(
            one(
                "SELECT status || ' ' || closed_reason FROM transfers.request WHERE id = '%s'"
                    .formatted(listed)))
        .isEqualTo("CLOSED NOT_SENT_IN_TIME");
    assertThat(newsAbout(listed)).isEmpty();
  }
}
