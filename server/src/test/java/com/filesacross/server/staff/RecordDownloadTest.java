package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestSender.send;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.RemovalWork;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.names.TypedName;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Asked;
import com.filesacross.server.testing.OpenedRequests.How;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestRecords;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ArrivalNotices;
import com.filesacross.transfers.requests.RecordDownloads;
import com.filesacross.transfers.requests.ReleaseWork;
import io.quarkus.arc.ClientProxy;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** How Staff get the files that arrived, and that nobody else does (Story 4.7, FR-25, AD-7). */
@ServerTest
class RecordDownloadTest {

  private static final Asked CLINIC =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000ea"),
          "Middle Street Clinic",
          "Dubbo",
          "0255501010",
          "7KQ-4TX");

  private static final Asked SURGERY =
      new Asked(
          UUID.fromString("0197e000-0000-7000-8000-0000000000eb"),
          "Zebra Surgery",
          "Lithgow",
          "0255505050",
          "GGG-GGH");

  /** Quotes, angle brackets, a sign that turns the direction, and a picture. */
  private static final String NAME =
      remember("Zoë \"quoted\"; filename=x <script> \u202Egnp.fdp \uD83E\uDE7A downloads.pdf");

  /** As it's kept and shown, because signs that nobody can see go when a file arrives. */
  private static final String KEPT = remember(TypedName.clean(NAME));

  /** The one that {@link OpenedRequests} gives the practice, with all checks. */
  private static final String INBOX = "checked@clinic.example";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestRecords records;
  @Inject TestSender sender;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject ReleaseWork releases;
  @Inject ArrivalNotices arrivals;
  @Inject RemovalWork removals;
  @Inject EmailWorker emails;
  @Inject Transactions transactions;
  @Inject Outbox outbox;
  @Inject EmailSender sending;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;

  private Practice practice;
  private Practice stranger;
  private Opened opened;
  private Opened other;
  private Person admin;
  private String session;

  @BeforeEach
  void twoOpenedRequests() {
    helper.startEmpty();
    var both = practices.add();
    practice = both.one();
    stranger = both.other();
    practices.nothingIsSigned();
    var all = requests.open(practice, How.DRAWN, List.of(CLINIC, SURGERY));
    opened = all.get(0);
    other = all.get(1);
    admin = practices.person(practice, "PRACTICE_ADMIN");
    session = practices.sessionOf(admin);
    helper.asAdministrator("TRUNCATE core.history, core.email");
    SentEmails.clear();
    sender.clear();
    records.clear();
  }

  @AfterEach
  void nothingPrivateIsInTheHistoryOrAnEmail() {
    clock.runNormally();
    sender.clear();
    records.clear();
    var left = new ArrayList<>(helper.asAdministrator("SELECT h::text FROM core.history h"));
    left.addAll(helper.asAdministrator("SELECT e::text FROM core.email e"));
    SentEmails.all().forEach(email -> left.add(email.toString() + email.text()));
    assertThat(String.join("\n", left))
        .doesNotContain("downloads.pdf", "store.example", OpenedRequests.PATIENT, "Rita");
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private List<String> receive(Opened by, Compared... results) {
    var files =
        IntStream.range(0, results.length)
            .mapToObj(at -> sender.upload(by, at + " " + NAME))
            .toList();
    send(by, files.toArray(String[]::new)).then().statusCode(200);
    for (var at = 0; at < results.length; at++) {
      sender.check(files.get(at), results[at]);
      if (results[at] != Compared.MATCHED) {
        by.post(
                "/files/" + files.get(at) + "/confirm",
                Map.of("theirs", true, "name", TestSender.NAME))
            .then()
            .statusCode(200);
      }
    }
    releases.runDue();
    assertThat(one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(by.request())))
        .isEqualTo("RECEIVED");
    return files;
  }

  private String receiveOne() {
    return receive(opened, Compared.MATCHED).getFirst();
  }

  private static String path(Practice of, String request, String file) {
    return "/api/staff/practices/%s/requests/%s/files/%s/download"
        .formatted(of.id(), request, file);
  }

  private Response download(String file) {
    return download(session, admin, file);
  }

  private Response download(String session, Person by, String file) {
    return postIn(session, path(practice, opened.request(), file), Map.of("openedBy", by.email()));
  }

  private static String given(Response answer) {
    answer.then().statusCode(200).header("Cache-Control", equalTo("no-store"));
    return remember(answer.jsonPath().getString("address"));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain("store.example", "address", "downloads.pdf");
  }

  /** The newest last. */
  private List<String> entries() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', actor_kind, actor_id, subject_id, details) FROM core.history
        WHERE type = 'FILE_DOWNLOADED' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  private String firstDownload(String file) {
    return one(
        "SELECT coalesce(first_downloaded_at::text, 'never') FROM core.incoming_file WHERE id = '%s'"
            .formatted(file));
  }

  private UUID storedName(String file) {
    return UUID.fromString(
        one("SELECT stored_name FROM core.incoming_file WHERE id = '%s'".formatted(file)));
  }

  private JsonPath page(Opened of) {
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/requests/%s/open".formatted(practice.id(), of.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", admin.email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private static String lockOf(String file) {
    return "SELECT id FROM core.incoming_file WHERE id = '%s' FOR UPDATE".formatted(file);
  }

  private String lockOfRequest() {
    return "SELECT id FROM transfers.request WHERE id = '%s' FOR UPDATE"
        .formatted(opened.request());
  }

  // One download

  @Test
  void oneIsWrittenDownAndThenGivenOut() {
    var file = receiveOne();
    assertThat(page(opened).getString("rounds[0].files[0].firstDownloadedAt")).isNull();
    clock.forward(Duration.ofMinutes(1));
    var answer = download(file);
    assertThat(given(answer))
        .isEqualTo("https://store.example/%s?as=7KQ-4TX-1.pdf&n=1".formatted(storedName(file)));
    assertThat(entries())
        .containsExactly(
            "PERSON %s %s {\"FILE\": \"%s\", \"ROUND\": 1, \"NUMBER\": 1}"
                .formatted(admin.id(), opened.request(), file));
    var now = page(opened);
    assertThat(now.getString("rounds[0].files[0].firstDownloadedAt"))
        .isEqualTo(answer.jsonPath().getString("firstDownloadedAt"));
    assertThat(now.getString("history[0].event")).isEqualTo("FILE_DOWNLOADED");
    assertThat(now.getInt("history[0].file")).isEqualTo(1);
    assertThat(now.getInt("history[0].round")).isEqualTo(1);
  }

  /** The address is signed first, because the store can be slow. Nobody hears of it before. */
  @Test
  void theEntryIsThereBeforeAnybodyHasTheAddress() {
    var file = receiveOne();
    var seen = new ArrayList<Integer>();
    records.afterLink(1, () -> seen.add(entries().size()));
    given(download(file));
    assertThat(seen).containsExactly(0);
    assertThat(entries()).hasSize(1);
  }

  @Test
  void withoutAnEntryNobodyGetsAnAddress() {
    var file = receiveOne();
    helper.asAdministrator(
        """
        CREATE FUNCTION core.fail_here() RETURNS trigger LANGUAGE plpgsql
        AS $$ BEGIN RAISE EXCEPTION 'An invented failure'; END $$;
        CREATE TRIGGER fail_here BEFORE INSERT ON core.history FOR EACH ROW
        WHEN (NEW.type = 'FILE_DOWNLOADED') EXECUTE FUNCTION core.fail_here()\
        """);
    try {
      var answer = download(file);
      assertThat(answer.statusCode()).isGreaterThanOrEqualTo(500);
      assertThat(answer.asString()).doesNotContain("store.example");
    } finally {
      helper.asAdministrator(
          "DROP TRIGGER fail_here ON core.history; DROP FUNCTION core.fail_here()");
    }
    assertThat(entries()).isEmpty();
    assertThat(firstDownload(file)).isEqualTo("never");
    given(download(file));
  }

  /** Also when the commit itself fails, after everything went well. */
  @Test
  void withoutACommitNobodyGetsAnAddress() {
    var file = receiveOne();
    helper.asAdministrator(
        """
        CREATE FUNCTION core.fail_here() RETURNS trigger LANGUAGE plpgsql
        AS $$ BEGIN RAISE EXCEPTION 'An invented failure'; END $$;
        CREATE CONSTRAINT TRIGGER fail_here AFTER INSERT ON core.history
        DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
        WHEN (NEW.type = 'FILE_DOWNLOADED') EXECUTE FUNCTION core.fail_here()\
        """);
    try {
      var answer = download(file);
      assertThat(answer.statusCode()).isGreaterThanOrEqualTo(500);
      assertThat(answer.asString()).doesNotContain("store.example");
    } finally {
      helper.asAdministrator(
          "DROP TRIGGER fail_here ON core.history; DROP FUNCTION core.fail_here()");
    }
    assertThat(entries()).isEmpty();
    assertThat(firstDownload(file)).isEqualTo("never");
  }

  /** A connection that broke, or an address that ran out: the same button again. */
  @Test
  void eachPressIsAnotherAddressAndAnotherEntryAndTheFirstTimeStays() {
    var file = receiveOne();
    var first = download(file);
    clock.forward(Duration.ofHours(1));
    var second = download(file);
    assertThat(given(second)).isNotEqualTo(given(first));
    assertThat(second.jsonPath().getString("firstDownloadedAt"))
        .isEqualTo(first.jsonPath().getString("firstDownloadedAt"));
    assertThat(entries()).hasSize(2);
  }

  @Test
  void twoPeopleAtOnceEachGetAnAddressAndAnEntry() throws Exception {
    var file = receiveOne();
    var staff = practices.person(practice, "STAFF");
    var theirs = practices.sessionOf(staff);
    var answers =
        helper.whileLocked(
            lockOfRequest(), () -> download(file), () -> download(theirs, staff, file));
    assertThat(given(answers.get(0).get())).isNotEqualTo(given(answers.get(1).get()));
    assertThat(entries())
        .hasSize(2)
        .anyMatch(entry -> entry.contains(admin.id().toString()))
        .anyMatch(entry -> entry.contains(staff.id().toString()));
    assertThat(answers.get(0).get().jsonPath().getString("firstDownloadedAt"))
        .isEqualTo(answers.get(1).get().jsonPath().getString("firstDownloadedAt"));
  }

  /** The address is from before the wait, and too much of its time is over. */
  @Test
  void whoeverWaitedTooLongGetsNothingAndNothingIsWrittenDown() throws Exception {
    var file = receiveOne();
    var answer =
        helper.whileOneWaits(
            lockOfRequest(), () -> download(file), () -> clock.forward(Duration.ofSeconds(11)));
    assertRefused(answer, 503, "temporarily-unavailable");
    assertThat(entries()).isEmpty();
    assertThat(firstDownload(file)).isEqualTo("never");
    given(download(file));
  }

  /** Its time counts from the answer of the store, so a slow one costs nobody anything. */
  @Test
  void aSlowStoreTakesNothingFromTheTimeOfAnAddress() {
    var file = receiveOne();
    records.afterLink(1, () -> clock.forward(Duration.ofSeconds(15)));
    given(download(file));
  }

  /** The page has given up by then, and says that nothing was downloaded. */
  @Test
  void afterTheTimeOfThePageNothingIsWrittenDown() {
    var file = receiveOne();
    records.afterLink(1, () -> clock.forward(Duration.ofSeconds(26)));
    assertRefused(download(file), 503, "temporarily-unavailable");
    assertThat(entries()).isEmpty();
  }

  // What the page knows

  @Test
  void thePageHasEveryFileWithItsHintAndWhoSentIt() {
    receive(
        opened, Compared.NOT_FOUND, Compared.MATCHED, Compared.DIFFERENT, Compared.NOT_READABLE);
    var page = page(opened);
    assertThat(page.getList("rounds")).hasSize(1);
    assertThat(page.getString("rounds[0].senderName")).isEqualTo(TestSender.NAME);
    assertThat(page.getString("rounds[0].kind")).isEqualTo("FULL");
    assertThat(page.getList("rounds[0].files.compared", String.class))
        .containsExactly("NOT_FOUND", "MATCHED", "DIFFERENT", "NOT_READABLE");
    assertThat(page.getList("rounds[0].files.number", Integer.class)).containsExactly(1, 2, 3, 4);
    assertThat(page.getList("rounds[0].files.name", String.class))
        .containsExactly("0 " + KEPT, "1 " + KEPT, "2 " + KEPT, "3 " + KEPT);
    assertThat(page.getList("rounds[0].files.savedAs", String.class))
        .containsExactly("7KQ-4TX-1.pdf", "7KQ-4TX-2.pdf", "7KQ-4TX-3.pdf", "7KQ-4TX-4.pdf");
    assertThat(page.getList("rounds[0].files.blocked", Boolean.class)).containsOnly(false);
    assertThat(page(other).getList("rounds")).isEmpty();
  }

  @Test
  void aSuspendedPracticeCannotOpenTheRequestAtAll() {
    var file = receiveOne();
    practices.suspend(practice);
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/requests/%s/open".formatted(practice.id(), opened.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", admin.email()));
    assertRefused(answer, 403, "practice-suspended");
    assertThat(answer.asString()).doesNotContain("Rita", file);
  }

  /** The same files once more, as the practice gets them when something is sent again (4.9). */
  private String laterRound(String file, int round, String more) {
    var id = UUID.randomUUID();
    var delivery = UUID.randomUUID();
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO transfers.delivery SELECT (jsonb_populate_record(d, jsonb_build_object(
            'id', '%2$s', 'press', '%2$s', 'round', %3$d, 'sender_name', 'Later Sender') || '%5$s')).*
          FROM transfers.delivery d
          WHERE id = (SELECT subject_id FROM core.incoming_file WHERE id = '%1$s');
        INSERT INTO core.incoming_file SELECT (jsonb_populate_record(f, jsonb_build_object(
            'id', '%4$s', 'subject_id', '%2$s', 'stored_name', '%4$s'))).*
          FROM core.incoming_file f WHERE id = '%1$s'\
        """
            .formatted(file, delivery, round, id, more));
    records.lay(
        id,
        Long.parseLong(one("SELECT size FROM core.incoming_file WHERE id = '%s'".formatted(file))));
    return id.toString();
  }

  @Test
  void eachOfTwoRoundsHasItsOwnFilesNamesAndEntries() {
    var first = receiveOne();
    var second = laterRound(first, 2, "{}");
    var page = page(opened);
    assertThat(page.getList("rounds.round", Integer.class)).containsExactly(2, 1);
    assertThat(page.getList("rounds.senderName", String.class))
        .containsExactly("Later Sender", TestSender.NAME);
    assertThat(page.getString("rounds[0].files[0].savedAs")).isEqualTo("7KQ-4TX-round2-1.pdf");
    clock.forward(Duration.ofMinutes(1));
    assertThat(given(download(second))).contains("?as=7KQ-4TX-round2-1.pdf&");
    clock.forward(Duration.ofMinutes(1));
    assertThat(given(download(first))).contains("?as=7KQ-4TX-1.pdf&");
    assertThat(entries())
        .hasSize(2)
        .satisfies(entries -> {
          assertThat(entries.get(0)).contains(second, "\"ROUND\": 2");
          assertThat(entries.get(1)).contains(first, "\"ROUND\": 1");
        });
    assertThat(page(opened).getInt("history[1].round")).isEqualTo(2);
  }

  /** Nobody limits them, and a page that can't be opened would be worse than a long name. */
  @Test
  void aVeryHighRoundHasANameToo() {
    var file = laterRound(receiveOne(), 12345, "{}");
    assertThat(page(opened).getString("rounds[0].files[0].savedAs"))
        .isEqualTo("7KQ-4TX-round12345-1.pdf");
    given(download(file));
  }

  /** Each says what is missing of it, in every status. */
  @Test
  void whatIsMissingStandsWithItsOwnRound() {
    laterRound(receiveOne(), 2, "{\"left_out\": [\"VIRUS\", \"VIRUS\", \"DAMAGED\"]}");
    helper.asAdministrator(
        "SET LOCAL session_replication_role = replica; UPDATE transfers.request SET status = 'COMPLETE' WHERE id = '%s'"
            .formatted(opened.request()));
    var page = page(opened);
    assertThat(page.getMap("received")).isNull();
    assertThat(page.getList("rounds[0].leftOut"))
        .isEqualTo(
            List.of(Map.of("why", "VIRUS", "count", 2), Map.of("why", "DAMAGED", "count", 1)));
    assertThat(page.getList("rounds[1].leftOut")).isEmpty();
  }

  /** A word that only a later release knows, after somebody went back to this one. */
  @ParameterizedTest
  @CsvSource({
    "core.incoming_file, incoming_file_compared_check, compared = 'LATER'",
    "transfers.delivery, delivery_left_out_check, left_out = '{LATER}'",
  })
  void anUnknownWordNeverClosesTheRequest(String table, String rule, String change) {
    var file = receiveOne();
    var before =
        one("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = '" + rule + "'");
    helper.asAdministrator("ALTER TABLE %s DROP CONSTRAINT %s".formatted(table, rule));
    try {
      helper.asAdministrator(
          "SET LOCAL session_replication_role = replica; UPDATE %s SET %s"
              .formatted(table, change));
      var page = page(opened);
      assertThat(page.prettify()).doesNotContain("LATER");
      assertThat(page.getList("rounds[0].files")).hasSize(1);
      if (change.startsWith("compared")) {
        assertThat(page.getString("rounds[0].files[0].compared")).isNull();
      } else {
        assertThat(page.getList("rounds[0].leftOut.count", Integer.class)).containsExactly(1);
        assertThat(page.getString("rounds[0].leftOut[0].why")).isNull();
      }
      given(download(file));
    } finally {
      helper.asAdministrator("TRUNCATE core.incoming_file, transfers.delivery CASCADE");
      helper.asAdministrator("ALTER TABLE %s ADD CONSTRAINT %s %s".formatted(table, rule, before));
    }
  }

  // Who gets nothing

  @Test
  void anotherPracticeHearsTheSameAsForAFileThatDoesNotExist() {
    var file = receiveOne();
    var theirs = practices.person(stranger, "PRACTICE_ADMIN");
    var theirSession = practices.sessionOf(theirs);
    var body = Map.of("openedBy", theirs.email());
    var answers =
        List.of(
            // With everything right but their own practice.
            postIn(theirSession, path(practice, opened.request(), file), body),
            postIn(theirSession, path(stranger, opened.request(), file), body),
            postIn(theirSession, path(stranger, stranger.request().toString(), file), body),
            postIn(
                theirSession,
                path(stranger, stranger.request().toString(), UUID.randomUUID().toString()),
                body));
    for (var answer : answers) {
      assertRefused(answer, 404, "not-found");
      assertThat(answer.asString()).isEqualTo(answers.getLast().asString());
    }
    assertThat(records.linked()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  /** With the own session, Request and file. Only the practice in the address is another one. */
  @Test
  void theAddressOfAnotherPracticeOpensNothing() {
    var file = receiveOne();
    assertRefused(
        postIn(session, path(stranger, opened.request(), file), Map.of("openedBy", admin.email())),
        404,
        "not-found");
    assertThat(records.linked()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  @Test
  void theFileOfAnotherRequestIsNotFoundEvenInTheOwnPractice() {
    var file = receiveOne();
    // The other one has files too, or nobody would even look for this one among them.
    receive(other, Compared.MATCHED);
    var answer =
        postIn(session, path(practice, other.request(), file), Map.of("openedBy", admin.email()));
    assertRefused(answer, 404, "not-found");
    assertThat(records.linked()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  @Test
  void anOldPageOfSomebodyElseDownloadsNothing() {
    var file = receiveOne();
    var staff = practices.person(practice, "STAFF");
    assertRefused(download(session, staff, file), 404, "not-found");
    assertRefused(
        postIn(session, path(practice, opened.request(), file), Map.of()), 400, "bad-request");
    assertThat(records.linked()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  @Test
  void theSuperAdminGetsNothingAlsoWhileHelping() {
    var file = receiveOne();
    var superAdmin = helper.signedIn(helper.account());
    var body = Map.of("openedBy", SignInHelper.EMAIL);
    var url = path(practice, opened.request(), file);
    assertRefused(postIn(superAdmin, url, body), 404, "not-found");
    var entry = SignInHelper.startHelping(superAdmin, practice.id());
    assertRefused(SignInHelper.callHelping(superAdmin, entry, "POST", url, body), 404, "not-found");
    assertThat(records.linked()).isEmpty();
    assertThat(entries()).isEmpty();
    // Nor does the page of the Request say that there is one.
    var request = path(practice, opened.request(), file).replaceFirst("/files/.*", "/open");
    var page = Map.of("page", UUID.randomUUID(), "openedBy", SignInHelper.EMAIL);
    for (var answer :
        List.of(
            postIn(superAdmin, request, page),
            SignInHelper.callHelping(superAdmin, entry, "POST", request, page))) {
      assertRefused(answer, 404, "not-found");
      assertThat(answer.asString()).doesNotContain(file, ".pdf", "size", "compared", "rounds");
    }
  }

  // What changes between the page and the press, or while the store is asked

  enum Change {
    SUSPENDED(403, "practice-suspended"),
    VIRUS(404, "not-found"),
    DELETED(404, "not-found"),
    REMOVED_PERSON(401, "not-signed-in");

    private final int status;
    private final String code;

    Change(int status, String code) {
      this.status = status;
      this.code = code;
    }
  }

  private void happens(Change change, String file) {
    switch (change) {
      case SUSPENDED -> practices.suspend(practice);
      case VIRUS ->
          helper.asAdministrator(
              "UPDATE core.incoming_file SET virus_found_at = '%s' WHERE id = '%s'"
                  .formatted(clock.instant(), file));
      case DELETED ->
          helper.asAdministrator(
              """
              SET LOCAL session_replication_role = replica;
              DELETE FROM core.incoming_part WHERE file_id = '%1$s';
              DELETE FROM core.incoming_file WHERE id = '%1$s'\
              """
                  .formatted(file));
      case REMOVED_PERSON ->
          helper.asAdministrator(
              "UPDATE core.person SET removed_at = now() WHERE id = '%1$s';".formatted(admin.id())
                  + " DELETE FROM core.session WHERE person_id = '%s'".formatted(admin.id()));
    }
  }

  @ParameterizedTest
  @EnumSource(Change.class)
  void nothingIsGivenOutAfterAChange(Change change) {
    var file = receiveOne();
    happens(change, file);
    assertRefused(download(file), change.status, change.code);
    assertThat(records.linked()).isEmpty();
    assertThat(entries()).isEmpty();
  }

  /** After the first question, and before the second. The address exists by then. */
  @ParameterizedTest
  @EnumSource(Change.class)
  void nothingIsGivenOutWhenItChangesWhileTheStoreIsAsked(Change change) {
    var file = receiveOne();
    records.afterLink(1, () -> happens(change, file));
    assertRefused(download(file), change.status, change.code);
    assertThat(records.linked()).hasSize(1);
    assertThat(entries()).isEmpty();
  }

  /** The same, while the download already waits for the file. */
  @Test
  void aVirusThatIsWrittenFirstWins() throws Exception {
    var file = receiveOne();
    var answer =
        helper.whileItChanges(
            "UPDATE core.incoming_file SET virus_found_at = '%s' WHERE id = '%s'"
                .formatted(clock.instant(), file),
            () -> download(file));
    assertRefused(answer, 404, "not-found");
    assertThat(entries()).isEmpty();
  }

  /** In the order of all locks: whoever waits for the Request holds nothing that comes later. */
  @Test
  void whoWaitsForTheRequestHoldsNoFile() throws Exception {
    var file = receiveOne();
    var answer =
        helper.whileOneWaits(
            lockOfRequest(),
            () -> download(file),
            () -> {
              assertThat(helper.asAdministrator(lockOf(file) + " SKIP LOCKED")).hasSize(1);
              assertThat(
                      helper.asAdministrator(
                          "SELECT id FROM transfers.delivery WHERE request_id = '%s' FOR UPDATE SKIP LOCKED"
                              .formatted(opened.request())))
                  .hasSize(1);
            });
    given(answer);
  }

  /**
   * The form before the Request, and the Delivery before the file. Nobody else has it meanwhile.
   */
  @Test
  void itHoldsTheFormAndTheDeliveryInTheirOrder() throws Exception {
    var file = receiveOne();
    var pack =
        """
        SELECT p.id FROM transfers.signing_pack p JOIN transfers.request r ON r.pack_id = p.id
        WHERE r.id = '%s' FOR UPDATE OF p\
        """
            .formatted(opened.request());
    var delivery =
        "SELECT id FROM transfers.delivery WHERE request_id = '%s' FOR UPDATE"
            .formatted(opened.request());
    given(
        helper.whileOneWaits(
            pack,
            () -> download(file),
            () -> assertThat(helper.asAdministrator(lockOfRequest() + " SKIP LOCKED")).hasSize(1)));
    given(
        helper.whileOneWaits(
            delivery,
            () -> download(file),
            () -> assertThat(helper.asAdministrator(lockOf(file) + " SKIP LOCKED")).hasSize(1)));
  }

  /** A second download waits for the first, and for nothing that the first one still needs. */
  @Test
  void twoThatWaitForOneFileBothFinish() throws Exception {
    var file = receiveOne();
    var staff = practices.person(practice, "STAFF");
    var theirs = practices.sessionOf(staff);
    for (var answer :
        helper.whileLocked(
            lockOf(file), () -> download(file), () -> download(theirs, staff, file))) {
      given(answer.get());
    }
    assertThat(entries()).hasSize(2);
  }

  /** What is done to a file that the practice has. Each waits for a download that came first. */
  enum Meanwhile {
    SUSPENSION("UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%3$s'"),
    VIRUS("UPDATE core.incoming_file SET virus_found_at = '%1$s' WHERE id = '%2$s'"),
    /** As the stories 4.8 and 4.10 will do it. */
    REMOVAL(
        """
        UPDATE core.incoming_file SET state = 'REMOVING', removing_since = '%1$s',
          next_try = '%1$s', name = NULL WHERE id = '%2$s'\
        """);

    private final String sql;

    Meanwhile(String sql) {
      this.sql = sql;
    }
  }

  private String sqlOf(Meanwhile what, String file) {
    return what.sql.formatted(clock.instant(), file, practice.id());
  }

  @ParameterizedTest
  @EnumSource(Meanwhile.class)
  void aDownloadThatCameFirstIsFinishedFirst(Meanwhile what) throws Exception {
    var file = receiveOne();
    Callable<String> download = () -> given(download(file));
    Callable<String> change =
        () -> String.join("", helper.asAdministrator(sqlOf(what, file) + " RETURNING 'changed'"));
    var answers = helper.whileLocked(lockOf(file), download, change);
    assertThat(answers.get(0).get()).startsWith("https://store.example/");
    assertThat(answers.get(1).get()).isEqualTo("changed");
    assertThat(entries()).hasSize(1);
    assertThat(firstDownload(file)).isNotEqualTo("never");
    assertRefused(
        download(file),
        what == Meanwhile.SUSPENSION ? 403 : 404,
        what == Meanwhile.SUSPENSION ? "practice-suspended" : "not-found");
  }

  @Test
  void aRemovalThatCameFirstWins() throws Exception {
    var file = receiveOne();
    assertRefused(
        helper.whileItChanges(sqlOf(Meanwhile.REMOVAL, file), () -> download(file)),
        404,
        "not-found");
    assertThat(entries()).isEmpty();
  }

  /** An hour after the release, the original goes. It changes the same row, in both orders. */
  @Test
  void theRemovalOfTheOriginalAndADownloadDoNotDisturbEachOther() throws Exception {
    var file = receiveOne();
    clock.forward(Duration.ofHours(2));
    Callable<String> download = () -> given(download(file));
    Callable<String> removal =
        () -> {
          removals.runDue();
          return "removed";
        };
    // The removal waits for the practice, which the download has, and goes on after it.
    for (var work : helper.whileLocked(lockOf(file), download, removal)) {
      assertThat(work.get()).isNotEmpty();
    }
    var gone =
        "SELECT original_gone_at IS NOT NULL FROM core.incoming_file WHERE id = '%s'"
            .formatted(file);
    assertThat(one(gone)).isEqualTo("t");
    assertThat(firstDownload(file)).isNotEqualTo("never");
    given(download(file));
    assertThat(one(gone)).isEqualTo("t");
    assertThat(entries()).hasSize(2);
  }

  @Test
  void aBlockedFileIsNamedOnThePageAndTheOthersStayThere() {
    var files = receive(opened, Compared.MATCHED, Compared.MATCHED);
    happens(Change.VIRUS, files.get(0));
    assertThat(page(opened).getList("rounds[0].files.blocked", Boolean.class))
        .containsExactly(true, false);
    assertRefused(download(files.get(0)), 404, "not-found");
    assertThat(given(download(files.get(1)))).contains("7KQ-4TX-2.pdf");
  }

  @Test
  void afterTheSuspensionItWorksAgain() {
    var file = receiveOne();
    practices.suspend(practice);
    assertRefused(download(file), 403, "practice-suspended");
    helper.asAdministrator(
        "UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%s'".formatted(practice.id()));
    given(download(file));
  }

  /** What was sent, and isn't released. */
  @Test
  void aFileThatIsStillCheckedIsNotFound() {
    var ready = sender.upload(opened, NAME);
    sender.check(ready, Compared.MATCHED);
    var open = sender.upload(opened, "2 " + NAME);
    var refused = sender.upload(opened, "3 " + NAME);
    sender.check(refused, new Answer.Refused(RefusedWhy.PASSWORD, null));
    for (var file : List.of(ready, open, refused)) {
      assertRefused(download(file), 404, "not-found");
    }
    assertThat(page(opened).getList("rounds")).isEmpty();
    assertThat(records.linked()).isEmpty();
  }

  // Later

  @ParameterizedTest
  @ValueSource(strings = {"SENT", "COMPLETE"})
  void itWorksInEveryStatusWhileTheFileIsThere(String status) {
    var file = receiveOne();
    helper.asAdministrator(
        "SET LOCAL session_replication_role = replica; UPDATE transfers.request SET status = '%s' WHERE id = '%s'"
            .formatted(status, opened.request()));
    given(download(file));
  }

  @Test
  void itWorksWhileTheAddressOfTheOldPracticeIsOnHold() {
    var file = receiveOne();
    practices.proposeAddress(practice, CLINIC.entry(), "new@listing.example");
    given(download(file));
  }

  // The store

  /** What the log says meanwhile about a received file. */
  private static List<String> loggedWhile(Runnable work) {
    var logged = new CopyOnWriteArrayList<String>();
    var recorder =
        new Handler() {
          @Override
          public void publish(LogRecord entry) {
            logged.add(entry.getMessage());
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    var logger = Logger.getLogger(RecordDownloads.class.getName());
    logger.addHandler(recorder);
    try {
      work.run();
    } finally {
      logger.removeHandler(recorder);
    }
    return logged;
  }

  @Test
  void withoutTheStoreNothingIsWrittenDown() {
    var file = receiveOne();
    records.goDown();
    var logged = loggedWhile(() -> assertRefused(download(file), 503, "temporarily-unavailable"));
    assertThat(logged)
        .containsExactly(
            "No address for the file %s: %s"
                .formatted(file, TemporarilyUnavailableException.class.getName()));
    assertThat(entries()).isEmpty();
    assertThat(firstDownload(file)).isEqualTo("never");
    records.comeBack();
    given(download(file));
  }

  @Test
  void aFileThatTheStoreHasNotOrOnlyAPartOfIsNotGivenOut() {
    var file = receiveOne();
    records.cut(storedName(file));
    assertRefused(download(file), 503, "temporarily-unavailable");
    records.lose(storedName(file));
    // infra/README.md tells people to look for exactly this.
    assertThat(loggedWhile(() -> assertRefused(download(file), 503, "temporarily-unavailable")))
        .containsExactly("The file %s was received, and it isn't in its store".formatted(file));
    assertThat(entries()).isEmpty();
  }

  // The limit

  /** By somebody of the practice, or by one person. */
  private void downloadedBefore(Opened of, int times, UUID by) {
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        SELECT gen_random_uuid(), 'FILE_DOWNLOADED', '%s', 'PERSON', '%s', '%s',
          '{"NUMBER": 1, "ROUND": 1}', '%s' FROM generate_series(1, %d)\
        """
            .formatted(clock.instant(), by, of.request(), practice.id(), times));
  }

  @Test
  void afterTooManyOnlyThisRequestWaitsUntilADayIsOver() {
    var file = receiveOne();
    var theirs = receive(other, Compared.MATCHED).getFirst();
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(1)));
    session = practices.sessionOf(admin);
    var colleague = practices.person(practice, "STAFF").id();
    downloadedBefore(opened, 599, colleague);
    clock.forward(Duration.ofMinutes(1));
    given(download(file));
    var answer = download(file);
    assertRefused(answer, 429, "too-many-downloads");
    var until = SignInHelper.START.plus(Duration.ofDays(2));
    assertThat(answer.jsonPath().getString("nextAt")).isEqualTo(until.toString());
    assertThat(entries()).hasSize(600);
    given(
        postIn(
            session, path(practice, other.request(), theirs), Map.of("openedBy", admin.email())));
    clock.stopAt(until);
    session = practices.sessionOf(admin);
    given(download(file));
  }

  /** So that the others still get the files. */
  @Test
  void onePersonGetsAtMostHalf() {
    var file = receiveOne();
    downloadedBefore(opened, 299, admin.id());
    given(download(file));
    assertRefused(download(file), 429, "too-many-downloads");
    var staff = practices.person(practice, "STAFF");
    given(download(practices.sessionOf(staff), staff, file));
  }

  @Test
  void theSuperAdminChoosesHowMany() {
    var file = receiveOne();
    helper.asAdministrator("INSERT INTO core.setting VALUES ('download.per-day', 100)");
    downloadedBefore(opened, 50, admin.id());
    assertRefused(download(file), 429, "too-many-downloads");
    var staff = practices.person(practice, "STAFF");
    var theirs = practices.sessionOf(staff);
    given(download(theirs, staff, file));
    downloadedBefore(opened, 49, UUID.randomUUID());
    assertRefused(download(theirs, staff, file), 429, "too-many-downloads");
  }

  /** Both find a free place at first. Under the lock, only one does. */
  @Test
  void twoAtOnceCannotBothBeTheLast() throws Exception {
    var file = receiveOne();
    var staff = practices.person(practice, "STAFF");
    var theirs = practices.sessionOf(staff);
    // By neither of the two, or the half of one person would already be over.
    downloadedBefore(opened, 599, UUID.randomUUID());
    var answers =
        helper.whileLocked(
            lockOfRequest(), () -> download(file), () -> download(theirs, staff, file));
    assertThat(List.of(answers.get(0).get().statusCode(), answers.get(1).get().statusCode()))
        .containsExactlyInAnyOrder(200, 429);
    assertThat(entries()).hasSize(600);
  }

  /** The half of one person is counted again under the lock, too. */
  @Test
  void thePartOfOnePersonIsCountedAgainUnderTheLock() {
    var file = receiveOne();
    records.afterLink(1, () -> downloadedBefore(opened, 300, admin.id()));
    assertRefused(download(file), 429, "too-many-downloads");
    assertThat(records.linked()).hasSize(1);
    assertThat(entries()).hasSize(300);
  }

  // At the same moment

  /** Also while the practice has a free place at the store, which is there for a colleague. */
  @Test
  void onePersonAsksTheStoreForOneFileAtATime() throws Exception {
    var file = receiveOne();
    var isThere = new CountDownLatch(1);
    var goesOn = new CountDownLatch(1);
    records.afterLink(
        1,
        () -> {
          isThere.countDown();
          waitFor(goesOn);
        });
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      try {
        var one = callers.submit(() -> download(file));
        waitFor(isThere);
        assertRefused(download(file), 503, "temporarily-unavailable");
        assertThat(records.linked()).hasSize(1);
        goesOn.countDown();
        given(one.get());
      } finally {
        goesOn.countDown();
      }
    }
    assertThat(entries()).hasSize(1);
    given(download(file));
  }

  /**
   * All places at the store are the same for every practice. While two people of this one wait
   * there, a third one and a second question of the first are refused at once, and another practice
   * gets its file.
   */
  @Test
  void onePracticeNeverKeepsTheOthersFromTheStore() throws Exception {
    var file = receiveOne();
    // What is due goes first, because the next one to open takes the newest email for its own.
    emails.sendDue();
    var clinic =
        requests
            .open(
                stranger,
                How.DRAWN,
                List.of(
                    new Asked(
                        UUID.fromString("0197e000-0000-7000-8000-0000000000ec"),
                        "Yabby Clinic",
                        "Orange",
                        "0255506060",
                        "HHH-HHJ")))
            .getFirst();
    var theirFile = sender.upload(clinic, NAME);
    send(clinic, theirFile).then().statusCode(200);
    sender.check(theirFile, Compared.MATCHED);
    releases.runDue();
    var theirs = practices.person(stranger, "PRACTICE_ADMIN");
    var theirSession = practices.sessionOf(theirs);
    var second = practices.person(practice, "STAFF");
    var third = practices.addStaff(practice);
    var secondSession = practices.sessionOf(second);
    var thirdSession = practices.sessionOf(third);
    var isThere = new CountDownLatch(2);
    var goesOn = new CountDownLatch(1);
    for (var number = 1; number <= 2; number++) {
      records.afterLink(
          number,
          () -> {
            isThere.countDown();
            waitFor(goesOn);
          });
    }
    try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
      try {
        var one = callers.submit(() -> download(file));
        var two = callers.submit(() -> download(secondSession, second, file));
        waitFor(isThere);
        assertRefused(download(file), 503, "temporarily-unavailable");
        assertRefused(download(thirdSession, third, file), 503, "temporarily-unavailable");
        assertThat(records.linked()).hasSize(2);
        assertThat(entries()).isEmpty();
        given(
            postIn(
                theirSession,
                path(stranger, clinic.request(), theirFile),
                Map.of("openedBy", theirs.email())));
        goesOn.countDown();
        given(one.get());
        given(two.get());
      } finally {
        goesOn.countDown();
      }
    }
    given(download(thirdSession, third, file));
    assertThat(entries()).hasSize(4);
  }

  private static void waitFor(CountDownLatch moment) {
    try {
      assertThat(moment.await(30, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  // At the release

  @Test
  void theReplyInboxHearsOnceThatItArrivedAndNothingElse() {
    receive(opened, Compared.MATCHED, Compared.NOT_FOUND);
    emails.sendDue();
    var told = toTheInbox();
    assertThat(told).hasSize(1);
    assertThat(told.getFirst().subject() + told.getFirst().text())
        .contains("7KQ-4TX")
        .doesNotContain("Zoë", CLINIC.name(), "7KQ-4TX-1", "MATCHED", "1961");
    releases.runDue();
    emails.sendDue();
    assertThat(one("SELECT count(*) FROM core.email WHERE template = 'RECORD_ARRIVED'"))
        .isEqualTo("1");
  }

  /**
   * No flow gets here: only a practice that was checked with its inbox can ask for files, and it
   * never loses what was checked last. So the one step is asked by itself, once with the inbox and
   * once after the checks were taken away behind the back of the program.
   */
  @Test
  void withoutAReplyInboxNobodyIsTold() {
    var file = receiveOne();
    assertThat(arrivalEmails()).isEqualTo("1");
    helper.asAdministrator("DELETE FROM core.email WHERE template = 'RECORD_ARRIVED'");
    tellAgain(file);
    assertThat(arrivalEmails()).isEqualTo("1");
    helper.asAdministrator("DELETE FROM core.email WHERE template = 'RECORD_ARRIVED'");
    helper.asAdministrator(
        "SET LOCAL session_replication_role = replica; DELETE FROM core.practice_check WHERE practice_id = '%s'"
            .formatted(practice.id()));
    tellAgain(file);
    assertThat(arrivalEmails()).isEqualTo("0");
  }

  private String arrivalEmails() {
    return one("SELECT count(*) FROM core.email WHERE template = 'RECORD_ARRIVED'");
  }

  /**
   * The step of the release that tells the practice. Nothing outside its package can ask for it.
   */
  private void tellAgain(String file) {
    var delivery =
        UUID.fromString(
            one("SELECT subject_id FROM core.incoming_file WHERE id = '%s'".formatted(file)));
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          try {
            var tell = ArrivalNotices.class.getDeclaredMethod("tell", Connection.class, UUID.class);
            tell.setAccessible(true);
            tell.invoke(ClientProxy.unwrap(arrivals), connection, delivery);
          } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
          }
          return null;
        });
  }

  /** It waits while the practice is suspended, and isn't sent when nothing is left to open. */
  @Test
  void theEmailWaitsForTheEndOfASuspensionAndIsNotSentForFilesThatAreGone() {
    var file = receiveOne();
    practices.suspend(practice);
    emails.sendDue();
    assertThat(toTheInbox()).isEmpty();
    helper.asAdministrator(
        "UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%s'".formatted(practice.id()));
    happens(Change.DELETED, file);
    clock.forward(Duration.ofHours(1));
    emails.sendDue();
    assertThat(toTheInbox()).isEmpty();
  }

  /** Without the receipts, which only name it for the answers. */
  private List<Email> toTheInbox() {
    return SentEmails.all().stream().filter(email -> email.to().equals(INBOX)).toList();
  }

  private String notDelivered() {
    return one(
        "SELECT count(*) FROM core.history WHERE type = 'ARRIVAL_EMAIL_NOT_DELIVERED' AND actor_kind = 'JOB' AND subject_id = '%s' AND details = '{}'"
            .formatted(opened.request()));
  }

  /** Nobody signs in for files that nobody can download, or that a colleague has already. */
  @ParameterizedTest
  @CsvSource({"VIRUS_IN_ALL, 0", "DOWNLOADED, 0", "VIRUS_IN_ONE, 1"})
  void theEmailIsSentOnlyWhileItIsNeeded(String what, int times) {
    var files = receive(opened, Compared.MATCHED, Compared.MATCHED);
    switch (what) {
      case "VIRUS_IN_ALL" -> files.forEach(file -> happens(Change.VIRUS, file));
      case "VIRUS_IN_ONE" -> happens(Change.VIRUS, files.getFirst());
      default -> given(download(files.getFirst()));
    }
    emails.sendDue();
    assertThat(toTheInbox()).hasSize(times);
    // Nobody misses one that wasn't needed.
    assertThat(notDelivered()).isEqualTo("0");
  }

  /** The provider says it twice. */
  @ParameterizedTest
  @CsvSource({"RETURNED, 1", "NO_MAILBOX, 1", "COMPLAINT, 0"})
  void anEmailThatComesBackIsSaidOnce(EmailReports.Kind kind, String times) {
    receiveOne();
    emails.sendDue();
    assertThat(toTheInbox()).hasSize(1);
    var id = one("SELECT message_id FROM core.email WHERE template = 'RECORD_ARRIVED'");
    for (var time = 0; time < 2; time++) {
      report(new EmailReports.Report(id, kind, "arrival"));
    }
    assertThat(notDelivered()).isEqualTo(times);
    assertThat(page(opened).getList("rounds[0].files")).hasSize(1);
  }

  /** It was too late after a long suspension, and nobody has seen the files. */
  @Test
  void anEmailThatNeverLeftIsSaid() {
    receiveOne();
    practices.suspend(practice);
    emails.sendDue();
    clock.forward(Duration.ofDays(8));
    helper.asAdministrator(
        "UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%s'".formatted(practice.id()));
    emails.sendDue();
    assertThat(toTheInbox()).isEmpty();
    assertThat(notDelivered()).isEqualTo("1");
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
}
