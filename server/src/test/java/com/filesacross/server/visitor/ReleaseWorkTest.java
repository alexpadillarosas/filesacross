package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.TestSender.files;
import static com.filesacross.server.testing.TestSender.leaveOut;
import static com.filesacross.server.testing.TestSender.send;
import static com.filesacross.server.testing.TestUploads.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.email.Template;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.LateAlert;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.files.ScanWork;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestRecords;
import com.filesacross.server.testing.TestRecords.Crash;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ArrivalNotices;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.DeliveryWork;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.Receipts;
import com.filesacross.transfers.requests.ReleaseWork;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.SentForms;
import com.filesacross.transfers.requests.Status;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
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
import org.postgresql.util.PSQLException;

/** How what passed every check gets to the practice: all of it or nothing (Story 4.6, FR-19). */
@ServerTest
class ReleaseWorkTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000da"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final Asked SURGERY =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000db"),
          "Zebra Surgery",
          "Lithgow",
          "0255505050",
          "GGG-GGH");

  private static final String NAME = remember("Zoë invented release.zip");
  private static final String INNER = remember("Zoë/inner release.exe");

  /** Longer than one run may keep others away. */
  private static final Duration RUN_OVER =
      ReleaseWork.longestOwned(TestRecords.LONGEST).plusMinutes(1);

  /** As long as the original of a released file stays. */
  private static final Duration KEPT = Duration.ofHours(1);

  private static final Duration FIRST_PAUSE = Duration.ofMinutes(1);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestUploads store;
  @Inject TestRecords records;
  @Inject TestSender sender;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject ScanWork scans;
  @Inject RemovalWork removals;
  @Inject DeliveryWork deliveries;
  @Inject LinkDeadlines deadlines;
  @Inject ReleaseWork releases;
  @Inject ReleasedFiles releasedFiles;
  @Inject IncomingFiles incoming;
  @Inject Receipts receipts;
  @Inject ArrivalNotices arrivals;
  @Inject History events;
  @Inject LateAlert alerts;
  @Inject Gate gate;
  @Inject SentForms forms;
  @Inject EmailWorker emails;
  @Inject FileStore receiptStore;
  @Inject Outbox outbox;
  @Inject EmailSender sending;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;

  private Practice practice;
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
    address =
        one(
            "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                .formatted(CLINIC.entry()));
    helper.asAdministrator("TRUNCATE core.history, core.email");
    SentEmails.clear();
    sender.clear();
    records.clear();
  }

  /** Whatever a test did. */
  @AfterEach
  void nothingPrivateIsInTheHistoryOrAnEmail() {
    failNoMore();
    clock.runNormally();
    // Every test begins in the same minute, and one address may call only so often in one. In
    // another minute, the counting begins again.
    Sites.on(Sites.VISITOR_HOST).get("/api/visitor/nothing");
    sender.clear();
    records.clear();
    var left = new ArrayList<>(helper.asAdministrator("SELECT h::text FROM core.history h"));
    left.addAll(helper.asAdministrator("SELECT e::text FROM core.email e"));
    SentEmails.all().forEach(email -> left.add(email.toString() + email.text()));
    assertThat(String.join("\n", left))
        .doesNotContain("invented release", "inner release", OpenedRequests.PATIENT);
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String count(String table) {
    return one("SELECT count(*) FROM " + table);
  }

  private List<String> sentBy(Opened by, int count) {
    var files =
        IntStream.range(0, count).mapToObj(at -> sender.upload(by, at + " " + NAME)).toList();
    send(by, files.toArray(String[]::new)).then().statusCode(200);
    return files;
  }

  private void pass(List<String> files) {
    files.forEach(file -> sender.check(file, Compared.MATCHED));
  }

  /** Sent, and each one has passed everything. */
  private List<String> ready(int count) {
    var files = sentBy(opened, count);
    pass(files);
    return files;
  }

  private UUID storedName(String file) {
    return UUID.fromString(
        one("SELECT stored_name FROM core.incoming_file WHERE id = '%s'".formatted(file)));
  }

  private List<UUID> storedNames(List<String> files) {
    return files.stream().map(this::storedName).toList();
  }

  private String status(Opened of) {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(of.request()));
  }

  private String stateOf(String file) {
    return one("SELECT state FROM core.incoming_file WHERE id = '%s'".formatted(file));
  }

  private String deliveryOf(Opened of) {
    return one("SELECT id FROM transfers.delivery WHERE request_id = '%s'".formatted(of.request()));
  }

  private String releaseOf(Opened of) {
    return one(
        """
        SELECT concat_ws(' ', released_at IS NOT NULL, left_out, copying_since IS NOT NULL,
          copy_run IS NOT NULL, copy_until IS NOT NULL, copy_next_at IS NOT NULL)
        FROM transfers.delivery WHERE request_id = '%s'\
        """
            .formatted(of.request()));
  }

  private List<String> history(Opened of) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(of.request()));
  }

  /** Of the practice, where whatever it asks for arrives. */
  private static final String INBOX = "checked@clinic.example";

  private static final String ARRIVALS = "core.email WHERE template = 'RECORD_ARRIVED'";

  private static final String RECEIPTS = "core.email WHERE template LIKE 'SENDING_RECEIPT%'";

  /** All that one release does, and only once. */
  private void assertReleased(Opened of, List<String> files, String leftOut) {
    assertThat(status(of)).isEqualTo("RECEIVED");
    assertThat(releaseOf(of)).isEqualTo("t {" + leftOut + "} f f f f");
    assertThat(files).allSatisfy(file -> assertThat(stateOf(file)).isEqualTo("PASSED"));
    assertThat(records.names()).containsAll(storedNames(files));
    assertThat(count("transfers.receipt WHERE request_id = '%s'".formatted(of.request())))
        .isEqualTo("1");
    assertThat(count("%s AND about_id = '%s'".formatted(RECEIPTS, deliveryOf(of)))).isEqualTo("1");
    assertThat(history(of))
        .filteredOn(line -> line.startsWith("FILES_RECEIVED"))
        .containsExactly(
            "FILES_RECEIVED JOB {\"FILES\": %d, \"NUMBER\": %d}"
                .formatted(files.size(), leftOut.isEmpty() ? 0 : leftOut.split(",").length));
    assertThat(history(of))
        .filteredOn(line -> line.startsWith("REQUEST_STATUS_CHANGED"))
        .last()
        .asString()
        .contains("RECEIVED");
    // With everything there, the link ends. Otherwise it is there for what is missing.
    assertThat(
            one(
                "SELECT concat_ws(' ', ended_at IS NOT NULL, adding_from IS NOT NULL) FROM core.access_grant WHERE id = '%s'"
                    .formatted(of.link())))
        .isEqualTo(leftOut.isEmpty() ? "t f" : "f t");
  }

  /** No file, no status, no receipt and no email. A file that was only begun isn't a receipt. */
  private void assertNothingIsReleased(Opened of) {
    assertThat(status(of)).isNotEqualTo("RECEIVED");
    assertThat(releaseOf(of)).startsWith("f ");
    assertThat(
            count(
                "core.incoming_file WHERE state = 'PASSED' AND subject_id = '%s'"
                    .formatted(deliveryOf(of))))
        .isEqualTo("0");
    assertThat(count("transfers.receipt WHERE request_id = '%s'".formatted(of.request())))
        .isEqualTo("0");
    assertThat(
            count(
                "core.stored_file WHERE purpose = 'RECEIPT' AND state = 'STORED'"
                    + " AND subject_id = '%s'".formatted(deliveryOf(of))))
        .isEqualTo("0");
    assertThat(count("%s AND about_id = '%s'".formatted(RECEIPTS, deliveryOf(of)))).isEqualTo("0");
    assertThat(history(of)).noneMatch(line -> line.startsWith("FILES_RECEIVED"));
  }

  private void assertNoCopyIsLeft(Opened of) {
    assertThat(records.names()).isEmpty();
    assertThat(releaseOf(of)).startsWith("f f f f");
  }

  private ReleaseWork anotherServer() {
    return new ReleaseWork(
        transactions, releasedFiles, receipts, arrivals, lifecycle, events, alerts, gate, clock);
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

  private void fail(String table, String change, String when) {
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_failure BEFORE %s ON %s
          FOR EACH ROW WHEN (%s) EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(change, table, when));
  }

  private void failNoMore() {
    helper.asAdministrator("DROP FUNCTION IF EXISTS transfers.invented_failure CASCADE");
  }

  // RELEASE

  @ParameterizedTest
  @ValueSource(ints = {1, 4})
  void everythingOfADeliveryIsReleasedTogether(int count) {
    var files = ready(count);
    assertNothingIsReleased(opened);
    clock.forward(Duration.ofMinutes(1));
    releases.runDue();
    assertReleased(opened, files, "");
    // Each one once, under the name that it had before.
    assertThat(records.copied()).containsExactlyInAnyOrderElementsOf(storedNames(files));
    assertThat(records.removed()).isEmpty();
    // The link opens nothing any more, and its page is over.
    opened.post("/files", null).then().statusCode(401);
    assertThat(status(other)).isEqualTo("OPENED");

    // What arrived is removed, and what the practice has isn't.
    assertThat(store.countFiles()).isEqualTo(count);
    clock.forward(KEPT.minusSeconds(1));
    removals.runDue();
    assertThat(store.countFiles()).isEqualTo(count);
    clock.forward(Duration.ofSeconds(1));
    removals.runDue();
    assertThat(store.countFiles()).isZero();
    assertThat(records.names()).hasSize(count);
    assertThat(count("core.incoming_file WHERE original_gone_at IS NOT NULL AND next_try IS NULL"))
        .isEqualTo("" + count);

    // Nothing of it ever happens again.
    clock.forward(Duration.ofDays(1));
    releases.runDue();
    anotherServer().runDue();
    removals.runDue();
    deliveries.runDue();
    assertReleased(opened, files, "");
    assertThat(records.copied()).hasSize(count);
  }

  /** AD-4: neither keeps back what was sent before. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.practice_product SET switched_on = false",
        // New details that nobody checked yet.
        "INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox,"
            + " practice_id) SELECT gen_random_uuid(), max(version) + 1, 'Changed Since',"
            + " max(abn), '0255501177', max(reply_inbox), practice_id FROM core.practice_identity"
            + " GROUP BY practice_id"
      })
  void withoutTheProductOrAPracticeCheckItGoesOn(String what) {
    var files = ready(2);
    helper.asAdministrator("SET LOCAL session_replication_role = replica; " + what);
    releases.runDue();
    assertReleased(opened, files, "");
  }

  /** Not days later: the answer was the last thing that it waited for. */
  @Test
  void theLastAnswerReleasesItWithTheNextRun() {
    var files = sentBy(opened, 2);
    pass(files.subList(0, 1));
    sender.check(files.get(1), Compared.NOT_FOUND);
    releases.runDue();
    assertNothingIsReleased(opened);
    opened
        .post(
            "/files/" + files.get(1) + "/confirm", Map.of("theirs", true, "name", TestSender.NAME))
        .then()
        .statusCode(200);
    releases.runDue();
    assertReleased(opened, files, "");
  }

  // ONE_WAITS, QUESTION_OPEN

  @ParameterizedTest
  @ValueSource(strings = {"SCANNING", "CHECKING", "NEEDS_CONFIRMATION", "REFUSED", "NOT_THEIRS"})
  void oneThatWaitsKeepsAllOthersBack(String state) {
    var files = sentBy(opened, 3);
    pass(files.subList(0, 2));
    var last = files.get(2);
    switch (state) {
      case "CHECKING" -> sender.scan(last);
      case "NEEDS_CONFIRMATION" -> sender.check(last, Compared.NOT_FOUND);
      case "REFUSED" -> sender.check(last, new Answer.Refused(RefusedWhy.PASSWORD, INNER));
      case "NOT_THEIRS" -> {
        sender.check(last, Compared.NOT_FOUND);
        opened.post("/files/" + last + "/confirm", Map.of("theirs", false)).then().statusCode(200);
      }
      default -> {}
    }
    for (var hour = 0; hour < 3; hour++) {
      releases.runDue();
      clock.forward(Duration.ofHours(1));
    }
    assertNothingIsReleased(opened);
    assertThat(records.copied()).isEmpty();
    assertNoCopyIsLeft(opened);
  }

  @Test
  void aDraftIsNeverReleased() {
    pass(List.of(sender.upload(opened, NAME)));
    releases.runDue();
    assertNothingIsReleased(opened);
    assertThat(records.copied()).isEmpty();
  }

  // CHANGES_LATE

  /** What can end or stop a release, as it really happens. */
  private void happens(String what, List<String> files) {
    switch (what) {
      case "WITHDRAWN" -> close(ClosedReason.WITHDRAWN);
      case "CLOSED" -> close(ClosedReason.CLOSED_BY_STAFF);
      case "CANCELLED" ->
          opened
              .post("/files/cancel", Map.of("sentAt", files(opened).getString("sent.at")))
              .then()
              .statusCode(200);
      case "SUSPENDED" -> suspend();
      case "HELD" -> practices.proposeAddress(practice, CLINIC.entry(), "new@middle.example");
      case "APPROVAL" -> helper.asAdministrator(TwoPractices.MARKED);
      case "REPLACED" -> practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
      case "VIRUS" -> {
        sender.say(files.getFirst(), "THREATS_FOUND");
        scans.runDue();
      }
      case "ONE_ENDS" -> {
        // Without a question about it, which no program of ours does.
        helper.asAdministrator(
            """
            UPDATE core.incoming_file SET state = 'REMOVING', name = NULL, removing_since = '%1$s',
              next_try = '%1$s' WHERE id = '%2$s'\
            """
                .formatted(clock.instant(), files.getFirst()));
      }
      default -> throw new IllegalArgumentException(what);
    }
  }

  static Stream<Arguments> lateChanges() {
    return Stream.of(
            "WITHDRAWN",
            "CLOSED",
            "CANCELLED",
            "SUSPENDED",
            "HELD",
            "APPROVAL",
            "REPLACED",
            "VIRUS",
            "ONE_ENDS")
        .flatMap(what ->
            Stream.of("BEFORE_COPY_1", "AFTER_COPY_1", "AFTER_COPY_3")
                .map(when -> Arguments.of(what, when)));
  }

  /** Between every two steps: nothing is released, and no copy stays. */
  @ParameterizedTest
  @MethodSource("lateChanges")
  void whatChangesWhileItIsCopiedStopsAllOfIt(String what, String when) {
    var files = ready(3);
    Runnable change = () -> happens(what, files);
    var number = Integer.parseInt(when.substring(when.length() - 1));
    if (when.startsWith("BEFORE")) {
      records.beforeCopy(number, change);
    } else {
      records.afterCopy(number, change);
    }
    releases.runDue();
    // What is ended for good stops the copies at once. Anything else can be over by the last one.
    assertThat(records.copied())
        .hasSize(List.of("WITHDRAWN", "CLOSED", "CANCELLED").contains(what) ? number : 3);
    assertNothingIsReleased(opened);
    assertNoCopyIsLeft(opened);
  }

  private List<String> told() {
    return helper.asAdministrator(
        "SELECT body FROM core.email WHERE template = 'SCANS_LATE' ORDER BY id");
  }

  /** The original is gone because nobody wants the file, and not because somebody changed it. */
  @ParameterizedTest
  @ValueSource(strings = {"WITHDRAWN", "VIRUS", "ONE_ENDS"})
  void whatWasRightlyDeletedMeanwhileIsNoReasonForAnAlert(String what) {
    var files = ready(3);
    records.beforeCopy(
        1,
        () -> {
          happens(what, files);
          removals.runDue();
          assertThat(store.countFiles()).isEqualTo(what.equals("WITHDRAWN") ? 0 : 2);
        });
    releases.runDue();
    assertNothingIsReleased(opened);
    assertNoCopyIsLeft(opened);
    assertThat(count("core.file_alert")).isEqualTo("0");
    assertThat(count("core.refused_file WHERE why = 'NOT_SCANNABLE'")).isEqualTo("0");
    clock.forward(Duration.ofHours(1));
    removals.runDue();
    clock.forward(Duration.ofDays(1));
    scans.runDue();
    assertThat(told()).isEmpty();
  }

  /**
   * The same between the third and the last step: the change is there as soon as the receipt is
   * begun.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = NEW.practice_id",
        "UPDATE transfers.directory_entry SET needs_approval = true",
        "UPDATE transfers.directory_address SET problem = 'RETURNED'",
        "UPDATE transfers.directory_address SET mark = gen_random_uuid()",
        """
        UPDATE core.incoming_file SET state = 'REMOVING', name = NULL, removing_since = now(),
          next_try = now() WHERE id = (SELECT min(id::text)::uuid FROM core.incoming_file)\
        """,
        """
        UPDATE core.incoming_file SET etag = 'another'
          WHERE id = (SELECT min(id::text)::uuid FROM core.incoming_file)\
        """,
        """
        INSERT INTO core.refused_file (id, practice_id, subject_id, name, size, why, refused_at)
          SELECT gen_random_uuid(), practice_id, subject_id, 'Invented.pdf', 3, 'VIRUS', now()
          FROM core.incoming_file LIMIT 1\
        """,
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN'"
      })
  void whatChangesAtTheLastMomentStopsAllOfIt(String change) {
    ready(3);
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          SECURITY DEFINER SET session_replication_role = replica
          AS $$ BEGIN %s; RETURN NEW; END $$;
        CREATE TRIGGER invented_failure AFTER INSERT ON core.stored_file
          FOR EACH ROW WHEN (NEW.purpose = 'RECEIPT') EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(change));
    releases.runDue();
    assertThat(records.copied()).hasSize(3);
    assertThat(count("core.stored_file WHERE purpose = 'RECEIPT'")).isEqualTo("1");
    assertNothingIsReleased(opened);
    assertNoCopyIsLeft(opened);
    // What was stored of the receipt goes like every file that nobody kept.
    assertThat(count("core.stored_file WHERE purpose = 'RECEIPT' AND delete_at IS NOT NULL"))
        .isEqualTo("1");
  }

  /** The receipt would say something that isn't so any more, so it is written again. */
  @Test
  void aNewNameWhileTheReceiptIsWrittenIsInTheReceipt() {
    var files = ready(1);
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          SECURITY DEFINER SET session_replication_role = replica
          AS $$ BEGIN UPDATE transfers.directory_entry SET name = 'Renamed Clinic'
            WHERE id = '%s'; RETURN NEW; END $$;
        CREATE TRIGGER invented_failure AFTER INSERT ON core.stored_file
          FOR EACH ROW WHEN (NEW.purpose = 'RECEIPT') EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(CLINIC.entry()));
    releases.runDue();
    assertReleased(opened, files, "");
    assertThat(one("SELECT body FROM " + RECEIPTS)).startsWith("Renamed Clinic sent files to ");
    assertThat(receiptText()).contains("Renamed Clinic sent files to ");
    // The first one was never kept.
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM core.stored_file WHERE purpose = 'RECEIPT' ORDER BY state"))
        .containsExactly("STORED", "STORING");
  }

  /** A hold that ends at once doesn't wait for a quarter of an hour. */
  @Test
  void afterALateChangeIsOverItIsReleased() {
    var files = ready(2);
    records.afterCopy(1, () -> suspend());
    releases.runDue();
    assertNoCopyIsLeft(opened);
    endSuspension();
    releases.runDue();
    assertReleased(opened, files, "");
  }

  // CRASH

  /** A stop of the whole server before and after every single file. */
  @ParameterizedTest
  @CsvSource({"true, 1", "false, 1", "true, 2", "false, 2", "true, 3", "false, 3"})
  void afterAStopEverythingIsReleasedOrNothing(boolean isBefore, int number) {
    var files = ready(3);
    Runnable crash =
        () -> {
          throw new Crash();
        };
    if (isBefore) {
      records.beforeCopy(number, crash);
    } else {
      records.afterCopy(number, crash);
    }
    assertThatThrownBy(releases::runDue).isInstanceOf(Crash.class);
    assertNothingIsReleased(opened);
    // It is known that copies can be there.
    assertThat(releaseOf(opened)).isEqualTo("f t t t f");
    // The next server can't know yet that nobody works on it any more.
    anotherServer().runDue();
    assertNothingIsReleased(opened);
    clock.forward(RUN_OVER);
    anotherServer().runDue();
    assertReleased(opened, files, "");
    assertThat(records.names()).containsExactlyInAnyOrderElementsOf(storedNames(files));
  }

  /** The server stopped while it was copying, and then the request was withdrawn. */
  @Test
  void afterAStopNoCopyIsLeftOfWhatIsNotReleasedAnyMore() {
    ready(3);
    records.afterCopy(
        2,
        () -> {
          throw new Crash();
        });
    assertThatThrownBy(releases::runDue).isInstanceOf(Crash.class);
    close(ClosedReason.WITHDRAWN);
    assertThat(records.names()).hasSize(2);
    clock.forward(RUN_OVER);
    anotherServer().runDue();
    assertNothingIsReleased(opened);
    assertNoCopyIsLeft(opened);
  }

  /** The receipt is in the store, and nothing says yet that the practice has the files. */
  @Test
  void afterAStopBetweenTheReceiptAndTheReleaseThereIsOneReceipt() {
    var files = ready(2);
    var vault =
        new FileVault(transactions, receiptStore, outbox, gate, clock) {
          @Override
          public void store(NewFile file) {
            super.store(file);
            throw new Crash();
          }
        };
    var crashing =
        new ReleaseWork(
            transactions,
            releasedFiles,
            new Receipts(outbox, vault, events, clock),
            arrivals,
            lifecycle,
            events,
            alerts,
            gate,
            clock);
    assertThatThrownBy(crashing::runDue).isInstanceOf(Crash.class);
    assertNothingIsReleased(opened);
    assertThat(records.names()).hasSize(2);
    clock.forward(RUN_OVER);
    anotherServer().runDue();
    assertReleased(opened, files, "");
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM core.stored_file WHERE purpose = 'RECEIPT' ORDER BY state"))
        .containsExactly("STORED", "STORING");
  }

  /** And it stopped again while the copies were deleted. */
  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3})
  void afterAStopWhileCopiesAreDeletedTheRestGoesToo(int number) {
    ready(3);
    records.afterCopy(3, () -> close(ClosedReason.WITHDRAWN));
    records.beforeRemoval(
        number,
        () -> {
          throw new Crash();
        });
    assertThatThrownBy(releases::runDue).isInstanceOf(Crash.class);
    assertThat(records.names()).hasSize(4 - number);
    clock.forward(RUN_OVER);
    anotherServer().runDue();
    assertNothingIsReleased(opened);
    assertNoCopyIsLeft(opened);
  }

  /** Each thing that a release writes down. A fault in any of them undoes all of it. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "transfers.delivery | UPDATE | NEW.copying_since IS NOT NULL",
        "transfers.delivery | UPDATE | NEW.released_at IS NOT NULL",
        "core.stored_file | INSERT | NEW.purpose = 'RECEIPT'",
        "core.stored_file | UPDATE | NEW.purpose = 'RECEIPT'",
        "core.incoming_file | UPDATE | NEW.state = 'PASSED'",
        "transfers.request | UPDATE | NEW.status = 'RECEIVED'",
        "core.access_grant | UPDATE | NEW.ended_at IS NOT NULL",
        "core.history | INSERT | NEW.type = 'REQUEST_STATUS_CHANGED'",
        "core.history | INSERT | NEW.type = 'FILES_RECEIVED'",
        "transfers.receipt | INSERT | true",
        "core.email | INSERT | NEW.template = 'SENDING_RECEIPT'",
        "core.email | INSERT | NEW.template = 'RECORD_ARRIVED'"
      })
  void aFaultUndoesAllOfItAndTheNextRunFindsIt(String table, String change, String when) {
    var files = ready(3);
    fail(table, change, when);
    releases.runDue();
    assertNothingIsReleased(opened);
    assertThat(files).allSatisfy(file -> assertThat(stateOf(file)).isEqualTo("CLEARED"));
    assertThat(count(ARRIVALS)).isEqualTo("0");
    opened.post("/files", null).then().statusCode(200);
    failNoMore();
    clock.forward(FIRST_PAUSE);
    releases.runDue();
    assertReleased(opened, files, "");
    assertThat(count(ARRIVALS)).isEqualTo("1");
  }

  /** The last of the files fails, after the others were written down. */
  @Test
  void aFaultAtTheLastFileReleasesNoneOfThem() {
    var files = ready(3);
    fail(
        "core.incoming_file",
        "UPDATE",
        "NEW.state = 'PASSED' AND NEW.id = '%s'"
            .formatted(files.stream().max(String::compareTo).orElseThrow()));
    releases.runDue();
    assertNothingIsReleased(opened);
    assertThat(files).allSatisfy(file -> assertThat(stateOf(file)).isEqualTo("CLEARED"));
  }

  // One run at a time

  /** Two servers at the same moment. */
  @Test
  void twoServersReleaseItOnce() throws Exception {
    var files = ready(2);
    Callable<Void> first =
        () -> {
          releases.runDue();
          return null;
        };
    Callable<Void> second =
        () -> {
          anotherServer().runDue();
          return null;
        };
    for (var one :
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            List.of(first, second),
            () -> {})) {
      one.get();
    }
    assertReleased(opened, files, "");
    assertThat(records.copied()).hasSize(2);
    assertThat(count(ARRIVALS)).isEqualTo("1");
  }

  /** While one still deletes the copies, another one may not release them. */
  @Test
  void nobodyReleasesWhatSomebodyElseIsDeleting() {
    var files = ready(2);
    records.afterCopy(2, this::suspend);
    records.beforeRemoval(
        2,
        () -> {
          endSuspension();
          anotherServer().runDue();
        });
    releases.runDue();
    assertNothingIsReleased(opened);
    assertNoCopyIsLeft(opened);
    releases.runDue();
    assertReleased(opened, files, "");
  }

  /** One that was away for longer than its time finds that it was done, and deletes nothing. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whoeverComesBackTooLateChangesNothing(boolean isAfterTheLastCopy) {
    var files = ready(2);
    records.afterCopy(
        isAfterTheLastCopy ? 2 : 1,
        () -> {
          clock.forward(RUN_OVER);
          anotherServer().runDue();
          assertReleased(opened, files, "");
        });
    releases.runDue();
    releases.runDue();
    assertReleased(opened, files, "");
    assertThat(records.removed()).isEmpty();
    // Two by the other one.
    assertThat(records.copied()).hasSize(isAfterTheLastCopy ? 4 : 3);
  }

  /** The last step asks by itself too: the time can be over while the receipt is stored. */
  @Test
  void whoeverIsOvertakenInTheLastStepReleasesNothing() {
    var files = ready(2);
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          SECURITY DEFINER SET session_replication_role = replica
          AS $$ BEGIN UPDATE transfers.delivery SET copy_run = gen_random_uuid()
            WHERE id = NEW.subject_id; RETURN NEW; END $$;
        CREATE TRIGGER invented_failure AFTER INSERT ON core.stored_file
          FOR EACH ROW WHEN (NEW.purpose = 'RECEIPT') EXECUTE FUNCTION transfers.invented_failure()\
        """);
    releases.runDue();
    assertNothingIsReleased(opened);
    // They belong to the other one now.
    assertThat(records.removed()).isEmpty();
    assertThat(records.names()).hasSize(2);
    failNoMore();
    clock.forward(RUN_OVER);
    anotherServer().runDue();
    assertReleased(opened, files, "");
  }

  /** Each file moves the end of the run, or a second server would begin in the middle of it. */
  @Test
  void aLongRunStaysTheOnlyOneAndGoesOnInTheNextRound() {
    var files = ready(3);
    for (var number = 1; number <= 3; number++) {
      records.afterCopy(
          number,
          () -> {
            clock.forward(Duration.ofMinutes(7));
            anotherServer().runDue();
          });
    }
    releases.runDue();
    // After ten minutes the round is over, and what was copied stays.
    assertThat(records.copied()).hasSize(2);
    assertNothingIsReleased(opened);
    releases.runDue();
    assertThat(records.copied()).hasSize(3);
    assertReleased(opened, files, "");
  }

  /** The same while it wanted to delete copies. */
  @Test
  void whoeverComesBackTooLateDeletesNoOtherCopyAndTheFirstIsMadeAgain() {
    // In the order in which copies are deleted.
    var files = ready(2).stream().sorted().toList();
    var names = storedNames(files);
    records.afterCopy(2, this::suspend);
    records.beforeRemoval(
        1,
        () -> {
          endSuspension();
          clock.forward(RUN_OVER);
          anotherServer().runDue();
          assertReleased(opened, files, "");
          // The question that is under way still deletes this one in the store.
        });
    releases.runDue();
    releases.runDue();
    assertThat(records.removed()).containsExactly(names.get(0));
    assertThat(records.names()).containsExactly(names.get(1));
    assertThat(status(opened)).isEqualTo("RECEIVED");

    // So the original is the only one that is left, and it isn't deleted.
    clock.forward(KEPT);
    removals.runDue();
    assertThat(store.countFiles()).isEqualTo(1);
    assertReleased(opened, files, "");
    assertThat(originalsGone()).isEqualTo("1");
    scans.runDue();
    assertThat(told())
        .singleElement()
        .asString()
        .contains("1 file that a New Practice received was not in the store of received files")
        .doesNotContain(files.get(0), names.get(0).toString());
    // Only once the new copy was found.
    clock.forward(KEPT);
    removals.runDue();
    assertThat(store.countFiles()).isZero();
    assertReleased(opened, files, "");
    assertThat(originalsGone()).isEqualTo("2");
    clock.forward(Duration.ofDays(2));
    scans.runDue();
    assertThat(told()).hasSize(1);
  }

  private String originalsGone() {
    return count("core.incoming_file WHERE original_gone_at IS NOT NULL AND next_try IS NULL");
  }

  /** What isn't whole doesn't count as the copy, and nothing is known while nobody answers. */
  @ParameterizedTest
  @ValueSource(strings = {"CUT", "DOWN", "CANNOT_COPY"})
  void withoutAWholeCopyTheOriginalStays(String what) {
    var files = ready(1);
    var name = storedName(files.getFirst());
    releases.runDue();
    clock.forward(KEPT);
    switch (what) {
      case "CUT" -> records.cut(name);
      case "DOWN" -> records.goDown();
      default -> {
        records.lose(name);
        records.beforeCopy(2, records::goDown);
      }
    }
    removals.runDue();
    assertThat(store.countFiles()).isEqualTo(1);
    assertThat(originalsGone()).isEqualTo("0");
    assertThat(count("core.file_alert WHERE kind = 'RECORD_MISSING'"))
        .isEqualTo(what.equals("DOWN") ? "0" : "1");
    records.comeBack();
    for (var hour = 0; hour < 2; hour++) {
      clock.forward(KEPT);
      removals.runDue();
    }
    assertThat(store.countFiles()).isZero();
    assertReleased(opened, files, "");
    assertThat(records.find(name)).hasValue(size(files.getFirst()));
  }

  private long size(String file) {
    return Long.parseLong(
        one("SELECT size FROM core.incoming_file WHERE id = '%s'".formatted(file)));
  }

  /** The store that they arrived in fails. Then they aren't gone, and somebody hears of it. */
  @Test
  void originalsThatCannotBeDeletedAreTriedAgainAndTold() {
    var files = ready(2);
    releases.runDue();
    store.goDown();
    for (var hour = 1; hour < 24; hour++) {
      clock.forward(Duration.ofHours(1));
      removals.runDue();
    }
    assertThat(originalsGone()).isEqualTo("0");
    scans.runDue();
    assertThat(told()).isEmpty();
    clock.forward(Duration.ofHours(1));
    scans.runDue();
    assertThat(told())
        .singleElement()
        .asString()
        .contains("2 uploaded files should have been deleted");
    store.comeBack();
    clock.forward(Duration.ofHours(1));
    removals.runDue();
    assertThat(store.countFiles()).isZero();
    assertThat(originalsGone()).isEqualTo("2");
    assertReleased(opened, files, "");
  }

  /** A later story deletes what nobody confirmed. The database lets it, and both stores follow. */
  @Test
  void whatThePracticeHasCanStillBeDeleted() {
    var files = ready(2);
    releases.runDue();
    happens("ONE_ENDS", files);
    removals.runDue();
    clock.forward(Duration.ofHours(1));
    removals.runDue();
    assertThat(records.names()).containsExactly(storedName(files.get(1)));
    assertThat(count("core.incoming_file")).isEqualTo("1");
  }

  /** Before an update of the server: it leaves it to the next one, which needn't wait. */
  @Test
  void aServerThatStopsLeavesTheRestToTheNext() {
    var files = ready(3);
    var stopping = anotherServer();
    records.afterCopy(1, stopping::stop);
    stopping.runDue();
    assertThat(records.copied()).hasSize(1);
    assertNothingIsReleased(opened);
    assertThat(releaseOf(opened)).isEqualTo("f t f f f");
    releases.runDue();
    assertReleased(opened, files, "");
  }

  // CHANGED_OBJECT

  /** AD-7: released is exactly what was scanned. */
  @ParameterizedTest
  @ValueSource(strings = {"TAG", "SIZE", "GONE"})
  void anotherObjectThanTheScannedOneIsRefused(String what) {
    var files = ready(3);
    var changed = files.get(1);
    var name = storedName(changed);
    var size =
        Long.parseLong(
            one("SELECT size FROM core.incoming_file WHERE id = '%s'".formatted(changed)));
    switch (what) {
      case "TAG" -> store.exchange(name, size, "another");
      case "SIZE" -> store.exchange(name, size + 1, "invented-1");
      default -> store.lose(name);
    }
    releases.runDue();
    assertNothingIsReleased(opened);
    assertNoCopyIsLeft(opened);
    assertThat(stateOf(changed)).isEqualTo("REMOVING");
    assertThat(files(opened).getList("refused.why")).containsExactly("NOT_SCANNABLE");
    scans.runDue();
    assertThat(told())
        .singleElement()
        .asString()
        .contains("1 file that passed every check was not the same any more")
        .doesNotContain(changed, name.toString());
    // Once somebody goes on without it, the others are released, and it counts as missing.
    leaveOut(opened, changed).then().statusCode(200);
    releases.runDue();
    assertReleased(opened, List.of(files.get(0), files.get(2)), "NOT_SCANNABLE");
    clock.forward(Duration.ofDays(2));
    scans.runDue();
    assertThat(told()).filteredOn(body -> body.contains("was not the same")).hasSize(1);
  }

  /** Two within a day are two emails, because the second one waits for the next day. */
  @Test
  void everyExchangedFileIsToldOnce() {
    var both = Stream.of(opened, other).map(by -> sentBy(by, 1)).toList();
    for (var files : both) {
      pass(files);
      store.lose(storedName(files.getFirst()));
      releases.runDue();
      scans.runDue();
      removals.runDue();
      clock.forward(Duration.ofHours(1));
    }
    assertThat(told()).hasSize(1);
    assertThat(count("core.file_alert WHERE kind = 'FILE_EXCHANGED'")).isEqualTo("1");
    for (var day = 0; day < 3; day++) {
      clock.forward(Duration.ofDays(1));
      removals.runDue();
      scans.runDue();
    }
    assertThat(told()).hasSize(2).allMatch(body -> body.contains("1 file that passed every check"));
  }

  // STORE_FAILS

  @Test
  void aStoreThatFailsStopsNoOtherAndIsAskedMoreAndMoreRarely() {
    var files = ready(2);
    var theirs = sentBy(other, 1);
    pass(theirs);
    records.failFor(storedName(files.get(1)));
    releases.runDue();
    assertReleased(other, theirs, "");
    assertNothingIsReleased(opened);
    assertThat(releaseOf(opened)).isEqualTo("f t f f t");

    var asked = records.copied().size();
    var pauses = new ArrayList<Integer>();
    for (var minute = 1; minute <= 300; minute++) {
      clock.forward(Duration.ofMinutes(1));
      releases.runDue();
      assertThat(told()).hasSize(minute < 60 ? 0 : 1);
      if (records.copied().size() > asked) {
        asked = records.copied().size();
        pauses.add(minute);
      }
    }
    // After 1, 2, 4, 8, 16, 32 and then each 60 minutes.
    assertThat(pauses).containsExactly(1, 3, 7, 15, 31, 63, 123, 183, 243);
    assertThat(told())
        .singleElement()
        .asString()
        .contains("1 set of files", "has waited for more than an hour");
    assertThat(status(opened)).isEqualTo("BEING_CHECKED");

    records.comeBack();
    clock.forward(Duration.ofHours(1));
    releases.runDue();
    assertReleased(opened, files, "");
  }

  /** The copies that can't be deleted now are deleted later. */
  @Test
  void aStoreThatFailsWhileCopiesAreDeletedIsAskedAgain() {
    clock.stopAt(clock.instant());
    ready(2);
    records.afterCopy(
        2,
        () -> {
          close(ClosedReason.WITHDRAWN);
          records.goDown();
        });
    releases.runDue();
    assertThat(records.names()).hasSize(2);
    assertThat(releaseOf(opened)).isEqualTo("f t f f t");
    clock.forward(Duration.ofMinutes(59));
    releases.runDue();
    assertThat(told()).isEmpty();
    clock.forward(Duration.ofMinutes(1));
    releases.runDue();
    // It isn't a release that waits.
    assertThat(told())
        .singleElement()
        .asString()
        .contains("1 set of files", "should have been deleted more than an hour ago")
        .doesNotContain("has waited");
    records.comeBack();
    clock.forward(Duration.ofHours(1));
    releases.runDue();
    assertNothingIsReleased(opened);
    assertNoCopyIsLeft(opened);
  }

  // No practice holds up another one

  /** Each gets one file in turn. */
  @Test
  void aLargeDeliveryDoesNotHoldUpASmallOne() {
    var files = ready(5);
    var theirs = sentBy(other, 1);
    pass(theirs);
    // The small one needs one copy and then its last step, whichever of the two is first.
    records.beforeCopy(
        4,
        () -> {
          assertReleased(other, theirs, "");
          assertNothingIsReleased(opened);
        });
    releases.runDue();
    assertReleased(opened, files, "");
    assertThat(records.copied()).hasSize(6);
  }

  /** The next one would probably wait as long, so it has to wait for the next round only. */
  @Test
  void aStoreThatGivesNoAnswerEndsTheRound() {
    var files = ready(1);
    var theirs = sentBy(other, 1);
    pass(theirs);
    records.goDown();
    records.beforeCopy(1, () -> clock.forward(Duration.ofMinutes(5)));
    releases.runDue();
    assertThat(records.copied()).hasSize(1);
    records.comeBack();
    releases.runDue();
    assertThat(records.copied()).hasSize(2);
    assertThat(List.of(status(opened), status(other)))
        .containsExactlyInAnyOrder("RECEIVED", "BEING_CHECKED");
    clock.forward(FIRST_PAUSE);
    releases.runDue();
    assertReleased(opened, files, "");
    assertReleased(other, theirs, "");
  }

  /** As a copy that failed: it waits longer each time, and after an hour somebody hears of it. */
  @Test
  void oneThatCannotEvenBeginWaitsAndStopsNoOther() {
    clock.stopAt(clock.instant());
    var files = ready(1);
    var theirs = sentBy(other, 1);
    pass(theirs);
    fail(
        "transfers.delivery",
        "UPDATE",
        "NEW.copy_run IS NOT NULL AND NEW.id = '%s'".formatted(deliveryOf(opened)));
    releases.runDue();
    assertReleased(other, theirs, "");
    assertNothingIsReleased(opened);
    assertThat(releaseOf(opened)).isEqualTo("f f f f t");
    for (var tries = 1; tries <= 3; tries++) {
      assertThat(
              one(
                  """
                  SELECT copy_tries || ' ' || extract(epoch FROM copy_next_at - '%s')::int
                  FROM transfers.delivery WHERE id = '%s'\
                  """
                      .formatted(clock.instant(), deliveryOf(opened))))
          .isEqualTo(tries + " " + (60 << (tries - 1)));
      clock.forward(FIRST_PAUSE.multipliedBy(1L << (tries - 1)));
      releases.runDue();
    }
    assertThat(told()).isEmpty();
    clock.forward(Duration.ofMinutes(53));
    releases.runDue();
    assertThat(told()).singleElement().asString().contains("has waited for more than an hour");
    failNoMore();
    clock.forward(Duration.ofHours(1));
    releases.runDue();
    assertReleased(opened, files, "");
  }

  /** Somebody hears of it even when nothing can be looked for. */
  @Test
  void theAlertComesAlsoWhenNothingCanBeFound() {
    ready(1);
    records.goDown();
    releases.runDue();
    clock.forward(Duration.ofHours(1));
    var right = " EXECUTE ON FUNCTION transfers.find_releasable_deliveries ";
    helper.asAdministrator("REVOKE" + right + "FROM filesacross_app");
    try {
      assertThatThrownBy(releases::runDue).isInstanceOf(RuntimeException.class);
    } finally {
      helper.asAdministrator("GRANT" + right + "TO filesacross_app");
    }
    assertThat(told()).hasSize(1);
  }

  /** One that was still being written arrives after everything was deleted. */
  @Test
  void aCopyThatArrivesLateIsDeletedWithTheOriginal() {
    var files = ready(1);
    var name = storedName(files.getFirst());
    records.afterCopy(1, () -> close(ClosedReason.WITHDRAWN));
    releases.runDue();
    assertNoCopyIsLeft(opened);
    removals.runDue();
    records.arriveLate(name);
    clock.forward(Duration.ofHours(1));
    removals.runDue();
    assertThat(records.names()).isEmpty();
    assertThat(store.countFiles()).isZero();
    assertThat(count("core.incoming_file")).isEqualTo("0");
  }

  /** The job for removals needs both stores. */
  @Test
  void aFileIsOnlyGoneWhenBothStoresSaySo() {
    ready(1);
    close(ClosedReason.WITHDRAWN);
    records.goDown();
    for (var hour = 0; hour < 3; hour++) {
      removals.runDue();
      clock.forward(Duration.ofHours(1));
    }
    assertThat(count("core.incoming_file WHERE cancelled_at IS NULL")).isEqualTo("1");
    records.comeBack();
    removals.runDue();
    clock.forward(Duration.ofHours(1));
    removals.runDue();
    assertThat(count("core.incoming_file")).isEqualTo("0");
  }

  // HOLD_ENDS, LINK_OVER

  @ParameterizedTest
  @ValueSource(strings = {"SUSPENDED", "HELD", "APPROVAL"})
  void aHoldOnlyDelaysItForAsLongAsItLasts(String what) {
    var files = ready(2);
    happens(what, files);
    // A proposal that nobody decides about ends by itself after three days.
    for (var day = 0; day < (what.equals("HELD") ? 2 : 12); day++) {
      releases.runDue();
      deliveries.runDue();
      removals.runDue();
      clock.forward(Duration.ofDays(1));
    }
    assertNothingIsReleased(opened);
    assertThat(records.copied()).isEmpty();
    // It waits because somebody wants that, so nothing is wrong.
    assertThat(told()).isEmpty();
    switch (what) {
      case "SUSPENDED" -> endSuspension();
      case "HELD" -> practices.takeBackAddress(CLINIC.entry());
      default -> helper.asAdministrator(TwoPractices.UNMARKED);
    }
    releases.runDue();
    assertReleased(opened, files, "");
  }

  /** Nothing waits for ever, and the database doesn't look at such a one each 30 seconds. */
  @Test
  void aHoldThatNeverEndsGivesItBackAfterThirteenDays() {
    ready(1);
    suspend();
    releases.runDue();
    assertThat(releaseOf(opened)).isEqualTo("f f f f t");
    clock.forward(Duration.ofDays(13));
    deliveries.runDue();
    releases.runDue();
    assertNothingIsReleased(opened);
    assertThat(status(opened)).isEqualTo("OPENED");
    assertNoCopyIsLeft(opened);
  }

  /** What was sent before the link ended is released all the same. */
  @ParameterizedTest
  @ValueSource(strings = {"OVER", "LOCKED"})
  void aLinkThatIsOverOrLockedDoesNotKeepBackWhatWasSent(String what) {
    var files = ready(2);
    helper.asAdministrator(
        what.equals("OVER")
            ? SignInHelper.endingLink()
            : """
            SET LOCAL session_replication_role = replica;
            UPDATE core.access_grant SET locked_at = now() WHERE id = '%s'\
            """
                .formatted(opened.link()));
    releases.runDue();
    assertReleased(opened, files, "");
  }

  /** The moment at which the time of the link is over, with the page open half an hour before. */
  private Instant openedBeforeTheEnd() {
    var end =
        Instant.parse(
            one(
                """
                SELECT to_char(expires_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
                FROM core.access_grant WHERE id = '%s'\
                """
                    .formatted(opened.link())));
    clock.stopAt(end.minus(Duration.ofMinutes(30)));
    opened.cookies().clear();
    emails.sendDue();
    requests.enter(opened);
    return end;
  }

  private Void expire() {
    deadlines.run(PracticeScope.of(practice.id()), clock.instant().plus(Duration.ofMinutes(1)));
    return null;
  }

  /** Of this Request. The link of the other one ends at the same time. */
  private String count(Template template) {
    return count(
        "core.email WHERE template = '%s' AND about_id IN ('%s', '%s')"
            .formatted(template, opened.request(), opened.link()));
  }

  /**
   * Begun in time and sent after the end, as Story 5.3 allows. Then the practice has it, and the
   * Request never ends by its time.
   */
  @Test
  void whatWasBegunInTimeAndSentAfterTheEndIsReceived() {
    var end = openedBeforeTheEnd();
    var file = sender.upload(opened, NAME);
    expire();
    assertThat(count(Template.LINK_ENDS_SOON)).isEqualTo("1");
    clock.stopAt(end.plusSeconds(1));
    expire();
    assertThat(status(opened)).isEqualTo("OPENED");
    send(opened, file).then().statusCode(200);
    pass(List.of(file));
    expire();
    assertThat(status(opened)).isEqualTo("BEING_CHECKED");
    releases.runDue();
    assertReleased(opened, List.of(file), "");
    clock.forward(Duration.ofDays(3));
    expire();
    deliveries.runDue();
    removals.runDue();
    assertReleased(opened, List.of(file), "");
    assertThat(count(Template.LINK_ENDS_SOON)).isEqualTo("0");
    assertThat(count(Template.FILES_GONE)).isEqualTo("0");
  }

  /** Both wait for the practice, and whoever gets it first, the files are there. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aReleaseAndTheEndOfTheTimeAtTheSameMoment(boolean isReleaseFirst) throws Exception {
    var end = openedBeforeTheEnd();
    var files = ready(1);
    clock.stopAt(end);
    Callable<Object> release =
        () -> {
          releases.runDue();
          return null;
        };
    Callable<Object> expire = this::expire;
    var both =
        helper.whileAllWait(
            "SELECT 1 FROM core.practice FOR UPDATE",
            isReleaseFirst ? List.of(release, expire) : List.of(expire, release),
            () -> {});
    for (var one : both) {
      one.get();
    }
    // Whoever held it can have sent the release into its pause.
    clock.forward(FIRST_PAUSE);
    releases.runDue();
    expire();
    assertReleased(opened, files, "");
    assertThat(count(Template.LINK_ENDS_SOON)).isEqualTo("0");
  }

  // RECEIPT

  /** What the Old Practice got. Its own inbox tells the practice only that files are here. */
  private static List<EmailSender.Email> sentReceipts() {
    var all = SentEmails.all();
    assertThat(all)
        .filteredOn(email -> email.to().equals(INBOX))
        .allSatisfy(
            email -> assertThat(email.subject()).isEqualTo("Files for 7KQ-4TX have arrived"));
    return all.stream().filter(email -> !email.to().equals(INBOX)).toList();
  }

  private String receiptText() {
    return new String(
        StoredFiles.read(
            one(
                """
                SELECT s.stored_name FROM core.stored_file s
                JOIN transfers.receipt r ON r.file_id = s.id\
                """)),
        StandardCharsets.UTF_8);
  }

  @Test
  void theReceiptSaysWhatHappenedAndTheSameIsStored() {
    ready(3);
    clock.forward(Duration.ofHours(5));
    releases.runDue();
    emails.sendDue();
    emails.sendDue();
    var name =
        one("SELECT name FROM core.practice_identity WHERE practice_id = '" + practice.id() + "'");
    var body =
        """
        Middle Street Clinic sent files to %1$s for the request 7KQ-4TX on 24 December 2026, \
        12:00 pm Australian Eastern Daylight Time. %1$s has received them.

        Files: 3

        Keep this email as your receipt. You don't need to do anything. Questions? Phone %1$s: \
        (02) 5550 1199.\
        """
            .formatted(name);
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(sentReceipts())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(address);
          assertThat(email.subject()).isEqualTo("Receipt for 7KQ-4TX");
          assertThat(email.text().strip()).isEqualTo(body);
          assertThat(email.text()).doesNotContain("http", "@", TestSender.NAME);
          assertThat(email.sender().replyTo()).isEqualTo(INBOX);
        });
    var stored = receiptText();
    assertThat(stored)
        .isEqualTo("Receipt for 7KQ-4TX\n\n" + body + "\n\nSent by: " + TestSender.NAME + "\n")
        .doesNotContain("invented release", OpenedRequests.PATIENT, "2027-02-03");
    assertThat(
            one(
                """
                SELECT encode(s.hash, 'hex') FROM core.stored_file s
                JOIN transfers.receipt r ON r.file_id = s.id\
                """))
        .isEqualTo(HexFormat.of().formatHex(sha256(stored.getBytes(StandardCharsets.UTF_8))));
  }

  /** As a signed form: nobody can remove it from the store for 35 days. */
  @Test
  void theReceiptIsLockedInTheStore() {
    ready(1);
    var locked =
        "core.stored_file WHERE purpose = 'RECEIPT' AND locked_until > '%s'"
            .formatted(clock.instant().plus(Duration.ofDays(30)));
    releases.runDue();
    assertThat(count(locked)).isEqualTo("0");
    clock.forward(Duration.ofHours(2));
    forms.run(PracticeScope.of(practice.id()), clock.instant().plus(Duration.ofMinutes(1)));
    assertThat(count(locked)).isEqualTo("1");
  }

  // INCOMPLETE

  @ParameterizedTest
  @EnumSource(
      value = RefusedWhy.class,
      names = {"VIRUS", "NOT_THEIRS"},
      mode = EnumSource.Mode.EXCLUDE)
  void whatWasLeftOutMakesItIncomplete(RefusedWhy why) {
    var files = sentBy(opened, 3);
    pass(files.subList(0, 1));
    for (var bad : files.subList(1, 3)) {
      // Of a file about somebody else, nothing says which one in it that is.
      sender.check(bad, new Answer.Refused(why, why.isAboutAnother() ? null : INNER));
    }
    leaveOut(opened, files.get(1)).then().statusCode(200);
    releases.runDue();
    assertNothingIsReleased(opened);
    leaveOut(opened, files.get(2)).then().statusCode(200);
    releases.runDue();
    assertReleased(opened, files.subList(0, 1), why + "," + why);
    assertThat(one("SELECT body FROM " + RECEIPTS))
        .contains("Files: 1\n\nAt least one file was left out. ", " knows this.")
        .doesNotContain(why.name());
    assertThat(receiptText()).contains("At least one file was left out. ");
    // Their names stay as long as the link, which is now only for them (Story 4.13).
    assertThat(count("core.refused_file")).isEqualTo("2");
  }

  @Test
  void aVirusThatWasLeftOutMakesItIncomplete() {
    var files = sentBy(opened, 2);
    pass(files.subList(1, 2));
    sender.say(files.get(0), "THREATS_FOUND");
    scans.runDue();
    leaveOut(opened, files.get(0)).then().statusCode(200);
    releases.runDue();
    assertReleased(opened, files.subList(1, 2), "VIRUS");
    // What was left out takes no number from what the practice got.
    assertThat(one("SELECT number FROM core.incoming_file WHERE id = '%s'".formatted(files.get(1))))
        .isEqualTo("1");
  }

  /** Nobody will ever ask for a file that was never meant to be sent. */
  @Test
  void aFileOfSomebodyElseIsNotMissing() {
    var files = sentBy(opened, 2);
    pass(files.subList(0, 1));
    sender.check(files.get(1), Compared.NOT_FOUND);
    opened
        .post("/files/" + files.get(1) + "/confirm", Map.of("theirs", false))
        .then()
        .statusCode(200);
    leaveOut(opened, files.get(1)).then().statusCode(200);
    releases.runDue();
    assertReleased(opened, files.subList(0, 1), "");
    assertThat(one("SELECT body FROM " + RECEIPTS)).doesNotContain("left out");
  }

  // NOT_DELIVERED

  /** Between the release and its email. Nobody else may get it. */
  @ParameterizedTest
  @ValueSource(strings = {"RETURNED", "COMPLAINT", "REPLACED"})
  void aReceiptThatCannotLeaveIsSaidAndChangesNothingElse(String what) {
    var files = ready(1);
    releases.runDue();
    if (what.equals("REPLACED")) {
      practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
    } else {
      helper.asAdministrator(
          """
          SET LOCAL session_replication_role = replica;
          UPDATE transfers.directory_address SET problem = '%s' WHERE entry_id = '%s'\
          """
              .formatted(what, CLINIC.entry()));
    }
    emails.sendDue();
    assertThat(sentReceipts()).isEmpty();
    assertThat(history(opened)).last().isEqualTo("RECEIPT_NOT_DELIVERED JOB {}");
    assertThat(status(opened)).isEqualTo("RECEIVED");
    assertThat(stateOf(files.getFirst())).isEqualTo("PASSED");
    // The stored one is still there.
    assertThat(receiptText()).startsWith("Receipt for ");
  }

  /** The provider says it twice. It arrived nowhere, but the practice has the files. */
  @ParameterizedTest
  @CsvSource({"RETURNED, 1", "COMPLAINT, 0"})
  void aReceiptThatComesBackIsSaidOnce(EmailReports.Kind kind, int times) {
    ready(1);
    releases.runDue();
    emails.sendDue();
    assertThat(sentReceipts()).hasSize(1);
    var id = one("SELECT message_id FROM " + RECEIPTS);
    for (var time = 0; time < 2; time++) {
      report(new EmailReports.Report(id, kind, "receipt"));
    }
    assertThat(history(opened))
        .filteredOn(line -> line.startsWith("RECEIPT_NOT_DELIVERED"))
        .hasSize(times);
    assertThat(status(opened)).isEqualTo("RECEIVED");
    // As every email but the one with the Request itself.
    assertThat(
            one(
                "SELECT problem IS NULL FROM transfers.directory_address WHERE entry_id = '%s'"
                    .formatted(CLINIC.entry())))
        .isEqualTo("t");
  }

  private void report(EmailReports.Report report) {
    var left = new ArrayList<>(List.of(report));
    var given =
        new EmailReports() {
          @Override
          public List<Report> next() {
            return List.copyOf(left);
          }

          @Override
          public void remove(Report read) {
            left.remove(read);
          }
        };
    new EmailWorker(transactions, outbox, sending, given, from, links, modules, gate, clock)
        .readReports();
    assertThat(left).isEmpty();
  }

  @Test
  void duringASuspensionTheReceiptWaits() {
    ready(1);
    releases.runDue();
    suspend();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    endSuspension();
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    assertThat(sentReceipts()).hasSize(1);
    assertThat(history(opened)).noneMatch(line -> line.startsWith("RECEIPT_NOT_DELIVERED"));
  }

  // After a release

  /**
   * K3: nothing of this job removes what the practice has. Once its time is over, {@link
   * com.filesacross.transfers.requests.UnconfirmedRecords} gives it up, which isn't run here, and
   * never while the practice is suspended.
   */
  @Test
  void whatThePracticeHasOutlivesTheTimeOfTheFileAndASuspension() {
    var files = ready(2);
    releases.runDue();
    suspend();
    for (var week = 0; week < 10; week++) {
      clock.forward(Duration.ofDays(7));
      deliveries.runDue();
      releases.runDue();
      removals.runDue();
    }
    assertThat(files).allSatisfy(file -> assertThat(stateOf(file)).isEqualTo("PASSED"));
    assertThat(records.names()).containsExactlyInAnyOrderElementsOf(storedNames(files));
    assertThat(status(opened)).isEqualTo("RECEIVED");
  }

  /** Whoever asks for it. Every other way that gives up files leaves these out before. */
  @Test
  void whatThePracticeHasIsNotGivenUpByItselfEither() {
    var file = ready(1).getFirst();
    releases.runDue();
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          var delivery = UUID.fromString(deliveryOf(opened));
          var released = IncomingFiles.find(connection, delivery, UUID.fromString(file));
          incoming.remove(connection, released.orElseThrow());
          return null;
        });
    assertReleased(opened, List.of(file), "");
  }

  /** Each rule by itself: the practice is looked at because of something else that is over. */
  @Test
  void whatIsOverOfAnotherRequestTakesNothingAwayFromThePractice() {
    var draft = sender.upload(other, NAME);
    var files = ready(1);
    releases.runDue();
    clock.forward(Duration.ofDays(31));
    assertThat(count("core.incoming_file WHERE delete_at > '%s'".formatted(clock.instant())))
        .isEqualTo("0");
    removals.runDue();
    assertThat(stateOf(draft)).isEqualTo("REMOVING");
    assertReleased(opened, files, "");
    assertThat(history(opened)).noneMatch(line -> line.startsWith("UNSENT_FILES_DELETED"));
  }

  /** The file stays, and the Super Admin hears of each one once. */
  @Test
  void aVirusThatIsFoundAfterTheReleaseIsToldTheSuperAdmin() {
    var files = ready(2);
    releases.runDue();
    for (var file : List.of(files.get(0), files.get(0), files.get(1))) {
      sender.say(file, "THREATS_FOUND");
      scans.runDue();
      clock.forward(Duration.ofHours(1));
    }
    assertThat(files).allSatisfy(file -> assertThat(stateOf(file)).isEqualTo("PASSED"));
    assertThat(status(opened)).isEqualTo("RECEIVED");
    assertThat(records.names()).hasSize(2);
    // There is one email for each day, and the second file waits for it.
    assertThat(told()).hasSize(1);
    for (var day = 0; day < 3; day++) {
      clock.forward(Duration.ofDays(1));
      removals.runDue();
      scans.runDue();
    }
    assertThat(told())
        .hasSize(2)
        .allSatisfy(body ->
            assertThat(body)
                .contains("1 file has a virus that it passed before")
                .doesNotContain(files.get(0), files.get(1)));
  }

  // At the same moment

  @ParameterizedTest
  @CsvSource({
    "WITHDRAWN, true",
    "WITHDRAWN, false",
    "CANCELLED, true",
    "CANCELLED, false",
    "VIRUS, true",
    "VIRUS, false"
  })
  void whicheverIsFirstNothingIsHalfDone(String what, boolean isReleaseFirst) throws Exception {
    var files = ready(2);
    var sentAt = Map.of("sentAt", files(opened).getString("sent.at"));
    if (what.equals("VIRUS")) {
      sender.say(files.getFirst(), "THREATS_FOUND");
    }
    Callable<Void> release =
        () -> {
          releases.runDue();
          return null;
        };
    Callable<Void> change =
        () -> {
          switch (what) {
            case "WITHDRAWN" -> {
              try {
                close(ClosedReason.WITHDRAWN);
              } catch (RuntimeException e) {
                // It was received a moment before.
              }
            }
            case "CANCELLED" -> opened.post("/files/cancel", sentAt);
            default -> scans.runDue();
          }
          return null;
        };
    for (var one :
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(practice.id()),
            isReleaseFirst ? List.of(release, change) : List.of(change, release),
            () -> {})) {
      one.get();
    }
    clock.forward(FIRST_PAUSE);
    releases.runDue();
    if (status(opened).equals("RECEIVED")) {
      assertReleased(opened, files, "");
    } else {
      assertNothingIsReleased(opened);
      assertNoCopyIsLeft(opened);
    }
  }

  /** The release is in its last step and holds the practice. Then it is first, whatever comes. */
  @ParameterizedTest
  @ValueSource(strings = {"WITHDRAWN", "CANCELLED", "VIRUS", "SUSPENDED", "HELD"})
  void whatComesDuringTheLastStepFindsThemReceived(String what) throws Exception {
    var files = ready(2);
    var sentAt = Map.of("sentAt", files(opened).getString("sent.at"));
    if (what.equals("VIRUS")) {
      sender.say(files.getFirst(), "THREATS_FOUND");
    }
    Callable<Void> release =
        () -> {
          releases.runDue();
          return null;
        };
    Callable<Void> change =
        () -> {
          switch (what) {
            case "WITHDRAWN" -> assertThatThrownBy(() -> close(ClosedReason.WITHDRAWN));
            case "CANCELLED" -> opened.post("/files/cancel", sentAt).then().statusCode(401);
            case "VIRUS" -> scans.runDue();
            default -> {
              // As whoever does it in a page: first the practice.
              transactions.run(
                  PracticeScope.of(practice.id()),
                  connection -> {
                    PracticeLock.hold(connection);
                    return null;
                  });
              assertThat(status(opened)).isEqualTo("RECEIVED");
              happens(what, files);
            }
          }
          return null;
        };
    for (var one :
        helper.whileAllWait(
            "LOCK TABLE transfers.receipt IN SHARE MODE", List.of(release, change), () -> {})) {
      one.get();
    }
    assertReleased(opened, files, "");
    assertThat(records.removed()).isEmpty();
    assertThat(count("core.incoming_file WHERE virus_found_at IS NOT NULL"))
        .isEqualTo(what.equals("VIRUS") ? "1" : "0");
  }

  // The database itself

  /** Each is refused by the rule that is named, and not by another one. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "incoming_file_steps | UPDATE core.incoming_file SET state = 'PASSED', passed_at = now(), next_try = now() WHERE state = 'NEEDS_CONFIRMATION'",
        "incoming_file_steps | UPDATE core.incoming_file SET state = 'CLEARED', passed_at = NULL, next_try = NULL WHERE state = 'PASSED'",
        "incoming_file_same_object | UPDATE core.incoming_file SET etag = 'another' WHERE state = 'PASSED'",
        "delivery_released_stays | UPDATE transfers.delivery SET released_at = now() WHERE released_at IS NOT NULL",
        "delivery_released_stays | UPDATE transfers.delivery SET left_out = '{VIRUS}' WHERE released_at IS NOT NULL",
        "delivery_released_stays | UPDATE transfers.delivery SET state = 'DRAFT', returned_why = 'CANCELLED' WHERE released_at IS NOT NULL",
        "delivery_released_stays | DELETE FROM transfers.delivery WHERE released_at IS NOT NULL",
        // Each gets an end of its own, and keeps it.
        "incoming_file_new_end | UPDATE core.incoming_file SET state = 'PASSED', passed_at = now(), next_try = now(), number = 1 WHERE state = 'CLEARED'",
        "incoming_file_same_end | UPDATE core.incoming_file SET delete_at = delete_at + interval '1 day' WHERE state = 'PASSED'",
        "incoming_file_same_end | UPDATE core.incoming_file SET passed_at = passed_at + interval '1 day' WHERE state = 'PASSED'",
        // The first statement is allowed.
        "delivery_last_warning_stays | UPDATE transfers.delivery SET last_warned_for = now(), last_warned_at = now() WHERE released_at IS NOT NULL; UPDATE transfers.delivery SET last_warned_at = now() - interval '1 hour' WHERE released_at IS NOT NULL",
        "delivery_last_warning_stays | UPDATE transfers.delivery SET last_warned_for = now(), last_warned_at = now() WHERE released_at IS NOT NULL; UPDATE transfers.delivery SET last_warned_for = NULL, last_warned_at = NULL WHERE released_at IS NOT NULL",
        "delivery_released_stays | UPDATE transfers.delivery SET first_warned_for = now(), left_out = '{VIRUS}' WHERE released_at IS NOT NULL",
        "delivery_warned_check | UPDATE transfers.delivery SET last_warned_for = now() WHERE released_at IS NOT NULL",
        "delivery_warned_check | UPDATE transfers.delivery SET first_warned_for = now() WHERE released_at IS NULL",
        "delivery_left_out_check | UPDATE transfers.delivery SET released_at = now(), left_out = '{NOT_THEIRS}' WHERE released_at IS NULL",
        // All of it or nothing, from both sides. The database says so at the end.
        "delivery_released_whole | UPDATE core.incoming_file SET state = 'PASSED', passed_at = now(), next_try = now(), number = 1, delete_at = now() + interval '30 days' WHERE state = 'CLEARED'",
        // Every file of a practice has its number, and keeps it.
        "incoming_file_numbered_check | UPDATE core.incoming_file SET state = 'PASSED', passed_at = now(), next_try = now(), delete_at = now() + interval '30 days' WHERE state = 'CLEARED'",
        "incoming_file_numbered_check | UPDATE core.incoming_file SET number = 1 WHERE state = 'CLEARED'",
        "incoming_file_same_number | UPDATE core.incoming_file SET number = 2 WHERE state = 'PASSED'",
        "incoming_file_first_download | UPDATE core.incoming_file SET first_downloaded_at = now() WHERE state = 'CLEARED'",
        // Written once. The first statement is allowed.
        "incoming_file_first_download | UPDATE core.incoming_file SET first_downloaded_at = '2026-12-01T00:00:00Z' WHERE state = 'PASSED'; UPDATE core.incoming_file SET first_downloaded_at = now() WHERE state = 'PASSED'",
        "incoming_file_subject_id_number_key | UPDATE core.incoming_file SET state = 'CLEARED', asked_at = NULL WHERE state = 'NEEDS_CONFIRMATION'; UPDATE core.incoming_file SET state = 'PASSED', passed_at = now(), next_try = now(), number = 1, delete_at = now() + interval '30 days' WHERE state = 'CLEARED'",
        "incoming_file_first_download | UPDATE core.incoming_file SET first_downloaded_at = now(), virus_found_at = now() WHERE state = 'PASSED'",
        "delivery_released_whole | UPDATE transfers.delivery SET released_at = now(), left_out = '{}' WHERE released_at IS NULL",
        // A receipt is about a delivery of the same request.
        "receipt_delivery_id_request_id_practice_id_fkey | INSERT INTO transfers.receipt (id, request_id, delivery_id, kind, file_id, made_at) SELECT gen_random_uuid(), r.request_id, d.id, 'SENDING', f.file_id, now() FROM transfers.receipt r, transfers.delivery d, transfers.signed_form f WHERE d.released_at IS NULL LIMIT 1"
      })
  void theDatabaseKeepsWhatWasReleased(String rule, String change) {
    assertThatThrownBy(() -> changeAfterARelease(change))
        .rootCause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error -> assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo(rule));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"UPDATE transfers.receipt SET made_at = now()", "DELETE FROM transfers.receipt"})
  void nobodyMayChangeAReceipt(String change) {
    assertThatThrownBy(() -> changeAfterARelease(change))
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("42501"));
  }

  /** With what was sent for another request, and isn't released yet. */
  private void changeAfterARelease(String change) {
    ready(1);
    releases.runDue();
    var theirs = sentBy(other, 2);
    sender.check(theirs.get(0), Compared.MATCHED);
    sender.check(theirs.get(1), Compared.NOT_FOUND);
    assertThat(stateOf(theirs.get(1))).isEqualTo("NEEDS_CONFIRMATION");
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          try (var statement = connection.createStatement()) {
            assertThat(statement.executeUpdate(change)).isPositive();
          }
          return null;
        });
  }
}
