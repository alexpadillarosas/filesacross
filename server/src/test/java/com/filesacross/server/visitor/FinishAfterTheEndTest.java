package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestUploads.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.CheckWork;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.gate.Action;
import com.filesacross.core.jobs.CleanUp;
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
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.DeliveryWork;
import com.filesacross.transfers.requests.LinkDeadlines;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.rnorth.ducttape.unreliables.Unreliables;

/**
 * The hours after the time of a link is over (Story 5.3). What was begun before can be finished,
 * and nothing new begins.
 */
@ServerTest
class FinishAfterTheEndTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000cc"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final String NAME = remember("Zoë invented late record.zip");
  private static final byte[] CONTENT = "An invented record".getBytes(StandardCharsets.UTF_8);
  private static final Duration SECOND = Duration.ofSeconds(1);
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";
  private static final String HOLD_LINK =
      "SELECT 1 FROM core.access_grant WHERE purpose = 'UPLOAD' FOR UPDATE";

  /**
   * A draft begins so long before the end, and its files are kept for 24 hours from then on. It is
   * less than the hour after which a page that nobody uses is closed.
   */
  private static final Duration BEFORE = Duration.ofMinutes(30);

  private static final Duration KEPT = Duration.ofHours(24).minus(BEFORE);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestUploads store;
  @Inject TestScans scanner;
  @Inject TestChecks checks;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject ScanWork scans;
  @Inject CheckWork work;
  @Inject RemovalWork removals;
  @Inject DeliveryWork deliveries;
  @Inject EmailWorker emails;
  @Inject CleanUp cleanUp;
  @Inject LinkDeadlines deadlines;

  private Practice practice;
  private Opened opened;
  private Instant end;

  /** It is open in a browser shortly before the end. */
  @BeforeEach
  void openedBeforeTheEnd() {
    helper.startEmpty();
    practice = practices.add().one();
    practices.nothingIsSigned();
    opened = requests.open(practice, How.DRAWN, List.of(CLINIC)).getFirst();
    end =
        Instant.parse(
            one(
                """
                SELECT to_char(expires_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM core.access_grant WHERE id = '%s'\
                """
                    .formatted(opened.link())));
    clock.stopAt(end.minus(BEFORE));
    emails.sendDue();
    requests.enter(opened);
    helper.asAdministrator("TRUNCATE core.history, core.email, core.outside_entry");
    SentEmails.clear();
    store.clear();
    scanner.clear();
    checks.clear();
  }

  @AfterEach
  void nothingPrivateIsInTheHistoryOrAnEmail() {
    clock.runNormally();
    var left =
        helper.asAdministrator("SELECT h::text FROM core.history h").toString()
            + helper.asAdministrator("SELECT e::text FROM core.email e")
            + SentEmails.all().stream().map(email -> email + email.text()).toList();
    assertThat(left).doesNotContain("invented late record");
    scanner.clear();
    checks.clear();
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  /** Written down, and nothing of it has arrived. */
  private Response add(String name, String replaces) {
    // The clock stands still, and the files are shown in the order of their time.
    clock.forward(Duration.ofMillis(1));
    var body = new HashMap<String, Object>();
    body.put("press", UUID.randomUUID());
    body.put("name", name);
    body.put("size", CONTENT.length);
    body.put("modified", 1);
    if (replaces != null) {
      body.put("replaces", replaces);
    }
    return opened.post("/files/add", body);
  }

  private String begin(String name) {
    var added = add(name, null);
    added.then().statusCode(200);
    return added.jsonPath().getString("file");
  }

  private void arrive(String file) {
    var signed =
        opened.post(
            "/files/" + file + "/part",
            Map.of("number", 1, "checksum", HexFormat.of().formatHex(sha256(CONTENT))));
    signed.then().statusCode(200);
    assertThat(store.put(signed.jsonPath().getString("address"), CONTENT)).isTrue();
    opened.post("/files/" + file + "/finish", null).then().statusCode(204);
  }

  private String upload(String name) {
    var file = begin(name);
    arrive(file);
    return file;
  }

  private Response send(String... files) {
    return send(List.of(), files);
  }

  /**
   * @param confirmed those of them that somebody looked at
   */
  private Response send(List<String> confirmed, String... files) {
    return opened.post(
        "/send",
        Map.of(
            "press",
            UUID.randomUUID(),
            "files",
            List.of(files),
            "confirmedFiles",
            confirmed,
            "name",
            "Rita Receptionist",
            "kind",
            "FULL"));
  }

  private List<String> sent(String... names) {
    var files = Stream.of(names).map(this::upload).toList();
    send(files.toArray(String[]::new)).then().statusCode(200);
    return files;
  }

  private void pass(String file) {
    scanned(file);
    checks.clear();
    work.runDue();
  }

  /** Nobody but a person can say whose it is. */
  private void ask(String file) {
    scanned(file);
    checks.answer(new Answer.Passed(Compared.NOT_READABLE));
    work.runDue();
    checks.clear();
  }

  private Response answer(String file, boolean isTheirs) {
    return opened.post(
        "/files/" + file + "/confirm", Map.of("theirs", isTheirs, "name", "Rita Receptionist"));
  }

  private Response cancel() {
    return opened.post("/files/cancel", Map.of("sentAt", files().getString("sent.at")));
  }

  private Response staffExtend() {
    var staff = practices.person(practice, "STAFF");
    return postIn(
        practices.sessionOf(staff),
        "/api/staff/practices/%s/requests/%s/extend".formatted(practice.id(), opened.request()),
        Map.of("pressedBy", staff.email(), "moves", 0, "until", "2027-03-24"));
  }

  private void refuse(String file) {
    scanned(file);
    checks.answer(new Answer.Refused(RefusedWhy.PASSWORD, null));
    work.runDue();
    checks.clear();
  }

  private void scanned(String file) {
    var stored =
        one("SELECT stored_name || ' ' || etag FROM core.incoming_file WHERE id = '" + file + "'")
            .split(" ");
    scanner.say(UUID.fromString(stored[0]), stored[1], "COMPLETED", "NO_THREATS_FOUND");
    scans.runDue();
  }

  private JsonPath files() {
    var answer = opened.post("/files", null);
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** With a new code, in another browser. */
  private void comeBack() {
    // So that the email with the code is the only one that waits.
    emails.sendDue();
    opened.cookies().clear();
    requests.enter(opened);
  }

  private String state() {
    return opened.reopen().jsonPath().getString("state");
  }

  private String status() {
    return one(
        "SELECT concat_ws(' ', status, closed_reason) FROM transfers.request WHERE id = '%s'"
            .formatted(opened.request()));
  }

  private String names() {
    return one("SELECT count(*) FROM core.refused_file");
  }

  /** The hourly job, and those that work every minute before it. */
  private void everyJobAt(Instant moment) {
    clock.stopAt(moment);
    removals.runDue();
    deliveries.runDue();
    helper.asAdministrator("UPDATE core.job SET due_at = '-infinity' WHERE type = 'CLEAN_UP'");
    cleanUp.runDue();
  }

  private void assertClosed() {
    assertThat(status()).isEqualTo("CLOSED EXPIRED");
    assertThat(state()).isEqualTo("EXPIRED");
    assertThat(names()).isEqualTo("0");
    removals.runDue();
    assertThat(store.countFiles()).isZero();
    // What is gone from the store is looked for again until nothing can arrive any more.
    assertThat(one("SELECT count(*) FROM core.incoming_file WHERE state <> 'REMOVING'"))
        .isEqualTo("0");
    // The page says it, and no email.
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> email.subject().contains("ended"));
  }

  /** Whoever sent something hears by email, once, that it is gone. */
  private void assertTold(boolean isTold) {
    emails.sendDue();
    assertThat(SentEmails.all())
        .filteredOn(email -> email.subject().endsWith(": your files didn't reach us"))
        .hasSize(isTold ? 1 : 0);
  }

  // UPLOADING

  /** The whole way, with the last part and the press after the end. */
  @Test
  void whatWasBegunBeforeCanBeFinishedAndSent() {
    var done = upload("a.pdf");
    var begun = begin(NAME);
    clock.stopAt(end);
    assertThat(state()).isEqualTo("WORKS");
    var shown = files();
    assertThat(shown.getBoolean("timeOver")).isTrue();
    assertThat(shown.getBoolean("open")).isTrue();
    assertThat(Instant.parse(shown.getString("keptUntil")))
        .isBetween(end.plus(KEPT), end.plus(KEPT).plusMillis(5));
    everyJobAt(end.plus(Duration.ofHours(2)));
    assertThat(status()).isEqualTo("OPENED");

    comeBack();
    arrive(begun);
    send(done, begun).then().statusCode(200);
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(files().getBoolean("timeOver")).isTrue();
    pass(done);
    pass(begun);
    everyJobAt(end.plus(Duration.ofDays(2)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** Before the end, the page says nothing of it. */
  @Test
  void untilThenEverythingIsAsAlways() {
    upload("a.pdf");
    clock.stopAt(end.minus(SECOND));
    assertThat(files().getBoolean("timeOver")).isFalse();
    add("b.pdf", null).then().statusCode(200);
  }

  /** Whoever closed the window comes back with a new code, in another browser too. */
  @Test
  void theWindowCanBeClosedAndOpenedAgain() {
    upload("a.pdf");
    clock.stopAt(end.plus(Duration.ofHours(3)));
    comeBack();
    var file = files().getString("files[0].id");
    send(file).then().statusCode(200);
  }

  /** To the last moment of the files, and then it is over. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void itLastsAsLongAsTheFilesAreKept(boolean isInTime) {
    var file = upload(NAME);
    var last = end.plus(KEPT);
    everyJobAt(last.minus(SECOND));
    assertThat(status()).isEqualTo("OPENED");
    comeBack();
    if (isInTime) {
      send(file).then().statusCode(200);
      assertThat(status()).isEqualTo("BEING_CHECKED");
      return;
    }
    clock.stopAt(last.plus(SECOND));
    assertThat(state()).isEqualTo("EXPIRED");
    send(file).then().statusCode(401);
    everyJobAt(last.plus(SECOND));
    assertClosed();
  }

  /** Without the last file there is nothing to finish. */
  @Test
  void removingTheLastFileEndsIt() {
    var first = upload("a.pdf");
    var second = upload(NAME);
    clock.stopAt(end);
    opened.post("/files/" + first + "/remove", null).then().statusCode(204);
    assertThat(state()).isEqualTo("WORKS");
    opened.post("/files/" + second + "/remove", null).then().statusCode(204);
    assertThat(state()).isEqualTo("EXPIRED");
    opened.post("/files", null).then().statusCode(401);
    everyJobAt(end);
    assertClosed();
  }

  /** A link with an open page and no file is over like one that nobody has open. */
  @Test
  void withoutAFileNothingCanBeFinished() {
    clock.stopAt(end);
    assertThat(state()).isEqualTo("EXPIRED");
    add("a.pdf", null).then().statusCode(401);
    everyJobAt(end);
    assertClosed();
  }

  // NEW_FILE

  /** Each thing that can be done with an open link, and a later one has to be named here too. */
  @ParameterizedTest
  @EnumSource(Action.class)
  void nothingNewBegins(Action action) {
    if (action.who() != Action.Who.CONFIRMED_LINK_HOLDER) {
      return;
    }
    var file = upload("a.pdf");
    clock.stopAt(end.plus(Duration.ofMinutes(20)));
    helper.asAdministrator("TRUNCATE core.history");
    switch (action) {
      // They work as before.
      case GO_ON_WITH_LINK -> opened.post("/active", null).then().statusCode(200);
      case SEE_WHAT_WAS_SENT ->
          opened
              .post("/request", null)
              .then()
              .statusCode(200)
              .body("answers", empty())
              .body("reminder", equalTo(null));
      case DOWNLOAD_WHAT_WAS_SIGNED -> opened.post("/signed-form", null).then().statusCode(200);
      case SEE_UPLOADS -> opened.post("/files", null).then().statusCode(200);
      case REMOVE_UPLOAD -> opened.post("/files/" + file + "/remove", null).then().statusCode(204);
      // Here none was refused. See below for one that was.
      case LEAVE_OUT_UPLOAD ->
          opened.post("/files/" + UUID.randomUUID() + "/leave-out", null).then().statusCode(404);
      // Nobody was asked about this one. See below for one that somebody was.
      case CONFIRM_FILE -> answer(file, true).then().statusCode(404);
      case SEND_RECORDS -> send(file).then().statusCode(200);
      // Only what is there already.
      case UPLOAD_FILE -> {
        add("b.pdf", null).then().statusCode(409).body("code", equalTo("files-closed"));
        assertThat(files().getList("files")).hasSize(1);
      }
      case ANSWER_REQUEST -> {
        opened
            .post("/answer", Map.of("press", UUID.randomUUID(), "kind", "NEEDS_HELP"))
            .then()
            .statusCode(409)
            .body("code", equalTo("request-changed"));
        assertNothingHappened();
      }
      case CHOOSE_REMINDER -> {
        opened.post("/reminder", Map.of("day", "2027-02-26")).then().statusCode(409);
        assertNothingHappened();
      }
      case TAKE_BACK_UPLOADS -> {
        opened.post("/files/take-back", null).then().statusCode(200).body("files", hasSize(1));
        assertNothingHappened();
      }
      default -> throw new AssertionError("Can it be done after the end? " + action);
    }
  }

  private void assertNothingHappened() {
    assertThat(status()).isEqualTo("OPENED");
    assertThat(helper.asAdministrator("SELECT type FROM core.history")).isEmpty();
  }

  /** The answer was lost, and the page asks again after the end. */
  @Test
  void aRepeatOfWhatWasBegunInTimeIsHeard() {
    var body =
        Map.of("press", UUID.randomUUID(), "name", "a.pdf", "size", CONTENT.length, "modified", 1);
    var first = opened.post("/files/add", body);
    first.then().statusCode(200);
    clock.stopAt(end.plusSeconds(5));
    var again = opened.post("/files/add", body);
    again.then().statusCode(200);
    assertThat(again.jsonPath().getString("file")).isEqualTo(first.jsonPath().getString("file"));
    assertThat(files().getList("files")).hasSize(1);
  }

  /** Staff can't give it more time any more, and can't ask for an answer either. */
  @Test
  void staffReadThatItIsBeingFinished() {
    upload("a.pdf");
    clock.stopAt(end);
    var staff = practices.person(practice, "STAFF");
    var path = "/api/staff/practices/%s/requests/%s/".formatted(practice.id(), opened.request());
    var session = practices.sessionOf(staff);
    postIn(session, path + "open", Map.of("page", UUID.randomUUID(), "openedBy", staff.email()))
        .then()
        .statusCode(200)
        .body("linkTime.why", equalTo("FINISHING"));
    postIn(
            session,
            path + "extend",
            Map.of("pressedBy", staff.email(), "moves", 0, "until", "2027-03-24"))
        .then()
        .statusCode(409)
        .body("code", equalTo("link-ended"));
    // Nor can they pause what isn't sent any more.
    var pause = new HashMap<String, Object>();
    pause.put("pressedBy", staff.email());
    pause.put("until", "2027-02-26");
    postIn(session, path + "pause", pause)
        .then()
        .statusCode(409)
        .body("code", equalTo("link-ended"));
    assertThat(listed("linkOver")).isNull();
    assertThat(listed("linkEndsOn")).isNull();
    clock.stopAt(end.plus(KEPT).plus(SECOND));
    assertThat(listed("linkOver")).isEqualTo("true");
  }

  private String listed(String name) {
    var staff = practices.person(practice, "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/list".formatted(practice.id()),
            Map.of("list", "OPEN"));
    answer.then().statusCode(200);
    return answer
        .jsonPath()
        .getString("requests.find { it.id == '%s' }.%s".formatted(opened.request(), name));
  }

  /** Too many wrong codes, before or after the end. Gives when that was. */
  private String lock() {
    helper.asAdministrator(
        "UPDATE core.access_grant SET locked_at = '%s' WHERE id = '%s'"
            .formatted(clock.instant(), opened.link()));
    return clock.instant().toString();
  }

  private JsonPath page() {
    var staff = practices.person(practice, "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/open".formatted(practice.id(), opened.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private Response unlock(String lockedAt) {
    var staff = practices.person(practice, "STAFF");
    return postIn(
        practices.sessionOf(staff),
        "/api/staff/practices/%s/requests/%s/unlock".formatted(practice.id(), opened.request()),
        Map.of("pressedBy", staff.email(), "lockedAt", lockedAt));
  }

  private String stored() {
    return one(
        "SELECT expires_at || ' ' || times_extended FROM core.access_grant WHERE id = '%s'"
            .formatted(opened.link()));
  }

  /** So that they can finish. It is the same link with the same end. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void staffUnlockItForWhoeverFinishes(boolean isSent) {
    var files = isSent ? sent("a.pdf", NAME) : List.of(upload("a.pdf"));
    if (isSent) {
      pass(files.get(0));
      refuse(files.get(1));
    }
    clock.stopAt(end.plusSeconds(60));
    var before = stored();
    var lockedAt = lock();
    assertThat(state()).isEqualTo("LOCKED");
    assertThat(page().getString("sent.lockedAt")).isEqualTo(lockedAt);
    assertThat(listed("locked")).isEqualTo("true");
    clock.forward(Duration.ofMinutes(5));
    unlock(lockedAt).then().statusCode(204);
    assertThat(stored()).isEqualTo(before);
    assertThat(state()).isEqualTo("WORKS");
    assertThat(listed("locked")).isEqualTo("false");
    comeBack();
    assertThat(files().getBoolean("timeOver")).isTrue();
    if (isSent) {
      opened.post("/files/" + files.get(1) + "/leave-out", null).then().statusCode(200);
    } else {
      send(files.getFirst()).then().statusCode(200);
    }
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** Once nothing can be finished, and once another link took its place. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void nobodyUnlocksWhatNobodyCanFinish(boolean isReplaced) {
    upload("a.pdf");
    clock.stopAt(end.plusSeconds(60));
    var lockedAt = lock();
    if (isReplaced) {
      practices.replaceAddress(practice, CLINIC.entry(), remember("new@middle.example"));
    } else {
      clock.stopAt(end.plus(KEPT).plus(SECOND));
    }
    assertThat(page().getString("sent.lockedAt")).isNull();
    assertThat(listed("locked")).isEqualTo("false");
    unlock(lockedAt).then().statusCode(409).body("code", equalTo("request-changed"));
    assertThat(
            one(
                "SELECT locked_at IS NOT NULL FROM core.access_grant WHERE id = '%s'"
                    .formatted(opened.link())))
        .isEqualTo("t");
  }

  // AT_ONCE

  /** The call waits for the practice or for the link itself, and the end passes meanwhile. */
  @ParameterizedTest
  @ValueSource(strings = {HOLD, HOLD_LINK})
  void aFileThatIsAddedWhileTheTimeEndsIsNotTaken(String hold) throws Exception {
    upload("a.pdf");
    clock.stopAt(end.minus(Duration.ofMillis(50)));
    var answer = helper.whileOneWaits(hold, () -> add("late.pdf", null), () -> clock.stopAt(end));
    answer.then().statusCode(409).body("code", equalTo("files-closed"));
    assertThat(one("SELECT count(*) FROM core.incoming_file")).isEqualTo("1");
    assertThat(files().getList("files")).hasSize(1);
  }

  /**
   * The same when it waits for the link itself. Whether the call may come in holds the link for a
   * moment too, so the link is held here only once the call waits for the practice.
   */
  @Test
  void aFileThatWaitsForTheLinkWhileTheTimeEndsIsNotTaken() throws Exception {
    upload("a.pdf");
    clock.stopAt(end.minus(Duration.ofMillis(50)));
    var isHeld = new CountDownLatch(1);
    Callable<Void> ends =
        () -> {
          helper.whileHeld(
              "SELECT 1 FROM core.access_grant WHERE purpose = 'UPLOAD' FOR UPDATE",
              () -> {
                isHeld.countDown();
                waitUntilTheLinkIsWaitedFor();
                clock.stopAt(end);
              });
          return null;
        };
    try (var others = Executors.newVirtualThreadPerTaskExecutor()) {
      var ending = new AtomicReference<Future<Void>>();
      var answer =
          helper.whileOneWaits(
              HOLD,
              () -> add("late.pdf", null),
              () -> {
                ending.set(others.submit(ends));
                Unreliables.retryUntilTrue(4, TimeUnit.SECONDS, () -> isHeld.getCount() == 0);
              });
      ending.get().get();
      answer.then().statusCode(409).body("code", equalTo("files-closed"));
    }
    assertThat(one("SELECT count(*) FROM core.incoming_file")).isEqualTo("1");
  }

  private void waitUntilTheLinkIsWaitedFor() {
    Unreliables.retryUntilTrue(
        4,
        TimeUnit.SECONDS,
        () ->
            one("""
            SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'
              AND query LIKE '%FOR NO KEY UPDATE OF access_grant'\
            """)
                .equals("1"));
  }

  /** The same for what was there, and its own last moment. */
  @Test
  void whatIsSentWhileTheLastMomentPassesIsNotTaken() throws Exception {
    var file = upload("a.pdf");
    var last = end.plus(KEPT);
    clock.stopAt(last.minus(SECOND));
    comeBack();
    var answer =
        helper.whileOneWaits(HOLD, () -> send(file), () -> clock.stopAt(last.plus(SECOND)));
    answer.then().statusCode(401);
    assertThat(status()).isEqualTo("OPENED");
  }

  private Void onlyTheDeadlines() {
    deadlines.run(PracticeScope.of(practice.id()), clock.instant().plus(Duration.ofMinutes(1)));
    return null;
  }

  /** Both wait for the practice. What counts is the moment at which they get it, for both. */
  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void sendingAndExpiringAtTheSameMoment(boolean isSendFirst, boolean isInTime) throws Exception {
    var file = upload("a.pdf");
    var inTime = end.plus(KEPT).minus(SECOND);
    var late = end.plus(KEPT).plus(SECOND);
    clock.stopAt(inTime);
    comeBack();
    Callable<Object> send =
        () -> {
          clock.stopAt(inTime);
          return send(file).statusCode();
        };
    Callable<Object> expire =
        () -> {
          clock.stopAt(late);
          return onlyTheDeadlines();
        };
    var answers =
        helper.whileAllWait(
            HOLD,
            isSendFirst ? List.of(send, expire) : List.of(expire, send),
            () -> clock.stopAt(isInTime ? inTime : late));
    assertThat(answers.get(isSendFirst ? 0 : 1).get()).isEqualTo(isInTime ? 200 : 401);
    answers.get(isSendFirst ? 1 : 0).get();
    assertThat(status()).isEqualTo(isInTime ? "BEING_CHECKED" : "CLOSED EXPIRED");
  }

  /** The job found nothing to finish, and somebody began a file just before the end. */
  @Test
  void theJobSeesAFileThatWasBegunJustBeforeIt() throws Exception {
    var file = upload("a.pdf");
    clock.stopAt(end);
    beginsAt(file, end);
    helper.whileOneWaits(
        "SELECT 1 FROM transfers.signing_pack FOR UPDATE",
        this::onlyTheDeadlines,
        () -> beginsAt(file, end.minus(Duration.ofMillis(1))));
    assertThat(status()).isEqualTo("OPENED");
  }

  private void beginsAt(String file, Instant moment) {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.incoming_file SET started_at = '%s' WHERE id = '%s'\
        """
            .formatted(moment, file));
  }

  /** Only what was begun before the end can be finished. */
  @Test
  void aFileFromTheEndOnKeepsNothingOpen() {
    beginsAt(upload("a.pdf"), end);
    clock.stopAt(end);
    assertThat(state()).isEqualTo("EXPIRED");
    everyJobAt(end);
    assertClosed();
  }

  /**
   * Nobody can finish once the address was replaced, or confirmed again: that link never opens any
   * more. So its Request doesn't wait for the file, and Staff read that at once.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aFileBehindAReplacedLinkKeepsNothingOpen(boolean isReplaced) {
    upload("a.pdf");
    if (isReplaced) {
      practices.replaceAddress(practice, CLINIC.entry(), remember("new@middle.example"));
    } else {
      confirmAgain();
    }
    clock.stopAt(end.plusSeconds(1));
    assertThat(page().getString("linkTime.why")).isEqualTo("OVER");
    assertThat(listed("linkOver")).isEqualTo("true");
    everyJobAt(end.plusSeconds(1));
    assertThat(status()).isEqualTo("CLOSED EXPIRED");
  }

  /** Somebody phoned there again after an email had come back. */
  private void confirmAgain() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO transfers.renewed_mark (earlier_mark, later_mark)
          SELECT mark, gen_random_uuid() FROM transfers.directory_address WHERE entry_id = '%1$s';
        UPDATE transfers.directory_address SET mark = later_mark FROM transfers.renewed_mark
          WHERE entry_id = '%1$s' AND earlier_mark = mark\
        """
            .formatted(CLINIC.entry()));
  }

  // The names of files that weren't accepted

  /** One was refused before the end, and another one is there. */
  private String withARefusedOne() {
    var good = upload("a.pdf");
    refuse(upload(NAME));
    assertThat(names()).isEqualTo("1");
    return good;
  }

  @Test
  void theNamesGoWithTheLastFileThatIsRemoved() {
    var good = withARefusedOne();
    var second = upload("b.pdf");
    clock.stopAt(end.minus(SECOND));
    opened.post("/files/" + second + "/remove", null).then().statusCode(204);
    assertThat(names()).isEqualTo("1");
    clock.stopAt(end.plusSeconds(60));
    onlyTheDeadlines();
    assertThat(names()).isEqualTo("1");
    opened.post("/files/" + good + "/remove", null).then().statusCode(204);
    assertThat(names()).isEqualTo("0");
    assertThat(status()).isEqualTo("OPENED");
  }

  @Test
  void theNamesGoWithTheLastFileWhoseTimeIsOver() {
    withARefusedOne();
    clock.stopAt(end.plus(KEPT).plus(SECOND));
    removals.runDue();
    assertThat(names()).isEqualTo("0");
    assertThat(status()).isEqualTo("OPENED");
  }

  /** Nothing is closed then. */
  @Test
  void theNamesGoAlsoDuringASuspension() {
    refuse(upload(NAME));
    clock.stopAt(end.plusSeconds(60));
    practices.suspend(practice);
    everyJobAt(end.plus(Duration.ofHours(2)));
    assertThat(status()).isEqualTo("OPENED");
    assertThat(names()).isEqualTo("0");
  }

  /** One that begins before the end moves it, so somebody can still go on afterwards. */
  @Test
  void theNamesStayAsLongAsTheLinkCanWorkAgain() {
    refuse(upload(NAME));
    clock.stopAt(end.minusSeconds(60));
    practices.suspend(practice);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by)
        VALUES (gen_random_uuid(), '%s', 'SUSPENDED', 'Invented', '%s', gen_random_uuid())\
        """
            .formatted(practice.id(), clock.instant()));
    everyJobAt(end.plus(Duration.ofHours(2)));
    assertThat(names()).isEqualTo("1");
  }

  /** A suspension or a hold that begins now moves nothing, and nobody uploads during it. */
  @ParameterizedTest
  @ValueSource(strings = {"LOCKED", "ON_HOLD"})
  void whatStopsALinkStopsWhoeverFinishes(String what) {
    var file = upload("a.pdf");
    clock.stopAt(end.plusSeconds(60));
    if (what.equals("LOCKED")) {
      helper.asAdministrator(
          "UPDATE core.access_grant SET locked_at = '%s' WHERE id = '%s'"
              .formatted(clock.instant(), opened.link()));
    } else {
      practices.proposeAddress(practice, CLINIC.entry(), remember("new@middle.example"));
    }
    assertThat(state()).isEqualTo(what);
    send(file).then().statusCode(401);
    everyJobAt(end.plus(KEPT).plus(SECOND));
    assertThat(status()).isEqualTo("CLOSED EXPIRED");
  }

  // Each state of a Delivery when the time of the link ends

  /** STILL_CHECKED, and all of them pass. */
  @Test
  void aCheckGoesOnForAsLongAsItTakes() {
    var files = sent("a.pdf", NAME);
    everyJobAt(end);
    assertThat(state()).isEqualTo("WORKS");
    everyJobAt(end.plus(Duration.ofDays(3)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
    files.forEach(this::pass);
    everyJobAt(end.plus(Duration.ofDays(3)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** STILL_CHECKED, and none is accepted. The names go at once, and the Request in an hour. */
  @Test
  void aCheckThatFailsAfterTheEndEndsTheRequest() {
    var files = sent(NAME, "b.pdf");
    clock.stopAt(end.plus(Duration.ofMinutes(20)));
    files.forEach(this::refuse);
    deliveries.runDue();
    assertThat(status()).isEqualTo("OPENED");
    assertThat(state()).isEqualTo("EXPIRED");
    assertThat(names()).isEqualTo("0");
    opened.post("/files", null).then().statusCode(401);
    everyJobAt(end.plus(Duration.ofHours(2)));
    assertClosed();
    assertTold(true);
  }

  /** A question that is open: the others go on without it, and nothing takes its place. */
  @Test
  void aQuestionCanStillBeAnsweredByLeavingOut() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    refuse(files.get(1));
    everyJobAt(end.plus(Duration.ofMinutes(20)));
    var shown = files();
    assertThat(shown.getBoolean("timeOver")).isTrue();
    assertThat(shown.getString("answerBy")).isNotNull();
    opened
        .post("/files/take-back", null)
        .then()
        .statusCode(409)
        .body("code", equalTo("files-closed"));
    add("c.pdf", files.get(1)).then().statusCode(409).body("code", equalTo("files-closed"));
    assertThat(status()).isEqualTo("BEING_CHECKED");

    opened.post("/files/" + files.get(1) + "/leave-out", null).then().statusCode(200);
    assertThat(files().getString("answerBy")).isNull();
    everyJobAt(end.plus(Duration.ofDays(4)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** The same, and nobody answers in the three days that somebody has. */
  @Test
  void aQuestionWithoutAnAnswerEndsTheRequest() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    refuse(files.get(1));
    var last = clock.instant().plus(Duration.ofHours(72));
    everyJobAt(last.minus(SECOND));
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(names()).isEqualTo("1");
    everyJobAt(last);
    everyJobAt(last);
    assertClosed();
    assertTold(true);
  }

  /** Nobody can say that a check that never ends is over, so its own last day does. */
  @Test
  void aCheckThatNeverEndsEndsTheRequestAfterItsSevenDays() {
    sent("a.pdf", NAME);
    var start = clock.instant();
    everyJobAt(start.plus(Duration.ofDays(7)).minus(SECOND));
    assertThat(status()).isEqualTo("BEING_CHECKED");
    everyJobAt(start.plus(Duration.ofDays(7)));
    everyJobAt(start.plus(Duration.ofDays(7)));
    assertClosed();
    assertTold(true);
  }

  /** Taken back before the end, so it is a draft: the others can be sent, without another. */
  @Test
  void whatWasTakenBackBeforeCanBeSentWithoutTheRefusedOne() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    refuse(files.get(1));
    opened.post("/files/take-back", null).then().statusCode(200);
    clock.stopAt(end);
    assertThat(state()).isEqualTo("WORKS");
    add("c.pdf", files.get(1)).then().statusCode(409).body("code", equalTo("files-closed"));
    opened.post("/files/" + files.get(1) + "/leave-out", null).then().statusCode(200);
    send(files.get(0)).then().statusCode(200);
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** None was accepted before the end, and nobody added another: nothing is left to finish. */
  @Test
  void whatCameBackBeforeTheEndIsNothingToFinish() {
    var files = sent(NAME);
    refuse(files.getFirst());
    deliveries.runDue();
    assertThat(status()).isEqualTo("OPENED");
    assertThat(names()).isEqualTo("1");
    clock.stopAt(end);
    assertThat(state()).isEqualTo("EXPIRED");
    everyJobAt(end);
    assertClosed();
  }

  /** One of a draft is refused after the end, and it was the last. Its name goes with it. */
  @Test
  void theLastFileOfADraftIsRefusedAfterTheEnd() {
    var file = upload(NAME);
    clock.stopAt(end.plusSeconds(60));
    refuse(file);
    assertThat(state()).isEqualTo("EXPIRED");
    assertThat(names()).isEqualTo("0");
    everyJobAt(clock.instant());
    assertClosed();
    assertTold(false);
  }

  // A file that somebody must look at, when the time of the link ends

  /** In a draft: whoever looks at it can still say yes and send it. */
  @Test
  void aQuestionInADraftCanStillBeAnswered() {
    var good = upload("a.pdf");
    var asked = upload(NAME);
    ask(asked);
    everyJobAt(end.plus(Duration.ofMinutes(20)));
    assertThat(files().getList("files.state")).containsExactly("CHECKING", "QUESTION");
    send(good, asked).then().statusCode(409).body("code", equalTo("files-waiting"));
    answer(asked, true).then().statusCode(200).body("timeOver", equalTo(true));
    opened.post("/files/" + asked + "/ask-again", null).then().statusCode(200);
    answer(asked, true).then().statusCode(200);
    send(List.of(asked), good, asked).then().statusCode(200);
    everyJobAt(end.plus(Duration.ofDays(2)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** In a draft: after a "no" to the last one, nothing is left to finish, and no name either. */
  @Test
  void aNoToTheLastFileOfADraftEndsIt() {
    refuse(upload(NAME));
    var first = upload("b.pdf");
    var second = upload(NAME);
    ask(first);
    ask(second);
    clock.stopAt(end.plusSeconds(60));
    answer(first, false).then().statusCode(200).body("files", hasSize(1));
    assertThat(names()).isEqualTo("2");
    add("c.pdf", first).then().statusCode(409).body("code", equalTo("files-closed"));
    answer(second, false).then().statusCode(200).body("files", empty());
    assertThat(names()).isEqualTo("0");
    assertThat(state()).isEqualTo("EXPIRED");
    opened.post("/files", null).then().statusCode(401);
    everyJobAt(clock.instant());
    assertClosed();
    assertTold(false);
  }

  /** In a draft: a question that nobody answers keeps nothing longer than any other file. */
  @Test
  void aQuestionInADraftWithoutAnAnswerKeepsNothing() {
    ask(upload(NAME));
    var last = end.plus(KEPT);
    everyJobAt(last.minus(SECOND));
    assertThat(status()).isEqualTo("OPENED");
    everyJobAt(last.plus(SECOND));
    assertClosed();
    assertTold(false);
  }

  /** What was sent goes on after a yes, and after a "no" when another file is there. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aQuestionAboutWhatWasSentCanStillBeAnswered(boolean isTheirs) {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    ask(files.get(1));
    var last = clock.instant().plus(Duration.ofHours(72));
    everyJobAt(last.minus(SECOND));
    assertThat(status()).isEqualTo("BEING_CHECKED");
    comeBack();
    answer(files.get(1), isTheirs)
        .then()
        .statusCode(200)
        .body("timeOver", equalTo(true))
        .body("files", hasSize(isTheirs ? 2 : 1));
    if (!isTheirs) {
      opened.post("/files/" + files.get(1) + "/leave-out", null).then().statusCode(200);
    }
    everyJobAt(end.plus(Duration.ofDays(4)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
    assertThat(names()).isEqualTo("0");
  }

  /** The last of what was sent is somebody else's: whoever said so needs no email about it. */
  @Test
  void aNoToTheLastFileThatWasSentEndsTheRequest() {
    var files = sent(NAME, "b.pdf");
    refuse(files.get(1));
    ask(files.get(0));
    clock.stopAt(end.plus(Duration.ofMinutes(20)));
    answer(files.get(0), false).then().statusCode(200).body("files", empty());
    assertThat(status()).isEqualTo("OPENED");
    assertThat(state()).isEqualTo("EXPIRED");
    assertThat(names()).isEqualTo("0");
    everyJobAt(clock.instant());
    assertClosed();
    assertTold(false);
  }

  /** Nobody answers in the three days that somebody has, so all of them go. */
  @Test
  void aQuestionAboutWhatWasSentWithoutAnAnswerEndsTheRequest() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    ask(files.get(1));
    var last = clock.instant().plus(Duration.ofHours(72));
    everyJobAt(last.minus(SECOND));
    assertThat(status()).isEqualTo("BEING_CHECKED");
    everyJobAt(last);
    everyJobAt(last);
    assertClosed();
    assertTold(true);
  }

  /** Nobody can answer while the address is on hold, so that time doesn't count. */
  @Test
  void theTimeForAnAnswerStandsStillDuringAHold() {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    ask(files.get(1));
    var last = clock.instant().plus(Duration.ofHours(72));
    clock.stopAt(end.plusSeconds(60));
    practices.proposeAddress(practice, CLINIC.entry(), remember("new@middle.example"));
    // Nobody has decided about the proposal yet, which waits for three days.
    everyJobAt(last.plus(Duration.ofMinutes(20)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
    practices.takeBackAddress(CLINIC.entry());
    everyJobAt(last.plus(Duration.ofHours(2)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
    comeBack();
    answer(files.get(1), true).then().statusCode(200);
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** What was sent is stopped after the end: it can be sent again, and isn't kept for ever. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatIsStoppedAfterTheEndCanBeSentAgain(boolean isSentAgain) {
    var files = sent("a.pdf", NAME);
    pass(files.get(0));
    ask(files.get(1));
    clock.stopAt(end.plusSeconds(60));
    cancel()
        .then()
        .statusCode(200)
        .body("open", equalTo(true))
        .body("timeOver", equalTo(true))
        .body("files.state", contains("PASSED", "QUESTION"));
    add("c.pdf", null).then().statusCode(409).body("code", equalTo("files-closed"));
    var last = clock.instant().plus(Duration.ofHours(24));
    everyJobAt(last.minus(SECOND));
    assertThat(status()).isEqualTo("OPENED");
    if (isSentAgain) {
      comeBack();
      answer(files.get(1), true).then().statusCode(200);
      send(List.of(files.get(1)), files.get(0), files.get(1)).then().statusCode(200);
      everyJobAt(last.plus(Duration.ofDays(2)));
      assertThat(status()).isEqualTo("BEING_CHECKED");
      return;
    }
    everyJobAt(last.plus(SECOND));
    assertClosed();
    assertTold(false);
  }

  /** One of several can go after the end, and the last one only with all that was sent. */
  @Test
  void oneOfWhatWasSentCanStillBeRemoved() {
    var files = sent("a.pdf", NAME);
    files.forEach(this::pass);
    clock.stopAt(end.plusSeconds(60));
    opened.post("/files/" + files.get(1) + "/remove", null).then().statusCode(204);
    opened
        .post("/files/" + files.get(0) + "/remove", null)
        .then()
        .statusCode(409)
        .body("code", equalTo("last-file"));
    everyJobAt(end.plus(Duration.ofDays(2)));
    assertThat(status()).isEqualTo("BEING_CHECKED");
  }

  /** With a later end, a question is as it was, and others can be added again. */
  @Test
  void aLaterEndLeavesAQuestionOpen() {
    var asked = sent(NAME).getFirst();
    ask(asked);
    staffExtend().then().statusCode(409);
    cancel().then().statusCode(200);
    staffExtend().then().statusCode(204);
    everyJobAt(end.plusSeconds(60));
    assertThat(status()).isEqualTo("OPENED");
    var shown = files();
    assertThat(shown.getBoolean("timeOver")).isFalse();
    assertThat(shown.getList("files.state")).containsExactly("QUESTION");
    add("b.pdf", null).then().statusCode(200);
    answer(asked, true).then().statusCode(200);
  }

  /** 7.1: the form that a Patient signs by email has its own end, and isn't an Upload Link. */
  @Test
  void aFormThatWaitsForItsSignatureIsNotTouched() {
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, made_by,
          made_at, expires_at)
        SELECT gen_random_uuid(), practice_id, 'SIGN_BY_EMAIL', gen_random_uuid(),
          sha256('invented'), made_by, made_at, expires_at + interval '1 day'
        FROM core.access_grant WHERE id = '%s'\
        """
            .formatted(opened.link()));
    var form = "SELECT g::text FROM core.access_grant g WHERE token_hash = sha256('invented')";
    var before = helper.asAdministrator(form);
    everyJobAt(end.minus(Duration.ofDays(1)));
    everyJobAt(end);
    assertThat(status()).isEqualTo("CLOSED EXPIRED");
    assertThat(helper.asAdministrator(form)).isEqualTo(before).hasSize(1);
  }
}
