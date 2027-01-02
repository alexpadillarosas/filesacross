package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Staff withdraw or close a Request (Stories 2.8 and 3.8, FR-10). Most of these weren't sent. */
@ServerTest
class StopRequestTest {

  private static final String NOTE = remember("The invented patient moved to Perth");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;

  private Both both;
  private Person staff;
  private String session;
  private String pack;

  /** Three Requests of one pack, to three Old Practices. */
  private String first;

  private String second;
  private String third;

  /** The form that the tablet has open, and its cookie. */
  private String form;

  private String visitor;

  @BeforeEach
  void threeRequestsAndAnOpenForm() {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    // Nobody must phone yet.
    helper.asAdministrator("TRUNCATE transfers.patient_call");
    practices.check(both.one(), "0255501199");
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    pack = both.one().signingPack().toString();
    first = both.one().request().toString();
    second = another(both.other().directoryEntry().toString(), "QQQ-QQQ");
    third =
        another(
            helper
                .asAdministrator(
                    """
                    INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
                      needs_approval)
                    VALUES (gen_random_uuid(), 'Harbour Rooms', 'Nowra', 'NSW', '0255501234',
                      'https://listing.example/a', false) RETURNING id\
                    """)
                .getFirst(),
            "QQQ-RRR");
    visitor = practices.openForm(both.one());
    form = both.one().openForm().toString();
    helper.asAdministrator("TRUNCATE core.history");
  }

  private String another(String entry, String reference) {
    return helper
        .asAdministrator(
            """
            INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, practice_id)
            SELECT gen_random_uuid(), pack_id, '%s', '%s', status, status_since, created_at,
              practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
            """
                .formatted(entry, reference, first))
        .getFirst();
  }

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  private String path(String request, String what) {
    return "/api/staff/practices/%s/requests/%s/%s".formatted(both.one().id(), request, what);
  }

  private Response withdraw(String request, String status) {
    return postIn(
        session,
        path(request, "withdraw"),
        Map.of(
            "status",
            status,
            "since",
            helper.sinceOf(request),
            "telling",
            "NOBODY",
            "pressedBy",
            staff.email()));
  }

  private Response close(String request, String status, String choice, String note) {
    return postIn(session, path(request, "close"), closing(request, staff, status, choice, note));
  }

  private Map<String, Object> closing(
      String request, Person who, String status, String choice, String note) {
    var body = new HashMap<String, Object>();
    body.put("status", status);
    body.put("since", helper.sinceOf(request));
    body.put("telling", "NOBODY");
    body.put("pressedBy", who.email());
    body.put("choice", choice);
    body.put("note", note);
    return body;
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain(NOTE);
  }

  private JsonPath open(String request) {
    var answer =
        postIn(
            session,
            path(request, "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private String stateOf(String request) {
    return helper
        .asAdministrator(
            """
            SELECT concat_ws(' ', status, closed_reason, closed_choice, closed_note)
            FROM transfers.request WHERE id = '%s'\
            """
                .formatted(request))
        .getFirst();
  }

  private String momentOf(String request, String column) {
    return helper
        .asAdministrator(
            "SELECT coalesce(%s::text, 'none') FROM transfers.request WHERE id = '%s'"
                .formatted(column, request))
        .getFirst();
  }

  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, actor_id, subject_id, details) FROM core.history
        ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private String entry(String request, String details) {
    return "REQUEST_STATUS_CHANGED PERSON %s %s %s".formatted(staff.id(), request, details);
  }

  /** The Patient hears of the end (Story 5.9). */
  private static String emailed(String request, String message) {
    return "PERSON_EMAILED JOB %s {\"CHOICE\": \"%s\", \"SIGNER\": \"PATIENT\"}"
        .formatted(request, message);
  }

  /** Everything that a refusal could change. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.signing_pack t
        UNION ALL SELECT t::text FROM core.access_grant t ORDER BY 1\
        """);
  }

  private void signThePack() {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          for (var request : List.of(first, second, third)) {
            lifecycle.change(
                connection, Actor.VISITOR, UUID.fromString(request), Status.READY_TO_SEND, null);
          }
          return null;
        });
    helper.asAdministrator("TRUNCATE core.history");
  }

  private Response look() {
    return Sites.on(VISITOR_HOST)
        .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
        .get("/api/visitor/forms/" + form);
  }

  private String stage() {
    return getIn(
            session,
            "/api/staff/practices/%s/signing-packs/%s/form".formatted(both.one().id(), pack))
        .jsonPath()
        .getString("stage");
  }

  /** WITHDRAW, before the signature. Nobody can open it again, and it goes after 30 days. */
  @Test
  void aWithdrawnRequestNeverOpensAgain() {
    withdraw(first, "WAITING_FOR_SIGNATURE").then().statusCode(204);

    assertThat(stateOf(first)).isEqualTo("CLOSED WITHDRAWN");
    assertThat(momentOf(first, "status_since")).isEqualTo("2026-12-24 01:00:00+00");
    assertThat(momentOf(first, "delete_at")).isEqualTo("2027-01-23 01:00:00+00");
    assertThat(momentOf(first, "sign_by")).isEqualTo("none");
    assertThat(entries())
        .containsExactly(
            entry(
                first,
                "{\"REASON\": \"WITHDRAWN\","
                    + " \"STATUS\": {\"NEW\": \"CLOSED\", \"OLD\": \"WAITING_FOR_SIGNATURE\"}}"),
            emailed(first, "WITHDRAWN"));
    for (var to : List.of(Status.WAITING_FOR_SIGNATURE, Status.READY_TO_SEND)) {
      assertNeverOpensAgain(first, to);
    }
    var page = open(first);
    assertThat(page.getString("closedReason")).isEqualTo("WITHDRAWN");
    assertThat(page.getString("closedChoice")).isNull();
    assertThat(page.getString("stop")).isNull();
  }

  private void assertNeverOpensAgain(String request, Status to) {
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.of(both.one().id()),
                connection -> {
                  lifecycle.change(
                      connection, Actor.person(staff.id()), UUID.fromString(request), to, null);
                  return null;
                }))
        .isInstanceOf(StatusRefusedException.class);
  }

  /** WITHDRAW, after the signature. What was signed is kept, so no day for its deletion is set. */
  @Test
  void aSignedRequestIsWithdrawnButNotDeleted() {
    signThePack();
    withdraw(first, "READY_TO_SEND").then().statusCode(204);

    assertThat(stateOf(first)).isEqualTo("CLOSED WITHDRAWN");
    assertThat(momentOf(first, "delete_at")).isEqualTo("none");
    assertThat(stateOf(second)).isEqualTo("READY_TO_SEND");
    assertNeverOpensAgain(first, Status.READY_TO_SEND);
  }

  /** CLOSE, with each reason of the list. */
  @ParameterizedTest
  @ValueSource(
      strings = {"NOT_NEEDED", "ENTERED_TWICE", "WRONG_DETAILS", "NOT_REACHED", "NOT_BELIEVED"})
  void aRequestIsClosedForAReasonOfTheList(String choice) {
    // Words that belong to no other reason are written nowhere.
    close(first, "WAITING_FOR_SIGNATURE", choice, NOTE).then().statusCode(204);

    assertThat(stateOf(first)).isEqualTo("CLOSED CLOSED_BY_STAFF " + choice);
    assertThat(momentOf(first, "delete_at")).isEqualTo("2027-01-23 01:00:00+00");
    var closed =
        entry(
            first,
            ("{\"CHOICE\": \"%s\", \"REASON\": \"CLOSED_BY_STAFF\","
                    + " \"STATUS\": {\"NEW\": \"CLOSED\", \"OLD\": \"WAITING_FOR_SIGNATURE\"}}")
                .formatted(choice));
    if (choice.equals("NOT_BELIEVED")) {
      // The Patient had been checked, and that doesn't count any more.
      assertThat(entries())
          .hasSize(3)
          .contains(closed, emailed(first, "PROBLEM"))
          .anyMatch(entry -> entry.startsWith("PRIVATE_PERSON_NOT_BELIEVED PERSON "));
    } else {
      assertThat(entries()).containsExactly(closed, emailed(first, "PROBLEM"));
    }
    var page = open(first);
    assertThat(page.getString("closedReason")).isEqualTo("CLOSED_BY_STAFF");
    assertThat(page.getString("closedChoice")).isEqualTo(choice);
    assertThat(page.getString("closedNote")).isNull();
    assertThat(page.getString("history.find { it.choice != null }.choice")).isEqualTo(choice);
    // The lifecycle can open it again. The button comes with Story 5.4.
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection,
              Actor.person(staff.id()),
              UUID.fromString(first),
              Status.WAITING_FOR_SIGNATURE,
              null);
          return null;
        });
    assertThat(stateOf(first)).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(momentOf(first, "delete_at")).isEqualTo("none");
    assertThat(momentOf(first, "sign_by")).isEqualTo("2027-01-07 01:00:00+00");
  }

  /** The words for "other" stand only on the Request: in no other column, and in no answer. */
  @Test
  void theWordsForAnotherReasonStandOnlyOnTheRequest() {
    close(first, "WAITING_FOR_SIGNATURE", "OTHER", "  " + NOTE + " ").then().statusCode(204);

    assertThat(stateOf(first)).isEqualTo("CLOSED CLOSED_BY_STAFF OTHER " + NOTE);
    assertThat(placesOf(NOTE)).containsExactly("transfers.request.closed_note");
    var page = open(first);
    assertThat(page.getString("closedNote")).isEqualTo(NOTE);
    assertThat(page.getString("history.find { it.choice != null }.choice")).isEqualTo("OTHER");
    assertThat(page.prettify().split(NOTE, -1)).hasSize(2);
    var history =
        postIn(
            session,
            path(first, "history"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email(), "before", first));
    assertThat(history.asString()).doesNotContain(NOTE);
    assertThat(
            postIn(
                    session,
                    "/api/staff/practices/%s/requests/list".formatted(both.one().id()),
                    Map.of("list", "FINISHED"))
                .asString())
        .contains(first)
        .doesNotContain(NOTE);
  }

  /** Each column of each table of the database that holds the words. */
  private List<String> placesOf(String words) {
    var places = new ArrayList<String>();
    for (var column :
        helper.asAdministrator(
            """
            SELECT format('%I.%I %I', nspname, relname, attname) FROM pg_attribute a
              JOIN pg_class c ON c.oid = attrelid JOIN pg_namespace n ON n.oid = relnamespace
            WHERE relkind = 'r' AND attnum > 0 AND NOT attisdropped AND nspname !~ '^pg_'
              AND nspname <> 'information_schema' ORDER BY 1\
            """)) {
      var parts = column.split(" ");
      if (helper
          .asAdministrator(
              "SELECT EXISTS (SELECT FROM %s WHERE strpos(%s::text, '%s') > 0)"
                  .formatted(parts[0], parts[1], words))
          .equals(List.of("t"))) {
        places.add(parts[0] + "." + parts[1]);
      }
    }
    return places;
  }

  /** Every wrong reason is refused, and what was typed is written nowhere. */
  @ParameterizedTest
  @CsvSource({
    ", , CHOICE_MISSING",
    "OTHER, , NOTE_MISSING",
    "OTHER, '  ', NOTE_MISSING",
    // Signs that nobody sees.
    "OTHER, '\u200B\u2060', NOTE_MISSING",
    "OTHER, LONG, NOTE_TOO_LONG"
  })
  void aWrongReasonChangesNothing(String choice, String note, String why) {
    var before = everything();
    var typed = "LONG".equals(note) ? NOTE.repeat(6) : note;
    var answer = close(first, "WAITING_FOR_SIGNATURE", choice, typed);
    assertRefused(answer, 422, "closing-wrong");
    answer.then().body("why", equalTo(why));
    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void theLongestWordsAreKept() {
    var longest = remember("\uD83D\uDE42".repeat(100) + "b".repeat(100));
    close(first, "WAITING_FOR_SIGNATURE", "OTHER", longest).then().statusCode(204);
    assertThat(stateOf(first)).endsWith(" OTHER " + longest);
    close(second, "WAITING_FOR_SIGNATURE", "OTHER", longest + "b").then().statusCode(422);
  }

  @ParameterizedTest
  @ValueSource(strings = {"withdraw", "close"})
  void aBodyThatMissesSomethingIsRefused(String what) {
    var before = everything();
    var whole =
        Map.of(
            "status",
            "WAITING_FOR_SIGNATURE",
            "since",
            helper.sinceOf(first),
            "telling",
            "NOBODY",
            "pressedBy",
            staff.email());
    for (var missing : whole.keySet()) {
      var body = new HashMap<>(whole);
      body.remove(missing);
      postIn(session, path(first, what), body).then().statusCode(400);
    }
    postIn(
            session,
            path(first, what),
            Map.of(
                "pressedBy",
                staff.email(),
                "status",
                "OPENED",
                "since",
                helper.sinceOf(first),
                "telling",
                "NOBODY",
                "choice",
                "BECAUSE"))
        .then()
        .statusCode(what.equals("close") ? 400 : 409);
    assertThat(everything()).isEqualTo(before);
  }

  /** ASKED: what the question needs, for one that waits and for one that was signed. */
  @Test
  void thePageKnowsWhatStoppingDoes() {
    var waiting = open(first);
    assertThat(waiting.getInt("stop.others")).isEqualTo(2);
    assertThat(waiting.getInt("stop.keptDays")).isEqualTo(30);
    helper.asAdministrator("INSERT INTO core.setting VALUES ('request.unsigned-kept', 45)");
    assertThat(open(first).getInt("stop.keptDays")).isEqualTo(45);

    signThePack();
    withdraw(third, "READY_TO_SEND").then().statusCode(204);
    var signed = open(first);
    assertThat(signed.getInt("stop.others")).isEqualTo(1);
  }

  /** PRESSED_TWICE: the answer was lost, so the same button is pressed again. */
  @Test
  void theSameAgainIsDoneAndChangesNothing() {
    withdraw(first, "WAITING_FOR_SIGNATURE").then().statusCode(204);
    close(second, "WAITING_FOR_SIGNATURE", "OTHER", NOTE).then().statusCode(204);
    var before = everything();

    withdraw(first, "WAITING_FOR_SIGNATURE").then().statusCode(204);
    close(second, "WAITING_FOR_SIGNATURE", "OTHER", NOTE).then().statusCode(204);
    assertRefused(withdraw(second, "WAITING_FOR_SIGNATURE"), 409, "request-ended");
    assertRefused(close(first, "WAITING_FOR_SIGNATURE", "NOT_NEEDED", null), 409, "request-ended");
    assertRefused(
        close(second, "WAITING_FOR_SIGNATURE", "OTHER", "Something else"), 409, "request-ended");
    assertThat(everything()).isEqualTo(before);
  }

  /** PRESSED_TWICE, by two people at the same moment. */
  @Test
  void twoPeopleAtOnceEndItOnce() throws Exception {
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    var other = practices.sessionOf(admin);
    Callable<Response> withdrawn = () -> withdraw(first, "WAITING_FOR_SIGNATURE");
    Callable<Response> closed =
        () ->
            postIn(
                other,
                path(first, "close"),
                closing(first, admin, "WAITING_FOR_SIGNATURE", "NOT_NEEDED", null));
    var lock = "SELECT 1 FROM core.practice FOR UPDATE";
    var answers = helper.whileLocked(lock, withdrawn, closed);
    var codes = List.of(answers.get(0).get().statusCode(), answers.get(1).get().statusCode());
    assertThat(codes).containsExactlyInAnyOrder(204, 409);
    assertThat(stateOf(first))
        .isEqualTo(codes.get(0) == 204 ? "CLOSED WITHDRAWN" : "CLOSED CLOSED_BY_STAFF NOT_NEEDED");
    assertThat(entries())
        .hasSize(2)
        .contains(emailed(first, codes.get(0) == 204 ? "WITHDRAWN" : "PROBLEM"));

    // Both want the same.
    var same =
        helper.whileLocked(
            lock,
            () -> withdraw(second, "WAITING_FOR_SIGNATURE"),
            () ->
                postIn(
                    other,
                    path(second, "withdraw"),
                    Map.of(
                        "status",
                        "WAITING_FOR_SIGNATURE",
                        "since",
                        helper.sinceOf(second),
                        "telling",
                        "NOBODY",
                        "pressedBy",
                        admin.email())));
    for (var answer : same) {
      assertThat(answer.get().statusCode()).isEqualTo(204);
    }
    // Each of the two Requests ended once, and the Patient hears of each once.
    assertThat(entries()).hasSize(4);
    assertThat(entries()).filteredOn(one -> one.startsWith("REQUEST_STATUS_CHANGED")).hasSize(2);
  }

  /** The page showed that it waits, and then it was signed. Whoever pressed must know that. */
  @Test
  void whatChangedMeanwhileIsNotEnded() {
    signThePack();
    var before = everything();
    assertRefused(withdraw(first, "WAITING_FOR_SIGNATURE"), 409, "request-changed");
    assertRefused(
        close(first, "WAITING_FOR_SIGNATURE", "NOT_NEEDED", null), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
  }

  /**
   * The table of Story 3.8: what can be withdrawn, what can only be closed, and what each refusal
   * says. One that was sent, with everything that ends with it, is in WithdrawSentRequestTest.
   */
  @ParameterizedTest
  @EnumSource(Status.class)
  void theStatusSaysWhatCanEnd(Status status) {
    for (var kind : List.of("withdraw", "close")) {
      isNow(first, status);
      var page = open(first);
      var before = everything();
      var answer =
          kind.equals("withdraw")
              ? withdraw(first, status.name())
              : close(first, status.name(), "NOT_NEEDED", null);
      var refusal =
          switch (status) {
            case WAITING_FOR_SIGNATURE,
                READY_TO_SEND,
                SENT,
                OPENED,
                CANNOT_UPLOAD,
                REFUSED,
                BEING_CHECKED ->
                null;
            case NOT_COLLECTED -> kind.equals("withdraw") ? "request-changed" : null;
            case NEW_FROM_WEBSITE -> "request-changed";
            case RECEIVED -> "request-received";
            case COMPLETE, CLOSED -> "request-ended";
          };
      if (refusal == null) {
        answer.then().statusCode(204);
        assertThat(stateOf(first))
            .isEqualTo(
                kind.equals("withdraw") ? "CLOSED WITHDRAWN" : "CLOSED CLOSED_BY_STAFF NOT_NEEDED");
        assertThat(page.getBoolean("stop.canWithdraw")).isEqualTo(status != Status.NOT_COLLECTED);
        // No email of it has left, so nobody else knows of it.
        assertThat(page.getString("stop.telling")).isEqualTo("NOBODY");
        assertThat(open(first).getString("told")).isNull();
      } else {
        assertRefused(answer, 409, refusal);
        assertThat(everything()).isEqualTo(before);
        assertThat(page.getString("stop") == null).isEqualTo(status != Status.NOT_COLLECTED);
      }
    }
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.email WHERE template = 'REQUEST_ENDED'"))
        .containsExactly("0");
  }

  /** The rows of the status table aren't what this is about. */
  private void isNow(String request, Status status) {
    helper.asAdministrator(
        "ALTER TABLE transfers.request DISABLE TRIGGER check_status,"
            + " DISABLE TRIGGER check_signed_request");
    try {
      helper.asAdministrator(
          """
          UPDATE transfers.request SET status = '%s', closed_reason = %s, closed_choice = NULL,
            closed_note = NULL, delete_at = NULL, sent_to = 'a@old.example', sent_mark = gen_random_uuid() WHERE id = '%s'\
          """
              .formatted(status, status == Status.CLOSED ? "'NOT_SIGNED'" : "NULL", request));
    } finally {
      helper.asAdministrator(
          "ALTER TABLE transfers.request ENABLE TRIGGER check_status,"
              + " ENABLE TRIGGER check_signed_request");
    }
  }

  /**
   * What the page showed and what it is now, both after sending: the question is the same, so it
   * goes on. Only files that arrived are news for whoever closes it. And a page that showed Refused
   * said that the link has stopped, which isn't so once it was sent again.
   */
  @ParameterizedTest
  @CsvSource({
    "SENT, OPENED, true, true",
    "SENT, REFUSED, true, true",
    "OPENED, CANNOT_UPLOAD, true, true",
    "REFUSED, REFUSED, true, true",
    "REFUSED, SENT, false, false",
    "OPENED, BEING_CHECKED, true, false",
    "BEING_CHECKED, OPENED, true, true",
    "BEING_CHECKED, BEING_CHECKED, true, true",
    "READY_TO_SEND, SENT, false, false",
    "READY_TO_SEND, OPENED, false, false",
    "SENT, READY_TO_SEND, false, false",
    "WAITING_FOR_SIGNATURE, READY_TO_SEND, false, false"
  })
  void anOlderPageEndsItOnlyWhenItSaidTheSame(
      Status shown, Status now, boolean isWithdrawn, boolean isClosed) {
    for (var kind : List.of("withdraw", "close")) {
      isNow(first, now);
      var before = everything();
      var answer =
          kind.equals("withdraw")
              ? withdraw(first, shown.name())
              : close(first, shown.name(), "NOT_NEEDED", null);
      if (kind.equals("withdraw") ? isWithdrawn : isClosed) {
        answer.then().statusCode(204);
      } else {
        assertRefused(answer, 409, "request-changed");
        assertThat(everything()).isEqualTo(before);
      }
    }
  }

  /** ONE_OF_THREE: the form stays open, with the two that are left, and can be signed. */
  @Test
  void theOthersOfThePackGoOn() {
    withdraw(first, "WAITING_FOR_SIGNATURE").then().statusCode(204);

    assertThat(List.of(stateOf(second), stateOf(third)))
        .containsExactly("WAITING_FOR_SIGNATURE", "WAITING_FOR_SIGNATURE");
    assertThat(stage()).isEqualTo("READING");
    var says = look();
    says.then().statusCode(200).body("says.oldPractices", org.hamcrest.Matchers.hasSize(2));
    assertThat(sign(says.jsonPath()).statusCode()).isEqualTo(204);
    assertThat(stateOf(first)).isEqualTo("CLOSED WITHDRAWN");
    assertThat(List.of(stateOf(second), stateOf(third)))
        .containsExactly("READY_TO_SEND", "READY_TO_SEND");
    // The clock of the others began with the signature, by the clock on the wall.
    assertThat(momentOf(second, "send_by")).isEqualTo("2027-06-24 02:00:00+00");
    assertThat(momentOf(second, "sign_by")).isEqualTo("none");
  }

  private Response sign(JsonPath says) {
    return Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
        .contentType("application/json")
        .body(
            Map.of(
                "fingerprint",
                says.getString("says.fingerprint"),
                "confirmed",
                true,
                "method",
                "DRAWN",
                "strokes",
                List.of(List.of(100, 200, 400, 100, 700, 300))))
        .post("/api/visitor/forms/" + form + "/sign");
  }

  /** The new one comes before the old one ends, so there is always something left to sign. */
  @Test
  void theFormStaysOpenWhenStaffReplaceTheOnlyOldPractice() {
    withdraw(second, "WAITING_FOR_SIGNATURE").then().statusCode(204);
    withdraw(third, "WAITING_FOR_SIGNATURE").then().statusCode(204);
    var next =
        helper
            .asAdministrator(
                """
                INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
                  needs_approval)
                VALUES (gen_random_uuid(), 'Lagoon Rooms', 'Nowra', 'NSW', '0255501235',
                  'https://listing.example/b', false) RETURNING id\
                """)
            .getFirst();
    saveForm(List.of(next));

    assertThat(stateOf(first)).isEqualTo("CLOSED CLOSED_BY_STAFF");
    assertThat(newsAbout(first)).isEmpty();
    assertThat(stage()).isEqualTo("READING");
    var says = look();
    says.then().statusCode(200);
    assertThat(says.jsonPath().getList("says.oldPractices"))
        .singleElement()
        .asString()
        .contains("Lagoon Rooms");
    assertThat(sign(says.jsonPath()).statusCode()).isEqualTo(204);
  }

  /** Staff save the form with exactly these Old Practices, and change nothing else. */
  private void saveForm(List<String> entries) {
    var packs = "/api/staff/practices/%s/signing-packs/%s".formatted(both.one().id(), pack);
    var page = UUID.randomUUID();
    var shown =
        postIn(session, packs + "/open", Map.of("page", page, "openedBy", staff.email()))
            .jsonPath();
    var details = new HashMap<String, Object>();
    details.put("name", shown.getString("name"));
    var born = LocalDate.parse(shown.getString("dateOfBirth"));
    details.put(
        "dateOfBirth",
        "%d/%d/%d".formatted(born.getDayOfMonth(), born.getMonthValue(), born.getYear()));
    details.put("email", shown.getString("email"));
    details.put("someoneElseSigns", shown.getBoolean("someoneElseSigns"));
    postIn(
            session,
            packs,
            Map.of(
                "version",
                shown.getInt("version"),
                "typedBy",
                staff.email(),
                "page",
                page,
                "details",
                details,
                "oldPractices",
                entries,
                "shown",
                List.of()))
        .then()
        .statusCode(200);
  }

  /** What tells the Patient of it: an email, a call, or an entry about one. */
  private List<String> newsAbout(String request) {
    return helper.asAdministrator(
        """
        SELECT template FROM core.email WHERE about_id = '%1$s' AND template LIKE 'PERSON\\_%%'
        UNION ALL SELECT about FROM transfers.patient_call WHERE request_id = '%1$s'
        UNION ALL SELECT type FROM core.history WHERE subject_id = '%1$s' AND type LIKE 'PERSON\\_%%'\
        """
            .formatted(request));
  }

  /**
   * Staff took them off a form that nobody has signed, so there is no news of any Request. Only who
   * ends one on its own page tells the Patient.
   */
  @ParameterizedTest
  @CsvSource({"ONE_OFF", "ONE_SWAPPED", "ALL_SWAPPED"})
  void takingAnOldPracticeOffTheFormIsNoNews(String what) {
    var entries =
        helper.asAdministrator(
            """
            SELECT entry_id FROM transfers.request WHERE id IN ('%s', '%s', '%s')
            ORDER BY array_position(ARRAY['%1$s', '%2$s', '%3$s']::uuid[], id)\
            """
                .formatted(first, second, third));
    var next =
        helper
            .asAdministrator(
                """
                INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
                  needs_approval)
                VALUES (gen_random_uuid(), 'Lagoon Rooms', 'Nowra', 'NSW', '0255501235',
                  'https://listing.example/b', false) RETURNING id\
                """)
            .getFirst();
    saveForm(
        switch (what) {
          case "ONE_OFF" -> List.of(entries.get(1), entries.get(2));
          case "ONE_SWAPPED" -> List.of(next, entries.get(1), entries.get(2));
          default -> List.of(next);
        });
    var closed = what.equals("ALL_SWAPPED") ? List.of(first, second, third) : List.of(first);
    for (var request : closed) {
      assertThat(stateOf(request)).isEqualTo("CLOSED CLOSED_BY_STAFF");
      assertThat(newsAbout(request)).isEmpty();
    }
    if (closed.size() == 1) {
      close(second, "WAITING_FOR_SIGNATURE", "NOT_NEEDED", null).then().statusCode(204);
      assertThat(newsAbout(second)).hasSize(2).contains("PERSON_PROBLEM", "PERSON_EMAILED");
    }
  }

  /** LAST_ONE: on the tablet and on the phone. The page then says to speak to the staff. */
  @ParameterizedTest
  @ValueSource(strings = {"SIGN_ON_TABLET", "SIGN_ON_PHONE"})
  void theFormOfAPackWithNothingLeftCannotBeSigned(String purpose) {
    helper.asAdministrator("UPDATE core.access_grant SET purpose = '%s'".formatted(purpose));
    var says = look().jsonPath();
    withdraw(first, "WAITING_FOR_SIGNATURE").then().statusCode(204);
    close(second, "WAITING_FOR_SIGNATURE", "NOT_NEEDED", null).then().statusCode(204);
    look().then().statusCode(200);
    withdraw(third, "WAITING_FOR_SIGNATURE").then().statusCode(204);

    look().then().statusCode(401);
    assertThat(sign(says).statusCode()).isEqualTo(401);
    assertThat(
            helper.asAdministrator(
                "SELECT end_reason FROM core.access_grant WHERE id = '%s'".formatted(form)))
        .containsExactly("NOT_POSSIBLE");
    assertThat(helper.asAdministrator("SELECT count(*) FROM transfers.signed_form"))
        .containsExactly("0");
    // The last two: the form is over, and the Patient hears of the third one.
    assertThat(entries().get(entries().size() - 2))
        .startsWith("SIGNING_ENDED PERSON " + staff.id());
    assertThat(entries().getLast()).isEqualTo(emailed(third, "WITHDRAWN"));
  }

  /** LAST_ONE: a code that nobody scanned yet opens nothing either. */
  @Test
  void aCodeForAPackWithNothingLeftOpensNothing() {
    var code =
        postIn(
            session,
            "/api/staff/practices/%s/signing-packs/%s/form/code".formatted(both.one().id(), pack),
            Map.of("typedBy", staff.email(), "device", "TABLET"));
    code.then().statusCode(200);
    for (var request : List.of(first, second, third)) {
      withdraw(request, "WAITING_FOR_SIGNATURE").then().statusCode(204);
    }
    assertThat(
            helper.asAdministrator(
                "SELECT count(*) FROM core.access_grant WHERE ended_at IS NULL AND subject_id = '%s'"
                    .formatted(pack)))
        .containsExactly("0");
    // No new one is given.
    assertThat(
            postIn(
                    session,
                    "/api/staff/practices/%s/signing-packs/%s/form/code"
                        .formatted(both.one().id(), pack),
                    Map.of("typedBy", staff.email(), "device", "TABLET"))
                .statusCode())
        .isEqualTo(409);
  }

  /** Whoever waits for the practice signs or ends it, and never both. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theSignatureAndTheEndAtTheSameMoment(boolean signatureFirst) throws Exception {
    for (var request : List.of(second, third)) {
      withdraw(request, "WAITING_FOR_SIGNATURE").then().statusCode(204);
    }
    var says = look().jsonPath();
    Callable<Response> signs = () -> sign(says);
    Callable<Response> ends = () -> withdraw(first, "WAITING_FOR_SIGNATURE");
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            signatureFirst ? signs : ends,
            signatureFirst ? ends : signs);
    var signed = answers.get(signatureFirst ? 0 : 1).get().statusCode();
    var ended = answers.get(signatureFirst ? 1 : 0).get().statusCode();
    var isSigned = stateOf(first).equals("READY_TO_SEND");
    assertThat(signed).isEqualTo(isSigned ? 204 : 401);
    assertThat(ended).isEqualTo(isSigned ? 409 : 204);
    assertThat(stateOf(first)).isEqualTo(isSigned ? "READY_TO_SEND" : "CLOSED WITHDRAWN");
    assertThat(
            helper.asAdministrator(
                """
                SELECT (signed_at IS NOT NULL) || ' ' || (SELECT count(*) FROM transfers.signed_form)
                FROM transfers.signing_pack WHERE id = '%s'\
                """
                    .formatted(pack)))
        .containsExactly(isSigned ? "true 1" : "false 0");
  }

  /** An old page belongs to whoever opened it, and not to whoever signed in since. */
  @Test
  void whatSomebodyElsePressedDoesNothing() {
    var before = everything();
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    assertRefused(
        postIn(
            session,
            path(first, "withdraw"),
            Map.of(
                "status",
                "WAITING_FOR_SIGNATURE",
                "since",
                helper.sinceOf(first),
                "telling",
                "NOBODY",
                "pressedBy",
                admin.email())),
        404,
        "not-found");
    assertRefused(
        postIn(
            session,
            path(first, "close"),
            closing(first, admin, "WAITING_FOR_SIGNATURE", "NOT_NEEDED", null)),
        404,
        "not-found");
    assertThat(everything()).isEqualTo(before);
  }

  /** The answer is the same as for one that never was. */
  @Test
  void aRequestOfAnotherPracticeIsNotFound() {
    var before = everything();
    var theirs = both.other().request().toString();
    var none = UUID.randomUUID().toString();
    for (var request : List.of(theirs, none)) {
      assertRefused(withdraw(request, "WAITING_FOR_SIGNATURE"), 404, "not-found");
      assertRefused(close(request, "WAITING_FOR_SIGNATURE", "OTHER", NOTE), 404, "not-found");
      // Also when the reason is wrong.
      assertRefused(close(request, "WAITING_FOR_SIGNATURE", null, null), 404, "not-found");
    }
    assertThat(everything()).isEqualTo(before);
  }

  @Test
  void aSuspendedPracticeEndsNothing() {
    practices.suspend(both.one());
    var before = everything();
    assertRefused(withdraw(first, "WAITING_FOR_SIGNATURE"), 403, "practice-suspended");
    assertRefused(
        close(first, "WAITING_FOR_SIGNATURE", "NOT_NEEDED", null), 403, "practice-suspended");
    assertThat(everything()).isEqualTo(before);
  }

  /** With transfers off, what is there can still be ended. */
  @Test
  void withTransfersOffItStillEnds() {
    practices.switchOff(both.one());
    withdraw(first, "WAITING_FOR_SIGNATURE").then().statusCode(204);
    assertThat(open(first).getString("closedReason")).isEqualTo("WITHDRAWN");
  }

  /** The reasons that Staff see for one that they never chose. */
  @Test
  void otherReasonsHaveNoChoice() {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection,
              Actor.JOB,
              UUID.fromString(first),
              Status.CLOSED,
              ClosedReason.NOT_SIGNED);
          return null;
        });
    var page = open(first);
    assertThat(page.getString("closedReason")).isEqualTo("NOT_SIGNED");
    assertThat(page.getString("closedChoice")).isNull();
    assertThat(page.getString("history[0].actor")).isEqualTo("JOB");
    assertThat(page.getString("history[0].choice")).isNull();
    look().then().statusCode(200);
    assertThat(page.getString("stop")).isNull();
  }
}
