package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.history.Actor;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.files.LocalFileStore;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.Deadlines;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.quarkus.test.junit.QuarkusMock;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a suspension does with what runs: whatever happens at that moment, and which times are
 * longer afterwards (Story 6.2, G-27).
 */
@ServerTest
class SuspensionTimesTest {

  private static final Duration TEN_DAYS = Duration.ofDays(10);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Sendings sendings;
  @Inject Deadlines deadlines;
  @Inject CleanUp cleanUp;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject OpenedRequests requests;
  @Inject SignedPapers papers;

  private AuthenticatorApp app;
  private String superAdmin;
  private Both both;
  private Person staff;
  private String session;
  private String address;

  /** Both practices have one Request that waits for its signature, prepared now. */
  @BeforeEach
  void twoPractices() {
    helper.makeTablesNew();
    helper.startEmptyLater();
    app = helper.account();
    both = practices.add();
    practices.nothingIsSigned();
    for (var practice : List.of(both.one(), both.other())) {
      practices.checkCompletely(practice, "0255501199");
    }
    address = practices.confirmAddress(both.one(), both.one().directoryEntry());
    helper.asAdministrator("DELETE FROM transfers.request_opening");
    helper.asAdministrator("DELETE FROM transfers.request");
    helper.asAdministrator("DELETE FROM core.email");
    superAdmin = signedInNow();
    staff = practices.person(both.one(), "STAFF");
    session = practices.sessionOf(staff);
    for (var practice : List.of(both.one(), both.other())) {
      inPractice(
          practice,
          connection ->
              lifecycle.start(
                  connection,
                  Actor.person(practice.practiceAdmin()),
                  practice.signingPack(),
                  List.of(practice.directoryEntry()),
                  Status.WAITING_FOR_SIGNATURE));
    }
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private interface Work {
    void run(java.sql.Connection connection) throws java.sql.SQLException;
  }

  private void inPractice(Practice practice, Work work) {
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          work.run(connection);
          return null;
        });
  }

  private String one(String sql) {
    return helper.asAdministrator(sql).getFirst();
  }

  private String requestOf(Practice practice) {
    return one(
        "SELECT id FROM transfers.request WHERE practice_id = '%s' ORDER BY id LIMIT 1"
            .formatted(practice.id()));
  }

  private String stateOf(Practice practice) {
    return one(
        "SELECT concat_ws(' ', status, closed_reason) FROM transfers.request WHERE id = '%s'"
            .formatted(requestOf(practice)));
  }

  private void move(Practice practice, Status to) {
    inPractice(
        practice,
        connection ->
            lifecycle.change(
                connection,
                Actor.person(practice.practiceAdmin()),
                UUID.fromString(requestOf(practice)),
                to,
                null));
  }

  private static String path(Practice practice, String what) {
    return "/api/staff/practices/" + practice.id() + "/" + what;
  }

  /** A new session, because the last one can be long over. */
  private String signedInNow() {
    var id = UUID.fromString(one("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'"));
    return practices.sessionOf(new Person(id, SignInHelper.EMAIL, null));
  }

  private Response suspend() {
    return postIn(superAdmin, path(both.one(), "suspend"), reason("SUSPENDED"));
  }

  private void newRequestsStopped() {
    superAdmin = signedInNow();
    postIn(superAdmin, path(both.one(), "stop-new-requests"), reason("NO_NEW_REQUESTS"))
        .then()
        .statusCode(200);
  }

  /** From a page that shows everything as it is now. */
  private Map<String, String> reason(String kind) {
    var form = new HashMap<>(Map.of("reason", "Invented"));
    helper
        .asAdministrator(
            """
            SELECT id FROM core.practice_stop WHERE practice_id = '%s' AND kind = '%s'
            ORDER BY started_at DESC, id DESC LIMIT 1\
            """
                .formatted(both.one().id(), kind))
        .forEach(id -> form.put("seen", id));
    return form;
  }

  private void suspended() {
    superAdmin = signedInNow();
    suspend().then().statusCode(200);
  }

  private void end() {
    superAdmin = signedInNow();
    var stop =
        one("SELECT id FROM core.practice_stop WHERE kind = 'SUSPENDED' AND ended_at IS NULL");
    postIn(superAdmin, path(both.one(), "suspend/end"), Map.of("stop", stop, "resetsDone", true))
        .then()
        .statusCode(200);
    session = practices.sessionOf(staff);
  }

  private void suspendedFor(Duration time) {
    suspended();
    clock.forward(time);
    end();
  }

  private void cleanUp() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  private void runAt(Instant moment) {
    clock.stopAt(moment);
    cleanUp();
  }

  // ENDS

  /** 14 days to sign: ten more for the practice that was suspended, and none for the other one. */
  @Test
  void theTimeToSignIsLongerByTheSuspension() {
    var end = clock.instant().plus(Duration.ofDays(14));
    var stored = one("SELECT string_agg(sign_by::text, ' ' ORDER BY id) FROM transfers.request");
    clock.forward(Duration.ofDays(3));
    suspendedFor(TEN_DAYS);

    runAt(end.minusMillis(1));
    assertThat(stateOf(both.other())).isEqualTo("WAITING_FOR_SIGNATURE");
    runAt(end);
    assertThat(stateOf(both.other())).isEqualTo("CLOSED NOT_SIGNED");
    assertThat(stateOf(both.one())).isEqualTo("WAITING_FOR_SIGNATURE");
    // Worked out whenever it is asked, and never written.
    assertThat(one("SELECT sign_by::text FROM transfers.request WHERE sign_by IS NOT NULL"))
        .isIn((Object[]) stored.split(" (?=2)"));
    runAt(end.plus(TEN_DAYS).minusMillis(1));
    assertThat(stateOf(both.one())).isEqualTo("WAITING_FOR_SIGNATURE");
    runAt(end.plus(TEN_DAYS));
    assertThat(stateOf(both.one())).isEqualTo("CLOSED NOT_SIGNED");
  }

  /** AGAIN: twice, and the job is late. */
  @Test
  void twoSuspensionsCountOnceEach() {
    var end = clock.instant().plus(Duration.ofDays(14));
    clock.forward(Duration.ofDays(1));
    suspendedFor(TEN_DAYS);
    suspendedFor(TEN_DAYS);
    runAt(end.plus(Duration.ofDays(20)).minusMillis(1));
    assertThat(stateOf(both.one())).isEqualTo("WAITING_FOR_SIGNATURE");
    runAt(end.plus(Duration.ofDays(25)));
    assertThat(stateOf(both.one())).isEqualTo("CLOSED NOT_SIGNED");
  }

  /** The job hadn't closed it when the practice was suspended. */
  @Test
  void whatWasOverBeforeStaysOver() {
    clock.forward(Duration.ofDays(14));
    suspendedFor(TEN_DAYS);
    cleanUp();
    assertThat(stateOf(both.one())).isEqualTo("CLOSED NOT_SIGNED");
  }

  private void sign(Practice practice) {
    move(practice, Status.READY_TO_SEND);
  }

  private JsonPath list(String which) {
    var answer =
        postIn(
            practices.sessionOf(staff), path(both.one(), "requests/list"), Map.of("list", which));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /**
   * The six months of the signature run on (G-27). The practice learns it from a line above the
   * list, for 30 days (D-64).
   */
  @Test
  void theTimeToSendIsNotLongerAndTheListSaysSo() {
    var signed = clock.instant().toString();
    sign(both.one());
    sign(both.other());
    var before = one("SELECT string_agg(send_by::text, ' ') FROM transfers.request");
    clock.forward(Duration.ofDays(170));
    assertThat(list("OPEN").getList("endedMeanwhile")).isEmpty();
    superAdmin = signedInNow();
    var from = clock.instant().toString();
    suspendedFor(Duration.ofDays(20));
    var to = clock.instant().toString();
    assertThat(one("SELECT string_agg(send_by::text, ' ') FROM transfers.request"))
        .isEqualTo(before);

    // Before and after the job has closed it.
    for (var time = 0; time < 2; time++) {
      for (var which : List.of("OPEN", "FINISHED")) {
        assertThat(list(which).getList("endedMeanwhile"))
            .isEqualTo(List.of(ended(from, to, 1, signed)));
      }
      cleanUp();
      assertThat(stateOf(both.one())).isEqualTo("CLOSED NOT_SENT_IN_TIME");
    }
    postIn(
            practices.sessionOf(both.other(), "STAFF", null),
            path(both.other(), "requests/list"),
            Map.of("list", "OPEN"))
        .then()
        .statusCode(200)
        .body("endedMeanwhile", empty());
    clock.forward(Duration.ofDays(30));
    session = practices.sessionOf(staff);
    assertThat(list("FINISHED").getList("endedMeanwhile")).isEmpty();
  }

  private static Map<String, Object> ended(String from, String to, int count, String signed) {
    return Map.of("from", from, "to", to, "count", count, "signedUntil", signed);
  }

  /**
   * The same for forms on paper, whose day counts from its beginning. In a form that was signed
   * both ways, the last signature is the one that the line names.
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theTimeToSendOfAPaperIsNotLongerEither(boolean isAlsoOnScreen) {
    papers.clear();
    var onPaper = requestOf(both.one());
    // Nobody is added to a form that somebody signed.
    if (isAlsoOnScreen) {
      inPractice(
          both.one(),
          connection ->
              lifecycle.start(
                  connection,
                  Actor.person(both.one().practiceAdmin()),
                  both.one().signingPack(),
                  List.of(both.other().directoryEntry()),
                  Status.WAITING_FOR_SIGNATURE));
    }
    papers.sign(papers.desk(both.one(), onPaper, staff));
    var start = clock.instant();
    // 24 December 2036 in Sydney.
    var signed = "2036-12-23T13:00:00Z";
    if (isAlsoOnScreen) {
      inPractice(
          both.one(),
          connection ->
              lifecycle.change(
                  connection,
                  Actor.VISITOR,
                  UUID.fromString(
                      one(
                          "SELECT id FROM transfers.request WHERE status = 'WAITING_FOR_SIGNATURE'"
                              + " AND practice_id = '"
                              + both.one().id()
                              + "'")),
                  Status.READY_TO_SEND,
                  null));
      signed = start.toString();
    }
    clock.forward(Duration.ofDays(170));
    superAdmin = signedInNow();
    var from = clock.instant().toString();
    suspendedFor(Duration.ofDays(20));
    var to = clock.instant().toString();
    for (var which : List.of("OPEN", "FINISHED")) {
      assertThat(list(which).getList("endedMeanwhile"))
          .isEqualTo(List.of(ended(from, to, isAlsoOnScreen ? 2 : 1, signed)));
    }
  }

  /** Two suspensions soon after each other, and each has let one run out. */
  @Test
  void eachSuspensionHasItsOwnLine() {
    var first = clock.instant().toString();
    sign(both.one());
    clock.forward(Duration.ofDays(15));
    addSignedRequest();
    var second = clock.instant().toString();
    clock.forward(Duration.ofDays(165));
    var from = new String[2];
    var to = new String[2];
    for (var time = 0; time < 2; time++) {
      from[time] = clock.instant().toString();
      suspendedFor(TEN_DAYS);
      to[time] = clock.instant().toString();
      clock.forward(Duration.ofDays(2));
    }
    session = practices.sessionOf(staff);
    assertThat(list("OPEN").getList("endedMeanwhile"))
        .isEqualTo(List.of(ended(from[1], to[1], 1, second), ended(from[0], to[0], 1, first)));
    clock.forward(Duration.ofDays(20));
    // The first one is over for more than 30 days.
    assertThat(list("OPEN").getList("endedMeanwhile"))
        .isEqualTo(List.of(ended(from[1], to[1], 1, second)));
  }

  /** Another one of the same practice, of another patient, signed now. */
  private void addSignedRequest() {
    var pack = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
          someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
        SELECT '%s', patient_name, '1962-05-24', patient_email, false, gen_random_uuid(),
          prepared_by, '%s', practice_id FROM transfers.signing_pack WHERE id = '%s'\
        """
            .formatted(pack, clock.instant(), both.one().signingPack()));
    inPractice(
        both.one(),
        connection -> {
          var by = Actor.person(both.one().practiceAdmin());
          lifecycle.start(
              connection,
              by,
              pack,
              List.of(both.one().directoryEntry()),
              Status.WAITING_FOR_SIGNATURE);
        });
    var request =
        UUID.fromString(
            one("SELECT id FROM transfers.request WHERE pack_id = '%s'".formatted(pack)));
    inPractice(
        both.one(),
        connection ->
            lifecycle.change(
                connection,
                Actor.person(both.one().practiceAdmin()),
                request,
                Status.READY_TO_SEND,
                null));
  }

  /** Its time would have run out in the suspension, but Staff had ended it before. */
  @Test
  void whatStaffWithdrewIsNotCounted() {
    sign(both.one());
    clock.forward(Duration.ofDays(170));
    session = practices.sessionOf(staff);
    postIn(
            session,
            path(both.one(), "requests/" + requestOf(both.one()) + "/withdraw"),
            Map.of(
                "status",
                "READY_TO_SEND",
                "since",
                helper.sinceOf(requestOf(both.one())),
                "telling",
                "NOBODY",
                "pressedBy",
                staff.email()))
        .then()
        .statusCode(204);
    assertThat(one("SELECT count(*) FROM transfers.request WHERE send_by IS NOT NULL"))
        .isEqualTo("1");
    suspendedFor(Duration.ofDays(20));
    assertThat(stateOf(both.one())).isEqualTo("CLOSED WITHDRAWN");
    assertThat(list("FINISHED").getList("endedMeanwhile")).isEmpty();
  }

  /** One that has time left isn't counted. */
  @Test
  void onlyWhatRanOutMeanwhileIsCounted() {
    sign(both.one());
    clock.forward(Duration.ofDays(20));
    superAdmin = signedInNow();
    suspendedFor(TEN_DAYS);
    assertThat(list("OPEN").getList("endedMeanwhile")).isEmpty();
  }

  /** What is closed is deleted when it was said, also while the practice is suspended. */
  @Test
  void whatIsDeletedIsNotKeptLonger() {
    clock.forward(Duration.ofDays(14));
    cleanUp();
    var before = one("SELECT string_agg(delete_at::text, ' ') FROM transfers.request");
    superAdmin = signedInNow();
    suspendedFor(TEN_DAYS);
    cleanUp();
    assertThat(one("SELECT string_agg(delete_at::text, ' ') FROM transfers.request"))
        .isEqualTo(before);
  }

  /** One warning at most, also when it was waiting when the practice was suspended. */
  @Test
  void eachRequestIsWarnedAboutOnce() {
    sign(both.one());
    clock.stopAt(
        Instant.parse(
                one(
                    "SELECT to_char(send_by, 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') FROM transfers.request"
                        + " WHERE send_by IS NOT NULL"))
            .minus(Duration.ofDays(6)));
    cleanUp();
    superAdmin = signedInNow();
    suspended();
    // The gate refuses it now.
    emails.sendDue();
    clock.forward(Duration.ofDays(3));
    cleanUp();
    emails.sendDue();
    end();
    SentEmails.clear();
    for (var hours = 0; hours < 48; hours += 12) {
      cleanUp();
      emails.sendDue();
      clock.forward(Duration.ofHours(12));
    }
    assertThat(SentEmails.all())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo("checked@clinic.example"));
  }

  /** The new time counts for what is open, with the days of the suspension on top. */
  @ParameterizedTest
  @CsvSource({
    // Prepared 2 days before, suspended for 10, and one day after: the 13th day of 24.
    "1, 30, 40",
    "1, 20, 30",
    // Shorter, but never sooner than in 7 days from then.
    "1, 2, 20",
    // The 16th day. The stored end, 14, is over, and the real one isn't.
    "4, 30, 40"
  })
  void anotherTimeToSignKeepsTheDaysOfTheSuspension(int after, int days, int expected) {
    var start = clock.instant();
    clock.forward(Duration.ofDays(2));
    superAdmin = signedInNow();
    suspendedFor(TEN_DAYS);
    clock.forward(Duration.ofDays(after));
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    helper.asAdministrator("DELETE FROM core.practice_setting");
    postIn(
            practices.sessionOf(admin),
            path(both.one(), "settings/open-work"),
            Map.of("setting", "REQUEST_TO_SIGN"))
        .then()
        .statusCode(200)
        .body("count", equalTo(1));
    postIn(
            practices.sessionOf(admin),
            path(both.one(), "settings"),
            Map.of(
                "setting",
                "REQUEST_TO_SIGN",
                "value",
                days,
                "seenValue",
                14,
                "seenSource",
                "STARTING_VALUE",
                "openWork",
                true,
                "pressedBy",
                admin.email()))
        .then()
        .statusCode(200);
    var end = start.plus(Duration.ofDays(expected));
    runAt(end.minusMillis(1));
    assertThat(stateOf(both.one())).isEqualTo("WAITING_FOR_SIGNATURE");
    runAt(end);
    assertThat(stateOf(both.one())).isEqualTo("CLOSED NOT_SIGNED");
  }

  // The Upload Link and its email

  private Response pressSend() {
    return postIn(
        session,
        path(both.one(), "requests/" + requestOf(both.one()) + "/send"),
        Map.of("pressedBy", staff.email(), "address", address, "urgent", false, "version", 0));
  }

  /** Sent, and its email waits in the outbox. */
  private void send() {
    pressSend().then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(stateOf(both.one())).isEqualTo("SENT");
  }

  private Response openLink(String token) {
    return Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("X-Forwarded-For", helper.otherAddress())
        .contentType("application/json")
        .body(Map.of("token", token, "reopen", true))
        .post("/api/visitor/links/open");
  }

  private static String tokenInTheEmail() {
    return remember(SentEmails.all().getLast().text().split("/upload#")[1].split("\\s")[0]);
  }

  private void assertLink(String token, String state) {
    openLink(token).then().statusCode(200).body("state", equalTo(state));
  }

  @Test
  void theLinkWorksLongerByTheSuspension() {
    sign(both.one());
    send();
    var end = clock.instant().plus(Duration.ofDays(60));
    var stored = one("SELECT expires_at::text FROM core.access_grant WHERE purpose = 'UPLOAD'");
    emails.sendDue();
    var token = tokenInTheEmail();
    clock.forward(Duration.ofDays(5));
    superAdmin = signedInNow();
    suspended();
    // Also when it would be over by now.
    clock.forward(TEN_DAYS);
    assertLink(token, "ON_HOLD");
    end();
    assertLink(token, "WORKS");
    clock.stopAt(end.plus(TEN_DAYS).minusMillis(1));
    assertLink(token, "WORKS");
    clock.stopAt(end.plus(TEN_DAYS));
    assertLink(token, "EXPIRED");
    assertThat(one("SELECT expires_at::text FROM core.access_grant WHERE purpose = 'UPLOAD'"))
        .isEqualTo(stored);
  }

  @Test
  void aLinkThatWasOverStaysOverAndSaysOnHoldMeanwhile() {
    sign(both.one());
    send();
    emails.sendDue();
    var token = tokenInTheEmail();
    clock.forward(Duration.ofDays(60));
    assertLink(token, "EXPIRED");
    superAdmin = signedInNow();
    suspended();
    assertLink(token, "ON_HOLD");
    clock.forward(TEN_DAYS);
    end();
    assertLink(token, "EXPIRED");
  }

  /** It is locked until Staff unlock it, and the list still says so in the days that were added. */
  @Test
  void aLockedLinkIsShownAsLongAsItLives() {
    sign(both.one());
    send();
    helper.asAdministrator(
        "UPDATE core.access_grant SET locked_at = made_at WHERE purpose = 'UPLOAD'");
    superAdmin = signedInNow();
    suspendedFor(TEN_DAYS);
    clock.forward(Duration.ofDays(59));
    session = practices.sessionOf(staff);
    assertThat(list("OPEN").getBoolean("requests[0].locked")).isTrue();
    clock.forward(Duration.ofDays(1));
    session = practices.sessionOf(staff);
    assertThat(list("OPEN").getBoolean("requests[0].locked")).isFalse();
  }

  /** Its own time, 53 days, would be over long before. */
  @Test
  void anEmailThatWaitedThroughALongSuspensionStillLeaves() {
    sign(both.one());
    send();
    suspended();
    SentEmails.clear();
    for (var day = 0; day < 90; day += 30) {
      clock.forward(Duration.ofDays(30));
      emails.sendDue();
    }
    assertThat(SentEmails.all()).isEmpty();
    assertThat(one("SELECT state FROM core.email WHERE template = 'REQUEST'")).isEqualTo("WAITING");
    end();
    clock.forward(Duration.ofMinutes(15));
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    assertLink(tokenInTheEmail(), "WORKS");
    assertThat(one("SELECT count(*) FROM core.history WHERE type = 'SENT_EMAIL_NEVER_LEFT'"))
        .isEqualTo("0");
  }

  /** Its time was over before the suspension, so the Old Practice would have too few days. */
  @Test
  void anEmailThatWasTooLateBeforeNeverLeaves() {
    sign(both.one());
    send();
    clock.forward(Duration.ofDays(53));
    superAdmin = signedInNow();
    suspendedFor(TEN_DAYS);
    clock.forward(Duration.ofMinutes(15));
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(one("SELECT count(*) FROM core.history WHERE type = 'SENT_EMAIL_NEVER_LEFT'"))
        .isEqualTo("1");
  }

  /** What Staff and visitors do with a link in the days that a suspension added. */
  @Test
  void inTheAddedDaysTheLinkOpensAndStaysOpen() {
    sign(both.one());
    send();
    emails.sendDue();
    var token = tokenInTheEmail();
    clock.forward(Duration.ofDays(5));
    suspendedFor(TEN_DAYS);
    // The stored end was five days before.
    clock.forward(Duration.ofDays(50));
    cleanUp();
    // The practice hears that the time is nearly over, before the code is asked for.
    emails.sendDue();
    var opened = opened(token);
    opened.call("GET", "", null).then().statusCode(200);
    clock.forward(Duration.ofMinutes(50));
    opened.post("/active", null).then().statusCode(200);
    clock.forward(Duration.ofMinutes(50));
    cleanUp();
    opened.call("GET", "", null).then().statusCode(200);
  }

  /** In a browser of its own, with a code from the email. */
  private Opened opened(String token) {
    var opened =
        new Opened(
            null,
            requestOf(both.one()),
            token,
            one("SELECT id FROM core.access_grant WHERE purpose = 'UPLOAD'"),
            new LinkedHashMap<>());
    requests.enter(opened);
    return opened;
  }

  // OTHERS

  /** Both emails wait in the outbox when one of the two practices is suspended. */
  @Test
  void theEmailOfAnotherPracticeLeaves() {
    sign(both.one());
    send();
    sign(both.other());
    var theirs = practices.person(both.other(), "STAFF");
    var to = practices.confirmAddress(both.other(), both.other().directoryEntry());
    postIn(
            practices.sessionOf(theirs),
            path(both.other(), "requests/" + requestOf(both.other()) + "/send"),
            Map.of("pressedBy", theirs.email(), "address", to, "urgent", false, "version", 0))
        .then()
        .statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(stateOf(both.other())).isEqualTo("SENT");
    suspended();
    assertOneLeavesTo(to, both.other());
    end();
    assertOneLeavesTo(address, both.one());
  }

  /** And the Patient of this practice hears that it was sent. Nobody else gets anything. */
  private void assertOneLeavesTo(String address, Practice practice) {
    SentEmails.clear();
    for (var look = 0; look < 2; look++) {
      clock.forward(PersonEmails.LOOK_AGAIN);
      emails.sendDue();
    }
    assertThat(SentEmails.all()).hasSize(2);
    assertThat(people.others())
        .singleElement()
        .satisfies(email -> assertThat(email.to()).isEqualTo(address));
    assertThat(people.left())
        .singleElement()
        .satisfies(email ->
            assertThat(email.to())
                .isEqualTo(
                    helper
                        .asAdministrator(
                            "SELECT patient_email FROM transfers.signing_pack WHERE id = '%s'"
                                .formatted(practice.signingPack()))
                        .getFirst()));
  }

  /** What a practice added to the shared list, and the address that it confirmed, stay for all. */
  @Test
  void othersStillFindWhatASuspendedPracticeConfirmed() {
    suspended();
    var found =
        postIn(
            practices.sessionOf(both.other(), "STAFF", null),
            path(both.other(), "directory/search"),
            Map.of("text", "Shared Invention " + both.one().directoryEntry()));
    found.then().statusCode(200);
    assertThat(
            found
                .jsonPath()
                .getString(
                    "entries.find { it.id == '%s' }.emailState"
                        .formatted(both.one().directoryEntry())))
        .isEqualTo("CONFIRMED");
  }

  // STOP_NEW

  /** The form was open when new Requests were stopped, and it isn't a new one. */
  @Test
  void anOpenFormCanStillBeSigned() throws Exception {
    var signs = prepared(Doing.SIGN);
    newRequestsStopped();
    assertThat(signs.call()).isEqualTo(204);
    assertThat(stateOf(both.one())).isEqualTo("READY_TO_SEND");
    assertThat(one("SELECT count(*) FROM transfers.signed_form")).isEqualTo("1");
  }

  @Test
  void aLockedLinkCanStillBeUnlocked() {
    sign(both.one());
    send();
    emails.sendDue();
    var token = tokenInTheEmail();
    var lockedAt = clock.instant();
    helper.asAdministrator(
        "UPDATE core.access_grant SET locked_at = '%s' WHERE purpose = 'UPLOAD'"
            .formatted(lockedAt));
    newRequestsStopped();
    assertLink(token, "LOCKED");
    postIn(
            session,
            path(both.one(), "requests/" + requestOf(both.one()) + "/unlock"),
            Map.of("pressedBy", staff.email(), "lockedAt", lockedAt.toString()))
        .then()
        .statusCode(204);
    assertLink(token, "WORKS");
  }

  /** A signed Request that was never sent is new work. What is sent goes on. */
  @Test
  void theFirstSendingStopsAlsoInItsLastSeconds() {
    sign(both.one());
    pressSend().then().statusCode(204);
    newRequestsStopped();
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(stateOf(both.one())).isEqualTo("READY_TO_SEND");
    assertThat(one("SELECT not_sent FROM transfers.request WHERE not_sent IS NOT NULL"))
        .isEqualTo("PRODUCT_OFF");
    pressSend().then().statusCode(403).body("code", equalTo("product-off"));
    var stop = one("SELECT id FROM core.practice_stop WHERE ended_at IS NULL");
    postIn(superAdmin, path(both.one(), "stop-new-requests/end"), Map.of("stop", stop))
        .then()
        .statusCode(200);
    postIn(
            session,
            path(both.one(), "requests/" + requestOf(both.one()) + "/send"),
            Map.of("pressedBy", staff.email(), "address", address, "urgent", false, "version", 2))
        .then()
        .statusCode(204);
  }

  // ANSWERS

  /** Sent, and open in the browser of the Old Practice. */
  private Opened openedRequest() {
    sign(both.one());
    send();
    emails.sendDue();
    return opened(tokenInTheEmail());
  }

  private static Response answer(Opened opened, String kind, UUID press) {
    return opened.post("/answer", Map.of("kind", kind, "press", press));
  }

  private static boolean wasAnswered(Opened opened, UUID press) {
    var answer = opened.post("/answered", Map.of("press", press));
    answer.then().statusCode(200).body("size()", equalTo(1));
    return answer.jsonPath().getBoolean("answered");
  }

  private Response openPage() {
    return postIn(
        session,
        path(both.one(), "requests/" + requestOf(both.one()) + "/open"),
        Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
  }

  private JsonPath page() {
    var answer = openPage();
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  private Response resume(String shown) {
    return postIn(
        session,
        path(both.one(), "requests/" + requestOf(both.one()) + "/resume"),
        Map.of("pressedBy", staff.email(), "answer", shown));
  }

  private Response sendAgain(int version) {
    return postIn(
        session,
        path(both.one(), "requests/" + requestOf(both.one()) + "/send-again"),
        Map.of(
            "pressedBy", staff.email(), "address", address, "urgent", false, "version", version));
  }

  private int noticesSent() {
    SentEmails.clear();
    emails.sendDue();
    return (int)
        SentEmails.all().stream()
            .filter(email -> email.subject().startsWith("There is an answer"))
            .count();
  }

  /** One that is too old is removed. */
  private String stateOfNotice() {
    return one(
        "SELECT coalesce(max(state), 'REMOVED') FROM core.email WHERE template = 'REQUEST_ANSWERED'");
  }

  /** It waits as long as it is news, which is 7 days, whether or not the worker looked at it. */
  @ParameterizedTest
  @CsvSource({"3, true, 1", "3, false, 1", "8, true, 0", "8, false, 0"})
  void theNewsOfAnAnswerWaitsForTheEnd(int days, boolean isLookedAt, int expected) {
    answer(openedRequest(), "NEEDS_HELP", UUID.randomUUID()).then().statusCode(200);
    suspended();
    for (var day = 0; day < days; day++) {
      if (isLookedAt) {
        assertThat(noticesSent()).isZero();
        assertThat(stateOfNotice()).isEqualTo(day < 7 ? "WAITING" : "REMOVED");
      }
      clock.forward(Duration.ofDays(1));
    }
    if (isLookedAt) {
      assertThat(noticesSent()).isZero();
    }
    end();
    clock.forward(Duration.ofMinutes(15));
    assertThat(noticesSent()).isEqualTo(expected);
    assertThat(stateOfNotice()).isEqualTo(expected == 1 ? "SENT" : "REMOVED");
    // The answer is there all the same.
    assertThat(page().getList("answers.kind")).containsExactly("NEEDS_HELP");
  }

  /** Staff read it on the screen as soon as they could, so no email calls them to it. */
  @Test
  void theNewsOfAnAnswerDoesNotLeaveAfterResume() {
    answer(openedRequest(), "PHONE_FIRST", UUID.randomUUID()).then().statusCode(200);
    suspended();
    assertThat(noticesSent()).isZero();
    clock.forward(Duration.ofDays(1));
    end();
    resume(page().getString("answers[0].id")).then().statusCode(204);
    clock.forward(Duration.ofMinutes(15));
    assertThat(noticesSent()).isZero();
  }

  @Test
  void whileItIsSuspendedNobodyAnswersResumesOrSendsAgain() {
    var press = UUID.randomUUID();
    var opened = openedRequest();
    answer(opened, "NEEDS_HELP", press).then().statusCode(200);
    var shown = page().getString("answers[0].id");
    var patient = page().getString("patient");
    suspended();
    // With a new sign-in, because the suspension ended the one before.
    session = practices.sessionOf(staff);
    var refused = List.of(resume(shown), sendAgain(1), openPage());
    for (var answer : refused) {
      answer.then().statusCode(403).body("code", equalTo("practice-suspended"));
      assertThat(answer.asString()).doesNotContain(patient, shown);
    }
    for (var kind : List.of("NEEDS_HELP", "CANNOT_SEND")) {
      for (var one : List.of(press, UUID.randomUUID())) {
        var answer = answer(opened, kind, one);
        answer.then().statusCode(401).body("code", equalTo("not-signed-in"));
        assertThat(answer.asString()).doesNotContain(patient, both.one().name());
      }
    }
    // As before: yes for the page that sent it, and no for everybody else.
    assertThat(wasAnswered(opened, press)).isTrue();
    assertThat(wasAnswered(opened, UUID.randomUUID())).isFalse();
    assertThat(one("SELECT count(*) FROM transfers.request_answer")).isEqualTo("1");
    assertThat(stateOf(both.one())).isEqualTo("CANNOT_UPLOAD");
  }

  /** The end of the link that is shown, and that counts, has the days of the suspension. */
  @ParameterizedTest
  @CsvSource({"5, WORKS", "10, EXPIRED"})
  void resumeCountsWithTheDaysOfTheSuspension(int daysAfter, String state) {
    answer(openedRequest(), "NEEDS_HELP", UUID.randomUUID()).then().statusCode(200);
    var stored = Instant.parse(page().getString("resume.until"));
    suspendedFor(TEN_DAYS);
    assertThat(page().getString("resume.until")).isEqualTo(stored.plus(TEN_DAYS).toString());
    clock.stopAt(stored.plus(Duration.ofDays(daysAfter)));
    session = practices.sessionOf(staff);
    var page = page();
    assertThat(page.getString("resume.link")).isEqualTo(state);
    assertThat(page.getString("resume.until")).isEqualTo(stored.plus(TEN_DAYS).toString());
    var answer = resume(page.getString("answers[0].id"));
    if (state.equals("WORKS")) {
      answer.then().statusCode(204);
      assertThat(stateOf(both.one())).isEqualTo("OPENED");
    } else {
      answer.then().statusCode(409).body("code", equalTo("link-ended"));
    }
  }

  @Test
  void aSendingAgainStopsInItsLastSeconds() {
    answer(openedRequest(), "CANNOT_SEND", UUID.randomUUID()).then().statusCode(200);
    sendAgain(page().getInt("sending.version")).then().statusCode(204);
    suspended();
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    end();
    assertThat(stateOf(both.one())).isEqualTo("REFUSED");
    assertThat(page().getString("sending.notSent")).isEqualTo("PRACTICE_SUSPENDED");
    sendAgain(page().getInt("sending.version")).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(stateOf(both.one())).isEqualTo("SENT");
  }

  /** What was sent is open work, and sending it again is no new Request. */
  @Test
  void withoutNewRequestsAnAnswerResumeAndSendingAgainGoOn() {
    var opened = openedRequest();
    newRequestsStopped();
    answer(opened, "NEEDS_HELP", UUID.randomUUID()).then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
    assertThat(noticesSent()).isEqualTo(1);
    resume(page().getString("answers[0].id")).then().statusCode(204);
    answer(opened, "CANNOT_SEND", UUID.randomUUID()).then().statusCode(200);
    var page = page();
    assertThat(page.getList("sending.missing")).isEmpty();
    sendAgain(page.getInt("sending.version")).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(stateOf(both.one())).isEqualTo("SENT");
  }

  // IN_THE_MIDDLE

  /** What somebody does at the moment of the suspension. */
  private enum Doing {
    PRESS_SEND(true, "SELECT count(*) FROM transfers.request WHERE sending_at IS NOT NULL"),
    UNDO(true, "SELECT count(*) FROM core.history WHERE type = 'SENDING_UNDONE'"),
    LEAVES(true, "SELECT count(*) FROM transfers.request WHERE status = 'SENT'"),
    SIGN(false, "SELECT count(*) FROM transfers.request WHERE status = 'READY_TO_SEND'"),
    WITHDRAW(true, "SELECT count(*) FROM transfers.request WHERE closed_reason = 'WITHDRAWN'"),
    TIME_IS_OVER(true, "SELECT count(*) FROM transfers.request WHERE closed_reason = 'NOT_SIGNED'"),
    SHOW_CODE(true, "SELECT count(*) FROM core.history WHERE type = 'SIGNING_CODE_SHOWN'"),
    INVITE(false, "SELECT count(*) FROM core.history WHERE type = 'INVITATION_SENT'"),
    DOWNLOAD(true, "SELECT count(*) FROM core.history WHERE type = 'SIGNED_FORM_COPY_SAVED'"),
    ASK_FOR_HELP(true, "SELECT count(*) FROM transfers.request_answer"),
    REFUSE(true, "SELECT count(*) FROM transfers.request_answer"),
    RESUME(true, "SELECT count(*) FROM transfers.request WHERE status = 'OPENED'"),
    SEND_AGAIN(true, "SELECT count(*) FROM transfers.request WHERE sending_at IS NOT NULL"),
    LEAVES_AGAIN(true, "SELECT count(*) FROM transfers.request WHERE status = 'SENT'");

    /** Whether it holds the practice only once. Otherwise the suspension can come between. */
    private final boolean isInOneStep;

    /** 1 when it happened. */
    private final String effect;

    Doing(boolean isInOneStep, String effect) {
      this.isInOneStep = isInOneStep;
      this.effect = effect;
    }
  }

  private Callable<Object> prepared(Doing what) throws Exception {
    var practice = both.one();
    var request = path(practice, "requests/" + requestOf(practice));
    return switch (what) {
      case PRESS_SEND -> {
        sign(practice);
        yield () -> pressSend().statusCode();
      }
      case UNDO, LEAVES -> {
        sign(practice);
        pressSend().then().statusCode(204);
        if (what == Doing.UNDO) {
          yield () ->
              postIn(session, request + "/undo", Map.of("pressedBy", staff.email(), "version", 1))
                  .statusCode();
        }
        clock.forward(Duration.ofSeconds(10));
        yield () -> {
          sendings.runDue();
          return 204;
        };
      }
      case SIGN -> {
        var visitor = practices.openForm(practice);
        var says =
            Sites.on(VISITOR_HOST)
                .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
                .get("/api/visitor/forms/" + practice.openForm())
                .jsonPath();
        yield () ->
            Sites.on(VISITOR_HOST)
                .header("Origin", VISITOR_ORIGIN)
                .header("Cookie", SignInHelper.VISITOR + "=" + visitor)
                .contentType("application/json")
                .body(
                    Map.of(
                        "fingerprint",
                        says.getString("says.fingerprint"),
                        "confirmed",
                        true,
                        "method",
                        "DRAWN",
                        "strokes",
                        List.of(List.of(100, 200, 400, 100, 700, 300))))
                .post("/api/visitor/forms/" + practice.openForm() + "/sign")
                .statusCode();
      }
      case WITHDRAW ->
          () ->
              postIn(
                      session,
                      request + "/withdraw",
                      Map.of(
                          "status",
                          "WAITING_FOR_SIGNATURE",
                          "since",
                          helper.sinceOf(requestOf(practice)),
                          "telling",
                          "NOBODY",
                          "pressedBy",
                          staff.email()))
                  .statusCode();
      case TIME_IS_OVER -> {
        clock.forward(Duration.ofDays(14));
        superAdmin = signedInNow();
        yield () -> {
          deadlines.run(
              PracticeScope.of(practice.id()), clock.instant().plus(Duration.ofMinutes(1)));
          return 204;
        };
      }
      case SHOW_CODE ->
          () ->
              postIn(
                      session,
                      path(practice, "signing-packs/" + practice.signingPack() + "/form/code"),
                      Map.of("typedBy", staff.email(), "device", "TABLET"))
                  .statusCode();
      case INVITE -> {
        var admin = practices.sessionOf(practice, "PRACTICE_ADMIN", null);
        yield () ->
            postIn(
                    admin,
                    path(practice, "team/invitations"),
                    Map.of(
                        "form",
                        UUID.randomUUID(),
                        "name",
                        remember("Lee Beside"),
                        "email",
                        remember("lee.beside@clinic.example"),
                        "role",
                        "STAFF"))
                .statusCode();
      }
      case DOWNLOAD -> {
        // Only what was really signed can be downloaded.
        assertThat(prepared(Doing.SIGN).call()).isEqualTo(204);
        send();
        emails.sendDue();
        var opened = opened(tokenInTheEmail());
        yield () -> opened.post("/signed-form", null).statusCode();
      }
      case ASK_FOR_HELP, REFUSE -> {
        var opened = openedRequest();
        yield () ->
            answer(opened, what == Doing.REFUSE ? "CANNOT_SEND" : "NEEDS_HELP", UUID.randomUUID())
                .statusCode();
      }
      case RESUME -> {
        answer(openedRequest(), "NEEDS_HELP", UUID.randomUUID()).then().statusCode(200);
        var shown = page().getString("answers[0].id");
        yield () -> resume(shown).statusCode();
      }
      case SEND_AGAIN, LEAVES_AGAIN -> {
        answer(openedRequest(), "CANNOT_SEND", UUID.randomUUID()).then().statusCode(200);
        var version = page().getInt("sending.version");
        if (what == Doing.SEND_AGAIN) {
          yield () -> sendAgain(version).statusCode();
        }
        sendAgain(version).then().statusCode(204);
        clock.forward(Duration.ofSeconds(10));
        yield () -> {
          sendings.runDue();
          return 204;
        };
      }
    };
  }

  private void assertWhatHappens(Doing what, boolean suspensionFirst) throws Exception {
    var work = prepared(what);
    Callable<Object> suspends = () -> suspend().statusCode();
    var held = "SELECT 1 FROM core.practice FOR UPDATE";
    var answers =
        suspensionFirst
            ? helper.whileLocked(held, suspends, work)
            : helper.whileLocked(held, work, suspends);
    assertThat(answers.get(suspensionFirst ? 0 : 1).get()).isEqualTo(200);
    var status = (int) answers.get(suspensionFirst ? 1 : 0).get();
    var happened = one(what.effect).equals("1");
    if (!List.of(Doing.LEAVES, Doing.LEAVES_AGAIN, Doing.TIME_IS_OVER).contains(what)) {
      // As a whole or not at all, and the answer says which. Without it, the session is over.
      assertThat(status).isIn(happened ? List.of(200, 204) : List.of(401, 403));
    }
    if (suspensionFirst || what.isInOneStep) {
      assertThat(happened).isEqualTo(!suspensionFirst);
    }
    assertThat(
            one(
                "SELECT count(*) FROM core.access_grant WHERE purpose <> 'UPLOAD' AND ended_at IS NULL"
                    + " AND practice_id = '%s'".formatted(both.one().id())))
        .isEqualTo("0");
  }

  /** The suspension holds the practice first, so the other one finds it suspended. */
  @ParameterizedTest
  @EnumSource(Doing.class)
  void whatComesAfterTheSuspensionDoesNotHappen(Doing what) throws Exception {
    assertWhatHappens(what, true);
  }

  /** The other one was first, so it happens, and then everything stops. */
  @ParameterizedTest
  @EnumSource(Doing.class)
  void whatCameBeforeTheSuspensionHappens(Doing what) throws Exception {
    assertWhatHappens(what, false);
  }

  /** What was done a moment before counts, and is still there when the practice goes on. */
  @ParameterizedTest
  @EnumSource(
      value = Doing.class,
      names = {"SIGN", "INVITE"})
  void whatWasDoneBeforeTheSuspensionStays(Doing what) throws Exception {
    assertThat((int) prepared(what).call()).isIn(200, 204);
    assertThat(one(what.effect)).isEqualTo("1");
    var result =
        what == Doing.SIGN
            ? "SELECT count(*) FROM transfers.signed_form"
            : "SELECT count(*) FROM core.invitation WHERE email = 'lee.beside@clinic.example'";
    suspended();
    assertThat(one(what.effect) + one(result)).isEqualTo("11");
    clock.forward(Duration.ofHours(1));
    end();
    assertThat(one(what.effect) + one(result)).isEqualTo("11");
  }

  /** The signature is stored in Amazon S3 without holding anything, and that can take long. */
  @Test
  void aFormThatIsBeingStoredGetsNoSignature() throws Exception {
    var signs = prepared(Doing.SIGN);
    var folder = new LocalFileStore(StoredFiles.FOLDER, Clock.systemUTC());
    var suspensions = new ArrayList<Integer>();
    QuarkusMock.installMockForType(
        new FileStore() {
          @Override
          public void add(Place place, UUID name, byte[] content) {
            folder.add(place, name, content);
            suspensions.add(suspend().statusCode());
          }

          @Override
          public Optional<byte[]> read(Place place, UUID name, int most) {
            return folder.read(place, name, most);
          }

          @Override
          public void lock(Place place, UUID name) {
            folder.lock(place, name);
          }

          @Override
          public void remove(Place place, UUID name) {
            folder.remove(place, name);
          }
        },
        FileStore.class);
    assertThat((int) signs.call()).isIn(401, 403);
    assertThat(suspensions).containsExactly(200);
    assertThat(stateOf(both.one())).isEqualTo("WAITING_FOR_SIGNATURE");
    assertThat(one("SELECT count(*) FROM transfers.signed_form")).isEqualTo("0");
    end();
    assertThat(stateOf(both.one())).isEqualTo("WAITING_FOR_SIGNATURE");
  }

  // Load

  /**
   * 5,000 sent Requests, each with a link that is open and a code on its way, and 200 forms with a
   * code for a tablet, which end one by one. Nothing here measures the time, because that says how
   * busy the computer is.
   */
  @Test
  void aBigPracticeIsSuspendedInOnePress() {
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
          needs_approval)
        SELECT gen_random_uuid(), 'Invented Big', 'Dubbo', 'NSW', '04' || lpad(n::text, 8, '0'),
          'https://listing.example/big', false FROM generate_series(1, 5000) n;
        INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,
          status_since, created_at, sent_to, sent_mark)
        SELECT gen_random_uuid(), r.practice_id, r.pack_id, (SELECT e.id
            FROM transfers.directory_entry e WHERE e.phone = '04' || lpad(n::text, 8, '0')),
          'QQQ-' || substr(a, n / 625 + 1, 1) || substr(a, n / 25 %% 25 + 1, 1)
            || substr(a, n %% 25 + 1, 1),
          'SENT', r.status_since, r.created_at, 'a@old.example', gen_random_uuid()
        FROM transfers.request r, generate_series(1, 5000) n, (VALUES ('%1$s')) letters (a)
        WHERE r.practice_id = '%2$s';
        INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, key_version,
          made_by, made_at, expires_at, basis)
        SELECT r.id, r.practice_id, 'UPLOAD', r.id, sha256(r.id::text::bytea), 1, '%3$s', '%4$s',
          '%4$s'::timestamptz + interval '60 days', r.sent_mark
        FROM transfers.request r WHERE r.status = 'SENT';
        INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, made_by,
          made_at, expires_at)
        SELECT gen_random_uuid(), '%2$s', 'SIGN_ON_TABLET', gen_random_uuid(),
          sha256(n::text::bytea), '%3$s', '%4$s', '%4$s'::timestamptz + interval '10 minutes'
        FROM generate_series(1, 200) n;
        INSERT INTO core.link_visit (id, practice_id, grant_id, token_hash, basis, started_at, ends_at)
        SELECT r.id, r.practice_id, r.id, sha256(r.id::text::bytea), r.id, '%4$s',
          '%4$s'::timestamptz + interval '1 hour'
        FROM transfers.request r WHERE r.status = 'SENT';
        INSERT INTO core.access_code (id, practice_id, purpose, grant_id, code_hash, key_version,
          made_at, expires_at)
        SELECT r.id, r.practice_id, 'OPEN_LINK', r.id, sha256('invented'), 1, '%4$s',
          '%4$s'::timestamptz + interval '20 minutes'
        FROM transfers.request r WHERE r.status = 'SENT';
        SET session_replication_role = DEFAULT\
        """
            .formatted(
                "23456789CDFGHJKMNPQRTVWXY",
                both.one().id(),
                both.one().practiceAdmin(),
                clock.instant()));
    // A real database does this by itself within about a minute.
    helper.asAdministrator(
        "ANALYZE transfers.directory_entry, transfers.request, core.access_grant,"
            + " core.link_visit, core.access_code");
    // The forms that the two practices had open anyway aren't counted.
    var live =
        "SELECT count(*) FROM core.access_grant WHERE purpose = 'SIGN_ON_TABLET'"
            + " AND ended_at IS NULL AND subject_id NOT IN (SELECT id FROM transfers.signing_pack)";
    assertThat(one(live)).isEqualTo("200");
    suspend().then().statusCode(200).body("openRequests", equalTo(5001));
    assertThat(one(live)).isEqualTo("0");
    assertThat(one(live.replace("ended_at IS NULL", "end_reason = 'ACCESS_ENDED'")))
        .isEqualTo("200");
    clock.forward(TEN_DAYS);
    end();
    assertThat(list("OPEN").getList("requests")).hasSize(50);
    cleanUp();
    assertThat(
            one(
                "SELECT (SELECT count(*) FROM core.link_visit) || ' '"
                    + " || (SELECT count(*) FROM core.access_code WHERE purpose = 'OPEN_LINK'"
                    + " AND ended_at IS NULL)"))
        .isEqualTo("0 0");
  }
}
