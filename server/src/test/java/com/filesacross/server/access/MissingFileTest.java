package com.filesacross.server.access;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.ReceivedFiles.CLINIC;
import static com.filesacross.server.testing.ReceivedFiles.INBOX;
import static com.filesacross.server.testing.ReceivedFiles.SYDNEY;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestSender.files;
import static com.filesacross.server.testing.TestSender.leaveOut;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.IncomingFiles.NewUpload;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.gate.Action;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.ReceivedFiles;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestRecords;
import com.filesacross.server.testing.TestRecords.Crash;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.AnswerKind;
import com.filesacross.transfers.requests.AnswerResult;
import com.filesacross.transfers.requests.ChangeWork;
import com.filesacross.transfers.requests.ChosenDayResult;
import com.filesacross.transfers.requests.Deliveries;
import com.filesacross.transfers.requests.DeliveryWork;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.ReleaseWork;
import com.filesacross.transfers.requests.ReminderDates;
import com.filesacross.transfers.requests.RequestAnswers;
import com.filesacross.transfers.requests.RequestLinks;
import com.filesacross.transfers.requests.SentCopy;
import com.filesacross.transfers.requests.SentRequests;
import com.filesacross.transfers.requests.SentScan;
import com.filesacross.transfers.requests.UnconfirmedRecords;
import com.filesacross.transfers.requests.UploadResult;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A Record arrived and a file was left out of it. For some days, its Upload Link is only for adding
 * that, and nothing else can be done with it (Story 4.13, FR-22, AD-17).
 */
@ServerTest
class MissingFileTest {

  /** Left out. */
  private static final String MISSING = remember("Zoë invented locked.pdf");

  private static final String STATUS = "REQUEST_STATUS_CHANGED";

  private static final Duration SECOND = Duration.ofSeconds(1);

  /** After a release that somebody else was in the way of. */
  private static final Duration PAUSE = Duration.ofMinutes(1);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestSender sender;
  @Inject TestRecords records;
  @Inject TwoPractices practices;
  @Inject ReceivedFiles all;
  @Inject OpenedRequests requests;
  @Inject ReleaseWork releases;
  @Inject DeliveryWork deliveries;
  @Inject EmailWorker emails;
  @Inject RequestLinks links;
  @Inject UploadLinks uploadLinks;
  @Inject Transactions transactions;
  @Inject SentRequests sentRequests;
  @Inject ReminderDates reminders;
  @Inject RequestAnswers answers;
  @Inject ReferenceWork references;
  @Inject ChangeWork changes;
  @Inject LinkDeadlines deadlines;
  @Inject UnconfirmedRecords unconfirmed;
  @Inject TestUploads store;
  @Inject Deliveries service;

  private Opened opened;

  @BeforeEach
  void anOpenedRequest() {
    all.begin();
    opened = all.opened();
    clock.stopAt(ReceivedFiles.moment("2027-01-11T10:00:00"));
    come();
  }

  @AfterEach
  void nobodyAndNoFileIsNamed() {
    all.end();
  }

  // What the Old Practice does

  /** With a code, as after some days. Whoever works at the practice signs in again, too. */
  private void come() {
    emails.sendDue();
    opened.cookies().clear();
    requests.enter(opened);
    all.signInAgain();
  }

  /**
   * @param kind left out as the page does it for a missing file
   */
  private Response send(String kind, String... files) {
    return opened.post("/send", sending(kind, files));
  }

  private Map<String, Object> sending(String kind, String... files) {
    var body = new HashMap<String, Object>();
    body.put("press", UUID.randomUUID());
    body.put("files", List.of(files));
    body.put("confirmedFiles", TestSender.confirmed(opened));
    body.put("name", TestSender.NAME);
    if (kind != null) {
      body.put("kind", kind);
    }
    return body;
  }

  private void refuse(String file, RefusedWhy why) {
    sender.check(file, new Answer.Refused(why, null));
    leaveOut(opened, file).then().statusCode(200);
  }

  /** The Record arrives, and one of its two files was left out. Gives the one that arrived. */
  private String incomplete() {
    var file = sender.upload(opened, "0 " + ReceivedFiles.NAME);
    var missing = sender.upload(opened, MISSING);
    send("SUMMARY", file, missing).then().statusCode(200);
    sender.check(file, Compared.MATCHED);
    refuse(missing, RefusedWhy.PASSWORD);
    releases.runDue();
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(grant("adding_from IS NOT NULL, ended_at IS NULL")).isEqualTo("t t");
    return file;
  }

  /** What was missing is sent, and is being checked. */
  private String added() {
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    send(null, file).then().statusCode(200);
    return file;
  }

  /** The same after nothing was accepted. The last one can only be left out beside another file. */
  private String addedInsteadOf(String refused) {
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    leaveOut(opened, refused).then().statusCode(200);
    send(null, file).then().statusCode(200);
    return file;
  }

  private void arrives(String file) {
    sender.check(file, Compared.MATCHED);
    releases.runDue();
  }

  private String shownState() {
    var answer = opened.reopen();
    answer.then().statusCode(200);
    return answer.jsonPath().getString("state");
  }

  // What is stored

  private String grant(String columns) {
    return all.one(
        "SELECT concat_ws(' ', %s) FROM core.access_grant WHERE id = '%s'"
            .formatted(columns, opened.link()));
  }

  private Instant until() {
    return Instant.parse(
        grant("to_char(adding_until AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"')"));
  }

  private String request(String columns) {
    return all.one(
        "SELECT concat_ws(' ', %s) FROM transfers.request WHERE id = '%s'"
            .formatted(columns, opened.request()));
  }

  private String rounds() {
    return all.count(
        "transfers.delivery WHERE released_at IS NOT NULL AND request_id = '%s'"
            .formatted(opened.request()));
  }

  /** The link is dead, the names are gone, and nothing is left of what didn't arrive. */
  private void assertClosed(String arrived) {
    assertThat(grant("ended_at IS NOT NULL")).isEqualTo("t");
    assertThat(all.count("core.refused_file")).isEqualTo("0");
    // Only why something came back stays, or that something was sent and never arrived, for Staff.
    assertThat(
            all.count(
                "transfers.delivery WHERE released_at IS NULL AND state = 'DRAFT'"
                    + " AND returned_why IS NULL"))
        .isEqualTo("0");
    assertThat(
            all.count(
                "core.incoming_file WHERE name IS NOT NULL AND id <> '%s'".formatted(arrived)))
        .isEqualTo("0");
    assertThat(all.stateOf(arrived)).isEqualTo("PASSED");
    opened.post("/files", null).then().statusCode(401);
  }

  /** Those that still wait. Once one has left, its words are gone here. */
  private List<String> receipts() {
    return helper.asAdministrator(
        "SELECT body FROM core.email WHERE template LIKE 'SENDING_RECEIPT%' AND body IS NOT NULL");
  }

  private String receiptsEver() {
    return all.count("core.email WHERE template LIKE 'SENDING_RECEIPT%'");
  }

  private static final String PRACTICE_ROW =
      "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE";

  private String practiceRow() {
    return PRACTICE_ROW.formatted(all.practice().id());
  }

  /** What the Old Practice got by email since this was cleared. */
  private List<String> lettersToOldPractice() {
    emails.sendDue();
    return SentEmails.all().stream()
        .filter(email -> email.to().equals(all.address()))
        .map(email -> email.subject() + "\n" + email.text())
        .toList();
  }

  /** Of this Request, in what the Map gets. */
  private String row(String field) {
    return "requests.find { it.id == '%s' }.%s".formatted(opened.request(), field);
  }

  private void onlyTheDeadlines() {
    deadlines.run(
        PracticeScope.of(all.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
  }

  // ADD, COMPLETE_NOW, LEFT_OUT_AGAIN, ALL_REFUSED

  @Test
  void theLinkStaysOpenForSevenDaysAndOnlyForWhatIsMissing() {
    incomplete();
    assertThat(until()).isEqualTo(ReceivedFiles.moment("2027-01-18T23:59:00"));
    assertThat(shownState()).isEqualTo("FOR_MISSING_FILE");
    var page = files(opened);
    assertThat(page.getBoolean("open")).isTrue();
    assertThat(page.getList("files")).isEmpty();
    assertThat(page.getString("adding.until")).isEqualTo("2027-01-18");
    assertThat(page.getList("adding.sent.name")).containsExactly("0 " + ReceivedFiles.NAME);
    assertThat(page.getList("adding.missing.name")).containsExactly(MISSING);
    assertThat(page.getList("adding.missing.why")).containsExactly("PASSWORD");
    assertThat(page.getString("adding.patientName")).isEqualTo(OpenedRequests.PATIENT);
    assertThat(page.getString("adding.previousName")).isEqualTo(OpenedRequests.PREVIOUS_NAME);
    assertThat(page.getString("adding.patientBirthDate")).isEqualTo("1961-04-23");
    assertThat(receipts())
        .singleElement()
        .asString()
        .contains(
            "At least one file was left out. ",
            "You can still add it until the end of 18 January 2027. Open the link in the email that asked for these records.",
            "Can't find that email? Go to secure.filesacross.com and type 7KQ-4TX.",
            "Nothing else to add? Then you don't need to do anything.")
        .doesNotContain("http", opened.token(), "UNTIL");
  }

  @Test
  void whatIsAddedArrivesAndEndsTheLink() {
    var first = incomplete();
    var since = request("status_since");
    var end = all.endOf(first);
    clock.forward(Duration.ofDays(2));
    come();
    var later = added();
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(files(opened).getString("sent.at")).isNotNull();
    var mark = all.onMap().getString("now.mark");
    var page = all.page();
    assertThat(page.getString("adding.until")).isEqualTo("2027-01-18");
    assertThat(page.getInt("adding.files")).isEqualTo(1);
    assertThat(page.getString("adding.sentAt")).isNotNull();
    emails.sendDue();
    SentEmails.clear();
    arrives(later);
    emails.sendDue();
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(INBOX))
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).isEqualTo("Files for 7KQ-4TX have arrived");
          assertThat(email.text()).doesNotContain("missing", "complete");
        });
    assertThat(all.stateOf(later)).isEqualTo("PASSED");
    assertClosed2(first, later);
    assertThat(request("status_since")).isEqualTo(since);
    assertThat(all.onMap().getString("now.mark")).isNotEqualTo(mark);
    assertThat(all.history(STATUS)).filteredOn(line -> line.contains("RECEIVED")).hasSize(1);
    assertThat(all.history("FILES_RECEIVED")).hasSize(2);
    // Each time has its own 30 days.
    assertThat(all.endOf(first)).isEqualTo(end);
    assertThat(all.endOf(later)).isAfter(end.plus(Duration.ofDays(1)));
    // The kind is the one from before, which nobody was asked again.
    assertThat(helper.asAdministrator("SELECT DISTINCT kind FROM transfers.delivery"))
        .containsExactly("SUMMARY");
    page = all.page();
    assertThat(page.getList("rounds.round", Integer.class)).containsExactly(2, 1);
    assertThat(page.getList("received.leftOut")).isEmpty();
    assertThat(page.getMap("adding")).isNull();
    assertThat(receiptsEver()).isEqualTo("2");
    assertThat(SentEmails.all())
        .filteredOn(email -> email.to().equals(all.address()))
        .singleElement()
        .satisfies(email -> {
          assertThat(email.subject()).isEqualTo("Receipt for " + CLINIC.reference());
          assertThat(email.text()).doesNotContain("left out", "still add");
        });
  }

  private void assertClosed2(String first, String later) {
    assertThat(grant("ended_at IS NOT NULL")).isEqualTo("t");
    assertThat(all.count("core.refused_file")).isEqualTo("0");
    assertThat(all.stateOf(first)).isEqualTo("PASSED");
    assertThat(all.stateOf(later)).isEqualTo("PASSED");
    opened.post("/files", null).then().statusCode(401);
    // This browser had it open, so it hears that it arrived.
    var news = opened.post("/released", null).jsonPath();
    assertThat(news.getBoolean("released")).isTrue();
    assertThat(news.getList("files", String.class)).containsExactly(later);
    assertThat(news.getString("ending")).isEqualTo("COMPLETE");
    assertThat(news.getList("leftOut")).isEmpty();
  }

  @Test
  void whenSomethingIsLeftOutAgainTheDayStays() {
    incomplete();
    var until = until();
    clock.forward(Duration.ofDays(1));
    come();
    var second = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    var bad = sender.upload(opened, "2 " + MISSING);
    send(null, second, bad).then().statusCode(200);
    sender.check(second, Compared.MATCHED);
    refuse(bad, RefusedWhy.DAMAGED);
    releases.runDue();
    assertThat(rounds()).isEqualTo("2");
    assertThat(until()).isEqualTo(until);
    assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    var page = files(opened);
    assertThat(page.getList("adding.sent.name"))
        .containsExactly("0 " + ReceivedFiles.NAME, "1 " + ReceivedFiles.NAME);
    assertThat(page.getList("adding.missing.why")).containsExactly("PASSWORD", "DAMAGED");
    assertThat(receiptsEver()).isEqualTo("2");
    assertThat(receipts()).singleElement().asString().contains("the end of 18 January 2027");
    assertThat(all.page().getList("received.leftOut.why")).containsExactly("DAMAGED");
    arrives(added());
    assertThat(rounds()).isEqualTo("3");
    assertThat(grant("ended_at IS NOT NULL")).isEqualTo("t");
    // Two were missing and one came, so nobody knows.
    var news = opened.post("/released", null).jsonPath();
    assertThat(news.getString("ending")).isEqualTo("ADDED");
    assertThat(news.getList("leftOut")).isEmpty();
  }

  @Test
  void whenAllOfItIsRefusedItCanBeSentAgain() {
    var first = incomplete();
    var bad = added();
    sender.check(bad, new Answer.Refused(RefusedWhy.DAMAGED, null));
    assertThat(files(opened).getMap("sent")).isNotNull();
    assertThat(all.page().getInt("adding.files")).isEqualTo(1);
    opened.post("/files/take-back", null).then().statusCode(200);
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(files(opened).getMap("sent")).isNull();
    assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    arrives(addedInsteadOf(bad));
    assertThat(rounds()).isEqualTo("2");
    assertThat(all.stateOf(first)).isEqualTo("PASSED");
  }

  private static final String BEFORE =
      "This is only about files that you added later. The files that we received before aren't affected.";

  @Test
  void withoutAnAnswerWhatWasAddedIsDeletedAndTheLinkWorks() {
    incomplete();
    var file = added();
    sender.check(file, Compared.NOT_FOUND);
    deliveries.runDue();
    emails.sendDue();
    SentEmails.clear();
    clock.forward(Duration.ofHours(73));
    deliveries.runDue();
    assertThat(all.stateOf(file)).isIn("", "REMOVING");
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    assertThat(lettersToOldPractice())
        .singleElement()
        .asString()
        .contains("please send your files again", BEFORE);
    all.signInAgain();
    var page = all.page();
    assertThat(page.getString("deleted.why")).isEqualTo("NO_ANSWER");
    assertThat(page.getString("deleted.told")).isEqualTo("EMAILED");
    assertThat(page.getString("adding.until")).isEqualTo("2027-01-18");
    assertThat(page.getString("adding.sentAt")).isNull();
    come();
    assertThat(files(opened).getString("returned")).isEqualTo("NO_ANSWER");
    arrives(added());
    assertThat(rounds()).isEqualTo("2");
    assertThat(all.page().getMap("deleted")).isNull();
  }

  /** ALL_REFUSED, LATE_CHECK: by the job that looks at checks, and by no other one. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whenNothingWasAcceptedItIsSaidAndOnlyTheTimeEndsTheLink(boolean isInTime) {
    var first = incomplete();
    clock.stopAt(until().minus(Duration.ofMinutes(5)));
    come();
    var file = added();
    if (!isInTime) {
      clock.stopAt(until().plusSeconds(1));
    }
    emails.sendDue();
    SentEmails.clear();
    sender.check(file, new Answer.Refused(RefusedWhy.DAMAGED, null));
    deliveries.runDue();
    if (isInTime) {
      assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    } else {
      assertClosed(first);
    }
    assertThat(lettersToOldPractice())
        .singleElement()
        .asString()
        .contains(
            isInTime
                ? List.of("we couldn't accept your files")
                : List.of("your files didn't reach us", BEFORE));
    all.signInAgain();
    var page = all.page();
    assertThat(page.getString("status")).isEqualTo("RECEIVED");
    assertThat(page.getList("notAccepted.reasons.why")).containsExactly("DAMAGED");
    assertThat(page.getString("notAccepted.told")).isEqualTo("EMAILED");
    assertThat(page.getString("adding.until")).isEqualTo(isInTime ? "2027-01-18" : null);
    all.work();
    assertThat(lettersToOldPractice()).hasSize(1);
    if (isInTime) {
      arrives(addedInsteadOf(file));
      assertThat(rounds()).isEqualTo("2");
    }
  }

  /** As before Received: what Staff do about a file that is about somebody else. */
  @ParameterizedTest
  @CsvSource({"OTHER_PERSON, FILE_OF_ANOTHER", "SEVERAL_PEOPLE, FILE_OF_SEVERAL"})
  void aFileAboutAnotherPatientGivesStaffTheSameTask(RefusedWhy why, String task) {
    incomplete();
    var other = added();
    assertThat(all.page().getList("perhapsWrong")).isEmpty();
    sender.check(other, new Answer.Refused(why, null));
    for (var time = 0; time < 2; time++) {
      var page = all.page();
      assertThat(page.getList("perhapsWrong.why")).containsExactly(why.name());
      assertThat(page.getList("waiting.reasons.reason")).contains(task);
      assertThat(page.getBoolean("waiting.needsAction")).isTrue();
      // The list and the Map say the same as the page.
      assertThat(all.onMap().getBoolean(row("needsAction"))).isTrue();
      deliveries.runDue();
    }
  }

  /** Nothing of it changes the status, so the page beside the Map hears of it in another way. */
  @Test
  void theMapSaysWhenSomethingIsAddedComesBackAndArrives() {
    incomplete();
    var marks = new ArrayList<String>();
    Consumer<String> isNew =
        what -> {
          var mark = all.onMap().getString("now.mark");
          assertThat(marks).as(what).doesNotContain(mark);
          marks.add(mark);
        };
    isNew.accept("incomplete");
    assertThat(all.onMap().getInt(row("newestRound"))).isEqualTo(1);
    assertThat(all.onMap().getString(row("addedAt"))).isNull();
    clock.forward(SECOND);
    added();
    isNew.accept("sent");
    assertThat(all.onMap().getString(row("addedAt"))).isEqualTo(sentAt());
    clock.forward(SECOND);
    opened
        .post("/files/cancel", Map.of("sentAt", files(opened).getString("sent.at")))
        .then()
        .statusCode(200)
        .body("sent", nullValue());
    assertThat(all.onMap().getString("now.mark")).isEqualTo(marks.getFirst());
    assertThat(all.onMap().getString(row("addedAt"))).isNull();
    clock.forward(SECOND);
    var file = files(opened).getList("files.id", String.class).getFirst();
    send(null, file).then().statusCode(200);
    isNew.accept("sent again");
    arrives(file);
    isNew.accept("arrived");
    assertThat(all.onMap().getInt(row("newestRound"))).isEqualTo(2);
    assertThat(all.onMap().getString(row("addedAt"))).isNull();
  }

  /** SAME_VISIT: whoever has just sent the Record adds the missing file, without another code. */
  @Test
  void itCanBeAddedInTheSameVisit() {
    incomplete();
    var codes = all.count("core.access_code");
    arrives(added());
    assertThat(rounds()).isEqualTo("2");
    assertThat(all.count("core.access_code")).isEqualTo(codes);
  }

  // No more than one sending could hold

  @Test
  void allThatIsAddedTogetherHasTheLimitsOfOneSending() {
    helper.asAdministrator(
        "INSERT INTO core.setting (key, value) VALUES ('upload.files', 10)"
            + " ON CONFLICT (key) DO UPDATE SET value = 10");
    try {
      incomplete();
      // What came first doesn't count.
      assertThat(files(opened).getInt("limits.files")).isEqualTo(10);
      var size = files(opened).getLong("limits.size");
      addedWithout(7);
      var page = files(opened);
      assertThat(page.getInt("limits.files")).isEqualTo(3);
      assertThat(page.getLong("limits.size")).isLessThan(size);
      assertThat(page.getBoolean("adding.full")).isFalse();
      addedWithout(3);
      page = files(opened);
      assertThat(page.getInt("limits.files")).isZero();
      assertThat(page.getBoolean("adding.full")).isTrue();
      opened
          .post("/files/add", bodyFor(""))
          .then()
          .statusCode(422)
          .body("why", equalTo("TOO_MANY"));
      assertThat(files(opened).getList("files")).isEmpty();
      assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    } finally {
      helper.asAdministrator("DELETE FROM core.setting WHERE key = 'upload.files'");
    }
  }

  /** So many arrive, and one more was left out. */
  private void addedWithout(int count) {
    // It takes no place from the others once it is refused.
    var bad = sender.upload(opened, MISSING);
    sender.check(bad, new Answer.Refused(RefusedWhy.PASSWORD, null));
    var files = new ArrayList<String>();
    for (var at = 0; at < count; at++) {
      files.add(sender.upload(opened, at + " " + ReceivedFiles.NAME));
    }
    leaveOut(opened, bad).then().statusCode(200);
    send(null, files.toArray(String[]::new)).then().statusCode(200);
    files.forEach(file -> sender.check(file, Compared.MATCHED));
    releases.runDue();
    clock.forward(SECOND);
  }

  @ParameterizedTest
  @CsvSource({"19, false", "20, true"})
  void somethingArrivesTwentyTimesAtMost(int times, boolean isFull) {
    var first = incomplete();
    for (var time = 0; time < times; time++) {
      clock.forward(SECOND);
      all.laterRound(first, time + 2, false);
    }
    assertThat(files(opened).getBoolean("adding.full")).isEqualTo(isFull);
    opened.post("/files/add", bodyFor("")).then().statusCode(isFull ? 422 : 200);
  }

  // OTHER_ACTS, BEFORE_CODE

  /** Written by hand: what each call gives with this link, before and after the end of its time. */
  private static final Map<String, List<Integer>> CALLS =
      Map.ofEntries(
          Map.entry("GET ", List.of(200, 200)),
          Map.entry("POST /active", List.of(200, 200)),
          Map.entry("POST /request", List.of(401, 401)),
          Map.entry("POST /signed-form", List.of(401, 401)),
          Map.entry("POST /paper-form", List.of(401, 401)),
          Map.entry("POST /reminder", List.of(401, 401)),
          Map.entry("POST /answer", List.of(401, 401)),
          Map.entry("POST /files", List.of(200, 200)),
          Map.entry("POST /files/add", List.of(200, 401)),
          Map.entry("POST /files/{file}/continue", List.of(404, 401)),
          Map.entry("POST /files/{file}/part", List.of(404, 401)),
          Map.entry("POST /files/{file}/finish", List.of(404, 401)),
          Map.entry("POST /files/{file}/remove", List.of(404, 401)),
          Map.entry("POST /files/{file}/leave-out", List.of(404, 404)),
          // Nothing was sent that these two could stop, so they only give the list.
          Map.entry("POST /files/take-back", List.of(200, 401)),
          Map.entry("POST /files/cancel", List.of(200, 401)),
          Map.entry("POST /files/{file}/confirm", List.of(404, 404)),
          // What was sent keeps its "yes".
          Map.entry("POST /files/{file}/ask-again", List.of(404, 409)),
          Map.entry("POST /send", List.of(409, 401)));

  /**
   * With the ID of a file that arrived or was left out, which this browser had. It was there, so it
   * gets the list, and the check of what is stored says that nothing else happened.
   */
  private static final Map<String, List<Integer>> WITH_A_RELEASED_FILE =
      Map.of("POST /files/{file}/leave-out", List.of(200, 200));

  private static List<EndpointRegistry.Entry> calls() {
    return EndpointRegistry.ENTRIES.stream()
        .filter(entry -> entry.path().startsWith("/api/visitor/links/{link}"))
        .filter(entry -> entry.signIn() == SignIn.LINK_VISITOR)
        .toList();
  }

  private static String nameOf(EndpointRegistry.Entry entry) {
    return entry.method() + " " + entry.path().substring("/api/visitor/links/{link}".length());
  }

  /** What the page of any call needs, so that none is refused only for what is missing in it. */
  private static Map<String, Object> bodyFor(String name) {
    var body = new HashMap<String, Object>();
    body.put("press", UUID.randomUUID());
    body.put("kind", name.equals("POST /send") ? "FULL" : "NEEDS_HELP");
    body.put("name", "invented.pdf");
    body.put("size", 3);
    body.put("modified", 1);
    body.put("number", 1);
    body.put("checksum", "ab".repeat(32));
    body.put("parts", List.of());
    body.put("files", List.of(UUID.randomUUID()));
    body.put("confirmedFiles", List.of());
    body.put("theirs", true);
    body.put("sentAt", "2027-01-11T00:00:00Z");
    body.put("day", "15/1/2027");
    return body;
  }

  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void nothingButTheListAndAddingIsAnswered(boolean isInTime, boolean isOfAReleasedFile) {
    var first = incomplete();
    var missing = all.one("SELECT id FROM core.refused_file");
    if (!isInTime) {
      clock.stopAt(until().minusSeconds(60));
      come();
      added();
      clock.forward(Duration.ofMinutes(2));
    }
    var all = calls();
    assertThat(all)
        .extracting(MissingFileTest::nameOf)
        .containsExactlyInAnyOrderElementsOf(CALLS.keySet());
    var everything = released(first);
    var checked = new SoftAssertions();
    for (var entry : all) {
      var name = nameOf(entry);
      var expected =
          isOfAReleasedFile
              ? WITH_A_RELEASED_FILE.getOrDefault(name, CALLS.get(name))
              : CALLS.get(name);
      for (var file :
          isOfAReleasedFile ? List.of(first, missing) : List.of(UUID.randomUUID().toString())) {
        var what = name.substring(name.indexOf(' ') + 1).replace("{file}", file);
        var answer =
            opened.call(entry.method(), what, entry.method().equals("GET") ? null : bodyFor(name));
        checked
            .assertThat(answer.statusCode())
            .as(name + " " + answer.asString())
            .isEqualTo(expected.get(isInTime ? 0 : 1));
        checked
            .assertThat(answer.asString())
            .as(name)
            .doesNotContain(
                first, missing, CLINIC.entry().toString(), "@", "MATCHED", "storedName");
      }
    }
    checked.assertAll();
    // Neither does the news of a release, which belongs to a link that has ended.
    assertThat(opened.post("/released", null).jsonPath().getBoolean("released")).isFalse();
    assertThat(opened.post("/invitation", Map.of("answer", "YES", "wording", "FIRST")).statusCode())
        .isEqualTo(404);
    assertThat(released(first)).isEqualTo(everything);
  }

  private static final Set<Action> ALLOWED =
      EnumSet.of(
          Action.GO_ON_WITH_LINK,
          Action.SEE_UPLOADS,
          Action.UPLOAD_FILE,
          Action.REMOVE_UPLOAD,
          Action.LEAVE_OUT_UPLOAD,
          Action.CONFIRM_FILE,
          Action.TAKE_BACK_UPLOADS,
          Action.SEND_RECORDS);

  /** The token of this browser, as the server reads it. */
  private String visiting() {
    var cookies = new HashMap<String, Cookie>();
    opened
        .cookies()
        .forEach((name, value) -> cookies.put(name, new Cookie.Builder(name).value(value).build()));
    return new LinkCookies(cookies).visit(UUID.fromString(opened.link()));
  }

  /** The first question, which the filter asks before any endpoint. */
  @Test
  void theFilterAloneFindsNoVisitForAnythingElse() {
    var link = UUID.fromString(opened.link());
    var all =
        Stream.of(Action.values())
            .filter(action -> action.who() == Action.Who.CONFIRMED_LINK_HOLDER)
            .toList();
    assertThat(all).hasSizeGreaterThan(ALLOWED.size());
    assertThat(all).allMatch(action -> links.find(link, visiting(), action).isPresent());
    incomplete();
    assertThat(all)
        .filteredOn(action -> links.find(link, visiting(), action).isPresent())
        .containsExactlyInAnyOrderElementsOf(ALLOWED);
  }

  /** The second one, with what was found before the Record arrived. */
  @Test
  void theServicesAloneRefuseEverythingElse() {
    var link = UUID.fromString(opened.link());
    var visiting = visiting();
    var visit = links.find(link, visiting, Action.SEE_WHAT_WAS_SENT).orElseThrow();
    assertThat(sentRequests.see(visit, visiting)).isPresent();
    assertThat(sentRequests.copy(visit, visiting)).isInstanceOf(SentCopy.Made.class);
    // Nobody signed this one on paper.
    assertThat(sentRequests.scan(visit, visiting)).isInstanceOf(SentScan.Changed.class);
    assertThat(reminders.choose(visit, visiting, "15/1/2027"))
        .isInstanceOf(ChosenDayResult.Done.class);
    incomplete();
    var before = all.history("REQUEST_ANSWERED", "REMINDER_DAY_CHOSEN", STATUS);
    assertThat(sentRequests.see(visit, visiting)).isEmpty();
    assertThat(sentRequests.copy(visit, visiting)).isInstanceOf(SentCopy.NotOpen.class);
    assertThat(sentRequests.scan(visit, visiting)).isInstanceOf(SentScan.NotOpen.class);
    assertThat(reminders.choose(visit, visiting, "16/1/2027"))
        .isInstanceOf(ChosenDayResult.NotOpen.class);
    assertThat(
            answers.answer(visit, visiting, AnswerKind.NEEDS_HELP, "invented", UUID.randomUUID()))
        .isInstanceOf(AnswerResult.NotOpen.class);
    assertThat(all.history("REQUEST_ANSWERED", "REMINDER_DAY_CHOSEN", STATUS)).isEqualTo(before);
  }

  private String released(String file) {
    return all.one("SELECT f::text FROM core.incoming_file f WHERE id = '%s'".formatted(file))
        + all.one("SELECT d::text FROM transfers.delivery d WHERE round = 1")
        + helper.asAdministrator("SELECT n::text FROM core.refused_file n");
  }

  @Test
  void whoeverHasOnlyTheLinkHearsNothingOfIt() {
    incomplete();
    opened.cookies().clear();
    var answer = opened.reopen();
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getString("state")).isEqualTo("WORKS");
    assertThat(answer.asString()).doesNotContain("MISSING", "adding", MISSING, "Zoë", "2027-01-18");
    opened.post("/files", null).then().statusCode(401);
  }

  /** A browser that has never been here. */
  private static Response byReference(
      String what, Map<String, ?> body, Map<String, String> cookies) {
    return Sites.on(Sites.VISITOR_HOST)
        .header("Origin", Sites.VISITOR_ORIGIN)
        .cookies(cookies)
        .contentType("application/json")
        .body(body)
        .post("/api/visitor/references/" + what);
  }

  private static Response askByReference(Map<String, String> cookies) {
    return byReference(
        "ask", Map.of("reference", CLINIC.reference(), "press", UUID.randomUUID()), cookies);
  }

  private static Response enterByReference(String code, Map<String, String> cookies) {
    return byReference(
        "enter", Map.of("reference", CLINIC.reference(), "code", code, "remember", false), cookies);
  }

  /** The receipt says to type it. */
  @Test
  void theTypedReferenceSaysNothingBeforeTheCodeAndThenLeadsToThisLink() {
    // What somebody hears about a Reference that doesn't exist.
    var nobodys =
        byReference("ask", Map.of("reference", "WWW-222", "press", UUID.randomUUID()), Map.of());
    incomplete();
    emails.sendDue();
    SentEmails.clear();
    clock.forward(Duration.ofHours(1));
    var cookies = new HashMap<String, String>();
    var asked = askByReference(cookies);
    asked.then().statusCode(200);
    assertThat(asked.asString()).isEqualTo(nobodys.asString());
    cookies.putAll(asked.getCookies());
    references.runDue();
    emails.sendDue();
    var code = SentEmails.codeIn(SentEmails.all().getLast());
    assertThat(SentEmails.all().getLast().to()).isEqualTo(all.address());
    var wrong = enterByReference(code.startsWith("0") ? "100000" : "000000", cookies);
    wrong.then().statusCode(422);
    assertThat(wrong.asString())
        .doesNotContain("MISSING", "adding", "Zoë", "invented locked", opened.link(), "2027-01-18");
    var right = enterByReference(code, cookies);
    right.then().statusCode(200);
    assertThat(right.jsonPath().getString("link")).isEqualTo(opened.link());
    opened.cookies().clear();
    opened.cookies().putAll(right.getCookies());
    assertThat(files(opened).getList("adding.missing.name")).containsExactly(MISSING);
  }

  @Test
  void afterTheEndTheTypedReferenceLeadsToNothing() {
    incomplete();
    clock.stopAt(until().plusSeconds(1));
    emails.sendDue();
    SentEmails.clear();
    askByReference(Map.of()).then().statusCode(200);
    references.runDue();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  @Test
  void theKindIsOnlyLeftOutForAMissingFile() {
    var file = sender.upload(opened, "0 " + ReceivedFiles.NAME);
    send(null, file).then().statusCode(400);
    assertThat(all.status()).isEqualTo("OPENED");
  }

  // STAFF_CLOSE, UNWARNED, DRAFT_ONLY

  /** When that was sent which Staff are warned of. */
  private String sentAt() {
    return all.page().getString("adding.sentAt");
  }

  private Response rightPatient(String file, String endsAdditions) {
    var body = all.press(all.admin(), List.of(file));
    if (endsAdditions != null) {
      body.put("endsAdditions", endsAdditions);
    }
    return all.confirm(body);
  }

  private Response askForMore(String file, String endsAdditions) {
    var body = new HashMap<String, Object>();
    body.put("pressedBy", all.admin().email());
    body.put("press", UUID.randomUUID());
    body.put("status", "RECEIVED");
    body.put("since", helper.sinceOf(opened.request()));
    body.put("newest", all.deliveryOf(file));
    body.put("address", all.address());
    body.put("message", "The invented letters");
    if (endsAdditions != null) {
      body.put("endsAdditions", endsAdditions);
    }
    return postIn(all.session(), all.path(all.practice(), opened.request(), "more-files"), body);
  }

  private Response press(String what, String file, String endsAdditions) {
    return what.equals("RIGHT")
        ? rightPatient(file, endsAdditions)
        : askForMore(file, endsAdditions);
  }

  @ParameterizedTest
  @CsvSource({
    "RIGHT, CHECKING",
    "RIGHT, QUESTION",
    "RIGHT, CLEARED",
    "MORE, CHECKING",
    "MORE, QUESTION",
    "MORE, CLEARED"
  })
  void staffAreWarnedBeforeTheyDeleteWhatIsBeingChecked(String what, String state) {
    var first = incomplete();
    all.download(first).then().statusCode(200);
    var later = added();
    switch (state) {
      case "QUESTION" -> sender.check(later, Compared.NOT_FOUND);
      case "CLEARED" -> sender.check(later, Compared.MATCHED);
      default -> {}
    }
    var sentAt = sentAt();
    for (var unwarned :
        new String[] {
          null,
          Instant.parse(sentAt).minusMillis(1).toString(),
          Instant.parse(sentAt).plusMillis(1).toString()
        }) {
      var answer = press(what, first, unwarned);
      answer.then().statusCode(409);
      assertThat(answer.jsonPath().getString("code")).isEqualTo("additions-running");
      assertThat(all.status()).isEqualTo("RECEIVED");
      assertThat(grant("ended_at IS NULL")).isEqualTo("t");
      assertThat(all.stateOf(later)).isNotIn("", "REMOVING");
    }
    press(what, first, sentAt).then().statusCode(204);
    assertEndedBy(what, first, later);
  }

  /** Nobody is warned of what isn't sent. The page said before that nothing can be added then. */
  @ParameterizedTest
  @CsvSource({"RIGHT, true", "RIGHT, false", "MORE, true", "MORE, false"})
  void withoutAnythingSentItEndsAtOnce(String what, boolean hasDraft) {
    var first = incomplete();
    all.download(first).then().statusCode(200);
    var later = hasDraft ? sender.upload(opened, "1 " + ReceivedFiles.NAME) : null;
    press(what, first, null).then().statusCode(204);
    assertEndedBy(what, first, later);
  }

  private void assertEndedBy(String what, String first, String later) {
    assertThat(all.status()).isEqualTo(what.equals("RIGHT") ? "COMPLETE" : "SENT");
    assertThat(grant("ended_at IS NOT NULL")).isEqualTo("t");
    assertThat(all.count("core.refused_file")).isEqualTo("0");
    if (later != null) {
      assertThat(all.stateOf(later)).isIn("", "REMOVING");
      releases.runDue();
      assertThat(all.stateOf(later)).isIn("", "REMOVING");
    }
    assertThat(rounds()).isEqualTo("1");
    assertThat(all.stateOf(first)).isEqualTo(what.equals("RIGHT") ? "REMOVING" : "PASSED");
    opened.post("/files", null).then().statusCode(401);
    opened.post("/files/add", bodyFor("")).then().statusCode(401);
    all.remove();
    if (what.equals("RIGHT")) {
      all.assertNoCopyIsLeft();
    } else {
      assertThat(records.names()).hasSize(1);
      assertThat(store.countFiles()).isZero();
    }
  }

  @ParameterizedTest
  @CsvSource({"RIGHT, true", "RIGHT, false", "MORE, true", "MORE, false"})
  void sendingAndAPressAtTheSameMoment(String what, boolean isSentFirst) throws Exception {
    var first = incomplete();
    all.download(first).then().statusCode(200);
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    var confirmed = TestSender.confirmed(opened);
    var body =
        Map.of(
            "press",
            UUID.randomUUID(),
            "files",
            List.of(file),
            "confirmedFiles",
            confirmed,
            "name",
            TestSender.NAME);
    Callable<Response> send = () -> opened.post("/send", body);
    Callable<Response> press = () -> press(what, first, null);
    var both =
        helper.whileAllWait(
            "SELECT 1 FROM core.practice WHERE id = '%s' FOR UPDATE".formatted(all.practice().id()),
            isSentFirst ? List.of(send, press) : List.of(press, send),
            () -> {});
    var sent = both.get(isSentFirst ? 0 : 1).get();
    var pressed = both.get(isSentFirst ? 1 : 0).get();
    // "Right patient" stores its receipt between two transactions, so the sending comes between
    // them there, and the second one has to ask again. To ask for more files is one transaction.
    if (isSentFirst || what.equals("RIGHT")) {
      sent.then().statusCode(200);
      assertThat(pressed.statusCode()).isEqualTo(409);
      assertThat(pressed.jsonPath().getString("code")).isEqualTo("additions-running");
      arrives(file);
      assertThat(all.stateOf(file)).isEqualTo("PASSED");
      assertThat(all.status()).isEqualTo("RECEIVED");
    } else {
      pressed.then().statusCode(204);
      sent.then().statusCode(401);
      assertEndedBy(what, first, file);
    }
  }

  /** Staff press while the file is being copied, before the release or after it. */
  @ParameterizedTest
  @CsvSource({"RIGHT", "MORE"})
  void aPressWhileItIsCopiedIsWarnedAndThenCounts(String what) {
    var first = incomplete();
    all.download(first).then().statusCode(200);
    var file = added();
    sender.check(file, Compared.MATCHED);
    var sentAt = sentAt();
    var presses = new ArrayList<Integer>();
    // The second copy: the first one was of what arrived before.
    records.beforeCopy(
        2,
        () -> {
          presses.add(press(what, first, null).statusCode());
          presses.add(press(what, first, sentAt).statusCode());
        });
    releases.runDue();
    assertThat(presses).containsExactly(409, 204);
    clock.forward(PAUSE);
    releases.runDue();
    assertEndedBy(what, first, file);
  }

  /** The page still warned about what has arrived since. That isn't what somebody confirmed. */
  @ParameterizedTest
  @ValueSource(strings = {"RIGHT", "MORE"})
  void afterTheReleaseAPressIsAboutOtherFiles(String what) {
    var first = incomplete();
    all.download(first).then().statusCode(200);
    var file = added();
    var sentAt = sentAt();
    arrives(file);
    var pressed = press(what, first, sentAt);
    pressed.then().statusCode(409);
    assertThat(pressed.jsonPath().getString("code")).isEqualTo("files-changed");
    assertThat(all.stateOf(file)).isEqualTo("PASSED");
    assertThat(all.stateOf(first)).isEqualTo("PASSED");
    assertThat(all.status()).isEqualTo("RECEIVED");
  }

  // AFTER, LATE_CHECK, LATE_DRAFT

  @Test
  void oneSecondBeforeTheEndItCanBeSentAndThenItCannot() {
    var first = incomplete();
    clock.stopAt(until().minus(Duration.ofMinutes(5)));
    come();
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    clock.stopAt(until().minus(SECOND));
    assertThat(files(opened).getBoolean("open")).isTrue();
    var sending = sending(null, file);
    clock.stopAt(until());
    opened.post("/send", sending).then().statusCode(401);
    opened.post("/files", null).then().statusCode(401);
    assertThat(shownState()).isEqualTo("EXPIRED");
    assertThat(all.page().getMap("adding")).isNull();
    // The clock ended it, and the names go with the next hour.
    assertThat(all.count("core.refused_file")).isNotEqualTo("0");
    all.work();
    assertClosed(first);
    assertThat(all.stateOf(file)).isIn("", "REMOVING");
    assertThat(all.status()).isEqualTo("RECEIVED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"PASSED", "QUESTION", "LEFT_OUT", "NOT_THEIRS"})
  void whatWasSentInTimeIsFinishedAfterwards(String how) {
    var first = incomplete();
    clock.stopAt(until().minus(Duration.ofMinutes(5)));
    come();
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    var other = sender.upload(opened, "2 " + ReceivedFiles.NAME);
    clock.stopAt(until().minus(SECOND));
    send(null, file, other).then().statusCode(200);
    clock.stopAt(until().plusSeconds(1));
    all.work();
    assertThat(shownState()).isEqualTo("FOR_MISSING_FILE");
    assertThat(files(opened).getBoolean("timeOver")).isTrue();
    var page = all.page();
    assertThat(page.getString("adding.until")).isNull();
    assertThat(page.getInt("adding.files")).isEqualTo(2);
    sender.check(file, Compared.MATCHED);
    switch (how) {
      case "QUESTION" -> {
        sender.check(other, Compared.NOT_FOUND);
        opened
            .post("/files/" + other + "/confirm", Map.of("theirs", true, "name", TestSender.NAME))
            .then()
            .statusCode(200);
      }
      case "LEFT_OUT" -> refuse(other, RefusedWhy.DAMAGED);
      case "NOT_THEIRS" -> {
        sender.check(other, Compared.NOT_FOUND);
        opened.post("/files/" + other + "/confirm", Map.of("theirs", false)).then().statusCode(200);
        leaveOut(opened, other).then().statusCode(200);
      }
      default -> sender.check(other, Compared.MATCHED);
    }
    releases.runDue();
    assertThat(all.stateOf(file)).isEqualTo("PASSED");
    assertThat(rounds()).isEqualTo("2");
    assertThat(grant("ended_at IS NOT NULL")).isEqualTo("t");
    assertThat(all.count("core.refused_file")).isEqualTo("0");
    assertThat(all.stateOf(first)).isEqualTo("PASSED");
    if (how.equals("LEFT_OUT")) {
      // It can't be added any more, so the receipt doesn't say so.
      assertThat(receipts().getLast())
          .contains("left out", "You don't need to do anything.")
          .doesNotContain("still add", "UNTIL", "Go to", "Nothing else", "\n\n\n");
    }
    var news = opened.post("/released", null).jsonPath();
    assertThat(news.getString("ending"))
        .isEqualTo(how.equals("LEFT_OUT") ? "INCOMPLETE" : "COMPLETE");
    assertThat(news.getList("leftOut"))
        .isEqualTo(how.equals("LEFT_OUT") ? List.of("PASSWORD", "DAMAGED") : List.of());
  }

  /** The last answer ends the link, and says nothing more about the files or the Patient. */
  @Test
  void theLastNoAfterTheTimeShowsNothingMore() {
    var first = incomplete();
    clock.stopAt(until().minus(Duration.ofMinutes(5)));
    come();
    var file = added();
    sender.check(file, Compared.NOT_FOUND);
    clock.stopAt(until().plusSeconds(1));
    var answer = opened.post("/files/" + file + "/confirm", Map.of("theirs", false));
    answer.then().statusCode(401);
    assertThat(answer.asString()).doesNotContain(ReceivedFiles.NAME, MISSING, "Zoë", "adding");
    assertClosed(first);
    all.signInAgain();
    assertThat(all.page().getString("takenBack")).isEqualTo("NOT_THEIRS");
  }

  @ParameterizedTest
  @CsvSource({"1, 30, 2027-01-12", "14, 30, 2027-01-25", "14, 7, 2027-01-16"})
  void theSettingCountsAndTheFilesMustStillBeThere(int days, int kept, String last) {
    setting("upload-link.incomplete", days);
    setting("record.unconfirmed-kept", kept);
    incomplete();
    assertThat(until()).isEqualTo(LocalDate.parse(last).atTime(23, 59).atZone(SYDNEY).toInstant());
    // Whatever is chosen later changes nothing for it.
    setting("upload-link.incomplete", 3);
    assertThat(files(opened).getString("adding.until")).isEqualTo(last);
  }

  private void setting(String key, int days) {
    helper.asAdministrator(
        "INSERT INTO core.practice_setting (practice_id, key, value) VALUES ('%s', '%s', %d) ON CONFLICT (practice_id, key) DO UPDATE SET value = EXCLUDED.value"
            .formatted(all.practice().id(), key, days));
  }

  @Test
  void theWholeLastDayCountsWhenTheClocksChange() {
    // Its own time would be over in March.
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.access_grant SET expires_at = '2027-04-20T00:00:00Z' WHERE id = '%s'\
        """
            .formatted(opened.link()));
    clock.stopAt(ReceivedFiles.moment("2027-03-31T10:00:00"));
    incompleteFromNow();
    assertThat(until()).isEqualTo(ReceivedFiles.moment("2027-04-07T23:59:00"));
  }

  private void incompleteFromNow() {
    come();
    incomplete();
  }

  // Holds and suspensions

  private void stop(boolean isSuspension, Duration time) {
    if (isSuspension) {
      all.suspend();
    } else {
      practices.proposeAddress(all.practice(), CLINIC.entry(), "new@middle.example");
    }
    clock.forward(time);
    if (isSuspension) {
      all.endSuspension();
    } else {
      practices.takeBackAddress(CLINIC.entry());
    }
  }

  /** It is added to the second, and only what came after the Record. */
  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void onlyAStopAfterTheReleaseMovesTheEnd(boolean isSuspension, boolean isAfter) {
    var time = Duration.ofHours(27);
    if (!isAfter) {
      stop(isSuspension, time);
      come();
    }
    incomplete();
    var until = until();
    var start = clock.instant().atZone(SYDNEY).toLocalDate();
    assertThat(until).isEqualTo(start.plusDays(7).atTime(23, 59).atZone(SYDNEY).toInstant());
    if (isAfter) {
      clock.forward(Duration.ofDays(1));
      stop(isSuspension, time);
      come();
    }
    var end = isAfter ? until.plus(time) : until;
    // 27 hours later is in the night, so the last whole day is the one after the first last day.
    var lastDay = start.plusDays(isAfter ? 8 : 7).toString();
    assertThat(files(opened).getString("adding.until")).isEqualTo(lastDay);
    assertThat(files(opened).getString("adding.untilAt")).isNull();
    all.signInAgain();
    assertThat(all.page().getString("adding.until")).isEqualTo(lastDay);
    clock.stopAt(end.minus(Duration.ofMinutes(5)));
    come();
    clock.stopAt(end.minus(SECOND));
    var page = files(opened);
    assertThat(page.getBoolean("open")).isTrue();
    // In the night after it, no whole day is left.
    assertThat(page.getString("adding.untilAt")).isEqualTo(isAfter ? end.toString() : null);
    onlyTheDeadlines();
    assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    clock.stopAt(end);
    opened.post("/files", null).then().statusCode(401);
    onlyTheDeadlines();
    assertThat(grant("ended_at IS NOT NULL")).isEqualTo("t");
  }

  /** What counts is the moment at which the call gets its turn. */
  @ParameterizedTest
  @ValueSource(strings = {"SEND", "ADD"})
  void whatWaitsWhileTheTimeEndsIsNotTaken(String what) throws Exception {
    incomplete();
    clock.stopAt(until().minus(Duration.ofMinutes(5)));
    come();
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    var confirmed = TestSender.confirmed(opened);
    var body =
        what.equals("ADD")
            ? bodyFor("")
            : Map.of(
                "press",
                UUID.randomUUID(),
                "files",
                List.of(file),
                "confirmedFiles",
                confirmed,
                "name",
                TestSender.NAME);
    clock.stopAt(until().minus(SECOND));
    var end = until();
    var answer =
        helper.whileOneWaits(
            practiceRow(),
            () -> opened.post(what.equals("ADD") ? "/files/add" : "/send", body),
            () -> clock.stopAt(end));
    answer.then().statusCode(401);
    assertThat(
            all.count(
                "core.incoming_file WHERE subject_id IN (SELECT id FROM transfers.delivery WHERE state = 'DRAFT')"))
        .isEqualTo("1");
  }

  /**
   * The same in the service alone, when it waits for the link itself. The filter asks for that
   * before, so with a whole call it would be the filter that refuses.
   */
  @ParameterizedTest
  @ValueSource(strings = {"SEND", "ADD"})
  void theServiceAloneTakesNothingAfterAWaitForTheLink(String what) throws Exception {
    incomplete();
    clock.stopAt(until().minus(Duration.ofMinutes(5)));
    come();
    var file = UUID.fromString(sender.upload(opened, "1 " + ReceivedFiles.NAME));
    var confirmed = TestSender.confirmed(opened).stream().map(UUID::fromString).toList();
    var end = until();
    clock.stopAt(end.minus(SECOND));
    var action = what.equals("ADD") ? Action.UPLOAD_FILE : Action.SEND_RECORDS;
    var visiting = visiting();
    var visit = links.find(UUID.fromString(opened.link()), visiting, action).orElseThrow();
    var by = new Deliveries.Visitor(visit, visiting);
    var before = released(file.toString());
    var answer =
        helper.whileOneWaits(
            "SELECT FROM core.access_grant WHERE id = '%s' FOR UPDATE".formatted(opened.link()),
            () ->
                what.equals("ADD")
                    ? service.add(by, new NewUpload(UUID.randomUUID(), "another.pdf", 9, 1), null)
                    : service.send(
                        by, UUID.randomUUID(), List.of(file), confirmed, TestSender.NAME, null),
            () -> clock.stopAt(end));
    assertThat(answer).isInstanceOf(UploadResult.NotOpen.class);
    assertThat(released(file.toString())).isEqualTo(before);
    assertThat(
            all.count(
                "core.incoming_file WHERE subject_id IN (SELECT id FROM transfers.delivery WHERE state = 'DRAFT')"))
        .isEqualTo("1");
  }

  /** Both wait for the practice. The moment at which they get it counts for both. */
  @ParameterizedTest
  @CsvSource({"true, true", "true, false", "false, true", "false, false"})
  void sendingAndTheEndAtTheSameMoment(boolean isSendFirst, boolean isInTime) throws Exception {
    var first = incomplete();
    clock.stopAt(until().minus(Duration.ofMinutes(5)));
    come();
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    var body =
        Map.of(
            "press",
            UUID.randomUUID(),
            "files",
            List.of(file),
            "confirmedFiles",
            TestSender.confirmed(opened),
            "name",
            TestSender.NAME);
    var end = until();
    Callable<Object> send =
        () -> {
          clock.stopAt(end.minus(SECOND));
          return opened.post("/send", body).statusCode();
        };
    Callable<Object> expire =
        () -> {
          clock.stopAt(end.plus(SECOND));
          onlyTheDeadlines();
          return null;
        };
    var both =
        helper.whileAllWait(
            practiceRow(),
            isSendFirst ? List.of(send, expire) : List.of(expire, send),
            () -> clock.stopAt(isInTime ? end.minus(SECOND) : end.plus(SECOND)));
    both.get(isSendFirst ? 1 : 0).get();
    assertThat(both.get(isSendFirst ? 0 : 1).get()).isEqualTo(isInTime ? 200 : 401);
    if (isInTime) {
      assertThat(grant("ended_at IS NULL")).isEqualTo("t");
      arrives(file);
      assertThat(rounds()).isEqualTo("2");
    } else {
      assertClosed(first);
      assertThat(all.stateOf(file)).isIn("", "REMOVING");
    }
  }

  /** A Record that was sent in time and arrives after the end of its link. */
  @Test
  void aLinkWhoseOwnTimeWasOverWorksForTheNewDaysOnlyForWhatIsMissing() {
    var file = sender.upload(opened, "0 " + ReceivedFiles.NAME);
    var missing = sender.upload(opened, MISSING);
    send("FULL", file, missing).then().statusCode(200);
    sender.check(file, Compared.MATCHED);
    refuse(missing, RefusedWhy.PASSWORD);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        UPDATE core.access_grant SET expires_at = '%s' WHERE id = '%s'\
        """
            .formatted(clock.instant().plusSeconds(1), opened.link()));
    clock.forward(Duration.ofMinutes(1));
    releases.runDue();
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(until()).isEqualTo(ReceivedFiles.moment("2027-01-18T23:59:00"));
    assertThat(shownState()).isEqualTo("FOR_MISSING_FILE");
    opened.post("/request", null).then().statusCode(401);
    all.work();
    clock.stopAt(until().minus(Duration.ofMinutes(5)));
    come();
    assertThat(files(opened).getBoolean("open")).isTrue();
    clock.stopAt(until());
    assertThat(shownState()).isEqualTo("EXPIRED");
  }

  @Test
  void aSuspensionStopsItAndMakesItLonger() {
    incomplete();
    var until = until();
    clock.forward(Duration.ofDays(1));
    all.suspend();
    assertThat(shownState()).isEqualTo("ON_HOLD");
    opened.post("/files", null).then().statusCode(401);
    clock.stopAt(until.plus(Duration.ofDays(1)));
    all.work();
    assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    all.endSuspension();
    come();
    // It lasted seven days and 14 hours, and the last day counts as a whole.
    var page = files(opened);
    assertThat(page.getBoolean("open")).isTrue();
    assertThat(LocalDate.parse(page.getString("adding.until")))
        .isAfter(LocalDate.parse("2027-01-18"));
    arrives(added());
    assertThat(rounds()).isEqualTo("2");
  }

  @Test
  void aHoldOfTheAddressStopsItAndAnAdditionWaits() {
    incomplete();
    var file = added();
    sender.check(file, Compared.MATCHED);
    practices.proposeAddress(all.practice(), CLINIC.entry(), "new@middle.example");
    assertThat(shownState()).isEqualTo("ON_HOLD");
    releases.runDue();
    assertThat(rounds()).isEqualTo("1");
    clock.forward(Duration.ofDays(1));
    practices.takeBackAddress(CLINIC.entry());
    clock.forward(PAUSE);
    releases.runDue();
    assertThat(rounds()).isEqualTo("2");
  }

  // ADDRESS_REPLACED, LOCKED, FILES_END, NAMES_GONE

  @ParameterizedTest
  @ValueSource(strings = {"NOTHING", "DRAFT", "SENT"})
  void anotherAddressEndsIt(String has) throws Exception {
    var first = incomplete();
    switch (has) {
      case "DRAFT" -> sender.upload(opened, "1 " + ReceivedFiles.NAME);
      case "SENT" -> added();
      default -> {}
    }
    practices.replaceAddress(all.practice(), CLINIC.entry(), "new@middle.example");
    opened.post("/files", null).then().statusCode(401);
    // Only the job for addresses. What the practice has is never held by it.
    helper.whileHeld(
        "SELECT 1 FROM core.incoming_file WHERE id = '%s' FOR UPDATE".formatted(first),
        changes::runDue);
    assertClosed(first);
    assertThat(all.history("ADDRESS_REPLACED")).hasSize(1);
    assertThat(all.page().getMap("adding") != null && all.page().getBoolean("adding.lost"))
        .isEqualTo(has.equals("SENT"));
    releases.runDue();
    for (var time = 0; time < 3; time++) {
      all.work();
      deliveries.runDue();
    }
    assertClosed(first);
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(rounds()).isEqualTo("1");
    assertThat(all.history("ADDRESS_REPLACED")).hasSize(1);
  }

  /** The job for links sees it, too, and doesn't wait for a check that is for nobody. */
  @Test
  void aLinkThatNeverOpensAgainEndsAtOnceAlsoWhileSomethingIsChecked() {
    var first = incomplete();
    added();
    practices.replaceAddress(all.practice(), CLINIC.entry(), "new@middle.example");
    onlyTheDeadlines();
    assertClosed(first);
  }

  /** Between the two searches: the address was replaced while the file was being copied. */
  @Test
  void anotherAddressWhileItIsCopiedKeepsItAway() {
    var first = incomplete();
    var file = added();
    sender.check(file, Compared.MATCHED);
    records.beforeCopy(
        2, () -> practices.replaceAddress(all.practice(), CLINIC.entry(), "new@middle.example"));
    releases.runDue();
    assertThat(rounds()).isEqualTo("1");
    changes.runDue();
    assertClosed(first);
  }

  /** As twenty strangers would, each from another place. */
  private void lockWithWrongCodes() {
    emails.sendDue();
    SentEmails.clear();
    opened.cookies().clear();
    opened.post("/code", Map.of("token", opened.token(), "codesSent", 0)).then().statusCode(200);
    emails.sendDue();
    var code = SentEmails.codeIn(SentEmails.all().getLast());
    var wrong = code.startsWith("0") ? "100000" : "000000";
    for (var time = 0; time < 20; time++) {
      var cookies = new HashMap<String, String>();
      var address = helper.otherAddress();
      for (var again = 0; again < 2; again++) {
        var answer =
            Sites.on(Sites.VISITOR_HOST)
                .header("Origin", Sites.VISITOR_ORIGIN)
                .header("X-Forwarded-For", address)
                .cookies(cookies)
                .contentType("application/json")
                .body(Map.of("token", opened.token(), "code", wrong, "remember", false))
                .post("/api/visitor/links/" + opened.link() + "/enter");
        assertThat(answer.statusCode()).isIn(409, 422);
        if (!cookies.isEmpty()) {
          break;
        }
        cookies.putAll(answer.getCookies());
      }
    }
    assertThat(grant("locked_at IS NOT NULL")).isEqualTo("t");
  }

  @Test
  void staffUnlockALockedLink() {
    incomplete();
    lockWithWrongCodes();
    opened.post("/files", null).then().statusCode(401);
    assertThat(shownState()).isEqualTo("LOCKED");
    var page = all.page();
    assertThat(page.getString("adding.stopped")).isEqualTo("LOCKED");
    assertThat(page.getString("adding.until")).isEqualTo("2027-01-18");
    var lockedAt = page.getString("sent.lockedAt");
    assertThat(lockedAt).isNotNull();
    assertThat(all.onMap().getBoolean(row("locked"))).isTrue();
    postIn(
            all.session(),
            all.path(all.practice(), opened.request(), "unlock"),
            Map.of("pressedBy", all.admin().email(), "lockedAt", lockedAt))
        .then()
        .statusCode(204);
    assertThat(all.page().getString("adding.stopped")).isNull();
    clock.forward(Duration.ofHours(1));
    come();
    arrives(added());
    assertThat(rounds()).isEqualTo("2");
  }

  /** Nobody is invited to a link that doesn't open. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theReceiptInvitesOnlyToALinkThatOpens(boolean isFirst) {
    if (!isFirst) {
      incomplete();
    }
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    var bad = sender.upload(opened, "2 " + MISSING);
    send(isFirst ? "FULL" : null, file, bad).then().statusCode(200);
    sender.check(file, Compared.MATCHED);
    refuse(bad, RefusedWhy.DAMAGED);
    lockWithWrongCodes();
    releases.runDue();
    assertThat(rounds()).isEqualTo(isFirst ? "1" : "2");
    assertThat(receipts().getLast())
        .contains("You don't need to do anything.")
        .doesNotContain("still add", "Go to", "UNTIL");
    all.signInAgain();
    assertThat(all.page().getString("adding.stopped")).isEqualTo("LOCKED");
  }

  /** They were chosen before there was such a sentence, and without it nobody knew until when. */
  @Test
  void wordsWithoutTheLastDayAreNotUsed() {
    helper.asAdministrator(
        """
        INSERT INTO core.email_wording (template, version, subject, body, made_by, made_at)
        VALUES ('SENDING_RECEIPT_INCOMPLETE', 1, 'Invented words', 'Older words for {REFERENCE}',
          gen_random_uuid(), now())\
        """);
    try {
      incomplete();
      assertThat(receipts().getFirst())
          .doesNotContain("Older words", "UNTIL")
          .contains("You can still add it until the end of 18 January 2027.")
          // Exactly as it must be typed.
          .contains("Go to secure.filesacross.com and type " + CLINIC.reference() + ".");
    } finally {
      helper.asAdministrator("DELETE FROM core.email_wording");
    }
  }

  /** A hold of the address made the time of the link longer, and not that of the files. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whenTheFilesEndTheLinkEndsToo(boolean isSent) {
    setting("upload-link.incomplete", 14);
    var first = incomplete();
    clock.forward(Duration.ofDays(1));
    // One proposal ends after three days at the latest, and another one can come.
    for (var time = 0; time < 8; time++) {
      stop(false, Duration.ofDays(3).minus(SECOND));
    }
    for (var day = 0; day < 20 && !all.status().equals("NOT_COLLECTED"); day++) {
      // The link is alive until the files go.
      assertThat(grant("ended_at IS NULL")).as("day " + day).isEqualTo("t");
      if (all.count("core.incoming_file WHERE id <> '%s'".formatted(first)).equals("0")
          && !clock.instant().isBefore(all.endOf(first).minus(Duration.ofHours(30)))) {
        come();
        var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
        if (isSent) {
          send(null, file).then().statusCode(200);
        }
      }
      clock.forward(Duration.ofHours(12));
      if (!clock.instant().isBefore(all.endOf(first))) {
        // Only the job for the files, and not the one for links.
        unconfirmed.run(
            PracticeScope.of(all.practice().id()), clock.instant().plus(Duration.ofMinutes(1)));
      } else {
        all.work();
        emails.sendDue();
      }
    }
    assertThat(all.status()).isEqualTo("NOT_COLLECTED");
    assertThat(grant("ended_at IS NOT NULL")).isEqualTo("t");
    assertThat(all.count("core.refused_file")).isEqualTo("0");
    assertThat(all.count("core.incoming_file WHERE state <> 'REMOVING'")).isEqualTo("0");
    all.signInAgain();
    assertThat(all.page().getMap("adding") != null && all.page().getBoolean("adding.lost"))
        .isEqualTo(false);
  }

  // CRASH, TWO_SENDERS

  @ParameterizedTest
  @CsvSource({
    "transfers.receipt, INSERT, true",
    "transfers.delivery, UPDATE, NEW.released_at IS NOT NULL",
    "core.access_grant, UPDATE, NEW.ended_at IS NOT NULL",
    "core.refused_file, DELETE, true"
  })
  void anAdditionArrivesAsAWholeOrNotAtAll(String table, String change, String when) {
    var first = incomplete();
    var file = added();
    sender.check(file, Compared.MATCHED);
    all.fail(table, change, when);
    releases.runDue();
    assertThat(rounds()).isEqualTo("1");
    assertThat(all.stateOf(file)).isEqualTo("CLEARED");
    assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    assertThat(all.stateOf(first)).isEqualTo("PASSED");
    all.failNoMore();
    clock.forward(Duration.ofHours(1));
    releases.runDue();
    assertThat(rounds()).isEqualTo("2");
    assertThat(grant("ended_at IS NOT NULL")).isEqualTo("t");
    assertThat(receiptsEver()).isEqualTo("2");
  }

  @Test
  void whenTheLinkCannotStayOpenNothingIsReleased() {
    var file = sender.upload(opened, "0 " + ReceivedFiles.NAME);
    var missing = sender.upload(opened, MISSING);
    send("FULL", file, missing).then().statusCode(200);
    sender.check(file, Compared.MATCHED);
    refuse(missing, RefusedWhy.PASSWORD);
    all.fail("core.access_grant", "UPDATE", "NEW.adding_from IS NOT NULL");
    releases.runDue();
    assertThat(all.status()).isEqualTo("BEING_CHECKED");
    assertThat(rounds()).isEqualTo("0");
    all.failNoMore();
    clock.forward(Duration.ofHours(1));
    releases.runDue();
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(grant("adding_from IS NOT NULL")).isEqualTo("t");
  }

  @Test
  void twoBrowsersHaveOneDraft() {
    incomplete();
    var first = Map.copyOf(opened.cookies());
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    come();
    assertThat(files(opened).getList("files.id", String.class)).containsExactly(file);
    var other = sender.upload(opened, "2 " + ReceivedFiles.NAME);
    send(null, file, other).then().statusCode(200);
    opened.cookies().clear();
    opened.cookies().putAll(first);
    assertThat(files(opened).getMap("sent")).isNotNull();
    send(null, file, other).then().statusCode(409);
  }

  @Test
  void twoBrowsersSendAtTheSameMomentAndOneCounts() throws Exception {
    incomplete();
    var file = sender.upload(opened, "1 " + ReceivedFiles.NAME);
    var first =
        new Opened(
            opened.asked(),
            opened.request(),
            opened.token(),
            opened.link(),
            new HashMap<>(opened.cookies()));
    come();
    Callable<Response> one =
        () -> TestSender.send(first, UUID.randomUUID(), List.of(file), List.of(), TestSender.NAME);
    Callable<Response> two =
        () -> TestSender.send(opened, UUID.randomUUID(), List.of(file), List.of(), TestSender.NAME);
    var both = helper.whileAllWait(practiceRow(), List.of(one, two), () -> {});
    assertThat(both.get(0).get().statusCode()).isEqualTo(200);
    assertThat(both.get(1).get().statusCode()).isEqualTo(409);
    arrives(file);
    assertThat(rounds()).isEqualTo("2");
    assertThat(receiptsEver()).isEqualTo("2");
  }

  /** The last day is the one of the practice, wherever it is. */
  @Test
  void theDayIsTheOneOfThePractice() {
    helper.asAdministrator(
        "UPDATE core.practice SET time_zone = 'Australia/Perth' WHERE id = '%s'"
            .formatted(all.practice().id()));
    // The 12th in Sydney, and the evening before in Perth.
    clock.stopAt(ReceivedFiles.moment("2027-01-12T01:30:00"));
    come();
    incomplete();
    assertThat(until())
        .isEqualTo(
            LocalDate.parse("2027-01-18")
                .atTime(23, 59)
                .atZone(ZoneId.of("Australia/Perth"))
                .toInstant());
    assertThat(files(opened).getString("adding.until")).isEqualTo("2027-01-18");
    all.signInAgain();
    assertThat(all.page().getString("adding.until")).isEqualTo("2027-01-18");
  }

  // Who may see it

  /** Whoever helps the practice sees nothing of a Request and ends nothing. */
  @Test
  void theHelpingSuperAdminReachesNothingOfIt() {
    var first = incomplete();
    all.download(first).then().statusCode(200);
    added();
    var superAdmin = helper.signedIn(helper.account());
    var entry = SignInHelper.startHelping(superAdmin, all.practice().id());
    var by = SignInHelper.EMAIL;
    var right = all.press(all.admin(), List.of(first));
    right.put("pressedBy", by);
    right.put("endsAdditions", sentAt());
    for (var call :
        List.of(
            Map.entry("open", Map.of("page", UUID.randomUUID(), "openedBy", by)),
            Map.entry("right-patient", right))) {
      SignInHelper.callHelping(
              superAdmin,
              entry,
              "POST",
              all.path(all.practice(), opened.request(), call.getKey()),
              call.getValue())
          .then()
          .statusCode(404);
    }
    assertThat(all.status()).isEqualTo("RECEIVED");
    assertThat(grant("ended_at IS NULL")).isEqualTo("t");
  }

  @Test
  void onlyItsPracticeSeesIt() {
    incomplete();
    var stranger = practices.person(all.stranger(), "PRACTICE_ADMIN");
    postIn(
            practices.sessionOf(stranger),
            all.path(all.stranger(), opened.request(), "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", stranger.email()))
        .then()
        .statusCode(404);
    var staff = practices.person(all.practice(), "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            all.path(all.practice(), opened.request(), "open"),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getString("adding.until")).isEqualTo("2027-01-18");
    assertThat(answer.asString()).doesNotContain(MISSING);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void afterAStopWhileItIsCopiedItArrivesOnce(boolean isBefore) {
    incomplete();
    var file = added();
    sender.check(file, Compared.MATCHED);
    Runnable crash =
        () -> {
          throw new Crash();
        };
    // The second copy: the first one was of what arrived before.
    if (isBefore) {
      records.beforeCopy(2, crash);
    } else {
      records.afterCopy(2, crash);
    }
    assertThatThrownBy(releases::runDue).isInstanceOf(Crash.class);
    assertThat(rounds()).isEqualTo("1");
    assertThat(grant("ended_at IS NULL")).isEqualTo("t");
    clock.forward(ReleaseWork.longestOwned(TestRecords.LONGEST).plusMinutes(1));
    releases.runDue();
    assertThat(rounds()).isEqualTo("2");
    assertThat(all.history("FILES_RECEIVED")).hasSize(2);
    assertThat(records.names()).hasSize(2);
  }

  /** Staff are refused before that, so only a direct call gets here. */
  @Test
  void nothingMovesTheEndOfALinkForMissingFiles() {
    incomplete();
    var before = grant("expires_at, adding_until, times_extended");
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.of(all.practice().id()),
                connection -> {
                  var link = uploadLinks.current(connection, UUID.fromString(opened.request()));
                  uploadLinks.moveEnd(
                      connection, link.orElseThrow(), clock.instant().plus(Duration.ofDays(3)));
                  return null;
                }))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(grant("expires_at, adding_until, times_extended")).isEqualTo(before);
  }
}
