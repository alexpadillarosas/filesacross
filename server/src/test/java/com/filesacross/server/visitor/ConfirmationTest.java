package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestSender.files;
import static com.filesacross.server.testing.TestSender.leaveOut;
import static com.filesacross.server.testing.TestSender.send;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.history.Actor;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.DeliveryWork;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Whoever sends a file says whose it is when its comparison can't (Story 4.5, FR-17). */
@ServerTest
class ConfirmationTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000ea"),
          "Upper Street Clinic",
          "Cowra",
          "0255501313",
          "7KQ-4TV");

  private static final Asked SURGERY =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000eb"),
          "Quarry Surgery",
          "Young",
          "0255501414",
          "GGG-GGJ");

  /** The name of somebody else's file can be their name. */
  private static final String FILE = remember("Ottoline Brambleby invented.pdf");

  private static final String OTHER_SENDER = remember("Casimir Colleague");
  private static final Duration TO_EMAIL = Duration.ofMinutes(5);
  private static final Duration TO_ANSWER = Duration.ofHours(72);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestSender sender;
  @Inject TestUploads store;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject SignedPapers papers;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject ScanWork scans;
  @Inject RemovalWork removals;
  @Inject DeliveryWork deliveries;
  @Inject EmailWorker emails;

  private Practice practice;
  private Opened opened;
  private Opened other;

  @BeforeEach
  void twoOpenedRequests() {
    helper.startEmpty();
    practice = practices.add().one();
    practices.nothingIsSigned();
    var all = requests.open(practice, How.DRAWN, List.of(CLINIC, SURGERY));
    opened = all.get(0);
    other = all.get(1);
    helper.asAdministrator("TRUNCATE core.history, core.email, transfers.file_confirmation");
    SentEmails.clear();
    sender.clear();
  }

  /** Q-15: whatever a test did. */
  @AfterEach
  void nothingPrivateIsInTheHistoryOrAnEmail() {
    clock.runNormally();
    var left = new ArrayList<>(helper.asAdministrator("SELECT h::text FROM core.history h"));
    left.addAll(helper.asAdministrator("SELECT e::text FROM core.email e"));
    SentEmails.all().forEach(email -> left.add(email.toString() + email.text()));
    assertThat(String.join("\n", left))
        .doesNotContain("Ottoline", TestSender.NAME, OTHER_SENDER, "invented.pdf", "Nguyễn");
    // The year of birth. An ID or something encrypted can have the same four signs by chance.
    assertThat(String.join("\n", left).replaceAll("[0-9a-f]{8}-[0-9a-f-]{27}", ""))
        .doesNotContainPattern("\\b1961\\b");
    sender.clear();
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  /** A file that somebody must look at. */
  private String asked(String name, Compared compared) {
    var file = sender.upload(opened, name);
    sender.check(file, compared);
    return file;
  }

  private String asked() {
    return asked(FILE, Compared.NOT_READABLE);
  }

  private String matched() {
    return asked("Right.pdf", Compared.MATCHED);
  }

  /** The question comes only after these were sent. */
  private String askedAfterSend(String... others) {
    var file = sender.upload(opened, FILE);
    send(opened, Stream.concat(Stream.of(others), Stream.of(file)).toArray(String[]::new))
        .then()
        .statusCode(200);
    sender.check(file, Compared.NOT_FOUND);
    return file;
  }

  private static Response answer(Opened by, String file, boolean isTheirs, String name) {
    var body = new HashMap<String, Object>();
    body.put("theirs", isTheirs);
    if (name != null) {
      body.put("name", name);
    }
    return by.post("/files/" + file + "/confirm", body);
  }

  private static Response answer(Opened by, String file, boolean isTheirs) {
    return answer(by, file, isTheirs, null);
  }

  private Response askAgain(String file) {
    return opened.post("/files/" + file + "/ask-again", null);
  }

  private Response cancel() {
    return cancel(files(opened).getString("sent.at"));
  }

  private Response cancel(String sentAt) {
    return opened.post("/files/cancel", Map.of("sentAt", sentAt));
  }

  private static void assertProblem(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
  }

  /** Somebody else with the same link, in another browser and with a code of their own. */
  private Opened colleague() {
    var colleague =
        new Opened(CLINIC, opened.request(), opened.token(), opened.link(), new HashMap<>());
    clock.forward(Duration.ofMinutes(1));
    emails.sendDue();
    SentEmails.clear();
    var sent =
        one("SELECT codes_sent FROM core.access_grant WHERE id = '%s'".formatted(opened.link()));
    colleague
        .post("/code", Map.of("token", opened.token(), "codesSent", Integer.parseInt(sent)))
        .then()
        .statusCode(200);
    emails.sendDue();
    var code = SentEmails.codeIn(SentEmails.all().getLast());
    // The first answer only gives a new browser the cookie that tells it from others.
    for (var expected : List.of(422, 200)) {
      var answer =
          colleague.post("/enter", Map.of("token", opened.token(), "code", code, "remember", true));
      answer.then().statusCode(expected);
      answer.getCookies().forEach((name, value) -> colleague.cookies().put(name, remember(value)));
    }
    return colleague;
  }

  private String stateOf(String file) {
    return one("SELECT state FROM core.incoming_file WHERE id = '%s'".formatted(file));
  }

  private String status() {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(opened.request()));
  }

  private String delivery() {
    return one("SELECT concat_ws(' ', state, returned_why) FROM transfers.delivery");
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' AND type LIKE '%%FILE%%' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(opened.request()));
  }

  /** What was said of which file by whom, in the order of the time. */
  private List<String> said() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', file_id, compared, name) FROM transfers.file_confirmation
        ORDER BY said_at, file_id\
        """);
  }

  private List<String> waiting() {
    return helper.asAdministrator(
        "SELECT template FROM core.email WHERE state = 'WAITING' ORDER BY template");
  }

  private JsonPath staffPage() {
    var staff = practices.person(practice, "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/open".formatted(practice.id(), opened.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    // Not the name of a file, and not which one it was.
    assertThat(answer.asString()).doesNotContain("Ottoline");
    return answer.jsonPath();
  }

  private void runAfter(Duration time) {
    clock.forward(time);
    deliveries.runDue();
  }

  // YES

  @ParameterizedTest
  @EnumSource(value = Compared.class, mode = EnumSource.Mode.EXCLUDE, names = "MATCHED")
  void aYesIsSaidWithTheNameOfWhoeverSendsIt(Compared compared) {
    var right = matched();
    var file = asked(FILE, compared);
    answer(opened, file, true)
        .then()
        .statusCode(200)
        .body("files.state", equalTo(List.of("PASSED", "CONFIRMED")))
        .body("files[1].compared", equalTo(compared.name()));
    // Until it is sent, it is only how the file stands.
    assertThat(said()).isEmpty();
    assertThat(history()).isEmpty();

    send(opened, right, file).then().statusCode(200);
    assertThat(said()).containsExactly(file + " " + compared + " " + TestSender.NAME);
    assertThat(history()).containsExactly("FILES_CONFIRMED VISITOR {\"FILES\": 1}");
    var entry = staffPage().getMap("history.find { it.event == 'FILES_CONFIRMED' }");
    assertThat(entry).containsEntry("saidBy", TestSender.NAME).containsEntry("files", 1);
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(files(opened).getString("answerBy")).isNull();
  }

  /** Nobody has said yet that it is for them. They only hear that a question is open. */
  @Test
  void staffHaveNoWayToAFileWithAnOpenQuestion() throws IOException {
    var matched = matched();
    var file = askedAfterSend(matched);
    var said = staffPage();
    assertThat(said.prettify()).doesNotContain(file, FILE);
    assertThat(said.getInt("checked.questions")).isEqualTo(1);
    // These of theirs take the ID of a file. One knows only files that were released, and the
    // others only the scan of a form on paper that waits at this Request.
    var download = "/api/staff/practices/{practice}/requests/{request}/files/{file}/download";
    var ofPaper = "/api/staff/practices/{practice}/requests/{request}/paper-form/files/{file}/";
    var paths = JsonPath.from(Files.readString(Path.of("openapi/staff.json"))).getMap("paths");
    assertThat(paths.keySet().stream().map(Object::toString).filter(one -> one.contains("{file}")))
        .containsExactlyInAnyOrder(
            download,
            ofPaper + "continue",
            ofPaper + "part",
            ofPaper + "finish",
            ofPaper + "remove");
    var staff = practices.person(practice, "STAFF");
    for (var one : List.of(file, matched)) {
      assertProblem(
          postIn(
              practices.sessionOf(staff),
              "/api/staff/practices/%s/requests/%s/files/%s/download"
                  .formatted(practice.id(), opened.request(), one),
              Map.of("openedBy", staff.email())),
          404,
          "not-found");
    }
    assertThat(history()).isEmpty();

    // The Request of these files isn't waiting for a form, so nothing is attached to it at all.
    var here = papers.desk(practice, opened.request(), staff);
    // Another one of the practice is, and a scan of its own can be sent there.
    var waiting = papers.desk(practice, waitingAtTheSamePractice(staff), staff);
    var added = waiting.post("/files/add", SignedPapers.file("scan.pdf", 5));
    added.then().statusCode(200);
    var scan = added.jsonPath().getString("file");
    papers.send(waiting, scan, "scan!".getBytes(StandardCharsets.UTF_8));
    var before = everythingAboutFiles();
    var sum = Map.of("number", 1, "checksum", "00".repeat(32));
    for (var one : List.of(file, matched)) {
      var path = "/files/" + one + "/";
      for (var by : List.of(here, waiting)) {
        var isHere = by == here;
        var status = isHere ? 409 : 404;
        var code = isHere ? "files-closed" : "not-found";
        assertProblem(by.post(path + "continue", Map.of("parts", List.of(sum))), status, code);
        assertProblem(by.post(path + "part", sum), status, code);
        assertProblem(by.press(path + "finish"), status, code);
      }
      assertProblem(here.press(path + "remove"), 409, "files-closed");
      // Also for one that is gone or never was, so it says nothing about this one.
      waiting.press(path + "remove").then().statusCode(204);
      waiting.press("/files/" + UUID.randomUUID() + "/remove").then().statusCode(204);
    }
    assertThat(everythingAboutFiles()).isEqualTo(before);
  }

  /** For another Patient, and nobody has signed it. */
  private String waitingAtTheSamePractice(Person staff) {
    var form =
        Map.of(
            "form",
            UUID.randomUUID(),
            "typedBy",
            staff.email(),
            "details",
            Map.of(
                "name",
                remember("Peregrine Waitingson"),
                "dateOfBirth",
                "23/4/1971",
                "email",
                remember("peregrine@waiting.example"),
                "someoneElseSigns",
                false),
            "oldPractices",
            List.of(CLINIC.entry()),
            "shown",
            List.of());
    var prepared =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/" + practice.id() + "/signing-packs",
            form);
    prepared.then().statusCode(200);
    return one(
        "SELECT id FROM transfers.request WHERE pack_id = '%s'"
            .formatted(prepared.jsonPath().getString("id")));
  }

  /** What is known of every file, what was written about any, and what the store was asked for. */
  private List<String> everythingAboutFiles() {
    var all =
        new ArrayList<>(
            helper.asAdministrator(
                """
                SELECT t::text FROM core.incoming_file t UNION ALL SELECT t::text FROM core.incoming_part t
                UNION ALL SELECT t::text FROM core.upload_start t
                UNION ALL SELECT t::text FROM core.refused_file t
                UNION ALL SELECT t::text FROM transfers.delivery t
                UNION ALL SELECT t::text FROM core.history t ORDER BY 1\
                """));
    for (var question : TestUploads.Question.values()) {
      all.add(question + " " + store.times(question));
    }
    return all;
  }

  /** What the program could tell is nobody's statement. */
  @Test
  void whatMatchedIsConfirmedByNobody() {
    send(opened, matched()).then().statusCode(200);
    assertThat(said()).isEmpty();
    assertThat(history()).isEmpty();
  }

  /** Nobody is named who only answered: in a draft, whoever sends it says so. */
  @Test
  void whoeverSendsSaysItAlsoForAColleague() {
    var first = asked("a.pdf", Compared.NOT_FOUND);
    var second = asked("b.pdf", Compared.DIFFERENT);
    var colleague = colleague();
    answer(opened, first, true).then().statusCode(200);
    answer(colleague, second, true, OTHER_SENDER).then().statusCode(200);
    assertThat(files(opened).getList("files.state")).containsExactly("CONFIRMED", "CONFIRMED");
    send(opened, first, second).then().statusCode(200);
    assertThat(said())
        .containsExactlyInAnyOrder(
            first + " NOT_FOUND " + TestSender.NAME, second + " DIFFERENT " + TestSender.NAME);
    assertThat(history()).containsExactly("FILES_CONFIRMED VISITOR {\"FILES\": 2}");
  }

  /**
   * The page of whoever sends doesn't show yet what a colleague said, so it doesn't say either that
   * they vouch for it. The other way round, a yes that was taken back isn't said again.
   */
  @Test
  void nobodyVouchesForWhatTheirPageDidNotShow() {
    var file = sender.upload(opened, FILE);
    var shown = TestSender.confirmed(opened);
    sender.check(file, Compared.NOT_READABLE);
    answer(colleague(), file, true).then().statusCode(200);
    assertProblem(
        send(opened, UUID.randomUUID(), List.of(file), shown, TestSender.NAME),
        409,
        "files-changed");
    assertThat(said()).isEmpty();
    assertThat(delivery()).isEqualTo("DRAFT");
    send(opened, UUID.randomUUID(), List.of(file), List.of(file), TestSender.NAME)
        .then()
        .statusCode(200);
    assertThat(said()).containsExactly(file + " NOT_READABLE " + TestSender.NAME);
  }

  @Test
  void nobodyVouchesForWhatNobodyWasAskedAbout() {
    var right = matched();
    assertProblem(
        send(opened, UUID.randomUUID(), List.of(right), List.of(right), TestSender.NAME),
        409,
        "files-changed");
    assertProblem(
        opened.post(
            "/send",
            Map.of(
                "press", UUID.randomUUID(), "files", List.of(right), "name", "A", "kind", "FULL")),
        400,
        "bad-request");
    assertThat(said()).isEmpty();
    assertThat(delivery()).isEqualTo("DRAFT");
  }

  // NO and LAST_ONE

  @Test
  void aNoDeletesTheFileAtOnceAndStopsNothing() {
    var right = matched();
    var file = asked();
    answer(opened, file, false)
        .then()
        .statusCode(200)
        .body("files.id", equalTo(List.of(right)))
        .body("refused.id", equalTo(List.of(file)))
        .body("refused[0].why", equalTo("NOT_THEIRS"))
        .body("refused[0].name", equalTo(FILE));
    assertThat(stateOf(file)).isEqualTo("REMOVING");
    assertThat(one("SELECT count(name) FROM core.incoming_file WHERE id = '" + file + "'"))
        .isEqualTo("0");
    assertThat(history()).containsExactly("FILE_NOT_THEIRS VISITOR {\"FILES\": 1}");
    assertThat(waiting()).isEmpty();
    // Nobody at the practice has to do anything, and nothing seems to be wrong with the Request.
    assertThat(staffPage().getList("perhapsWrong")).isEmpty();
    removals.runDue();
    assertThat(store.countFiles()).isEqualTo(1);

    send(opened, right).then().statusCode(200).body("refused", equalTo(List.of()));
    assertThat(one("SELECT count(*) FROM core.refused_file")).isEqualTo("0");
    // The Record isn't incomplete without it (D-24).
    assertThat(history()).noneMatch(line -> line.startsWith("FILES_LEFT_OUT"));
    assertThat(said()).isEmpty();
  }

  @Test
  void whoeverGoesOnWithoutItForgetsItsName() {
    matched();
    var file = asked();
    answer(opened, file, false).then().statusCode(200);
    leaveOut(opened, file).then().statusCode(200).body("refused", equalTo(List.of()));
    assertThat(one("SELECT count(*) FROM core.refused_file")).isEqualTo("0");
    assertThat(history()).containsExactly("FILE_NOT_THEIRS VISITOR {\"FILES\": 1}");
  }

  /** The first answer was lost, or a colleague gave it. */
  @Test
  void whoeverLeavesItOutASecondTimeFindsItDone() {
    var right = matched();
    var file = asked();
    answer(opened, file, false).then().statusCode(200);
    for (var time = 0; time < 2; time++) {
      leaveOut(opened, file)
          .then()
          .statusCode(200)
          .body("refused", equalTo(List.of()))
          .body("files.id", equalTo(List.of(right)));
    }
    assertProblem(leaveOut(other, file), 404, "not-found");
  }

  /**
   * A refused file is missing until another one is certainly the right one. Until then it only
   * waits, and nobody is asked about it.
   */
  @ParameterizedTest
  @CsvSource({
    "NO, false",
    "NO, true",
    "REFUSED, false",
    "REFUSED, true",
    "REMOVED, false",
    "REMOVED, true",
    "YES, false",
    "YES, true",
    "MATCHED, false",
    "MATCHED, true"
  })
  void aReplacedFileIsMissingUntilAnotherOneIsRight(String what, boolean isSent) {
    var right = matched();
    var bad = sender.upload(opened, "b.pdf");
    sender.check(bad, new Answer.Refused(RefusedWhy.OTHER_PERSON, null));
    var next = sender.upload(opened, "c.pdf", bad);
    if (isSent) {
      send(opened, right, next).then().statusCode(200).body("refused", equalTo(List.of()));
      runAfter(TO_ANSWER);
      assertThat(waiting()).doesNotContain("FILES_NEED_ANSWER");
      assertThat(status()).isEqualTo("BEING_CHECKED");
      emails.sendDue();
      requests.enter(opened);
      assertThat(files(opened).getString("answerBy")).isNull();
    }
    if (what.equals("REFUSED")) {
      sender.check(next, new Answer.Refused(RefusedWhy.DAMAGED, null));
    } else {
      sender.check(next, what.equals("MATCHED") ? Compared.MATCHED : Compared.NOT_FOUND);
    }
    if (!what.equals("REFUSED")) {
      assertThat(files(opened).getList("refused")).isEmpty();
      assertThat(staffPage().getList("perhapsWrong")).isEmpty();
    }
    switch (what) {
      case "NO" -> answer(opened, next, false).then().statusCode(200);
      case "YES" -> answer(opened, next, true, TestSender.NAME).then().statusCode(200);
      case "REMOVED" -> opened.post("/files/" + next + "/remove", null).then().statusCode(204);
      default -> {}
    }
    if (what.equals("YES") || what.equals("MATCHED")) {
      assertThat(files(opened).getList("refused")).isEmpty();
      if (!isSent) {
        send(opened, right, next).then().statusCode(200);
      }
      assertThat(one("SELECT count(*) FROM core.refused_file")).isEqualTo("0");
      deliveries.runDue();
      assertThat(history()).noneMatch(line -> line.startsWith("FILES_LEFT_OUT"));
      return;
    }
    assertThat(files(opened).<String>getList("refused.id")).contains(bad);
    assertThat(files(opened).getList("refused.leftOut")).doesNotContain(true);
    assertThat(staffPage().getList("perhapsWrong.why")).containsExactly("OTHER_PERSON");
    if (isSent) {
      // Somebody must say what to do about it, with all the time that there is.
      assertThat(Instant.parse(files(opened).getString("answerBy")))
          .isEqualTo(clock.instant().plus(TO_ANSWER));
      deliveries.runDue();
      assertThat(delivery()).isEqualTo("SENT");
      runAfter(TO_EMAIL);
      // The Super Admin also hears that a scan took days, which isn't about this.
      assertThat(waiting())
          .filteredOn(template -> template.startsWith("FILES_"))
          .containsExactly("FILES_NEED_ANSWER");
      leaveOut(opened, next).then().statusCode(200);
      leaveOut(opened, bad).then().statusCode(200).body("answerBy", nullValue());
    } else {
      assertProblem(send(opened, right), 409, "files-refused");
      leaveOut(opened, next).then().statusCode(200);
      assertProblem(send(opened, right), 409, "files-refused");
      leaveOut(opened, bad).then().statusCode(200);
      send(opened, right).then().statusCode(200);
    }
    assertThat(history())
        .contains(
            "FILES_LEFT_OUT VISITOR {\"FILES\": %d}".formatted(what.equals("REFUSED") ? 2 : 1));
  }

  /** In a draft a yes can be taken back, so only Send says that the other one is the right one. */
  @Test
  void aYesThatIsTakenBackForgetsNothing() {
    var right = matched();
    var bad = sender.upload(opened, "b.pdf");
    sender.check(bad, new Answer.Refused(RefusedWhy.PASSWORD, null));
    var next = sender.upload(opened, "c.pdf", bad);
    sender.check(next, Compared.NOT_FOUND);
    answer(opened, next, true).then().statusCode(200);
    assertThat(files(opened).getList("refused")).isEmpty();
    askAgain(next).then().statusCode(200);
    answer(opened, next, false).then().statusCode(200);
    assertThat(files(opened).getList("refused.id")).containsExactly(bad, next);
    assertProblem(send(opened, right), 409, "files-refused");
  }

  /** The name of somebody else's file is nobody's business once nobody goes on. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theNameOfSomebodyElsesFileGoesWithTheTimeOfTheDraft(boolean isBesideAnother) {
    var bad = sender.upload(opened, "b.pdf");
    sender.check(bad, new Answer.Refused(RefusedWhy.PASSWORD, null));
    if (isBesideAnother) {
      matched();
    }
    answer(opened, asked(), false).then().statusCode(200);
    clock.forward(Duration.ofHours(23));
    removals.runDue();
    assertThat(one("SELECT count(*) FROM core.refused_file WHERE why = 'NOT_THEIRS'"))
        .isEqualTo("1");
    clock.forward(Duration.ofHours(1).plusSeconds(1));
    removals.runDue();
    // The reason of the other one stays, as before.
    assertThat(helper.asAdministrator("SELECT why FROM core.refused_file"))
        .containsExactly("PASSWORD");
  }

  @ParameterizedTest
  @ValueSource(strings = {"NO_ANSWER", "NOT_CHECKED"})
  void theNameOfSomebodyElsesFileGoesWithWhatWasSent(String why) {
    var right = matched();
    var slow = sender.upload(opened, "b.pdf");
    var file = askedAfterSend(right, slow);
    if (why.equals("NO_ANSWER")) {
      sender.check(slow, Compared.MATCHED);
    }
    answer(opened, file, false).then().statusCode(200);
    if (why.equals("NOT_CHECKED")) {
      leaveOut(opened, file);
      // Another one, with a choice that is still open.
      helper.asAdministrator(
          """
          INSERT INTO core.refused_file (id, practice_id, subject_id, name, size, why, refused_at, noted)
          SELECT gen_random_uuid(), practice_id, id, 'Invented.pdf', 3, 'NOT_THEIRS',
            sent_at + interval '6 days', 'REFUSED' FROM transfers.delivery\
          """);
      runAfter(Duration.ofDays(7));
    } else {
      runAfter(TO_ANSWER);
    }
    assertThat(delivery()).isEqualTo("DRAFT " + why);
    assertThat(one("SELECT count(*) FROM core.refused_file")).isEqualTo("0");
  }

  /** Blank files that somebody adds and takes away again and again push nothing far down. */
  @Test
  void whoeverTakesVeryManyFilesAwayDoesNotFillTheHistory() {
    for (var time = 0; time < 21; time++) {
      answer(opened, asked(), false).then().statusCode(200);
    }
    assertThat(history()).hasSize(20).allMatch(line -> line.startsWith("FILE_NOT_THEIRS"));
    // The removal of what was sent counts together with them.
    var right = matched();
    var second = asked("b.pdf", Compared.MATCHED);
    send(opened, right, second).then().statusCode(200);
    opened.post("/files/" + second + "/remove", null).then().statusCode(204);
    assertThat(history()).noneMatch(line -> line.startsWith("SENT_FILE_REMOVED"));
    cancel().then().statusCode(200);
    clock.forward(Duration.ofHours(24));
    requests.enter(opened);
    answer(opened, asked(), false).then().statusCode(200);
    assertThat(history()).filteredOn(line -> line.startsWith("FILE_NOT_THEIRS")).hasSize(21);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void afterTheLastNoAnotherFileBeginsAnew(boolean isInItsPlace) {
    var first = asked();
    var second = asked("b.pdf", Compared.DIFFERENT);
    answer(opened, first, false).then().statusCode(200);
    answer(opened, second, false).then().statusCode(200).body("files", equalTo(List.of()));
    assertThat(files(opened).getList("refused.why")).containsExactly("NOT_THEIRS", "NOT_THEIRS");
    assertThat(files(opened).getBoolean("open")).isTrue();
    var right = sender.upload(opened, "Right.pdf", isInItsPlace ? first : null);
    assertThat(files(opened).getList("refused")).isEmpty();
    sender.check(right, Compared.MATCHED);
    send(opened, right).then().statusCode(200);
  }

  /** What wasn't accepted is still to be answered. */
  @Test
  void aNoAnswersNothingAboutARefusedFile() {
    var refused = sender.upload(opened, "b.pdf");
    sender.check(refused, new Answer.Refused(RefusedWhy.PASSWORD, null));
    answer(opened, asked(), false).then().statusCode(200);
    var right = matched();
    assertThat(files(opened).getList("refused.why"))
        .containsExactlyInAnyOrder("PASSWORD", "NOT_THEIRS");
    assertProblem(send(opened, right), 409, "files-refused");
    leaveOut(opened, refused).then().statusCode(200);
    send(opened, right).then().statusCode(200);
    assertThat(history()).contains("FILES_LEFT_OUT VISITOR {\"FILES\": 1}");
  }

  // NOT_OPENED: nobody was asked

  static Stream<Arguments> notAsked() {
    return Stream.of("UPLOADING", "SCANNING", "CHECKING", "MATCHED", "REMOVED", "REFUSED")
        .flatMap(state -> Stream.of(true, false).map(isSent -> Arguments.of(state, isSent)))
        .filter(row -> !(row.get()[0].equals("UPLOADING") && row.get()[1].equals(true)));
  }

  @ParameterizedTest
  @MethodSource("notAsked")
  void anAnswerThatNobodyAskedForChangesNothing(String state, boolean isSent) {
    var right = matched();
    var file = state.equals("UPLOADING") ? begun() : sender.upload(opened, FILE);
    if (isSent) {
      send(opened, right, file).then().statusCode(200);
    }
    switch (state) {
      case "CHECKING" -> sender.scan(file);
      case "MATCHED" -> sender.check(file, Compared.MATCHED);
      case "REMOVED" -> opened.post("/files/" + file + "/remove", null).then().statusCode(204);
      case "REFUSED" -> sender.check(file, new Answer.Refused(RefusedWhy.OTHER_PERSON, null));
      default -> {}
    }
    var before = one("SELECT f::text FROM core.incoming_file f WHERE id = '" + file + "'");
    var historyBefore = history();
    for (var isTheirs : List.of(true, false)) {
      assertProblem(answer(opened, file, isTheirs, TestSender.NAME), 404, "not-found");
    }
    assertProblem(askAgain(file), isSent ? 409 : 404, isSent ? "files-closed" : "not-found");
    assertThat(one("SELECT f::text FROM core.incoming_file f WHERE id = '" + file + "'"))
        .isEqualTo(before);
    assertThat(history()).isEqualTo(historyBefore);
    assertThat(said()).isEmpty();
  }

  private String begun() {
    var added =
        opened.post(
            "/files/add",
            Map.of("press", UUID.randomUUID(), "name", FILE, "size", 18, "modified", 1));
    added.then().statusCode(200);
    return added.jsonPath().getString("file");
  }

  @Test
  void thereIsNoDefaultAnswer() {
    var file = asked();
    assertProblem(opened.post("/files/" + file + "/confirm", Map.of()), 400, "bad-request");
    assertProblem(
        opened.post("/files/" + file + "/confirm", Map.of("name", "A")), 400, "bad-request");
    assertProblem(opened.post("/files/cancel", Map.of()), 400, "bad-request");
    assertThat(stateOf(file)).isEqualTo("NEEDS_CONFIRMATION");
  }

  /** Q-50: a file of another link looks like one that doesn't exist. */
  @Test
  void nobodyAnswersForTheFileOfAnotherLink() {
    var file = asked();
    sender.upload(other, "b.pdf");
    for (var isTheirs : List.of(true, false)) {
      assertProblem(answer(other, file, isTheirs), 404, "not-found");
    }
    assertProblem(other.post("/files/" + file + "/ask-again", null), 404, "not-found");
    assertThat(stateOf(file)).isEqualTo("NEEDS_CONFIRMATION");
    assertThat(files(other).getList("files.state")).containsExactly("CHECKING");
  }

  // TWO_PEOPLE

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theFirstAnswerCountsAndTheSecondIsTold(boolean isTheirs) {
    matched();
    var file = asked();
    answer(opened, file, isTheirs).then().statusCode(200);
    var before = files(opened).prettify();
    answer(opened, file, isTheirs).then().statusCode(200);
    assertProblem(answer(opened, file, !isTheirs), 409, "file-answered");
    assertThat(files(opened).prettify()).isEqualTo(before);
    assertThat(history()).hasSize(isTheirs ? 0 : 1);
  }

  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void ofTwoAnswersAtOnceOneCounts(boolean isYesFirst, boolean isSent) throws Exception {
    var right = matched();
    var file = isSent ? askedAfterSend(right) : asked();
    var colleague = colleague();
    Callable<Response> yes = () -> answer(opened, file, true, TestSender.NAME);
    Callable<Response> no = () -> answer(colleague, file, false);
    var done =
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            isYesFirst ? List.of(yes, no) : List.of(no, yes),
            () -> {});
    done.get(0).get().then().statusCode(200);
    assertProblem(done.get(1).get(), 409, "file-answered");
    assertThat(stateOf(file)).isEqualTo(isYesFirst ? "CLEARED" : "REMOVING");
    assertThat(said()).hasSize(isYesFirst && isSent ? 1 : 0);
  }

  // CHANGED_MIND and SEND_WITH_OPEN

  @Test
  void aYesCanBeTakenBackUntilItIsSent() {
    var file = asked();
    assertProblem(send(opened, file), 409, "files-waiting");
    answer(opened, file, true).then().statusCode(200);
    askAgain(file)
        .then()
        .statusCode(200)
        .body("files[0].state", equalTo("QUESTION"))
        .body("files[0].compared", equalTo("NOT_READABLE"));
    // It is open since before.
    askAgain(file).then().statusCode(200);
    assertProblem(send(opened, file), 409, "files-waiting");
    assertThat(delivery()).isEqualTo("DRAFT");
    answer(opened, file, true).then().statusCode(200);
    send(opened, file).then().statusCode(200);
    assertProblem(askAgain(file), 409, "files-closed");
    assertThat(stateOf(file)).isEqualTo("CLEARED");
    // One who changed their mind leaves no trace of it.
    assertThat(history()).containsExactly("FILES_CONFIRMED VISITOR {\"FILES\": 1}");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aChangeAtTheMomentOfSend(boolean isChangeFirst) throws Exception {
    var file = asked();
    answer(opened, file, true).then().statusCode(200);
    Callable<Response> change = () -> askAgain(file);
    Callable<Response> sending = () -> send(opened, file);
    var done =
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            isChangeFirst ? List.of(change, sending) : List.of(sending, change),
            () -> {});
    done.get(0).get().then().statusCode(200);
    assertProblem(done.get(1).get(), 409, isChangeFirst ? "files-waiting" : "files-closed");
    assertThat(stateOf(file)).isEqualTo(isChangeFirst ? "NEEDS_CONFIRMATION" : "CLEARED");
    assertThat(said()).hasSize(isChangeFirst ? 0 : 1);
  }

  // AFTER_SEND

  @Test
  void aYesAfterSendNeedsAName() {
    var file = askedAfterSend(matched());
    assertThat(staffPage().getInt("checked.questions")).isEqualTo(1);
    assertThat(files(opened).getString("answerBy")).isNotNull();
    for (var name : new String[] {null, "", " \u200b "}) {
      assertProblem(answer(opened, file, true, name), 422, "name-missing");
    }
    assertProblem(answer(opened, file, true, "a".repeat(201)), 422, "name-too-long");
    assertThat(stateOf(file)).isEqualTo("NEEDS_CONFIRMATION");
    assertThat(said()).isEmpty();

    answer(opened, file, true, "  " + OTHER_SENDER + " ")
        .then()
        .statusCode(200)
        .body("files.state", equalTo(List.of("PASSED", "CONFIRMED")))
        .body("answerBy", nullValue());
    answer(opened, file, true).then().statusCode(200);
    assertThat(said()).containsExactly(file + " NOT_FOUND " + OTHER_SENDER);
    assertThat(history()).containsExactly("FILES_CONFIRMED VISITOR {\"FILES\": 1}");
    // Whoever sent them didn't say it.
    var page = staffPage();
    assertThat(page.getString("history.find { it.event == 'FILES_CONFIRMED' }.saidBy"))
        .isEqualTo(OTHER_SENDER);
    assertThat(page.getInt("checked.questions")).isZero();
    assertThat(delivery()).isEqualTo("SENT");
  }

  @Test
  void theQuestionLeavesByEmailAfterFiveMinutesWithoutADetail() {
    var file = askedAfterSend(matched());
    runAfter(TO_EMAIL.minusSeconds(1));
    assertThat(waiting()).isEmpty();
    runAfter(Duration.ofSeconds(1));
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    deliveries.runDue();
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email ->
            assertThat(email.text())
                .contains("we need your answer about some of them", "Use the link in our earlier")
                .doesNotContain("http", OpenedRequests.PATIENT));
    // It isn't asked by email a second time.
    runAfter(TO_EMAIL);
    assertThat(waiting()).isEmpty();
    answer(opened, file, true, TestSender.NAME).then().statusCode(200);
    runAfter(TO_ANSWER);
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(SentEmails.all()).hasSize(1);
  }

  /** Two that come one after the other are one email. After an answer, a later one is another. */
  @Test
  void whatIsAskedLaterIsToldOnceSomebodyAnswered() {
    var files = Stream.of("a.pdf", "b.pdf", "c.pdf").map(n -> sender.upload(opened, n)).toList();
    send(opened, files.toArray(String[]::new)).then().statusCode(200);
    sender.check(files.get(0), Compared.NOT_FOUND);
    runAfter(TO_EMAIL);
    emails.sendDue();
    clock.forward(Duration.ofSeconds(1));
    sender.check(files.get(1), Compared.NOT_FOUND);
    runAfter(TO_EMAIL.multipliedBy(2));
    assertThat(waiting()).isEmpty();
    answer(opened, files.get(0), true, TestSender.NAME).then().statusCode(200);
    deliveries.runDue();
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    // Nothing is asked any more before it leaves.
    answer(opened, files.get(1), true, TestSender.NAME).then().statusCode(200);
    assertThat(waiting()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void anAnswerAtTheEndOfTheTime(boolean isJobFirst, boolean isTheirs) throws Exception {
    var right = matched();
    var file = askedAfterSend(right);
    clock.forward(TO_ANSWER);
    emails.sendDue();
    requests.enter(opened);
    Callable<Response> end =
        () -> {
          deliveries.runDue();
          return null;
        };
    Callable<Response> given = () -> answer(opened, file, isTheirs, TestSender.NAME);
    var done =
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            isJobFirst ? List.of(end, given) : List.of(given, end),
            () -> {});
    done.get(isJobFirst ? 0 : 1).get();
    var answer = done.get(isJobFirst ? 1 : 0).get();
    if (isJobFirst) {
      assertProblem(answer, 404, "not-found");
      assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
      assertThat(stateOf(right)).isEqualTo("REMOVING");
      assertThat(stateOf(file)).isEqualTo("REMOVING");
      assertThat(said()).isEmpty();
    } else {
      answer.then().statusCode(200);
      assertThat(delivery()).isEqualTo("SENT");
      assertThat(stateOf(right)).isEqualTo("CLEARED");
    }
  }

  /** The newest answer, or the newest question: an answer never leaves less time for the next. */
  @ParameterizedTest
  @ValueSource(strings = {"YES", "NO", "REMOVED"})
  void anAnswerNeverBringsTheEndCloser(String how) {
    var first = sender.upload(opened, FILE);
    var second = sender.upload(opened, "b.pdf");
    send(opened, first, second).then().statusCode(200);
    sender.check(first, Compared.NOT_FOUND);
    clock.forward(Duration.ofHours(10));
    sender.check(second, Compared.NOT_FOUND);
    requests.enter(opened);
    var before = clock.instant().plus(TO_ANSWER);
    assertThat(Instant.parse(files(opened).getString("answerBy"))).isEqualTo(before);
    clock.forward(Duration.ofHours(65));
    emails.sendDue();
    requests.enter(opened);
    if (how.equals("REMOVED")) {
      opened.post("/files/" + second + "/remove", null).then().statusCode(204);
    } else {
      answer(opened, second, how.equals("YES"), TestSender.NAME).then().statusCode(200);
    }
    var end = clock.instant().plus(TO_ANSWER);
    assertThat(Instant.parse(files(opened).getString("answerBy"))).isEqualTo(end);
    deliveries.runDue();
    runAfter(TO_ANSWER.minusSeconds(1));
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(stateOf(first)).isEqualTo("NEEDS_CONFIRMATION");
    runAfter(Duration.ofSeconds(1));
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
  }

  /** Nobody asked about it, so nothing is answered, and whoever answers nothing gets one email. */
  @Test
  void removingAnotherFileIsNoAnswer() {
    var right = matched();
    var second = asked("b.pdf", Compared.MATCHED);
    askedAfterSend(right, second);
    var end = files(opened).getString("answerBy");
    runAfter(TO_EMAIL);
    emails.sendDue();
    opened.post("/files/" + second + "/remove", null).then().statusCode(204);
    assertThat(files(opened).getString("answerBy")).isEqualTo(end);
    assertThat(one("SELECT answered_at IS NULL FROM transfers.delivery")).isEqualTo("t");
  }

  /** A "no" opens a question of its own: what becomes of the others. It has its own time. */
  @Test
  void theChoiceAfterANoHasItsOwnTimeAndEmail() {
    var file = askedAfterSend(matched());
    runAfter(TO_EMAIL);
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    clock.forward(Duration.ofHours(10));
    requests.enter(opened);
    SentEmails.clear();
    answer(opened, file, false).then().statusCode(200);
    assertThat(Instant.parse(files(opened).getString("answerBy")))
        .isEqualTo(clock.instant().plus(TO_ANSWER));
    runAfter(TO_EMAIL.minusSeconds(1));
    assertThat(waiting()).isEmpty();
    runAfter(Duration.ofSeconds(1));
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    emails.sendDue();
    runAfter(TO_ANSWER.minus(TO_EMAIL).minusSeconds(1));
    assertThat(waiting()).isEmpty();
    assertThat(delivery()).isEqualTo("SENT");
    runAfter(Duration.ofSeconds(1));
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
  }

  /** Nobody can say which of the two said which, so nobody is named wrongly. */
  @Test
  void twoAnswersAtTheSameMomentNameNobody() {
    var first = sender.upload(opened, FILE);
    var second = sender.upload(opened, "b.pdf");
    send(opened, first, second).then().statusCode(200);
    sender.check(first, Compared.NOT_FOUND);
    sender.check(second, Compared.NOT_FOUND);
    answer(opened, first, true, TestSender.NAME).then().statusCode(200);
    answer(opened, second, true, OTHER_SENDER).then().statusCode(200);
    assertThat(one("SELECT count(DISTINCT said_at) FROM transfers.file_confirmation"))
        .isEqualTo("1");
    assertThat(
            staffPage()
                .<Map<String, Object>>getList("history.findAll { it.event == 'FILES_CONFIRMED' }"))
        .hasSize(2)
        .allSatisfy(entry -> assertThat(entry.get("saidBy")).isNull());
  }

  // NO_AFTER_SEND and LAST_AFTER_SEND

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void afterANoTheSenderChoosesWhatBecomesOfTheOthers(boolean isReplaced) {
    var right = matched();
    var file = askedAfterSend(right);
    answer(opened, file, false)
        .then()
        .statusCode(200)
        .body("open", equalTo(false))
        .body("refused[0].why", equalTo("NOT_THEIRS"));
    assertThat(history()).containsExactly("FILE_NOT_THEIRS VISITOR {\"FILES\": 1}");
    assertThat(files(opened).getString("answerBy")).isNotNull();
    assertThat(staffPage().getInt("checked.questions")).isEqualTo(1);
    if (isReplaced) {
      opened.post("/files/take-back", null).then().statusCode(200);
      assertThat(delivery()).isEqualTo("DRAFT REPLACING");
      assertThat(status()).isEqualTo("OPENED");
    } else {
      leaveOut(opened, file)
          .then()
          .statusCode(200)
          .body("refused", equalTo(List.of()))
          .body("answerBy", nullValue());
      assertThat(delivery()).isEqualTo("SENT");
      runAfter(TO_ANSWER);
      assertThat(status()).isEqualTo("BEING_CHECKED");
    }
    // Nobody reads that it wasn't accepted, or that the Record isn't complete.
    deliveries.runDue();
    assertThat(history())
        .noneMatch(line -> line.startsWith("FILES_REFUSED") || line.startsWith("FILES_LEFT_OUT"));
    assertThat(stateOf(right)).isEqualTo("CLEARED");
  }

  /** As a refused one: nothing goes on while nobody has said what to do. */
  @Test
  void withoutAChoiceAfterANoEverythingIsDeleted() {
    var right = matched();
    var file = askedAfterSend(right);
    answer(opened, file, false).then().statusCode(200);
    runAfter(TO_EMAIL);
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    runAfter(TO_ANSWER);
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
    assertThat(stateOf(right)).isEqualTo("REMOVING");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theLastNoOpensTheRequestAtOnce(boolean isBesideARefusal) {
    String file;
    if (isBesideARefusal) {
      var bad = sender.upload(opened, "b.pdf");
      file = askedAfterSend(bad);
      sender.check(bad, new Answer.Refused(RefusedWhy.PASSWORD, null));
      deliveries.runDue();
    } else {
      file = askedAfterSend();
    }
    answer(opened, file, false)
        .then()
        .statusCode(200)
        .body("open", equalTo(true))
        .body("returned", equalTo("NOT_THEIRS"))
        .body("files", equalTo(List.of()));
    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT NOT_THEIRS");
    assertThat(waiting()).isEmpty();
    assertThat(staffPage().getList("refusedToo.why"))
        .isEqualTo(isBesideARefusal ? List.of("PASSWORD") : List.of());
    assertThat(files(opened).getList("refused.why")).hasSize(isBesideARefusal ? 2 : 1);
    assertThat(history())
        .contains("FILE_NOT_THEIRS VISITOR {\"FILES\": 1}")
        .noneMatch(
            line -> line.startsWith("FILES_RETURNED") || line.startsWith("FILES_TAKEN_BACK"));
    var page = staffPage();
    assertThat(page.getString("takenBack")).isEqualTo("NOT_THEIRS");
    assertThat(page.getMap("deleted")).isNull();
    // K8: the other answers of the page are possible again.
    opened
        .post(
            "/answer",
            Map.of(
                "kind", "NOT_A_PATIENT", "reason", "Not in our list", "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
    assertThat(status()).isEqualTo("REFUSED");
  }

  // CANCEL and RETURNS

  @Test
  void aCancelKeepsTheFilesAndTheAnswers() {
    var right = matched();
    var known = asked("b.pdf", Compared.DIFFERENT);
    answer(opened, known, true).then().statusCode(200);
    var open = sender.upload(opened, FILE);
    send(opened, right, known, open).then().statusCode(200);
    sender.check(open, Compared.NOT_READABLE);
    runAfter(TO_EMAIL);
    // Whoever comes with a new code sees how it is, and can't add anything.
    var back = colleague();
    assertThat(files(back).getList("files.state"))
        .containsExactly("PASSED", "CONFIRMED", "QUESTION");
    assertProblem(
        back.post(
            "/files/add",
            Map.of("press", UUID.randomUUID(), "name", "c", "size", 1, "modified", 1)),
        409,
        "files-closed");

    cancel()
        .then()
        .statusCode(200)
        .body("open", equalTo(true))
        .body("returned", equalTo("CANCELLED"))
        .body("files.state", equalTo(List.of("PASSED", "CONFIRMED", "QUESTION")));
    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT CANCELLED");
    assertThat(waiting()).isEmpty();
    assertThat(history()).last().isEqualTo("FILES_TAKEN_BACK VISITOR {}");
    assertThat(staffPage().getString("takenBack")).isEqualTo("CANCELLED");
    assertThat(Instant.parse(files(opened).getString("keptUntil")))
        .isEqualTo(clock.instant().plus(Duration.ofHours(24)));

    // Each statement is kept, and the newest one is of whoever sends it now.
    answer(opened, open, true).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    send(opened, UUID.randomUUID(), List.of(right, known, open), List.of(known, open), OTHER_SENDER)
        .then()
        .statusCode(200);
    assertThat(said())
        .startsWith(known + " DIFFERENT " + TestSender.NAME)
        .hasSize(3)
        .contains(known + " DIFFERENT " + OTHER_SENDER, open + " NOT_READABLE " + OTHER_SENDER);
    assertThat(
            staffPage().<String>getList("history.findAll { it.event == 'FILES_CONFIRMED' }.saidBy"))
        .containsExactly(OTHER_SENDER, TestSender.NAME);
  }

  /**
   * A page that never heard that its Send arrived presses again. Meanwhile a colleague stopped it,
   * or it came back by itself: then nothing is sent, and the page shows how it stands.
   */
  @ParameterizedTest
  @ValueSource(strings = {"CANCELLED", "REPLACING", "ALL_REFUSED"})
  void thePressOfWhatIsNotSentAnyMoreSendsNothing(String why) {
    var right = matched();
    var bad = why.equals("CANCELLED") ? null : sender.upload(opened, "b.pdf");
    var all =
        bad == null ? List.of(right) : why.equals("REPLACING") ? List.of(right, bad) : List.of(bad);
    if (why.equals("ALL_REFUSED")) {
      opened.post("/files/" + right + "/remove", null).then().statusCode(204);
    }
    var press = UUID.randomUUID();
    send(opened, press, all, List.of(), TestSender.NAME).then().statusCode(200);
    send(opened, press, all, List.of(), TestSender.NAME)
        .then()
        .statusCode(200)
        .body("open", equalTo(false));
    if (bad == null) {
      cancel().then().statusCode(200);
    } else {
      sender.check(bad, new Answer.Refused(RefusedWhy.PASSWORD, null));
      deliveries.runDue();
      opened.post("/files/take-back", null).then().statusCode(200);
      right = sender.upload(opened, "c.pdf", bad);
      sender.check(right, Compared.MATCHED);
    }
    assertThat(delivery()).isEqualTo("DRAFT " + why);
    var there = files(opened).<String>getList("files.id");
    send(opened, press, there, List.of(), TestSender.NAME)
        .then()
        .statusCode(200)
        .body("open", equalTo(true))
        .body("returned", equalTo(why));
    assertThat(delivery()).isEqualTo("DRAFT " + why);
    // A new press is a new wish.
    send(opened, UUID.randomUUID(), there, List.of(), TestSender.NAME).then().statusCode(200);
    assertThat(delivery()).isEqualTo("SENT");
  }

  /** The email asks about something that is over. */
  @ParameterizedTest
  @ValueSource(strings = {"CANCEL", "LAST_NO", "NO"})
  void anEmailThatStillWaitsGoesWithItsQuestion(String how) {
    var file = how.equals("NO") ? askedAfterSend(matched()) : askedAfterSend();
    runAfter(TO_EMAIL);
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    (how.equals("CANCEL") ? cancel() : answer(opened, file, false)).then().statusCode(200);
    // After a "no", what becomes of the others is asked as before.
    assertThat(waiting()).hasSize(how.equals("NO") ? 1 : 0);
    if (how.equals("NO")) {
      leaveOut(opened, file).then().statusCode(200);
      assertThat(waiting()).isEmpty();
    }
  }

  /** An old page stops only what it showed. */
  @Test
  void aCancelOfAnEarlierTimeStopsNothing() {
    var right = matched();
    send(opened, right).then().statusCode(200);
    var before = files(opened).getString("sent.at");
    cancel(before).then().statusCode(200);
    // It is a draft already.
    cancel(before).then().statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    send(opened, right).then().statusCode(200);
    cancel(before).then().statusCode(200).body("open", equalTo(false));
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(history()).containsExactly("FILES_TAKEN_BACK VISITOR {}");
  }

  /** "Replace files" of an old page isn't a cancel. */
  @Test
  void withoutANoOrARefusalNothingIsTakenBack() {
    askedAfterSend(matched());
    opened.post("/files/take-back", null).then().statusCode(200).body("open", equalTo(false));
    assertThat(delivery()).isEqualTo("SENT");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theLastYesAtTheMomentOfACancel(boolean isYesFirst) throws Exception {
    var file = askedAfterSend();
    var sentAt = files(opened).getString("sent.at");
    Callable<Response> yes = () -> answer(opened, file, true, TestSender.NAME);
    Callable<Response> back = () -> cancel(sentAt);
    for (var one :
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            isYesFirst ? List.of(yes, back) : List.of(back, yes),
            () -> {})) {
      one.get().then().statusCode(200);
    }
    assertThat(delivery()).isEqualTo("DRAFT CANCELLED");
    assertThat(stateOf(file)).isEqualTo("CLEARED");
    // What was said of what was sent stays. In a draft, nobody has said it yet.
    assertThat(said()).hasSize(isYesFirst ? 1 : 0);
  }

  @Test
  void oneOfSeveralCanBeRemovedAfterSend() {
    var right = matched();
    var file = askedAfterSend(right);
    runAfter(TO_EMAIL);
    opened.post("/files/" + file + "/remove", null).then().statusCode(204);
    opened.post("/files/" + file + "/remove", null).then().statusCode(204);
    assertThat(stateOf(file)).isEqualTo("REMOVING");
    assertThat(history()).containsExactly("SENT_FILE_REMOVED VISITOR {\"FILES\": 1}");
    assertThat(waiting()).isEmpty();
    assertThat(files(opened).getString("answerBy")).isNull();
    // Without any, it would be a cancel.
    assertProblem(opened.post("/files/" + right + "/remove", null), 409, "last-file");
    assertThat(stateOf(right)).isEqualTo("CLEARED");
    assertThat(delivery()).isEqualTo("SENT");
  }

  // At the same moment as something else

  /** What a scanner says late counts more than what somebody says. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aVirusAfterAYesStillRefusesTheFile(boolean isSent) {
    var right = matched();
    var file = isSent ? askedAfterSend(right) : asked();
    answer(opened, file, true, TestSender.NAME).then().statusCode(200);
    sender.say(file, "THREATS_FOUND");
    scans.runDue();
    assertThat(stateOf(file)).isEqualTo("REMOVING");
    assertThat(files(opened).getList("refused.why")).containsExactly("VIRUS");
    assertProblem(answer(opened, file, true, TestSender.NAME), 404, "not-found");
    assertThat(said()).hasSize(isSent ? 1 : 0);
  }

  static Stream<Arguments> endings() {
    return Stream.of("QUESTION", "YES", "NO")
        .flatMap(what -> Stream.of(true, false).map(isSent -> Arguments.of(what, isSent)));
  }

  /** ENDS_MEANWHILE and WRONG_YES: no file, no name of one, and what was said stays. */
  @ParameterizedTest
  @MethodSource("endings")
  void whenTheRequestEndsOnlyTheStatementsStay(String what, boolean isSent) {
    var right = matched();
    var file = isSent ? askedAfterSend(right) : asked();
    if (!what.equals("QUESTION")) {
      answer(opened, file, what.equals("YES"), TestSender.NAME).then().statusCode(200);
    }
    var said = said();
    assertThat(said).hasSize(isSent && what.equals("YES") ? 1 : 0);
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          PracticeLock.hold(connection);
          lifecycle.change(
              connection,
              Actor.JOB,
              UUID.fromString(opened.request()),
              Status.CLOSED,
              ClosedReason.WITHDRAWN);
          return null;
        });
    for (var isTheirs : List.of(true, false)) {
      assertThat(answer(opened, file, isTheirs, TestSender.NAME).statusCode()).isIn(401, 409);
    }
    assertThat(stateOf(file)).isEqualTo("REMOVING");
    assertThat(one("SELECT count(*) FROM core.refused_file")).isEqualTo("0");
    removals.runDue();
    assertThat(store.countFiles()).isZero();
    clock.forward(Duration.ofHours(1));
    removals.runDue();
    assertThat(one("SELECT count(*) FROM core.incoming_file")).isEqualTo("0");
    assertThat(said()).isEqualTo(said);
    // Staff still read who said it, and when.
    if (!said.isEmpty()) {
      assertThat(staffPage().getString("history.find { it.event == 'FILES_CONFIRMED' }.saidBy"))
          .isEqualTo(TestSender.NAME);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "DELETE FROM transfers.file_confirmation",
        "UPDATE transfers.file_confirmation SET name = 'Somebody else'"
      })
  void whatSomebodySaidStaysAsItIs(String change) {
    var file = asked();
    answer(opened, file, true).then().statusCode(200);
    send(opened, file).then().statusCode(200);
    assertThatThrownBy(() -> asTheServer(change)).hasStackTraceContaining("permission denied");
  }

  /** A file that nobody was asked about, or whose question is open, isn't there as confirmed. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        // Nobody asks about what matched.
        "UPDATE core.incoming_file SET state = 'NEEDS_CONFIRMATION', asked_at = now()"
            + " WHERE compared = 'MATCHED'",
        // A question has its moment.
        "UPDATE core.incoming_file SET state = 'NEEDS_CONFIRMATION' WHERE compared = 'DIFFERENT'",
        "UPDATE core.incoming_file SET compared = 'MATCHED' WHERE compared = 'DIFFERENT'"
      })
  void theDatabaseKnowsWhatCanBeAsked(String change) {
    matched();
    answer(opened, asked("b.pdf", Compared.DIFFERENT), true).then().statusCode(200);
    assertThatThrownBy(() -> asTheServer(change)).hasStackTraceContaining("incoming_file_");
  }

  private void asTheServer(String change) {
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          try (var statement = connection.createStatement()) {
            statement.executeUpdate(change);
          }
          return null;
        });
  }
}
