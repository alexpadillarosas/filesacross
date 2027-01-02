package com.filesacross.server.visitor;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.TestSender.leaveOut;
import static com.filesacross.server.testing.TestSender.send;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.FileCheck.Answer;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.history.Actor;
import com.filesacross.core.invitations.InvitationAnswers.Wording;
import com.filesacross.core.practices.PracticeLock;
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
import com.filesacross.server.testing.TwoPractices.Practice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.ReleaseWork;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Who hears that the practice got the files, once their link has ended (Story 4.6). */
@ServerTest
class ReleaseNewsTest {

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

  private static final String NAME = remember("Zoë invented news.zip");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestRecords records;
  @Inject TestSender sender;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject ReleaseWork releases;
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
    helper.asAdministrator("TRUNCATE core.history, core.email");
    SentEmails.clear();
    sender.clear();
    records.clear();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
    sender.clear();
    records.clear();
  }

  private List<String> sent(int count) {
    var files = Stream.generate(() -> sender.upload(opened, NAME)).limit(count).toList();
    send(opened, files.toArray(String[]::new)).then().statusCode(200);
    return files;
  }

  private List<String> received(int count) {
    var files = sent(count);
    files.forEach(file -> sender.check(file, Compared.MATCHED));
    releases.runDue();
    return files;
  }

  private static Response ask(Opened by) {
    return by.post("/released", null);
  }

  /** What everybody hears who may hear nothing. */
  private static void assertNo(Response answer) {
    answer
        .then()
        .statusCode(200)
        .body("released", equalTo(false))
        .body("at", nullValue())
        .body("address", nullValue())
        .body("leftOut", hasSize(0))
        .body("files", hasSize(0));
  }

  /** The same link in a browser that only has these cookies. */
  private static Opened in(Opened link, Map<String, String> cookies) {
    return new Opened(link.asked(), link.request(), link.token(), link.link(), cookies);
  }

  // ASK_AFTER

  @Test
  void thePageThatSentThemHearsIt() {
    assertNo(ask(opened));
    var files = sent(2);
    assertNo(ask(opened));
    files.forEach(file -> sender.check(file, Compared.MATCHED));
    assertNo(ask(opened));
    clock.forward(Duration.ofMinutes(2));
    var at = clock.instant();
    releases.runDue();
    var answer = ask(opened);
    answer.then().statusCode(200).body("released", equalTo(true)).body("at", equalTo("" + at));
    assertThat(answer.jsonPath().getList("files")).containsExactlyInAnyOrderElementsOf(files);
    assertThat(answer.jsonPath().getList("leftOut")).isEmpty();
    assertThat(answer.jsonPath().getString("address"))
        .isEqualTo(
            helper
                .asAdministrator(
                    "SELECT sent_to FROM transfers.request WHERE id = '%s'"
                        .formatted(opened.request()))
                .getFirst());
    assertThat(answer.asString()).doesNotContain("invented news");
    // Again, and after the link of the email was opened once more.
    opened.reopen().then().statusCode(200).body("state", equalTo("ENDED"));
    ask(opened).then().body("released", equalTo(true));
  }

  /** As the receipt says it, whoever left it out. A file about somebody else isn't missing. */
  @Test
  void itHearsWhatIsMissingAndNothingElseAboutIt() {
    var files = sent(4);
    sender.check(files.get(0), Compared.MATCHED);
    sender.check(files.get(1), new Answer.Refused(RefusedWhy.PASSWORD, NAME));
    sender.check(files.get(2), new Answer.Refused(RefusedWhy.DAMAGED, null));
    sender.check(files.get(3), Compared.NOT_FOUND);
    opened
        .post("/files/" + files.get(3) + "/confirm", Map.of("theirs", false))
        .then()
        .statusCode(200);
    for (var bad : files.subList(1, 4)) {
      leaveOut(opened, bad).then().statusCode(200);
    }
    releases.runDue();
    // The link is still there, for what is missing. So its list says it (Story 4.13).
    ask(opened).then().statusCode(200).body("released", equalTo(false));
    var answer = opened.post("/files", null);
    answer.then().statusCode(200);
    assertThat(answer.jsonPath().getList("adding.missing.why"))
        .containsExactlyInAnyOrder("PASSWORD", "DAMAGED");
    assertThat(answer.jsonPath().getList("adding.sent")).hasSize(1);
    assertThat(answer.asString()).doesNotContain("NOT_THEIRS", files.get(0));
  }

  /** It opens nothing else. */
  @ParameterizedTest
  @ValueSource(
      strings = {"/active", "/request", "/signed-form", "/files", "/files/take-back", "/send"})
  void everythingElseOfTheLinkStaysClosed(String path) {
    received(1);
    opened.post(path, null).then().statusCode(401).body("code", equalTo("not-signed-in"));
    opened.call("GET", "", null).then().statusCode(401);
    ask(opened).then().body("released", equalTo(true));
  }

  @Test
  void everybodyElseHearsTheSameAsForALinkThatDoesNotExist() {
    received(1);
    var nobody = ask(in(opened, Map.of()));
    assertNo(nobody);
    var invented =
        new Opened(
            CLINIC,
            opened.request(),
            opened.token(),
            UUID.randomUUID().toString(),
            opened.cookies());
    assertThat(ask(invented).asString()).isEqualTo(nobody.asString());
    // With everything of another link, also under the name of the cookie of this one.
    assertNo(ask(in(opened, other.cookies())));
    var renamed = new LinkedHashMap<String, String>();
    other
        .cookies()
        .forEach((name, value) -> renamed.put(name.replace(other.link(), opened.link()), value));
    assertThat(renamed).isNotEqualTo(other.cookies());
    assertNo(ask(in(opened, renamed)));
    assertNo(ask(other));
  }

  @Test
  void onlyUntilTheVisitWouldHaveEndedAndAskingDoesNotMakeItLonger() {
    received(1);
    var end = "SELECT ends_at FROM core.link_visit WHERE grant_id = '%s'".formatted(opened.link());
    var before = helper.asAdministrator(end);
    assertThat(before).hasSize(1);
    clock.forward(Duration.ofMinutes(5));
    ask(opened).then().body("released", equalTo(true));
    assertThat(helper.asAdministrator(end)).isEqualTo(before);
    clock.forward(Duration.ofDays(1));
    assertNo(ask(opened));
  }

  @Test
  void aBrowserIsNotRememberedAnyMore() {
    var remembered =
        "SELECT count(*) FROM core.remembered_browser WHERE grant_id = '%s'"
            .formatted(opened.link());
    assertThat(helper.asAdministrator(remembered)).containsExactly("1");
    received(1);
    assertThat(helper.asAdministrator(remembered)).containsExactly("0");
  }

  @ParameterizedTest
  @EnumSource(
      value = ClosedReason.class,
      names = {"WITHDRAWN", "CLOSED_BY_STAFF"})
  void afterAnyOtherEndItHearsNothing(ClosedReason reason) {
    sent(1);
    transactions.run(
        PracticeScope.of(practice.id()),
        connection -> {
          PracticeLock.hold(connection);
          lifecycle.change(
              connection, Actor.JOB, UUID.fromString(opened.request()), Status.CLOSED, reason);
          return null;
        });
    assertNo(ask(opened));
  }

  /** Suspending ends every visit. */
  @Test
  void whileThePracticeIsSuspendedItHearsNothing() {
    received(1);
    practices.suspend(practice);
    assertNo(ask(opened));
    sayYes(opened).then().statusCode(404);
  }

  // INVITATION

  private static Response sayYes(Opened by) {
    return by.post("/invitation", Map.of("answer", "YES", "wording", "FIRST"));
  }

  private List<String> kept() {
    return helper.asAdministrator(
        "SELECT concat_ws('|', wording, language, address, said_at) FROM core.invitation_answer");
  }

  @Test
  void aYesIsKeptOnceWithItsWordsAndNothingIsSent() {
    received(1);
    emails.sendDue();
    SentEmails.clear();
    var at = clock.instant();
    sayYes(opened).then().statusCode(204);
    var kept = kept();
    clock.forward(Duration.ofMinutes(1));
    sayYes(opened).then().statusCode(204);
    assertThat(kept()).isEqualTo(kept).hasSize(1);
    assertThat(kept.getFirst())
        .startsWith(
            "May we email you about FilesAcross?|en-AU|"
                + helper
                    .asAdministrator(
                        "SELECT sent_to FROM transfers.request WHERE id = '%s'"
                            .formatted(opened.request()))
                    .getFirst()
                + "|");
    assertThat(
            helper.asAdministrator(
                "SELECT said_at = '%s' FROM core.invitation_answer".formatted(at)))
        .containsExactly("t");
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  @Test
  void nobodyElseCanSayYes() {
    sent(1);
    sayYes(opened).then().statusCode(404).body("code", equalTo("not-found"));
    sender.clear();
    sayYes(other).then().statusCode(404);
    sayYes(in(opened, Map.of())).then().statusCode(404);
    assertThat(kept()).isEmpty();
  }

  /** Also after the release, or whoever knows a link could say it for another business. */
  @Test
  void afterTheReleaseNobodyElseCanSayYesEither() {
    received(1);
    sayYes(in(opened, Map.of())).then().statusCode(404).body("code", equalTo("not-found"));
    sayYes(in(opened, other.cookies())).then().statusCode(404);
    sayYes(other).then().statusCode(404);
    clock.forward(Duration.ofDays(1));
    sayYes(opened).then().statusCode(404);
    assertThat(kept()).isEmpty();
  }

  /** It would be kept with an address that somebody says isn't right. */
  @ParameterizedTest
  @ValueSource(strings = {"PROPOSED", "REPLACED", "RETURNED"})
  void noYesIsKeptWithAnAddressThatIsNotUsable(String what) {
    received(1);
    switch (what) {
      case "PROPOSED" -> practices.proposeAddress(practice, CLINIC.entry(), "new@middle.example");
      case "REPLACED" -> practices.replaceAddress(practice, CLINIC.entry(), "new@middle.example");
      default ->
          helper.asAdministrator(
              """
              SET LOCAL session_replication_role = replica;
              UPDATE transfers.directory_address SET problem = 'RETURNED' WHERE entry_id = '%s'\
              """
                  .formatted(CLINIC.entry()));
    }
    sayYes(opened).then().statusCode(404).body("code", equalTo("not-found"));
    assertThat(kept()).isEmpty();
  }

  /** Nothing says "no" to us, and no other address can be given. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"answer\": \"NO\", \"wording\": \"FIRST\"}",
        "{\"answer\": \"YES\"}",
        "{\"answer\": \"YES\", \"wording\": \"LATER\"}",
      })
  void anythingElseThanAYesIsRefused(String body) {
    received(1);
    opened.post("/invitation", body).then().statusCode(400);
    assertThat(kept()).isEmpty();
  }

  /** What is kept is what the page showed. */
  @ParameterizedTest
  @EnumSource(Wording.class)
  void theWordsAreThoseOfThePage(Wording wording) throws IOException {
    assertThat(Files.readString(Path.of("../secure-app/src/i18n/en-AU.json")))
        .contains("\"" + wording.text() + "\"");
  }

  // STAFF

  private JsonPath page() {
    var staff = practices.person(practice, "STAFF");
    var answer =
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/open".formatted(practice.id(), opened.request()),
            Map.of("page", UUID.randomUUID(), "openedBy", staff.email()));
    answer.then().statusCode(200);
    // The names are only among the files that the practice has (Story 4.7).
    var rest = new LinkedHashMap<>(answer.jsonPath().getMap(""));
    rest.remove("rounds");
    assertThat(rest.toString()).contains(opened.request()).doesNotContain("invented news");
    return answer.jsonPath();
  }

  private static List<String> names(JsonPath page) {
    return page.getList("rounds.files.flatten().name", String.class);
  }

  @Test
  void staffSeeHowManyFilesCame() {
    var files = sent(3);
    var before = page();
    assertThat(before.getMap("received")).isNull();
    assertThat(before.getList("rounds")).isEmpty();
    files.forEach(file -> sender.check(file, Compared.MATCHED));
    releases.runDue();
    var at = clock.instant();
    clock.forward(Duration.ofHours(1));
    var page = page();
    assertThat(page.getString("status")).isEqualTo("RECEIVED");
    assertThat(page.getString("received.at")).isEqualTo("" + at);
    assertThat(page.getInt("received.files")).isEqualTo(3);
    assertThat(names(page)).containsExactly(NAME, NAME, NAME);
    assertThat(page.getList("received.leftOut")).isEmpty();
    assertThat(page.getMap("checked")).isNull();
    var entry = "history.find { it.event == 'FILES_RECEIVED' }";
    assertThat(page.getInt(entry + ".files")).isEqualTo(3);
    assertThat(page.getInt(entry + ".leftOut")).isZero();
  }

  @Test
  void staffSeeWhatWasLeftOutAndWhy() {
    var files = sent(4);
    sender.check(files.get(0), Compared.MATCHED);
    for (var bad : files.subList(1, 3)) {
      sender.check(bad, new Answer.Refused(RefusedWhy.PASSWORD, NAME));
    }
    sender.check(files.get(3), new Answer.Refused(RefusedWhy.DAMAGED, null));
    for (var bad : files.subList(1, 4)) {
      leaveOut(opened, bad).then().statusCode(200);
    }
    releases.runDue();
    var page = page();
    assertThat(page.getInt("received.files")).isEqualTo(1);
    // Nobody there reads what a file was called that never came.
    assertThat(page.getList("rounds.files.flatten().id")).containsExactly(files.getFirst());
    assertThat(page.getList("received.leftOut.why"))
        .containsExactlyInAnyOrder("PASSWORD", "DAMAGED");
    assertThat(page.getInt("received.leftOut.find { it.why == 'PASSWORD' }.count")).isEqualTo(2);
    assertThat(page.getInt("history.find { it.event == 'FILES_RECEIVED' }.leftOut")).isEqualTo(3);
  }
}
