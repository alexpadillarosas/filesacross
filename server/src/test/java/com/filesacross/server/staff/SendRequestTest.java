package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.Audience;
import com.filesacross.core.email.EmailRefusedException;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.Links;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.email.Template;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.server.files.LocalFileStore;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.EndNotices;
import com.filesacross.transfers.requests.LinkExtensions;
import com.filesacross.transfers.requests.OpenResult;
import com.filesacross.transfers.requests.OpenedRequest;
import com.filesacross.transfers.requests.PatientMessages;
import com.filesacross.transfers.requests.ReadingPlaces;
import com.filesacross.transfers.requests.ReminderPlans;
import com.filesacross.transfers.requests.RequestAnswers;
import com.filesacross.transfers.requests.RequestEmails;
import com.filesacross.transfers.requests.RequestHistoryEntry;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Requests;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.SentForms;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusRefusedException;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A Request goes to its Old Practice (Story 3.3, FR-9). */
@ServerTest
class SendRequestTest {

  private static final Duration TO_UNDO = Duration.ofSeconds(10);
  private static final String PHONE = "0255501199";
  private static final String FEE = "\n\n**If you charge a fee, the patient pays it, not us.**\n\n";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Sendings sendings;
  @Inject RequestEmails requestEmails;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Outbox outbox;
  @Inject EmailSender recording;
  @Inject SendingAddress from;
  @Inject UploadLinks links;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;
  @Inject CleanUp cleanUp;
  @Inject DataSource dataSource;
  @Inject ReadingPlaces places;
  @Inject RequestAnswers requestAnswers;
  @Inject EndNotices notices;
  @Inject PatientMessages messages;
  @Inject ReminderPlans reminders;
  @Inject LinkExtensions extensions;
  @Inject UploadSwitch uploads;
  @Inject LinkKeys linkKeys;

  private final List<EmailReports.Report> reports = new ArrayList<>();

  private Both both;
  private Person staff;
  private String session;
  private String pack;

  /** Two signed Requests of one pack, to two Old Practices. */
  private String first;

  private String second;
  private String address;
  private String secondAddress;

  @BeforeEach
  void twoSignedRequestsOfACheckedPractice() {
    helper.startEmpty();
    both = practices.add();
    practices.nothingIsSigned();
    practices.checkCompletely(both.one(), PHONE);
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    pack = both.one().signingPack().toString();
    first = both.one().request().toString();
    second =
        helper
            .asAdministrator(
                """
                INSERT INTO transfers.request (id, pack_id, entry_id, reference, status,
                  status_since, created_at, practice_id)
                SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-QQQ', status, status_since,
                  created_at, practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
                """
                    .formatted(both.other().directoryEntry(), first))
            .getFirst();
    address = practices.confirmAddress(both.one(), both.one().directoryEntry());
    secondAddress = practices.confirmAddress(both.one(), both.other().directoryEntry());
    move(first, Status.READY_TO_SEND);
    move(second, Status.READY_TO_SEND);
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    reports.clear();
  }

  @AfterEach
  void asBefore() {
    failNoMore();
    clock.runNormally();
  }

  private void move(String request, Status to) {
    inPractice(connection -> {
      lifecycle.change(connection, Actor.VISITOR, UUID.fromString(request), to, null);
      return null;
    });
  }

  private <T> T inPractice(Transactions.Work<T> work) {
    return transactions.run(PracticeScope.of(both.one().id()), work);
  }

  private String path(String request, String what) {
    return "/api/staff/practices/%s/requests/%s/%s".formatted(both.one().id(), request, what);
  }

  private Response send(String request, String to, boolean urgent, int version) {
    return postIn(
        session,
        path(request, "send"),
        Map.of("pressedBy", staff.email(), "address", to, "urgent", urgent, "version", version));
  }

  private Response undo(String request, int version) {
    return postIn(
        session, path(request, "undo"), Map.of("pressedBy", staff.email(), "version", version));
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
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

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String statusOf(String request) {
    return one("SELECT status FROM transfers.request WHERE id = '%s'".formatted(request));
  }

  private String count(String table) {
    return one("SELECT count(*) FROM " + table);
  }

  private static final String GRANTS = "core.access_grant WHERE purpose = 'UPLOAD'";
  private static final String EMAILS = "core.email WHERE template = 'REQUEST'";

  /** The seconds are over, and the job runs. */
  private void afterTheSeconds() {
    clock.forward(TO_UNDO);
    sendings.runDue();
  }

  private void sent(String request, String to) {
    var version = open(request).getInt("sending.version");
    send(request, to, false, version).then().statusCode(204);
    afterTheSeconds();
    assertThat(statusOf(request)).isEqualTo("SENT");
  }

  /** Everything that a refusal could change, and not when a sending is tried again. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT (to_jsonb(t) - 'sending_next' - 'sending_tries')::text FROM transfers.request t
        UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.signing_pack t
        UNION ALL SELECT t::text FROM core.access_grant t UNION ALL SELECT t::text FROM core.email t
        UNION ALL SELECT t::text FROM transfers.directory_address t ORDER BY 1\
        """);
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, actor_id, subject_id, details) FROM core.history
        WHERE subject_id = '%s' ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(first));
  }

  private EmailWorker workerWith(EmailSender sender) {
    return workerWith(sender, links);
  }

  private EmailWorker workerWith(LinkKeys keys) {
    var origins = new Links(Sites.STAFF_ORIGIN, VISITOR_ORIGIN);
    return workerWith(recording, new UploadLinks(keys, origins, clock));
  }

  private EmailWorker workerWith(EmailSender sender, UploadLinks links) {
    var given =
        new EmailReports() {
          @Override
          public List<Report> next() {
            return List.copyOf(reports);
          }

          @Override
          public void remove(Report report) {
            reports.remove(report);
          }
        };
    return new EmailWorker(transactions, outbox, sender, given, from, links, modules, gate, clock);
  }

  private void report(String request, EmailReports.Kind kind) {
    var id =
        one(
            "SELECT message_id FROM %s AND about_id = '%s' ORDER BY id DESC LIMIT 1"
                .formatted(EMAILS, request));
    reports.add(new EmailReports.Report(id, kind, "receipt"));
    workerWith(recording).readReports();
    assertThat(reports).isEmpty();
  }

  /** As if a program had a mistake, or the database a fault. It must be undone afterwards. */
  private void failOn(String change, String table, String when) {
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

  private static final String NEVER_LEFT = "SENT_EMAIL_NEVER_LEFT JOB %s {}";

  // SEND

  /**
   * The job runs when the page has read the status already, and not yet what else belongs to it.
   */
  @Test
  void aSendingWhileItIsOpenedIsShownWhole() {
    send(first, address, false, 0).then().statusCode(204);
    var openings =
        "transfers.request_opening WHERE request_id = '%s' AND opened_by = '%s'"
            .formatted(first, staff.id());
    assertThat(count(openings)).isEqualTo("0");
    var runs = new AtomicInteger();
    var between =
        standingFor(
            DataSource.class,
            (method, arguments) -> {
              var connection = (Connection) method.invoke(dataSource, arguments);
              return standingFor(
                  Connection.class,
                  (called, with) -> {
                    if (called.getName().equals("prepareStatement")
                        && ((String) with[0]).contains("SELECT sending_version, is_urgent")
                        && runs.getAndIncrement() == 0) {
                      afterTheSeconds();
                    }
                    return called.invoke(connection, with);
                  });
            });
    var opened =
        new Requests(
                places,
                new Transactions(between),
                requestAnswers,
                notices,
                messages,
                reminders,
                extensions,
                uploads,
                linkKeys,
                gate,
                clock)
            .open(
                PracticeScope.of(both.one().id()),
                SignedIn.with(staff.id(), session),
                UUID.fromString(first),
                UUID.randomUUID());
    assertThat(runs).hasPositiveValue();
    assertThat(statusOf(first)).isEqualTo("SENT");
    assertThat(opened).isInstanceOf(OpenResult.Opened.class);
    var shown = ((OpenResult.Opened<OpenedRequest>) opened).shown();
    assertThat(shown.request().status()).isEqualTo(Status.SENT);
    assertThat(shown.sending()).isNull();
    assertThat(shown.sent()).isNotNull();
    assertThat(shown.history().entries().stream().map(RequestHistoryEntry::toString))
        .anyMatch(entry -> entry.contains("SENT"));
    // Reading it again doesn't count as opening it again.
    assertThat(count(openings)).isEqualTo("1");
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

  @Test
  void aRequestLeavesAfterTenSeconds() {
    var before = open(first);
    assertThat(before.getString("sending.address")).isEqualTo(address);
    assertThat(before.getList("sending.missing")).isEmpty();
    assertThat(before.getString("sending.pending")).isNull();
    assertThat(before.getString("sent")).isNull();

    send(first, address, true, 0).then().statusCode(204);
    var pending = open(first);
    assertThat(pending.getString("status")).isEqualTo("READY_TO_SEND");
    assertThat(pending.getString("sending.pending.by")).isEqualTo("Invented Person " + staff.id());
    assertThat(pending.getString("sending.pending.address")).isEqualTo(address);
    assertThat(pending.getLong("sending.pending.millisecondsLeft")).isEqualTo(10_000);
    assertThat(pending.getInt("sending.version")).isEqualTo(1);

    clock.forward(TO_UNDO.minusMillis(1));
    sendings.runDue();
    emails.sendDue();
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
    assertThat(SentEmails.all()).isEmpty();
    clock.forward(Duration.ofMillis(1));
    sendings.runDue();
    assertThat(statusOf(first)).isEqualTo("SENT");
    assertThat(statusOf(second)).isEqualTo("READY_TO_SEND");
    emails.sendDue();
    // In whatever order they are looked at, the one to the Patient has left by then.
    clock.forward(PersonEmails.LOOK_AGAIN);
    emails.sendDue();

    assertThat(SentEmails.all()).hasSize(2);
    assertThat(people.left())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).endsWith("@patient.example"));
    assertThat(people.others())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(address);
          assertThat(email.from()).isEqualTo(SentEmails.FROM);
          assertThat(email.sender().name()).isEqualTo("Invented Practice One, by FilesAcross");
          assertThat(email.sender().replyTo()).isEqualTo("checked@clinic.example");
          var reference =
              one("SELECT reference FROM transfers.request WHERE id = '%s'".formatted(first));
          assertThat(email.subject())
              .isEqualTo(
                  "Urgent: Records request from Invented Practice One (ref %s)"
                      .formatted(reference));
          assertThat(email.text())
              .startsWith("Hello,\n\nUrgent: A patient who has moved to our practice has asked")
              .contains(FEE)
              .contains("type " + reference + ", or phone us on (02) 5550 1199.")
              .containsOnlyOnce(VISITOR_ORIGIN + "/upload#")
              .endsWith("Thank you,\nInvented Practice One");
        });
    // 60 days by the calendar of the practice, stored once.
    assertThat(helper.asAdministrator("SELECT subject_id || ' ' || expires_at FROM " + GRANTS))
        .containsExactly(first + " 2027-02-22 01:00:10+00");
    assertThat(history())
        .containsExactly(
            "SENDING_STARTED PERSON %s %s {}".formatted(staff.id(), first),
            "REQUEST_STATUS_CHANGED JOB %s {\"STATUS\": {\"NEW\": \"SENT\", \"OLD\": \"READY_TO_SEND\"}}"
                .formatted(first),
            "PERSON_EMAILED JOB %s {\"CHOICE\": \"SENT\", \"SIGNER\": \"PATIENT\"}"
                .formatted(first));
    var after = open(first);
    assertThat(after.getString("sending")).isNull();
    assertThat(after.getString("sent.address")).isEqualTo(address);
    assertThat(after.getBoolean("sent.urgent")).isTrue();
    assertThat(after.getString("sent.emailState")).isEqualTo("SENT");
  }

  /** The setting of the practice counts from the next press on. */
  @Test
  void aPracticeChoosesTheSecondsAndTheDays() {
    helper.asAdministrator(
        """
        INSERT INTO core.practice_setting (practice_id, key, value)
        VALUES ('%1$s', 'request.undo-within', 60), ('%1$s', 'upload-link.length', 14)\
        """
            .formatted(both.one().id()));
    send(first, address, false, 0).then().statusCode(204);
    clock.forward(Duration.ofSeconds(59));
    sendings.runDue();
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
    clock.forward(Duration.ofSeconds(1));
    sendings.runDue();
    assertThat(helper.asAdministrator("SELECT expires_at FROM " + GRANTS))
        .containsExactly("2027-01-07 01:01:00+00");
  }

  /** What the practice chose stays, and the Super Admin can allow less later. */
  @Test
  void noLinkWorksForLongerThanTheSuperAdminAllows() {
    helper.asAdministrator(
        """
        INSERT INTO core.practice_setting (practice_id, key, value)
          VALUES ('%s', 'upload-link.length', 90);
        INSERT INTO core.setting VALUES ('upload-link.longest', 75)\
        """
            .formatted(both.one().id()));
    sent(first, address);
    assertThat(
            helper.asAdministrator(
                "SELECT (expires_at AT TIME ZONE 'Australia/Sydney')::date"
                    + " - (made_at AT TIME ZONE 'Australia/Sydney')::date FROM "
                    + GRANTS))
        .containsExactly("75");
  }

  // UNDO

  @ParameterizedTest
  @ValueSource(ints = {1, 9, 10, 300})
  void untilTheJobHasSentItItCanBeUndone(int seconds) {
    send(first, address, true, 0).then().statusCode(204);
    clock.forward(Duration.ofSeconds(seconds));
    // Anybody of the practice can.
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    postIn(
            practices.sessionOf(admin),
            path(first, "undo"),
            Map.of("pressedBy", admin.email(), "version", 1))
        .then()
        .statusCode(204);
    // The answer was lost.
    var before = everything();
    undo(first, 1).then().statusCode(204);
    assertThat(everything()).isEqualTo(before);

    clock.forward(Duration.ofHours(1));
    sendings.runDue();
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
    assertThat(count(EMAILS) + count(GRANTS)).isEqualTo("00");
    assertThat(history())
        .containsExactly(
            "SENDING_STARTED PERSON %s %s {}".formatted(staff.id(), first),
            "SENDING_UNDONE PERSON %s %s {}".formatted(admin.id(), first));
    var page = open(first);
    assertThat(page.getString("sending.pending")).isNull();
    assertThat(page.getString("sending.notSent")).isNull();
    assertThat(page.getBoolean("sending.urgent")).isTrue();
  }

  @Test
  void whatHasLeftIsNotUndone() {
    sent(first, address);
    assertRefused(undo(first, 1), 409, "request-sent");
    assertThat(statusOf(first)).isEqualTo("SENT");
  }

  /** The job and "Undo" at the same moment: whichever is first counts, and never both. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void undoingAndSendingAtTheSameMoment(boolean isUndoneFirst) throws Exception {
    send(first, address, false, 0).then().statusCode(204);
    clock.forward(TO_UNDO);
    Callable<Integer> job =
        () -> {
          sendings.runDue();
          return 0;
        };
    Callable<Integer> undo = () -> undo(first, 1).statusCode();
    var lock = "SELECT 1 FROM transfers.request WHERE id = '%s' FOR UPDATE".formatted(first);
    var answers =
        isUndoneFirst ? helper.whileLocked(lock, undo, job) : helper.whileLocked(lock, job, undo);
    var undone = answers.get(isUndoneFirst ? 0 : 1).get();
    answers.get(isUndoneFirst ? 1 : 0).get();
    assertThat(undone).isEqualTo(isUndoneFirst ? 204 : 409);
    assertThat(statusOf(first)).isEqualTo(isUndoneFirst ? "READY_TO_SEND" : "SENT");
    assertThat(count(EMAILS)).isEqualTo(isUndoneFirst ? "0" : "1");
  }

  // UNDO_THEN_SEND

  @Test
  void onlyTheNewestTimeCounts() {
    send(first, address, false, 0).then().statusCode(204);
    clock.forward(Duration.ofSeconds(6));
    undo(first, 1).then().statusCode(204);
    // The first "Send" arrives a second time, and it must not start again.
    assertRefused(send(first, address, false, 0), 409, "request-changed");
    send(first, address, false, 2).then().statusCode(204);
    // Neither does the "Undo" of the first one end the second.
    assertRefused(undo(first, 1), 409, "request-changed");
    clock.forward(Duration.ofSeconds(6));
    sendings.runDue();
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
    clock.forward(Duration.ofSeconds(4));
    sendings.runDue();
    assertThat(statusOf(first)).isEqualTo("SENT");
    assertThat(count(EMAILS)).isEqualTo("1");
  }

  // TWICE

  @Test
  void pressedTwiceItIsTheSameSending() {
    send(first, address, false, 0).then().statusCode(204);
    clock.forward(Duration.ofSeconds(3));
    var before = everything();
    send(first, address, false, 0).then().statusCode(204);
    send(first, address, false, 1).then().statusCode(204);
    // Something else than what is about to leave.
    assertRefused(send(first, address, true, 1), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
    clock.forward(Duration.ofSeconds(7));
    sendings.runDue();
    sendings.runDue();
    var sent = everything();
    // The answer was lost, and it has left meanwhile.
    send(first, address, false, 0).then().statusCode(204);
    assertRefused(send(first, address, true, 0), 409, "request-sent");
    clock.forward(Duration.ofHours(1));
    sendings.runDue();
    assertThat(everything()).isEqualTo(sent);
    emails.sendDue();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertThat(count(GRANTS)).isEqualTo("1");
  }

  @Test
  void inTwoWindowsAtTheSameMomentItIsOneSending() throws Exception {
    var answers =
        helper.whileLocked(
            "SELECT 1 FROM core.practice FOR UPDATE",
            () -> send(first, address, false, 0).statusCode(),
            () -> send(first, address, false, 0).statusCode());
    assertThat(List.of(answers.get(0).get(), answers.get(1).get())).containsExactly(204, 204);
    assertThat(history()).hasSize(1);
    clock.forward(TO_UNDO);
    Callable<Integer> job =
        () -> {
          sendings.runDue();
          return 0;
        };
    helper.whileLocked("SELECT 1 FROM core.practice FOR UPDATE", job, job);
    assertThat(count(EMAILS) + count(GRANTS)).isEqualTo("11");
    // It started, it was sent, and the Patient is emailed.
    assertThat(history()).hasSize(3);
  }

  /** Whatever fails last, nothing of it happened, and the next run does all of it once. */
  @ParameterizedTest
  @ValueSource(strings = {"core.access_grant", "core.email", "core.history"})
  void aFailureLeavesEverythingAsItWas(String table) {
    send(first, address, false, 0).then().statusCode(204);
    clock.forward(TO_UNDO);
    var before = everything();
    failOn("INSERT", table, "true");
    sendings.runDue();
    assertThat(everything()).isEqualTo(before);
    failNoMore();
    // Not every five seconds.
    clock.forward(Duration.ofSeconds(59));
    sendings.runDue();
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
    assertThat(open(first).getLong("sending.pending.millisecondsLeft")).isZero();
    clock.forward(Duration.ofSeconds(1));
    sendings.runDue();
    assertThat(statusOf(first)).isEqualTo("SENT");
    assertThat(count(EMAILS) + count(GRANTS)).isEqualTo("11");
  }

  private static final String TRIES =
      "SELECT concat_ws(' ', sending_tries, sending_next, sending_at) FROM transfers.request WHERE id = '%s'";

  /** It doesn't stay in front of the others, and somebody hears of it when it never works. */
  @Test
  void aSendingThatAlwaysFailsEndsAndTheOthersLeave() {
    send(first, address, false, 0).then().statusCode(204);
    send(second, secondAddress, false, 0).then().statusCode(204);
    failOn("INSERT", "core.access_grant", "NEW.subject_id = '%s'".formatted(first));
    afterTheSeconds();
    assertThat(statusOf(second)).isEqualTo("SENT");
    assertThat(one(TRIES.formatted(first)))
        .isEqualTo("1 2026-12-24 01:01:10+00 2026-12-24 01:00:10+00");
    // It can still be undone, and then it begins anew.
    undo(first, 1).then().statusCode(204);
    assertThat(one(TRIES.formatted(first))).isEqualTo("0");
    send(first, address, false, 2).then().statusCode(204);
    afterTheSeconds();
    for (var minute = 1; minute < 9; minute++) {
      clock.forward(Duration.ofMinutes(1));
      sendings.runDue();
    }
    assertThat(one(TRIES.formatted(first))).startsWith("9 ");
    assertThat(open(first).getString("sending.pending.address")).isEqualTo(address);
    clock.forward(Duration.ofMinutes(1));
    sendings.runDue();

    assertThat(one(TRIES.formatted(first))).isEqualTo("0");
    assertThat(history().getLast())
        .isEqualTo("SENDING_STOPPED JOB %s {\"REASON\": \"OUR_FAULT\"}".formatted(first));
    var page = open(first);
    assertThat(page.getString("status")).isEqualTo("READY_TO_SEND");
    assertThat(page.getString("sending.pending")).isNull();
    assertThat(page.getString("sending.notSent")).isEqualTo("OUR_FAULT");
    assertThat(page.getList("sending.missing")).isEmpty();
    failNoMore();
    sent(first, address);
  }

  /** While the database is away, nothing can be written down, so no try is used up. */
  @Test
  void aDatabaseThatIsAwayStopsNothingForGood() {
    send(first, address, false, 0).then().statusCode(204);
    failOn("UPDATE", "transfers.request", "true");
    clock.forward(TO_UNDO);
    for (var run = 0; run < 15; run++) {
      sendings.runDue();
    }
    assertThat(one(TRIES.formatted(first))).startsWith("0 ");
    failNoMore();
    sendings.runDue();
    assertThat(statusOf(first)).isEqualTo("SENT");
  }

  private Sendings sendingsWith(Clock clock) {
    return new Sendings(transactions, lifecycle, requestEmails, links, gate, clock);
  }

  /** The emails use the same thread. What is left stays due. */
  @Test
  void aRunEndsAfterAMinuteOrWhenTheServerStops() {
    send(first, address, false, 0).then().statusCode(204);
    send(second, secondAddress, false, 0).then().statusCode(204);
    clock.forward(TO_UNDO);
    var stopped = sendingsWith(clock);
    stopped.stop();
    stopped.runDue();
    assertThat(count(GRANTS)).isEqualTo("0");
    var slow =
        new TestClock() {
          @Override
          public Instant instant() {
            clock.forward(Duration.ofSeconds(25));
            return clock.instant();
          }
        };
    sendingsWith(slow).runDue();
    assertThat(count(GRANTS)).isEqualTo("1");
    sendings.runDue();
    assertThat(count(GRANTS)).isEqualTo("2");
  }

  // CONDITION_ENDS, and every condition when somebody presses

  /**
   * What ends, and the reason for it. "Pressing" is null when the gate refuses it with a code of
   * its own.
   */
  static List<List<String>> conditions() {
    return List.of(
        List.of(
            "UPDATE transfers.request SET send_by = '2026-12-24T01:00:05Z' WHERE id = '%s'",
            "SIGNATURE_TOO_OLD", "request-not-ready"),
        List.of("DELETE FROM transfers.signed_recipient", "NEW_SIGNATURE", "request-not-ready"),
        List.of("DELETE FROM transfers.patient_check", "PATIENT_CHECK", "request-not-ready"),
        List.of(
            "UPDATE transfers.patient_check SET state = 'WITHDRAWN'",
            "PATIENT_CHECK",
            "request-not-ready"),
        List.of(
            """
            ALTER TABLE transfers.signing_pack DISABLE TRIGGER keep_signed;
            UPDATE transfers.signing_pack SET someone_else_signs = true;
            ALTER TABLE transfers.signing_pack ENABLE TRIGGER keep_signed\
            """,
            "SIGNER_CHECK",
            "request-not-ready"),
        List.of("DELETE FROM transfers.directory_address", "ADDRESS", "request-not-ready"),
        List.of(
            """
            DELETE FROM transfers.directory_address;
            INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
              called_by, called_at, needs_second, state, practice_id)
            SELECT gen_random_uuid(), entry_id, gen_random_uuid(), phone, listing, address,
              called_by, called_at, true, 'WAITING', practice_id
            FROM transfers.directory_call WHERE state = 'CONFIRMED'\
            """,
            "SECOND_PERSON",
            "request-not-ready"),
        List.of(TwoPractices.MARKED, "POSSIBLE_DUPLICATE", "request-not-ready"),
        List.of(
            """
            ALTER TABLE transfers.directory_address DISABLE TRIGGER check_address_problem;
            UPDATE transfers.directory_address SET problem = 'RETURNED';
            ALTER TABLE transfers.directory_address ENABLE TRIGGER check_address_problem\
            """,
            "ADDRESS_STOPPED",
            "request-not-ready"),
        List.of(
            """
            INSERT INTO transfers.address_change (id, entry_id, form_id, phone, listing, old_address,
              new_address, old_mark, proposed_by, proposed_at, remind_at, decide_by, state, practice_id)
            SELECT gen_random_uuid(), a.entry_id, gen_random_uuid(), '0255501001',
              'https://listing.example/called', a.address, 'new@old.example', a.mark,
              (SELECT id FROM core.person WHERE practice_id = r.practice_id LIMIT 1), now(),
              now() + interval '1 day', now() + interval '3 days', 'PENDING', r.practice_id
            FROM transfers.request r JOIN transfers.directory_address a USING (entry_id)
            WHERE r.id = '%s'\
            """,
            "CHANGE_PROPOSED", "request-not-ready"),
        List.of(
            """
            SET LOCAL session_replication_role = replica;
            UPDATE transfers.directory_address SET address = 'new@old.example', problem = NULL\
            """,
            "ADDRESS_CHANGED",
            "address-changed"),
        List.of(
            "UPDATE core.practice SET identity_version = identity_version + 1",
            "PRACTICE_NOT_CHECKED",
            "practice-not-checked"),
        List.of(
            "UPDATE core.practice_product SET switched_on = false", "PRODUCT_OFF", "product-off"),
        List.of(
            "UPDATE core.practice SET status = 'SUSPENDED'",
            "PRACTICE_SUSPENDED",
            "practice-suspended"));
  }

  /**
   * In the seconds after somebody pressed: nothing leaves, and the page and the History say why.
   */
  @ParameterizedTest
  @MethodSource("conditions")
  void whatEndsInTheSecondsStopsTheSending(List<String> condition) {
    send(first, address, false, 0).then().statusCode(204);
    clock.forward(Duration.ofSeconds(5));
    helper.asAdministrator(condition.get(0).formatted(first));
    clock.forward(Duration.ofSeconds(5));
    sendings.runDue();
    emails.sendDue();

    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
    assertThat(count(EMAILS) + count(GRANTS)).isEqualTo("00");
    assertThat(SentEmails.all()).isEmpty();
    assertThat(history().getLast())
        .isEqualTo(
            "SENDING_STOPPED JOB %s {\"REASON\": \"%s\"}".formatted(first, condition.get(1)));
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    var page = open(first);
    assertThat(page.getString("sending.notSent")).isEqualTo(condition.get(1));
    assertThat(page.getString("history[0].event")).isEqualTo("SENDING_STOPPED");
    assertThat(page.getString("history[0].notSent")).isEqualTo(condition.get(1));
    assertThat(page.getString("sending.pending")).isNull();
    // Only once, however often the job runs.
    var before = everything();
    sendings.runDue();
    assertThat(everything()).isEqualTo(before);
  }

  @ParameterizedTest
  @MethodSource("conditions")
  void whatIsMissingBeforeIsRefusedAndShown(List<String> condition) {
    helper.asAdministrator(condition.get(0).formatted(first));
    clock.forward(Duration.ofSeconds(5));
    if (!List.of("ADDRESS_CHANGED", "PRACTICE_SUSPENDED").contains(condition.get(1))) {
      assertThat(open(first).getList("sending.missing")).containsExactly(condition.get(1));
    }
    var before = everything();
    var status = List.of("request-not-ready", "address-changed").contains(condition.get(2));
    assertRefused(send(first, address, false, 0), status ? 409 : 403, condition.get(2));
    assertThat(everything()).isEqualTo(before);
  }

  /** All of it at once, and no address that nobody may use. */
  @Test
  void everythingThatIsMissingIsShownTogether() {
    helper.asAdministrator("DELETE FROM transfers.patient_check");
    helper.asAdministrator("DELETE FROM transfers.directory_address");
    helper.asAdministrator("DELETE FROM transfers.signed_recipient");
    helper.asAdministrator("UPDATE core.practice SET identity_version = identity_version + 1");
    var page = open(first);
    assertThat(page.getList("sending.missing"))
        .containsExactly("NEW_SIGNATURE", "PATIENT_CHECK", "ADDRESS", "PRACTICE_NOT_CHECKED");
    assertThat(page.getString("sending.address")).isNull();
  }

  /** Whoever pressed must still be able to send when it leaves. Signing out changes nothing. */
  @ParameterizedTest
  @CsvSource({
    "'UPDATE core.person SET removed_at = now(), set_up_at = NULL WHERE id = ''%s''', SENDER_LEFT",
    "'UPDATE core.person SET reset_at = now(), set_up_at = NULL WHERE id = ''%s''', SENDER_LEFT",
    "'DELETE FROM core.session WHERE person_id = ''%s''', -"
  })
  void whoeverPressedMustStillBeThere(String what, String reason) {
    send(first, address, false, 0).then().statusCode(204);
    helper.asAdministrator(what.formatted(staff.id()));
    afterTheSeconds();
    assertThat(statusOf(first)).isEqualTo(reason.equals("-") ? "SENT" : "READY_TO_SEND");
    assertThat(
            one(
                "SELECT coalesce(not_sent, '-') FROM transfers.request WHERE id = '%s'"
                    .formatted(first)))
        .isEqualTo(reason);
  }

  /** What was closed in the seconds doesn't leave, and opened again it isn't about to leave. */
  @Test
  void closingItEndsTheSendingToo() {
    send(first, address, false, 0).then().statusCode(204);
    postIn(
            session,
            path(first, "close"),
            Map.of(
                "status",
                "READY_TO_SEND",
                "since",
                helper.sinceOf(first),
                "telling",
                "NOBODY",
                "pressedBy",
                staff.email(),
                "choice",
                "NOT_NEEDED"))
        .then()
        .statusCode(204);
    assertRefused(undo(first, 1), 409, "request-ended");
    assertRefused(send(first, address, false, 0), 409, "request-ended");
    move(first, Status.READY_TO_SEND);
    afterTheSeconds();
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
    assertRefused(send(first, address, false, 0), 409, "request-changed");
  }

  @Test
  void whatNobodySignedIsNotSent() {
    var unsigned = both.other();
    var scope = PracticeScope.of(unsigned.id());
    var person = practices.person(unsigned, "STAFF");
    practices.checkCompletely(unsigned, "0355501199");
    var answer =
        postIn(
            practices.sessionOf(person),
            "/api/staff/practices/%s/requests/%s/send".formatted(unsigned.id(), unsigned.request()),
            Map.of(
                "pressedBy",
                person.email(),
                "address",
                secondAddress,
                "urgent",
                false,
                "version",
                0));
    assertRefused(answer, 409, "request-changed");
    assertThatThrownBy(() ->
            transactions.run(
                scope,
                connection -> {
                  lifecycle.change(connection, Actor.JOB, unsigned.request(), Status.SENT, null);
                  return null;
                }))
        .isInstanceOf(RuntimeException.class);
  }

  /** Also when a mistake in the program asks for it. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // Only a signature names an Old Practice, and what it named stays.
        "INSERT INTO transfers.signed_recipient (pack_id, entry_id) SELECT '%s', id"
            + " FROM transfers.directory_entry WHERE id NOT IN"
            + " (SELECT entry_id FROM transfers.signed_recipient) LIMIT 1 | 23514",
        "UPDATE transfers.signed_recipient SET entry_id = entry_id WHERE pack_id = '%s' | 42501",
        "DELETE FROM transfers.signed_recipient WHERE pack_id = '%s' | 42501",
        // An address loses its mark only for a report about an email of this practice.
        "UPDATE transfers.directory_address SET problem = 'RETURNED' WHERE '%s' <> '' | 23514",
        // And it gets none back without a call about exactly that.
        "UPDATE transfers.directory_address SET problem = NULL WHERE '%s' <> '' | 23514",
        "UPDATE transfers.request SET status = 'SENT' WHERE pack_id = '%s' | 23514",
        "UPDATE transfers.request SET sending_at = now() WHERE pack_id = '%s' | 23514",
      })
  void theDatabaseRefusesWhatNoRuleAllows(String change, String state) {
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
          needs_approval)
        VALUES (gen_random_uuid(), 'Never Named', 'Dubbo', 'NSW', '0255501177',
          'https://listing.example/never', false)\
        """);
    var before = everything();
    assertThatThrownBy(() ->
            inPractice(connection -> {
              try (var statement = connection.createStatement()) {
                return statement.executeUpdate(change.formatted(pack));
              }
            }))
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo(state));
    assertThat(everything()).isEqualTo(before);
  }

  /** "Send again" is only for what was sent before, and not a way around the product. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatWasNeverSentIsNotSentAgain(boolean isOn) {
    if (!isOn) {
      practices.switchOff(both.one());
    }
    var before = everything();
    var answer =
        postIn(
            session,
            path(first, "send-again"),
            Map.of("pressedBy", staff.email(), "address", address, "urgent", false, "version", 0));
    assertRefused(answer, 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
    afterTheSeconds();
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
  }

  /** Each press stays in the History, so there is a limit. "Undo" has none. */
  @Test
  void itCannotBeSentAndUndoneForEver() {
    for (var round = 0; round < 20; round++) {
      send(first, address, false, 2 * round).then().statusCode(204);
      clock.forward(Duration.ofSeconds(1));
      undo(first, 2 * round + 1).then().statusCode(204);
    }
    var before = everything();
    var refused = send(first, address, false, 40);
    assertRefused(refused, 429, "sending-limit");
    refused.then().body("nextAt", equalTo("2026-12-25T01:00:00Z"));
    assertThat(everything()).isEqualTo(before);
    // The other one has its own.
    send(second, secondAddress, false, 0).then().statusCode(204);
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(1)));
    session = practices.sessionOf(staff);
    send(first, address, false, 40).then().statusCode(204);
  }

  @Test
  void onlyThePracticeItselfSends() {
    practices.checkCompletely(both.other(), "0355501199");
    var stranger = practices.person(both.other(), "STAFF");
    var strange = practices.sessionOf(stranger);
    var body =
        Map.of("pressedBy", stranger.email(), "address", address, "urgent", false, "version", 0);
    var before = everything();
    assertRefused(postIn(strange, path(first, "send"), body), 404, "not-found");
    assertRefused(
        postIn(
            strange,
            "/api/staff/practices/%s/requests/%s/send".formatted(both.other().id(), first),
            body),
        404,
        "not-found");
    assertRefused(
        postIn(
            strange,
            "/api/staff/practices/%s/requests/%s/undo".formatted(both.other().id(), first),
            Map.of("pressedBy", stranger.email(), "version", 1)),
        404,
        "not-found");
    // A page that somebody else left open.
    assertRefused(postIn(session, path(first, "send"), body), 404, "not-found");
    assertThat(everything()).isEqualTo(before);
  }

  // TWO_REQUESTS

  @Test
  void onlyTheChosenOneOfASignatureLeaves() {
    sent(second, secondAddress);
    emails.sendDue();
    assertThat(statusOf(first)).isEqualTo("READY_TO_SEND");
    assertThat(SentEmails.all()).extracting(Email::to).containsExactly(secondAddress);
  }

  /** The page says so before "Send", and it can be sent all the same. */
  @Test
  void anotherOpenRequestForTheSamePatientIsShown() {
    var other = UUID.randomUUID().toString();
    helper.asAdministrator(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_phone,
            someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
          SELECT '%1$s', patient_name, date_of_birth, '0455501199', false, gen_random_uuid(),
            prepared_by, prepared_at, practice_id FROM transfers.signing_pack WHERE id = '%2$s';
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
            created_at, practice_id)
          SELECT gen_random_uuid(), '%1$s', entry_id, 'RRR-RRR', 'WAITING_FOR_SIGNATURE',
            status_since, created_at, practice_id FROM transfers.request WHERE id = '%3$s'\
        """
            .formatted(other, pack, first));
    assertThat(open(first).getList("sending.others.reference")).containsExactly("RRR-RRR");
    assertThat(open(second).getList("sending.others")).isEmpty();
    sent(first, address);
  }

  // Nothing about the Patient in the email (Q-12)

  @Test
  void theEmailSaysNothingAboutThePatient() {
    var known =
        List.of(
            "Zebediah",
            "Quillfeather",
            "Oldnamington",
            "1961",
            "23 April",
            "23/04",
            "zeb.q@patient.example",
            "0455509876",
            "0455 509 876",
            "Signora",
            "Carerson",
            "signer@signer.example",
            "2027",
            "14 March",
            "Invented Person",
            staff.email(),
            // It was there before the Request was sent.
            "Invented note",
            both.one().note().toString());
    helper.asAdministrator(
        """
        ALTER TABLE transfers.signing_pack DISABLE TRIGGER keep_signed;
        UPDATE transfers.signing_pack SET patient_name = 'Zebediah Quillfeather',
          previous_name = 'Zebediah Oldnamington', patient_email = 'zeb.q@patient.example',
          patient_phone = '0455509876', appointment_date = '2027-03-14';
        ALTER TABLE transfers.signing_pack ENABLE TRIGGER keep_signed\
        """);
    assertThat(open(first).prettify()).contains("Quillfeather", "2027-03-14", "Invented note");
    sent(first, address);
    emails.sendDue();
    // Every email that another business ever gets. A new one must be tried too, as the code for a
    // link is in LinkTest, the end of a Request in WithdrawSentRequestTest, and the address that
    // was replaced in AddressChangeTest. Those about files are in DeliveryWorkTest, and the receipt
    // in ReleaseWorkTest. The one after a confirmation is in RightPatientTest.
    assertThat(Template.values())
        .filteredOn(template -> template.audience() == Audience.OUTSIDER)
        .containsExactly(
            Template.REQUEST,
            Template.REQUEST_REMINDER,
            Template.REQUEST_ENDED,
            Template.REQUEST_ARRIVED,
            Template.FILES_NEED_ANSWER,
            Template.FILES_NOT_ACCEPTED,
            Template.FILES_DELETED,
            Template.FILES_GONE,
            Template.CHECK_DELAYED,
            Template.SENDING_RECEIPT,
            Template.SENDING_RECEIPT_INCOMPLETE,
            Template.UPLOAD_CODE,
            Template.ADDRESS_REPLACED,
            Template.DELIVERY_RECEIPT);
    var email = SentEmails.all().getFirst();
    var said =
        String.join(
            "\n", email.subject(), email.sender().name(), email.sender().replyTo(), email.text());
    var link = VISITOR_ORIGIN + "/upload#" + SentEmails.tokenIn(email);
    assertThat(said.replace(link, "")).doesNotContain(known);
  }

  /** What was checked last, and never what somebody typed since then. */
  @Test
  void theEmailSpeaksForWhatWasChecked() {
    helper.asAdministrator(
        "UPDATE core.practice SET given_name = 'Invented Given Name' WHERE id = '%s'"
            .formatted(both.one().id()));
    sent(first, address);
    helper.asAdministrator(
        "UPDATE core.practice SET name = 'Another Bank', phone = '0299999999' WHERE id = '%s'"
            .formatted(both.one().id()));
    emails.sendDue();
    var email = SentEmails.all().getFirst();
    assertThat(email.sender().name()).isEqualTo("Invented Practice One, by FilesAcross");
    assertThat(email.text()).contains("(02) 5550 1199").doesNotContain("Another", "9999");
  }

  // The link

  @Test
  void theLinkCannotBeGuessedAndStandsNowhere() {
    sent(first, address);
    var texts = "SELECT subject || body FROM " + EMAILS;
    assertThat(one(texts)).contains("{UPLOAD_LINK}").doesNotContain("upload#");
    emails.sendDue();
    var token = SentEmails.tokenIn(SentEmails.all().getFirst());
    // 256 bits.
    assertThat(token).matches("[A-Za-z0-9_-]{43}");
    assertThat(one("SELECT token_hash = sha256('%s'::bytea) FROM %s".formatted(token, GRANTS)))
        .isEqualTo("t");
    for (var table :
        helper.asAdministrator(
            """
            SELECT format('%I.%I', schemaname, tablename) FROM pg_tables
            WHERE schemaname IN ('core', 'transfers')\
            """)) {
      assertThat(count("%s t WHERE t::text LIKE '%%%s%%'".formatted(table, token)))
          .as(table)
          .isEqualTo("0");
    }
  }

  /** Until Story 3.4. Whoever tries it gets the same answer as with an unknown link. */
  @Test
  void theLinkOpensNothingYet() {
    sent(first, address);
    emails.sendDue();
    var token = SentEmails.tokenIn(SentEmails.all().getFirst());
    var answers =
        Stream.of(token, remember("InventedTokenThatNobodyMadeAndNobodyKnowsAtAll1"))
            .map(code ->
                Sites.on(VISITOR_HOST)
                    .header("Origin", VISITOR_ORIGIN)
                    .contentType("application/json")
                    .body(Map.of("code", code))
                    .post("/api/visitor/forms/open"))
            .toList();
    assertThat(answers.get(0).statusCode())
        .isEqualTo(answers.get(1).statusCode())
        .isNotEqualTo(200);
    assertThat(answers.get(0).asString()).isEqualTo(answers.get(1).asString());
  }

  /** What still waits with the older key leaves with it, and the next one has the newer. */
  @Test
  void aNewKeyChangesNoLinkThatWasMade() {
    sent(first, address);
    var origins = new Links(Sites.STAFF_ORIGIN, VISITOR_ORIGIN);
    var grant = UUID.fromString(one("SELECT id FROM " + GRANTS));
    var old = links.linkOf(grant, 1);
    remember(old.substring(old.indexOf('#') + 1));
    var newer = new UploadLinks(new LinkKeys(2, "another", "dev-only-link-key"), origins, clock);
    assertThat(newer.linkOf(grant, 1)).isEqualTo(old);
    assertThat(newer.linkOf(grant, 2)).isNotEqualTo(old);
    var newest = new UploadLinks(new LinkKeys(3, "third", "another"), origins, clock);
    assertThatThrownBy(() -> newest.linkOf(grant, 1)).hasMessageNotContaining("key-");
    assertThat(new LinkKeys(2, "another", "older")).asString().doesNotContain("another", "older");

    var second = UUID.fromString(this.second);
    var made =
        inPractice(connection -> {
          var basis = UUID.randomUUID();
          newer.make(
              connection, second, staff.id(), clock.instant().plus(Duration.ofDays(1)), basis);
          return newer.make(
              connection, second, staff.id(), clock.instant().plus(Duration.ofDays(1)), basis);
        });
    assertThat(
            helper.asAdministrator(
                "SELECT key_version || coalesce(end_reason, '') FROM core.access_grant"
                    + " WHERE subject_id = '%s' ORDER BY made_at, ended_at NULLS LAST"
                        .formatted(second)))
        .containsExactly("2REPLACED", "2");
    boolean isLive = inPractice(connection -> newer.isLive(connection, made, second));
    assertThat(isLive).isTrue();
    clock.forward(Duration.ofDays(1));
    boolean isStillLive = inPractice(connection -> newer.isLive(connection, made, second));
    assertThat(isStillLive).isFalse();
  }

  /** The server has both keys after a replacement. */
  @Test
  void anEmailOfTheOlderKeyLeavesWithTheNewerOneThere() {
    sent(first, address);
    workerWith(new LinkKeys(2, "another", "dev-only-link-key")).sendDue();
    var token = remember(SentEmails.tokenIn(SentEmails.all().getFirst()));
    assertThat(one("SELECT token_hash = sha256('%s'::bytea) FROM %s".formatted(token, GRANTS)))
        .isEqualTo("t");
  }

  /** Its link would open nothing. It waits for the right key, and the others don't wait for it. */
  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void withoutItsKeyAnEmailWaits(int version) {
    sent(first, address);
    helper.asAdministrator(
        "UPDATE core.email SET due_at = due_at - interval '1 minute' WHERE about_id = '%s'"
            .formatted(first));
    sent(second, secondAddress);
    // The one of the second Request is one that this server can make.
    var keys = new LinkKeys(version, "another", null);
    var grant = one("SELECT id FROM %s AND subject_id = '%s'".formatted(GRANTS, second));
    var link =
        new UploadLinks(keys, new Links(Sites.STAFF_ORIGIN, VISITOR_ORIGIN), clock)
            .linkOf(UUID.fromString(grant), version);
    helper.asAdministrator(
        """
        UPDATE core.access_grant SET key_version = %d, token_hash = sha256('%s'::bytea)
        WHERE id = '%s'\
        """
            .formatted(version, remember(link.substring(link.indexOf('#') + 1)), grant));
    workerWith(keys).sendDue();
    assertThat(people.others()).extracting(Email::to).containsExactly(secondAddress);
    assertThat(one("SELECT tries || ' ' || due_at FROM " + EMAILS + " AND state = 'WAITING'"))
        .isEqualTo("0 2026-12-24 01:15:20+00");
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    assertThat(people.others())
        .extracting(Email::to)
        .containsExactlyInAnyOrder(secondAddress, address);
    // And now each Patient hears that theirs was sent.
    clock.forward(PersonEmails.LOOK_AGAIN);
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(4);
    assertThat(people.left()).hasSize(2);
  }

  /**
   * It is no code on a screen, so the clean-up leaves it for as long as it works and after. One
   * whose time is over ends with its Request, which the same job closes.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theCleanUpLeavesTheLink(boolean hasEnded) {
    sent(first, address);
    emails.sendDue();
    if (hasEnded) {
      move(first, Status.COMPLETE);
    }
    clock.forward(Duration.ofDays(59));
    runTheCleanUp();
    assertThat(count(GRANTS + " AND (ended_at IS NOT NULL) = " + hasEnded)).isEqualTo("1");
    clock.forward(Duration.ofDays(141));
    runTheCleanUp();
    assertThat(count(GRANTS + " AND ended_at IS NOT NULL")).isEqualTo("1");
    // So a report that comes late still finds its email.
    report(first, EmailReports.Kind.RETURNED);
    assertThat(one("SELECT report FROM " + EMAILS)).isEqualTo("RETURNED");
    assertThat(history().getLast()).startsWith("SENT_EMAIL_CAME_BACK ");
  }

  /** In the words that the Super Admin chose, with the same sender, link and bold line (G-25). */
  @Test
  void theEmailHasTheWordsThatCountWhenItIsMade() {
    helper.asAdministrator(
        """
        INSERT INTO core.email_wording (template, version, subject, body, made_by, made_at)
        SELECT 'REQUEST', 1, '{URGENT}Records wanted by {PRACTICE_NAME} ({REFERENCE})',
          E'Good day,\\n\\n{SO_FAR}\\n\\n{UPLOAD_LINK}\\n\\n'
          '**If you charge a fee, the patient pays it, not us.**\\n\\n'
          '{USB}Not sure this is genuine? Go to filesacross.com and type {REFERENCE}, or phone us on '
          '{PHONE}. You can check that number on our website.', id, now()
        FROM core.person LIMIT 1\
        """);
    sent(first, address);
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).startsWith("Records wanted by Invented Practice One (");
          assertThat(email.text())
              .startsWith("Good day,\n\nA patient who has moved to our practice")
              .contains("ready for you to view:\n\nhttp")
              .contains("\n**If you charge a fee, the patient pays it, not us.**\n")
              .doesNotContain("{");
          assertThat(email.sender().name()).endsWith(", by FilesAcross");
          assertThat(SentEmails.tokenIn(email)).isNotBlank();
        });
  }

  /** Words from before the sentence had a place of its own. They would say too little. */
  @Test
  void storedWordsWithoutThePlaceForTheFirstSentenceAreNotUsed() {
    helper.asAdministrator(
        """
        INSERT INTO core.email_wording (template, version, subject, body, made_by, made_at)
        SELECT 'REQUEST', 1, '{URGENT}Records wanted by {PRACTICE_NAME} ({REFERENCE})',
          E'Good day,\\n\\n{UPLOAD_LINK}\\n\\n'
          '**If you charge a fee, the patient pays it, not us.**\\n\\n'
          '{USB}Not sure this is genuine? Go to filesacross.com and type {REFERENCE}, or phone us on '
          '{PHONE}. You can check that number on our website.', id, now()
        FROM core.person LIMIT 1\
        """);
    sent(first, address);
    emails.sendDue();
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).startsWith("Records request from Invented Practice One (");
          assertThat(email.text())
              .contains("A patient who has moved to our practice has asked")
              .doesNotContain("Good day", "{");
        });
  }

  // The outbox: only as long as it is true

  /** Whatever changed since then, the email that waits doesn't leave. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE transfers.request SET status = 'COMPLETE' WHERE id = '%s'",
        "UPDATE transfers.request SET status = 'OPENED' WHERE id = '%s'",
        "UPDATE transfers.request SET sent_mark = gen_random_uuid() WHERE id = '%s'",
        "UPDATE core.access_grant SET ended_at = now(), end_reason = 'REPLACED' WHERE purpose = 'UPLOAD'",
        "DELETE FROM transfers.directory_address"
      })
  void anEmailThatIsNotTrueAnyMoreDoesNotLeave(String what) {
    sent(first, address);
    helper.asAdministrator(what.formatted(first));
    clock.forward(Duration.ofSeconds(1));
    emails.sendDue();
    // Somebody opened it, so it has arrived, and only that is news for the Patient.
    assertThat(SentEmails.all()).hasSize(statusOf(first).equals("OPENED") ? 1 : 0);
    assertThat(people.left()).hasSize(statusOf(first).equals("OPENED") ? 1 : 0);
    assertThat(count(EMAILS)).isEqualTo("0");
    // Nobody waits for it when the Request went on.
    if (statusOf(first).equals("SENT")) {
      var page = open(first);
      assertThat(page.getString("sent.emailState")).isEqualTo("FAILED");
      assertThat(page.getString("history[0].event")).isEqualTo("SENT_EMAIL_NEVER_LEFT");
      assertThat(history().getLast()).isEqualTo(NEVER_LEFT.formatted(first));
    } else {
      assertThat(history()).noneMatch(entry -> entry.contains("NEVER_LEFT"));
    }
  }

  /** It isn't final, so it only waits. */
  @Test
  void whileTheOldPracticeMayBeThereTwiceTheEmailWaits() {
    sent(first, address);
    helper.asAdministrator(TwoPractices.MARKED);
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(one("SELECT tries || ' ' || due_at FROM " + EMAILS))
        .isEqualTo("0 2026-12-24 01:15:10+00");
    helper.asAdministrator(TwoPractices.UNMARKED);
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
  }

  /** The Old Practice must have a week for the link, or nobody sends it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anEmailThatWaitedTooLongNeverLeaves(boolean isInTime) {
    sent(first, address);
    var last = Instant.parse("2027-02-15T01:00:10Z");
    clock.stopAt(isInTime ? last.minusSeconds(1) : last);
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(isInTime ? 1 : 0);
    assertThat(count(EMAILS)).isEqualTo(isInTime ? "1" : "0");
    assertThat(history().getLast().equals(NEVER_LEFT.formatted(first))).isEqualTo(!isInTime);
  }

  /** Nothing readable of it stays, and the page says to phone. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anEmailThatTheProviderNeverTakesHasFailed(boolean isRefused) {
    sent(first, address);
    var tries = new AtomicInteger();
    var worker =
        workerWith(email -> {
          tries.incrementAndGet();
          throw isRefused
              ? new EmailRefusedException("invented")
              : new TemporarilyUnavailableException("invented");
        });
    for (var hour = 0; hour < 48; hour++) {
      worker.sendDue();
      clock.forward(Duration.ofHours(1));
    }
    assertThat(tries.get() == 1).isEqualTo(isRefused);
    assertThat(
            one(
                "SELECT concat_ws(' ', state, recipient, subject, body, sender_name, reply_to) FROM "
                    + EMAILS))
        .isEqualTo("FAILED");
    session = practices.sessionOf(staff);
    assertThat(open(first).getString("sent.emailState")).isEqualTo("FAILED");
    assertThat(listed("emailState", first)).isEqualTo("FAILED");
    assertThat(history()).filteredOn(NEVER_LEFT.formatted(first)::equals).hasSize(1);
  }

  /** Not an exception, so that nobody can write down what happened. */
  private static final class WorkerStopped extends Error {
    private static final long serialVersionUID = 1L;
  }

  /** The email arrives twice then, and both have the one link. */
  @Test
  void aWorkerThatStopsAfterSendingSendsTheSameLinkAgain() {
    sent(first, address);
    var stopping =
        workerWith(email -> {
          recording.send(email);
          throw new WorkerStopped();
        });
    assertThatThrownBy(stopping::sendDue).isInstanceOf(WorkerStopped.class);
    assertThat(one("SELECT state FROM " + EMAILS)).isEqualTo("WAITING");
    clock.forward(Duration.ofMinutes(2));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(SentEmails.all().stream().map(SentEmails::tokenIn).distinct()).hasSize(1);
    assertThat(count(EMAILS) + count(GRANTS)).isEqualTo("11");
    assertThat(one("SELECT state FROM " + EMAILS)).isEqualTo("SENT");
  }

  /** What the provider says later still finds it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRequestThatEndsWhileItsEmailIsBeingSent(boolean hasLeft) {
    sent(first, address);
    workerWith(
            email -> {
              move(first, Status.COMPLETE);
              if (!hasLeft) {
                throw new TemporarilyUnavailableException("invented");
              }
              return recording.send(email);
            })
        .sendDue();
    if (hasLeft) {
      report(first, EmailReports.Kind.COMPLAINT);
      assertThat(open(first).getString("sent.emailState")).isEqualTo("COMPLAINT");
      assertThat(history().getLast()).startsWith("SENT_EMAIL_MARKED_AS_SPAM ");
    } else {
      clock.forward(Duration.ofMinutes(5));
      emails.sendDue();
      // Only the Patient hears something: that the records have arrived.
      assertThat(SentEmails.all())
          .singleElement()
          .satisfies(email -> assertThat(email.text()).contains("have arrived"));
      assertThat(people.left()).hasSize(1);
      // Nobody knows whether it left. That stays, and nothing of what it said (Story 3.8).
      assertThat(
              one(
                  "SELECT concat_ws(' ', state, num_nonnulls(recipient, subject, body,"
                      + " closed_link, sender_name, reply_to)) FROM "
                      + EMAILS))
          .isEqualTo("FAILED 0");
      assertThat(history()).noneMatch(entry -> entry.contains("NEVER_LEFT"));
    }
  }

  // Withdrawn while the email with the link hasn't left (Story 3.8)

  private Response withdraw(String request, String shown) {
    return withdraw(request, shown, "NOBODY");
  }

  private Response withdraw(String request, String shown, String telling) {
    return postIn(
        session,
        path(request, "withdraw"),
        Map.of(
            "pressedBy",
            staff.email(),
            "status",
            shown,
            "since",
            helper.sinceOf(request),
            "telling",
            telling));
  }

  private static final String NOTICES = "core.email WHERE template = 'REQUEST_ENDED'";
  private static final String NOTICE_FAILED = "ENDED_EMAIL_NOT_DELIVERED";

  /** During the seconds to undo nothing was sent, so nobody is told and nothing leaves later. */
  @Test
  void aWithdrawalDuringTheSecondsSendsNothing() {
    send(first, address, false, 0).then().statusCode(204);
    assertThat(open(first).getString("stop.telling")).isEqualTo("NOBODY");
    withdraw(first, "READY_TO_SEND").then().statusCode(204);
    afterTheSeconds();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(count("core.email") + count(GRANTS)).isEqualTo("00");
    assertThat(open(first).getString("told")).isNull();
  }

  /** The job and "Withdraw" at the same moment, from a page that still says "Ready to send". */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void withdrawingAndSendingAtTheSameMoment(boolean isSentFirst) throws Exception {
    send(first, address, false, 0).then().statusCode(204);
    clock.forward(TO_UNDO);
    Callable<Integer> job =
        () -> {
          sendings.runDue();
          return 0;
        };
    Callable<Integer> withdraws = () -> withdraw(first, "READY_TO_SEND").statusCode();
    var lock = "SELECT 1 FROM core.practice FOR UPDATE";
    var answers =
        isSentFirst
            ? helper.whileLocked(lock, job, withdraws)
            : helper.whileLocked(lock, withdraws, job);
    // What the page said about sending wasn't true any more, so Staff are asked again.
    assertThat(answers.get(isSentFirst ? 1 : 0).get()).isEqualTo(isSentFirst ? 409 : 204);
    answers.get(isSentFirst ? 0 : 1).get();
    assertThat(statusOf(first)).isEqualTo(isSentFirst ? "SENT" : "CLOSED");
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(isSentFirst ? 1 : 0);
  }

  /** "Sent" on the page, and the email still waits: neither the link nor the news leaves. */
  @Test
  void aWithdrawalBeforeTheEmailLeavesTellsNobody() {
    sent(first, address);
    assertThat(open(first).getString("stop.telling")).isEqualTo("NOBODY");
    withdraw(first, "SENT").then().statusCode(204);
    clock.forward(Duration.ofHours(1));
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(count("core.email")).isEqualTo("0");
    assertThat(history()).noneMatch(entry -> entry.contains(NOTICE_FAILED));
    assertThat(open(first).getString("told")).isNull();
  }

  /** What becomes of the email that the provider is just being given. */
  private enum Attempt {
    LEFT,
    FOR_NOW_NOT,
    REFUSED,
    CRASHED
  }

  /** Only when the link left does the news of the end follow it, and never before it. */
  @ParameterizedTest
  @EnumSource(Attempt.class)
  void aWithdrawalWhileTheEmailIsBeingSent(Attempt attempt) {
    sent(first, address);
    var telling = new ArrayList<String>();
    var worker =
        workerWith(email -> {
          if (email.subject().contains("has ended")) {
            return recording.send(email);
          }
          telling.add(open(first).getString("stop.telling"));
          withdraw(first, "SENT", "EMAIL").then().statusCode(204);
          // Another server looks at what is due, and the news waits for the first one.
          emails.sendDue();
          assertThat(SentEmails.all()).isEmpty();
          return switch (attempt) {
            case LEFT -> recording.send(email);
            case FOR_NOW_NOT -> throw new TemporarilyUnavailableException("invented");
            case REFUSED -> throw new EmailRefusedException("invented");
            case CRASHED -> throw new WorkerStopped();
          };
        });
    if (attempt == Attempt.CRASHED) {
      assertThatThrownBy(worker::sendDue).isInstanceOf(WorkerStopped.class);
    } else {
      worker.sendDue();
    }
    assertThat(telling).containsExactly("EMAIL");
    for (var minutes = 0; minutes < 60; minutes += 15) {
      clock.forward(Duration.ofMinutes(15));
      emails.sendDue();
    }
    assertThat(SentEmails.all())
        .extracting(Email::subject)
        .filteredOn(subject -> subject.contains("has ended"))
        .hasSize(attempt == Attempt.LEFT ? 1 : 0);
    assertThat(SentEmails.all()).hasSize(attempt == Attempt.LEFT ? 2 : 0);
    assertThat(count(NOTICES)).isEqualTo(attempt == Attempt.LEFT ? "1" : "0");
    // Nothing failed that somebody waits for. But whether it left is unclear after two of these.
    assertThat(history()).noneMatch(entry -> entry.contains(NOTICE_FAILED));
    assertThat(open(first).getString("told"))
        .isEqualTo(
            switch (attempt) {
              case LEFT -> "EMAILED";
              case REFUSED -> null;
              case FOR_NOW_NOT, CRASHED -> "UNSURE";
            });
  }

  /** How a try can end without anybody knowing whether the email has left. */
  private enum Unclear {
    NO_ANSWER,
    CRASHED,
    LAST_TRY
  }

  private void tryWithoutAnswer(String request, Unclear how) {
    sent(request, address);
    var worker =
        workerWith(_ -> {
          if (how == Unclear.CRASHED) {
            throw new WorkerStopped();
          }
          throw new TemporarilyUnavailableException("invented");
        });
    if (how == Unclear.CRASHED) {
      assertThatThrownBy(worker::sendDue).isInstanceOf(WorkerStopped.class);
    } else {
      worker.sendDue();
    }
    for (var hour = 0; how == Unclear.LAST_TRY && hour < 12; hour++) {
      clock.forward(Duration.ofHours(1));
      worker.sendDue();
    }
    session = practices.sessionOf(staff);
    // Longer than any worker can still have it.
    clock.forward(Duration.ofMinutes(4));
  }

  /** The link can have arrived, so the page never says that it hasn't left, and asks to phone. */
  @ParameterizedTest
  @EnumSource(Unclear.class)
  void afterATryWithoutAnAnswerStaffAreAskedToPhone(Unclear how) {
    tryWithoutAnswer(first, how);
    assertThat(one("SELECT state FROM " + EMAILS))
        .isEqualTo(how == Unclear.LAST_TRY ? "FAILED" : "WAITING");
    assertThat(open(first).getString("stop.telling")).isEqualTo("PHONE_UNSURE");
    var before = everything();
    assertRefused(withdraw(first, "SENT", "NOBODY"), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);

    withdraw(first, "SENT", "PHONE_UNSURE").then().statusCode(204);
    // That a try was made stays, and nothing of what the email said.
    assertThat(
            one(
                """
                SELECT concat_ws(' ', state, tries > 0, num_nonnulls(recipient, subject, body,
                  closed_link, sender_name, reply_to)) FROM\
                """
                    + " "
                    + EMAILS))
        .isEqualTo("FAILED t 0");
    clock.forward(Duration.ofHours(1));
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(count(NOTICES)).isEqualTo("0");
    assertThat(open(first).getString("told")).isEqualTo("UNSURE");
  }

  /** The provider said no, so nothing has left. A try before that one can have, all the same. */
  @ParameterizedTest
  @CsvSource({"false, NOBODY,", "true, PHONE_UNSURE, UNSURE"})
  void afterASureRefusalNobodyIsTold(boolean isAfterNoAnswer, String telling, String told) {
    if (isAfterNoAnswer) {
      tryWithoutAnswer(first, Unclear.NO_ANSWER);
    } else {
      sent(first, address);
    }
    workerWith(
            _ -> {
              throw new EmailRefusedException("invented");
            })
        .sendDue();
    assertThat(one("SELECT state FROM " + EMAILS)).isEqualTo("FAILED");
    assertThat(open(first).getString("stop.telling")).isEqualTo(telling);
    withdraw(first, "SENT", telling).then().statusCode(204);
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(open(first).getString("told")).isEqualTo(told);
  }

  /** The clock of the server that is sending can be a little later than ours. */
  @Test
  void aWorkerWithALaterClockIsNotOverlooked() {
    sent(first, address);
    helper.asAdministrator(
        "UPDATE core.email SET tries = 1, due_at = '%s'"
            .formatted(clock.instant().plus(Duration.ofSeconds(170))));
    assertThat(open(first).getString("stop.telling")).isEqualTo("EMAIL");
    withdraw(first, "SENT", "EMAIL").then().statusCode(204);
    assertThat(one("SELECT state || ' ' || (recipient IS NULL) FROM " + EMAILS))
        .isEqualTo("WAITING false");
  }

  /**
   * It went to one address, was refused there, and goes to another one now. That one hasn't got it,
   * so it hears nothing. Somebody at the first one has.
   */
  @Test
  void onlyTheNewestSendingGetsTheNews() {
    sent(first, address);
    emails.sendDue();
    move(first, Status.OPENED);
    move(first, Status.REFUSED);
    practices.replaceAddress(both.one(), both.one().directoryEntry(), "new@old.example");
    postIn(
            session,
            path(first, "send-again"),
            Map.of(
                "pressedBy",
                staff.email(),
                "address",
                "new@old.example",
                "urgent",
                false,
                "version",
                open(first).getInt("sending.version")))
        .then()
        .statusCode(204);
    afterTheSeconds();
    assertThat(statusOf(first)).isEqualTo("SENT");
    SentEmails.clear();

    assertThat(open(first).getString("stop.telling")).isEqualTo("PHONE_EARLIER");
    withdraw(first, "SENT", "PHONE_EARLIER").then().statusCode(204);
    clock.forward(Duration.ofHours(1));
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(count(NOTICES)).isEqualTo("0");
    assertThat(open(first).getString("told")).isEqualTo("NOT_TOLD");
  }

  /** One that nobody can even look at goes behind the others, however often it is due. */
  @Test
  void anEmailThatCannotBeLookedAtWaitsAMinute() {
    sent(first, address);
    sent(second, secondAddress);
    failOn(
        "UPDATE", "core.email", "OLD.about_id = '%s' AND NEW.tries > OLD.tries".formatted(first));
    emails.sendDue();
    assertThat(SentEmails.all()).extracting(Email::to).containsExactly(secondAddress);
    var due = "SELECT tries || ' ' || due_at FROM %s AND state = 'WAITING'".formatted(EMAILS);
    assertThat(one(due)).isEqualTo("0 2026-12-24 01:01:20+00");
    failNoMore();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    clock.forward(Duration.ofMinutes(1));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(2);
  }

  /** The others are read all the same. */
  @Test
  void aReportThatFailsStays() {
    sent(first, address);
    sent(second, secondAddress);
    emails.sendDue();
    failOn(
        "UPDATE", "core.email", "OLD.about_id = '%s' AND NEW.report IS NOT NULL".formatted(first));
    for (var request : List.of(first, second)) {
      var id = one("SELECT message_id FROM %s AND about_id = '%s'".formatted(EMAILS, request));
      reports.add(new EmailReports.Report(id, EmailReports.Kind.DELIVERED, request));
    }
    workerWith(recording).readReports();
    assertThat(reports).extracting(EmailReports.Report::receipt).containsExactly(first);
    assertThat(open(second).getString("sent.emailState")).isEqualTo("DELIVERED");
    failNoMore();
    workerWith(recording).readReports();
    assertThat(reports).isEmpty();
    assertThat(open(first).getString("sent.emailState")).isEqualTo("DELIVERED");
  }

  /** Its link would be dead, and so is the grant. What has left stays, because of its report. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whateverEndsTheRequestEndsItsLink(boolean hasLeft) {
    sent(first, address);
    if (hasLeft) {
      emails.sendDue();
    }
    move(first, Status.COMPLETE);
    assertThat(one("SELECT end_reason FROM " + GRANTS)).isEqualTo("NOT_POSSIBLE");
    assertThat(count(EMAILS)).isEqualTo(hasLeft ? "1" : "0");
  }

  // SUSPENDED_IN_QUEUE

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whileThePracticeIsSuspendedTheEmailWaits(boolean isStillTrue) {
    sent(first, address);
    practices.suspend(both.one());
    emails.sendDue();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    // It isn't looked at every five seconds, and no try is used up.
    assertThat(one("SELECT tries || ' ' || due_at || ' ' || try_failed FROM " + EMAILS))
        .isEqualTo("0 2026-12-24 01:15:10+00 false");
    clock.forward(Duration.ofDays(3));
    emails.sendDue();
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    if (!isStillTrue) {
      helper.asAdministrator("DELETE FROM transfers.directory_address");
    }
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(isStillTrue ? 1 : 0);
    assertThat(count(EMAILS)).isEqualTo(isStillTrue ? "1" : "0");
  }

  /** A code that somebody waits for goes before all of them, also when it comes in between. */
  @Test
  void codesAndLinksOfPeopleGoFirst() {
    sent(first, address);
    sent(second, secondAddress);
    clock.forward(Duration.ofMinutes(1));
    var order = new ArrayList<String>();
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    var worker =
        workerWith(email -> {
          order.add(email.to());
          return recording.send(email);
        });
    invite(practices.sessionOf(admin));
    worker.sendDue();
    assertThat(order).containsExactly("sam@clinic.example", address, secondAddress);
  }

  /** Nothing of a person decides about what has left the seconds behind. */
  @ParameterizedTest
  @ValueSource(strings = {"REMOVED", "RESET", "ROLE"})
  void whatIsSentDoesNotNeedItsSenderAnyMore(String what) {
    sent(first, address);
    var admin = practices.sessionOf(practices.person(both.one(), "PRACTICE_ADMIN"));
    var person = "/api/staff/practices/%s/team/people/%s".formatted(both.one().id(), staff.id());
    var answer =
        switch (what) {
          case "REMOVED" -> SignInHelper.deleteIn(admin, person);
          case "RESET" -> postIn(admin, person + "/reset", Map.of("timesSent", 0, "open", false));
          default -> postIn(admin, person + "/role", Map.of("role", "PRACTICE_ADMIN"));
        };
    assertThat(answer.statusCode()).isBetween(200, 204);
    emails.sendDue();
    assertThat(SentEmails.all()).extracting(Email::to).contains(address);
    var grant = UUID.fromString(one("SELECT id FROM " + GRANTS));
    boolean isLive =
        inPractice(connection -> links.isLive(connection, grant, UUID.fromString(first)));
    assertThat(isLive).isTrue();
  }

  /** So many that one look doesn't take them all. */
  @Test
  void aCodeThatComesInBetweenLeavesBeforeTheRest() {
    sent(first, address);
    // The one to the Patient waits for the first of these, so it must not be looked at among them.
    helper.asAdministrator(
        "UPDATE core.email SET due_at = due_at + interval '1 minute' WHERE template = 'PERSON_SENT'");
    for (var count = 0; count < 7; count++) {
      var grant = UUID.randomUUID();
      var link = links.linkOf(grant, 1);
      helper.asAdministrator(
          """
          SET session_replication_role = replica;
          INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, sent_to, sent_mark, practice_id)
            SELECT '%1$s', gen_random_uuid(), entry_id, 'CCC-CC%4$s', status, status_since,
              created_at, sent_to, sent_mark, practice_id FROM transfers.request WHERE id = '%3$s';
          INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at,
              expires_at, key_version, practice_id, basis)
            SELECT '%2$s', purpose, '%1$s', sha256('%5$s'::bytea), made_by, made_at, expires_at, 1,
              practice_id, basis FROM core.access_grant WHERE subject_id = '%3$s' AND purpose = 'UPLOAD';
          INSERT INTO core.email (id, template, about_id, recipient, subject, body, valid_until,
              due_at, sender_name, reply_to, grant_id, practice_id)
            SELECT gen_random_uuid(), template, '%1$s', recipient, subject, body, valid_until,
              due_at, sender_name, reply_to, '%2$s', practice_id
            FROM core.email WHERE about_id = '%3$s' AND template = 'REQUEST';
          SET session_replication_role = origin\
          """
              .formatted(
                  UUID.randomUUID(),
                  grant,
                  first,
                  "CDFGHJK".charAt(count),
                  remember(link.substring(link.indexOf('#') + 1))));
    }
    var admin = practices.sessionOf(practices.person(both.one(), "PRACTICE_ADMIN"));
    var order = new ArrayList<String>();
    workerWith(
            email -> {
              if (order.isEmpty()) {
                invite(admin);
              }
              order.add(email.to());
              return recording.send(email);
            })
        .sendDue();
    assertThat(order).hasSize(9);
    // The five of the first look, and then the invitation.
    assertThat(order.indexOf("sam@clinic.example")).isEqualTo(5);
  }

  private void invite(String admin) {
    postIn(
            admin,
            "/api/staff/practices/%s/team/invitations".formatted(both.one().id()),
            Map.of(
                "form",
                UUID.randomUUID(),
                "name",
                "Sam",
                "email",
                "sam@clinic.example",
                "role",
                "STAFF"))
        .then()
        .statusCode(200);
  }

  /** The signature names the Old Practice, and not its address. */
  @Test
  void aNewerAddressNeedsNoNewSignature() {
    practices.replaceAddress(both.one(), both.one().directoryEntry(), "new@old.example");
    var page = open(first);
    assertThat(page.getList("sending.missing")).isEmpty();
    assertThat(page.getString("sending.address")).isEqualTo("new@old.example");
    sent(first, "new@old.example");
    emails.sendDue();
    assertThat(SentEmails.all()).extracting(Email::to).containsExactly("new@old.example");
  }

  /**
   * As the practice types its name on its own page. The program that sends refuses the kinds of
   * characters that nobody sees, so none of them may arrive there.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "Клиника Alpha 診療所 عيادة | Клиника Alpha 診療所 عيادة",
        "Zero\u200BWidth\u202E \u2066Clinic\u2069\uFEFF | ZeroWidth Clinic",
        "Lines\u2028and\u2029more\u0085\u0007here\u00AD | Lines and more here",
        "\uD83D\uDC69\u200D\u2695\uFE0F Clinic | \uD83D\uDC69\u2695 Clinic",
        "=?UTF-8?Q?Bank?= | = ?UTF-8?Q?Bank?=",
      })
  void theNameOfThePracticeArrivesAsItIs(String typed, String arrives) {
    var admin = practices.sessionOf(practices.person(both.one(), "PRACTICE_ADMIN"));
    var details = "/api/staff/practices/%s/details".formatted(both.one().id());
    var now = SignInHelper.getIn(admin, details).jsonPath();
    postIn(admin, details, Map.of("version", now.getInt("version"), "name", typed, "phone", PHONE))
        .then()
        .statusCode(200);
    helper.asAdministrator("DELETE FROM core.reply_inbox WHERE state = 'CONFIRMED'");
    practices.checkCompletely(both.one(), PHONE);
    sent(first, address);
    emails.sendDue();
    var email =
        SentEmails.all().stream().filter(one -> one.to().equals(address)).findFirst().orElseThrow();
    assertThat(email.sender().name()).isEqualTo(arrives + ", by FilesAcross");
    assertThat(email.subject()).startsWith("Records request from " + arrives + " (ref ");
    assertThat(email.text()).endsWith("\nThank you,\n" + arrives);
    assertThat(email.sender().name() + email.subject())
        .doesNotContainPattern("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\p{Cs}\\p{Co}]");
  }

  @Test
  void whatBecomesReadyIsNamedByItsForm() {
    nobodyIsNamedAndItIs(Status.NEW_FROM_WEBSITE, "NULL");
    move(first, Status.READY_TO_SEND);
    assertThat(count(NAMED.formatted(both.one().directoryEntry()))).isEqualTo("1");
  }

  /** Opening a closed one again adds no Old Practice to a form that somebody has signed. */
  @Test
  void whatWasClosedNamesNobodyAgain() {
    nobodyIsNamedAndItIs(Status.CLOSED, "'CLOSED_BY_STAFF'");
    assertThatThrownBy(() -> move(first, Status.READY_TO_SEND))
        .isInstanceOf(StatusRefusedException.class);
    assertThat(count(NAMED.formatted(both.one().directoryEntry()))).isEqualTo("0");
  }

  private static final String NAMED = "transfers.signed_recipient WHERE entry_id = '%s'";

  private void nobodyIsNamedAndItIs(Status status, String reason) {
    helper.asAdministrator(
        """
        DELETE FROM transfers.signed_recipient;
        SET session_replication_role = replica;
        UPDATE transfers.request SET status = '%s', closed_reason = %s WHERE id = '%s';
        SET session_replication_role = origin\
        """
            .formatted(status, reason, first));
  }

  // RETURNED and SPAM

  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"RETURNED", "NO_MAILBOX", "COMPLAINT"})
  void anAddressThatDoesNotWorkIsUsedByNobodyAnyMore(EmailReports.Kind kind) {
    sent(first, address);
    emails.sendDue();
    // Another practice also has something for the same Old Practice.
    var other = both.other();
    var person = practices.person(other, "STAFF");
    var strange = practices.sessionOf(person);
    var entry =
        "/api/staff/practices/%s/directory/entries/%s"
            .formatted(other.id(), both.one().directoryEntry());
    assertThat(SignInHelper.getIn(strange, entry).jsonPath().getString("address"))
        .isEqualTo("CONFIRMED");

    report(first, kind);

    var isSpam = kind == EmailReports.Kind.COMPLAINT;
    assertThat(statusOf(first)).isEqualTo("SENT");
    assertThat(open(first).getString("sent.emailState")).isEqualTo(kind.name());
    assertThat(history().getLast())
        .isEqualTo(
            "%s JOB %s {}"
                .formatted(isSpam ? "SENT_EMAIL_MARKED_AS_SPAM" : "SENT_EMAIL_CAME_BACK", first));
    assertThat(
            helper.asAdministrator(
                "SELECT problem FROM transfers.directory_address WHERE problem IS NOT NULL"))
        .containsExactly(isSpam ? "COMPLAINT" : "RETURNED");
    // It learns that, in the same words for each kind, and neither whose email it was nor to where.
    var seen = SignInHelper.getIn(strange, entry);
    assertThat(seen.jsonPath().getString("address")).isEqualTo("STOPPED");
    assertThat(seen.jsonPath().getString("oldPractice.email")).isNull();
    assertThat(seen.asString()).doesNotContain(address, both.one().id().toString(), kind.name());
    assertThat(
            helper.asAdministrator(
                "SELECT type FROM core.history WHERE practice_id = '%s'".formatted(other.id())))
        .isEmpty();
  }

  /** The other Request is to an entry with the same mailbox, and waits or is about to leave. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatWasOnItsWayToSuchAnAddressStops(boolean isWaiting) {
    practices.replaceAddress(both.other(), both.other().directoryEntry(), address);
    sent(first, address);
    emails.sendDue();
    if (isWaiting) {
      sent(second, address);
    } else {
      send(second, address, false, 0).then().statusCode(204);
    }
    report(first, EmailReports.Kind.RETURNED);
    var entry =
        SignInHelper.getIn(
            session,
            "/api/staff/practices/%s/directory/entries/%s"
                .formatted(both.one().id(), both.other().directoryEntry()));
    assertThat(entry.jsonPath().getString("address")).isEqualTo("STOPPED");
    assertThat(entry.asString()).doesNotContain(address);
    var found =
        postIn(
            session,
            "/api/staff/practices/%s/directory/search".formatted(both.one().id()),
            Map.of("text", "Shared Invention " + both.other().directoryEntry()));
    assertThat(found.asString())
        .contains(both.other().directoryEntry().toString())
        .doesNotContain(address);
    afterTheSeconds();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    var page = open(second);
    if (isWaiting) {
      assertThat(page.getString("sent.emailState")).isEqualTo("FAILED");
    } else {
      assertThat(page.getString("sending.notSent")).isEqualTo("ADDRESS_STOPPED");
    }
  }

  /** What isn't final, or comes in the wrong order, changes nothing. A complaint stays one. */
  @Test
  void onlyWhatIsFinalTakesTheMark() {
    sent(first, address);
    emails.sendDue();
    var problem =
        "SELECT coalesce(problem, '-') FROM transfers.directory_address WHERE address = '%s'";
    for (var kind : List.of(EmailReports.Kind.DELAYED, EmailReports.Kind.DELIVERED)) {
      report(first, kind);
      assertThat(one(problem.formatted(address))).isEqualTo("-");
    }
    report(first, EmailReports.Kind.RETURNED);
    assertThat(one(problem.formatted(address))).isEqualTo("RETURNED");
    // The same said more exactly.
    report(first, EmailReports.Kind.NO_MAILBOX);
    assertThat(history()).filteredOn(entry -> entry.startsWith("SENT_EMAIL_")).hasSize(1);
    report(first, EmailReports.Kind.COMPLAINT);
    assertThat(history()).filteredOn(entry -> entry.startsWith("SENT_EMAIL_")).hasSize(2);
    assertThat(one(problem.formatted(address))).isEqualTo("COMPLAINT");
    var before = everything();
    report(first, EmailReports.Kind.RETURNED);
    report(first, EmailReports.Kind.COMPLAINT);
    assertThat(everything()).isEqualTo(before);
  }

  /**
   * The report is about the address that the email went to, and never about a newer one. Also after
   * it was sent again: see SendAgainTest.
   */
  @Test
  void aNewerAddressKeepsItsMark() {
    sent(first, address);
    emails.sendDue();
    practices.replaceAddress(both.one(), both.one().directoryEntry(), "new@old.example");
    report(first, EmailReports.Kind.RETURNED);
    assertThat(count("transfers.directory_address WHERE problem IS NOT NULL")).isEqualTo("0");
    // A restored database must know that mailbox as stopped.
    assertThat(count("core.outside_entry WHERE kind = 'ADDRESS_STOPPED'")).isEqualTo("1");
    assertThat(open(first).getString("sent.emailState")).isEqualTo("RETURNED");
    // Nobody confirms the earlier one again without hearing of that.
    assertThat(count("transfers.stopped_mailbox WHERE address = '%s'".formatted(address)))
        .isEqualTo("1");
  }

  /** Another address never comes with a call. What takes its place needs a second person. */
  @Test
  void aCallDoesNotBringAnotherAddress() {
    sent(first, address);
    emails.sendDue();
    report(first, EmailReports.Kind.RETURNED);
    var before = everything();
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/directory/entries/%s/calls"
                .formatted(both.one().id(), both.one().directoryEntry()),
            Map.of(
                "form",
                UUID.randomUUID(),
                "typedBy",
                staff.email(),
                "details",
                Map.of(
                    "called", true,
                    "listing", "https://listing.example/called",
                    "email", "other@old.example")));
    assertRefused(answer, 409, "entry-address-stopped");
    assertThat(everything()).isEqualTo(before);
  }

  private Response asSuperAdmin(String session, String call) {
    return postIn(
        session,
        "/api/staff/directory/calls/%s/%s/decide".formatted(both.other().id(), call),
        Map.of("listed", true, "pressedBy", SignInHelper.EMAIL));
  }

  /**
   * It was made while the entry had no address, so it isn't about the one that is stopped now. Only
   * a new call is.
   */
  @Test
  void aCallFromBeforeNeverConfirmsAStoppedAddress() {
    var other = both.other();
    var entry = both.one().directoryEntry();
    var call = UUID.randomUUID().toString();
    practices.checkCompletely(other, "0355501199");
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
          called_by, called_at, needs_second, state, practice_id)
        VALUES ('%s', '%s', gen_random_uuid(), '0255501001', 'https://listing.example/called', '%s',
          '%s', now(), true, 'WAITING', '%s')\
        """
            .formatted(call, entry, address, other.practiceAdmin(), other.id()));
    sent(first, address);
    emails.sendDue();
    report(first, EmailReports.Kind.NO_MAILBOX);
    var person = practices.person(other, "STAFF");
    var strange = practices.sessionOf(person);
    var superAdmin = helper.signedIn(helper.account());
    var before = everything();
    assertRefused(
        postIn(
            strange,
            "/api/staff/practices/%s/directory/calls/%s/decide".formatted(other.id(), call),
            Map.of("listed", true, "pressedBy", person.email())),
        409,
        "entry-address-stopped");
    assertRefused(asSuperAdmin(superAdmin, call), 409, "entry-address-stopped");
    assertThat(everything()).isEqualTo(before);
  }

  /**
   * A call of another practice waits for a second person, while the mailbox is stopped as the
   * confirmed address of another entry. A new call can confirm it only for an entry that has it,
   * which is in SendAgainTest.
   */
  @Test
  void nobodyConfirmsAMailboxThatIsStopped() {
    var code = "entry-email-stopped";
    var entry = both.other().directoryEntry();
    var other = both.other();
    var call = UUID.randomUUID().toString();
    helper.asAdministrator(
        "DELETE FROM transfers.directory_address WHERE entry_id = '%s'"
            .formatted(both.other().directoryEntry()));
    practices.checkCompletely(other, "0355501199");
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
          called_by, called_at, needs_second, state, practice_id)
        VALUES ('%s', '%s', gen_random_uuid(), '0255501001', 'https://listing.example/called', '%s',
          '%s', now(), true, 'WAITING', '%s')\
        """
            .formatted(call, entry, address, other.practiceAdmin(), other.id()));
    sent(first, address);
    emails.sendDue();
    report(first, EmailReports.Kind.NO_MAILBOX);

    var person = practices.person(other, "STAFF");
    var strange = practices.sessionOf(person);
    var directory = "/api/staff/practices/%s/directory/".formatted(other.id());
    var details =
        Map.of("called", true, "listing", "https://listing.example/called", "email", address);
    var superAdmin = helper.signedIn(helper.account());
    var before = everything();
    assertRefused(
        postIn(strange, directory + "entries/%s/calls/check".formatted(entry), details), 409, code);
    assertRefused(
        postIn(
            strange,
            directory + "entries/%s/calls".formatted(entry),
            Map.of("form", UUID.randomUUID(), "typedBy", person.email(), "details", details)),
        409,
        code);
    assertRefused(
        postIn(
            strange,
            directory + "calls/%s/decide".formatted(call),
            Map.of("listed", true, "pressedBy", person.email())),
        409,
        code);
    assertRefused(asSuperAdmin(superAdmin, call), 409, code);
    assertThat(everything()).isEqualTo(before);
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM transfers.directory_call WHERE practice_id = '%s' AND entry_id = '%s'"
                        .formatted(other.id(), entry)
                    + " AND state <> 'OVERTAKEN'"))
        .containsExactly("WAITING");
    // Another address of the entry that has none is fine.
    postIn(
            strange,
            directory + "entries/%s/calls/check".formatted(entry),
            Map.of(
                "called",
                true,
                "listing",
                "https://listing.example/called",
                "email",
                "other@old.example"))
        .then()
        .statusCode(200);
  }

  // The lock on what was signed

  @Test
  void whatWasSentWithIsLockedAndStaysLocked() {
    var file = storeForm();
    var lockedUntil =
        "SELECT coalesce(locked_until::text, '-') FROM core.stored_file WHERE id = '%s'"
            .formatted(file);
    runTheCleanUp();
    assertThat(one(lockedUntil)).isEqualTo("-");
    sent(first, address);
    // Not in the transaction that sends.
    assertThat(one(lockedUntil)).isEqualTo("-");
    runTheCleanUp();
    assertThat(one(lockedUntil)).isEqualTo("2027-01-28 01:00:10+00");
    clock.forward(Duration.ofDays(7));
    runTheCleanUp();
    assertThat(one(lockedUntil)).isEqualTo("2027-01-28 01:00:10+00");
    clock.forward(Duration.ofSeconds(1));
    // Whatever became of the Request since then, and of the practice.
    move(first, Status.COMPLETE);
    practices.suspend(both.one());
    runTheCleanUp();
    assertThat(one(lockedUntil)).isEqualTo("2027-02-04 01:00:11+00");
    // The store would hide it without a complaint, so the database says that nothing removes it.
    assertThatThrownBy(() ->
            helper.asAdministrator(
                "UPDATE core.stored_file SET state = 'REMOVING', delete_at = now() WHERE id = '%s'"
                    .formatted(file)))
        .hasStackTraceContaining("stored_file_locked_check");
    assertThat(StoredFiles.names())
        .contains(one("SELECT stored_name FROM core.stored_file WHERE id = '%s'".formatted(file)));
  }

  /** Others of the same practice that were sent, each with a form that is locked so long. */
  private List<String> formsLockedUntil(String... ends) {
    var forms = new ArrayList<String>();
    for (var end : ends) {
      var pack = UUID.randomUUID();
      var stored = UUID.randomUUID();
      StoredFiles.put(stored.toString(), new byte[] {1});
      helper.asAdministrator(
          """
          SET session_replication_role = replica;
          INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, sent_to, practice_id)
            SELECT gen_random_uuid(), '%1$s', entry_id,
              translate(upper(left('%1$s', 3) || '-' || substr('%1$s', 4, 3)), '01ABE', 'GHJKM'), 'COMPLETE', now(), now(),
              'a@old.example', practice_id
            FROM transfers.request WHERE id = '%2$s';
          INSERT INTO core.stored_file (id, purpose, subject_id, stored_name, hash, size, made_at,
              state, locked_until, practice_id)
            VALUES ('%3$s', 'SIGNED_FORM', '%1$s', '%3$s', sha256('\\x01'), 1, now(), 'STORED', %4$s,
              '%5$s');
          INSERT INTO transfers.signed_form (pack_id, file_id, method, words, signed_at, practice_id)
            VALUES ('%1$s', '%3$s', 'TYPED', 1, now(), '%5$s');
          SET session_replication_role = origin\
          """
              .formatted(
                  pack, first, stored, end == null ? "NULL" : "'" + end + "'", both.one().id()));
      forms.add(stored.toString());
    }
    return forms;
  }

  private SentForms sentForms(List<String> asked, int failures) {
    var store =
        new LocalFileStore(StoredFiles.FOLDER, clock) {
          @Override
          public void lock(Place place, UUID name) {
            asked.add(name.toString());
            if (asked.size() <= failures) {
              throw new TemporarilyUnavailableException("The invented store is down");
            }
            super.lock(place, name);
          }
        };
    return new SentForms(
        transactions, new FileVault(transactions, store, outbox, gate, clock), gate, clock);
  }

  /** So no old lock runs out while a store fails or new forms come. */
  @Test
  void theLocksThatEndSoonComeFirst() {
    var forms =
        formsLockedUntil(
            null, "2027-01-20T00:00:00Z", "2027-01-05T00:00:00Z", "2026-12-26T00:00:00Z");
    var asked = new ArrayList<String>();
    var soon = clock.instant().plus(Duration.ofMinutes(5));
    sentForms(asked, 0).run(PracticeScope.of(both.one().id()), soon);
    assertThat(asked).containsExactly(forms.get(3), forms.get(2), forms.get(0), forms.get(1));
  }

  /** Then the store itself doesn't work, and the next run tries again. */
  @ParameterizedTest
  @CsvSource({"2, 5", "3, 3"})
  void afterThreeFailuresTheRunEnds(int failures, int tries) {
    formsLockedUntil(null, null, null, null, null);
    var asked = new ArrayList<String>();
    var soon = clock.instant().plus(Duration.ofMinutes(5));
    sentForms(asked, failures).run(PracticeScope.of(both.one().id()), soon);
    assertThat(asked).hasSize(tries);
  }

  /** A store that fails costs nothing but time, and the sending doesn't wait for it. */
  @Test
  void aFormThatCannotBeLockedIsTriedAgain() {
    var file = storeForm();
    StoredFiles.clear();
    sent(first, address);
    runTheCleanUp();
    var locked = "core.stored_file WHERE locked_until IS NOT NULL";
    assertThat(count(locked)).isEqualTo("0");
    StoredFiles.put(
        one("SELECT stored_name FROM core.stored_file WHERE id = '%s'".formatted(file)),
        new byte[] {1});
    runTheCleanUp();
    assertThat(count(locked)).isEqualTo("1");
  }

  private void runTheCleanUp() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  private String storeForm() {
    var stored = UUID.randomUUID();
    StoredFiles.put(stored.toString(), new byte[] {1});
    var file =
        one(
            """
            INSERT INTO core.stored_file (id, purpose, subject_id, stored_name, hash, size, made_at,
              state, practice_id)
            VALUES (gen_random_uuid(), 'SIGNED_FORM', '%s', '%s', sha256('\\x01'), 1, now(), 'STORED',
              '%s') RETURNING id\
            """
                .formatted(pack, stored, both.one().id()));
    helper.asAdministrator(
        """
        INSERT INTO transfers.signed_form (pack_id, file_id, method, words, signed_at, practice_id)
        VALUES ('%s', '%s', 'TYPED', 1, now(), '%s')\
        """
            .formatted(pack, file, both.one().id()));
    return file;
  }

  // The lists

  @Test
  void theListSaysWhatIsAboutToLeaveAndWhatCameBack() {
    send(first, address, false, 0).then().statusCode(204);
    assertThat(listed("aboutToLeave", first)).isEqualTo("true");
    assertThat(listed("aboutToLeave", second)).isEqualTo("false");
    assertThat(listed("emailState", first)).isNull();
    afterTheSeconds();
    assertThat(listed("aboutToLeave", first)).isEqualTo("false");
    assertThat(listed("emailState", first)).isEqualTo("NOT_SENT");
    emails.sendDue();
    report(first, EmailReports.Kind.DELAYED);
    assertThat(listed("emailState", first)).isEqualTo("DELAYED");
    assertThat(open(first).getString("sent.emailState")).isEqualTo("DELAYED");
    report(first, EmailReports.Kind.RETURNED);
    assertThat(listed("emailState", first)).isEqualTo("RETURNED");
  }

  private String listed(String what, String request) {
    var answer =
        postIn(
            session,
            "/api/staff/practices/%s/requests/list".formatted(both.one().id()),
            Map.of("list", "OPEN"));
    answer.then().statusCode(200);
    return answer
        .jsonPath()
        .getString("requests.find { it.id == '%s' }.%s".formatted(request, what));
  }
}
