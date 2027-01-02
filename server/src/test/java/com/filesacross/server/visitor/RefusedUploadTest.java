package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.TestUploads.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.CheckWork;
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
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestChecks;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestScans;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What an Old Practice sees and does when a file isn't accepted (Story 4.3, FR-17). */
@ServerTest
class RefusedUploadTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000ba"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final Asked SURGERY =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000bb"),
          "Zebra Surgery",
          "Lithgow",
          "0255505050",
          "GGG-GGH");

  private static final String NAME = remember("Zoë invented record.zip");
  private static final String INNER = remember("Zoë/inner invented.exe");
  private static final byte[] CONTENT = "An invented record".getBytes(StandardCharsets.UTF_8);
  private static final Answer NOT_ACCEPTED = new Answer.Refused(RefusedWhy.NOT_ACCEPTED, INNER);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestUploads store;
  @Inject TestScans scanner;
  @Inject TestChecks checks;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject ScanWork scans;
  @Inject CheckWork work;
  @Inject RemovalWork removals;

  private final List<String> ofTheStore = new ArrayList<>();
  private final List<String> log = new ArrayList<>();
  private final Handler recorder =
      new Handler() {
        @Override
        public void publish(LogRecord line) {
          synchronized (log) {
            log.add(line.getMessage() + " " + line.getThrown());
            log.add(Arrays.toString(line.getParameters()));
          }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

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
    helper.asAdministrator("TRUNCATE core.history, core.email");
    store.clear();
    scanner.clear();
    checks.clear();
    Logger.getLogger("").addHandler(recorder);
  }

  /** Q-15: whatever a test did. */
  @AfterEach
  void nothingPrivateIsInTheLogTheHistoryOrAnEmail() {
    Logger.getLogger("").removeHandler(recorder);
    clock.runNormally();
    // How the store calls them is nobody's business either, and the ID is another one.
    assertThat(String.join("\n", log)).doesNotContain(ofTheStore.toArray(String[]::new));
    var left = new ArrayList<>(log);
    left.addAll(helper.asAdministrator("SELECT h::text FROM core.history h"));
    left.addAll(helper.asAdministrator("SELECT e::text FROM core.email e"));
    assertThat(String.join("\n", left)).doesNotContain("invented record", "inner invented");
    scanner.clear();
    checks.clear();
  }

  private static Response add(Opened by, String name, String replaces) {
    var body = new HashMap<String, Object>();
    body.put("press", UUID.randomUUID());
    body.put("name", name);
    body.put("size", CONTENT.length);
    body.put("modified", 1);
    if (replaces != null) {
      body.put("replaces", replaces);
    }
    return by.post("/files/add", body);
  }

  /** The whole way of a file into the store. */
  private String upload(Opened by, String name, String replaces) {
    var added = add(by, name, replaces);
    added.then().statusCode(200);
    var file = added.jsonPath().getString("file");
    put(by, file);
    return file;
  }

  private void put(Opened by, String file) {
    var signed =
        by.post(
            "/files/" + file + "/part",
            Map.of("number", 1, "checksum", HexFormat.of().formatHex(sha256(CONTENT))));
    assertThat(store.put(signed.jsonPath().getString("address"), CONTENT)).isTrue();
    by.post("/files/" + file + "/finish", null).then().statusCode(204);
  }

  /** The scanner passes it, and our own check says this. */
  private void check(String file, Answer answer) {
    scan(file, "NO_THREATS_FOUND");
    checks.answer(answer);
    work.runDue();
  }

  private void say(String file, String result) {
    var stored =
        helper
            .asAdministrator(
                "SELECT stored_name || ' ' || etag FROM core.incoming_file WHERE id = '%s'"
                    .formatted(file))
            .getFirst()
            .split(" ");
    ofTheStore.addAll(List.of(stored));
    scanner.say(UUID.fromString(stored[0]), stored[1], "COMPLETED", result);
  }

  private void scan(String file, String result) {
    say(file, result);
    scans.runDue();
  }

  private String refused(Opened by, String name) {
    var file = upload(by, name, null);
    check(file, NOT_ACCEPTED);
    return file;
  }

  private static JsonPath files(Opened by) {
    var answer = by.post("/files", null);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private static Response leaveOut(Opened by, String file) {
    return by.post("/files/" + file + "/leave-out", null);
  }

  private static Response send(Opened by, String... files) {
    return by.post(
        "/send",
        Map.of(
            "press",
            UUID.randomUUID(),
            "files",
            List.of(files),
            "confirmedFiles",
            List.of(),
            "name",
            "Rita Receptionist",
            "kind",
            "FULL"));
  }

  private static void assertProblem(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain("invented");
  }

  private String count(String table) {
    return helper.asAdministrator("SELECT count(*) FROM " + table).getFirst();
  }

  @Test
  void eachFileSaysWhereItIs() {
    var statuses = "SELECT id || ' ' || status FROM transfers.request ORDER BY id";
    var before = helper.asAdministrator(statuses);
    var good = upload(opened, "a.pdf", null);
    assertThat(files(opened).getList("files.state")).containsExactly("CHECKING");
    scan(good, "NO_THREATS_FOUND");
    // One of two checks is no answer yet.
    assertThat(files(opened).getList("files.state")).containsExactly("CHECKING");
    work.runDue();
    assertThat(files(opened).getList("files.state")).containsExactly("PASSED");
    assertThat(files(opened).getList("refused")).isEmpty();

    var bad = refused(opened, NAME);

    var shown = files(opened);
    assertThat(shown.getList("files.id")).containsExactly(good);
    assertThat(shown.getList("refused.id")).containsExactly(bad);
    assertThat(shown.getString("refused[0].name")).isEqualTo(NAME);
    assertThat(shown.getInt("refused[0].size")).isEqualTo(CONTENT.length);
    assertThat(shown.getString("refused[0].why")).isEqualTo("NOT_ACCEPTED");
    assertThat(shown.getString("refused[0].inner")).isEqualTo(INNER);
    assertThat(shown.getBoolean("refused[0].leftOut")).isFalse();
    // Nobody else hears of it: no email, no change of the Request, nothing in its History.
    assertThat(count("core.email")).isEqualTo("0");
    assertThat(count("core.history")).isEqualTo("0");
    assertThat(helper.asAdministrator(statuses)).isEqualTo(before);
    // The file itself is deleted.
    removals.runDue();
    assertThat(store.countFiles()).isEqualTo(1);
    // The other Request sees none of it.
    assertThat(files(other).getList("files.id")).isEmpty();
    assertThat(files(other).getList("refused")).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(RefusedWhy.class)
  void eachReasonIsSaid(RefusedWhy why) {
    var file = upload(opened, NAME, null);
    if (why == RefusedWhy.VIRUS) {
      scan(file, "THREATS_FOUND");
    } else {
      check(file, new Answer.Refused(why, null));
    }
    assertThat(files(opened).getString("refused[0].why")).isEqualTo(why.name());
    assertThat(files(opened).getString("refused[0].inner")).isNull();
  }

  // REFUSED_BEFORE_SEND

  @Test
  void aRefusedFileStopsSendUntilItIsLeftOut() {
    var good = upload(opened, "a.pdf", null);
    var bad = refused(opened, NAME);
    assertProblem(send(opened, good), 409, "files-refused");
    assertProblem(send(opened, good, bad), 409, "files-refused");
    assertThat(count("core.history")).isEqualTo("0");

    leaveOut(opened, bad)
        .then()
        .statusCode(200)
        .body("files", hasSize(1))
        .body("refused[0].leftOut", equalTo(true));
    var first = helper.asAdministrator("SELECT left_out_at::text FROM core.refused_file");
    clock.forward(Duration.ofMinutes(1));
    // Twice, or by a colleague: nothing changes.
    leaveOut(opened, bad).then().statusCode(200);
    assertThat(helper.asAdministrator("SELECT left_out_at::text FROM core.refused_file"))
        .isEqualTo(first);

    send(opened, good)
        .then()
        .statusCode(200)
        .body("files", hasSize(1))
        .body("refused[0].leftOut", equalTo(true));
    // It was answered before, so nothing changes. What happens to a later one is in
    // DeliveryWorkTest.
    leaveOut(opened, bad).then().statusCode(200).body("sent.kind", equalTo("FULL"));
    // The page promised that the practice hears of it, so it does, once.
    assertThat(helper.asAdministrator("SELECT type FROM core.history ORDER BY type"))
        .containsExactly("FILES_LEFT_OUT", "RECORDS_SENT", "REQUEST_STATUS_CHANGED");
  }

  @Test
  void theLastFileCannotBeLeftOut() {
    var bad = refused(opened, NAME);
    var second = refused(opened, "b.zip");
    assertProblem(leaveOut(opened, bad), 409, "last-file");
    assertProblem(send(opened), 409, "files-refused");
    upload(opened, "a.pdf", null);
    leaveOut(opened, bad).then().statusCode(200);
    leaveOut(opened, second).then().statusCode(200);
  }

  @Test
  void anotherFileTakesItsPlace() {
    var bad = refused(opened, NAME);
    var good = upload(opened, "a.pdf", bad);
    assertThat(files(opened).getList("refused")).isEmpty();
    send(opened, good).then().statusCode(200);
  }

  private static List<String> refusedNow(Opened by) {
    return files(by).getList("refused.id");
  }

  /** Until it is whole, nobody knows whether the Record is. */
  @Test
  void aRefusalIsHiddenWhileItsReplacementIsOnItsWay() {
    var good = upload(opened, "a.pdf", null);
    var bad = refused(opened, NAME);
    var next = add(opened, "b.pdf", bad).jsonPath().getString("file");
    assertThat(refusedNow(opened)).isEmpty();
    // Nobody can go on without either of them.
    assertProblem(send(opened, good), 409, "files-changed");
    assertProblem(send(opened, good, next), 409, "files-not-ready");
    assertProblem(leaveOut(opened, bad), 404, "not-found");
    put(opened, next);
    assertThat(refusedNow(opened)).isEmpty();
    // It waits until somebody knows whether that one is right, also after it was sent.
    send(opened, good, next).then().statusCode(200).body("refused", hasSize(0));
    assertThat(count("core.refused_file")).isEqualTo("1");
    check(next, new Answer.Passed(Compared.MATCHED));
    assertThat(count("core.refused_file")).isEqualTo("0");
  }

  /** By hand, or because nobody went on with it: the Record isn't complete, and Send stops. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRefusalIsThereAgainWhenItsReplacementNeverArrives(boolean isByHand) {
    upload(opened, "a.pdf", null);
    var bad = refused(opened, NAME);
    leaveOut(opened, bad).then().statusCode(200);
    var next = add(opened, "b.pdf", bad).jsonPath().getString("file");
    assertThat(refusedNow(opened)).isEmpty();
    if (isByHand) {
      opened.post("/files/" + next + "/remove", null).then().statusCode(204);
    } else {
      clock.forward(Duration.ofHours(24));
      removals.runDue();
      requests.enter(opened);
    }
    assertThat(refusedNow(opened)).containsExactly(bad);
    // Whoever chose another file doesn't want to go on without it, so the page asks again.
    assertThat(files(opened).getList("refused.leftOut")).containsExactly(false);
    var good = upload(opened, "c.pdf", null);
    var there = files(opened).<String>getList("files.id");
    assertThat(there).contains(good);
    assertProblem(send(opened, there.toArray(String[]::new)), 409, "files-refused");
    // And again, with one that arrives.
    var last = upload(opened, "d.pdf", bad);
    assertThat(refusedNow(opened)).isEmpty();
    there = files(opened).getList("files.id");
    assertThat(there).contains(last);
    send(opened, there.toArray(String[]::new)).then().statusCode(200);
  }

  /**
   * The one that isn't accepted either has a reason of its own, and the first one is missing as
   * before. A third one in the place of the second is in that of the first, too.
   */
  @Test
  void aReplacementCanBeRefusedToo() {
    var bad = refused(opened, NAME);
    // Those of one moment have no order.
    clock.forward(Duration.ofMillis(1));
    var next = upload(opened, "b.zip", bad);
    check(next, NOT_ACCEPTED);
    assertThat(refusedNow(opened)).containsExactly(bad, next);
    var right = upload(opened, "c.pdf", next);
    assertThat(refusedNow(opened)).isEmpty();
    check(right, new Answer.Passed(Compared.MATCHED));
    assertThat(count("core.refused_file")).isEqualTo("0");
    send(opened, right).then().statusCode(200);
  }

  /** The upload of the right file had stopped before, so the page only goes on with it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aFileThatGoesOnCanTakeThePlaceToo(boolean arrives) {
    var half = add(opened, "b.pdf", null).jsonPath().getString("file");
    var foreign = refused(other, NAME);
    var bad = refused(opened, NAME);
    var body = new HashMap<String, Object>(Map.of("parts", List.of(), "replaces", foreign));
    opened.post("/files/" + half + "/continue", body).then().statusCode(200);
    assertThat(refusedNow(other)).containsExactly(foreign);
    assertThat(refusedNow(opened)).containsExactly(bad);
    body.put("replaces", bad);
    opened.post("/files/" + half + "/continue", body).then().statusCode(200);
    assertThat(refusedNow(opened)).isEmpty();
    if (arrives) {
      put(opened, half);
      check(half, new Answer.Passed(Compared.MATCHED));
      assertThat(count("core.refused_file WHERE id = '" + bad + "'")).isEqualTo("0");
    } else {
      opened.post("/files/" + half + "/remove", null).then().statusCode(204);
      assertThat(refusedNow(opened)).containsExactly(bad);
    }
  }

  /** The page says so. Nobody has to do anything, and Send works. */
  @Test
  void aCheckThatTakesLongSaysSo() {
    var file = upload(opened, "a.pdf", null);
    clock.forward(Duration.ofMinutes(29));
    var second = upload(opened, "b.pdf", null);
    assertThat(files(opened).getList("files.late")).containsExactly(false, false);
    clock.forward(Duration.ofMinutes(1));
    assertThat(files(opened).getList("files.late")).containsExactly(true, false);
    scan(file, "NO_THREATS_FOUND");
    assertThat(files(opened).getList("files.late")).containsExactly(true, false);
    work.runDue();
    assertThat(files(opened).getList("files.late")).containsExactly(false, false);
    send(opened, file, second).then().statusCode(200);
  }

  /** It can be the one that was missing, so the page asks again. */
  @Test
  void addingAnyFileAsksAgainAboutTheOthers() {
    upload(opened, "a.pdf", null);
    var bad = refused(opened, NAME);
    var second = refused(opened, "b.zip");
    leaveOut(opened, bad).then().statusCode(200);
    leaveOut(opened, second).then().statusCode(200);
    // One that can't be added changes nothing.
    add(opened, "a.exe", bad).then().statusCode(422);
    assertThat(files(opened).getList("refused.leftOut")).containsExactly(true, true);
    upload(opened, "c.pdf", second);
    assertThat(files(opened).getList("refused.id")).containsExactly(bad);
    assertThat(files(opened).getList("refused.leftOut")).containsExactly(false);
  }

  /** The answer was lost, and the page asks again after somebody chose to go on. */
  @Test
  void aRepeatedPressDoesNotAskAgain() {
    upload(opened, "a.pdf", null);
    var bad = refused(opened, NAME);
    var body = Map.of("press", UUID.randomUUID(), "name", "b.pdf", "size", 5, "modified", 1);
    opened.post("/files/add", body).then().statusCode(200);
    leaveOut(opened, bad).then().statusCode(200);
    opened.post("/files/add", body).then().statusCode(200);
    assertThat(files(opened).getList("refused.leftOut")).containsExactly(true);
  }

  /** As one that doesn't exist: another Request, a file that wasn't refused, and no file at all. */
  @Test
  void onlyARefusedFileOfThisRequestCanBeLeftOutOrReplaced() {
    var good = upload(opened, "a.pdf", null);
    upload(other, "b.pdf", null);
    var foreign = refused(other, NAME);
    for (var file : List.of(good, foreign, UUID.randomUUID().toString())) {
      assertProblem(leaveOut(opened, file), 404, "not-found");
    }
    upload(opened, "c.pdf", foreign);
    assertThat(files(other).getList("refused.id")).containsExactly(foreign);
    assertThat(files(other).getList("refused.leftOut")).containsExactly(false);
  }

  /** Otherwise whoever comes back finds no reason. */
  @Test
  void theReasonStaysWhenTheFilesOfTheDraftAreGone() {
    upload(opened, "a.pdf", null);
    var bad = refused(opened, NAME);
    clock.forward(Duration.ofHours(24));
    removals.runDue();
    requests.enter(opened);
    assertThat(files(opened).getList("files")).isEmpty();
    assertThat(files(opened).getList("refused.id")).containsExactly(bad);
  }

  // SEND_WHILE_CHECKED

  @Test
  void aCheckThatRunsDoesNotStopSendAndItsResultFollows() {
    var file = upload(opened, NAME, null);
    var second = upload(opened, "b.pdf", null);
    send(opened, file, second)
        .then()
        .statusCode(200)
        .body("files.state", equalTo(List.of("CHECKING", "CHECKING")));
    check(file, NOT_ACCEPTED);
    var shown = files(opened);
    assertThat(shown.getList("files.id")).containsExactly(second);
    assertThat(shown.getList("refused.id")).containsExactly(file);
    // Somebody must say what to do about it, which is in DeliveryWorkTest.
    assertThat(helper.asAdministrator("SELECT state FROM transfers.delivery"))
        .containsExactly("SENT");
  }

  /** Either Send sees the refusal, or the refusal finds that it was sent. In both orders. */
  @Test
  void aRefusalJustBeforeSendStopsIt() throws Exception {
    var file = upload(opened, NAME, null);
    var second = upload(opened, "b.pdf", null);
    say(file, "THREATS_FOUND");
    var answers =
        helper.<Response>whileLocked(
            holding(file), () -> scanned(), () -> send(opened, file, second));
    answers.get(0).get();
    assertProblem(answers.get(1).get(), 409, "files-refused");
    assertThat(helper.asAdministrator("SELECT state FROM transfers.delivery"))
        .containsExactly("DRAFT");
  }

  @Test
  void aRefusalJustAfterSendFindsItSent() throws Exception {
    var file = upload(opened, NAME, null);
    var second = upload(opened, "b.pdf", null);
    say(file, "THREATS_FOUND");
    var answers =
        helper.<Response>whileLocked(
            holding(file), () -> send(opened, file, second), () -> scanned());
    answers.get(0).get().then().statusCode(200).body("files", hasSize(2));
    answers.get(1).get();
    assertThat(files(opened).getList("refused.why")).containsExactly("VIRUS");
    assertThat(files(opened).getList("files.id")).containsExactly(second);
  }

  private static String holding(String file) {
    return "SELECT 1 FROM core.incoming_file WHERE id = '%s' FOR UPDATE".formatted(file);
  }

  private Response scanned() {
    scans.runDue();
    return null;
  }

  // ENDS_MEANWHILE

  private void withdraw() {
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
  }

  /** No name and no reason stays, before and after Send, and a late result changes nothing. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whenTheRequestEndsTheReasonsGoToo(boolean isSent) {
    var waiting = upload(opened, "a.pdf", null);
    if (isSent) {
      var bad = upload(opened, NAME, null);
      send(opened, waiting, bad).then().statusCode(200);
      check(bad, NOT_ACCEPTED);
    } else {
      refused(opened, NAME);
    }
    say(waiting, "THREATS_FOUND");
    assertThat(count("core.refused_file")).isEqualTo("1");
    withdraw();
    assertThat(count("core.refused_file")).isEqualTo("0");
    scans.runDue();
    assertThat(scanner.left()).isZero();
    assertThat(count("core.refused_file")).isEqualTo("0");
    removals.runDue();
    assertThat(store.countFiles()).isZero();
  }

  /** The end holds the files, so a result either comes before it, and goes with it, or after. */
  @Test
  void aResultAtTheMomentOfTheEndLeavesNothingBehind() throws Exception {
    var file = upload(opened, NAME, null);
    for (var order : List.of("result first", "end first")) {
      if (order.equals("end first")) {
        file = upload(other, NAME, null);
        opened = other;
      }
      say(file, "THREATS_FOUND");
      Callable<Response> end =
          () -> {
            withdraw();
            return null;
          };
      Callable<Response> result = this::scanned;
      var works = order.equals("end first") ? List.of(end, result) : List.of(result, end);
      for (var one : helper.whileAllWait(holding(file), works, () -> {})) {
        one.get();
      }
      assertThat(count("core.refused_file")).as(order).isEqualTo("0");
      assertThat(helper.asAdministrator("SELECT DISTINCT state FROM core.incoming_file"))
          .as(order)
          .containsExactly("REMOVING");
    }
  }
}
