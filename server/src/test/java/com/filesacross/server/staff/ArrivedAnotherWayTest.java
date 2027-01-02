package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.ReceivedFiles.CLINIC;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.Compared;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.OpenedRequests;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.ReceivedFiles;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Person;
import com.filesacross.transfers.requests.ArrivalNumbers;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.ReleaseWork;
import com.filesacross.transfers.requests.Reminders;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Route;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * Staff record that the Record arrived another way (Story 5.7, FR-29). How the emails about it come
 * back is in WithdrawSentRequestTest, a form on paper in PaperSentTest, and each reason of "Needs
 * you" in NeedsYouTest.
 */
@ServerTest
class ArrivedAnotherWayTest {

  private static final String STATUS = "REQUEST_STATUS_CHANGED";
  private static final Map.Entry<String, String> READER = Map.entry("reader", "PATIENT");
  private static final String HOLD = "SELECT 1 FROM core.practice FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestSender sender;
  @Inject TestUploads store;
  @Inject TwoPractices practices;
  @Inject OpenedRequests requests;
  @Inject ReceivedFiles all;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Reminders reminders;
  @Inject LinkDeadlines deadlines;
  @Inject ReleaseWork releases;
  @Inject ReferenceWork references;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject Sendings sendings;
  @Inject ArrivalNumbers numbers;

  @BeforeEach
  void anOpenedRequest() {
    all.begin();
    // That leaves no trace of how it was sent. In real life, the email with the link stays.
    helper.asAdministrator(
        """
        INSERT INTO core.email (id, practice_id, template, about_id, grant_id, state, message_id,
          valid_until, due_at)
        VALUES ('%3$s', '%1$s', 'REQUEST', '%2$s', '%3$s', 'SENT', 'invented-%3$s', '%4$s', '%4$s')\
        """
            .formatted(
                all.practice().id(), all.opened().request(), all.opened().link(), clock.instant()));
  }

  @AfterEach
  void nobodyAndNoFileIsNamed() {
    all.end();
  }

  private static void assertRefused(Response answer, int status, String code) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(status);
    answer.then().body("code", equalTo(code));
  }

  private static void assertDone(Response answer) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(204);
  }

  private String path() {
    return path("arrived");
  }

  private String path(String what) {
    return all.path(all.practice(), all.opened().request(), what);
  }

  /** What this page sends. One that doesn't offer it says what most would. */
  private Map<String, Object> form(JsonPath page, String route) {
    var body = new HashMap<String, Object>();
    body.put("pressedBy", all.admin().email());
    body.put("route", route);
    body.put("status", page.getString("status"));
    body.put("since", page.getString("since"));
    var telling = page.getString("arriving.telling");
    body.put("telling", telling == null ? "EMAIL" : telling);
    var asked = page.getString("askedFiles[0].id");
    if (asked != null) {
      body.put("asked", asked);
    }
    return body;
  }

  private Response press(Map<String, Object> body) {
    return postIn(all.session(), path(), body);
  }

  /** From a page that was loaded just now. */
  private Response arrive(String route) {
    return press(form(all.page(), route));
  }

  private Callable<Response> toArrive(String route) {
    var body = form(all.page(), route);
    return () -> press(body);
  }

  /** The same page, in front of somebody else. */
  private Callable<Response> toArrive(Person by, String route) {
    var body = form(all.page(), route);
    body.put("pressedBy", by.email());
    var session = practices.sessionOf(by);
    return () -> postIn(session, path(), body);
  }

  /** Everything that a refusal or a fault could change. */
  private List<String> everything() {
    return helper.asAdministrator(
        """
        SELECT t::text FROM transfers.request t UNION ALL SELECT t::text FROM core.history t
        UNION ALL SELECT t::text FROM transfers.files_asked t
        UNION ALL SELECT t::text FROM transfers.delivery t
        UNION ALL SELECT t::text FROM core.incoming_file t
        UNION ALL SELECT t::text FROM transfers.request_sending t
        UNION ALL SELECT t::text FROM core.access_grant t
        UNION ALL SELECT t::text FROM core.access_code t
        UNION ALL SELECT (to_jsonb(t) - 'ends_at')::text FROM core.link_visit t
        UNION ALL SELECT t::text FROM core.remembered_browser t
        UNION ALL SELECT t::text FROM core.email t
        UNION ALL SELECT t::text FROM core.outside_entry t
        UNION ALL SELECT t::text FROM core.outside_counter t ORDER BY 1\
        """);
  }

  private void assertChangesNothing(Map<String, Object> body, int status, String code) {
    var before = everything();
    assertRefused(press(body), status, code);
    assertThat(everything()).isEqualTo(before);
  }

  /** How it arrived, and whether that is what completed it. */
  private String arrival() {
    return all.one(
        """
        SELECT concat_ws(' ', coalesce(arrived_by, '-'), status = 'COMPLETE'
          AND arrived_at IS NOT DISTINCT FROM status_since) FROM transfers.request WHERE id = '%s'\
        """
            .formatted(all.opened().request()));
  }

  private String arrivedEmails() {
    return String.join(
        " ",
        helper.asAdministrator(
            "SELECT state FROM core.email WHERE template = 'REQUEST_ARRIVED' ORDER BY id"));
  }

  /** What leaves now to anybody but the Patient, and nothing that left before. */
  private List<Email> leaving() {
    SentEmails.clear();
    emails.sendDue();
    assertThat(people.left()).hasSizeLessThanOrEqualTo(1);
    return people.others();
  }

  private void isTheNotice(Email email) {
    assertThat(email.to()).isEqualTo(all.address());
    assertThat(email.subject())
        .isEqualTo("Records request 7KQ-4TX from Invented Practice One: nothing more is needed");
    assertThat(email.text())
        .contains(
            "We have the records for our request with the reference 7KQ-4TX now. Nothing more is"
                + " needed. The link that we emailed you for it doesn't work any more.",
            "Not sure this is genuine? Phone us on (02) 5550 1199.")
        .doesNotContainIgnoringCase(
            "Zo", "patient", "1961", "http", "usb", "paper", "messaging", "another way", "{")
        // Nothing stands where a sentence is left out.
        .doesNotContain("\n\n\n");
    assertThat(email.sender().name()).isEqualTo("Invented Practice One, by FilesAcross");
  }

  private void close(ClosedReason why) {
    transactions.run(
        PracticeScope.of(all.practice().id()),
        connection -> {
          var request = UUID.fromString(all.opened().request());
          lifecycle.change(connection, Actor.JOB, request, Status.CLOSED, why);
          return null;
        });
  }

  private void reopen() {
    clock.forward(Duration.ofSeconds(1));
    assertDone(
        postIn(
            all.session(),
            path("reopen"),
            Map.of(
                "pressedBy",
                all.admin().email(),
                "since",
                helper.sinceOf(all.opened().request()))));
  }

  /** What Staff press at the end of a Request, from a page that was loaded just now. */
  private Callable<Response> toStop(String kind) {
    var page = all.page();
    var body = new HashMap<String, Object>();
    body.put("pressedBy", all.admin().email());
    body.put("status", page.getString("status"));
    body.put("since", page.getString("since"));
    body.put("telling", page.getString("stop.telling"));
    if (kind.equals("close")) {
      body.put("choice", "NOT_NEEDED");
    }
    return () -> postIn(all.session(), path(kind), body);
  }

  private Map<String, Object> askingForMore() {
    var page = all.page();
    var body = new HashMap<String, Object>();
    body.put("pressedBy", all.admin().email());
    body.put("press", UUID.randomUUID());
    body.put("status", page.getString("status"));
    body.put("since", page.getString("since"));
    body.put("asked", page.getString("askedFiles[0].id"));
    body.put("newest", page.getString("moreFiles.newest"));
    body.put("address", page.getString("moreFiles.address"));
    body.put("message", "An invented page is missing");
    return body;
  }

  private void askForMore() {
    clock.forward(Duration.ofMinutes(1));
    assertDone(postIn(all.session(), path("more-files"), askingForMore()));
  }

  /** It is asked for, and the Old Practice has the new link open. */
  private Opened askAndOpen() {
    emails.sendDue();
    askForMore();
    return requests.openNewest(all.opened());
  }

  private String send(Opened by) {
    var file = sender.upload(by, "1 " + ReceivedFiles.NAME);
    TestSender.send(by, file).then().statusCode(200);
    assertThat(all.status()).isEqualTo("BEING_CHECKED");
    return file;
  }

  /** The first answer to a code only gives a browser the cookie that tells it from others. */
  private static void knows(Opened browser) {
    browser
        .post("/enter", Map.of("token", browser.token(), "code", "012345", "remember", true))
        .getCookies()
        .forEach((name, value) -> browser.cookies().put(name, remember(value)));
  }

  private static void assertOpensNothing(Opened by, String state) {
    for (var what : List.of("/request", "/signed-form", "/files", "/active")) {
      assertRefused(by.post(what, null), 401, "not-signed-in");
    }
    assertRefused(by.post("/resume", Map.of("reopen", true)), 403, "link-refused");
    var shown = by.reopen();
    shown
        .then()
        .statusCode(200)
        .body("state", equalTo(state))
        .body("visit", nullValue())
        .body("codeOpen", equalTo(false));
    // Nor that anything arrived, or how.
    assertThat(shown.asString())
        .doesNotContain("Zo", "7KQ", "USB", "PAPER", "MESSAGING", "OTHER", "COMPLETE", "arriv");
    assertRefused(
        by.post("/code", Map.of("token", by.token(), "codesSent", 2)), 409, "link-changed");
    assertRefused(
        by.post("/enter", Map.of("token", by.token(), "code", "012345", "remember", true)),
        409,
        "link-changed");
  }

  // ROUTE, LINK, REFUSED

  @ParameterizedTest
  @CsvSource({"USB, SENT", "PAPER, OPENED", "SECURE_MESSAGING, CANNOT_UPLOAD", "OTHER, REFUSED"})
  void itIsCompleteAndNothingOfItWorksAnyMore(String route, String from) {
    var opened = all.opened();
    clock.forward(Duration.ofMinutes(2));
    // Somebody else has the link, and a code is on its way to them.
    var colleague =
        new Opened(CLINIC, opened.request(), opened.token(), opened.link(), new HashMap<>());
    colleague.post("/code", Map.of("token", opened.token(), "codesSent", 1)).then().statusCode(200);
    knows(colleague);
    if (from.equals("SENT")) {
      all.setStatus(from);
    } else if (!from.equals("OPENED")) {
      // An email to Staff about it waits.
      var kind = from.equals("REFUSED") ? "CANNOT_SEND" : "NEEDS_HELP";
      opened
          .post("/answer", Map.of("kind", kind, "press", UUID.randomUUID()))
          .then()
          .statusCode(200);
    }
    clock.forward(Duration.ofMinutes(1));
    var page = all.page();
    assertThat(page.getString("status")).isEqualTo(from);
    assertThat(page.getString("arriving.telling")).isEqualTo("EMAIL");
    assertThat(page.getString("arriving.heldUntil")).isNull();
    assertThat(page.getMap("otherArrival")).isNull();
    helper.asAdministrator("TRUNCATE core.history");

    assertDone(press(form(page, route)));

    assertThat(all.status()).isEqualTo("COMPLETE");
    assertThat(arrival()).isEqualTo(route + " t");
    // At once, and not only when somebody comes back.
    for (var rows :
        List.of(
            "core.link_visit WHERE grant_id = '%s'",
            "core.remembered_browser WHERE grant_id = '%s'",
            "core.access_code WHERE grant_id = '%s' AND ended_at IS NULL",
            "core.access_grant WHERE id = '%s' AND ended_at IS NULL")) {
      assertThat(all.count(rows.formatted(opened.link()))).as(rows).isEqualTo("0");
    }
    assertOpensNothing(opened, "STOPPED");
    assertOpensNothing(colleague, "STOPPED");
    // The typed Reference has the same answer as always, and no code leaves for it.
    helper.asAdministrator("UPDATE core.access_code SET made_at = made_at - interval '2 hours'");
    Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .contentType("application/json")
        .body(Map.of("reference", CLINIC.reference(), "press", UUID.randomUUID()))
        .post("/api/visitor/references/ask")
        .then()
        .statusCode(200);
    references.runDue();

    assertThat(all.history(STATUS))
        .singleElement()
        .asString()
        .contains("PERSON", "\"CHOICE\": \"" + route + '"', '"' + from + '"', "\"COMPLETE\"");
    assertThat(all.outside()).containsExactly("REQUEST_ARRIVED " + opened.request());
    var after = all.page();
    assertThat(after.getString("told")).isEqualTo("WAITING");
    assertThat(after.getMap("arriving")).isNull();
    assertThat(after.getMap("stop")).isNull();
    assertThat(after.getMap("reopening")).isNull();
    assertThat(after.getMap("confirmed")).isNull();
    assertThat(after.getBoolean("filesDeleted")).isFalse();
    assertThat(after.getString("otherArrival.route")).isEqualTo(route);
    assertThat(after.getString("otherArrival.at")).isEqualTo(after.getString("since"));
    assertThat(after.getString("otherArrival.by")).isNotBlank();
    // The newest can be that the Patient is emailed.
    assertThat(after.getList("history.findAll { it.route != null }.route")).containsExactly(route);

    // Of everything that waited, only this leaves, and it is the last that the Old Practice gets.
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
    assertThat(all.page().getString("told")).isEqualTo("EMAILED");
    SentEmails.clear();
    for (var day = 0; day < 60; day++) {
      clock.forward(Duration.ofDays(1));
      reminders.runDue();
      deadlines.run(PracticeScope.of(all.practice().id()), clock.instant());
      emails.sendDue();
    }
    assertThat(ReceivedFiles.sent()).isEmpty();
    assertThat(arrival()).isEqualTo(route + " t");
  }

  // UNSENT, RECEIVED, CLOSED

  /** Each status straight at the server, and the page offers it in the same ones. */
  @ParameterizedTest
  @EnumSource(Status.class)
  void onlyWhatWasSentAndIsNotHereCanArrive(Status status) {
    all.setStatus(status.name());
    helper.asAdministrator(
        "UPDATE transfers.request SET sent_to = NULL, sent_mark = NULL WHERE status = 'READY_TO_SEND'");
    var page = all.page();
    var refusal =
        switch (status) {
          case SENT, OPENED, CANNOT_UPLOAD, REFUSED, BEING_CHECKED -> null;
          case RECEIVED -> "request-received";
          case WAITING_FOR_SIGNATURE,
              NEW_FROM_WEBSITE,
              READY_TO_SEND,
              NOT_COLLECTED,
              COMPLETE,
              CLOSED ->
              "request-changed";
        };
    assertThat(page.getMap("arriving") != null).isEqualTo(refusal == null);
    if (refusal == null) {
      assertDone(press(form(page, "PAPER")));
      assertThat(arrival()).isEqualTo("PAPER t");
    } else {
      assertChangesNothing(form(page, "PAPER"), 409, refusal);
      // Nor does it help to say that the page showed something else.
      var body = form(page, "PAPER");
      body.put("status", "OPENED");
      assertChangesNothing(body, 409, refusal);
    }
  }

  /** Both status tables allow it, and what the page said is as it would be after sending. */
  @ParameterizedTest
  @EnumSource(names = {"WAITING_FOR_SIGNATURE", "NEW_FROM_WEBSITE", "READY_TO_SEND"})
  void onlyCanArriveRefusesWhatWasNeverSent(Status status) {
    all.setStatus(status.name());
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator("UPDATE transfers.request SET sent_to = NULL, sent_mark = NULL");
    helper.asAdministrator("DELETE FROM core.email");
    var body = form(all.page(), "PAPER");
    body.put("telling", "NOBODY");
    if (status != Status.READY_TO_SEND) {
      body.put("status", "SENT");
    }
    assertChangesNothing(body, 409, "request-changed");
  }

  /** Also when nobody can confirm what came, because it has a virus. */
  @Test
  void whatIsHereWithAVirusHasArrivedToo() {
    all.findVirus(all.receive(1).getFirst());
    assertChangesNothing(form(all.page(), "PAPER"), 409, "request-received");
  }

  // REOPENED

  @Test
  void oneThatExpiredIsOpenedAgainAndThenRecorded() {
    close(ClosedReason.EXPIRED);
    assertThat(all.page().getMap("arriving")).isNull();
    reopen();
    assertThat(all.status()).isEqualTo("READY_TO_SEND");
    // Nobody has told the Old Practice that the time was over.
    assertThat(all.page().getString("arriving.telling")).isEqualTo("EMAIL");
    clock.forward(Duration.ofSeconds(1));
    assertDone(arrive("USB"));
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
    assertOpensNothing(all.opened(), "STOPPED");
    assertRefused(
        postIn(
            all.session(),
            path("reopen"),
            Map.of(
                "pressedBy", all.admin().email(), "since", helper.sinceOf(all.opened().request()))),
        409,
        "request-changed");
  }

  /** Each link is told of only one end. */
  @Test
  void whoWasToldOfAnEndBeforeHearsNothingMore() throws Exception {
    assertDone(toStop("close").call());
    assertThat(leaving()).singleElement();
    reopen();
    var page = all.page();
    assertThat(page.getString("arriving.telling")).isEqualTo("NOBODY");
    var body = form(page, "PAPER");
    body.put("telling", "EMAIL");
    assertChangesNothing(body, 409, "request-changed");
    assertThat(page.getString("arriving.earlier")).isEqualTo("EMAILED");
    assertDone(arrive("PAPER"));
    assertThat(arrivedEmails()).isEmpty();
    assertThat(leaving()).isEmpty();
    assertToldOfTheEnd("EMAILED");
  }

  private void assertToldOfTheEnd(String told) {
    var page = all.page();
    assertThat(page.getString("status")).isEqualTo("COMPLETE");
    assertThat(page.getString("told")).isEqualTo(told);
    assertThat(page.getBoolean("otherArrival.toldOfEnd")).isTrue();
  }

  /** The email about that end goes on waiting, and it is the only one. */
  @Test
  void anEmailAboutTheEndBeforeThatStillWaitsIsShownAndLeaves() throws Exception {
    assertDone(toStop("close").call());
    reopen();
    var page = all.page();
    assertThat(page.getString("arriving.telling")).isEqualTo("NOBODY");
    assertThat(page.getString("arriving.earlier")).isEqualTo("WAITING");
    assertDone(arrive("PAPER"));
    assertToldOfTheEnd("WAITING");
    assertThat(leaving())
        .singleElement()
        .satisfies(email -> assertThat(email.subject()).endsWith("has ended"));
    assertToldOfTheEnd("EMAILED");
  }

  /** Whoever had to phone before the press still reads it afterwards, with the number. */
  @Test
  void whoHadToPhoneAfterTheEndBeforeStillReadsIt() throws Exception {
    practices.replaceAddress(
        all.practice(), CLINIC.entry(), remember("another.way@clinic.example"));
    assertDone(toStop("close").call());
    assertThat(all.page().getString("told")).isEqualTo("NOT_TOLD");
    reopen();
    var page = all.page();
    assertThat(page.getString("arriving.telling")).isEqualTo("NOBODY");
    assertThat(page.getString("arriving.earlier")).isEqualTo("NOT_TOLD");
    assertDone(arrive("PAPER"));
    assertToldOfTheEnd("NOT_TOLD");
  }

  /** The newest link never left, and the one before it did. */
  private void askWithoutTheEmailLeaving() {
    emails.sendDue();
    askForMore();
    assertThat(all.status()).isEqualTo("SENT");
  }

  @ParameterizedTest
  @CsvSource({"PHONE_EARLIER, NOT_TOLD", "PHONE_UNSURE, UNSURE"})
  void afterAnEarlierEndThePageStillSaysToPhone(String telling, String told) throws Exception {
    if (telling.equals("PHONE_EARLIER")) {
      all.confirm(all.downloaded(1)).then().statusCode(204);
      askWithoutTheEmailLeaving();
    } else {
      all.setStatus("SENT");
      helper.asAdministrator("TRUNCATE core.history");
      helper.asAdministrator(
          """
          UPDATE core.email SET state = 'FAILED', tries = 1, refused_tries = 0, message_id = NULL,
            report = NULL WHERE template = 'REQUEST'\
          """);
    }
    assertThat(all.page().getString("stop.telling")).isEqualTo(telling);
    assertDone(toStop("close").call());
    assertThat(all.page().getString("told")).isEqualTo(told);
    reopen();
    var page = all.page();
    assertThat(page.getString("arriving.telling")).isEqualTo(telling);
    assertThat(page.getString("arriving.earlier")).isNull();
    assertDone(arrive("PAPER"));
    assertThat(leaving()).isEmpty();
    assertToldOfTheEnd(told);
  }

  /** It was sent, and nothing of that ever left. */
  @Test
  void whoNeverGotItHearsNothing() throws Exception {
    all.setStatus("SENT");
    helper.asAdministrator("TRUNCATE core.history");
    helper.asAdministrator("DELETE FROM core.email");
    assertDone(toStop("close").call());
    reopen();
    var page = all.page();
    assertThat(page.getString("arriving.telling")).isEqualTo("NOBODY");
    assertThat(page.getString("arriving.earlier")).isNull();
    assertDone(arrive("PAPER"));
    assertThat(leaving()).isEmpty();
    assertThat(all.page().getString("told")).isNull();
  }

  // ONCE_FOR_EACH_LINK

  /** It heard of the first arrival, and nothing with a newer link has left since. */
  @Test
  void theSameLinkIsToldOfItOnlyOnce() {
    assertDone(arrive("PAPER"));
    askWithoutTheEmailLeaving();
    var page = all.page();
    assertThat(page.getString("arriving.telling")).isEqualTo("NOBODY");
    assertThat(page.getString("arriving.earlier")).isEqualTo("EMAILED");
    assertDone(arrive("USB"));
    assertThat(arrivedEmails()).isEqualTo("SENT");
    assertThat(leaving()).isEmpty();
    page = all.page();
    assertThat(page.getString("told")).isEqualTo("EMAILED");
    assertThat(page.getBoolean("otherArrival.toldOfEnd")).isFalse();
  }

  @Test
  void nobodyPhonesWhoeverStillKnowsThatNothingIsNeeded() throws Exception {
    assertDone(arrive("PAPER"));
    askWithoutTheEmailLeaving();
    assertThat(all.page().getString("stop.telling")).isEqualTo("NOBODY");
    assertDone(toStop("withdraw").call());
    assertThat(leaving()).isEmpty();
    assertThat(all.page().getString("told")).isNull();
  }

  /** The first news was taken away before it left, or it came back. So nobody has heard it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whoNeverHeardTheFirstNewsIsPhoned(boolean hasLeft) {
    assertDone(arrive("PAPER"));
    if (hasLeft) {
      emails.sendDue();
      helper.asAdministrator(
          "UPDATE core.email SET report = 'RETURNED' WHERE template = 'REQUEST_ARRIVED'");
    }
    askForMore();
    assertThat(all.page().getString("arriving.telling")).isEqualTo("PHONE_EARLIER");
    assertDone(arrive("USB"));
    assertThat(leaving()).isEmpty();
    assertThat(all.page().getString("told")).isEqualTo("NOT_TOLD");
  }

  /** What was asked for since has left, so what it heard before isn't so any more. */
  @Test
  void anOldNewsIsNoneForANewerLink() {
    assertDone(arrive("PAPER"));
    var again = askAndOpen();
    all.confirm(all.receive(again, 1).stream().peek(all::download).toList()).then().statusCode(204);
    askWithoutTheEmailLeaving();
    assertThat(all.page().getString("arriving.telling")).isEqualTo("PHONE_EARLIER");
    assertDone(arrive("USB"));
    assertThat(leaving()).isEmpty();
    assertThat(all.page().getString("told")).isEqualTo("NOT_TOLD");
  }

  /** The ID of an email says its millisecond, so this is as near as the two can come. */
  @Test
  void anOldNewsIsNoneForALinkOfTheNextMillisecond() {
    assertDone(arrive("PAPER"));
    emails.sendDue();
    clock.forward(Duration.ofMillis(1));
    assertDone(postIn(all.session(), path("more-files"), askingForMore()));
    requests.openNewest(all.opened());
    assertThat(all.page().getString("arriving.telling")).isEqualTo("EMAIL");
    assertDone(arrive("USB"));
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
    assertThat(all.page().getString("told")).isEqualTo("EMAILED");
  }

  private void isTakenByAWorker() {
    helper.asAdministrator(
        "UPDATE core.email SET tries = 1, due_at = '%s' WHERE template = 'REQUEST_ARRIVED'"
            .formatted(clock.instant().plusSeconds(90)));
  }

  /** A worker had the first one, and the second arrival doesn't bring it back to life. */
  @Test
  void anOldNewsNeverLeavesAfterAnotherArrival() {
    assertDone(arrive("PAPER"));
    isTakenByAWorker();
    askForMore();
    requests.openNewest(all.opened());
    assertDone(arrive("USB"));
    assertThat(arrivedEmails()).isEqualTo("WAITING WAITING");
    clock.forward(Duration.ofMinutes(5));
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
    assertThat(all.page().getString("told")).isEqualTo("EMAILED");
    assertThat(all.history("ENDED_EMAIL_NOT_DELIVERED")).isEmpty();
  }

  /** It was asked for at another address since, so the old one isn't where it goes now. */
  @Test
  void anOldNewsNeverLeavesToAnotherAddress() {
    assertDone(arrive("PAPER"));
    isTakenByAWorker();
    practices.replaceAddress(
        all.practice(), CLINIC.entry(), remember("another.way@clinic.example"));
    askForMore();
    assertThat(all.page().getString("arriving.telling")).isEqualTo("NOBODY");
    assertDone(arrive("USB"));
    clock.forward(Duration.ofMinutes(5));
    assertThat(leaving()).isEmpty();
    assertThat(all.page().getString("told")).isEqualTo("NOT_TOLD");
    assertThat(all.history("ENDED_EMAIL_NOT_DELIVERED")).hasSize(1);
  }

  // RUNNING, DRAFT, OLD_PAGE

  /** Files that are being checked are deleted, whatever the checks say of them, before or after. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void filesThatAreBeingCheckedAreDeleted(boolean havePassed) {
    var old = form(all.page(), "USB");
    var file = send(all.opened());
    if (havePassed) {
      sender.check(file, Compared.MATCHED);
    }
    clock.forward(Duration.ofMinutes(1));
    // That page never said that files are deleted.
    assertChangesNothing(old, 409, "request-changed");
    assertDone(arrive("USB"));
    assertThat(all.page().getBoolean("filesDeleted")).isTrue();
    assertThat(all.history("UNSENT_FILES_DELETED")).hasSize(1);
    if (!havePassed && !all.stateOf(file).isEmpty()) {
      sender.scan(file);
    }
    releases.runDue();
    clock.forward(Duration.ofHours(1));
    releases.runDue();
    assertThat(arrival()).isEqualTo("USB t");
    assertThat(all.count("transfers.delivery WHERE released_at IS NOT NULL")).isEqualTo("0");
    all.remove();
    all.assertNoCopyIsLeft();
    emails.sendDue();
    // Whoever sent them doesn't take them for the ones that the practice has.
    assertThat(ReceivedFiles.sent())
        .filteredOn(email -> email.subject().contains("nothing more"))
        .singleElement()
        .satisfies(email -> {
          assertThat(email.text())
              .contains(
                  "Files that you sent with the link weren't used and are deleted. You don't need to"
                      + " send them again.")
              .doesNotContain("\n\n\n", "{");
        });
    assertThat(ReceivedFiles.sent()).noneMatch(email -> email.subject().contains("arrived"));
  }

  /** They were taken back and sent again. Somebody has read only about the first time. */
  @Test
  void theWarningIsAboutTheseFilesAndNotAboutEarlierOnes() {
    var file = send(all.opened());
    var old = form(all.page(), "USB");
    clock.forward(Duration.ofMinutes(1));
    all.opened()
        .post(
            "/files/cancel", Map.of("sentAt", TestSender.files(all.opened()).getString("sent.at")))
        .then()
        .statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    TestSender.send(all.opened(), file).then().statusCode(200);
    assertThat(all.status()).isEqualTo("BEING_CHECKED");
    assertChangesNothing(old, 409, "request-changed");
    assertDone(arrive("USB"));
  }

  /** One that is finished and one that is only begun. Staff don't learn that there are any. */
  @Test
  void whatWasNotSentGoesTooAndNobodyHereLearnsOfIt() {
    var before = all.page();
    sender.upload(all.opened(), "1 " + ReceivedFiles.NAME);
    var begun =
        all.opened()
            .post(
                "/files/add",
                Map.of(
                    "press",
                    UUID.randomUUID(),
                    "name",
                    ReceivedFiles.NAME,
                    "size",
                    17,
                    "modified",
                    1));
    begun.then().statusCode(200);
    var part = "/files/" + begun.jsonPath().getString("file") + "/part";
    assertThat(store.count()).isPositive();
    var now = all.page();
    for (var what : List.of("status", "since", "arriving", "stop", "filesDeleted", "history")) {
      assertThat(now.<Object>get(what)).as(what).isEqualTo(before.get(what));
    }
    assertDone(press(form(before, "PAPER")));
    assertRefused(
        all.opened().post(part, Map.of("number", 1, "checksum", "0".repeat(64))),
        401,
        "not-signed-in");
    assertThat(all.page().getBoolean("filesDeleted")).isFalse();
    all.remove();
    all.assertNoCopyIsLeft();
    assertThat(store.count()).isZero();
  }

  /** Nobody presses twice because a colleague got an answer meanwhile that changes nothing. */
  @ParameterizedTest
  @ValueSource(strings = {"CANNOT_SEND", "NEEDS_HELP"})
  void anAnswerSinceThePageWasLoadedStopsNothing(String kind) {
    var old = form(all.page(), "PAPER");
    clock.forward(Duration.ofSeconds(1));
    all.opened()
        .post("/answer", Map.of("kind", kind, "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
    assertDone(press(old));
  }

  private Opened sendReopened() {
    var page = all.page();
    assertDone(
        postIn(
            all.session(),
            path("send"),
            Map.of(
                "pressedBy",
                all.admin().email(),
                "address",
                page.getString("sending.address"),
                "urgent",
                false,
                "version",
                page.getInt("sending.version"))));
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    return requests.openNewest(all.opened());
  }

  /** The Patient changed their mind, and an answer of the Old Practice doesn't undo that. */
  @ParameterizedTest
  @ValueSource(strings = {"withdraw", "close"})
  void aPageFromBeforeARefusalStillEndsIt(String what) throws Exception {
    all.setStatus("SENT");
    assertThat(all.page().getString("status")).isEqualTo("SENT");
    var old = toStop(what);
    all.setStatus("OPENED");
    clock.forward(Duration.ofMinutes(1));
    all.opened()
        .post("/answer", Map.of("kind", "CANNOT_SEND", "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
    assertThat(all.status()).isEqualTo("REFUSED");
    assertDone(old.call());
    assertThat(all.status()).startsWith("CLOSED");
  }

  /** That page said that the link has stopped already, and nothing of what this would delete. */
  @ParameterizedTest
  @ValueSource(strings = {"arrived", "withdraw", "close"})
  void aPageThatShowedRefusedEndsNoLinkThatWasSentSince(String what) throws Exception {
    all.opened()
        .post("/answer", Map.of("kind", "CANNOT_SEND", "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
    clock.forward(Duration.ofMinutes(1));
    assertThat(all.page().getString("status")).isEqualTo("REFUSED");
    var old = what.equals("arrived") ? toArrive("PAPER") : toStop(what);
    clock.forward(Duration.ofMinutes(1));
    var again = requests.sendAgain(all.practice(), all.opened(), all.address());
    var file = sender.upload(again, "1 " + ReceivedFiles.NAME);
    // What the Old Practice would hear is the same as on that page.
    assertThat(all.page().getString("stop.telling")).isEqualTo("EMAIL");
    var before = everything();
    assertRefused(old.call(), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
    assertThat(all.stateOf(file)).isNotEmpty();
    again.post("/request", null).then().statusCode(200);

    // Refused once more is another time, too.
    again
        .post("/answer", Map.of("kind", "CANNOT_SEND", "press", UUID.randomUUID()))
        .then()
        .statusCode(200);
    assertRefused(old.call(), 409, "request-changed");
    assertDone((what.equals("arrived") ? toArrive("PAPER") : toStop(what)).call());
  }

  /** Its time was over since, and somebody opened it again and sent it. */
  @Test
  void anOldPageSaysNothingAboutALinkThatWasSentSinceItExpired() {
    all.setStatus("SENT");
    var old = form(all.page(), "PAPER");
    clock.forward(Duration.ofMinutes(1));
    close(ClosedReason.EXPIRED);
    reopen();
    sendReopened();
    assertThat(all.page().getString("arriving.telling")).isEqualTo("EMAIL");
    assertChangesNothing(old, 409, "request-changed");
  }

  /** The same for a form that asks for more files: nothing new came, but the rest isn't missing. */
  @ParameterizedTest
  @ValueSource(strings = {"both", "since", "asked"})
  void anOldQuestionForMoreFilesAsksNobodyAgain(String old) {
    assertDone(arrive("PAPER"));
    clock.forward(Duration.ofMinutes(1));
    var first = askingForMore();
    askAndOpen();
    clock.forward(Duration.ofMinutes(1));
    assertDone(arrive("USB"));
    emails.sendDue();
    var body = askingForMore();
    if (!old.equals("asked")) {
      body.put("since", first.get("since"));
    }
    if (!old.equals("since")) {
      body.put("asked", first.get("asked"));
    }
    var before = everything();
    assertRefused(postIn(all.session(), path("more-files"), body), 409, "request-changed");
    assertThat(everything()).isEqualTo(before);
    assertDone(postIn(all.session(), path("more-files"), askingForMore()));
  }

  /** A colleague recorded it and asked for more, and it is at Opened as when this page was made. */
  @Test
  void anOldPageSaysNothingAboutWhatWasAskedSince() {
    var old = form(all.page(), "PAPER");
    assertDone(arrive("PAPER"));
    askAndOpen();
    assertThat(all.status()).isEqualTo("OPENED");
    assertChangesNothing(old, 409, "request-changed");
    assertDone(arrive("PAPER"));
  }

  // HELD, and what the practice has

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whileTheFirstFilesWaitForAnAnswerNothingIsRecorded(boolean areMoreBeingChecked) {
    var files = all.receive(2);
    clock.forward(Duration.ofDays(1));
    all.signInAgain();
    var again = askAndOpen();
    if (areMoreBeingChecked) {
      send(again);
    }
    var page = all.page();
    assertThat(page.getString("arriving.heldUntil"))
        .isNotNull()
        .isEqualTo(page.getString("rounds[0].deletedOn"));
    assertChangesNothing(form(page, "PAPER"), 409, "files-held");
    for (var file : files) {
      assertThat(all.stateOf(file)).isEqualTo("PASSED");
    }
    all.download(files.getFirst()).then().statusCode(200);
    again.post("/request", null).then().statusCode(200);

    // One with a virus counts for nothing, because nobody can confirm it anyway.
    all.findVirus(files.getFirst());
    assertChangesNothing(form(all.page(), "PAPER"), 409, "files-held");
    all.findVirus(files.getLast());
    assertThat(all.page().getString("arriving.heldUntil")).isNull();
    assertDone(arrive("PAPER"));
    // They go their own way.
    assertThat(files).allSatisfy(file -> assertThat(all.stateOf(file)).isEqualTo("PASSED"));
  }

  @Test
  void onceTheTimeOfTheFirstFilesIsOverItCanBeRecorded() {
    var files = all.receive(1);
    clock.forward(Duration.ofMinutes(1));
    askAndOpen();
    var end = all.endOf(files.getFirst());
    for (var before : List.of(Duration.ofDays(7), Duration.ofHours(26), Duration.ofSeconds(1))) {
      all.workAt(end.minus(before));
    }
    all.signInAgain();
    assertChangesNothing(form(all.page(), "PAPER"), 409, "files-held");
    // Their time is over, and the job hasn't come. The page says the same as the server.
    clock.stopAt(end.plusSeconds(1));
    assertThat(all.page().getString("arriving.heldUntil")).isNotNull();
    assertChangesNothing(form(all.page(), "PAPER"), 409, "files-held");
    all.workAt(end);
    all.signInAgain();
    assertThat(all.status()).isEqualTo("OPENED");
    assertDone(arrive("PAPER"));
  }

  /** The first round has a virus and the second one doesn't, or the other way round. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void oneFileThatSomebodyCanConfirmIsEnough(boolean isFirstBlocked) {
    var first = all.receive(1).getFirst();
    clock.forward(Duration.ofDays(1));
    all.signInAgain();
    var second = all.receive(askAndOpen(), 1).getFirst();
    clock.forward(Duration.ofDays(1));
    all.signInAgain();
    askAndOpen();
    all.findVirus(isFirstBlocked ? first : second);
    var page = all.page();
    assertThat(page.getString("arriving.heldUntil"))
        .isNotNull()
        .isEqualTo(page.getString("rounds[%d].deletedOn".formatted(isFirstBlocked ? 0 : 1)));
    assertChangesNothing(form(page, "PAPER"), 409, "files-held");
  }

  /**
   * Nobody could confirm it, so its time goes on, and the end of it says nothing of the Request.
   */
  @Test
  void aBlockedFileOfACompletedRequestGoesAndItStaysComplete() {
    var file = all.receive(1).getFirst();
    clock.forward(Duration.ofMinutes(1));
    var again = askAndOpen();
    all.findVirus(file);
    assertDone(arrive("PAPER"));
    assertThat(all.page().getList("rounds")).hasSize(1);
    assertThat(numbers.of(all.practice().id())).containsEntry(Route.PAPER, 1L);
    var end = all.endOf(file);
    for (var before : List.of(Duration.ofDays(7), Duration.ofHours(26), Duration.ofSeconds(1))) {
      all.workAt(end.minus(before));
    }
    assertThat(all.stateOf(file)).isEqualTo("PASSED");
    all.workAt(end.plus(Duration.ofDays(8)));
    all.signInAgain();
    assertThat(all.page().getList("rounds")).isEmpty();
    all.remove();
    all.assertNoCopyIsLeft();
    assertThat(arrival()).isEqualTo("PAPER t");
    assertOpensNothing(again, "STOPPED");
    assertThat(numbers.of(all.practice().id())).containsEntry(Route.PAPER, 1L);
  }

  /** The copies of what somebody confirmed go anyway. What says that they came stays. */
  @Test
  void whatThePracticeHasStaysUntouched() {
    var files = all.downloaded(2);
    all.confirm(files).then().statusCode(204);
    clock.forward(Duration.ofMinutes(1));
    var again = askAndOpen();
    send(again);
    var rows =
        "SELECT f::text FROM core.incoming_file f WHERE state = 'PASSED' UNION ALL"
            + " SELECT d::text FROM transfers.delivery d WHERE released_at IS NOT NULL ORDER BY 1";
    var before = helper.asAdministrator(rows);
    var downloads = all.download(files.getFirst()).statusCode();
    assertDone(arrive("PAPER"));
    assertThat(helper.asAdministrator(rows)).hasSize(1).isEqualTo(before);
    assertThat(all.download(files.getFirst()).statusCode()).isEqualTo(downloads);
  }

  // AFTER, SECOND_QUESTION, NOTICE

  /** The fifth criterion. Each round has its own end, and none is taken for the other. */
  @Test
  void afterwardsSomebodyCanStillAskForMore() {
    var first = all.opened();
    assertDone(arrive("PAPER"));
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
    assertThat(all.page().getMap("moreFiles")).isNotNull();

    var again = askAndOpen();
    var page = all.page();
    assertThat(page.getString("status")).isEqualTo("OPENED");
    assertThat(page.getMap("otherArrival")).isNull();
    assertThat(page.getString("told")).isNull();
    assertThat(page.getList("askedFiles.open")).isEqualTo(List.of(true));
    again.post("/request", null).then().statusCode(200);
    assertOpensNothing(first, "ENDED");

    // By post again. So the question is answered, and nobody is asked for anything any more.
    clock.forward(Duration.ofMinutes(1));
    assertDone(arrive("USB"));
    assertThat(all.page().getList("askedFiles.open")).isEqualTo(List.of(false));
    assertThat(arrival()).isEqualTo("USB t");
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
    assertOpensNothing(again, "STOPPED");
    assertOpensNothing(first, "STOPPED");

    // Only the newest question is open, and never again the one before it.
    var third = askAndOpen();
    assertThat(all.page().getList("askedFiles.open")).isEqualTo(List.of(true, false));
    var files = all.receive(third, 1);
    files.forEach(file -> all.download(file).then().statusCode(200));
    all.confirm(files).then().statusCode(204);

    // And this time it was "Right patient" that completed it.
    page = all.page();
    assertThat(page.getString("status")).isEqualTo("COMPLETE");
    assertThat(page.getMap("otherArrival")).isNull();
    assertThat(page.getString("confirmed.by")).isNotBlank();
    assertThat(page.getString("told")).isNull();
    assertThat(page.getString("history.find { it.to == 'COMPLETE' }.route")).isNull();
    assertThat(page.getList("history.route").stream().filter(route -> route != null))
        .isEqualTo(List.of("USB", "PAPER"));
    assertRefused(third.post("/request", null), 401, "not-signed-in");
    third.reopen().then().body("state", equalTo("ENDED")).body("visit", nullValue());
    assertThat(arrival()).isEqualTo("USB f");
    assertThat(numbers.of(all.practice().id()).values()).containsExactly(1L, 0L, 0L, 0L);
    assertThat(leaving()).noneMatch(email -> email.subject().contains("nothing more"));
  }

  /** Also when a worker had it at that moment, and it didn't leave. */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void whoIsAskedForMoreNeverHearsThatNothingIsNeeded(boolean isBeingSent) {
    assertDone(arrive("PAPER"));
    assertThat(arrivedEmails()).isEqualTo("WAITING");
    if (isBeingSent) {
      isTakenByAWorker();
    }
    SentEmails.clear();
    askForMore();
    assertThat(arrivedEmails()).isEqualTo(isBeingSent ? "WAITING" : "");
    emails.sendDue();
    clock.forward(Duration.ofMinutes(5));
    emails.sendDue();
    assertThat(people.others())
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains("We need more files"));
    assertThat(arrivedEmails()).doesNotContain("WAITING");
    assertThat(all.history("ENDED_EMAIL_NOT_DELIVERED")).isEmpty();
  }

  // The Patient (Story 5.9)

  /** Once, whatever comes after it, and no word of how it arrived. */
  @Test
  void thePatientHearsOnceThatItArrived() {
    var told = all.page();
    assertThat(told.getMap("arrival")).containsOnly(Map.entry("telling", "EMAIL"), READER);
    assertDone(arrive("USB"));
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
    assertThat(people.left())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(OpenedRequests.EMAIL);
          assertThat(email.text())
              .contains("have arrived. You don't need to do anything.")
              .doesNotContainIgnoringCase("usb", "another way", CLINIC.reference(), "http");
        });
    assertThat(all.page().getMap("arrival")).isNull();

    askForMore();
    assertThat(leaving()).singleElement();
    assertThat(people.left()).isEmpty();
    assertThat(all.page().getMap("arrival"))
        .containsOnly(Map.entry("telling", "TOLD_BEFORE"), READER);
    clock.forward(Duration.ofMinutes(1));
    assertDone(arrive("PAPER"));
    assertThat(leaving()).hasSize(1);
    assertThat(people.left()).isEmpty();
    assertThat(all.history("PERSON_EMAILED")).hasSize(1);
    assertThat(all.count("transfers.patient_call WHERE about = 'ARRIVED'")).isEqualTo("0");
  }

  /** As long as nothing can be recorded, the page doesn't say what somebody would hear of it. */
  @Test
  void nobodyReadsWhatThePatientWouldHearWhileFilesAreHeld() {
    all.receive(1);
    assertThat(all.page().getString("arrival.telling")).isEqualTo("EMAIL");
    askForMore();
    var page = all.page();
    assertThat(page.getString("arriving.heldUntil")).isNotNull();
    assertThat(page.getMap("arrival")).isNull();
  }

  // A link that is for a missing file only (Story 4.13)

  /**
   * At Received, the files that are here need "Right patient", so this isn't offered and changes
   * nothing, also while a missing file can still be added or is being checked.
   */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aLinkForAMissingFileChangesNothingAboutThat(boolean isBeingChecked) {
    var opened = all.opened();
    var first = withAMissingFile();
    if (isBeingChecked) {
      TestSender.sendMissing(opened, sender.upload(opened, "2 " + ReceivedFiles.NAME))
          .then()
          .statusCode(200);
    }
    var page = all.page();
    assertThat(page.getString("status")).isEqualTo("RECEIVED");
    assertThat(page.getInt("adding.files")).isEqualTo(isBeingChecked ? 1 : 0);
    assertThat(page.getMap("arriving")).isNull();
    assertChangesNothing(form(page, "USB"), 409, "request-received");
    opened.post("/files", null).then().statusCode(200);

    // Once somebody confirmed what is here, that link has ended, and nothing is left to record.
    all.download(first).then().statusCode(200);
    var body = all.press(all.admin(), List.of(first));
    if (isBeingChecked) {
      body.put("endsAdditions", page.getString("adding.sentAt"));
    }
    assertDone(all.confirm(body));
    var after = all.page();
    assertThat(after.getMap("arriving")).isNull();
    assertThat(after.getMap("otherArrival")).isNull();
    assertChangesNothing(form(after, "USB"), 409, "request-changed");
    assertRefused(opened.post("/files", null), 401, "not-signed-in");
  }

  /** One file is here, and another one was left out. Gives the first. */
  private String withAMissingFile() {
    var opened = all.opened();
    var first = sender.upload(opened, "0 " + ReceivedFiles.NAME);
    sender.sendWithout(opened, first, sender.upload(opened, "1 " + ReceivedFiles.NAME));
    releases.runDue();
    assertThat(all.status()).isEqualTo("RECEIVED");
    clock.forward(Duration.ofMinutes(1));
    return first;
  }

  // TWICE

  @Test
  void pressedTwiceItCountsOnce() {
    var body = form(all.page(), "PAPER");
    assertDone(press(body));
    clock.forward(Duration.ofMinutes(1));
    var before = everything();
    assertDone(press(body));
    assertThat(everything()).isEqualTo(before);
    body.put("route", "USB");
    assertChangesNothing(body, 409, "request-changed");
  }

  @ParameterizedTest
  @CsvSource({"PAPER, 204", "USB, 409"})
  void ofTwoPeopleAtOnceOneRecordsIt(String second, int status) throws Exception {
    var staff = practices.person(all.practice(), "STAFF");
    var answers = helper.whileLocked(HOLD, toArrive("PAPER"), toArrive(staff, second));
    assertDone(answers.get(0).get());
    assertThat(answers.get(1).get().statusCode()).isEqualTo(status);
    assertThat(arrival()).isEqualTo("PAPER t");
    assertThat(all.history(STATUS)).hasSize(1);
    assertThat(all.outside()).hasSize(1);
    assertThat(leaving()).hasSize(1);
  }

  // AT_ONCE

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void sendingAtTheSameMomentHasOneResult(boolean isSentFirst) throws Exception {
    var file = sender.upload(all.opened(), "1 " + ReceivedFiles.NAME);
    var confirmed = TestSender.confirmed(all.opened());
    Callable<Response> sends =
        () ->
            TestSender.send(
                all.opened(), UUID.randomUUID(), List.of(file), confirmed, TestSender.NAME);
    var arrives = toArrive("USB");
    if (isSentFirst) {
      var answers = helper.whileLocked(HOLD, sends, arrives);
      answers.get(0).get().then().statusCode(200);
      assertRefused(answers.get(1).get(), 409, "request-changed");
      assertThat(all.status()).isEqualTo("BEING_CHECKED");
      assertThat(all.stateOf(file)).isNotIn("", "REMOVING");
    } else {
      var answers = helper.whileLocked(HOLD, arrives, sends);
      assertDone(answers.get(0).get());
      assertRefused(answers.get(1).get(), 401, "not-signed-in");
      assertThat(arrival()).isEqualTo("USB t");
      all.remove();
      all.assertNoCopyIsLeft();
    }
  }

  /** Each change to this status waits at its very end, and holds everything by then. */
  private void stopAt(String status) {
    helper.asAdministrator(
        """
        CREATE FUNCTION transfers.invented_failure() RETURNS trigger LANGUAGE plpgsql
          AS $$ BEGIN PERFORM pg_advisory_xact_lock(48); RETURN NEW; END $$;
        CREATE TRIGGER invented_failure BEFORE UPDATE ON transfers.request
          FOR EACH ROW WHEN (NEW.status = '%s') EXECUTE FUNCTION transfers.invented_failure()\
        """
            .formatted(status));
  }

  /** What the practice has received is never deleted by it. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aReleaseAtTheSameMomentHasOneResult(boolean isReleasedFirst) throws Exception {
    var file = send(all.opened());
    sender.check(file, Compared.MATCHED);
    var arrives = toArrive("USB");
    Callable<Response> releasing =
        () -> {
          releases.runDue();
          return null;
        };
    stopAt(isReleasedFirst ? "RECEIVED" : "COMPLETE");
    if (isReleasedFirst) {
      var answers = helper.whileLocked(ReceivedFiles.END_OF_ALL, releasing, arrives);
      assertRefused(answers.get(1).get(), 409, "request-received");
      assertThat(all.status()).isEqualTo("RECEIVED");
      assertThat(all.stateOf(file)).isEqualTo("PASSED");
      all.failNoMore();
      all.download(file).then().statusCode(200);
      assertThat(arrivedEmails()).isEmpty();
    } else {
      var answers = helper.whileLocked(ReceivedFiles.END_OF_ALL, arrives, releasing);
      assertDone(answers.get(0).get());
      answers.get(1).get();
      assertThat(arrival()).isEqualTo("USB t");
      assertThat(all.count("transfers.delivery WHERE released_at IS NOT NULL")).isEqualTo("0");
      all.failNoMore();
      all.remove();
      all.assertNoCopyIsLeft();
    }
  }

  /** Whoever comes second hears that it has ended. */
  @ParameterizedTest
  @CsvSource({"withdraw, true", "withdraw, false", "close, true", "close, false"})
  void anEndByStaffAtTheSameMomentHasOneResult(String kind, boolean isEndFirst) throws Exception {
    var ends = toStop(kind);
    var arrives = toArrive("PAPER");
    var answers =
        isEndFirst
            ? helper.whileLocked(HOLD, ends, arrives)
            : helper.whileLocked(HOLD, arrives, ends);
    assertDone(answers.get(0).get());
    assertRefused(answers.get(1).get(), 409, isEndFirst ? "request-changed" : "request-ended");
    assertThat(all.status()).isEqualTo(isEndFirst ? "CLOSED" : "COMPLETE");
    assertThat(leaving()).hasSize(1);
    assertThat(all.outside()).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theEndOfTheTimeAtTheSameMomentHasOneResult(boolean isExpiredFirst) throws Exception {
    clock.forward(Duration.ofDays(60));
    all.signInAgain();
    var arrives = toArrive("PAPER");
    var end = clock.instant().plus(Duration.ofMinutes(1));
    Callable<Response> expires =
        () -> {
          deadlines.run(PracticeScope.of(all.practice().id()), end);
          return null;
        };
    var answers =
        isExpiredFirst
            ? helper.whileLocked(HOLD, expires, arrives)
            : helper.whileLocked(HOLD, arrives, expires);
    var answer = answers.get(isExpiredFirst ? 1 : 0).get();
    answers.get(isExpiredFirst ? 0 : 1).get();
    if (isExpiredFirst) {
      assertRefused(answer, 409, "request-changed");
      assertThat(all.page().getString("closedReason")).isEqualTo("EXPIRED");
    } else {
      assertDone(answer);
      assertThat(arrival()).isEqualTo("PAPER t");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aSuspensionAtTheSameMomentHasOneResult(boolean isSuspendedFirst) throws Exception {
    // The database refuses a stop from before its own time, which no test can stop.
    clock.forward(Duration.ofDays(3650));
    all.signInAgain();
    var superAdmin = helper.signedIn(helper.account());
    var arrives = toArrive("PAPER");
    Callable<Response> suspends =
        () ->
            postIn(
                superAdmin,
                "/api/staff/practices/%s/suspend".formatted(all.practice().id()),
                Map.of("reason", "An invented reason"));
    var answers =
        isSuspendedFirst
            ? helper.whileLocked(HOLD, suspends, arrives)
            : helper.whileLocked(HOLD, arrives, suspends);
    var answer = answers.get(isSuspendedFirst ? 1 : 0).get();
    answers.get(isSuspendedFirst ? 0 : 1).get().then().statusCode(200);
    if (isSuspendedFirst) {
      assertThat(answer.statusCode()).isIn(401, 403);
      assertThat(all.status()).isEqualTo("OPENED");
    } else {
      assertDone(answer);
    }
    // Nothing of a suspended practice leaves.
    assertThat(leaving()).noneMatch(email -> email.subject().contains("nothing more is needed"));
  }

  @Test
  void aSuspendedPracticeRecordsNothing() {
    var body = form(all.page(), "PAPER");
    all.suspend();
    assertChangesNothing(body, 403, "practice-suspended");
    all.endSuspension();
    assertDone(press(body));
  }

  /** What is here is worth recording, whatever the practice may begin. */
  @Test
  void withoutNewRequestsAndWithoutACheckItStillCounts() {
    practices.switchOff(all.practice());
    // Nobody has checked these yet, so the email says what was checked last.
    helper.asAdministrator("UPDATE core.practice SET name = 'Another Name', phone = '0255509999'");
    assertDone(arrive("PAPER"));
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
  }

  // As a whole or not at all

  @ParameterizedTest
  @CsvSource({
    "UPDATE, transfers.request",
    "UPDATE, core.incoming_file",
    "UPDATE, core.access_code",
    "DELETE, core.link_visit",
    "DELETE, core.remembered_browser",
    "UPDATE, core.access_grant",
    "INSERT, core.history",
    "INSERT, core.email",
    // The one to the Patient, after the one to the Old Practice.
    "INSERT, core.email WHEN NEW.template LIKE 'PERSON%'",
    "UPDATE, core.outside_counter",
    "INSERT, core.outside_entry"
  })
  void aFaultAtAnyStepKeepsEverythingAsItWas(String change, String where) {
    var table = where.split(" WHEN ", 2)[0];
    var when = where.contains(" WHEN ") ? where.split(" WHEN ", 2)[1] : "true";
    clock.forward(Duration.ofMinutes(2));
    var opened = all.opened();
    opened.post("/code", Map.of("token", opened.token(), "codesSent", 1)).then().statusCode(200);
    send(opened);
    var body = form(all.page(), "PAPER");
    var before = everything();
    all.fail(table, change, when);
    assertThat(press(body).statusCode()).isGreaterThanOrEqualTo(500);
    assertThat(everything()).isEqualTo(before);
    all.failNoMore();
    opened.post("/request", null).then().statusCode(200);
    assertDone(press(body));
    assertThat(all.outside()).containsExactly("REQUEST_ARRIVED " + opened.request());
    assertThat(arrivedEmails()).isEqualTo("WAITING");
  }

  /** In the order of all locks: whoever waits for one holds nothing that comes later. */
  @Test
  void everyLockIsTakenInItsOrder() throws Exception {
    send(all.opened());
    var body = form(all.page(), "PAPER");
    var request = all.opened().request();
    var locks =
        List.of(
            "SELECT id FROM core.practice WHERE id = '%s' FOR UPDATE"
                .formatted(all.practice().id()),
            """
            SELECT p.id FROM transfers.signing_pack p JOIN transfers.request r ON r.pack_id = p.id
            WHERE r.id = '%s' FOR UPDATE OF p\
            """
                .formatted(request),
            "SELECT id FROM transfers.request WHERE id = '%s' FOR UPDATE".formatted(request),
            "SELECT id FROM core.access_grant WHERE id = '%s' FOR UPDATE"
                .formatted(all.opened().link()),
            // Not what was sent itself: whoever changes that holds the Request first.
            """
            SELECT id FROM core.incoming_file WHERE subject_id = (SELECT id FROM transfers.delivery
              WHERE request_id = '%s') FOR UPDATE\
            """
                .formatted(request));
    // It gets as far as the last one each time, and then it can begin again.
    all.fail("core.outside_entry", "INSERT", "true");
    for (var place = 0; place < locks.size(); place++) {
      var later = locks.subList(place + 1, locks.size());
      helper.whileOneWaits(
          locks.get(place),
          () -> press(body).statusCode(),
          () -> {
            for (var lock : later) {
              assertThat(helper.asAdministrator(lock + " SKIP LOCKED")).as(lock).hasSize(1);
            }
          });
    }
    all.failNoMore();
    assertDone(press(body));
  }

  // What is sent, and who sends it

  /** Only the four words. Nobody can write a name there. */
  @Test
  void anotherWordIsNoRouteAndIsKeptNowhere() {
    var name = remember("Zelda Invented-Courier");
    for (var route : List.of(name, "", "usb", "POST")) {
      var body = form(all.page(), route);
      assertChangesNothing(body, 400, "bad-request");
    }
    for (var missing : List.of("route", "status", "since", "telling", "pressedBy")) {
      var body = form(all.page(), "PAPER");
      body.remove(missing);
      assertChangesNothing(body, 400, "bad-request");
    }
    assertThat(helper.placesOf(name)).isEmpty();
  }

  @Test
  void everybodyOfThePracticeMayRecordItAndNobodyElse() {
    var body = form(all.page(), "PAPER");
    var own = all.opened().request();
    practices.checkCompletely(all.stranger(), "0255501198");
    var theirs = practices.person(all.stranger(), "PRACTICE_ADMIN");
    var session = practices.sessionOf(theirs);
    var foreign = new HashMap<>(body);
    foreign.put("pressedBy", theirs.email());
    var nothing = UUID.randomUUID().toString();
    var strange =
        List.of(
            postIn(session, path(), foreign),
            postIn(session, all.path(all.stranger(), own, "arrived"), foreign),
            postIn(session, all.path(all.stranger(), nothing, "arrived"), foreign));
    for (var answer : strange) {
      assertRefused(answer, 404, "not-found");
      assertThat(answer.asString()).isEqualTo(strange.getLast().asString());
    }

    var superAdmin = helper.signedIn(helper.account());
    var admins = new HashMap<>(body);
    admins.put("pressedBy", SignInHelper.EMAIL);
    assertRefused(postIn(superAdmin, path(), admins), 404, "not-found");
    var entry = SignInHelper.startHelping(superAdmin, all.practice().id());
    assertRefused(
        SignInHelper.callHelping(superAdmin, entry, "POST", path(), admins), 404, "not-found");

    var staff = practices.person(all.practice(), "STAFF");
    body.put("pressedBy", staff.email());
    // From the page of somebody else.
    assertRefused(press(body), 404, "not-found");
    assertThat(all.status()).isEqualTo("OPENED");
    assertDone(postIn(practices.sessionOf(staff), path(), body));
  }

  /** The practice was free, and only the Request was held. */
  @Test
  void whoseSessionEndsInTheWaitRecordsNothing() throws Exception {
    var arrives = toArrive("PAPER");
    var before = everything();
    var answer =
        helper.whileOneWaits(
            "SELECT id FROM transfers.request WHERE id = '%s' FOR UPDATE"
                .formatted(all.opened().request()),
            arrives,
            () -> helper.asAdministrator("DELETE FROM core.session"));
    assertRefused(answer, 401, "not-signed-in");
    assertThat(everything()).isEqualTo(before);
  }

  /** The other order: it was allowed once everything was asked, and then it counts as a whole. */
  @Test
  void whoseSessionEndsAfterThatHasRecordedIt() throws Exception {
    var answer =
        helper.whileOneWaits(
            "SELECT id FROM core.access_grant WHERE id = '%s' FOR UPDATE"
                .formatted(all.opened().link()),
            toArrive("PAPER"),
            () -> helper.asAdministrator("DELETE FROM core.session"));
    assertDone(answer);
    assertThat(arrival()).isEqualTo("PAPER t");
    assertThat(all.outside()).containsExactly("REQUEST_ARRIVED " + all.opened().request());
    assertThat(leaving()).singleElement().satisfies(this::isTheNotice);
  }

  // NO_ADDRESS

  @Test
  void withoutTheAddressStaffAreToldToPhone() {
    var old = form(all.page(), "PAPER");
    practices.replaceAddress(
        all.practice(), CLINIC.entry(), remember("another.way@clinic.example"));
    assertThat(all.page().getString("arriving.telling")).isEqualTo("PHONE");
    // That page said that an email goes, so nobody would phone.
    assertChangesNothing(old, 409, "request-changed");
    assertDone(arrive("PAPER"));
    assertThat(arrivedEmails()).isEmpty();
    assertThat(leaving()).isEmpty();
    assertThat(all.page().getString("told")).isEqualTo("NOT_TOLD");
  }

  // RESTORED

  /** What the guide for a restore says to do with the last entry of the log. */
  @Test
  void theLogBringsAnOlderCopyToWhereItWas() {
    var request = all.opened().request();
    var copy =
        all.one(
            "SELECT to_jsonb(r)::text FROM transfers.request r WHERE id = '%s'".formatted(request));
    assertDone(arrive("USB"));
    assertThat(all.outside()).containsExactly("REQUEST_ARRIVED " + request);
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        DELETE FROM core.email;
        UPDATE transfers.request r SET (status, status_since, arrived_by, arrived_at, send_by) =
          (SELECT b.status, b.status_since, b.arrived_by, b.arrived_at, b.send_by
            FROM jsonb_populate_record(NULL::transfers.request, '%2$s') b) WHERE id = '%1$s';
        UPDATE core.access_grant SET ended_at = NULL, end_reason = NULL WHERE id = '%3$s'\
        """
            .formatted(request, copy, all.opened().link()));
    all.opened().reopen().then().body("state", equalTo("WORKS"));

    helper.asAdministrator(
        """
        UPDATE transfers.request SET status = 'COMPLETE', status_since = '%2$s',
          arrived_at = '%2$s', arrived_by = 'OTHER' WHERE id = '%1$s';
        UPDATE core.access_grant SET ended_at = '%2$s', end_reason = 'CHANGED' WHERE id = '%3$s';
        DELETE FROM core.link_visit WHERE grant_id = '%3$s';
        DELETE FROM core.remembered_browser WHERE grant_id = '%3$s'\
        """
            .formatted(request, clock.instant(), all.opened().link()));
    assertThat(arrival()).isEqualTo("OTHER t");
    assertOpensNothing(all.opened(), "STOPPED");
    assertThat(leaving()).isEmpty();
    assertThat(all.page().getString("otherArrival.route")).isEqualTo("OTHER");
    assertThat(all.page().getMap("moreFiles")).isNotNull();
  }

  /** Nobody can enter the link with what the browser remembers of another one. */
  @Test
  void aBrowserFromBeforeOpensNothingOfTheNewLink() {
    var old = all.opened();
    assertDone(arrive("PAPER"));
    var again = askAndOpen();
    var mixed =
        new Opened(old.asked(), old.request(), again.token(), again.link(), new LinkedHashMap<>());
    old.cookies()
        .forEach(
            (name, value) -> mixed.cookies().put(name.replace(old.link(), again.link()), value));
    assertRefused(mixed.post("/request", null), 401, "not-signed-in");
    assertRefused(mixed.post("/resume", Map.of("reopen", true)), 403, "link-refused");
  }
}
