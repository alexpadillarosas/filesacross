package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestUploads.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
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
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestScans;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TestUploads.Question;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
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

/** The files that an Old Practice sends (Story 4.2, FR-16). The store is the one of the tests. */
@ServerTest
class UploadTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000aa"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final Asked SURGERY =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000ab"),
          "Zebra Surgery",
          "Lithgow",
          "0255505050",
          "GGG-GGH");

  private static final Asked OF_OTHER =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000ac"),
          "Quarry Road Clinic",
          "Orange",
          "0255506060",
          "HHH-HHJ");

  private static final int PART = 16 * 1024 * 1024;
  private static final long MEGABYTE = 1024 * 1024;

  private static final String NAME = remember("Zoë invented record.pdf");
  private static final String NEW_DESK = remember("new.desk@middle.example");
  private static final String SENDER = remember("Rita Receptionist-Invented");
  private static final byte[] CONTENT = "An invented record".getBytes(StandardCharsets.UTF_8);
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestUploads store;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject RemovalWork removals;
  @Inject EmailWorker emails;
  @Inject Sendings sendings;
  @Inject TestScans scanner;
  @Inject ScanWork scans;

  private final List<String> log = new ArrayList<>();
  private final Handler recorder =
      new Handler() {
        @Override
        public void publish(LogRecord line) {
          synchronized (log) {
            log.add(
                line.getLevel()
                    + " "
                    + line.getLoggerName()
                    + " "
                    + line.getMessage()
                    + " "
                    + line.getThrown());
            if (line.getParameters() != null) {
              log.add(Arrays.toString(line.getParameters()));
            }
          }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  private Practice practice;
  private Practice otherPractice;
  private Person staff;
  private Opened opened;

  @BeforeEach
  void anOpenedRequest() {
    begin(List.of(CLINIC));
    Logger.getLogger("").addHandler(recorder);
  }

  private List<Opened> begin(List<Asked> asked) {
    helper.startEmpty();
    var both = practices.add();
    practice = both.one();
    otherPractice = both.other();
    practices.nothingIsSigned();
    helper.asAdministrator("DELETE FROM core.email");
    var all = requests.open(practice, How.DRAWN, asked);
    opened = all.getFirst();
    staff = practices.person(practice, "STAFF");
    SentEmails.clear();
    helper.asAdministrator("TRUNCATE core.history");
    store.clear();
    return all;
  }

  /** Whatever a test did, no name and no secret of the store is in the log. */
  @AfterEach
  void nothingPrivateIsInTheLog() {
    Logger.getLogger("").removeHandler(recorder);
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
    clock.runNormally();
    store.clear();
    assertThat(String.join("\n", log))
        .doesNotContain("invented record", "Rita", "X-Amz-Signature", "invented-upload-");
  }

  // What a page does

  private static String sum(byte[] content) {
    return HexFormat.of().formatHex(sha256(content));
  }

  private static Response add(Opened by, UUID press, String name, long size) {
    var body = new HashMap<String, Object>();
    body.put("press", press);
    body.put("name", name);
    body.put("size", size);
    body.put("modified", 1_700_000_000_123L);
    return by.post("/files/add", body);
  }

  private static Response add(Opened by, String name, long size) {
    return add(by, UUID.randomUUID(), name, size);
  }

  private static String added(Opened by, String name, long size) {
    var answer = add(by, name, size);
    answer.then().statusCode(200);
    return answer.jsonPath().getString("file");
  }

  private static Response sign(Opened by, String file, int number, byte[] content) {
    return by.post("/files/" + file + "/part", Map.of("number", number, "checksum", sum(content)));
  }

  private static String signed(Opened by, String file, int number, byte[] content) {
    var answer = sign(by, file, number, content);
    answer.then().statusCode(200);
    return answer.jsonPath().getString("address");
  }

  private static Response goOn(Opened by, String file, List<Map<String, Object>> parts) {
    return by.post("/files/" + file + "/continue", Map.of("parts", parts));
  }

  private static Response finish(Opened by, String file) {
    return by.post("/files/" + file + "/finish", null);
  }

  private static Response remove(Opened by, String file) {
    return by.post("/files/" + file + "/remove", null);
  }

  /** The whole way of a file with one part. */
  private String upload(Opened by, String name) {
    var file = added(by, name, CONTENT.length);
    assertThat(store.put(signed(by, file, 1, CONTENT), CONTENT)).isTrue();
    finish(by, file).then().statusCode(204);
    return file;
  }

  private static Response send(
      Opened by, UUID press, List<String> files, String name, String kind) {
    return by.post(
        "/send",
        Map.of(
            "press",
            press,
            "files",
            files,
            "confirmedFiles",
            List.of(),
            "name",
            name,
            "kind",
            kind));
  }

  private static Response send(Opened by, List<String> files) {
    return send(by, UUID.randomUUID(), files, SENDER, "FULL");
  }

  private static JsonPath files(Opened by) {
    var answer = by.post("/files", null);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private static void assertProblem(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain("invented record", "Rita", "Amz");
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String count(String table) {
    return one("SELECT count(*) FROM " + table);
  }

  private String status(Opened of) {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(of.request()));
  }

  private String stateOf(String file) {
    return one("SELECT state FROM core.incoming_file WHERE id = '%s'".formatted(file));
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(opened.request()));
  }

  private void setting(String key, int value) {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('%s', %d)".formatted(key, value));
  }

  /** What the lifecycle does, whoever asks it. */
  private Object change(Opened of, Status to, ClosedReason why) {
    return transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          PracticeLock.hold(connection);
          lifecycle.change(
              connection, Actor.person(staff.id()), UUID.fromString(of.request()), to, why);
          return null;
        });
  }

  /** Somebody else at another computer, with the same link and a code of its own. */
  private Opened colleague() {
    return colleague(Duration.ofMinutes(1));
  }

  private Opened colleague(Duration later) {
    var other =
        new Opened(
            opened.asked(), opened.request(), opened.token(), opened.link(), new LinkedHashMap<>());
    clock.forward(later);
    emails.sendDue();
    SentEmails.clear();
    var sent =
        one("SELECT codes_sent FROM core.access_grant WHERE id = '%s'".formatted(other.link()));
    other
        .post("/code", Map.of("token", other.token(), "codesSent", Integer.parseInt(sent)))
        .then()
        .statusCode(200)
        .body("codeSent", equalTo(true));
    emails.sendDue();
    var code = SentEmails.codeIn(SentEmails.all().getLast());
    for (var expected : List.of(422, 200)) {
      var answer =
          other.post("/enter", Map.of("token", other.token(), "code", code, "remember", true));
      answer.then().statusCode(expected);
      answer.getCookies().forEach((name, value) -> other.cookies().put(name, remember(value)));
    }
    helper.asAdministrator("TRUNCATE core.history");
    return other;
  }

  /** So that a moment passes for the removal. */
  private void removeDue(Duration later) {
    clock.forward(later);
    removals.runDue();
  }

  // SEND

  /** Staff pause only what they would send by themselves. */
  @Test
  void duringAPauseTheRecordsCanBeSent() {
    practices.pauseReminders(practice, opened.request());
    send(opened, List.of(upload(opened, NAME))).then().statusCode(200);
    assertThat(status(opened)).isEqualTo("BEING_CHECKED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"FULL", "SUMMARY"})
  void theFilesBecomeOneDelivery(String kind) {
    var first = upload(opened, NAME);
    clock.forward(Duration.ofSeconds(1));
    var second = upload(opened, "Second.JPEG");
    var before = files(opened);
    assertThat(before.getBoolean("open")).isTrue();
    assertThat(before.getList("files.id")).containsExactly(first, second);
    assertThat(before.getString("files[0].name")).isEqualTo(NAME);
    assertThat(before.getInt("files[0].size")).isEqualTo(CONTENT.length);
    assertThat(before.getLong("files[0].modified")).isEqualTo(1_700_000_000_123L);
    assertThat(before.getList("files.state")).containsExactly("CHECKING", "CHECKING");

    var answer =
        send(
            opened,
            UUID.randomUUID(),
            List.of(second, first),
            "  Rita  Receptionist-Invented ",
            kind);

    answer
        .then()
        .statusCode(200)
        .body("open", equalTo(false))
        .body("files", hasSize(2))
        .body("sent.name", equalTo(SENDER))
        .body("sent.kind", equalTo(kind))
        .body("sent.at", equalTo(clock.instant().toString()));
    assertThat(files(opened).getString("sent.name")).isEqualTo(SENDER);
    assertThat(status(opened)).isEqualTo("BEING_CHECKED");
    assertThat(
            helper.asAdministrator(
                "SELECT concat_ws(' ', round, state, kind, sender_name) FROM transfers.delivery"))
        .containsExactly("1 SENT " + kind + " " + SENDER);
    assertThat(history())
        .containsExactlyInAnyOrder(
            "REQUEST_STATUS_CHANGED VISITOR {\"STATUS\": {\"NEW\": \"BEING_CHECKED\", \"OLD\": \"OPENED\"}}",
            "RECORDS_SENT VISITOR {\"FILES\": 2, \"CHOICE\": \"" + kind + "\"}");
    // The link stays open, and says to everybody with a code what was sent.
    opened.post("/request", null).then().statusCode(200).body("uploads", equalTo(true));
    assertThat(files(colleague()).getString("sent.kind")).isEqualTo(kind);
  }

  @Test
  void onceTheyAreSentNothingIsAddedOrTakenAway() {
    var file = upload(opened, NAME);
    var other = colleague();
    send(opened, List.of(file)).then().statusCode(200);
    for (var by : List.of(opened, other)) {
      for (var answer :
          List.of(
              add(by, "More.pdf", 5),
              sign(by, file, 1, CONTENT),
              finish(by, file),
              goOn(by, file, List.of()),
              send(by, List.of(file)))) {
        assertProblem(answer, 409, "files-closed");
      }
      // One of several can go (Story 4.5), and the only one stays.
      assertProblem(remove(by, file), 409, "last-file");
    }
    assertThat(stateOf(file)).isEqualTo("SCANNING");
    assertThat(count("transfers.delivery")).isEqualTo("1");
    assertThat(count("core.incoming_file")).isEqualTo("1");
  }

  /** Whoever asked for help first can still send (D-21). */
  @Test
  void afterAskingForHelpTheRecordsCanStillBeSent() {
    var file = upload(opened, NAME);
    opened
        .post("/answer", Map.of("kind", "NEEDS_HELP", "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
    assertThat(files(opened).getList("files.id")).containsExactly(file);
    var other = upload(opened, "More.pdf");
    send(opened, List.of(file, other)).then().statusCode(200);
    assertThat(status(opened)).isEqualTo("BEING_CHECKED");
  }

  @Test
  void sendingNeedsANameAndTheFilesThatThePageShows() {
    assertProblem(send(opened, List.of()), 409, "files-changed");
    var file = upload(opened, NAME);
    for (var name : List.of("", " \u00A0", "\u202E\u200B", "...")) {
      assertProblem(
          send(opened, UUID.randomUUID(), List.of(file), name, "FULL"), 422, "name-missing");
    }
    assertProblem(
        send(opened, UUID.randomUUID(), List.of(file), "a".repeat(201), "FULL"),
        422,
        "name-too-long");
    var other = upload(opened, "By a colleague.pdf");
    assertProblem(send(opened, List.of(file)), 409, "files-changed");
    assertProblem(send(opened, List.of()), 409, "files-changed");
    assertProblem(
        send(opened, List.of(file, other, UUID.randomUUID().toString())), 409, "files-changed");
    remove(opened, other).then().statusCode(204);
    assertProblem(send(opened, List.of(file, other)), 409, "files-changed");
    var waiting = added(opened, "Half.pdf", CONTENT.length);
    assertProblem(send(opened, List.of(file, waiting)), 409, "files-not-ready");
    assertThat(status(opened)).isEqualTo("OPENED");
    assertThat(history()).isEmpty();
    remove(opened, waiting).then().statusCode(204);
    send(opened, List.of(file)).then().statusCode(200).body("files", hasSize(1));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/files/add {\"name\": \"Zoë invented record.pdf\", \"size\": 1, \"modified\": 1}",
        "/files/add {\"press\": \"0197e000-0000-7000-8000-000000000001\", \"name\": \"Zoë invented record.pdf\", \"size\": \"1\", \"modified\": 1}",
        "/files/add {\"press\": \"0197e000-0000-7000-8000-000000000001\", \"name\": \"Zoë invented record.pdf\", \"size\": 1.5, \"modified\": 1}",
        "/files/add {\"press\": \"0197e000-0000-7000-8000-000000000001\", \"size\": 1, \"modified\": 1}",
        "/files/add {\"press\": \"no ID\", \"name\": \"Zoë invented record.pdf\", \"size\": 1, \"modified\": 1}",
        "/files/F/part {\"number\": 1}",
        "/files/F/part {\"number\": 1, \"checksum\": \"abc\"}",
        "/files/F/part {\"number\": 1, \"checksum\": \"zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz\"}",
        "/files/F/continue {}",
        "/files/F/continue {\"parts\": [null]}",
        "/files/F/continue {\"parts\": [{\"number\": 1}]}",
        "/send {\"files\": [], \"name\": \"Rita\", \"kind\": \"FULL\"}",
        "/send {\"press\": \"0197e000-0000-7000-8000-000000000001\", \"files\": [null], \"name\": \"Rita\", \"kind\": \"FULL\"}",
        "/send {\"press\": \"0197e000-0000-7000-8000-000000000001\", \"files\": [], \"name\": \"Rita\", \"kind\": \"ALL\"}",
        "/send {\"press\": \"0197e000-0000-7000-8000-000000000001\", \"files\": [], \"kind\": \"FULL\"}"
      })
  void aBodyThatIsWrongSaysNothingBack(String call) {
    var file = added(opened, NAME, CONTENT.length);
    var parts = call.split(" ", 2);
    assertProblem(
        opened.post(parts[0].replace("/F/", "/" + file + "/"), parts[1]), 400, "bad-request");
    assertThat(stateOf(file)).isEqualTo("UPLOADING");
  }

  // TWICE

  @Test
  void theSamePressTwentyTimesAtOnceMakesOneDelivery() throws Exception {
    var file = upload(opened, NAME);
    var press = UUID.randomUUID();
    var answers = new ArrayList<Future<Response>>();
    try (var callers = Executors.newFixedThreadPool(20)) {
      for (var time = 0; time < 20; time++) {
        answers.add(callers.submit(() -> send(opened, press, List.of(file), SENDER, "FULL")));
      }
    }
    for (var answer : answers) {
      answer.get().then().statusCode(200).body("sent.name", equalTo(SENDER));
    }
    assertThat(count("transfers.delivery")).isEqualTo("1");
    assertThat(history()).hasSize(2);
  }

  /** The answer was lost, and the page asks again much later. */
  @Test
  void theSamePressLaterIsStillDone() {
    var file = upload(opened, NAME);
    var press = UUID.randomUUID();
    send(opened, press, List.of(file), SENDER, "FULL").then().statusCode(200);
    clock.forward(Duration.ofMinutes(30));
    send(opened, press, List.of(file), "Another Name", "SUMMARY")
        .then()
        .statusCode(200)
        .body("sent.name", equalTo(SENDER))
        .body("sent.kind", equalTo("FULL"));
    assertProblem(send(opened, List.of(file)), 409, "files-closed");
    assertThat(history()).hasSize(2);
  }

  @Test
  void ofTwoPeopleWhoSendAtOnceTheFirstCounts() throws Exception {
    var file = upload(opened, NAME);
    var other = colleague();
    var answers =
        helper.whileLocked(
            HOLD,
            () -> send(opened, UUID.randomUUID(), List.of(file), SENDER, "FULL"),
            () -> send(other, UUID.randomUUID(), List.of(file), "Another Name", "SUMMARY"));
    answers.get(0).get().then().statusCode(200);
    assertProblem(answers.get(1).get(), 409, "files-closed");
    assertThat(count("transfers.delivery")).isEqualTo("1");
    assertThat(files(other).getString("sent.name")).isEqualTo(SENDER);
  }

  /**
   * Two people add the first file at once, and one of them adds it twice because of a lost answer.
   */
  @Test
  void thereIsOneDraftAndOneFileForEachPress() throws Exception {
    var other = colleague();
    var press = UUID.randomUUID();
    var works = new ArrayList<Callable<Response>>();
    for (var time = 0; time < 4; time++) {
      works.add(() -> add(opened, press, NAME, CONTENT.length));
    }
    works.add(() -> add(other, UUID.randomUUID(), "Other.pdf", CONTENT.length));
    try (var callers = Executors.newFixedThreadPool(5)) {
      for (var answer : callers.invokeAll(works)) {
        answer.get().then().statusCode(200);
      }
    }
    assertThat(count("transfers.delivery")).isEqualTo("1");
    assertThat(count("core.incoming_file")).isEqualTo("2");
    assertThat(files(opened).getList("files.name"))
        .containsExactlyInAnyOrder(NAME, "Other.pdf")
        .isEqualTo(files(other).getList("files.name"));
    // Two windows send its first part at once. Both can begin an upload, one of them counts, and
    // removing the file ends both.
    var whole = files(opened).getList("files.id", String.class);
    var parts = new ArrayList<Callable<Response>>();
    for (var by : List.of(opened, other)) {
      for (var file : whole) {
        parts.add(() -> sign(by, file, 1, CONTENT));
      }
    }
    try (var callers = Executors.newFixedThreadPool(4)) {
      for (var answer : callers.invokeAll(parts)) {
        answer.get().then().statusCode(200);
        assertThat(store.put(answer.get().jsonPath().getString("address"), CONTENT)).isTrue();
      }
    }
    for (var file : whole) {
      finish(other, file).then().statusCode(204);
    }
    assertThat(store.countFiles()).isEqualTo(2);
    for (var file : whole) {
      remove(other, file).then().statusCode(204);
    }
    removeDue(Duration.ZERO);
    assertThat(store.count()).isZero();
  }

  // REFUSED_ON_PAGE

  static Stream<Arguments> refused() {
    return Stream.of(
        Arguments.of("Record.docx", 5L, "KIND"),
        Arguments.of("Record.pdf.exe", 5L, "KIND"),
        Arguments.of("Record", 5L, "KIND"),
        Arguments.of("Record.", 5L, "KIND"),
        Arguments.of("Photo.heic", 5L, "KIND"),
        Arguments.of(".pdf", 5L, "KIND"),
        // It only looks like one, and the letters that turn the text round are gone.
        Arguments.of("fdp\u202E.exe", 5L, "KIND"),
        Arguments.of("Record.pdf", 0L, "EMPTY"),
        Arguments.of("Record.pdf", -1L, "EMPTY"),
        Arguments.of("Record.pdf", 500 * MEGABYTE + 1, "TOO_LARGE"),
        Arguments.of("Record.pdf", Long.MAX_VALUE, "TOO_LARGE"),
        Arguments.of("", 5L, "NAME"),
        Arguments.of("\u202E\u200B", 5L, "NAME"),
        Arguments.of("a".repeat(197) + ".pdf", 5L, "NAME"));
  }

  @ParameterizedTest
  @MethodSource("refused")
  void aFileThatCannotBeSentIsRefusedAlone(String name, long size, String why) {
    var answer = add(opened, name, size);
    assertProblem(answer, 422, "file-refused");
    answer.then().body("why", equalTo(why));
    assertThat(count("core.incoming_file")).isEqualTo("0");
    assertThat(count("core.upload_start")).isEqualTo("0");
    assertThat(store.count()).isZero();
    send(opened, List.of(upload(opened, NAME))).then().statusCode(200);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "a.pdf",
        "a.PDF",
        "a.png",
        "a.jpg",
        "a.JPEG",
        "a.tif",
        "a.Tiff",
        "a.xml",
        "a.zip",
        "a.exe.pdf"
      })
  void theseKindsAreAccepted(String name) {
    add(opened, name, 500 * MEGABYTE).then().statusCode(200);
    assertThat(files(opened).getString("files[0].name")).isEqualTo(name);
  }

  /** The name is shown as plain text on one line, whatever is in it. */
  @Test
  void aNameIsKeptWithoutWhatNobodySees() {
    added(opened, " <b>a\u202Eb\u0000</b>\n c.pdf ", 5);
    assertThat(files(opened).getString("files[0].name")).isEqualTo("<b>ab </b> c.pdf");
  }

  /** Each limit and each kind comes from the settings, and counts from the next file on. */
  @Test
  void theSettingsSayWhatIsAccepted() {
    assertThat(files(opened).getList("limits.endings"))
        .containsExactly("pdf", "png", "jpg", "jpeg", "tif", "tiff", "xml", "zip");
    setting("upload.size", 100);
    setting("upload.files", 10);
    setting("upload.accept-pdf", 2);
    setting("upload.accept-tiff", 2);
    var shown = files(opened);
    assertThat(shown.getList("limits.endings")).containsExactly("png", "jpg", "jpeg", "xml", "zip");
    assertThat(shown.getLong("limits.size")).isEqualTo(100 * MEGABYTE);
    assertThat(shown.getInt("limits.files")).isEqualTo(10);
    add(opened, "a.pdf", 5).then().statusCode(422).body("why", equalTo("KIND"));
    var first = added(opened, "a.png", 60 * MEGABYTE);
    add(opened, "b.png", 40 * MEGABYTE + 1)
        .then()
        .statusCode(422)
        .body("why", equalTo("TOO_LARGE"));
    added(opened, "b.png", 40 * MEGABYTE);
    add(opened, "c.png", 1).then().statusCode(422).body("why", equalTo("TOO_LARGE"));
    // What was removed makes room.
    remove(opened, first).then().statusCode(204);
    for (var number = 2; number <= 10; number++) {
      added(opened, number + ".png", 1);
    }
    add(opened, "11.png", 1).then().statusCode(422).body("why", equalTo("TOO_MANY"));
    for (var kind : List.of("png", "jpg", "xml", "zip")) {
      setting("upload.accept-" + kind, 2);
    }
    assertThat(files(opened).getList("limits.endings")).isEmpty();
  }

  /** So that no switch is for another kind than its name says. */
  @ParameterizedTest
  @CsvSource({
    "pdf, pdf",
    "png, png",
    "jpg, jpg jpeg",
    "tiff, tif tiff",
    "xml, xml",
    "zip, zip",
  })
  void eachSwitchRefusesOnlyItsOwnKind(String kind, String endings) {
    setting("upload.accept-" + kind, 2);
    var refused = List.of(endings.split(" "));
    for (var ending : List.of("pdf", "png", "jpg", "jpeg", "tif", "tiff", "xml", "zip")) {
      add(opened, "a." + ending, 5).then().statusCode(refused.contains(ending) ? 422 : 200);
    }
    assertThat(files(opened).getList("limits.endings"))
        .hasSize(8 - refused.size())
        .doesNotContainAnyElementsOf(refused);
  }

  // LIMITS

  @Test
  void addingAndRemovingWithoutEndStopsForADay() {
    setting("upload.files-per-day", 50);
    var start = clock.instant();
    var kept = added(opened, NAME, 5);
    for (var number = 2; number <= 50; number++) {
      remove(opened, added(opened, number + ".pdf", 5)).then().statusCode(204);
    }
    clock.forward(Duration.ofMinutes(5));
    var answer = add(opened, "One more.pdf", 5);
    assertProblem(answer, 429, "upload-limit");
    var next = start.plus(Duration.ofDays(1));
    answer.then().body("nextAt", equalTo(next.toString()));
    assertThat(count("core.incoming_file WHERE state <> 'REMOVING'")).isEqualTo("1");
    // Those that are there can still be sent.
    assertThat(store.put(signed(opened, kept, 1, new byte[5]), new byte[5])).isTrue();
    finish(opened, kept).then().statusCode(204);
    send(opened, List.of(kept)).then().statusCode(200);
  }

  /** At the time that the page says, and before anything has cleaned up. */
  @ParameterizedTest
  @CsvSource({"upload.files-per-day, 50, 1", "upload.size-per-day, 500, 10485760"})
  void whenTheDayIsOverTheNextFileIsTaken(String key, int most, long size) {
    setting(key, most);
    var start = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    clock.stopAt(start);
    for (var number = 1; number <= 50; number++) {
      remove(opened, added(opened, number + ".pdf", size)).then().statusCode(204);
    }
    var next = start.plus(Duration.ofDays(1));
    clock.stopAt(next.minusSeconds(1));
    var later = colleague(Duration.ZERO);
    add(later, NAME, size).then().statusCode(429).body("nextAt", equalTo(next.toString()));
    clock.stopAt(next);
    add(later, NAME, size).then().statusCode(200);
    assertThat(count("core.upload_start")).isEqualTo("51");
  }

  @Test
  void theSizeOfADayHasALimitToo() {
    setting("upload.size-per-day", 500);
    var start = clock.instant();
    remove(opened, added(opened, "a.pdf", 300 * MEGABYTE)).then().statusCode(204);
    clock.forward(Duration.ofMinutes(10));
    remove(opened, added(opened, "b.pdf", 100 * MEGABYTE)).then().statusCode(204);
    added(opened, "c.pdf", 100 * MEGABYTE);
    // One byte more waits only for the oldest one.
    var next = start.plus(Duration.ofDays(1));
    add(opened, "d.pdf", 1).then().statusCode(429).body("nextAt", equalTo(next.toString()));
    add(opened, "d.pdf", 300 * MEGABYTE + 1)
        .then()
        .statusCode(429)
        .body("nextAt", equalTo(next.plus(Duration.ofMinutes(10)).toString()));
  }

  @Test
  void onePartIsNotSignedWithoutEnd() {
    var file = added(opened, NAME, CONTENT.length);
    // Ten for its only part, and twenty more, so that a bad connection doesn't stop a small file.
    for (var time = 0; time < 30; time++) {
      signed(opened, file, 1, CONTENT);
    }
    assertProblem(sign(opened, file, 1, CONTENT), 409, "file-stuck");
    // One that was refused doesn't count either.
    assertThat(one("SELECT signed_parts FROM core.incoming_file")).isEqualTo("30");
    remove(opened, file).then().statusCode(204);
    signed(opened, added(opened, NAME, CONTENT.length), 1, CONTENT);
  }

  /** A program that asks the same for ever costs the store little, and stops nobody else. */
  @Test
  void oneLinkAsksTheStoreOnlySoOften() {
    var file = added(opened, NAME, CONTENT.length);
    signed(opened, file, 1, CONTENT);
    clock.stopAt(clock.instant().truncatedTo(ChronoUnit.MINUTES));
    for (var time = 0; time < 30; time++) {
      goOn(opened, file, List.of()).then().statusCode(200);
      assertProblem(finish(opened, file), 409, "parts-missing");
    }
    for (var time = 0; time < 10; time++) {
      assertProblem(goOn(opened, file, List.of()), 503, "temporarily-unavailable");
      assertProblem(finish(opened, file), 503, "temporarily-unavailable");
    }
    assertThat(store.times(Question.PARTS)).isEqualTo(60);
    // What really sends something goes on, and makes room for one question more.
    assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
    finish(opened, file).then().statusCode(204);
    var other = added(opened, "Other.pdf", CONTENT.length);
    clock.forward(Duration.ofSeconds(59));
    assertProblem(finish(opened, other), 503, "temporarily-unavailable");
    clock.forward(Duration.ofSeconds(1));
    assertProblem(finish(opened, other), 409, "parts-missing");
  }

  /** Six of its calls wait. One more is refused at once, and whoever has another link isn't. */
  @Test
  void manyCallsOfOneLinkHoldUpNobodyElse() throws Exception {
    var all = begin(List.of(CLINIC, SURGERY));
    var neighbour = all.getLast();
    var stranger = requests.open(otherPractice, How.DRAWN, List.of(OF_OTHER)).getFirst();
    var file = added(opened, NAME, CONTENT.length);
    signed(opened, file, 1, CONTENT);
    var ofNeighbour = added(neighbour, NAME, CONTENT.length);
    var ofStranger = added(stranger, NAME, CONTENT.length);
    var later = new ArrayList<CompletableFuture<Response>>();
    var answers =
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            Collections.nCopies(6, (Callable<Response>) () -> goOn(opened, file, List.of())),
            () -> {
              var start = System.nanoTime();
              assertProblem(goOn(opened, file, List.of()), 503, "temporarily-unavailable");
              assertProblem(sign(opened, file, 1, CONTENT), 503, "temporarily-unavailable");
              assertProblem(finish(opened, file), 503, "temporarily-unavailable");
              signed(stranger, ofStranger, 1, CONTENT);
              finish(stranger, ofStranger).then().statusCode(409);
              // Whoever waits for a place or for the practice gets the same answer after 5 seconds.
              assertThat(Duration.ofNanos(System.nanoTime() - start))
                  .isLessThan(Duration.ofSeconds(4));
              later.add(
                  CompletableFuture.supplyAsync(() -> sign(neighbour, ofNeighbour, 1, CONTENT)));
            });
    for (var answer : answers) {
      answer.get().then().statusCode(200);
    }
    later.getFirst().get().then().statusCode(200);
    // Every place is free again.
    signed(opened, file, 1, CONTENT);
  }

  // LONGER_THAN_SAID. What the store itself refuses is in UploadStoreCases.

  /** The page can name only the number and the content. All else comes from us. */
  @Test
  void aSignatureIsForOnePartWithItsLengthAndForFiveMinutes() {
    var content = new byte[PART + 3];
    Arrays.fill(content, PART, content.length, (byte) 7);
    var file = added(opened, NAME, content.length);
    var first = Arrays.copyOf(content, PART);
    var second = Arrays.copyOfRange(content, PART, content.length);
    assertThat(files(opened).getInt("files[0].partSize")).isEqualTo(PART);

    var address = signed(opened, file, 1, first);
    assertThat(store.put(address, second)).isFalse();
    assertThat(store.put(address, content)).isFalse();
    // The page says the content of the second part for the first one, which has another length.
    assertProblem(sign(opened, file, 1, second), 409, "file-changed");
    assertThat(store.put(signed(opened, file, 2, second), first)).isFalse();
    for (var number : List.of(0, -1, 3, Integer.MAX_VALUE)) {
      assertProblem(sign(opened, file, number, second), 404, "not-found");
    }
    assertThat(store.put(address, first)).isTrue();
    clock.forward(Duration.ofMinutes(5));
    assertThat(store.put(address, first)).isFalse();
    var missing = finish(opened, file);
    assertProblem(missing, 409, "parts-missing");
    missing.then().body("parts", contains(2));
    assertThat(stateOf(file)).isEqualTo("UPLOADING");
    assertThat(store.put(signed(opened, file, 2, second), second)).isTrue();
    finish(opened, file).then().statusCode(204);
    finish(opened, file).then().statusCode(204);
    assertThat(store.times(Question.COMPLETE)).isEqualTo(1);
    // Nothing is signed for a file that is whole.
    assertProblem(sign(opened, file, 2, second), 409, "files-closed");
    // Its checksums are gone with it (D-95).
    assertThat(count("core.incoming_part")).isEqualTo("0");
  }

  /** Whatever the store says that it has, only what was signed counts. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPartThatIsNotAsItWasSignedIsMissing(boolean isOtherSize) {
    var file = added(opened, NAME, CONTENT.length);
    assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
    store.changeParts(
        isOtherSize ? CONTENT.length + 1 : CONTENT.length,
        sha256(isOtherSize ? CONTENT : "something else".getBytes(StandardCharsets.UTF_8)));
    var missing = finish(opened, file);
    assertProblem(missing, 409, "parts-missing");
    missing.then().body("parts", contains(1));
    goOn(opened, file, sums(List.of(CONTENT)))
        .then()
        .statusCode(200)
        .body("whole", equalTo(false))
        .body("arrived", empty());
    assertThat(store.times(Question.COMPLETE)).isZero();
    assertThat(stateOf(file)).isEqualTo("UPLOADING");
  }

  // DROPPED

  @Test
  void theSameFileGoesOnAfterItsLastFinishedPart() {
    var content = new byte[2 * PART + 3];
    Arrays.fill(content, PART, 2 * PART, (byte) 7);
    Arrays.fill(content, 2 * PART, content.length, (byte) 9);
    var parts =
        List.of(
            Arrays.copyOf(content, PART),
            Arrays.copyOfRange(content, PART, 2 * PART),
            Arrays.copyOfRange(content, 2 * PART, content.length));
    var file = added(opened, NAME, content.length);
    assertThat(store.put(signed(opened, file, 1, parts.get(0)), parts.get(0))).isTrue();
    // The second one never arrived.
    signed(opened, file, 2, parts.get(1));

    var later = colleague();
    assertThat(files(later).getList("files[0].begun")).containsExactly(1, 2);
    goOn(later, file, sums(parts.subList(0, 2)))
        .then()
        .statusCode(200)
        .body("whole", equalTo(false))
        .body("arrived", contains(1));
    // The same name with another content is another file.
    assertProblem(
        goOn(later, file, sums(List.of(parts.get(0), parts.get(0)))), 409, "file-changed");
    // Whoever saw only the first part can't know the second one. That makes no other file of it.
    goOn(later, file, sums(parts.subList(0, 1)))
        .then()
        .statusCode(200)
        .body("whole", equalTo(false))
        .body("arrived", contains(1));
    // A part that nobody compared is sent again.
    goOn(later, file, List.of()).then().statusCode(200).body("arrived", empty());
    assertProblem(sign(later, file, 1, parts.get(1)), 409, "file-changed");
    for (var number : List.of(2, 3)) {
      var part = parts.get(number - 1);
      assertThat(store.put(signed(later, file, number, part), part)).isTrue();
    }
    finish(later, file).then().statusCode(204);
    goOn(later, file, List.of()).then().statusCode(200).body("whole", equalTo(true));
  }

  /** Two windows with the same file: one still sends it while the other one chooses it. */
  @Test
  void aColleagueWhoChoosesTheSameFileStopsNobody() {
    var content = new byte[PART + 3];
    Arrays.fill(content, PART, content.length, (byte) 7);
    var parts =
        List.of(Arrays.copyOf(content, PART), Arrays.copyOfRange(content, PART, content.length));
    var other = colleague();
    var file = added(opened, NAME, content.length);
    var first = signed(opened, file, 1, parts.get(0));
    var seen = files(other).getList("files[0].begun", Integer.class);
    assertThat(seen).containsExactly(1);
    // While the colleague's page reads its file, both parts arrive.
    assertThat(store.put(first, parts.get(0))).isTrue();
    assertThat(store.put(signed(opened, file, 2, parts.get(1)), parts.get(1))).isTrue();
    goOn(other, file, sums(parts.subList(0, 1)))
        .then()
        .statusCode(200)
        .body("whole", equalTo(false))
        .body("arrived", contains(1));
    assertThat(store.put(signed(other, file, 2, parts.get(1)), parts.get(1))).isTrue();
    finish(opened, file).then().statusCode(204);
    finish(other, file).then().statusCode(204);
    assertThat(files(opened).getList("files.state")).containsExactly("CHECKING");
    assertThat(store.countFiles()).isEqualTo(1);
  }

  private static List<Map<String, Object>> sums(List<byte[]> parts) {
    var sums = new ArrayList<Map<String, Object>>();
    for (var part : parts) {
      sums.add(Map.of("number", sums.size() + 1, "checksum", sum(part)));
    }
    return sums;
  }

  /** The store put it together, and then the server or its answer was gone. */
  @Test
  void aFileThatIsWholeInTheStoreIsFoundAgain() {
    var file = added(opened, NAME, CONTENT.length);
    assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
    store.after(
        Question.COMPLETE,
        () -> {
          store.goDown();
        });
    assertProblem(finish(opened, file), 503, "temporarily-unavailable");
    assertThat(stateOf(file)).isEqualTo("UPLOADING");
    store.comeBack();
    goOn(opened, file, sums(List.of(CONTENT))).then().statusCode(200).body("whole", equalTo(true));
    assertThat(stateOf(file)).isEqualTo("SCANNING");
    finish(opened, file).then().statusCode(204);
    assertThat(store.times(Question.COMPLETE)).isEqualTo(1);
  }

  /** The store ends unfinished uploads by itself after some days, or lost one. */
  @Test
  void anUploadThatTheStoreForgotBeginsAgain() {
    var file = added(opened, NAME, CONTENT.length);
    assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
    store.loseUploads();
    var missing = finish(opened, file);
    assertProblem(missing, 409, "parts-missing");
    missing.then().body("parts", contains(1));
    assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
    finish(opened, file).then().statusCode(204);
  }

  /**
   * A file is written down without the store, so that colleagues see it. What the store doesn't
   * answer is no signature, so the page can try it for as long as it takes.
   */
  @Test
  void whileTheStoreIsAwayNothingIsLost() {
    var press = UUID.randomUUID();
    store.goDown();
    add(opened, press, NAME, CONTENT.length).then().statusCode(200);
    var file = files(opened).getString("files[0].id");
    add(opened, press, NAME, CONTENT.length).then().statusCode(200).body("file", equalTo(file));
    assertThat(store.times(Question.START)).isZero();
    assertProblem(send(opened, List.of(file)), 409, "files-not-ready");
    for (var time = 0; time < 35; time++) {
      assertProblem(sign(opened, file, 1, CONTENT), 503, "temporarily-unavailable");
    }
    assertThat(store.times(Question.START)).isEqualTo(35);
    assertThat(one("SELECT signed_parts FROM core.incoming_file")).isEqualTo("0");
    store.comeBack();
    var address = signed(opened, file, 1, CONTENT);
    // Now it has begun, and the store is away again.
    store.goDown();
    for (var time = 0; time < 35; time++) {
      assertProblem(sign(opened, file, 1, CONTENT), 503, "temporarily-unavailable");
    }
    assertThat(one("SELECT signed_parts FROM core.incoming_file")).isEqualTo("1");
    store.comeBack();
    assertThat(store.put(address, CONTENT)).isTrue();
    finish(opened, file).then().statusCode(204);
    assertThat(store.times(Question.START)).isEqualTo(36);
  }

  /** And removing what was chosen by mistake needs no store either. */
  @Test
  void whileTheStoreIsAwayAFileCanBeTakenBack() {
    store.goDown();
    var file = added(opened, NAME, CONTENT.length);
    remove(opened, file).then().statusCode(204);
    assertThat(files(opened).getList("files")).isEmpty();
  }

  /** Everything of this story runs without a transaction that waits for the store. */
  @Test
  void noTransactionIsOpenWhileTheStoreIsAsked() {
    var open = new ArrayList<String>();
    Runnable look =
        () ->
            open.add(
                one(
                    """
                    SELECT count(*) FROM pg_stat_activity WHERE usename = 'filesacross_app'
                      AND state <> 'idle' AND pid <> pg_backend_pid()\
                    """));
    for (var question : Question.values()) {
      store.before(question, look);
    }
    var file = upload(opened, NAME);
    remove(opened, file).then().statusCode(204);
    removeDue(Duration.ZERO);
    assertThat(open).hasSize(Question.values().length).containsOnly("0");
  }

  // Removing

  @Test
  void aColleagueCanRemoveAFile() {
    var other = colleague();
    var file = added(opened, NAME, CONTENT.length);
    var address = signed(opened, file, 1, CONTENT);
    remove(other, file).then().statusCode(204);
    remove(opened, file).then().statusCode(204);
    assertThat(files(opened).getList("files")).isEmpty();
    // The name goes at once, and nothing more of it is signed.
    assertThat(one("SELECT name IS NULL AND modified = 0 FROM core.incoming_file")).isEqualTo("t");
    assertProblem(sign(opened, file, 1, CONTENT), 404, "not-found");
    assertProblem(finish(opened, file), 404, "not-found");
    // A part that was signed before still arrives, and goes with the rest.
    assertThat(store.put(address, CONTENT)).isTrue();
    removeDue(Duration.ofMinutes(1));
    assertThat(store.count()).isZero();
  }

  @Test
  void aLatePressNeverBringsBackWhatWasRemoved() {
    var press = UUID.randomUUID();
    add(opened, press, NAME, 5).then().statusCode(200);
    remove(opened, files(opened).getString("files[0].id")).then().statusCode(204);
    assertProblem(add(opened, press, NAME, 5), 404, "not-found");
    assertThat(files(opened).getList("files")).isEmpty();
    removeDue(Duration.ofMinutes(1));
    removeDue(Duration.ofHours(1));
    assertThat(count("core.incoming_file")).isEqualTo("0");
    // The first visit has ended by now.
    assertProblem(add(colleague(), press, NAME, 5), 404, "not-found");
  }

  /** While the store puts it together, somebody removes it. */
  @Test
  void aFileThatIsRemovedWhileItIsCompletedStaysRemoved() {
    var other = colleague();
    var file = added(opened, NAME, CONTENT.length);
    assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
    store.after(Question.COMPLETE, () -> remove(other, file).then().statusCode(204));
    assertProblem(finish(opened, file), 404, "not-found");
    assertThat(stateOf(file)).isEqualTo("REMOVING");
    assertThat(store.countFiles()).isEqualTo(1);
    removeDue(Duration.ZERO);
    assertThat(store.count()).isZero();
  }

  /** The page asks again after "try again later". */
  @Test
  void twoWindowsThatFinishAtOnceCompleteItOnce() throws Exception {
    var file = added(opened, NAME, CONTENT.length);
    assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
    Callable<Response> finish = () -> finish(opened, file);
    try (var callers = Executors.newFixedThreadPool(8)) {
      for (var answer : callers.invokeAll(Collections.nCopies(8, finish))) {
        assertThat(answer.get().statusCode()).isIn(204, 503);
      }
    }
    finish(opened, file).then().statusCode(204);
    assertThat(stateOf(file)).isEqualTo("SCANNING");
    assertThat(store.times(Question.COMPLETE)).isEqualTo(1);
  }

  // NEVER_SENT

  @Test
  void whatNobodySendsGoesAfterADay() {
    var whole = upload(opened, NAME);
    clock.forward(Duration.ofMinutes(1));
    var half = added(opened, "Half.pdf", CONTENT.length);
    assertThat(store.put(signed(opened, half, 1, CONTENT), CONTENT)).isTrue();
    assertThat(store.count()).isEqualTo(2);
    removeDue(Duration.ofHours(24).minusMinutes(2));
    assertThat(stateOf(whole)).isEqualTo("SCANNING");
    assertThat(store.count()).isEqualTo(2);
    removeDue(Duration.ofMinutes(1));
    // The time runs for each file from its own start.
    assertThat(stateOf(whole)).isEqualTo("REMOVING");
    assertThat(stateOf(half)).isEqualTo("UPLOADING");
    assertThat(store.count()).isEqualTo(1);
    removeDue(Duration.ofMinutes(1));
    assertThat(store.count()).isZero();
    removeDue(Duration.ofMinutes(61));
    assertThat(count("core.incoming_file") + count("core.upload_start")).isEqualTo("00");
    assertThat(history())
        .containsExactly(
            "UNSENT_FILES_DELETED JOB {\"FILES\": 1}", "UNSENT_FILES_DELETED JOB {\"FILES\": 1}");
    assertThat(status(opened)).isEqualTo("OPENED");
  }

  /** A part or a completion that was on its way when the store was asked for the first time. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatArrivesAfterTheFirstRemovalGoesWithTheSecond(boolean isWhole) {
    var file = upload(opened, NAME);
    var name = UUID.fromString(one("SELECT stored_name FROM core.incoming_file"));
    remove(opened, file).then().statusCode(204);
    removeDue(Duration.ZERO);
    assertThat(store.count()).isZero();
    store.arriveLate(name, isWhole);
    removeDue(Duration.ofMinutes(59));
    assertThat(store.count()).isEqualTo(1);
    assertThat(stateOf(file)).isEqualTo("REMOVING");
    removeDue(Duration.ofMinutes(1));
    assertThat(store.count()).isZero();
    assertThat(count("core.incoming_file")).isEqualTo("0");
  }

  /** For ever, and only the store's word lets the row go. */
  @Test
  void removingIsRepeatedUntilTheStoreAnswers() {
    var file = upload(opened, NAME);
    remove(opened, file).then().statusCode(204);
    store.goDown();
    for (var hour = 0; hour < 30; hour++) {
      removeDue(Duration.ofHours(1));
    }
    assertThat(stateOf(file)).isEqualTo("REMOVING");
    assertThat(store.times(Question.CANCEL)).isEqualTo(30);
    assertThat(log).anyMatch(line -> line.contains("should be gone since more than a day"));
    store.comeBack();
    removeDue(Duration.ofHours(1));
    assertThat(store.count()).isZero();
    assertThat(count("core.incoming_file")).isEqualTo("1");
    removeDue(Duration.ofHours(1));
    assertThat(count("core.incoming_file")).isEqualTo("0");
  }

  /** The store can still take a part for an upload that it lists no more. */
  @Test
  void anUploadThatNoListNamesIsEndedByItsId() {
    var file = added(opened, NAME, CONTENT.length);
    assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
    store.stopNaming();
    remove(opened, file).then().statusCode(204);
    assertThat(one("SELECT upload_id IS NOT NULL FROM core.incoming_file")).isEqualTo("t");
    removeDue(Duration.ZERO);
    assertThat(store.count()).isZero();
    assertThat(one("SELECT upload_id IS NOT NULL FROM core.incoming_file")).isEqualTo("t");
  }

  /** The setting counts for files that begin afterwards. */
  @Test
  void theSettingSaysHowLongUnsentFilesAreKept() {
    var before = upload(opened, NAME);
    assertThat(files(opened).getInt("limits.unsentHours")).isEqualTo(24);
    setting("upload.unsent-kept", 1);
    assertThat(files(opened).getInt("limits.unsentHours")).isEqualTo(1);
    var after = upload(opened, "After.pdf");
    removeDue(Duration.ofMinutes(59));
    assertThat(stateOf(after)).isEqualTo("SCANNING");
    removeDue(Duration.ofMinutes(2));
    assertThat(stateOf(after)).isEqualTo("REMOVING");
    removeDue(Duration.ofHours(22));
    assertThat(stateOf(before)).isEqualTo("SCANNING");
    removeDue(Duration.ofHours(1));
    assertThat(stateOf(before)).isEqualTo("REMOVING");
  }

  /** Whichever of them is first. */
  private List<Opened> withFilesInTwoPractices(int each) {
    var both =
        List.of(opened, requests.open(otherPractice, How.DRAWN, List.of(OF_OTHER)).getFirst());
    for (var one : both) {
      for (var number = 0; number < each; number++) {
        remove(one, added(one, number + ".pdf", 5)).then().statusCode(204);
      }
    }
    return both;
  }

  private String removed(Practice of) {
    return count(
        "core.incoming_file WHERE cancelled_at IS NOT NULL AND practice_id = '%s'"
            .formatted(of.id()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aPracticeThatFailsStopsNoOther(boolean isTheOtherOne) {
    withFilesInTwoPractices(2);
    var failing = isTheOtherOne ? otherPractice : practice;
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE UPDATE ON core.incoming_file FOR EACH ROW
          WHEN (OLD.practice_id = '%s') EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(failing.id()));
    removeDue(Duration.ofMinutes(1));
    assertThat(removed(failing)).isEqualTo("0");
    assertThat(removed(isTheOtherOne ? practice : otherPractice)).isEqualTo("2");
    assertThat(log).anyMatch(line -> line.contains("Files of a practice couldn't be removed"));
  }

  /** With a slow store, each practice gets its part of the time. */
  @Test
  void aPracticeWithManyFilesLeavesTimeForTheOthers() {
    withFilesInTwoPractices(12);
    clock.forward(Duration.ofMinutes(1));
    store.before(
        Question.CANCEL,
        new Runnable() {
          @Override
          public void run() {
            clock.forward(Duration.ofSeconds(15));
            store.before(Question.CANCEL, this);
          }
        });
    removals.runDue();
    for (var one : List.of(practice, otherPractice)) {
      assertThat(Integer.parseInt(removed(one))).isBetween(3, 5);
    }
  }

  /** It goes on while the practice is suspended, and with uploads switched off. */
  @Test
  void nothingStopsTheRemoval() {
    upload(opened, NAME);
    practices.suspend(practice);
    store.switchOff();
    removeDue(Duration.ofHours(24));
    removeDue(Duration.ofHours(1));
    assertThat(store.count()).isZero();
    assertThat(count("core.incoming_file")).isEqualTo("0");
  }

  /**
   * What was sent waits for its checks, so the time for unsent files has stopped. The work that
   * looks after it fails here, so only the net under that work ends it, a day after it should have.
   */
  @Test
  void whatWasSentStaysLonger() {
    send(opened, List.of(upload(opened, NAME))).then().statusCode(200);
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE UPDATE ON transfers.request
          FOR EACH ROW EXECUTE FUNCTION transfers.invented_failure()\
        """);
    removeDue(Duration.ofDays(8).minusSeconds(1));
    assertThat(store.countFiles()).isEqualTo(1);
    assertThat(log).noneMatch(line -> line.contains("given up"));
    removeDue(Duration.ofSeconds(1));
    assertThat(store.count()).isZero();
    // The practice was told that records came, so somebody of us must hear of it.
    assertThat(log)
        .anyMatch(
            line -> line.startsWith("ERROR ") && line.contains("waited too long for their checks"));
  }

  // Activity

  /** A finished part counts, because the page says so. Asking for the files never does. */
  @Test
  void onlyThePageSaysThatSomebodyIsThere() {
    for (var time = 0; time < 5; time++) {
      clock.forward(Duration.ofMinutes(50));
      opened.post("/active", null).then().statusCode(200);
    }
    clock.forward(Duration.ofMinutes(50));
    files(opened);
    clock.forward(Duration.ofMinutes(11));
    assertProblem(opened.post("/files", null), 401, "not-signed-in");
  }

  /** A long upload keeps the visit open, by what the page says after each part. */
  @Test
  void anUploadKeepsTheVisitOpen() {
    for (var number = 1; number <= 4; number++) {
      var file = added(opened, number + ".pdf", CONTENT.length);
      clock.forward(Duration.ofMinutes(50));
      assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
      opened.post("/active", null).then().statusCode(200);
      finish(opened, file).then().statusCode(204);
    }
    var last = added(opened, "Last.pdf", CONTENT.length);
    clock.forward(Duration.ofMinutes(50));
    // The page asks by itself, and nobody is there.
    signed(opened, last, 1, CONTENT);
    files(opened);
    clock.forward(Duration.ofMinutes(11));
    assertProblem(sign(opened, last, 1, CONTENT), 401, "not-signed-in");
    assertProblem(opened.post("/active", null), 401, "not-signed-in");
  }

  // STOPPED

  static Stream<String> stops() {
    return Stream.of(
        "UPDATE core.practice SET status = 'SUSPENDED'",
        "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'",
        TwoPractices.MARKED,
        "HOLD",
        "UPDATE core.access_grant SET ended_at = now(), end_reason = 'REPLACED' WHERE purpose = 'UPLOAD'",
        SignInHelper.endedLink());
  }

  /** Suspended, locked, on hold or over: nothing goes on, and nothing goes away early. */
  @ParameterizedTest
  @MethodSource("stops")
  void whatHasStoppedTakesNothing(String change) {
    var whole = upload(opened, NAME);
    var half = added(opened, "Half.pdf", CONTENT.length);
    var asked = store.times(Question.SIGN);
    if (change.equals("HOLD")) {
      practices.proposeAddress(practice, CLINIC.entry(), "another@middle.example");
    } else {
      helper.asAdministrator(change);
    }
    clock.forward(Duration.ofSeconds(2));
    for (var answer :
        List.of(
            opened.post("/files", null),
            add(opened, "More.pdf", 5),
            sign(opened, half, 1, CONTENT),
            finish(opened, half),
            goOn(opened, half, List.of()),
            remove(opened, whole),
            opened.post("/files/" + whole + "/leave-out", null),
            opened.post("/files/take-back", null),
            opened.post("/files/" + whole + "/confirm", Map.of("theirs", true)),
            opened.post("/files/" + whole + "/ask-again", null),
            opened.post("/files/cancel", Map.of("sentAt", clock.instant().toString())),
            send(opened, List.of(whole, half)))) {
      assertProblem(answer, 401, "not-signed-in");
    }
    assertThat(store.times(Question.SIGN)).isEqualTo(asked);
    assertThat(stateOf(whole)).isEqualTo("SCANNING");
    assertThat(stateOf(half)).isEqualTo("UPLOADING");
    assertThat(status(opened)).isEqualTo("OPENED");
    removeDue(Duration.ofHours(24));
    assertThat(stateOf(whole)).isEqualTo("REMOVING");
  }

  /**
   * All but an address that is on hold, which a transaction of its own puts there. Whether an entry
   * can be used is held only for sending, so nothing else waits for that.
   */
  static Stream<Arguments> stopsBeside() {
    return stops()
        .filter(change -> !change.equals("HOLD"))
        .flatMap(change ->
            Stream.of(
                    "send",
                    "sign",
                    "add",
                    "finish",
                    "continue",
                    "remove",
                    "leave-out",
                    "take-back",
                    "confirm",
                    "ask-again",
                    "cancel")
                .filter(call -> call.equals("send") || !change.contains("directory_entry"))
                .map(call -> Arguments.of(change, call)));
  }

  /** It stops while the call waits for its turn. */
  @ParameterizedTest
  @MethodSource("stopsBeside")
  void whatStopsMeanwhileRefusesEveryCall(String change, String call) throws Exception {
    var file = upload(opened, NAME);
    var half = "";
    if (!call.equals("send")) {
      half = added(opened, "Half.pdf", CONTENT.length);
      assertThat(store.put(signed(opened, half, 1, CONTENT), CONTENT)).isTrue();
    }
    var other = half;
    Callable<Response> work =
        switch (call) {
          case "send" -> () -> send(opened, List.of(file));
          case "sign" -> () -> sign(opened, other, 1, CONTENT);
          case "add" -> () -> add(opened, "More.pdf", 5);
          case "finish" -> () -> finish(opened, other);
          case "continue" -> () -> goOn(opened, other, List.of());
          case "leave-out" -> () -> opened.post("/files/" + file + "/leave-out", null);
          case "take-back" -> () -> opened.post("/files/take-back", null);
          case "confirm" ->
              () -> opened.post("/files/" + file + "/confirm", Map.of("theirs", false));
          case "ask-again" -> () -> opened.post("/files/" + file + "/ask-again", null);
          case "cancel" ->
              () -> opened.post("/files/cancel", Map.of("sentAt", clock.instant().toString()));
          default -> () -> remove(opened, file);
        };
    var before = count("core.incoming_file");
    var asked = List.of(store.times(Question.SIGN), store.times(Question.PARTS));
    clock.forward(Duration.ofSeconds(2));
    // As everybody who changes an entry holds it.
    var held =
        change.contains("directory_entry")
            ? "SELECT pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0));%s"
                .formatted(CLINIC.entry(), change)
            : change;
    assertProblem(helper.whileItChanges(held, work), 401, "not-signed-in");
    assertThat(List.of(store.times(Question.SIGN), store.times(Question.PARTS))).isEqualTo(asked);
    assertThat(count("core.incoming_file")).isEqualTo(before);
    assertThat(stateOf(file)).isEqualTo("SCANNING");
    assertThat(status(opened)).isEqualTo("OPENED");
    assertThat(count("transfers.delivery WHERE state = 'SENT'")).isEqualTo("0");
  }

  /** Once an address that was proposed is taken back, the same draft goes on. */
  @Test
  void afterAHoldTheSameFilesAreThere() {
    var file = upload(opened, NAME);
    practices.proposeAddress(practice, CLINIC.entry(), "another@middle.example");
    clock.forward(Duration.ofMinutes(1));
    assertProblem(send(opened, List.of(file)), 401, "not-signed-in");
    practices.takeBackAddress(CLINIC.entry());
    send(colleague(), List.of(file)).then().statusCode(200);
  }

  /** Closed, withdrawn, refused: everything that the practice doesn't have goes, sent or not. */
  @ParameterizedTest
  @CsvSource({
    "WITHDRAWN, false",
    "WITHDRAWN, true",
    "CLOSED_BY_STAFF, false",
    "CLOSED_BY_STAFF, true",
    "REFUSED, false"
  })
  void theEndOfTheRequestTakesItsFiles(String why, boolean isSent) {
    var whole = upload(opened, NAME);
    var address = "";
    var half = whole;
    if (isSent) {
      send(opened, List.of(whole)).then().statusCode(200);
    } else {
      half = added(opened, "Half.pdf", CONTENT.length);
      address = signed(opened, half, 1, CONTENT);
    }
    var asked = store.times(Question.SIGN);
    helper.asAdministrator("TRUNCATE core.history");
    if (why.equals("REFUSED")) {
      opened
          .post("/answer", Map.of("kind", "CANNOT_SEND", "press", UUID.randomUUID()))
          .then()
          .statusCode(200);
    } else {
      change(opened, Status.CLOSED, ClosedReason.valueOf(why));
    }
    // In the same moment as the status, and before the removal has run.
    assertThat(count("core.incoming_file WHERE state <> 'REMOVING' OR name IS NOT NULL"))
        .isEqualTo("0");
    assertThat(count("transfers.delivery")).isEqualTo(isSent ? "1" : "0");
    assertProblem(opened.post("/files", null), 401, "not-signed-in");
    // No address is given for one part more.
    assertProblem(sign(opened, half, 1, CONTENT), 401, "not-signed-in");
    assertThat(store.times(Question.SIGN)).isEqualTo(asked);
    assertThat(history())
        .contains(
            "UNSENT_FILES_DELETED %s {\"FILES\": %d}"
                .formatted(why.equals("REFUSED") ? "VISITOR" : "PERSON", isSent ? 1 : 2));
    if (!isSent) {
      assertThat(store.put(address, CONTENT)).isTrue();
    }
    removeDue(Duration.ofMinutes(1));
    assertThat(store.count()).isZero();
  }

  /** The next link can go to another mailbox, whose reader must see nothing of the first one. */
  @Test
  void whatWasNotReceivedEndsWhenTheRequestIsSentAgain() {
    send(opened, List.of(upload(opened, NAME))).then().statusCode(200);
    change(opened, Status.SENT, null);
    assertThat(count("core.incoming_file WHERE state = 'REMOVING'")).isEqualTo("1");
    assertThat(count("transfers.delivery WHERE state = 'DRAFT'")).isEqualTo("0");
  }

  /**
   * The whole way of Staff: the address was replaced, and they press "Send again". Whatever the Old
   * Practice did before, the reader of the new mailbox sees nothing of it.
   */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"OPENED", "CANNOT_UPLOAD", "REFUSED"})
  void theNextLinkShowsNothingOfTheFirstOne(Status before) {
    var whole = upload(opened, NAME);
    // Its name can say whom the Record is about, and the next link can go to another mailbox.
    var bad = upload(opened, "Refused.pdf");
    var stored = one("SELECT stored_name FROM core.incoming_file WHERE id = '%s'".formatted(bad));
    var tag = one("SELECT etag FROM core.incoming_file WHERE id = '%s'".formatted(bad));
    scanner.say(UUID.fromString(stored), tag, "COMPLETED", "THREATS_FOUND");
    scans.runDue();
    assertThat(files(opened).getList("refused.id")).containsExactly(bad);
    var half = added(opened, "Half.pdf", CONTENT.length);
    var address = signed(opened, half, 1, CONTENT);
    if (before != Status.OPENED) {
      var kind = before == Status.REFUSED ? "CANNOT_SEND" : "NEEDS_HELP";
      opened
          .post("/answer", Map.of("kind", kind, "press", UUID.randomUUID()))
          .then()
          .statusCode(200);
    }
    assertThat(status(opened)).isEqualTo(before.name());
    practices.replaceAddress(practice, CLINIC.entry(), NEW_DESK);
    // Only the sending ends them, or the refusal before it.
    assertThat(stateOf(whole)).isEqualTo(before == Status.REFUSED ? "REMOVING" : "SCANNING");
    var asked = store.times(Question.SIGN);

    var next = requests.sendAgain(practice, opened, NEW_DESK);

    assertThat(next.link()).isNotEqualTo(opened.link());
    assertThat(files(next).getList("files")).isEmpty();
    assertThat(files(next).getList("refused")).isEmpty();
    assertThat(count("core.refused_file")).isEqualTo("0");
    assertThat(stateOf(whole)).isEqualTo("REMOVING");
    assertThat(stateOf(half)).isEqualTo("REMOVING");
    assertThat(count("transfers.delivery")).isEqualTo("0");
    assertThat(history())
        .filteredOn(line -> line.startsWith("UNSENT_FILES_DELETED"))
        .containsExactly(
            "UNSENT_FILES_DELETED %s {\"FILES\": 2}"
                .formatted(before == Status.REFUSED ? "VISITOR" : "JOB"));
    // The old link shows and signs nothing, and the new one begins with an empty list.
    opened.reopen().then().statusCode(200).body("state", equalTo("ENDED"));
    assertProblem(opened.post("/files", null), 401, "not-signed-in");
    assertProblem(sign(opened, half, 1, CONTENT), 401, "not-signed-in");
    assertThat(files(next).getList("files")).isEmpty();
    assertProblem(sign(next, half, 1, CONTENT), 404, "not-found");
    assertProblem(remove(next, whole), 404, "not-found");
    assertThat(store.times(Question.SIGN)).isEqualTo(asked);
    send(next, List.of(upload(next, "New.pdf"))).then().statusCode(200).body("files", hasSize(1));

    // A part that was signed before still arrives, and goes with the rest.
    assertThat(store.put(address, CONTENT)).isTrue();
    removeDue(Duration.ofMinutes(1));
    assertThat(store.count()).isEqualTo(1);
  }

  /** The practice waits for them, so a new address of the Old Practice changes nothing. */
  @Test
  void whatIsBeingCheckedStaysAndIsNotAskedForAgain() {
    var file = upload(opened, NAME);
    send(opened, List.of(file)).then().statusCode(200);
    practices.replaceAddress(practice, CLINIC.entry(), NEW_DESK);
    var before = history();
    assertProblem(requests.pressSendAgain(practice, opened, NEW_DESK), 409, "request-sent");
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(status(opened)).isEqualTo("BEING_CHECKED");
    assertThat(stateOf(file)).isEqualTo("SCANNING");
    assertThat(count("transfers.delivery WHERE state = 'SENT'")).isEqualTo("1");
    assertThat(history()).isEqualTo(before);
  }

  /** What the store says comes after the end of the Request. */
  @ParameterizedTest
  @EnumSource(
      value = Question.class,
      names = {"START", "SIGN", "PARTS", "COMPLETE"})
  void anEndWhileTheStoreIsAskedCounts(Question question) {
    var end = (Runnable) () -> change(opened, Status.CLOSED, ClosedReason.WITHDRAWN);
    var file = added(opened, NAME, CONTENT.length);
    if (question == Question.START) {
      store.after(question, end);
      assertProblem(sign(opened, file, 1, CONTENT), 401, "not-signed-in");
    } else {
      if (question == Question.SIGN) {
        store.after(question, end);
        // It was allowed when it was asked, so the part can arrive, and goes with the rest.
        assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
      } else {
        assertThat(store.put(signed(opened, file, 1, CONTENT), CONTENT)).isTrue();
        store.after(question, end);
        assertProblem(finish(opened, file), 401, "not-signed-in");
      }
    }
    assertThat(count("core.incoming_file WHERE state <> 'REMOVING'")).isEqualTo("0");
    removeDue(Duration.ZERO);
    assertThat(store.count()).isZero();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void sendingBesideAWithdrawalEndsWithdrawn(boolean isSentFirst) throws Exception {
    var file = upload(opened, NAME);
    Callable<Object> sending = () -> send(opened, List.of(file));
    Callable<Object> end = () -> change(opened, Status.CLOSED, ClosedReason.WITHDRAWN);
    var done =
        isSentFirst
            ? helper.whileLocked(HOLD, sending, end)
            : helper.whileLocked(HOLD, end, sending);
    ((Response) done.get(isSentFirst ? 0 : 1).get()).then().statusCode(isSentFirst ? 200 : 401);
    done.get(isSentFirst ? 1 : 0).get();
    assertThat(status(opened)).isEqualTo("CLOSED");
    assertThat(stateOf(file)).isEqualTo("REMOVING");
  }

  /** With the product off, what is open goes on (AD-4). */
  @Test
  void withTransfersOffAnOpenRequestCanStillGetItsFiles() {
    practices.switchOff(practice);
    send(opened, List.of(upload(opened, NAME))).then().statusCode(200);
  }

  /** As in production until everything exists that comes after an upload (D-94). */
  @Test
  void withUploadsOffEveryCallRefuses() {
    var file = upload(opened, NAME);
    var asked = store.times(Question.SIGN) + store.times(Question.START);
    store.switchOff();
    opened.post("/request", null).then().statusCode(200).body("uploads", equalTo(false));
    for (var answer :
        List.of(
            opened.post("/files", null),
            add(opened, NAME, 5),
            sign(opened, file, 1, CONTENT),
            finish(opened, file),
            goOn(opened, file, List.of()),
            remove(opened, file),
            opened.post("/files/" + file + "/leave-out", null),
            opened.post("/files/take-back", null),
            opened.post("/files/" + file + "/confirm", Map.of("theirs", true)),
            opened.post("/files/" + file + "/ask-again", null),
            opened.post("/files/cancel", Map.of("sentAt", clock.instant().toString())),
            send(opened, List.of(file)))) {
      assertProblem(answer, 409, "uploads-off");
    }
    assertThat(store.times(Question.SIGN) + store.times(Question.START)).isEqualTo(asked);
    assertThat(status(opened)).isEqualTo("OPENED");
  }

  // REACHED

  /** Both links are open and work. A file of the other one looks like one that doesn't exist. */
  @Test
  void aLinkReachesNoFileOfAnotherRequest() {
    var all = begin(List.of(CLINIC, SURGERY));
    var other = all.getLast();
    var theirs = added(other, NAME, CONTENT.length);
    upload(opened, "Own.pdf");
    var nowhere = UUID.randomUUID().toString();
    var before = one("SELECT f::text FROM core.incoming_file f WHERE id = '%s'".formatted(theirs));
    for (var call :
        List.<java.util.function.Function<String, Response>>of(
            file -> sign(opened, file, 1, CONTENT),
            file -> finish(opened, file),
            file -> remove(opened, file),
            file -> goOn(opened, file, sums(List.of(CONTENT))))) {
      var answer = call.apply(theirs);
      assertProblem(answer, 404, "not-found");
      assertThat(answer.asString()).isEqualTo(call.apply(nowhere).asString());
    }
    assertThat(send(opened, List.of(theirs)).asString())
        .isEqualTo(send(opened, List.of(nowhere)).asString());
    assertThat(opened.post("/files", null).asString()).doesNotContain(theirs, "record");
    assertThat(one("SELECT f::text FROM core.incoming_file f WHERE id = '%s'".formatted(theirs)))
        .isEqualTo(before);
    // With the ID of the other link, this browser is nobody.
    var stolen =
        new Opened(CLINIC, other.request(), opened.token(), other.link(), opened.cookies());
    assertProblem(stolen.post("/files", null), 401, "not-signed-in");
    // What ends one of them leaves the files of the other.
    change(opened, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertThat(stateOf(theirs)).isEqualTo("UPLOADING");
  }

  /** The names are on the page of the visitor, and nowhere else. */
  @Test
  void theNamesStandNowhereElse() {
    var file = upload(opened, NAME);
    var said = new ArrayList<String>();
    said.add(send(opened, List.of(file)).then().extract().headers().toString());
    said.add(opened.post("/request", null).asString());
    said.add(opened.reopen().asString());
    var session = practices.sessionOf(staff);
    var own = "/api/staff/practices/%s/requests/".formatted(practice.id());
    var page = Map.of("page", UUID.randomUUID(), "openedBy", staff.email());
    said.add(postIn(session, own + opened.request() + "/open", page).asString());
    said.add(postIn(session, own + opened.request() + "/history", page).asString());
    said.add(postIn(session, own + "list", Map.of("list", "OPEN")).asString());
    emails.sendDue();
    SentEmails.all().forEach(email -> said.add(email.toString()));
    assertThat(said).noneMatch(text -> text.contains("invented record") || text.contains("Rita"));
    for (var table :
        helper.asAdministrator(
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace
            WHERE relkind = 'r' AND nspname IN ('core', 'transfers')\
            """)) {
      assertThat(count(table + " t WHERE t::text LIKE '%invented record%'"))
          .as(table)
          .isEqualTo(table.equals("core.incoming_file") ? "1" : "0");
      assertThat(count(table + " t WHERE t::text LIKE '%Rita%'"))
          .as(table)
          .isEqualTo(table.equals("transfers.delivery") ? "1" : "0");
    }
  }

  /** The practice hears that something came, how many files and what they are said to be. */
  @Test
  void theHistoryOfTheRequestSaysHowManyFilesCame() {
    send(opened, UUID.randomUUID(), List.of(upload(opened, NAME)), SENDER, "SUMMARY")
        .then()
        .statusCode(200);
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/open".formatted(practice.id(), opened.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200).body("status", equalTo("BEING_CHECKED"));
    assertThat(answer.jsonPath().getList("history.event"))
        .contains("RECORDS_SENT", "REQUEST_STATUS_CHANGED");
    assertThat(answer.jsonPath().getMap("history.find { it.event == 'RECORDS_SENT' }"))
        .containsEntry("files", 1)
        .containsEntry("sentAs", "SUMMARY");
    assertThat(answer.jsonPath().getMap("history.find { it.event == 'REQUEST_STATUS_CHANGED' }"))
        .extractingByKeys("files", "sentAs")
        .containsOnlyNulls();
  }

  // Faults

  @ParameterizedTest
  @CsvSource({
    "transfers.delivery, UPDATE",
    "core.incoming_file, UPDATE",
    "transfers.request, UPDATE",
    "core.history, INSERT"
  })
  void aFaultWhileSendingChangesNothing(String table, String change) {
    var file = upload(opened, NAME);
    var press = UUID.randomUUID();
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE %s ON %s
          FOR EACH ROW EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(change, table));
    var failed = send(opened, press, List.of(file), SENDER, "FULL");
    assertThat(failed.statusCode()).isGreaterThanOrEqualTo(500);
    assertThat(failed.asString()).doesNotContain("Rita");
    helper.asAdministrator("DROP FUNCTION transfers.invented_failure CASCADE");
    assertThat(status(opened)).isEqualTo("OPENED");
    assertThat(history()).isEmpty();
    files(opened);
    send(opened, press, List.of(file), SENDER, "FULL").then().statusCode(200);
  }

  /** The database refuses it, too, whoever asks. */
  @Test
  void theDatabaseKeepsWhatCountsForGood() {
    var file = upload(opened, NAME);
    send(opened, List.of(file)).then().statusCode(200);
    for (var statement :
        List.of(
            "UPDATE transfers.delivery SET kind = 'SUMMARY'",
            "UPDATE transfers.delivery SET state = 'DRAFT', kind = NULL, sender_name = NULL,"
                + " press = NULL, sent_at = NULL",
            "DELETE FROM transfers.delivery",
            "DELETE FROM core.incoming_file")) {
      assertRefusedByTheDatabase(statement);
    }
    change(opened, Status.CLOSED, ClosedReason.WITHDRAWN);
    assertRefusedByTheDatabase(
        "UPDATE core.incoming_file SET state = 'SCANNING', name = 'back.pdf',"
            + " removing_since = NULL, next_try = NULL");
    assertRefusedByTheDatabase("DELETE FROM core.incoming_file");
  }

  private void assertRefusedByTheDatabase(String statement) {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> helper.asAdministrator(statement))
        .as(statement)
        .rootCause()
        .isInstanceOfSatisfying(
            java.sql.SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("23514"));
  }

  @Test
  void aNewLinkHasNoFilesYet() {
    opened
        .post("/files", null)
        .then()
        .statusCode(200)
        .body("open", equalTo(true))
        .body("files", empty())
        .body("sent", nullValue())
        .body("limits.size", equalTo((int) (500 * MEGABYTE)))
        .body("limits.files", equalTo(100))
        .body("limits.unsentHours", equalTo(24));
  }
}
