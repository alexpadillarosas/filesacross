package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.EndNotices;
import com.filesacross.transfers.requests.LinkExtensions;
import com.filesacross.transfers.requests.PatientMessages;
import com.filesacross.transfers.requests.ReadingPlaces;
import com.filesacross.transfers.requests.ReminderPlans;
import com.filesacross.transfers.requests.RequestAnswers;
import com.filesacross.transfers.requests.Requests;
import com.filesacross.transfers.requests.SearchQuestion;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The search among the Requests of a practice (Story 5.8). */
@ServerTest
class RequestSearchTest {

  private static final String ZOE = remember("Zoë Anne-Marie O'Brien-Quillfeather");
  private static final String NGUYEN = remember("Ng Invented");
  private static final String OMAR = remember("Omar Tamsinworth");
  private static final String BEFORE = remember("Omar Fennimore");

  private static final String[] STATUSES =
      Stream.of(Status.values()).map(Enum::name).toArray(String[]::new);

  /** As in the server: so many in one part. */
  private static final int PART = 50;

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject DataSource dataSource;
  @Inject ReadingPlaces places;
  @Inject RequestAnswers requestAnswers;
  @Inject EndNotices notices;
  @Inject PatientMessages messages;
  @Inject ReminderPlans reminders;
  @Inject LinkExtensions extensions;
  @Inject UploadSwitch uploads;
  @Inject LinkKeys linkKeys;
  @Inject Gate gate;

  private final List<LogRecord> logged = new ArrayList<>();
  private final Handler listener =
      new Handler() {
        @Override
        public void publish(LogRecord line) {
          synchronized (logged) {
            logged.add(line);
          }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  private Both both;
  private Person staff;
  private String session;
  private UUID harbour;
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
            + " transfers.files_asked, transfers.files_blocked, transfers.blocked_file, transfers.request,"
            + " transfers.request_sending, transfers.request_reminder, transfers.signed_form,"
            + " transfers.signed_recipient, transfers.signing_pack, transfers.signer, transfers.signer_check,"
            + " transfers.paper_signer_check, transfers.paper_form, transfers.paper_print,"
            + " transfers.form_email, transfers.typed_recipient,"
            + " transfers.patient_check");
    number = 0;
    harbour = oldPractice("Harbour Medical", "Nowra");
    Logger.getLogger("").addHandler(listener);
  }

  @AfterEach
  void runNormally() {
    Logger.getLogger("").removeHandler(listener);
    clock.runNormally();
  }

  private static String quoted(String text) {
    return text == null ? "NULL" : "'" + text.replace("'", "''") + "'";
  }

  /** Without the rules for the next status, which are tested elsewhere. */
  private void change(String sql) {
    helper.asAdministrator(
        "SET session_replication_role = replica; %s; SET session_replication_role = DEFAULT"
            .formatted(sql));
  }

  private UUID oldPractice(String name, String suburb) {
    var id = UUID.randomUUID();
    change(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)
        VALUES ('%s', %s, %s, 'NSW', '0255501234', 'https://listing.example/found', false)\
        """
            .formatted(id, quoted(name), quoted(suburb)));
    return id;
  }

  private String add(
      Practice practice, UUID entry, String patient, String before, String status, String when) {
    number++;
    return add(practice, entry, patient, before, status, when, null, nextReference());
  }

  /** Such as 222-223, so that no name looks like it. */
  private String nextReference() {
    var digits = "%6s".formatted(Integer.toString(number, 8)).replace(' ', '0');
    for (var digit = '7'; digit >= '0'; digit--) {
      digits = digits.replace(digit, (char) (digit + 2));
    }
    return digits.substring(0, 3) + "-" + digits.substring(3);
  }

  private String add(
      Practice practice,
      UUID entry,
      String patient,
      String before,
      String status,
      String when,
      String appointment,
      String reference) {
    var pack = UUID.randomUUID();
    var request = UUID.randomUUID().toString();
    change(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, previous_name, date_of_birth,
          patient_email, someone_else_signs, form_id, prepared_by, prepared_at, appointment_date,
          practice_id)
        VALUES ('%1$s', %2$s, %3$s, '1970-02-03', 'bluebell@patient.example', false,
          gen_random_uuid(), '%4$s', '%5$s', %6$s, '%7$s');
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, closed_reason, sent_to, sent_mark)
        VALUES ('%8$s', '%1$s', '%9$s', '%10$s', '%11$s', '%5$s', '%5$s', '%7$s', %12$s,
          'cornflower@old.example', gen_random_uuid())\
        """
            .formatted(
                pack,
                quoted(patient),
                quoted(before),
                practice.practiceAdmin(),
                when,
                quoted(appointment),
                practice.id(),
                request,
                entry,
                reference,
                status,
                status.equals("CLOSED") ? "'WITHDRAWN'" : "NULL"));
    return request;
  }

  private String add(String patient, String before, String status) {
    return add(both.one(), harbour, patient, before, status, "2026-12-20T01:00:00Z");
  }

  private String path(Practice practice) {
    return "/api/staff/practices/%s/requests/search".formatted(practice.id());
  }

  private static Map<String, Object> question(
      String text, Collection<String> statuses, Map<String, Object> after) {
    var question = new HashMap<String, Object>();
    question.put("text", text);
    question.put("statuses", statuses);
    if (after != null) {
      question.put("after", after);
    }
    return question;
  }

  private Response ask(String text, String... statuses) {
    return postIn(session, path(both.one()), question(text, List.of(statuses), null));
  }

  private JsonPath search(String text, String... statuses) {
    var answer = ask(text, statuses);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private List<String> found(String text, String... statuses) {
    var answer = search(text, statuses);
    List<String> ids = answer.getList("found.request.id");
    assertThat(answer.getInt("count")).isEqualTo(ids.size());
    return ids;
  }

  private List<String> similar(String text) {
    return search(text).getList("found.findAll { it.similar }.request.id");
  }

  /** FIND: with accents, capitals, an apostrophe and a hyphen, in any order, and only parts. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "Zoë Anne-Marie O'Brien-Quillfeather",
        "zoe",
        "ZOE",
        "quillfeather",
        "Quillf",
        "feather zoë",
        "o’brien",
        "OBrien",
        "o brien",
        "annemarie",
        "annema",
        "obrienquill",
        "  anne   marie ",
        "Zoe\u0308",
        "ｚｏｅ",
        "zoe harbour",
        "obrien medical zoe"
      })
  void isFoundByAPartOfTheName(String typed) {
    var zoe = add(ZOE, null, "SENT");
    add(OMAR, null, "SENT");
    assertThat(found(remember(typed.strip()))).containsExactly(zoe);
    assertThat(similar(typed)).isEmpty();
  }

  @Test
  void isFoundByThePreviousNameAndByTheOldPractice() {
    var omar = add(OMAR, BEFORE, "SENT");
    var other = oldPractice("Vellacott Rooms", "Kiama");
    var zoe = add(both.one(), other, ZOE, null, "OPENED", "2026-12-20T01:00:00Z");
    assertThat(found("fennimore")).containsExactly(omar);
    assertThat(found("fennimore tamsinworth")).containsExactly(omar);
    assertThat(found("vellacott")).containsExactly(zoe);
    assertThat(found("Harbour")).containsExactly(omar);
    // Where that one is, isn't its name.
    assertThat(found("kiama")).isEmpty();
  }

  /** FIND: finished ones too, after the open ones that fit as well. */
  @Test
  void openAndFinishedOnesAreFound() {
    var complete = add(ZOE, null, "COMPLETE");
    var closed = add(ZOE, null, "CLOSED");
    var open = add(ZOE, null, "WAITING_FOR_SIGNATURE");
    var answer = search("zoe");
    assertThat(answer.<String>getList("found.request.id"))
        .startsWith(open)
        .containsExactlyInAnyOrder(open, complete, closed);
    assertThat(answer.<String>getList("found.request.status"))
        .containsExactlyInAnyOrder("WAITING_FOR_SIGNATURE", "COMPLETE", "CLOSED");
    assertThat(answer.<String>getList("found.request.closedReason")).contains("WITHDRAWN");
  }

  /**
   * Two letters that changed places leave little of a short word, and two such pairs of a long one.
   */
  @ParameterizedTest
  @CsvSource({
    "mragaert, Margaret",
    "bnejaimn, Benjamin",
    "aelxadner, Alexander",
    "jnoahtan, Jonathan",
    "oamr, Omar",
    "moar, Omar",
    "jhon, John",
    "ojhn, John",
    "pteer, Peter"
  })
  void lettersThatChangedPlacesAreForgiven(String typed, String name) {
    var alone = add(name, null, "SENT");
    var within =
        add(
            "Wilhelmina %s Featherstonehaugh-Cholmondeley Szczepanska".formatted(name),
            null,
            "SENT");
    add("Quentin Vlk", null, "SENT");
    assertThat(found(typed)).containsExactlyInAnyOrder(alone, within);
    assertThat(similar(typed)).hasSize(2);
  }

  /** Written together, but only from where a word begins and never from one name into the next. */
  @Test
  void wordsWrittenTogetherBeginWhereAWordBegins() {
    add("Joan Ashby", "Marie Nash-Oak", "CLOSED");
    var marie = add("Anne Marie", "Lou Carter", "SENT");
    assertThat(found("annemarie")).containsExactly(marie);
    assertThat(similar("annemarie")).isEmpty();
    assertThat(found("nash", "SENT")).isEmpty();
    assertThat(found("emar")).isEmpty();
    assertThat(found("marielou")).isEmpty();
    // A word with a digit is never compared, so only its letters without the space can find it.
    var route = oldPractice("Route 66 Clinic", "Duneside");
    var there = add(both.one(), route, "Mia Oak", null, "SENT", "2026-12-20T01:00:00Z");
    assertThat(found("route66")).containsExactly(there);
  }

  /** Letters that a computer keeps as two characters count as one. */
  @Test
  void aRareLetterIsOneLetter() {
    var one = add(remember("\ud842\udfb7田太郎"), null, "SENT");
    assertThat(found("\ud842\udfb7田太郎")).containsExactly(one);
    assertThat(similar("\ud842\udfb7田太郎")).isEmpty();
    assertThat(similar("吉田太郎")).containsExactly(one);
    assertThat(similar("\ud842\udfb7田太郎子")).containsExactly(one);
    // Three letters are too few for a mistake.
    add(remember("\ud842\udfb7田太"), null, "SENT");
    assertThat(found("\ud842\udfb7田子")).isEmpty();
  }

  /** The name on the Request is another one than was typed, so the answer says why it is there. */
  @Test
  void aNameFromBeforeIsSaid() {
    add("Omar Tamsin", "Omar Fennimore", "SENT");
    var answers = new HashMap<String, Boolean>();
    for (var typed :
        List.of("fennimore", "fenimore", "tamsin fennimore", "omar", "tamsin", "harbour")) {
      answers.put(typed, search(typed).getBoolean("found[0].byPreviousName"));
    }
    assertThat(answers)
        .isEqualTo(
            Map.of(
                "fennimore", true,
                "fenimore", true,
                "tamsin fennimore", true,
                "omar", false,
                "tamsin", false,
                "harbour", false));
    // The name now is only like it.
    add("Zelda Smyth", "Zelda Smith", "SENT");
    assertThat(search("smith").getBoolean("found[0].byPreviousName")).isTrue();
    assertThat(search("smith").getBoolean("found[0].similar")).isFalse();
    assertThat(search("smyth").getBoolean("found[0].byPreviousName")).isFalse();
    assertThat(search("", "SENT").getList("found.byPreviousName")).doesNotContain(true);
  }

  /** MISSPELT, from four letters. */
  @ParameterizedTest
  @CsvSource({"Omer", "omra", "Tamsinwurth", "tamsnworth", "tamzinwurth", "Harbuor", "Fennimor3"})
  void aSmallMistakeIsForgivenAndMarked(String typed) {
    var omar = add(OMAR, BEFORE, "SENT");
    add(
        both.one(),
        oldPractice("Vellacott Rooms", "Kiama"),
        ZOE,
        null,
        "SENT",
        "2026-12-20T01:00:00Z");
    if (typed.equals("Fennimor3")) {
      // Never with a digit in it.
      assertThat(found(typed)).isEmpty();
      return;
    }
    assertThat(found(remember(typed))).containsExactly(omar);
    assertThat(similar(typed)).containsExactly(omar);
  }

  @Test
  void theBestOnesComeFirst() {
    var alike = add("Mara Aldersonne", null, "SENT");
    var part = add(both.one(), harbour, "Maralyn Aldersonby", null, "SENT", "2026-12-20T02:00:00Z");
    var finished = add("Mara Alderson", null, "COMPLETE");
    var whole = add("Alderson Mara", null, "SENT");
    // As a part, "alderson" is also in the longer ones.
    assertThat(found("mara alderson")).containsExactly(whole, finished, alike, part);
    assertThat(similar("mara alderson")).isEmpty();
    var misspelt = search("mara aldresonne");
    assertThat(misspelt.<String>getList("found.request.id").getFirst()).isEqualTo(alike);
    assertThat(misspelt.<Boolean>getList("found.similar")).doesNotContain(false);
  }

  /** Too short to be somewhere inside, so only where a word begins. */
  @Test
  void twoLettersAreABeginning() {
    var short_ = add(NGUYEN, null, "SENT");
    add("Ingrid Young", null, "SENT");
    assertThat(found("ng")).containsExactly(short_);
  }

  /** FIND and REFERENCE_WRONG. */
  @Test
  void aReferenceIgnoresOnlyCapitalsAndTheHyphen() {
    var one =
        add(both.one(), harbour, ZOE, null, "CLOSED", "2026-12-20T01:00:00Z", null, "7KQ-4TX");
    add(both.one(), harbour, OMAR, null, "SENT", "2026-12-20T01:00:00Z", null, "7KR-4TX");
    for (var typed :
        List.of("7KQ-4TX", "7kq4tx", "7kq-4tx", "7KQ4TX", " 7KQ–4TX ", "7KQ", "7kq-4")) {
      assertThat(found(typed)).as(typed).containsExactly(one);
      assertThat(similar(typed)).isEmpty();
    }
    for (var typed :
        List.of("7KQ-4TY", "8KQ4TX", "7QK-4TX", "7KQ-4T%", "7KQ_4TX", "KQ4TX", "4TX", "7KQ-4TXX")) {
      assertThat(found(typed)).as(typed).isEmpty();
    }
  }

  /** BOTH. */
  @Test
  void wordsAndStatusesBothApply() {
    var sent = add(ZOE, null, "SENT");
    var closed = add(ZOE, null, "CLOSED");
    add(ZOE, null, "OPENED");
    var other = add(OMAR, null, "SENT");
    assertThat(found("zoe", "SENT")).containsExactly(sent);
    assertThat(found("zoe", "SENT", "CLOSED")).containsExactly(sent, closed);
    assertThat(found("zoe", "RECEIVED")).isEmpty();
    // Statuses alone, and never more than those.
    assertThat(found("", "SENT")).containsExactlyInAnyOrder(sent, other);
    assertThat(found("  ", "CLOSED")).containsExactly(closed);
  }

  /** NOTHING, and SIGNS: no error, and never everything. */
  @Test
  void strangeTextIsNoErrorAndNeverFindsEverything() {
    add(ZOE, null, "SENT");
    add(OMAR, BEFORE, "CLOSED");
    for (var typed :
        List.of(
            "",
            " ",
            "\t\n",
            "%",
            "%%%",
            "_",
            "___",
            "'",
            "\"",
            "\\",
            "\\\\",
            "''; --",
            "-",
            "z",
            "ö",
            "王",
            "\u200b",
            "\u0000",
            "😀😀😀",
            "' OR 1=1")) {
      var answer = search(typed);
      assertThat(answer.getList("found")).as(typed).isEmpty();
      if (!typed.contains("OR")) {
        assertThat(answer.getBoolean("tooShort")).as(typed).isTrue();
      }
    }
    for (var typed :
        List.of(
            "%zoe%x",
            "z_e",
            "zo\\e",
            "x".repeat(200),
            "ω".repeat(200),
            "Ζωή",
            "王小明",
            "זואי",
            "زوي",
            "a b c d e f g h i j",
            "\ud800ab",
            "xqzw kvjx")) {
      var answer = search(typed);
      assertThat(answer.getList("found")).as(typed).isEmpty();
      assertThat(answer.getBoolean("tooShort")).as(typed).isFalse();
      assertThat(answer.getBoolean("tooLong")).as(typed).isFalse();
      assertThat(answer.getInt("count")).isZero();
    }
    // Signs are only what stands between words.
    assertThat(found("zoe%")).hasSize(1);
    assertThat(found("'zoe'")).hasSize(1);
    for (var typed : List.of("x".repeat(201), "zoe ".repeat(1000), "a b c d e f g h i j k l m")) {
      search(typed);
      ask(typed).then().body("tooLong", equalTo(true)).body("found", hasSize(0));
    }
    // Before anything is taken out of it.
    ask(" ".repeat(2001) + "zoe").then().body("tooLong", equalTo(true)).body("found", hasSize(0));
    assertThat(found(" ".repeat(1990) + "zoe")).hasSize(1);
    // With a status, too little stays too little.
    ask("z", "SENT").then().body("tooShort", equalTo(true)).body("found", hasSize(0));
    ask("%", "SENT").then().body("tooShort", equalTo(true)).body("found", hasSize(0));
  }

  @Test
  void otherScriptsAreFoundToo() {
    var one = add(remember("Ζωή Παπαδοπούλου"), null, "SENT");
    var other = add(remember("王小明"), null, "SENT");
    assertThat(found("ζωη")).containsExactly(one);
    assertThat(found("小明")).isEmpty();
    assertThat(found("王小")).containsExactly(other);
    assertThat(found("王小明")).containsExactly(other);
  }

  /** Neither the words of a note, nor a date of birth, nor how to reach somebody. */
  @Test
  void nothingElseIsSearched() {
    var id = add(ZOE, null, "SENT");
    var texts = List.of("marigold", "1970", "1970-02-03", "03/02/1970", "bluebell", "cornflower");
    var before = texts.stream().map(text -> ask(text).asString()).toList();
    change(
        """
        INSERT INTO transfers.request_note (id, request_id, text, author, press, added_at,
          practice_id)
        SELECT gen_random_uuid(), r.id, 'Marigold', prepared_by, gen_random_uuid(), now(),
          r.practice_id
        FROM transfers.request r JOIN transfers.signing_pack p ON p.id = pack_id WHERE r.id = '%s'\
        """
            .formatted(id));
    assertThat(texts.stream().map(text -> ask(text).asString()).toList()).isEqualTo(before);
    assertThat(before).allSatisfy(answer -> assertThat(answer).contains("\"count\":0"));
  }

  @Test
  void aRowSaysWhatTheListSays() {
    var id = add(ZOE, BEFORE, "OPENED");
    var row = search("fennimore").getMap("found[0]");
    assertThat(row).containsOnlyKeys("request", "similar", "byPreviousName");
    var list =
        postIn(
                session,
                "/api/staff/practices/%s/requests/list".formatted(both.one().id()),
                Map.of("list", "OPEN"))
            .jsonPath();
    assertThat(row.get("request")).isEqualTo(list.getMap("requests[0]"));
    assertThat(list.getString("requests[0].id")).isEqualTo(id);
    // Nor does it say why it was found.
    assertThat(withoutIds(ask("fennimore").asString())).doesNotContain(BEFORE, "1970");
    ask("fennimore")
        .then()
        .header("Cache-Control", "no-store")
        .body("askAgainSeconds", equalTo(15))
        .body("next", nullValue());
  }

  /** OTHER_PRACTICE: the whole answer is the same, with the other one's Requests and without. */
  @Test
  void theSameNameAtAnotherPracticeChangesNothing() {
    add(ZOE, null, "SENT");
    var asked = List.of("zoe", "zoa obrien", "harbour", "7KQ-4TX", "fennimore");
    var before = new ArrayList<String>();
    for (var text : asked) {
      before.add(ask(text).asString());
      before.add(ask(text, "SENT", "CLOSED").asString());
    }
    before.add(ask("", "SENT").asString());
    var theirs = add(both.other(), harbour, ZOE, BEFORE, "SENT", "2026-12-19T01:00:00Z");
    add(both.other(), harbour, ZOE, null, "CLOSED", "2026-12-19T01:00:00Z", null, "7KQ-4TX");
    var after = new ArrayList<String>();
    for (var text : asked) {
      after.add(ask(text).asString());
      after.add(ask(text, "SENT", "CLOSED").asString());
    }
    after.add(ask("", "SENT").asString());
    assertThat(after).isEqualTo(before);
    // Its own people find them, and only them.
    var ofOther = practices.sessionOf(practices.person(both.other(), "STAFF"));
    var answer = postIn(ofOther, path(both.other()), question("fennimore", List.of(), null));
    answer.then().statusCode(200).body("found", hasSize(1));
    assertThat(answer.jsonPath().getString("found[0].request.id")).isEqualTo(theirs);
    postIn(ofOther, path(both.one()), question("zoe", List.of(), null))
        .then()
        .statusCode(404)
        .body("code", equalTo("not-found"));
  }

  /**
   * The query names the practice too, so without the rules of the database it still finds no other.
   */
  @Test
  void theQueryNamesThePracticeItself() {
    var own = add(ZOE, null, "SENT");
    add(both.other(), harbour, ZOE, null, "SENT", "2026-12-19T01:00:00Z");
    var tables = List.of("request", "signing_pack");
    try {
      tables.forEach(table ->
          helper.asAdministrator(
              "CREATE POLICY everything ON transfers.%s USING (true)".formatted(table)));
      assertThat(found("zoe")).containsExactly(own);
    } finally {
      tables.forEach(table ->
          helper.asAdministrator("DROP POLICY everything ON transfers.%s".formatted(table)));
    }
  }

  /** Where the other practice's answer goes on says nothing here. */
  @Test
  void aPlaceOfAnotherPracticeIsOnlyAPlace() {
    var own = add(ZOE, null, "SENT");
    var theirs = add(both.other(), harbour, ZOE, null, "SENT", "2026-12-19T01:00:00Z");
    var answers = new HashSet<String>();
    for (var id : List.of(theirs, UUID.randomUUID().toString())) {
      var place =
          Map.<String, Object>of(
              "rank",
              0,
              "finished",
              false,
              "place",
              Map.of("day", "2026-12-24", "since", "2026-12-19T01:00:00Z", "id", id));
      var answer = postIn(session, path(both.one()), question("zoe", List.of(), place));
      answer.then().statusCode(200).body("found[0].request.id", equalTo(own));
      answers.add(answer.asString());
    }
    assertThat(answers).hasSize(1);
  }

  static List<Map<String, Object>> wrongQuestions() {
    var day = Map.of("day", "2026-12-24", "since", "2026-12-19T01:00:00Z");
    return List.of(
        Map.of(),
        Map.of("text", "Marked-Wrong-Wombat"),
        Map.of("statuses", List.of("SENT")),
        Map.of("text", "Marked-Wrong-Wombat", "statuses", Arrays.asList("SENT", null)),
        Map.of("text", "Marked-Wrong-Wombat", "statuses", List.of(), "rows", 0),
        Map.of("text", "Marked-Wrong-Wombat", "statuses", List.of(), "rows", -1),
        Map.of("text", "Marked-Wrong-Wombat", "statuses", List.of(), "rows", 501),
        Map.of("text", "Marked-Wrong-Wombat", "statuses", List.of(), "rows", "many"),
        Map.of("text", "Marked-Wrong-Wombat", "statuses", List.of("Marked-Wrong-Wombat")),
        Map.of("text", List.of("Marked-Wrong-Wombat"), "statuses", List.of()),
        Map.of("text", "Marked-Wrong-Wombat", "statuses", "SENT"),
        Map.of("text", "Marked-Wrong-Wombat", "statuses", List.of(), "after", Map.of()),
        Map.of(
            "text",
            "Marked-Wrong-Wombat",
            "statuses",
            List.of(),
            "after",
            Map.of("rank", 0, "finished", false, "place", day)));
  }

  @ParameterizedTest
  @MethodSource("wrongQuestions")
  void aWrongQuestionIsRefusedWithoutItsWords(Map<String, Object> question) {
    var answer = postIn(session, path(both.one()), question);
    answer.then().statusCode(400).body("code", equalTo("bad-request"));
    assertThat(answer.asString()).doesNotContainIgnoringCase("wombat");
    assertNoWordsInTheLog("wombat");
  }

  private void assertNoWordsInTheLog(String word) {
    var formatter = new SimpleFormatter();
    synchronized (logged) {
      assertThat(logged)
          .allSatisfy(line -> assertThat(formatter.format(line)).doesNotContainIgnoringCase(word));
    }
  }

  /** The words are in no table, no log, no address and no header, also when the search fails. */
  @Test
  void theWordsAreNowhereAfterwards() throws Exception {
    add(ZOE, null, "SENT");
    var word = remember("Markedwordnumbat");
    var history = helper.asAdministrator("SELECT count(*) FROM core.history");
    ask(word + " zoe").then().statusCode(200).body("count", equalTo(0));
    var refused = new ArrayList<Response>();
    refused.add(postIn("invented", path(both.one()), question(word, List.of(), null)));
    refused.add(postIn(session, path(both.other()), question(word, List.of(), null)));
    // The database is too slow for it.
    helper.whileHeld(
        "LOCK TABLE transfers.signing_pack IN ACCESS EXCLUSIVE MODE", () -> refused.add(ask(word)));
    // And a mistake of our own.
    helper.asAdministrator("ALTER TABLE transfers.signing_pack RENAME COLUMN name_words TO gone");
    try {
      refused.add(ask(word));
    } finally {
      helper.asAdministrator("ALTER TABLE transfers.signing_pack RENAME COLUMN gone TO name_words");
    }
    practices.suspend(both.one());
    refused.add(ask(word));
    assertThat(refused.stream().map(Response::statusCode)).containsExactly(401, 404, 503, 500, 403);
    for (var answer : refused) {
      assertThat(answer.asString() + answer.getHeaders()).doesNotContainIgnoringCase(word);
    }
    synchronized (logged) {
      assertThat(logged).isNotEmpty();
    }
    assertNoWordsInTheLog(word);
    assertThat(helper.placesOf(word)).isEmpty();
    assertThat(helper.asAdministrator("SELECT count(*) FROM core.history")).isEqualTo(history);
  }

  @Test
  void theWordsAreNeverPrinted() {
    var question = new RequestResource.RequestSearchQuestion("Wombat", Set.of(), null, null);
    assertThat(question.toString() + question.question()).doesNotContain("Wombat");
  }

  @Test
  void theSuperAdminCantSearchAlsoNotWhileHelping() {
    add(ZOE, null, "SENT");
    var superAdmin = helper.signedIn(helper.account());
    var help = SignInHelper.startHelping(superAdmin, both.one().id());
    var question = question("zoe", List.of(), null);
    for (var answer :
        List.of(
            postIn(superAdmin, path(both.one()), question),
            SignInHelper.callHelping(superAdmin, help, "POST", path(both.one()), question))) {
      answer.then().statusCode(404).body("code", equalTo("not-found"));
      assertThat(answer.asString()).doesNotContain("Zo", "count");
    }
  }

  /** Many with only a few different moments, so that the ID decides. No Reference is twice. */
  private void addMany(Practice practice, int count, String patient) {
    change(
        """
        CREATE TEMP TABLE many AS SELECT gen_random_uuid() AS pack,
            (row_number() OVER (ORDER BY free.n))::int AS n, digits
          FROM (SELECT n, '%5$s' || string_agg(substr('23456789', ((n / (8 ^ digit)::int) %% 8) + 1, 1),
                '' ORDER BY digit) AS digits
              FROM generate_series(1, %1$s + (SELECT count(*) FROM transfers.request)::int) n,
                generate_series(0, 4) digit GROUP BY n) free
          WHERE NOT EXISTS (SELECT FROM transfers.request r
            WHERE r.reference = left(digits, 3) || '-' || right(digits, 3))
          ORDER BY free.n LIMIT %1$s;
        INSERT INTO transfers.signing_pack (id, patient_name, previous_name, date_of_birth,
          patient_email, someone_else_signs, form_id, prepared_by, prepared_at, appointment_date,
          practice_id)
        SELECT pack, %6$s, CASE WHEN n %% 5 = 0 THEN 'Formerly Invented ' || n END, '1970-02-03',
          'mia@patient.example', false, gen_random_uuid(), '%2$s', '2026-12-20T01:00:00Z',
          CASE WHEN n %% 3 = 0 THEN DATE '2026-12-20' + n %% 10 END, '%3$s' FROM many;
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id, closed_reason, sent_to, sent_mark)
        SELECT gen_random_uuid(), pack, '%4$s', left(digits, 3) || '-' || right(digits, 3),
          CASE WHEN n %% 4 = 0 THEN 'CLOSED' ELSE 'OPENED' END,
          TIMESTAMPTZ '2026-12-21T01:00:00.123456Z' - n %% 7 * interval '1 microsecond',
          TIMESTAMPTZ '2026-12-20T01:00:00.123456Z' - n %% 7 * interval '1 microsecond', '%3$s',
          CASE WHEN n %% 4 = 0 THEN 'EXPIRED' END, 'records@old.example',
          gen_random_uuid() FROM many;
        DROP TABLE many\
        """
            .formatted(
                count,
                practice.practiceAdmin(),
                practice.id(),
                harbour,
                practice == both.one() ? "3" : "4",
                patient));
  }

  /** While somebody reads it, a new one comes, and one that is still to come finishes. */
  @Test
  void aLongAnswerComesInPartsWithNobodyMissingOrTwice() {
    addMany(
        both.one(),
        230,
        "'Invented ' || CASE WHEN n % 2 = 0 THEN 'Bramblewick' ELSE 'Bramblewich' END");
    var ids = new ArrayList<String>();
    var kinds = new ArrayList<Boolean>();
    Map<String, Object> after = null;
    String alana = null;
    do {
      var answer = postIn(session, path(both.one()), question("bramblewick", List.of(), after));
      answer.then().statusCode(200).body("count", equalTo(alana == null ? 230 : 231));
      var part = answer.jsonPath();
      assertThat(part.getList("found")).hasSizeLessThanOrEqualTo(PART);
      ids.addAll(part.getList("found.request.id"));
      kinds.addAll(part.getList("found.similar"));
      after = part.getMap("next");
      if (alana == null) {
        number++;
        // Before this place, because that appointment is the next one.
        alana =
            add(
                both.one(),
                harbour,
                "Alana Bramblewick",
                null,
                "SENT",
                "2026-12-01T01:00:00Z",
                clock.instant().toString().substring(0, 10),
                nextReference());
        var last =
            helper.asAdministrator(
                "SELECT id FROM transfers.request WHERE status = 'OPENED' AND id NOT IN ('%s')"
                    .formatted(String.join("','", ids)));
        change(
            "UPDATE transfers.request SET status = 'COMPLETE', status_since = '2026-12-22T01:00:00Z'"
                + " WHERE id = '%s'".formatted(last.getFirst()));
      }
    } while (after != null);
    assertThat(ids).hasSize(230).doesNotHaveDuplicates().doesNotContain(alana);
    // Those that are exactly so first, and then the similar ones.
    assertThat(kinds.subList(0, 115)).doesNotContain(true);
    assertThat(kinds.subList(115, 230)).doesNotContain(false);
    assertThat(search("bramblewick").getString("found[0].request.id")).isEqualTo(alana);
  }

  /** Whoever has several parts already gets them again in one answer. */
  @Test
  void soManyRowsAsAskedComeAtOnce() {
    addMany(both.one(), 130, "'Invented Bramblewick'");
    var all = askForRows(null, 500);
    assertThat(all.getList("found")).hasSize(130);
    assertThat(all.getMap("next")).isNull();
    var some = askForRows(null, 120);
    assertThat(some.getList("found")).hasSize(120);
    assertThat(some.getInt("count")).isEqualTo(130);
    var rest = askForRows(some.getMap("next"), 1);
    assertThat(rest.getString("found[0].request.id"))
        .isEqualTo(all.getString("found[120].request.id"));
    assertThat(rest.getMap("next")).isNotNull();
    assertThat(search("bramblewick").getList("found")).hasSize(PART);
  }

  private JsonPath askForRows(Map<String, Object> after, int rows) {
    var question = question("bramblewick", List.of(), after);
    question.put("rows", rows);
    var answer = postIn(session, path(both.one()), question);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** An appointment that was coming when the list began is past at midnight. */
  @Test
  void anAnswerThatBeganBeforeMidnightGoesOnInTheSameOrder() {
    addMany(both.one(), 120, "'Invented Bramblewick'");
    // Those without an appointment come after these.
    change(
        "UPDATE transfers.signing_pack SET appointment_date ="
            + " CASE WHEN prepared_by IS NOT NULL AND random() < 0.6 THEN DATE '2026-12-24' END");
    clock.stopAt(Instant.parse("2026-12-24T12:59:59Z"));
    session = practices.sessionOf(staff);
    var ids = new ArrayList<String>();
    Map<String, Object> after = null;
    do {
      var answer = postIn(session, path(both.one()), question("bramblewick", List.of(), after));
      answer.then().statusCode(200);
      ids.addAll(answer.jsonPath().getList("found.request.id"));
      after = answer.jsonPath().getMap("next");
      clock.forward(Duration.ofSeconds(1));
    } while (after != null);
    assertThat(ids).hasSize(120).doesNotHaveDuplicates();
    // One that begins now has another order.
    assertThat(askForRows(null, 500).<String>getList("found.request.id")).isNotEqualTo(ids);
  }

  /** Of the same moment, in the order of PostgreSQL, as in the lists. */
  @Test
  void theIdDecidesInTheEnd() {
    for (var count = 0; count < 24; count++) {
      add("Mia Bramblewick", null, count % 2 == 0 ? "SENT" : "COMPLETE");
    }
    var sql = "SELECT id FROM transfers.request WHERE status = '%s' ORDER BY id %s";
    var expected = new ArrayList<>(helper.asAdministrator(sql.formatted("SENT", "")));
    expected.addAll(helper.asAdministrator(sql.formatted("COMPLETE", "DESC")));
    assertThat(found("bramblewick")).containsExactlyElementsOf(expected);
  }

  /** So many are never read, and the answer says so instead of showing some of them. */
  @Test
  void tooManyAreNotShown() {
    addMany(both.one(), 10_000, "'Invented Patient' || n || ' Bramblewick'");
    // PostgreSQL does it by itself soon after so many have come.
    helper.asAdministrator("ANALYZE transfers.request, transfers.signing_pack");
    assertThat(search("bramblewick").getInt("count")).isEqualTo(10_000);
    assertThat(search("bramblewick").getBoolean("tooMany")).isFalse();
    add("Mia Bramblewick", null, "SENT");
    for (var answer : List.of(ask("bramblewick"), ask("", STATUSES))) {
      answer
          .then()
          .statusCode(200)
          .body("tooMany", equalTo(true))
          .body("found", hasSize(0))
          .body("count", equalTo(0))
          .body("next", nullValue());
    }
    assertThat(search("bramblewick", "SENT").getBoolean("tooMany")).isFalse();
    assertThat(found("mia bramblewick")).hasSize(1);
  }

  /** Its status changes after the search has found it and before its row is read. */
  @Test
  void oneThatGotAnotherStatusMeanwhileIsLeftOut() {
    var stays = add("Mia Bramblewick", null, "SENT");
    var changes = add("Mia Bramblewick", null, "SENT");
    var changed = new AtomicBoolean();
    var changing =
        standingFor(
            DataSource.class,
            (method, arguments) -> {
              var connection = (Connection) method.invoke(dataSource, arguments);
              return standingFor(
                  Connection.class,
                  (called, with) -> {
                    if (called.getName().equals("prepareStatement")
                        && ((String) with[0]).contains("r.id = ANY")) {
                      changed.set(true);
                      change(
                          "UPDATE transfers.request SET status = 'OPENED' WHERE id = '%s'"
                              .formatted(changes));
                    }
                    return called.invoke(connection, with);
                  });
            });
    var found =
        new Requests(
                places,
                new Transactions(changing),
                requestAnswers,
                notices,
                messages,
                reminders,
                extensions,
                uploads,
                linkKeys,
                gate,
                clock)
            .search(
                PracticeScope.of(both.one().id()),
                SignedIn.with(staff.id(), session),
                new SearchQuestion("mia", Set.of(Status.SENT), null, PART));
    assertThat(changed).isTrue();
    assertThat(found.requests().stream().map(one -> one.request().id().toString()))
        .containsExactly(stays);
  }

  /** As in the lists: the nearest coming appointment, then the oldest, then what ended last. */
  @Test
  void ofThoseThatFitAsWellTheOrderIsThatOfTheLists() {
    record One(String status, String when, String appointment) {}
    var order =
        List.of(
            new One("SENT", "2026-12-22T01:00:00Z", "2026-12-24"),
            new One("SENT", "2026-12-21T01:00:00Z", "2026-12-31"),
            new One("OPENED", "2026-11-01T01:00:00Z", null),
            new One("OPENED", "2026-12-02T01:00:00Z", "2026-12-23"),
            new One("SENT", "2026-12-23T01:00:00Z", null),
            new One("CLOSED", "2026-12-23T02:00:00Z", "2026-12-25"),
            new One("COMPLETE", "2026-12-01T01:00:00Z", null));
    var ids = new HashMap<Integer, String>();
    // From the last to the first, so that the order isn't the one in which they came.
    for (var index = order.size() - 1; index >= 0; index--) {
      var one = order.get(index);
      number++;
      ids.put(
          index,
          add(
              both.one(),
              harbour,
              ZOE,
              null,
              one.status(),
              one.when(),
              one.appointment(),
              nextReference()));
    }
    assertThat(found("zoe")).containsExactlyElementsOf(ids.values());
  }

  /**
   * BIG: 5,000 here and 5,000 elsewhere. This looks at what PostgreSQL reads: nothing of the other
   * practice. {@link #aSearchAmongManyEndsWithinTwoSeconds} looks at the time.
   */
  @ParameterizedTest
  // With only a few of others, PostgreSQL would read whole tables if it could.
  @ValueSource(ints = {5000, 5})
  void ofManyOnlyTheOwnOnesAreRead(int others) {
    addMany(both.one(), 5000, "'Invented Patient' || n || ' Bramblewick'");
    addMany(both.other(), others, "'Invented Patient' || n || ' Bramblewick'");
    helper.asAdministrator("ANALYZE transfers.request, transfers.signing_pack");
    var who = SignedIn.with(staff.id(), session);
    var scope = PracticeScope.of(both.one().id());
    var counts = new HashMap<String, Integer>();
    for (var typed : List.of("bramblewick", "bramblewich", "nobodyhere", "patient77", "harbour")) {
      var reads = new ArrayList<Reads>();
      // The real statements, as PostgreSQL counted what they read.
      var found =
          new Requests(
                  places,
                  new Transactions(countingReads(reads)),
                  requestAnswers,
                  notices,
                  messages,
                  reminders,
                  extensions,
                  uploads,
                  linkKeys,
                  gate,
                  clock)
              .search(scope, who, new SearchQuestion(typed, Set.of(), null, PART));
      counts.put(typed, found.count());
      assertThat(reads).as(typed).hasSize(1);
      assertThat(reads.getFirst().whole()).as("%s: whole table read", typed).isZero();
      // 5,000 of each table, and the 50 that are shown.
      assertThat(reads.getFirst().rows()).as("%s: rows read", typed).isBetween(10_000L, 10_200L);
    }
    assertThat(counts)
        .containsEntry("bramblewick", 5000)
        .containsEntry("bramblewich", 5000)
        .containsEntry("harbour", 5000)
        // With 770 to 779.
        .containsEntry("patient77", 11)
        .containsEntry("nobodyhere", 0);
  }

  /**
   * BIG: also the slowest question that is allowed, with as many words as possible, all misspelt.
   */
  @Test
  void aSearchAmongManyEndsWithinTwoSeconds() {
    var names =
        List.of(
            "Bramblewick",
            "Quillfeather",
            "Tamsinworth",
            "Aldersonne",
            "Featherston",
            "Marrowbank",
            "Thistlewood",
            "Vellacotte",
            "Szczepanska",
            "Cholmondel",
            "Winterbourne",
            "Ravenscroft");
    for (var practice : List.of(both.one(), both.other())) {
      addMany(practice, 5000, "'%s ' || n".formatted(String.join(" ", names)));
    }
    helper.asAdministrator("ANALYZE transfers.request, transfers.signing_pack");
    // Its second letter is missing.
    var misspelt =
        String.join(" ", names.stream().map(one -> one.charAt(0) + one.substring(2)).toList());
    // A server that has just started is slower, and that is another question.
    search(misspelt);
    for (var typed : List.of(misspelt, "bramblewick")) {
      var start = System.nanoTime();
      var answer = search(typed);
      var time = Duration.ofNanos(System.nanoTime() - start);
      assertThat(answer.getInt("count")).isEqualTo(5000);
      assertThat(time).as(typed).isLessThan(Duration.ofSeconds(2));
    }
    // The database compares only some of so many words, but each one counts.
    for (var name : names) {
      var typed = misspelt.replace(name.charAt(0) + name.substring(2), "Nobodyhere");
      assertThat(search(typed).getInt("count")).as(typed).isZero();
    }
  }

  /** How often a whole table was read, and how many rows of any. */
  private record Reads(long whole, long rows) {}

  /** Notes, before each transaction ends, what it read of the Requests. */
  private DataSource countingReads(List<Reads> reads) {
    return standingFor(
        DataSource.class,
        (method, arguments) -> {
          var connection = (Connection) method.invoke(dataSource, arguments);
          // PostgreSQL can still hold counts of the transactions before. Without this, it could let
          // go of them after they were noted here.
          try (var statement = connection.createStatement()) {
            statement.execute("SELECT pg_stat_force_next_flush()");
          }
          var before = readsSoFar(connection);
          return standingFor(
              Connection.class,
              (called, with) -> {
                if (called.getName().equals("commit")) {
                  var now = readsSoFar(connection);
                  reads.add(new Reads(now.whole - before.whole, now.rows - before.rows));
                }
                return called.invoke(connection, with);
              });
        });
  }

  private static Reads readsSoFar(Connection connection) throws SQLException {
    try (var statement = connection.createStatement();
        var answer =
            statement.executeQuery(
                """
                SELECT coalesce(sum(seq_scan), 0),
                  coalesce(sum(coalesce(idx_tup_fetch, 0) + seq_tup_read), 0)
                FROM pg_stat_xact_user_tables WHERE schemaname = 'transfers'
                  AND relname IN ('request', 'signing_pack')\
                """)) {
      answer.next();
      return new Reads(answer.getLong(1), answer.getLong(2));
    }
  }

  private interface Called {
    Object with(Method method, Object[] arguments)
        throws ReflectiveOperationException, SQLException;
  }

  private static <T> T standingFor(Class<T> type, Called called) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> called.with(method, arguments)));
  }

  private Callable<Integer> asks(Practice practice, String asking) {
    return () -> postIn(asking, path(practice), question("zoe", List.of(), null)).statusCode();
  }

  /**
   * Together with the questions about the list and the Map, so that others keep their connections.
   */
  @Test
  void onePersonHasOnlyTwoAtOnce() throws Exception {
    add(ZOE, null, "SENT");
    var again = practices.sessionOf(staff);
    var map = "/api/staff/practices/%s/requests/open".formatted(both.one().id());
    var answers =
        helper.whileAllWait(
            "LOCK TABLE transfers.signing_pack IN ACCESS EXCLUSIVE MODE",
            List.of(asks(both.one(), session), () -> getIn(again, map).statusCode()),
            () -> {
              ask("zoe").then().statusCode(503).body("code", equalTo("temporarily-unavailable"));
              // This one takes no place, because nothing is looked for.
              ask("x".repeat(2001)).then().statusCode(200).body("tooLong", equalTo(true));
            });
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
    assertThat(found("zoe")).hasSize(1);
  }

  private String sessionOfFifth() {
    var fifth = UUID.randomUUID();
    var email = remember("fifth.searching@clinic.example");
    change(
        """
        INSERT INTO core.person (id, email, name, role, practice_id, created_at)
        VALUES ('%s', '%s', 'Invented Fifth', 'STAFF', '%s', '%s')\
        """
            .formatted(fifth, email, both.one().id(), clock.instant()));
    return practices.sessionOf(new Person(fifth, email, null));
  }

  private Callable<Integer> asksList(Practice practice, String asking) {
    var list = "/api/staff/practices/%s/requests/list".formatted(practice.id());
    return () -> postIn(asking, list, Map.of("list", "OPEN")).statusCode();
  }

  private void assertAllAnswered(List<Callable<Integer>> works, Runnable meanwhile)
      throws Exception {
    var answers =
        helper.whileAllWait(
            "LOCK TABLE transfers.signing_pack IN ACCESS EXCLUSIVE MODE", works, meanwhile);
    assertThat(answers).hasSameSizeAs(works);
    for (var answer : answers) {
      assertThat(answer.get()).isEqualTo(200);
    }
  }

  private void isRefused(Practice practice, String asking) {
    postIn(asking, path(practice), question("zoe", List.of(), null))
        .then()
        .statusCode(503)
        .body("code", equalTo("temporarily-unavailable"));
  }

  /** Over list, Map and search together. The other practice still gets its places. */
  @Test
  void onePracticeHasOnlyFourAtOnce() throws Exception {
    var works = new ArrayList<Callable<Integer>>();
    for (var role : List.of("STAFF", "PRACTICE_ADMIN")) {
      var asking = practices.sessionOf(practices.person(both.one(), role));
      works.add(asks(both.one(), asking));
      works.add(asksList(both.one(), asking));
    }
    var other = practices.sessionOf(practices.person(both.other(), "STAFF"));
    works.add(asks(both.other(), other));
    works.add(asksList(both.other(), other));
    var fifth = sessionOfFifth();
    assertAllAnswered(works, () -> isRefused(both.one(), fifth));
    postIn(fifth, path(both.one()), question("zoe", List.of(), null)).then().statusCode(200);
  }

  /** So two of the eight places are always left for the list and the Map. */
  @Test
  void searchesLeavePlacesForTheList() throws Exception {
    var works = new ArrayList<Callable<Integer>>();
    for (var role : List.of("STAFF", "PRACTICE_ADMIN")) {
      var asking = practices.sessionOf(practices.person(both.one(), role));
      works.add(asks(both.one(), asking));
      works.add(asks(both.one(), asking));
    }
    var other = practices.sessionOf(practices.person(both.other(), "STAFF"));
    works.add(asks(both.other(), other));
    works.add(asks(both.other(), other));
    var last = practices.sessionOf(practices.person(both.other(), "PRACTICE_ADMIN"));
    works.add(asksList(both.other(), last));
    assertAllAnswered(works, () -> isRefused(both.other(), last));
    assertThat(asks(both.other(), last).call()).isEqualTo(200);
  }

  @Test
  void aPlaceComesBackAfterAnError() {
    helper.asAdministrator("ALTER TABLE transfers.signing_pack RENAME COLUMN name_words TO gone");
    try {
      for (var count = 0; count < 9; count++) {
        ask("zoe").then().statusCode(500);
      }
    } finally {
      helper.asAdministrator("ALTER TABLE transfers.signing_pack RENAME COLUMN gone TO name_words");
    }
    assertThat(found("zoe")).isEmpty();
  }

  @Test
  void whoWaitsTooLongIsAskedToTryAgain() throws Exception {
    add(ZOE, null, "SENT");
    helper.whileHeld(
        "LOCK TABLE transfers.signing_pack IN ACCESS EXCLUSIVE MODE",
        () -> ask("zoe").then().statusCode(503).body("code", equalTo("temporarily-unavailable")));
    assertThat(found("zoe")).hasSize(1);
  }
}
