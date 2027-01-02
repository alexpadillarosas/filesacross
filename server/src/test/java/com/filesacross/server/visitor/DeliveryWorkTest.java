package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestUploads.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.CheckWork;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.history.Actor;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestChecks;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestScans;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ChangeWork;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.DeliveryWork;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.FieldSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What becomes of files after "Send records" when not all of them go on (Story 4.3, FR-17). */
@ServerTest
class DeliveryWorkTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000ca"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final Asked SURGERY =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000cb"),
          "Zebra Surgery",
          "Lithgow",
          "0255505050",
          "GGG-GGH");

  private static final String NAME = remember("Zoë invented record.zip");
  private static final String INNER = remember("Zoë/inner invented.exe");
  private static final byte[] CONTENT = "An invented record".getBytes(StandardCharsets.UTF_8);
  private static final Duration SECOND = Duration.ofSeconds(1);
  private static final Duration TO_EMAIL = Duration.ofMinutes(5);
  private static final Duration TO_ANSWER = Duration.ofHours(72);
  private static final Duration TO_CHECK = Duration.ofDays(7);

  /** The newest entry about it, on the page of the Request. */
  private static final String RETURNED = "history.find { it.event == 'FILES_RETURNED' }";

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
  @Inject DeliveryWork deliveries;
  @Inject EmailWorker emails;
  @Inject ChangeWork changes;

  private Practice practice;
  private Person staff;
  private Opened opened;
  private Opened other;
  private String address;

  @BeforeEach
  void twoOpenedRequests() {
    helper.startEmpty();
    practice = practices.add().one();
    practices.nothingIsSigned();
    var all = requests.open(practice, How.DRAWN, List.of(CLINIC, SURGERY));
    opened = all.get(0);
    other = all.get(1);
    staff = practices.person(practice, "STAFF");
    address =
        one(
            "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                .formatted(CLINIC.entry()));
    helper.asAdministrator("TRUNCATE core.history, core.email");
    SentEmails.clear();
    store.clear();
    scanner.clear();
    checks.clear();
  }

  /** Q-15: whatever a test did. */
  @AfterEach
  void nothingPrivateIsInTheHistoryOrAnEmail() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
    clock.runNormally();
    var left = new ArrayList<>(helper.asAdministrator("SELECT h::text FROM core.history h"));
    left.addAll(helper.asAdministrator("SELECT e::text FROM core.email e"));
    SentEmails.all().forEach(email -> left.add(email.toString() + email.text()));
    assertThat(String.join("\n", left)).doesNotContain("invented record", "inner invented");
    scanner.clear();
    checks.clear();
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String count(String table) {
    return one("SELECT count(*) FROM " + table);
  }

  private static String upload(TestUploads store, Opened by, String name, String replaces) {
    var body = new HashMap<String, Object>();
    body.put("press", UUID.randomUUID());
    body.put("name", name);
    body.put("size", CONTENT.length);
    body.put("modified", 1);
    if (replaces != null) {
      body.put("replaces", replaces);
    }
    var added = by.post("/files/add", body);
    added.then().statusCode(200);
    var file = added.jsonPath().getString("file");
    var signed =
        by.post(
            "/files/" + file + "/part",
            Map.of("number", 1, "checksum", HexFormat.of().formatHex(sha256(CONTENT))));
    assertThat(store.put(signed.jsonPath().getString("address"), CONTENT)).isTrue();
    by.post("/files/" + file + "/finish", null).then().statusCode(204);
    return file;
  }

  private String upload(String name) {
    // The clock stands still, and the files are shown in the order of their time.
    clock.forward(Duration.ofMillis(1));
    return upload(store, opened, name, null);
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

  /** Added and sent at once, so the checks of all of them still go on. */
  private List<String> sent(String... names) {
    var files = Stream.of(names).map(this::upload).toList();
    send(opened, files.toArray(String[]::new)).then().statusCode(200);
    return files;
  }

  private void say(String file, String result) {
    var stored =
        one("SELECT stored_name || ' ' || etag FROM core.incoming_file WHERE id = '" + file + "'")
            .split(" ");
    scanner.say(UUID.fromString(stored[0]), stored[1], "COMPLETED", result);
  }

  private void pass(String file) {
    say(file, "NO_THREATS_FOUND");
    scans.runDue();
    checks.clear();
    work.runDue();
  }

  private void refuse(String file) {
    refuse(file, RefusedWhy.PASSWORD);
  }

  private void refuse(String file, RefusedWhy why) {
    say(file, "NO_THREATS_FOUND");
    scans.runDue();
    checks.answer(new Answer.Refused(why, INNER));
    work.runDue();
    checks.clear();
  }

  /** Only a person can tell whose it is. */
  private void ask(String file) {
    say(file, "NO_THREATS_FOUND");
    scans.runDue();
    checks.answer(new Answer.Passed(Compared.NOT_FOUND));
    work.runDue();
    checks.clear();
  }

  private static JsonPath files(Opened by) {
    var answer = by.post("/files", null);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private Response leaveOut(String file) {
    return opened.post("/files/" + file + "/leave-out", null);
  }

  private Response takeBack() {
    return opened.post("/files/take-back", null);
  }

  private String status() {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(opened.request()));
  }

  private String delivery() {
    return one("SELECT concat_ws(' ', state, returned_why) FROM transfers.delivery");
  }

  /** The state of each one, and nothing about those that the store has to forget. */
  private List<String> kept() {
    return helper.asAdministrator(
        "SELECT state FROM core.incoming_file WHERE state <> 'REMOVING' ORDER BY id");
  }

  /** After hours in which other emails can wait, and {@link OpenedRequests#enter} expects none. */
  private void comeBack() {
    emails.sendDue();
    requests.enter(opened);
  }

  private List<String> waiting() {
    return helper.asAdministrator(
        "SELECT template FROM core.email WHERE state = 'WAITING' ORDER BY template");
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(opened.request()));
  }

  private JsonPath page() {
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/open".formatted(practice.id(), opened.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    assertThat(answer.asString()).doesNotContain("invented record", "inner invented");
    return answer.jsonPath();
  }

  private void runAt(Instant moment) {
    clock.stopAt(moment);
    deliveries.runDue();
  }

  private void suspend() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%1$s';
        INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by)
        VALUES (gen_random_uuid(), '%1$s', 'SUSPENDED', 'An invented reason', '%2$s',
          gen_random_uuid())\
        """
            .formatted(practice.id(), clock.instant()));
  }

  private void endSuspension() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%1$s';
        UPDATE core.practice_stop SET ended_at = '%2$s', ended_by = gen_random_uuid()
        WHERE practice_id = '%1$s' AND ended_at IS NULL\
        """
            .formatted(practice.id(), clock.instant()));
  }

  // SOME_REFUSED

  @Test
  void theQuestionIsOnThePageAtOnceAndLeavesByEmailAfterFiveMinutes() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    refuse(files.get(1));
    var asked = clock.instant();
    var shown = files(opened);
    assertThat(shown.getList("files.state")).containsExactly("PASSED");
    assertThat(shown.getList("refused.why")).containsExactly("PASSWORD");
    assertThat(Instant.parse(shown.getString("answerBy"))).isEqualTo(asked.plus(TO_ANSWER));
    assertThat(page().getInt("checked.questions")).isEqualTo(1);
    // Its email isn't due yet.
    assertThat(page().getString("checked.told")).isNull();

    runAt(asked.plus(TO_EMAIL).minus(SECOND));
    assertThat(waiting()).isEmpty();
    // For Staff, the number and the reason, and nothing else.
    assertThat(history())
        .last()
        .isEqualTo("FILES_REFUSED JOB {\"FILES\": 1, \"REASON\": \"PASSWORD\"}");
    runAt(asked.plus(TO_EMAIL));
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    deliveries.runDue();
    assertThat(page().getString("checked.told")).isEqualTo("WAITING");
    emails.sendDue();
    deliveries.runDue();
    assertThat(page().getString("checked.told")).isEqualTo("EMAILED");
    assertThat(waiting()).isEmpty();
    assertThat(history()).filteredOn(line -> line.startsWith("FILES_REFUSED")).hasSize(1);
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(address);
          assertThat(email.subject()).contains(CLINIC.reference());
          assertThat(email.text())
              .contains("Use the link in our earlier email", "Phone us on")
              .doesNotContain("password", OpenedRequests.PATIENT, "http", "PASSWORD");
        });
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** Two at once are one question, and each reason is one entry. */
  @Test
  void twoRefusalsAtOnceAreOneQuestion() throws Exception {
    var files = sent("a.pdf", NAME, "c.pdf", "d.pdf");
    refuse(files.get(1));
    say(files.get(2), "THREATS_FOUND");
    say(files.get(3), "THREATS_FOUND");
    scans.runDue();
    clock.forward(TO_EMAIL);
    // Two servers look at the same moment.
    Callable<Response> run =
        () -> {
          deliveries.runDue();
          return null;
        };
    for (var one :
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            List.of(run, run),
            () -> {})) {
      one.get();
    }
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    assertThat(history().subList(history().size() - 2, history().size()))
        .containsExactlyInAnyOrder(
            "FILES_REFUSED JOB {\"FILES\": 2, \"REASON\": \"VIRUS\"}",
            "FILES_REFUSED JOB {\"FILES\": 1, \"REASON\": \"PASSWORD\"}");
  }

  // SEND_OTHERS

  @Test
  void theOthersGoOnWithoutTheRefusedOnes() {
    var files = sent("a.pdf", NAME, "c.pdf");
    pass(files.get(0));
    refuse(files.get(1));
    refuse(files.get(2));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    leaveOut(files.get(1)).then().statusCode(200).body("refused.leftOut", hasSize(2));
    // One still waits for an answer.
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    assertThat(history()).noneMatch(line -> line.startsWith("FILES_LEFT_OUT"));
    leaveOut(files.get(2)).then().statusCode(200).body("answerBy", nullValue());
    leaveOut(files.get(2)).then().statusCode(200);
    assertThat(waiting()).isEmpty();
    assertThat(history()).last().isEqualTo("FILES_LEFT_OUT VISITOR {\"FILES\": 2}");
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(delivery()).isEqualTo("SENT");
    var staffPage = page();
    assertThat(staffPage.getInt("checked.questions")).isZero();
    assertThat(staffPage.getString("checked.told")).isNull();
    assertThat(staffPage.getInt("history.find { it.event == 'FILES_LEFT_OUT' }.files"))
        .isEqualTo(2);
    clock.forward(TO_ANSWER);
    deliveries.runDue();
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** A second question after the first answer has an email and a time of its own. */
  @Test
  void aLaterRefusalAsksAgain() {
    var files = sent("a.pdf", NAME, "c.pdf");
    refuse(files.get(1));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    emails.sendDue();
    leaveOut(files.get(1)).then().statusCode(200);
    clock.forward(Duration.ofHours(70));
    comeBack();
    refuse(files.get(2));
    var asked = clock.instant();
    assertThat(Instant.parse(files(opened).getString("answerBy"))).isEqualTo(asked.plus(TO_ANSWER));
    runAt(asked.plus(TO_EMAIL));
    // Each run does one thing, and the check has taken long, too.
    deliveries.runDue();
    assertThat(waiting()).contains("FILES_NEED_ANSWER");
    comeBack();
    leaveOut(files.get(2)).then().statusCode(200);
    assertThat(history()).last().isEqualTo("FILES_LEFT_OUT VISITOR {\"FILES\": 1}");
  }

  /**
   * One that is refused after the email isn't in it. While nobody answers, one email is enough.
   * Whoever answers about the first one, with a page that didn't show the other, hears of that.
   */
  @Test
  void aRefusalDuringTheQuestionIsAskedAboutOnceSomebodyAnswered() {
    var files = sent("a.pdf", NAME, "c.pdf");
    refuse(files.get(1));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    emails.sendDue();
    clock.forward(Duration.ofMinutes(10));
    refuse(files.get(2));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    deliveries.runDue();
    assertThat(waiting()).isEmpty();
    leaveOut(files.get(1)).then().statusCode(200).body("sent.kind", equalTo("FULL"));
    deliveries.runDue();
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    emails.sendDue();
    clock.forward(Duration.ofMinutes(10));
    deliveries.runDue();
    assertThat(waiting()).isEmpty();
    assertThat(SentEmails.all()).hasSize(2);
  }

  @Test
  void theLastOneCannotBeLeftOutAfterSendEither() {
    var files = sent(NAME);
    refuse(files.getFirst());
    leaveOut(files.getFirst()).then().statusCode(409).body("code", equalTo("last-file"));
  }

  // REPLACE

  @Test
  void whoReplacesOneGoesOnWithADraftAndKeepsTheResults() {
    var files = sent("a.pdf", NAME, "c.pdf");
    pass(files.get(0));
    refuse(files.get(1));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    clock.forward(Duration.ofHours(30));
    comeBack();

    takeBack()
        .then()
        .statusCode(200)
        .body("open", equalTo(true))
        .body("sent", nullValue())
        .body("returned", equalTo("REPLACING"))
        .body("files.state", equalTo(List.of("PASSED", "CHECKING")))
        .body("refused.id", equalTo(List.of(files.get(1))));
    // A second window, or an answer that was lost.
    takeBack().then().statusCode(200).body("returned", equalTo("REPLACING"));

    assertThat(status()).isEqualTo("OPENED");
    assertThat(waiting()).isEmpty();
    assertThat(history().subList(history().size() - 2, history().size()))
        .containsExactly(
            "REQUEST_STATUS_CHANGED VISITOR {\"STATUS\": {\"NEW\": \"OPENED\", \"OLD\":"
                + " \"BEING_CHECKED\"}}",
            "FILES_TAKEN_BACK VISITOR {}");
    // The time of a draft begins again (G-3).
    var end = clock.instant().plus(Duration.ofHours(24));
    clock.stopAt(end.minus(SECOND));
    removals.runDue();
    assertThat(kept()).containsExactly("CLEARED", "SCANNING");
    comeBack();
    var next = upload(store, opened, "b.pdf", files.get(1));
    send(opened, files.get(0), files.get(2), next)
        .then()
        .statusCode(200)
        .body("refused", hasSize(0))
        .body("returned", nullValue());
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(delivery()).isEqualTo("SENT");
    // And they aren't taken for a draft of yesterday.
    clock.stopAt(end.plus(SECOND));
    removals.runDue();
    assertThat(kept()).hasSize(3);
    pass(next);
    assertThat(files(opened).getList("files.state"))
        .containsExactly("PASSED", "CHECKING", "PASSED");
  }

  /** B.9: the email that asks is there, and hasn't left. */
  @Test
  void takingBackEndsTheEmailThatStillWaits() {
    refuse(sent("a.pdf", NAME).get(1));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    takeBack().then().statusCode(200);
    assertThat(waiting()).isEmpty();
  }

  /** D.3: a new file asks again about the one that was left out before. */
  @Test
  void whatWasLeftOutIsAskedAgainOnceAnotherFileIsAdded() {
    var files = sent("a.pdf", NAME, "c.pdf");
    refuse(files.get(1));
    leaveOut(files.get(1)).then().statusCode(200);
    refuse(files.get(2));
    takeBack().then().statusCode(200).body("refused.leftOut", equalTo(List.of(true, false)));
    var next = upload(store, opened, "d.pdf", files.get(2));
    var shown = files(opened);
    assertThat(shown.getList("refused.id")).containsExactly(files.get(1));
    assertThat(shown.getList("refused.leftOut")).containsExactly(false);
    send(opened, files.get(0), next).then().statusCode(409).body("code", equalTo("files-refused"));
    leaveOut(files.get(1)).then().statusCode(200);
    send(opened, files.get(0), next).then().statusCode(200);
    // It was told once after the first answer, and nobody chose it again for another sending.
    assertThat(history()).filteredOn(line -> line.startsWith("FILES_LEFT_OUT")).hasSize(1);
  }

  /** Whatever is left out when it is sent is in the History, also when nobody had to answer. */
  @Test
  void whatWasLeftOutBeforeTheFilesCameBackIsToldWithTheNextSend() {
    var files = sent("a.pdf", NAME, "c.pdf");
    refuse(files.get(1));
    refuse(files.get(2));
    leaveOut(files.get(1)).then().statusCode(200);
    takeBack().then().statusCode(200);
    leaveOut(files.get(2)).then().statusCode(200);
    assertThat(history()).noneMatch(line -> line.startsWith("FILES_LEFT_OUT"));
    send(opened, files.get(0)).then().statusCode(200);
    assertThat(history().subList(history().size() - 2, history().size()))
        .satisfiesExactly(
            line -> assertThat(line).startsWith("RECORDS_SENT"),
            line -> assertThat(line).isEqualTo("FILES_LEFT_OUT VISITOR {\"FILES\": 2}"));
  }

  @Test
  void aDraftThatWasTakenBackEndsAfterItsTimeAndKeepsTheReason() {
    var files = sent("a.pdf", NAME);
    refuse(files.get(1));
    takeBack().then().statusCode(200);
    clock.forward(Duration.ofHours(24));
    removals.runDue();
    assertThat(kept()).isEmpty();
    comeBack();
    assertThat(files(opened).getList("refused.id")).containsExactly(files.get(1));
  }

  /** Only an open question lets somebody take it back. */
  @Test
  void withoutAnOpenRefusalNothingIsTakenBack() {
    takeBack().then().statusCode(200).body("returned", nullValue());
    var files = sent("a.pdf", NAME);
    takeBack().then().statusCode(200).body("sent.kind", equalTo("FULL"));
    refuse(files.get(1));
    leaveOut(files.get(1)).then().statusCode(200);
    takeBack().then().statusCode(200).body("sent.kind", equalTo("FULL"));
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(history()).noneMatch(line -> line.startsWith("FILES_TAKEN_BACK"));
    // Of another Request, with a link that works.
    other.post("/files/take-back", null).then().statusCode(200).body("sent", nullValue());
    assertThat(delivery()).isEqualTo("SENT");
  }

  // ALL_REFUSED

  @Test
  void whenNoneIsAcceptedTheRequestIsOpenAgainAtOnce() {
    var files = sent("a.pdf", NAME);
    refuse(files.get(0), RefusedWhy.VIRUS);
    deliveries.runDue();
    assertThat(status()).isEqualTo("BEING_CHECKED");
    refuse(files.get(1));
    deliveries.runDue();
    deliveries.runDue();

    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT ALL_REFUSED");
    assertThat(waiting()).containsExactly("FILES_NOT_ACCEPTED");
    assertThat(history())
        .last()
        .isEqualTo("FILES_RETURNED JOB {\"FILES\": 2, \"REASON\": \"ALL_REFUSED\"}");
    var shown = files(opened);
    assertThat(shown.getString("returned")).isEqualTo("ALL_REFUSED");
    assertThat(shown.getList("refused.id")).containsExactlyElementsOf(files);
    assertThat(page().getString("notAccepted.told")).isEqualTo("WAITING");
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(address);
          assertThat(email.text()).doesNotContain("virus", "password", "http");
        });
    var staffPage = page();
    assertThat(staffPage.getString("notAccepted.told")).isEqualTo("EMAILED");
    assertThat(staffPage.getList("notAccepted.reasons.why")).containsExactly("VIRUS", "PASSWORD");
    assertThat(staffPage.getList("notAccepted.reasons.count")).containsExactly(1, 1);
    assertThat(staffPage.getString("status")).isEqualTo("OPENED");
    assertThat(staffPage.getMap("checked")).isNull();
    assertThat(staffPage.getMap("deleted")).isNull();
    // A.5: what Staff read in the History, by number and reason.
    assertThat(staffPage.getInt(RETURNED + ".files")).isEqualTo(2);
    assertThat(staffPage.getString(RETURNED + ".returned")).isEqualTo("ALL_REFUSED");
    var ofRefused = "history.findAll { it.event == 'FILES_REFUSED' }";
    assertThat(staffPage.getList(ofRefused + ".refused"))
        .containsExactlyInAnyOrder("VIRUS", "PASSWORD");
    assertThat(staffPage.getList(ofRefused + ".files")).containsExactly(1, 1);

    // Another one goes on as the first time.
    var next = upload(store, opened, "b.pdf", files.get(1));
    leaveOut(files.get(0)).then().statusCode(200);
    send(opened, next).then().statusCode(200);
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(page().getMap("notAccepted")).isNull();
  }

  /** The number is that of all files of this sending, also after one of them was left out. */
  @Test
  void theNumberOfThoseThatWereNotAcceptedStaysAsItWas() {
    var files = sent("a.pdf", NAME);
    refuse(files.get(0), RefusedWhy.VIRUS);
    leaveOut(files.get(0)).then().statusCode(200);
    refuse(files.get(1));
    deliveries.runDue();
    assertThat(history())
        .last()
        .isEqualTo("FILES_RETURNED JOB {\"FILES\": 2, \"REASON\": \"ALL_REFUSED\"}");
    for (var isLater : List.of(false, true)) {
      if (isLater) {
        // Whatever becomes of the draft changes nothing about it.
        var next = upload(store, opened, "b.pdf", files.get(1));
        leaveOut(files.get(0)).then().statusCode(200);
        refuse(next, RefusedWhy.DAMAGED);
      }
      var shown = page();
      assertThat(shown.getList("notAccepted.reasons.why")).containsExactly("VIRUS", "PASSWORD");
      assertThat(shown.getList("notAccepted.reasons.count")).containsExactly(1, 1);
    }
  }

  // MANY

  /** Six times the same, without any time between them. */
  private Response anotherRound(String[] bad, String... good) {
    var next = upload(store, opened, NAME, bad[0]);
    bad[0] = next;
    var all = new ArrayList<>(List.of(good));
    all.add(next);
    return send(opened, all.toArray(String[]::new));
  }

  /** The page always says it. Only so many emails leave in the name of the practice. */
  @Test
  void atMostFiveEmailsADayAskSomething() {
    set(Setting.QUESTION_EMAIL, 0);
    var good = upload("a.pdf");
    var bad = new String[1];
    var start = clock.instant();
    for (var round = 1; round <= 6; round++) {
      anotherRound(bad, good).then().statusCode(200);
      refuse(bad[0]);
      deliveries.runDue();
      assertThat(waiting()).hasSize(round > 5 ? 0 : 1);
      emails.sendDue();
      // Those of the rounds before say nothing about this one.
      assertThat(page().getString("checked.told")).isEqualTo(round > 5 ? "NOT_TOLD" : "EMAILED");
      takeBack().then().statusCode(200);
      clock.forward(SECOND);
    }
    assertThat(SentEmails.all()).hasSize(5);
    // Each kind has its own number, and each day begins again.
    clock.stopAt(start.plus(Duration.ofHours(23)));
    comeBack();
    anotherRound(bad, good).then().statusCode(200);
    clock.stopAt(start.plus(Duration.ofDays(1)).plus(SECOND));
    refuse(bad[0]);
    SentEmails.clear();
    deliveries.runDue();
    // The first thing that is due is that the check of the other one takes long.
    deliveries.runDue();
    assertThat(waiting()).contains("FILES_NEED_ANSWER");
  }

  @Test
  void atMostFiveEmailsADaySayWhatBecameOfTheFiles() {
    var bad = new String[1];
    for (var round = 1; round <= 6; round++) {
      anotherRound(bad).then().statusCode(200);
      refuse(bad[0]);
      deliveries.runDue();
      assertThat(delivery()).isEqualTo("DRAFT ALL_REFUSED");
      emails.sendDue();
      assertThat(page().getString("notAccepted.told"))
          .isEqualTo(round > 5 ? "NOT_TOLD" : "EMAILED");
      clock.forward(SECOND);
    }
    assertThat(SentEmails.all()).hasSize(5);
    // One that asks something is of another kind.
    set(Setting.QUESTION_EMAIL, 0);
    var good = upload("a.pdf");
    anotherRound(bad, good).then().statusCode(200);
    refuse(bad[0]);
    deliveries.runDue();
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
  }

  @Test
  void aRequestIsSentTwentyTimesADayAtMost() {
    var good = upload("a.pdf");
    var bad = new String[1];
    var first = clock.instant();
    for (var round = 1; round <= 20; round++) {
      anotherRound(bad, good).then().statusCode(200);
      refuse(bad[0]);
      takeBack().then().statusCode(200);
      clock.forward(SECOND);
    }
    var refused = anotherRound(bad, good);
    refused.then().statusCode(429).body("code", equalTo("upload-limit"));
    var next = first.plus(Duration.ofDays(1));
    assertThat(Instant.parse(refused.jsonPath().getString("nextAt"))).isEqualTo(next);
    assertThat(status()).isEqualTo("OPENED");
    assertThat(history()).filteredOn(line -> line.startsWith("RECORDS_SENT")).hasSize(20);
    clock.stopAt(next.minus(SECOND));
    comeBack();
    send(opened, good, bad[0]).then().statusCode(429);
    clock.stopAt(next);
    send(opened, good, bad[0]).then().statusCode(200);
  }

  // NO_ANSWER

  static Stream<Arguments> stops() {
    return Stream.of(
        Arguments.of("NOTHING", 0),
        Arguments.of("HOLD", 10),
        Arguments.of("SUSPENSION", 10),
        // The hold begins 5 hours after the suspension and ends 5 hours after it.
        Arguments.of("BOTH", 15));
  }

  @ParameterizedTest
  @MethodSource("stops")
  void withoutAnAnswerEverythingIsDeletedAfterThreeDaysInWhichSomebodyCouldAnswer(
      String stop, int hours) {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    refuse(files.get(1));
    var asked = clock.instant();
    pause(stop);
    deliveries.runDue();
    var end = asked.plus(TO_ANSWER).plus(Duration.ofHours(hours));

    runAt(end.minus(SECOND));
    // The net of the files is behind this time.
    removals.runDue();
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(kept()).containsExactly("CLEARED");
    runAt(end);
    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
    assertThat(kept()).isEmpty();
    assertThat(waiting()).containsExactly("FILES_DELETED");
    assertThat(history())
        .last()
        .isEqualTo("FILES_RETURNED JOB {\"FILES\": 1, \"REASON\": \"NO_ANSWER\"}");
    removals.runDue();
    assertThat(store.countFiles()).isZero();
    comeBack();
    var shown = files(opened);
    assertThat(shown.getString("returned")).isEqualTo("NO_ANSWER");
    assertThat(shown.getList("files")).isEmpty();
    assertThat(shown.getList("refused.id")).containsExactly(files.get(1));
    // Only when none was accepted, the page says that. Here it says that they were deleted.
    var staffPage = page();
    assertThat(staffPage.getMap("notAccepted")).isNull();
    assertThat(staffPage.getString("deleted.why")).isEqualTo("NO_ANSWER");
    assertThat(staffPage.getString("deleted.told")).isEqualTo("EMAILED");
    assertThat(staffPage.getInt(RETURNED + ".files")).isEqualTo(1);
    assertThat(staffPage.getString(RETURNED + ".returned")).isEqualTo("NO_ANSWER");
  }

  private void pause(String stop) {
    clock.forward(Duration.ofHours(1));
    if (stop.equals("SUSPENSION") || stop.equals("BOTH")) {
      suspend();
    }
    clock.forward(Duration.ofHours(stop.equals("BOTH") ? 5 : 0));
    if (stop.equals("HOLD") || stop.equals("BOTH")) {
      practices.proposeAddress(practice, CLINIC.entry(), "new@middle.example");
    }
    clock.forward(Duration.ofHours(stop.equals("BOTH") ? 5 : 10));
    if (stop.equals("SUSPENSION") || stop.equals("BOTH")) {
      endSuspension();
    }
    clock.forward(Duration.ofHours(stop.equals("BOTH") ? 5 : 0));
    if (stop.equals("HOLD") || stop.equals("BOTH")) {
      practices.takeBackAddress(CLINIC.entry());
    }
  }

  /** Story 4.5: a question that only a person can answer is the same as a refusal here. */
  @ParameterizedTest
  @MethodSource("stops")
  void withoutAnAnswerAboutWhoseFileItIsEverythingIsDeletedToo(String stop, int hours) {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    ask(files.get(1));
    var asked = clock.instant();
    assertThat(Instant.parse(files(opened).getString("answerBy"))).isEqualTo(asked.plus(TO_ANSWER));
    pause(stop);
    var end = asked.plus(TO_ANSWER).plus(Duration.ofHours(hours));
    runAt(end.minus(SECOND));
    removals.runDue();
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(kept()).containsExactlyInAnyOrder("CLEARED", "NEEDS_CONFIRMATION");
    runAt(end);
    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
    assertThat(kept()).isEmpty();
    assertThat(waiting()).containsExactly("FILES_DELETED");
    assertThat(history())
        .last()
        .isEqualTo("FILES_RETURNED JOB {\"FILES\": 2, \"REASON\": \"NO_ANSWER\"}");
    removals.runDue();
    assertThat(store.countFiles()).isZero();
  }

  /** Its check has ended, so nobody hears that a check takes long while everybody waits. */
  @Test
  void aQuestionIsNoCheckThatTakesLong() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    ask(files.get(1));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    emails.sendDue();
    clock.forward(Duration.ofHours(4));
    deliveries.runDue();
    assertThat(waiting()).isEmpty();
    assertThat(history()).noneMatch(line -> line.startsWith("CHECK_DELAYED"));
    // Nor does the longest time of a check end it.
    set(Setting.LONGEST_CHECK, 2);
    clock.forward(Duration.ofDays(2));
    deliveries.runDue();
    assertThat(delivery()).isEqualTo("SENT");
    clock.forward(TO_ANSWER);
    deliveries.runDue();
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
  }

  /** Nobody looks at it every few seconds as long as only a person can go on with it. */
  @Test
  void aQuestionThatWaitsIsNotDue() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    ask(files.get(1));
    clock.forward(TO_EMAIL);
    assertThat(due()).isEqualTo("1");
    deliveries.runDue();
    clock.forward(Duration.ofHours(50));
    assertThat(due()).isEqualTo("0");
    clock.forward(TO_ANSWER.minus(Duration.ofHours(50)));
    assertThat(due()).isEqualTo("1");
  }

  /** An answer about one file gives the other one its whole time again. */
  @Test
  void anAnswerMovesWhenTheOtherQuestionIsDue() {
    var files = sent("a.pdf", NAME);
    ask(files.get(0));
    ask(files.get(1));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    emails.sendDue();
    clock.forward(Duration.ofHours(60));
    requests.enter(opened);
    opened
        .post("/files/" + files.get(1) + "/confirm", Map.of("theirs", true, "name", "Rita"))
        .then()
        .statusCode(200);
    clock.forward(Duration.ofHours(12));
    // This look also moves when its files go.
    deliveries.runDue();
    assertThat(due()).isEqualTo("0");
    clock.forward(Duration.ofHours(60));
    assertThat(due()).isEqualTo("1");
  }

  /** How many the job finds. A check takes long after 4 hours, and ends after 2 days. */
  private String due() {
    return helper
        .asAdministrator(
            """
            SELECT count(*) FROM transfers.find_due_deliveries('%1$s', '%1$s'::timestamptz - interval '2 days',
              '%1$s'::timestamptz - interval '4 hours', '%1$s'::timestamptz - interval '5 minutes',
              '%1$s'::timestamptz - interval '72 hours', NULL)\
            """
                .formatted(clock.instant()))
        .getFirst();
  }

  /** One email asks about both, and everything must be answered. */
  @Test
  void aQuestionAndARefusalAreAskedAboutTogether() {
    var files = sent("a.pdf", NAME, "c.pdf");
    pass(files.get(0));
    refuse(files.get(1));
    clock.forward(TO_EMAIL.minus(SECOND));
    ask(files.get(2));
    assertThat(page().getInt("checked.questions")).isEqualTo(2);
    clock.forward(SECOND);
    deliveries.runDue();
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    leaveOut(files.get(1)).then().statusCode(200);
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
    assertThat(page().getInt("checked.questions")).isEqualTo(1);
    opened
        .post("/files/" + files.get(2) + "/confirm", Map.of("theirs", true, "name", "Rita"))
        .then()
        .statusCode(200)
        .body("answerBy", nullValue());
    assertThat(waiting()).isEmpty();
    assertThat(page().getInt("checked.questions")).isZero();
  }

  /** D-105: the rule of the store deletes what is 14 days old, so this is a day before it. */
  @Test
  void aPauseThatNeverEndsKeepsNoFileLongerThanThirteenDays() {
    var files = sent("a.pdf", NAME);
    var oldest = clock.instant();
    pass(files.get(0));
    clock.forward(Duration.ofDays(6));
    refuse(files.get(1));
    suspend();
    runAt(oldest.plus(IncomingFiles.LONGEST_KEPT).minus(SECOND));
    removals.runDue();
    assertThat(kept()).containsExactly("CLEARED");
    runAt(oldest.plus(IncomingFiles.LONGEST_KEPT));
    assertThat(kept()).isEmpty();
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
    // Nothing leaves while the practice is suspended.
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  /** Two rows of the release and the store can't drift apart without somebody seeing it. */
  @Test
  void theRuleOfTheStoreIsLaterThanTheLongestTimeOfAnyFile() throws Exception {
    var template = Files.readString(Path.of("../infra/records.yaml"));
    var days = Pattern.compile("ExpirationInDays: (\\d+)").matcher(template);
    var shortest =
        days.results()
            .mapToInt(found -> Integer.parseInt(found.group(1)))
            .filter(found -> found > 1)
            .min()
            .orElseThrow();
    assertThat(IncomingFiles.LONGEST_KEPT.plusDays(1))
        .isLessThanOrEqualTo(Duration.ofDays(shortest));
    // Whatever the Super Admin chooses, without a pause it ends before that.
    assertThat(
            Duration.ofHours(Setting.UNSENT_UPLOAD.highest())
                .plusDays(Setting.LONGEST_CHECK.highest())
                .plusHours(Setting.QUESTION_UNANSWERED.highest()))
        .isLessThanOrEqualTo(IncomingFiles.LONGEST_KEPT);
  }

  /** The values in one line contradict each other for no choice, so nothing warns about them. */
  @Test
  void theTimesOfTheCheckComeAfterEachOtherWhateverIsChosen() {
    var shortest = Duration.ofDays(Setting.LONGEST_CHECK.lowest());
    assertThat(Duration.ofHours(Setting.CHECK_DELAY_TOLD.highest())).isLessThan(shortest);
    assertThat(
            Duration.ofMinutes(
                (long) Setting.SCAN_LATE.highest() * (Setting.SCAN_TRIES.highest() + 1)))
        .isLessThan(shortest);
    assertThat(Duration.ofMinutes(Setting.QUESTION_EMAIL.highest()))
        .isLessThan(Duration.ofHours(Setting.QUESTION_UNANSWERED.lowest()));
  }

  // NOT_CHECKED

  /** Nobody waits for a person here, so no pause makes it longer. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCheckThatNeverEndsGivesTheRequestBackAfterSevenDays(boolean isPaused) {
    var files = sent("a.pdf", "b.pdf");
    var start = clock.instant();
    pass(files.get(0));
    if (isPaused) {
      suspend();
    }
    runAt(start.plus(TO_CHECK).minus(SECOND));
    removals.runDue();
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(kept()).hasSize(2);
    runAt(start.plus(TO_CHECK));
    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT NOT_CHECKED");
    assertThat(kept()).isEmpty();
    assertThat(waiting()).containsExactly("FILES_DELETED");
    assertThat(history())
        .last()
        .isEqualTo("FILES_RETURNED JOB {\"FILES\": 2, \"REASON\": \"NOT_CHECKED\"}");
    if (isPaused) {
      endSuspension();
    }
    comeBack();
    assertThat(files(opened).getString("returned")).isEqualTo("NOT_CHECKED");
  }

  /**
   * K11: until something takes it further, what passed everything stays as long as a file can. The
   * time of the checks is about checks that go on, and here none does.
   */
  @Test
  void whatPassedEverythingStaysAsLongAsAFileCan() {
    var files = sent("a.pdf");
    var start = clock.instant();
    pass(files.getFirst());
    runAt(start.plus(TO_CHECK));
    removals.runDue();
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(history()).noneMatch(line -> line.startsWith("CHECK_DELAYED"));
    runAt(start.plus(IncomingFiles.LONGEST_KEPT).minus(SECOND));
    removals.runDue();
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(kept()).containsExactly("CLEARED");
    runAt(start.plus(IncomingFiles.LONGEST_KEPT));
    assertThat(delivery()).isEqualTo("DRAFT NOT_CHECKED");
  }

  /** The answer comes after the time of the checks, and all others have passed by then. */
  @Test
  void anAnswerAfterTheTimeOfTheChecksKeepsTheOthers() {
    var files = sent("a.pdf", NAME);
    var start = clock.instant();
    pass(files.get(0));
    clock.forward(Duration.ofDays(6));
    comeBack();
    refuse(files.get(1));
    clock.forward(Duration.ofDays(2));
    deliveries.runDue();
    comeBack();
    leaveOut(files.get(1)).then().statusCode(200).body("sent.kind", equalTo("FULL"));
    deliveries.runDue();
    removals.runDue();
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(kept()).containsExactly("CLEARED");
    assertThat(history()).last().isEqualTo("FILES_LEFT_OUT VISITOR {\"FILES\": 1}");
    runAt(start.plus(IncomingFiles.LONGEST_KEPT).minus(SECOND));
    assertThat(delivery()).isEqualTo("SENT");
  }

  /**
   * A.1: one that was taken back and sent again keeps the time of its oldest file, although its own
   * checks could take longer.
   */
  @Test
  void sendingAgainMakesNoFileOlderThanThirteenDays() {
    var files = sent("a.pdf", NAME, "c.pdf");
    var oldest =
        Instant.parse(one("SELECT to_json(min(started_at)) #>> '{}' FROM core.incoming_file"));
    pass(files.get(0));
    pass(files.get(2));
    clock.stopAt(oldest.plus(Duration.ofDays(6)));
    refuse(files.get(1));
    clock.stopAt(oldest.plus(Duration.ofDays(9)).minus(Duration.ofHours(2)));
    comeBack();
    takeBack().then().statusCode(200).body("open", equalTo(true));
    var next = upload(store, opened, "b.pdf", files.get(1));
    clock.stopAt(oldest.plus(Duration.ofDays(9)));
    comeBack();
    send(opened, files.get(0), files.get(2), next).then().statusCode(200);
    var end = oldest.plus(IncomingFiles.LONGEST_KEPT);
    runAt(end.minus(SECOND));
    removals.runDue();
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(kept()).hasSize(3);
    runAt(end);
    assertThat(delivery()).isEqualTo("DRAFT NOT_CHECKED");
    assertThat(kept()).isEmpty();
  }

  /**
   * The oldest file ends everything before the time of the checks and that of the answer. A check
   * still goes on, so nobody reads that only the answer was missing.
   */
  @Test
  void theOldestFileEndsAQuestionAndACheckAsNotChecked() {
    var files = sent("a.pdf", NAME, "c.pdf");
    var oldest =
        Instant.parse(one("SELECT to_json(min(started_at)) #>> '{}' FROM core.incoming_file"));
    pass(files.get(0));
    pass(files.get(2));
    clock.stopAt(oldest.plus(Duration.ofDays(6)));
    refuse(files.get(1));
    clock.stopAt(oldest.plus(Duration.ofDays(9)).minus(Duration.ofHours(2)));
    comeBack();
    takeBack().then().statusCode(200).body("open", equalTo(true));
    var silent = upload(store, opened, "b.pdf", files.get(1));
    clock.forward(Duration.ofMillis(1));
    var refused = upload("d.pdf");
    clock.stopAt(oldest.plus(Duration.ofDays(9)));
    comeBack();
    send(opened, files.get(0), files.get(2), silent, refused).then().statusCode(200);
    clock.stopAt(oldest.plus(Duration.ofDays(11)));
    refuse(refused);
    comeBack();
    var end = oldest.plus(IncomingFiles.LONGEST_KEPT);
    assertThat(Instant.parse(files(opened).getString("answerBy"))).isEqualTo(end);
    runAt(end.minus(SECOND));
    assertThat(delivery()).isEqualTo("SENT");
    runAt(end);
    assertThat(delivery()).isEqualTo("DRAFT NOT_CHECKED");
  }

  /** A.1: the page says the real end of a draft, and not always the hours of the setting. */
  @Test
  void aDraftThatIsTakenBackLateEndsWithItsOldestFile() {
    var files = sent("a.pdf", NAME);
    var oldest =
        Instant.parse(one("SELECT to_json(min(started_at)) #>> '{}' FROM core.incoming_file"));
    pass(files.get(0));
    clock.stopAt(oldest.plus(Duration.ofDays(6)));
    refuse(files.get(1));
    suspend();
    clock.stopAt(oldest.plus(Duration.ofDays(12)).plus(Duration.ofHours(12)));
    endSuspension();
    comeBack();
    assertThat(files(opened).getString("keptUntil")).isNull();
    var end = oldest.plus(IncomingFiles.LONGEST_KEPT);
    var back = takeBack().then().statusCode(200).extract().jsonPath();
    assertThat(Instant.parse(back.getString("keptUntil"))).isEqualTo(end);
    clock.stopAt(end.minus(SECOND));
    removals.runDue();
    assertThat(kept()).containsExactly("CLEARED");
    clock.stopAt(end);
    removals.runDue();
    assertThat(kept()).isEmpty();
  }

  /** The time of a new draft is that of its first file. */
  @Test
  void aDraftSaysUntilWhenItsFirstFileIsKept() {
    assertThat(files(opened).getString("keptUntil")).isNull();
    upload("a.pdf");
    var first = clock.instant();
    clock.forward(Duration.ofMinutes(30));
    upload("b.pdf");
    assertThat(Instant.parse(files(opened).getString("keptUntil")))
        .isEqualTo(first.plus(Duration.ofHours(24)));
  }

  /** A.2: the checks go on, and the time for the answer is over first. */
  @Test
  void theAnswerIsMissingWhileAnotherCheckGoesOn() {
    var files = sent("a.pdf", NAME);
    refuse(files.get(1));
    var asked = clock.instant();
    runAt(asked.plus(TO_ANSWER).minus(SECOND));
    assertThat(delivery()).isEqualTo("SENT");
    runAt(asked.plus(TO_ANSWER));
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
  }

  /** A.2: and here the time of the checks, so the page never promises more. */
  @Test
  void aCheckThatNeverEndsAlsoEndsTheTimeForTheAnswer() {
    var files = sent("a.pdf", NAME);
    var start = clock.instant();
    clock.forward(Duration.ofDays(5));
    comeBack();
    refuse(files.get(1));
    assertThat(Instant.parse(files(opened).getString("answerBy"))).isEqualTo(start.plus(TO_CHECK));
    runAt(start.plus(TO_CHECK).minus(SECOND));
    assertThat(delivery()).isEqualTo("SENT");
    runAt(start.plus(TO_CHECK));
    assertThat(delivery()).isEqualTo("DRAFT NOT_CHECKED");
    assertThat(history()).last().asString().contains("\"FILES\": 1");
  }

  // The settings

  private void set(Setting setting, int value) {
    helper.asAdministrator(
        "INSERT INTO core.setting VALUES ('%s', %d)".formatted(setting.key(), value));
  }

  /** A.4: each time is the one that the Super Admin chose. */
  @Test
  void theTimeUntilADelayIsToldIsASetting() {
    set(Setting.CHECK_DELAY_TOLD, 2);
    sent("a.pdf");
    var start = clock.instant();
    runAt(start.plus(Duration.ofHours(2)).minus(SECOND));
    assertThat(waiting()).isEmpty();
    runAt(start.plus(Duration.ofHours(2)));
    assertThat(waiting()).containsExactly("CHECK_DELAYED", "CHECK_DELAYED_FOR_PRACTICE");
  }

  @Test
  void theLongestTimeOfTheChecksIsASetting() {
    set(Setting.LONGEST_CHECK, 3);
    sent("a.pdf");
    var start = clock.instant();
    runAt(start.plus(Duration.ofDays(3)).minus(SECOND));
    assertThat(delivery()).isEqualTo("SENT");
    runAt(start.plus(Duration.ofDays(3)));
    assertThat(delivery()).isEqualTo("DRAFT NOT_CHECKED");
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 20})
  void theTimeUntilTheQuestionLeavesByEmailIsASetting(int minutes) {
    set(Setting.QUESTION_EMAIL, minutes);
    refuse(sent("a.pdf", NAME).get(1));
    var asked = clock.instant();
    if (minutes > 0) {
      runAt(asked.plus(Duration.ofMinutes(minutes)).minus(SECOND));
      assertThat(waiting()).isEmpty();
    }
    runAt(asked.plus(Duration.ofMinutes(minutes)));
    assertThat(waiting()).containsExactly("FILES_NEED_ANSWER");
  }

  @Test
  void theTimeForTheAnswerIsASetting() {
    set(Setting.QUESTION_UNANSWERED, 30);
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    refuse(files.get(1));
    var end = clock.instant().plus(Duration.ofHours(30));
    assertThat(Instant.parse(files(opened).getString("answerBy"))).isEqualTo(end);
    runAt(end.minus(SECOND));
    assertThat(delivery()).isEqualTo("SENT");
    runAt(end);
    assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
  }

  // The net under this work

  private void fail(String table, String change) {
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE %s ON %s
          FOR EACH ROW EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(change, table));
  }

  private void failNoMore() {
    helper.asAdministrator("DROP FUNCTION transfers.invented_failure CASCADE");
  }

  /** The server was off for days, and the net is the first that runs. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theNetTakesNothingBeforeThisWorkHasLooked(boolean isAsked) {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    if (isAsked) {
      refuse(files.get(1));
    }
    deliveries.runDue();
    clock.forward(Duration.ofDays(8));
    removals.runDue();
    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT " + (isAsked ? "NO_ANSWER" : "NOT_CHECKED"));
    assertThat(history())
        .last()
        .isEqualTo(
            "FILES_RETURNED JOB {\"FILES\": %s, \"REASON\": \"%s\"}"
                .formatted(isAsked ? 1 : 2, isAsked ? "NO_ANSWER" : "NOT_CHECKED"));
    assertThat(page().getMap("notAccepted")).isNull();
    assertThat(store.countFiles()).isZero();
  }

  /** The practice was suspended meanwhile, so the answer is still allowed after the old end. */
  @Test
  void theNetSeesThatTheTimeForTheAnswerStoodStill() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    refuse(files.get(1));
    var asked = clock.instant();
    deliveries.runDue();
    clock.forward(Duration.ofHours(1));
    suspend();
    clock.stopAt(asked.plus(TO_ANSWER).plus(Duration.ofDays(2)));
    removals.runDue();
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(kept()).containsExactly("CLEARED");
  }

  /** This work fails for days. The net keeps its promise, and nobody reads that none was good. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatTheNetRemovedIsNeverCalledNotAccepted(boolean isAsked) {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    if (isAsked) {
      refuse(files.get(1));
    }
    deliveries.runDue();
    fail("transfers.request", "UPDATE");
    clock.forward(Duration.ofDays(8));
    removals.runDue();
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(store.countFiles()).isZero();
    failNoMore();
    // One run is enough, whatever the time is.
    deliveries.runDue();
    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT " + (isAsked ? "NO_ANSWER" : "NOT_CHECKED"));
    assertThat(history())
        .last()
        .isEqualTo(
            "FILES_RETURNED JOB {\"FILES\": %s, \"REASON\": \"%s\"}"
                .formatted(isAsked ? 1 : 2, isAsked ? "NO_ANSWER" : "NOT_CHECKED"));
    assertThat(waiting()).contains("FILES_DELETED").doesNotContain("FILES_NOT_ACCEPTED");
    var shown = page();
    assertThat(shown.getMap("notAccepted")).isNull();
    assertThat(shown.getString("deleted.why")).isEqualTo(isAsked ? "NO_ANSWER" : "NOT_CHECKED");
  }

  /** One that fails each time is named once an hour, and never what is in it. */
  @Test
  void oneThatFailsEachTimeIsNamedOnceAnHour() {
    var lines = new ArrayList<String>();
    var listener =
        new Handler() {
          @Override
          public void publish(LogRecord line) {
            synchronized (lines) {
              lines.add(new SimpleFormatter().formatMessage(line));
            }
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    refuse(sent(NAME).getFirst());
    var id = one("SELECT id FROM transfers.delivery");
    var start = clock.instant();
    fail("transfers.request", "UPDATE");
    Logger.getLogger("").addHandler(listener);
    try {
      for (var minutes : List.of(0, 1, 30, 59)) {
        runAt(start.plus(Duration.ofMinutes(minutes)));
      }
      assertThat(lines)
          .filteredOn(line -> line.contains(id))
          .singleElement()
          .asString()
          .contains("couldn't be looked at")
          .doesNotContain("invented record");
      runAt(start.plus(Duration.ofHours(1)));
      assertThat(lines).filteredOn(line -> line.contains(id)).hasSize(2);
    } finally {
      Logger.getLogger("").removeHandler(listener);
    }
    failNoMore();
    deliveries.runDue();
    assertThat(delivery()).isEqualTo("DRAFT ALL_REFUSED");
  }

  /**
   * D.2: a scanner that says nothing, with everything that runs by itself, from Send to the end.
   */
  @Test
  void aSilentScannerFromTheFirstMinuteToTheLastDay() {
    sent("a.pdf");
    var start = clock.instant();
    for (var hours = 1; hours <= 7 * 24; hours++) {
      clock.stopAt(start.plus(Duration.ofHours(hours)));
      scans.runDue();
      work.runDue();
      deliveries.runDue();
      removals.runDue();
      emails.sendDue();
      if (hours < 7 * 24) {
        assertThat(status()).isEqualTo("BEING_CHECKED");
      }
    }
    assertThat(scanner.asked()).hasSizeBetween(1, 5);
    assertThat(count("core.email WHERE template = 'SCANS_LATE'")).isBetween("1", "7");
    for (var template : List.of("CHECK_DELAYED", "CHECK_DELAYED_FOR_PRACTICE", "FILES_DELETED")) {
      assertThat(count("core.email WHERE template = '%s'".formatted(template))).isEqualTo("1");
    }
    assertThat(history()).filteredOn(line -> line.startsWith("FILES_RETURNED")).hasSize(1);
    assertThat(status()).isEqualTo("OPENED");
    assertThat(delivery()).isEqualTo("DRAFT NOT_CHECKED");
    assertThat(store.countFiles()).isZero();
  }

  // LATE_SCAN

  @Test
  void bothPracticesHearOnceThatTheCheckTakesLong() {
    sent("a.pdf", "b.pdf");
    var start = clock.instant();
    runAt(start.plus(Duration.ofHours(4)).minus(SECOND));
    assertThat(waiting()).isEmpty();
    runAt(start.plus(Duration.ofHours(4)));
    assertThat(waiting()).containsExactly("CHECK_DELAYED", "CHECK_DELAYED_FOR_PRACTICE");
    assertThat(history()).last().isEqualTo("CHECK_DELAYED JOB {}");
    emails.sendDue();
    assertThat(SentEmails.all())
        .extracting(email -> email.to())
        .containsExactlyInAnyOrder(
            address,
            one(
                "SELECT address FROM core.reply_inbox WHERE practice_id = '%s' AND state = 'CONFIRMED'"
                    .formatted(practice.id())));
    clock.forward(Duration.ofHours(20));
    deliveries.runDue();
    assertThat(waiting()).isEmpty();
    assertThat(history()).filteredOn(line -> line.startsWith("CHECK_DELAYED")).hasSize(1);
  }

  /** Then there is something to do, so only the practice hears of the delay. */
  @Test
  void theSenderNeverReadsThatThereIsNothingToDoBesideAQuestion() {
    var files = sent("a.pdf", NAME);
    refuse(files.get(1));
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    emails.sendDue();
    clock.forward(Duration.ofHours(4));
    deliveries.runDue();
    deliveries.runDue();
    assertThat(waiting()).containsExactly("CHECK_DELAYED_FOR_PRACTICE");
    assertThat(history()).filteredOn(line -> line.startsWith("CHECK_DELAYED")).hasSize(1);
  }

  /** The question came between this email and the moment when it leaves. */
  @Test
  void theEmailThatThereIsNothingToDoNeverLeavesDuringAQuestion() {
    var files = sent("a.pdf", NAME);
    clock.forward(Duration.ofHours(4));
    deliveries.runDue();
    refuse(files.get(1));
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isNotEqualTo(address));
    assertThat(waiting()).isEmpty();
  }

  @Test
  void nobodyHearsOfADelayThatIsOver() {
    var files = sent("a.pdf");
    clock.forward(Duration.ofHours(4));
    deliveries.runDue();
    assertThat(waiting()).hasSize(2);
    pass(files.getFirst());
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(waiting()).isEmpty();
  }

  // VIRUS_LATER

  @Test
  void aVirusThatIsFoundAfterAPassStillRefusesTheFile() {
    var files = sent("a.pdf", "b.pdf");
    pass(files.get(0));
    pass(files.get(1));
    say(files.get(1), "THREATS_FOUND");
    scans.runDue();
    assertThat(files(opened).getList("refused.why")).containsExactly("VIRUS");
    takeBack().then().statusCode(200).body("open", equalTo(true));
  }

  /** What is said about a file of before counts for nothing, whatever took its place. */
  @ParameterizedTest
  @ValueSource(strings = {"THREATS_FOUND", "NO_THREATS_FOUND"})
  void aLateResultOfAnEarlierTimeChangesNothing(String result) {
    var before = sent("a.pdf").getFirst();
    say(before, result);
    clock.forward(TO_CHECK);
    deliveries.runDue();
    assertThat(delivery()).isEqualTo("DRAFT NOT_CHECKED");
    comeBack();
    var next = sent("b.pdf").getFirst();
    var history = history();
    scans.runDue();
    work.runDue();
    deliveries.runDue();
    assertThat(scanner.left()).isZero();
    assertThat(kept()).containsExactly("SCANNING");
    var shown = files(opened);
    assertThat(shown.getList("files.id")).containsExactly(next);
    assertThat(shown.getList("refused")).isEmpty();
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(history()).isEqualTo(history);
  }

  // At the same moment

  private String holding(String file) {
    return "SELECT 1 FROM core.incoming_file WHERE id = '%s' FOR UPDATE".formatted(file);
  }

  /** The last result and the end of the time: whichever is first, nothing is left half done. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theLastResultAtTheEndOfTheTime(boolean isResultFirst) throws Exception {
    var file = sent("a.pdf").getFirst();
    clock.forward(TO_CHECK);
    say(file, "THREATS_FOUND");
    Callable<Response> result =
        () -> {
          scans.runDue();
          return null;
        };
    Callable<Response> end =
        () -> {
          deliveries.runDue();
          return null;
        };
    for (var one :
        helper.whileAllWait(
            holding(file), isResultFirst ? List.of(result, end) : List.of(end, result), () -> {})) {
      one.get();
    }
    assertThat(status()).isEqualTo("OPENED");
    assertThat(kept()).isEmpty();
    assertThat(delivery()).isEqualTo("DRAFT " + (isResultFirst ? "ALL_REFUSED" : "NOT_CHECKED"));
    assertThat(count("core.refused_file")).isEqualTo(isResultFirst ? "1" : "0");
    assertThat(waiting()).containsExactly(isResultFirst ? "FILES_NOT_ACCEPTED" : "FILES_DELETED");
  }

  /** A refusal and "take back" or "Cancel sending": the draft has it in both orders. */
  @ParameterizedTest
  @CsvSource({"true, false", "false, false", "true, true", "false, true"})
  void aRefusalAtTheMomentOfTakingBack(boolean isRefusalFirst, boolean isCancel) throws Exception {
    var files = sent("a.pdf", NAME, "c.pdf");
    refuse(files.get(1));
    say(files.get(2), "THREATS_FOUND");
    Callable<Response> refusal =
        () -> {
          scans.runDue();
          return null;
        };
    var sentAt = Map.of("sentAt", files(opened).getString("sent.at"));
    Callable<Response> back = () -> isCancel ? opened.post("/files/cancel", sentAt) : takeBack();
    for (var one :
        helper.whileAllWait(
            holding(files.get(2)),
            isRefusalFirst ? List.of(refusal, back) : List.of(back, refusal),
            () -> {})) {
      one.get();
    }
    assertThat(delivery()).isEqualTo("DRAFT " + (isCancel ? "CANCELLED" : "REPLACING"));
    assertThat(files(opened).getList("refused.id")).containsExactly(files.get(1), files.get(2));
    // The History has what was refused while it was sent, and nothing about a draft.
    assertThat(history())
        .filteredOn(line -> line.startsWith("FILES_REFUSED"))
        .hasSize(isRefusalFirst ? 2 : 1);
    send(opened, files.get(0)).then().statusCode(409).body("code", equalTo("files-refused"));
  }

  /** Two windows, one answer each: the one that comes second sees how it is then. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void takingBackWhileSomebodySendsTheOthers(boolean isBackFirst) throws Exception {
    var files = sent("a.pdf", NAME);
    refuse(files.get(1));
    Callable<Response> back = this::takeBack;
    Callable<Response> others = () -> leaveOut(files.get(1));
    for (var one :
        helper.whileAllWait(
            holding(files.get(0)),
            isBackFirst ? List.of(back, others) : List.of(others, back),
            () -> {})) {
      one.get().then().statusCode(200);
    }
    assertThat(delivery()).isEqualTo(isBackFirst ? "DRAFT REPLACING" : "SENT");
    assertThat(status()).isEqualTo(isBackFirst ? "OPENED" : "BEING_CHECKED");
    assertThat(files(opened).getList("refused.leftOut")).containsExactly(true);
  }

  /** Whoever takes it back while a colleague already sends it again gets what was sent. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void takingBackAtTheMomentOfSendingAgain(boolean isBackFirst) throws Exception {
    var files = sent("a.pdf", NAME);
    refuse(files.get(1));
    takeBack().then().statusCode(200);
    leaveOut(files.get(1)).then().statusCode(200);
    Callable<Response> back = this::takeBack;
    Callable<Response> again = () -> send(opened, files.get(0));
    for (var one :
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            isBackFirst ? List.of(back, again) : List.of(again, back),
            () -> {})) {
      one.get().then().statusCode(200);
    }
    assertThat(delivery()).isEqualTo("SENT");
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** B.10: the end of the time and an answer: one of them counts, and nothing is half done. */
  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void anAnswerAtTheEndOfTheTime(boolean isJobFirst, boolean isTakenBack) throws Exception {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    refuse(files.get(1));
    clock.forward(TO_ANSWER);
    comeBack();
    Callable<Response> end =
        () -> {
          deliveries.runDue();
          return null;
        };
    Callable<Response> given = () -> isTakenBack ? takeBack() : leaveOut(files.get(1));
    var done =
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            isJobFirst ? List.of(end, given) : List.of(given, end),
            () -> {});
    done.get(isJobFirst ? 0 : 1).get();
    var answer = done.get(isJobFirst ? 1 : 0).get();
    if (isJobFirst) {
      assertThat(delivery()).isEqualTo("DRAFT NO_ANSWER");
      assertThat(kept()).isEmpty();
      if (isTakenBack) {
        answer.then().statusCode(200).body("returned", equalTo("NO_ANSWER"));
      } else {
        answer.then().statusCode(409).body("code", equalTo("last-file"));
      }
    } else {
      answer.then().statusCode(200);
      assertThat(delivery()).isEqualTo(isTakenBack ? "DRAFT REPLACING" : "SENT");
      assertThat(kept()).containsExactly("CLEARED");
    }
  }

  // The database itself

  /** A.3: what was sent stays, whoever asks. There is one way back, and it says why. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "DELETE FROM transfers.delivery",
        "UPDATE transfers.delivery SET sender_name = 'Somebody else'",
        "UPDATE transfers.delivery SET kind = 'SUMMARY'",
        "UPDATE transfers.delivery SET press = gen_random_uuid()",
        "UPDATE transfers.delivery SET sent_at = sent_at + interval '1 day'",
        "UPDATE transfers.delivery SET state = 'DRAFT', kind = NULL, sender_name = NULL,"
            + " press = NULL, sent_at = NULL"
      })
  void theDatabaseKeepsWhatWasSent(String change) {
    sent("a.pdf");
    assertThatThrownBy(() -> asTheServer(change))
        .hasStackTraceContaining("What was sent stays as it is");
    asTheServer("UPDATE transfers.delivery SET delay_told_at = sent_at");
    assertThat(delivery()).isEqualTo("SENT");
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

  // A crash after each step

  /** B.8: the second time, a good file is deleted with the others. */
  @ParameterizedTest
  @CsvSource({
    "transfers.delivery, UPDATE, false",
    "core.refused_file, UPDATE, false",
    "transfers.request, UPDATE, false",
    "core.history, INSERT, false",
    "core.email, INSERT, false",
    "transfers.delivery, UPDATE, true",
    "core.incoming_file, UPDATE, true",
    "core.refused_file, UPDATE, true",
    "transfers.request, UPDATE, true",
    "core.history, INSERT, true",
    "core.email, INSERT, true",
  })
  void aFaultLeavesNothingHalfDoneAndTheNextRunFindsIt(
      String table, String change, boolean hasGoodOne) {
    var files = sent("a.pdf", NAME);
    if (hasGoodOne) {
      pass(files.get(0));
    } else {
      refuse(files.get(0));
    }
    refuse(files.get(1));
    if (hasGoodOne) {
      clock.forward(TO_ANSWER);
    }
    var everything =
        """
        SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.delivery t
        UNION ALL SELECT t::text FROM core.incoming_file t
        UNION ALL SELECT t::text FROM core.refused_file t
        UNION ALL SELECT t::text FROM core.email t ORDER BY 1\
        """;
    var before = helper.asAdministrator(everything);
    fail(table, change);
    deliveries.runDue();
    assertThat(helper.asAdministrator(everything)).isEqualTo(before);
    failNoMore();
    deliveries.runDue();
    assertThat(delivery()).isEqualTo("DRAFT " + (hasGoodOne ? "NO_ANSWER" : "ALL_REFUSED"));
    assertThat(waiting()).containsExactly(hasGoodOne ? "FILES_DELETED" : "FILES_NOT_ACCEPTED");
  }

  /** One that fails keeps no other one back. */
  @Test
  void aDeliveryThatFailsStopsNoOther() {
    var mine = sent(NAME).getFirst();
    refuse(mine);
    var theirs = upload(store, other, "b.pdf", null);
    send(other, theirs).then().statusCode(200);
    refuse(theirs);
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE UPDATE ON transfers.delivery FOR EACH ROW
          WHEN (OLD.request_id = '%s') EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(opened.request()));
    deliveries.runDue();
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(files(other).getString("returned")).isEqualTo("ALL_REFUSED");
  }

  // ENDS_MEANWHILE

  /** The last one is when it arrived another way. */
  static Stream<Arguments> endings() {
    return Stream.of("WITHDRAWN", "CLOSED_BY_STAFF", "ARRIVED")
        .flatMap(reason ->
            Stream.of("CHECKING", "PASSED", "REFUSED", "LEFT_OUT", "RETURNED")
                .map(state -> Arguments.of(reason, state)));
  }

  /** Whatever a file was: no row, no reason, no object, no email, and no later result counts. */
  @ParameterizedTest
  @MethodSource("endings")
  void whenTheRequestEndsNothingIsLeft(String reason, String state) {
    var files = sent("a.pdf", NAME);
    clock.forward(Duration.ofHours(4));
    switch (state) {
      case "PASSED" -> pass(files.get(1));
      case "REFUSED" -> refuse(files.get(1));
      case "LEFT_OUT" -> {
        refuse(files.get(1));
        comeBack();
        leaveOut(files.get(1)).then().statusCode(200);
      }
      case "RETURNED" -> {
        refuse(files.get(0));
        refuse(files.get(1));
      }
      default -> {}
    }
    deliveries.runDue();
    clock.forward(TO_EMAIL);
    deliveries.runDue();
    if (!state.equals("RETURNED")) {
      say(files.get(0), "THREATS_FOUND");
    }
    var hasArrived = reason.equals("ARRIVED");
    if (hasArrived) {
      arrive();
    } else {
      transactions.run(
          PracticeScope.of(practice.id()),
          connection -> {
            PracticeLock.hold(connection);
            lifecycle.change(
                connection,
                Actor.JOB,
                UUID.fromString(opened.request()),
                Status.CLOSED,
                ClosedReason.valueOf(reason));
            return null;
          });
    }
    // The one about late scans goes to us, and is about all files. The Patient hears of the end.
    assertThat(waiting())
        .filteredOn(one -> !List.of("REQUEST_ENDED", "REQUEST_ARRIVED", "SCANS_LATE").contains(one))
        .containsExactly(
            switch (reason) {
              case "WITHDRAWN" -> "PERSON_WITHDRAWN";
              case "ARRIVED" -> "PERSON_ARRIVED";
              default -> "PERSON_PROBLEM";
            });
    assertThat(count("core.refused_file")).isEqualTo("0");
    var history = history();
    scans.runDue();
    work.runDue();
    clock.forward(TO_CHECK);
    deliveries.runDue();
    removals.runDue();
    assertThat(history()).isEqualTo(history);
    assertThat(status()).isEqualTo(hasArrived ? "COMPLETE" : "CLOSED");
    assertThat(store.countFiles()).isZero();
    assertThat(count("core.refused_file")).isEqualTo("0");
    // Once nothing can write such an object any more, its row goes too.
    for (var hour = 0; hour < 3; hour++) {
      clock.forward(Duration.ofHours(1));
      removals.runDue();
    }
    assertThat(count("core.incoming_file")).isEqualTo("0");
  }

  /** As Staff record it, from a page that was loaded just now. */
  private void arrive() {
    var staff = practices.person(practice, "STAFF");
    var session = practices.sessionOf(staff);
    var path = "/api/staff/practices/%s/requests/%s/".formatted(practice.id(), opened.request());
    var page =
        postIn(session, path + "open", Map.of("page", UUID.randomUUID(), "openedBy", staff.email()))
            .jsonPath();
    postIn(
            session,
            path + "arrived",
            Map.of(
                "pressedBy",
                staff.email(),
                "route",
                "PAPER",
                "status",
                page.getString("status"),
                "since",
                page.getString("since"),
                "telling",
                page.getString("arriving.telling")))
        .then()
        .statusCode(204);
  }

  // Each email's check when it leaves

  private void waitingEmail(String template) {
    var files = sent("a.pdf", NAME);
    switch (template) {
      case "FILES_NEED_ANSWER" -> {
        refuse(files.get(1));
        clock.forward(TO_EMAIL);
      }
      case "FILES_NOT_ACCEPTED" -> {
        refuse(files.get(0));
        refuse(files.get(1));
      }
      case "FILES_DELETED" -> clock.forward(TO_CHECK);
      case "FILES_GONE" -> {
        helper.asAdministrator(SignInHelper.endingLink());
        refuse(files.get(0));
        refuse(files.get(1));
      }
      default -> clock.forward(Duration.ofHours(4));
    }
    deliveries.runDue();
    helper.asAdministrator("DELETE FROM core.email WHERE template <> '%s'".formatted(template));
    assertThat(waiting()).containsExactly(template);
    SentEmails.clear();
  }

  private static final String TO_SENDER =
      "FILES_NEED_ANSWER,FILES_NOT_ACCEPTED,FILES_DELETED,FILES_GONE,CHECK_DELAYED";

  static Stream<Arguments> stopped() {
    return Stream.of(TO_SENDER.split(","))
        .flatMap(template ->
            Stream.of("REPLACED", "RETURNED", "COMPLAINT", "WRITTEN_FOR_ANOTHER")
                .map(what -> Arguments.of(template, what)));
  }

  @ParameterizedTest
  @MethodSource("stopped")
  void nothingLeavesForAnAddressThatWasReplacedOrStopped(String template, String what) {
    waitingEmail(template);
    if (what.equals("REPLACED")) {
      practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
    } else if (what.equals("WRITTEN_FOR_ANOTHER")) {
      // The Request went elsewhere since, and this one was left behind.
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE core.email SET recipient = 'former@middle.example' WHERE template = '%s'\
          """
              .formatted(template));
    } else {
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.directory_address SET problem = '%s' WHERE entry_id = '%s'\
          """
              .formatted(what, CLINIC.entry()));
    }
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(waiting()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "FILES_NEED_ANSWER",
        "FILES_NOT_ACCEPTED",
        "FILES_DELETED",
        "FILES_GONE",
        "CHECK_DELAYED"
      })
  void duringAHoldOrASuspensionTheEmailWaits(String template) {
    waitingEmail(template);
    practices.proposeAddress(practice, CLINIC.entry(), "new@middle.example");
    emails.sendDue();
    assertThat(waiting()).containsExactly(template);
    practices.takeBackAddress(CLINIC.entry());
    suspend();
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    assertThat(waiting()).containsExactly(template);
    endSuspension();
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(address));
  }

  /** The practice can always read its own, also while the address of the other one is on hold. */
  @Test
  void duringAHoldThePracticeStillHearsOfTheDelay() {
    waitingEmail("CHECK_DELAYED_FOR_PRACTICE");
    practices.proposeAddress(practice, CLINIC.entry(), "new@middle.example");
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertThat(waiting()).isEmpty();
  }

  /** About what is still being checked. */
  static final List<String> CAN_BE_FINISHED = List.of("FILES_NEED_ANSWER", "CHECK_DELAYED");

  /** It says that the link of the Request is the way to go on, and that one never opens again. */
  @ParameterizedTest
  @ValueSource(
      strings = {"FILES_NEED_ANSWER", "FILES_NOT_ACCEPTED", "FILES_DELETED", "CHECK_DELAYED"})
  void noEmailPointsToALinkThatIsOver(String template) {
    waitingEmail(template);
    helper.asAdministrator(
        CAN_BE_FINISHED.contains(template)
            ? "UPDATE core.access_grant SET ended_at = made_at, end_reason = 'REPLACED'"
                + " WHERE purpose = 'UPLOAD'"
            : SignInHelper.endingLink());
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(waiting()).isEmpty();
    var told =
        switch (template) {
          case "FILES_NEED_ANSWER" -> "checked.told";
          case "FILES_NOT_ACCEPTED" -> "notAccepted.told";
          case "FILES_DELETED" -> "deleted.told";
          default -> null;
        };
    var shown = page();
    if (told != null) {
      assertThat(shown.getString(told)).isEqualTo("NOT_TOLD");
    }
    // Who can send it again is as before.
    assertThat(shown.getMap("sending")).isNull();
  }

  /** While what was sent is being checked, the link opens after its time, too (Story 5.3). */
  @ParameterizedTest
  @FieldSource("CAN_BE_FINISHED")
  void whoeverCanStillFinishHearsOfIt(String template) {
    waitingEmail(template);
    helper.asAdministrator(SignInHelper.endingLink());
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
  }

  private void close(ClosedReason reason) {
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          PracticeLock.hold(connection);
          lifecycle.change(
              connection, Actor.JOB, UUID.fromString(opened.request()), Status.CLOSED, reason);
          return null;
        });
  }

  /**
   * Whoever sent files in time hears that they are gone, although nothing can be added any more
   * (Story 5.3). The Request is closed within the hour, perhaps before the email leaves.
   */
  @ParameterizedTest
  @CsvSource({
    "ALL_REFUSED, false",
    "ALL_REFUSED, true",
    "NO_ANSWER, true",
    "NOT_CHECKED, false",
    "NOT_CHECKED, true"
  })
  void afterTheTimeOfTheLinkTheyHearOnceThatTheirFilesAreGone(String why, boolean isClosed) {
    var files = sent("a.pdf", NAME);
    helper.asAdministrator(SignInHelper.endingLink());
    switch (why) {
      case "ALL_REFUSED" -> files.forEach(this::refuse);
      case "NO_ANSWER" -> {
        pass(files.get(0));
        refuse(files.get(1));
        clock.forward(TO_ANSWER);
      }
      default -> clock.forward(TO_CHECK);
    }
    deliveries.runDue();
    assertThat(delivery()).isEqualTo("DRAFT " + why);
    assertThat(waiting())
        .contains("FILES_GONE")
        .doesNotContain("FILES_DELETED", "FILES_NOT_ACCEPTED");
    if (isClosed) {
      close(ClosedReason.EXPIRED);
    }
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(address))
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).endsWith(": your files didn't reach us");
          assertThat(email.text())
              .contains("please phone us on (02) 5550 1199")
              .doesNotContain("a.pdf", NAME, "link", "password", "secure.");
        });
    if (!isClosed) {
      var told = page();
      assertThat(
              why.equals("ALL_REFUSED")
                  ? told.getString("notAccepted.told")
                  : told.getString("deleted.told"))
          .isEqualTo("EMAILED");
      close(ClosedReason.EXPIRED);
    }
    SentEmails.clear();
    clock.forward(Duration.ofDays(1));
    deliveries.runDue();
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> email.to().equals(address));
  }

  /** They hear that the Request ended, and nothing of what they could still do. */
  @ParameterizedTest
  @EnumSource(names = {"WITHDRAWN", "CLOSED_BY_STAFF"})
  void whoeverHearsOfAnotherEndHearsNothingOfTheirFiles(ClosedReason reason) {
    waitingEmail("FILES_GONE");
    close(reason);
    assertThat(waiting()).doesNotContain("FILES_GONE");
    // Also when one was left behind.
    helper.asAdministrator(
        """
        INSERT INTO core.email (id, template, about_id, recipient, subject, body, sender_name,
          reply_to, valid_until, due_at, practice_id)
        VALUES (gen_random_uuid(), 'FILES_GONE', '%s', '%s', 'Left behind', 'Invented', 'Invented',
          'reply@clinic.example', '%s', '-infinity', '%s')\
        """
            .formatted(
                opened.request(), address, clock.instant().plusSeconds(3600), practice.id()));
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> email.subject().equals("Left behind"));
    assertThat(waiting()).doesNotContain("FILES_GONE");
  }

  /** What was never sent ends with the time of the link, and the page said so. */
  @Test
  void aDraftThatEndsAfterTheTimeOfTheLinkBringsNoEmail() {
    upload("a.pdf");
    helper.asAdministrator(SignInHelper.endingLink());
    emails.sendDue();
    SentEmails.clear();
    clock.forward(Duration.ofDays(2));
    removals.runDue();
    deliveries.runDue();
    close(ClosedReason.EXPIRED);
    emails.sendDue();
    // Nothing for whoever began it. Only the Patient hears that there is a problem.
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(OpenedRequests.EMAIL));
  }

  /** One that is only locked opens again, once somebody of the practice unlocks it. */
  @Test
  void aLockedLinkStopsNoEmail() {
    waitingEmail("FILES_NEED_ANSWER");
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.access_grant SET locked_at = '%s' WHERE id = '%s'\
        """
            .formatted(clock.instant(), opened.link()));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
  }

  // The names of refused files, once nobody can open their page any more

  /** Not of what is sent, because its reasons still count there. */
  @Test
  void theNamesGoWithTheAddress() {
    refuse(sent("a.pdf", NAME).get(1));
    takeBack().then().statusCode(200);
    assertThat(count("core.refused_file")).isEqualTo("1");
    practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
    changes.runDue();
    assertThat(count("core.refused_file")).isEqualTo("0");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theNamesGoOnceNothingIsCheckedAnyMore(boolean isReplaced) {
    var files = sent("a.pdf", NAME);
    refuse(files.get(1));
    if (isReplaced) {
      practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
      changes.runDue();
    } else {
      helper.asAdministrator(SignInHelper.endingLink());
    }
    deliveries.runDue();
    assertThat(count("core.refused_file")).isEqualTo("1");
    refuse(files.get(0));
    deliveries.runDue();
    assertThat(delivery()).isEqualTo("DRAFT ALL_REFUSED");
    assertThat(count("core.refused_file")).isEqualTo("0");
    // Staff still read how many there were, and why.
    assertThat(page().getList("notAccepted.reasons.count")).containsExactly(2);
    emails.sendDue();
    assertThat(page().getString("notAccepted.told")).isEqualTo(isReplaced ? "NOT_TOLD" : "EMAILED");
  }

  /** The check of a draft goes on after the address was replaced. */
  @Test
  void aRefusalAfterTheAddressWasReplacedLeavesNoName() {
    var file = upload(NAME);
    practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
    changes.runDue();
    refuse(file);
    assertThat(count("core.refused_file")).isEqualTo("0");
    assertThat(kept()).isEmpty();
  }

  /** Something changed without this email being taken away. It still asks before it leaves. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "FILES_NEED_ANSWER",
        "FILES_NOT_ACCEPTED",
        "FILES_DELETED",
        "FILES_GONE",
        "CHECK_DELAYED",
        "CHECK_DELAYED_FOR_PRACTICE"
      })
  void anEmailAboutWhatIsNoLongerSoNeverLeaves(String template) {
    waitingEmail(template);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = '%s' WHERE id = '%s'\
        """
            .formatted(status().equals("OPENED") ? "BEING_CHECKED" : "OPENED", opened.request()));
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(waiting()).isEmpty();
  }

  /** The same for a missing file, whose Request stays at Received. Only what it says counts. */
  @ParameterizedTest
  @CsvSource({
    "FILES_NEED_ANSWER, true",
    "FILES_NEED_ANSWER, false",
    "FILES_NOT_ACCEPTED, true",
    "FILES_NOT_ACCEPTED, false",
    "FILES_DELETED, true",
    "FILES_DELETED, false",
    "FILES_GONE, true",
    "FILES_GONE, false",
    "CHECK_DELAYED, true",
    "CHECK_DELAYED, false",
    "CHECK_DELAYED_FOR_PRACTICE, true",
    "CHECK_DELAYED_FOR_PRACTICE, false"
  })
  void anEmailAboutAMissingFileOnlyLeavesWhileItIsSo(String template, boolean isSo) {
    waitingEmail(template);
    clock.forward(Duration.ofMinutes(1));
    var isOver = isSo && template.equals("FILES_GONE");
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE transfers.request SET status = 'RECEIVED' WHERE id = '%s';
        UPDATE core.access_grant SET adding_from = made_at, adding_until = '%s' WHERE id = '%s'\
        """
            .formatted(
                opened.request(),
                clock.instant().plus(isOver ? Duration.ofSeconds(-1) : Duration.ofHours(1)),
                opened.link()));
    if (!isSo) {
      // Somebody took it back or sent something else since.
      helper.asAdministrator(
          "SET LOCAL session_replication_role = replica; DELETE FROM transfers.delivery");
    }
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(isSo ? 1 : 0);
    assertThat(waiting()).isEmpty();
  }

  /**
   * The new answers of the same status count, too: other files were sent, or a reason is another.
   */
  @Test
  void theQuestionDoesNotLeaveOnceItIsAnswered() {
    waitingEmail("FILES_NEED_ANSWER");
    helper.asAdministrator("UPDATE core.refused_file SET left_out_at = refused_at");
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(waiting()).isEmpty();
  }

  // What hangs on Opened

  /** After the way back, the link, its answers and "Send again" are as if nothing had been sent. */
  @Test
  void afterTheWayBackEverythingOfAnOpenedRequestWorks() {
    var link =
        "SELECT expires_at || ' ' || coalesce(locked_at::text, 'open') FROM core.access_grant"
            + " WHERE id = '%s'".formatted(opened.link());
    var before = one(link);
    var files = sent("a.pdf", NAME);
    assertThat(page().getMap("sending")).isNull();
    refuse(files.get(1));
    takeBack().then().statusCode(200);
    assertThat(one(link)).isEqualTo(before);
    assertThat(page().getString("status")).isEqualTo("OPENED");
    // Nothing happened to the address, so it isn't offered, as before.
    assertThat(page().getMap("sending")).isNull();
    assertThat(
            opened
                .post("/request", null)
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList("answers"))
        .isNotEmpty();
    opened
        .post(
            "/answer",
            Map.of("kind", "CANNOT_SEND", "press", UUID.randomUUID(), "reason", "We moved"))
        .then()
        .statusCode(200);
    assertThat(status()).isEqualTo("REFUSED");
    assertThat(kept()).isEmpty();
    assertThat(count("core.refused_file")).isEqualTo("0");
  }

  /** Only the states that are open say it. */
  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"SENT", "OPENED", "CANNOT_UPLOAD", "BEING_CHECKED"})
  void sendAgainAlwaysSaysTheSameAboutUnsentFiles(Status now) {
    if (now == Status.BEING_CHECKED) {
      sent("a.pdf");
      assertThat(page().getMap("sending")).isNull();
      return;
    }
    if (now == Status.OPENED) {
      // Also after the way back.
      refuse(sent("a.pdf", NAME).get(1));
      takeBack().then().statusCode(200);
    } else {
      upload("a.pdf");
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.request SET status = '%s' WHERE id = '%s'\
          """
              .formatted(now, opened.request()));
    }
    // It is offered once something happened to the address.
    practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
    assertThat(page().getBoolean("sending.deletesUnsentFiles")).isTrue();
    helper.asAdministrator("TRUNCATE core.incoming_file CASCADE");
    assertThat(page().getBoolean("sending.deletesUnsentFiles")).isTrue();
    // Where nobody can add files, as in production today, there is nothing to say.
    store.switchOff();
    assertThat(page().getBoolean("sending.deletesUnsentFiles")).isFalse();
  }
}
