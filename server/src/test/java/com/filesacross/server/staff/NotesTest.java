package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.STAFF_HOST;
import static com.filesacross.server.testing.Sites.STAFF_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.outside.OutsideWork;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.OutsideFiles;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/** Notes on a Request (Story 5.5, FR-6). Who else never learns of one is in NotesArePrivateTest. */
@ServerTest
class NotesTest {

  private static final String TEXT = remember("Invented words: they called back on Tuesday.");

  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject OutsideWork outsideWork;

  private Both both;
  private Person staff;
  private Person admin;
  private String session;
  private String ofAdmin;
  private String request;

  @BeforeEach
  void aRequestWithoutNotes() {
    helper.startEmpty();
    both = practices.add();
    staff = practices.person(both.one(), "STAFF");
    admin = practices.person(both.one(), "PRACTICE_ADMIN");
    signInAgain();
    request = both.one().request().toString();
    helper.asAdministrator(
        "TRUNCATE core.history, core.outside_entry, transfers.request_note,"
            + " transfers.request_note_deletion");
    helper.asAdministrator("UPDATE core.outside_counter SET last_number = 0");
  }

  @AfterEach
  void runNormally() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
    clock.runNormally();
  }

  private void signInAgain() {
    session = practices.sessionOf(staff);
    ofAdmin = practices.sessionOf(admin);
  }

  private String path(String what) {
    return "/api/staff/practices/%s/requests/%s".formatted(both.one().id(), what);
  }

  private static Map<String, Object> note(Person person, String text, UUID press) {
    var note = new HashMap<String, Object>();
    note.put("pressedBy", person.email());
    note.put("text", text);
    note.put("press", press);
    return note;
  }

  private Response add(String text, UUID press) {
    return postIn(session, path(request + "/notes"), note(staff, text, press));
  }

  /** Gives its ID. */
  private String added(String text) {
    var press = UUID.randomUUID();
    add(text, press).then().statusCode(204);
    return one("SELECT id FROM transfers.request_note WHERE press = '%s'".formatted(press));
  }

  private Response delete(String note) {
    return postIn(
        ofAdmin,
        path("%s/notes/%s/delete".formatted(request, note)),
        Map.of("pressedBy", admin.email()));
  }

  private JsonPath page() {
    var answer =
        postIn(
            session,
            path(request + "/open"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private Response earlier(String before) {
    return postIn(
        session,
        path(request + "/notes/earlier"),
        Map.of("page", UUID.randomUUID(), "openedBy", staff.email(), "before", before));
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String nameOf(Person person) {
    return one("SELECT name FROM core.person WHERE id = '%s'".formatted(person.id()));
  }

  private List<String> stored() {
    return helper.asAdministrator(
        """
        SELECT n::text FROM transfers.request_note n
        UNION ALL SELECT d::text FROM transfers.request_note_deletion d
        UNION ALL SELECT h::text FROM core.history h
        UNION ALL SELECT o::text FROM core.outside_entry o ORDER BY 1\
        """);
  }

  /**
   * What waits for the log outside the database, as it is written there, and without its number.
   */
  private List<String> outside() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', kind, practice_id, subject_id, coalesce(mark::text, '-'), happened_at =
          '%s') FROM core.outside_entry ORDER BY number\
        """
            .formatted(clock.instant()));
  }

  private String entryOf(String note) {
    return "NOTE_DELETED %s %s - t".formatted(both.one().id(), note);
  }

  /** Without the rules for the next status, which are tested elsewhere. */
  private void change(String sql) {
    helper.asAdministrator(
        "SET session_replication_role = replica; %s; SET session_replication_role = DEFAULT"
            .formatted(sql));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain(TEXT);
  }

  // ADD

  @Test
  void aNoteHasItsAuthorAndTimeAndTheNewestIsFirst() {
    added("The first one");
    clock.forward(Duration.ofMinutes(3));
    postIn(
            ofAdmin,
            path(request + "/notes"),
            note(admin, "Of the Practice Admin", UUID.randomUUID()))
        .then()
        .statusCode(204);

    var page = page();
    assertThat(page.getList("notes.text"))
        .containsExactly("Of the Practice Admin", "The first one");
    assertThat(page.getList("notes.author")).containsExactly(nameOf(admin), nameOf(staff));
    assertThat(page.getList("notes.at"))
        .containsExactly(
            clock.instant().toString(), clock.instant().minus(Duration.ofMinutes(3)).toString());
    assertThat(page.getBoolean("moreNotes")).isFalse();
    assertThat(page.getMap("notes[0]")).containsOnlyKeys("id", "author", "text", "at");
    // The note says itself that it was added.
    assertThat(page.getList("history")).isEmpty();
    assertThat(helper.history()).isEmpty();
  }

  /** ADD: also when it is finished. Whether transfers are switched on doesn't matter. */
  @ParameterizedTest
  @EnumSource(Status.class)
  void theStatusDoesNotMatter(Status status) {
    change(
        "UPDATE transfers.request SET status = '%s', closed_reason = %s, sent_to = 'records@old.example', sent_mark = gen_random_uuid() WHERE id = '%s'"
            .formatted(status, status == Status.CLOSED ? "'WITHDRAWN'" : "NULL", request));
    practices.switchOff(both.one());
    var note = added(TEXT);
    assertThat(page().getList("notes.text")).containsExactly(TEXT);
    delete(note).then().statusCode(204);
    assertThat(page().getList("notes")).isEmpty();
  }

  @Test
  void theListsSayThatThereIsOneAndTheMarkFollows() {
    var marks = List.of(mark(), mark());
    assertThat(marks.getFirst()).isEqualTo(marks.getLast());
    assertThat(hasNotes()).isFalse();
    var first = added(TEXT);
    assertThat(hasNotes()).isTrue();
    var with = mark();
    assertThat(with).isNotEqualTo(marks.getFirst());
    // The list shows no number, so another one changes nothing there.
    var second = added("Another one");
    assertThat(mark()).isEqualTo(with);
    delete(first).then().statusCode(204);
    assertThat(mark()).isEqualTo(with);
    delete(second).then().statusCode(204);
    assertThat(hasNotes()).isFalse();
    assertThat(mark()).isEqualTo(marks.getFirst());

    added(TEXT);
    change("UPDATE transfers.request SET status = 'COMPLETE' WHERE id = '%s'".formatted(request));
    assertThat(list("FINISHED").getBoolean("requests[0].hasNotes")).isTrue();
  }

  private JsonPath list(String which) {
    var answer = postIn(session, path("list"), Map.of("list", which));
    answer.then().statusCode(200);
    assertThat(answer.asString()).doesNotContain(TEXT);
    return answer.jsonPath();
  }

  private boolean hasNotes() {
    return list("OPEN").getBoolean("requests[0].hasNotes");
  }

  private String mark() {
    return getIn(session, path("open/mark")).jsonPath().getString("mark");
  }

  // EMPTY_LONG

  @ParameterizedTest
  @ValueSource(strings = {"", "   ", " \n\t\r\n ", "\u200B\u00A0"})
  void nothingIsNoNote(String typed) {
    var answer = add(typed, UUID.randomUUID());
    assertRefused(answer, 422, "note-wrong");
    answer.then().body("why", equalTo("MISSING")).body("most", equalTo(2000));
    assertThat(stored()).isEmpty();
    add(null, UUID.randomUUID()).then().statusCode(422).body("why", equalTo("MISSING"));
  }

  /** Characters as people count them, so also those that Java counts twice. */
  @Test
  void twoThousandCharactersAreEnough() {
    for (var character : List.of("a", "\uD83D\uDCDE")) {
      var answer = add(character.repeat(2001), UUID.randomUUID());
      assertRefused(answer, 422, "note-wrong");
      answer.then().body("why", equalTo("TOO_LONG")).body("most", equalTo(2000));
      assertThat(answer.asString()).doesNotContain(character.repeat(3));
    }
    assertThat(stored()).isEmpty();
    added("  " + "\uD83D\uDCDE".repeat(2000) + " \n");
    assertThat(page().getString("notes[0].text")).isEqualTo("\uD83D\uDCDE".repeat(2000));
  }

  @Test
  void theTextStaysTextWithItsLines() {
    added("  <script>alert('1')</script> \r\n\r\n\r\n& \"more\"\u202E \u0000 ");
    assertThat(page().getString("notes[0].text"))
        .isEqualTo("<script>alert('1')</script>\n\n& \"more\"");
  }

  /**
   * As long as a request can be, in very short lines. Tidying them all, for a few requests at once,
   * took more memory than the server has.
   */
  @Test
  void aHugeTextIsRefusedBeforeItIsTidied() {
    for (var line : List.of("a\n", "\n", " a \r\n")) {
      var typed = line.repeat(1_900_000 / line.length());
      var started = System.nanoTime();
      var answer = add(typed, UUID.randomUUID());
      var took = Duration.ofNanos(System.nanoTime() - started);
      answer.then().statusCode(422).body("why", equalTo("TOO_LONG")).body("most", equalTo(2000));
      assertThat(took).isLessThan(Duration.ofSeconds(5));
    }
    // Short enough once it is tidy, and still far more than any note.
    add("a" + " ".repeat(20_000), UUID.randomUUID())
        .then()
        .statusCode(422)
        .body("why", equalTo("TOO_LONG"));
    assertThat(stored()).isEmpty();
    added("a" + " ".repeat(19_999));
  }

  /** What gets into a log by mistake is one of these. */
  @Test
  void noRecordWritesTheTextAsWords() throws Exception {
    var inNotes = "com.filesacross.transfers.requests.";
    var inAnswers = "com.filesacross.server.staff.RequestNoteResource$";
    for (var name :
        List.of(
            inNotes + "Note",
            inNotes + "NotesPart",
            inNotes + "NoteRows$Pressed",
            inNotes + "NoteRows$Row",
            inAnswers + "NoteAnswer",
            inAnswers + "NotesAnswer",
            inAnswers + "NewNote")) {
      assertThat(filled(Class.forName(name)).toString()).as(name).isNotEmpty().doesNotContain(TEXT);
    }
  }

  /** One with this text in every place for a text. */
  private static Object filled(Class<?> type) throws Exception {
    var parts = type.getRecordComponents();
    var values = new Object[parts.length];
    for (var place = 0; place < parts.length; place++) {
      var part = parts[place].getType();
      if (part == String.class) {
        values[place] = TEXT;
      } else if (part == UUID.class) {
        values[place] = UUID.randomUUID();
      } else if (part == Instant.class) {
        values[place] = Instant.EPOCH;
      } else if (part == boolean.class) {
        values[place] = true;
      } else {
        var inside =
            ((ParameterizedType) parts[place].getGenericType()).getActualTypeArguments()[0];
        values[place] = List.of(filled((Class<?>) inside));
      }
    }
    var constructor =
        type.getDeclaredConstructor(
            Stream.of(parts).map(RecordComponent::getType).toArray(Class<?>[]::new));
    constructor.setAccessible(true);
    return constructor.newInstance(values);
  }

  // TWICE

  @Test
  void thePressCountsOnce() throws Exception {
    var press = UUID.randomUUID();
    for (var one : helper.whileLocked(HOLD, () -> add(TEXT, press), () -> add(TEXT, press))) {
      one.get().then().statusCode(204);
    }
    clock.forward(Duration.ofMinutes(1));
    add(TEXT + "  ", press).then().statusCode(204);
    assertThat(page().getList("notes.text")).containsExactly(TEXT);
    // The same words with another press are another note.
    added(TEXT);
    assertThat(page().getList("notes")).hasSize(2);
  }

  @Test
  void aPressThatCameBeforeWithSomethingElseChangesNothing() {
    var press = UUID.randomUUID();
    add(TEXT, press).then().statusCode(204);
    var before = stored();
    assertRefused(add("Other words", press), 400, "bad-request");
    assertRefused(
        postIn(ofAdmin, path(request + "/notes"), note(admin, TEXT, press)), 400, "bad-request");
    assertThat(stored()).isEqualTo(before);
  }

  /** A repeat that comes late doesn't bring back what was deleted. */
  @Test
  void aDeletedNoteStaysDeleted() {
    var press = UUID.randomUUID();
    add(TEXT, press).then().statusCode(204);
    delete(page().getString("notes[0].id")).then().statusCode(204);
    var before = stored();
    assertRefused(add(TEXT, press), 409, "note-deleted");
    assertThat(stored()).isEqualTo(before);
    assertThat(helper.placesOf(TEXT)).isEmpty();
  }

  // EDIT

  @Test
  void nobodyCanChangeANote() {
    var note = added(TEXT);
    var before = stored();
    for (var token : List.of(session, ofAdmin)) {
      for (var method : List.of("PUT", "PATCH", "POST", "DELETE")) {
        for (var place : List.of(request + "/notes", request + "/notes/" + note)) {
          assertThat(
                  Sites.on(STAFF_HOST)
                      .header("Origin", STAFF_ORIGIN)
                      .header("Cookie", SignInHelper.COOKIE + "=" + token)
                      .contentType("application/json")
                      .body("{\"text\": \"Other\"}")
                      .request(method, path(place))
                      .statusCode())
              .as("%s %s", method, place)
              .isIn(400, 404, 405);
        }
      }
    }
    assertThat(stored()).isEqualTo(before);
    // Whoever writes.
    assertRefusedBy(
        "request_note_stays",
        () -> helper.asAdministrator("UPDATE transfers.request_note SET text = 'Other'"));
  }

  @Test
  void theDatabaseDeletesNoNoteWithoutAPracticeAdmin() {
    var note = added(TEXT);
    var deletion =
        """
        INSERT INTO transfers.request_note_deletion (id, request_id, press, added_at, deleted_by,
          deleted_at) SELECT %s, request_id, press, added_at, '%s', now() FROM transfers.request_note\
        """;
    var remove = "DELETE FROM transfers.request_note";
    assertRefusedBy("request_note_deleted_by_admin", () -> inPractice(remove));
    assertRefusedBy("request_note_deleted_by_admin", () -> helper.asAdministrator(remove));
    assertRefusedBy(
        "request_note_deletion_by_admin", () -> inPractice(deletion.formatted("id", staff.id())));
    // Not of another note, and not by the Practice Admin of another practice.
    assertRefusedBy(
        "request_note_deletion_by_admin",
        () -> inPractice(deletion.formatted("gen_random_uuid()", admin.id())));
    assertThatThrownBy(() -> inPractice(deletion.formatted("id", both.other().practiceAdmin())))
        .isInstanceOf(DatabaseException.class);
    change("UPDATE core.person SET removed_at = now() WHERE id = '%s'".formatted(admin.id()));
    assertRefusedBy(
        "request_note_deletion_by_admin", () -> inPractice(deletion.formatted("id", admin.id())));
    assertThat(helper.asAdministrator("SELECT id FROM transfers.request_note"))
        .containsExactly(note);
    assertThat(helper.asAdministrator("SELECT id FROM transfers.request_note_deletion")).isEmpty();
  }

  /** So a program that forgets the second half can't leave the text there. */
  @Test
  void theRowOfTheDeletionDeletesTheNoteItself() {
    var note = added(TEXT);
    var stays = added("This one stays");
    inPractice(
        """
        INSERT INTO transfers.request_note_deletion (id, request_id, press, added_at, deleted_by,
          deleted_at) SELECT id, request_id, press, added_at, '%s', now()
        FROM transfers.request_note WHERE id = '%s'\
        """
            .formatted(admin.id(), note));
    assertThat(helper.asAdministrator("SELECT id FROM transfers.request_note"))
        .containsExactly(stays);
    assertThat(helper.placesOf(TEXT)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"''", "' A'", "E'A\\n'", "repeat('a', 2001)"})
  void theDatabaseTakesOnlyTidyTexts(String text) {
    assertRefusedBy(
        "request_note_text_check",
        () ->
            inPractice(
                """
                INSERT INTO transfers.request_note (id, request_id, text, author, press, added_at)
                VALUES (gen_random_uuid(), '%s', %s, '%s', gen_random_uuid(), now())\
                """
                    .formatted(request, text, staff.id())));
  }

  /** As the application. */
  private void inPractice(String sql) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          try (var statement = connection.createStatement()) {
            return statement.execute(sql);
          }
        });
  }

  private static void assertRefusedBy(String rule, ThrowingCallable work) {
    assertThatThrownBy(work)
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error -> assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo(rule));
  }

  // DELETE

  @Test
  void afterItIsDeletedTheTextIsNowhere() {
    var note = added(TEXT);
    var stays = added("This one stays");
    assertThat(helper.placesOf(TEXT)).containsExactly("transfers.request_note.text");
    clock.forward(Duration.ofMinutes(5));
    delete(note).then().statusCode(204);

    assertThat(helper.placesOf(TEXT)).isEmpty();
    var page = page();
    assertThat(page.getList("notes.id")).containsExactly(stays);
    assertThat(page.getList("history")).hasSize(1);
    assertThat(page.getString("history[0].event")).isEqualTo("NOTE_DELETED");
    assertThat(page.getString("history[0].name")).isEqualTo(nameOf(admin));
    assertThat(page.getString("history[0].at")).isEqualTo(clock.instant().toString());
    // Neither its text nor which one it was.
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', type, actor_kind, actor_id, subject_id, details) FROM core.history"))
        .containsExactly("NOTE_DELETED PERSON %s %s {}".formatted(admin.id(), request));
  }

  /** A restored backup would have it again. Nothing says whose it was or on which Request. */
  @Test
  void theLogOutsideTheDatabaseGetsItsIdAndNothingElse() {
    var note = added(TEXT);
    var other = added("Another one");
    assertThat(outside()).isEmpty();
    delete(note).then().statusCode(204);
    assertThat(outside()).containsExactly(entryOf(note));
    outsideWork.runDue();
    assertThat(outside()).isEmpty();
    assertThat(OutsideFiles.all())
        .singleElement()
        .satisfies(entry ->
            assertThat(entry)
                .matches(
                    "1 \\S+ 1 \\S+ NOTE_DELETED %s %s - %s\n"
                        .formatted(both.one().id(), note, clock.instant()))
                .doesNotContain(TEXT, "Tuesday", request, staff.id().toString())
                .doesNotContain(admin.id().toString(), other));
    // Again, after its entry was written.
    delete(note).then().statusCode(204);
    assertThat(outside()).isEmpty();
  }

  /** A fault or a crash at any step leaves the note, and no entry that says it is gone. */
  @ParameterizedTest
  @CsvSource({
    "INSERT, transfers.request_note_deletion",
    "DELETE, transfers.request_note",
    "INSERT, core.history",
    "INSERT, core.outside_entry",
    "UPDATE, core.outside_counter"
  })
  void aFaultAtAnyStepKeepsTheNote(String change, String table) {
    var note = added(TEXT);
    var before = stored();
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE %s ON %s
          FOR EACH ROW EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(change, table));
    assertThat(delete(note).statusCode()).isGreaterThanOrEqualTo(500);
    helper.asAdministrator("DROP FUNCTION transfers.invented_failure CASCADE");
    assertThat(stored()).isEqualTo(before);
    assertThat(outside()).isEmpty();

    delete(note).then().statusCode(204);
    assertThat(outside()).containsExactly(entryOf(note));
    assertThat(one("SELECT number FROM core.outside_entry")).isEqualTo("1");
  }

  /** Also at the same moment, and when the answer was lost. */
  @Test
  void deletingTwiceCountsOnce() throws Exception {
    var note = added(TEXT);
    for (var one : helper.whileLocked(HOLD, () -> delete(note), () -> delete(note))) {
      one.get().then().statusCode(204);
    }
    delete(note).then().statusCode(204);
    assertThat(helper.history()).containsExactly("NOTE_DELETED PERSON");
    assertThat(outside()).containsExactly(entryOf(note));
  }

  /** DELETE_STAFF, also of their own. */
  @Test
  void staffDeleteNothing() {
    var note = added(TEXT);
    var before = stored();
    assertRefused(
        postIn(
            session,
            path("%s/notes/%s/delete".formatted(request, note)),
            Map.of("pressedBy", staff.email())),
        403,
        "not-allowed");
    assertThat(stored()).isEqualTo(before);
  }

  @Test
  void onlyANoteOfThisRequestIsDeleted() {
    var note = added(TEXT);
    assertRefused(delete(UUID.randomUUID().toString()), 404, "not-found");
    var another = UUID.randomUUID().toString();
    change(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, closed_reason,
          status_since, created_at, practice_id)
        SELECT '%s', pack_id, entry_id, '222-223', 'CLOSED', 'WITHDRAWN', status_since, created_at,
          practice_id
        FROM transfers.request WHERE id = '%s'\
        """
            .formatted(another, request));
    var right = request;
    request = another;
    assertRefused(delete(note), 404, "not-found");
    assertRefused(earlier(note), 400, "bad-request");
    request = right;
    assertThat(page().getList("notes.id")).containsExactly(note);
    assertThat(outside()).isEmpty();
  }

  /** The Request was deleted for good while somebody pressed "Save". */
  @Test
  void aNoteOnARequestThatIsGoneIsNotSaved() throws Exception {
    helper.asAdministrator("DELETE FROM transfers.delivery");
    var answer =
        helper.whileItChanges(
            "DELETE FROM transfers.request WHERE id = '%s'".formatted(request),
            () -> add(TEXT, UUID.randomUUID()));
    assertRefused(answer, 404, "not-found");
    assertThat(helper.placesOf(TEXT)).isEmpty();
  }

  @Test
  void theNotesGoWithTheirRequest() {
    added(TEXT);
    delete(added("Deleted before")).then().statusCode(204);
    helper.asAdministrator("DELETE FROM transfers.delivery");
    helper.asAdministrator("DELETE FROM transfers.request WHERE id = '%s'".formatted(request));
    assertThat(helper.placesOf(TEXT)).isEmpty();
    assertThat(
            helper.asAdministrator(
                "SELECT id FROM transfers.request_note UNION SELECT id FROM transfers.request_note_deletion"))
        .isEmpty();
  }

  // AUTHOR_LEFT

  @Test
  void whoeverLeftIsStillNamed() {
    added(TEXT);
    var name = nameOf(staff);
    postIn(
            ofAdmin,
            "/api/staff/practices/%s/team/people/%s/role".formatted(both.one().id(), staff.id()),
            Map.of("role", "PRACTICE_ADMIN"))
        .then()
        .statusCode(204);
    change("UPDATE core.person SET removed_at = now() WHERE id = '%s'".formatted(staff.id()));
    var answer =
        postIn(
            ofAdmin,
            path(request + "/open"),
            Map.of("page", UUID.randomUUID(), "openedBy", admin.email()));
    answer.then().statusCode(200).body("notes[0].author", equalTo(name));
  }

  // Limits and parts

  @Test
  void aRequestTakesOnlySoManyWithinADay() {
    helper.asAdministrator(
        "INSERT INTO core.setting (key, value) VALUES ('%s', 5)"
            .formatted(Setting.NOTES_PER_DAY.key()));
    var first = clock.instant();
    var notes =
        IntStream.range(0, 5)
            .mapToObj(number -> {
              clock.forward(Duration.ofMinutes(1));
              return added("Number " + number);
            })
            .toList();
    // One that was deleted counts, or a program could go on for ever.
    delete(notes.getFirst()).then().statusCode(204);
    var before = stored();
    var press = UUID.randomUUID();
    var answer = add(TEXT, press);
    assertRefused(answer, 429, "note-limit");
    var next = first.plus(Duration.ofMinutes(1)).plus(Duration.ofDays(1));
    answer.then().body("nextAt", equalTo(next.toString()));
    assertThat(stored()).isEqualTo(before);

    clock.stopAt(next.minusMillis(1));
    signInAgain();
    assertRefused(add(TEXT, press), 429, "note-limit");
    clock.stopAt(next);
    add(TEXT, press).then().statusCode(204);
    // A repeat of one that was saved is no other one.
    add(TEXT, press).then().statusCode(204);
    assertRefused(add(TEXT, UUID.randomUUID()), 429, "note-limit");
  }

  /** Two at the same moment, and only one more is possible. */
  @Test
  void theLimitIsExact() throws Exception {
    helper.asAdministrator(
        "INSERT INTO core.setting (key, value) VALUES ('%s', 5)"
            .formatted(Setting.NOTES_PER_DAY.key()));
    IntStream.range(0, 4).forEach(number -> added("Number " + number));
    var answers =
        helper.whileLocked(
            HOLD, () -> add(TEXT, UUID.randomUUID()), () -> add(TEXT, UUID.randomUUID()));
    assertThat(List.of(answers.get(0).get().statusCode(), answers.get(1).get().statusCode()))
        .containsExactlyInAnyOrder(204, 429);
  }

  /** A second Request of the same practice, which waits too. */
  private String another() {
    return one(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', status, status_since, created_at,
          practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
        """
            .formatted(both.other().directoryEntry(), request));
  }

  /** The notes, the list and the limit are each about one Request. */
  @Test
  void anotherRequestOfThePracticeHasNoneOfThem() {
    helper.asAdministrator(
        "INSERT INTO core.setting (key, value) VALUES ('%s', 5)"
            .formatted(Setting.NOTES_PER_DAY.key()));
    var with = request;
    var without = another();
    var notes =
        IntStream.range(0, 5).mapToObj(number -> added("Number " + number)).toList().reversed();
    assertThat(page().getList("notes.id")).containsExactlyInAnyOrderElementsOf(notes);
    request = without;
    var page = page();
    assertThat(page.getList("notes")).isEmpty();
    assertThat(page.getBoolean("moreNotes")).isFalse();

    var list = list("OPEN");
    assertThat(list.getBoolean("requests.find { it.id == '%s' }.hasNotes".formatted(with)))
        .isTrue();
    assertThat(list.getBoolean("requests.find { it.id == '%s' }.hasNotes".formatted(without)))
        .isFalse();

    var other = added("On the other one");
    assertThat(page().getList("notes.id")).containsExactly(other);
    request = with;
    assertRefused(add(TEXT, UUID.randomUUID()), 429, "note-limit");
    assertThat(page().getList("notes.id")).containsExactlyInAnyOrderElementsOf(notes);
  }

  @Test
  void exactlyOnePartIsAllThereIs() {
    IntStream.range(0, 20).forEach(number -> added("Number " + number));
    assertThat(page().getList("notes")).hasSize(20);
    assertThat(page().getBoolean("moreNotes")).isFalse();
    added("One more");
    assertThat(page().getList("notes")).hasSize(20);
    assertThat(page().getBoolean("moreNotes")).isTrue();
  }

  @Test
  void olderOnesComeInParts() {
    for (var number = 0; number < 45; number++) {
      // Some at the same moment. Those have no order of their own, but always the same one.
      clock.forward(Duration.ofSeconds(number % 2));
      added("Number " + number);
    }
    var notes =
        helper.asAdministrator(
            "SELECT id FROM transfers.request_note ORDER BY added_at DESC, id DESC");
    var page = page();
    assertThat(page.getList("notes.id")).isEqualTo(notes.subList(0, 20));
    assertThat(page.getBoolean("moreNotes")).isTrue();
    // Somebody deletes the one after which a page goes on.
    delete(notes.get(19)).then().statusCode(204);
    var second = earlier(notes.get(19)).jsonPath();
    assertThat(second.getList("notes.id")).isEqualTo(notes.subList(20, 40));
    assertThat(second.getBoolean("moreNotes")).isTrue();
    assertThat(second.getMap("")).containsOnlyKeys("notes", "moreNotes");
    var last = earlier(notes.get(39)).jsonPath();
    assertThat(last.getList("notes.id")).isEqualTo(notes.subList(40, 45));
    assertThat(last.getBoolean("moreNotes")).isFalse();
    assertRefused(earlier(UUID.randomUUID().toString()), 400, "bad-request");
  }

  /** They are about a Patient, too. */
  @Test
  void whoeverSeesOlderOnesIsRecorded() {
    var note = added(TEXT);
    var openings = "SELECT count(*) FROM transfers.request_opening WHERE opened_by = '%s'";
    assertThat(one(openings.formatted(staff.id()))).isEqualTo("0");
    earlier(note).then().statusCode(200);
    assertThat(one(openings.formatted(staff.id()))).isEqualTo("1");
  }

  @Test
  void whoeverOpenedTooManyGetsNoOlderOnes() {
    var note = added(TEXT);
    clock.forward(Duration.ofMinutes(1));
    added("The newest");
    helper.asAdministrator("INSERT INTO core.setting VALUES ('request-opening.per-day', 200)");
    helper.asAdministrator(
        """
        INSERT INTO transfers.request_opening (id, request_id, opened_by, page_id, opened_at,
          practice_id)
        SELECT gen_random_uuid(), '%s', '%s', gen_random_uuid(), '%s'::timestamptz, '%s'
        FROM generate_series(1, 200) n\
        """
            .formatted(request, staff.id(), clock.instant(), both.one().id()));
    var openings = "SELECT count(*) FROM transfers.request_opening WHERE opened_by = '%s'";
    var newest = one("SELECT id FROM transfers.request_note WHERE text = 'The newest'");
    var answer = earlier(newest);
    assertRefused(answer, 429, "opening-limit");
    assertThat(answer.asString()).doesNotContain(note);
    assertThat(one(openings.formatted(staff.id()))).isEqualTo("200");

    // The page that is open already goes on.
    var page =
        one(
            "SELECT min(page_id::text) FROM transfers.request_opening WHERE opened_by = '%s'"
                .formatted(staff.id()));
    postIn(
            session,
            path(request + "/notes/earlier"),
            Map.of("page", page, "openedBy", staff.email(), "before", newest))
        .then()
        .statusCode(200)
        .body("notes[0].text", equalTo(TEXT));
    assertThat(one(openings.formatted(staff.id()))).isEqualTo("200");
  }

  // Who

  @Test
  void whileThePracticeIsSuspendedNobodySeesOrChangesOne() {
    var note = added(TEXT);
    var before = stored();
    practices.suspend(both.one());
    for (var answer :
        List.of(
            add(TEXT, UUID.randomUUID()),
            delete(note),
            earlier(note),
            postIn(
                session,
                path(request + "/open"),
                Map.of("page", UUID.randomUUID(), "openedBy", staff.email())))) {
      assertRefused(answer, 403, "practice-suspended");
    }
    assertThat(stored()).isEqualTo(before);
  }

  /** An old tab of somebody else, in the same browser. */
  @Test
  void whoeverPressedIsWhoeverIsSignedIn() {
    var note = added(TEXT);
    var before = stored();
    assertRefused(
        postIn(session, path(request + "/notes"), note(admin, TEXT, UUID.randomUUID())),
        404,
        "not-found");
    assertRefused(
        postIn(
            ofAdmin,
            path("%s/notes/%s/delete".formatted(request, note)),
            Map.of("pressedBy", staff.email())),
        404,
        "not-found");
    assertThat(stored()).isEqualTo(before);
  }

  @Test
  void whatIsMissingIsABadRequest() {
    var missing = note(staff, TEXT, null);
    assertRefused(postIn(session, path(request + "/notes"), missing), 400, "bad-request");
    missing = note(staff, TEXT, UUID.randomUUID());
    missing.remove("pressedBy");
    assertRefused(postIn(session, path(request + "/notes"), missing), 400, "bad-request");
    assertThat(stored()).isEmpty();
  }
}
