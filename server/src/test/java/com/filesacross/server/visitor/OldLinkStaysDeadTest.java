package com.filesacross.server.visitor;

import static com.filesacross.server.testing.EmailedForm.RIGHT;
import static com.filesacross.server.testing.EmailedForm.give;
import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.LINK_BROWSER;
import static com.filesacross.server.testing.SignInHelper.LINK_VISIT;
import static com.filesacross.server.testing.Sites.VISITOR_HOST;
import static com.filesacross.server.testing.Sites.VISITOR_ORIGIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.history.Actor;
import com.filesacross.server.testing.EmailedForm;
import com.filesacross.server.testing.OpenedRequests.Opened;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.Sites;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestUploads;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.LinkDeadlines;
import com.filesacross.transfers.requests.ReferenceWork;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A Request that is open again brings nothing back to life that was sent before: not when Staff
 * open it, and not when they send it once more (Story 5.4).
 */
@ServerTest
class OldLinkStaysDeadTest {

  private static final Pattern CODE = Pattern.compile("\\b[0-9]{6}\\b");
  private static final byte[] CONTENT = "An invented record".getBytes(StandardCharsets.UTF_8);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TestUploads store;
  @Inject RemindedRequests all;
  @Inject EmailedForm emailed;
  @Inject EmailWorker emails;
  @Inject ReferenceWork references;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject LinkDeadlines deadlines;

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  private void end(Sent which, ClosedReason reason) {
    all.move(which.practice(), which.request(), Status.CLOSED, reason);
  }

  private void reopen(Sent which) {
    var answer = all.reopen(which);
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(204);
  }

  /** In the browser that had it open and was remembered, and in one that is new. */
  private void assertDead(Sent old, String code) {
    var link = old.link();
    var fresh =
        new Opened(
            link.asked(),
            link.request(),
            link.token(),
            link.link(),
            new LinkedHashMap<>(Map.of(LINK_BROWSER, remember(UUID.randomUUID() + "-invtok"))));
    // Without its visit, so that only being remembered is left.
    var remembered =
        new Opened(
            link.asked(),
            link.request(),
            link.token(),
            link.link(),
            new LinkedHashMap<>(link.cookies()));
    remembered.cookies().keySet().removeIf(name -> name.startsWith(LINK_VISIT));
    for (var browser : List.of(link, remembered, fresh)) {
      // Before the link itself, because opening a dead one ends every visit of it.
      for (var what : List.of("/request", "/signed-form", "/files", "/active")) {
        assertNotIn(browser.post(what, null));
      }
      assertNotIn(add(browser));
      assertNotIn(
          browser.post("/answer", Map.of("kind", "NEEDS_HELP", "press", UUID.randomUUID())));
      assertRefused(
          browser.post("/code", Map.of("token", link.token(), "codesSent", 1)),
          409,
          "link-changed");
      assertRefused(
          browser.post("/enter", Map.of("token", link.token(), "code", code, "remember", true)),
          409,
          "link-changed");
      assertRefused(browser.post("/resume", Map.of("reopen", true)), 403, "link-refused");
      var shown = browser.reopen();
      shown
          .then()
          .statusCode(200)
          .body("state", equalTo("ENDED"))
          .body("visit", nullValue())
          .body("codeOpen", equalTo(false));
    }
  }

  /** As whoever never came in. */
  private static void assertNotIn(Response answer) {
    assertRefused(answer, 401, "not-signed-in");
  }

  private static void assertRefused(Response answer, int status, String code) {
    assertThat(answer.statusCode()).as(answer.asString()).isEqualTo(status);
    answer.then().body("code", equalTo(code));
  }

  private static Response add(Opened browser) {
    return browser.post(
        "/files/add",
        Map.of("press", UUID.randomUUID(), "name", "a.pdf", "size", CONTENT.length, "modified", 1));
  }

  /** A code that left, and that nobody has used. */
  private String unusedCode(Sent which) {
    clock.forward(Duration.ofMinutes(2));
    var link = which.link();
    var sent = link.reopen().jsonPath().getInt("codesSent");
    link.post("/code", Map.of("token", link.token(), "codesSent", sent)).then().statusCode(200);
    SentEmails.clear();
    emails.sendDue();
    return SentEmails.codeIn(SentEmails.all().getLast());
  }

  /** The codes that leave after somebody typed the Reference. */
  private int codesFor(String reference) {
    Sites.on(VISITOR_HOST)
        .header("Origin", VISITOR_ORIGIN)
        .header("X-Forwarded-For", helper.otherAddress())
        .cookies(Map.of(LINK_BROWSER, remember(UUID.randomUUID() + "-invtok")))
        .contentType("application/json")
        .body(Map.of("reference", reference, "press", UUID.randomUUID()))
        .post("/api/visitor/references/ask")
        .then()
        .statusCode(200);
    SentEmails.clear();
    references.runDue();
    emails.sendDue();
    // Nothing else is waiting, so each of them has a code.
    SentEmails.all().forEach(SentEmails::codeIn);
    return SentEmails.all().size();
  }

  @ParameterizedTest
  @EnumSource(names = {"EXPIRED", "CLOSED_BY_STAFF"})
  void nothingOfTheOldLinkWorksAgain(ClosedReason reason) {
    all.begin();
    var old = all.opened();
    var code = unusedCode(old);
    end(old, reason);
    emails.sendDue();
    var reference = old.link().asked().reference();

    reopen(old);
    assertDead(old, code);
    assertThat(codesFor(reference)).isZero();
    // Nor does it get more time.
    assertThat(all.extend(old, 0, "2027-03-24").statusCode()).isEqualTo(409);

    clock.forward(Duration.ofMinutes(1));
    var again = all.sendReopened(old);
    assertDead(old, code);
    again.link().reopen().then().body("state", equalTo("WORKS"));
    // The old code isn't one for the new link, and an old cookie opens nothing of it.
    var mixed =
        new Opened(
            old.link().asked(),
            old.request(),
            again.link().token(),
            again.link().link(),
            new LinkedHashMap<>());
    // Each is named after its link, so somebody must have given them the other name.
    old.link()
        .cookies()
        .forEach((name, value) ->
            mixed.cookies().put(name.replace(old.link().link(), again.link().link()), value));
    assertThat(mixed.cookies()).containsKey(LINK_VISIT + again.link().link());
    assertNotIn(mixed.post("/request", null));
    assertRefused(mixed.post("/resume", Map.of("reopen", true)), 403, "link-refused");
    mixed.reopen().then().body("state", equalTo("WORKS")).body("visit", nullValue());
    assertRefused(
        mixed.post("/enter", Map.of("token", again.link().token(), "code", code, "remember", true)),
        422,
        "code-too-old");
    all.openAgain(again);
    again.link().post("/request", null).then().statusCode(200);
    assertDead(old, code);
    // Whoever types the Reference now comes to the new link. The codes of both links count
    // together, so it has to wait for an hour.
    clock.forward(Duration.ofMinutes(61));
    assertThat(codesFor(reference)).isEqualTo(1);

    // And each one before it stays dead after the next round too.
    end(again, reason);
    reopen(old);
    assertDead(old, code);
    assertDead(again, code);
  }

  /** A browser at the page where somebody types the Reference. */
  private record Typing(String reference, Map<String, String> cookies) {

    private Response call(String what, Map<String, Object> more, String from) {
      var body = new LinkedHashMap<String, Object>(more);
      body.put("reference", reference);
      var answer =
          Sites.on(VISITOR_HOST)
              .header("Origin", VISITOR_ORIGIN)
              .header("X-Forwarded-For", from)
              .cookies(cookies)
              .contentType("application/json")
              .body(body)
              .post("/api/visitor/references/" + what);
      answer.getCookies().forEach((name, value) -> cookies.put(name, remember(value)));
      return answer;
    }
  }

  private String codeFor(Typing browser) {
    browser
        .call("ask", Map.of("press", UUID.randomUUID()), helper.otherAddress())
        .then()
        .statusCode(200)
        .body("link", nullValue());
    SentEmails.clear();
    references.runDue();
    emails.sendDue();
    assertThat(SentEmails.all()).hasSize(1);
    return SentEmails.codeIn(SentEmails.all().getFirst());
  }

  private Response enter(Typing browser, String code) {
    return browser.call("enter", Map.of("code", code, "remember", false), helper.otherAddress());
  }

  /** Somebody typed the Reference before the end, and comes with that code afterwards. */
  @ParameterizedTest
  @EnumSource(names = {"EXPIRED", "CLOSED_BY_STAFF"})
  void aCodeForTheTypedReferenceOpensOnlyItsOwnLink(ClosedReason reason) {
    all.begin();
    var old = all.opened();
    var reference = old.link().asked().reference();
    var typing =
        new Typing(
            reference,
            new LinkedHashMap<>(Map.of(LINK_BROWSER, remember(UUID.randomUUID() + "-invtok"))));
    var known = new Typing(reference, new LinkedHashMap<>(old.link().cookies()));
    clock.forward(Duration.ofMinutes(2));
    var code = codeFor(typing);
    end(old, reason);
    reopen(old);
    assertRefused(enter(typing, code), 422, "wrong-code");
    assertOpensNothing(known);

    var again = all.sendReopened(old);
    assertRefused(enter(typing, code), 422, "wrong-code");
    // It was let in by the old link, and that says nothing about the new one.
    assertOpensNothing(known);

    clock.forward(Duration.ofMinutes(61));
    enter(typing, codeFor(typing))
        .then()
        .statusCode(200)
        .body("link", equalTo(again.link().link()));
  }

  private void assertOpensNothing(Typing browser) {
    browser
        .call("ask", Map.of("press", UUID.randomUUID()), helper.otherAddress())
        .then()
        .statusCode(200)
        .body("link", nullValue());
    references.runDue();
    helper.asAdministrator("DELETE FROM core.email WHERE state = 'WAITING'");
  }

  /** Somebody asked for a code, and it hadn't left when the Request ended. */
  @ParameterizedTest
  @EnumSource(names = {"EXPIRED", "CLOSED_BY_STAFF"})
  void aCodeThatWaitedNeverLeaves(ClosedReason reason) {
    all.begin();
    var old = all.opened();
    clock.forward(Duration.ofMinutes(2));
    var sent = old.link().reopen().jsonPath().getInt("codesSent");
    old.link()
        .post("/code", Map.of("token", old.link().token(), "codesSent", sent))
        .then()
        .statusCode(200);
    SentEmails.clear();
    end(old, reason);
    reopen(old);
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> CODE.matcher(email.text()).find());
    all.sendReopened(old);
    emails.sendDue();
    assertThat(SentEmails.all()).singleElement().satisfies(SentEmails::tokenIn);
  }

  /** One that was replaced before the end, by another address, is dead as well. */
  @Test
  void aLinkThatWasReplacedBeforeTheEndStaysDead() {
    all.begin();
    var first = all.opened();
    all.isAboutToBeSentAgain(first);
    all.move(first, Status.SENT);
    first.link().reopen().then().body("state", equalTo("ENDED"));
    end(first, ClosedReason.CLOSED_BY_STAFF);
    reopen(first);
    assertDead(first, "012345");
    all.sendReopened(first);
    assertDead(first, "012345");
  }

  /**
   * FINISHING: the time of the old link is over and it has ended, and the new round has files. Then
   * nobody finishes or sends them with the old one.
   */
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theOldLinkFinishesNothingOfTheNewRound(boolean isOver) throws Exception {
    all.begin();
    store.clear();
    var old = all.opened();
    upload(old.link());
    var end = all.endOf(old);
    if (isOver) {
      clock.stopAt(end.minus(Duration.ofMinutes(30)));
      all.openAgain(old);
      upload(old.link());
      clock.stopAt(end.plus(Duration.ofMinutes(5)));
      old.link().reopen().then().body("state", equalTo("WORKS"));
    }
    end(old, ClosedReason.CLOSED_BY_STAFF);
    // What was there is gone with the end.
    assertThat(files()).isEqualTo("0");
    reopen(old);
    old.link().reopen().then().body("state", equalTo("ENDED"));

    var again = all.sendReopened(old);
    all.openAgain(again);
    var file = upload(again.link());
    assertNotIn(send(old.link(), file));
    assertNotIn(old.link().post("/files/" + file + "/finish", null));
    assertDead(old, "012345");
    assertThat(files()).isEqualTo("1");
    assertThat(all.statusOf(again)).isEqualTo("OPENED");
    send(again.link(), file).then().statusCode(200);
  }

  /**
   * The time of the link is over, but what somebody began before can still be finished. So the job
   * doesn't close it yet, and nobody is offered to open it again.
   */
  @Test
  void whileFilesAreBeingFinishedThereIsNothingToOpen() throws Exception {
    all.begin();
    store.clear();
    var which = all.opened();
    var end = all.endOf(which);
    clock.stopAt(end.minus(Duration.ofMinutes(5)));
    all.openAgain(which);
    upload(which.link());
    clock.stopAt(end.plus(Duration.ofMinutes(5)));
    deadlines.run(PracticeScope.of(which.practice().id()), clock.instant());
    assertThat(all.statusOf(which)).isEqualTo("OPENED");
    assertThat(all.page(which).getString("reopening")).isNull();
    assertRefused(all.reopen(which), 409, "request-changed");
  }

  private String files() {
    return all.ask("SELECT count(*) FROM core.incoming_file WHERE state <> 'REMOVING'");
  }

  private String upload(Opened browser) throws Exception {
    clock.forward(Duration.ofMillis(1));
    var added = add(browser);
    added.then().statusCode(200);
    var file = added.jsonPath().getString("file");
    var sum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(CONTENT));
    var signed = browser.post("/files/" + file + "/part", Map.of("number", 1, "checksum", sum));
    signed.then().statusCode(200);
    assertThat(store.put(signed.jsonPath().getString("address"), CONTENT)).isTrue();
    browser.post("/files/" + file + "/finish", null).then().statusCode(204);
    return file;
  }

  private static Response send(Opened browser, String file) {
    return browser.post(
        "/send",
        Map.of(
            "press", UUID.randomUUID(),
            "files", List.of(file),
            "confirmedFiles", List.of(),
            "name", "Rita Receptionist",
            "kind", "FULL"));
  }

  /** The emailed form of a pack with nothing left to sign ended for good (7.1). */
  @Test
  void anEmailedFormStaysEndedWhenItsRequestIsOpenedAgain() {
    emailed.prepare();
    var token = emailed.link();
    var open = emailed.open(token);
    var requests = emailed.requests();
    for (var request : requests) {
      move(request, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    }
    give(null, token, RIGHT).then().statusCode(403).body("code", equalTo("link-refused"));

    for (var request : requests) {
      clock.forward(Duration.ofSeconds(1));
      move(request, Status.WAITING_FOR_SIGNATURE, null);
      give(null, token, RIGHT).then().statusCode(403).body("code", equalTo("link-refused"));
      open.look().then().statusCode(401);
      open.call("sign", EmailedForm.Open.drawn("invented")).then().statusCode(401);
    }
    // A new one works, and the old one stays ended beside it.
    var next = emailed.link();
    give(null, next, RIGHT).then().statusCode(200);
    give(null, token, RIGHT).then().statusCode(403).body("code", equalTo("link-refused"));
  }

  private void move(String request, Status to, ClosedReason reason) {
    transactions.run(
        PracticeScope.of(emailed.both().one().id()),
        connection -> {
          lifecycle.change(
              connection, Actor.person(emailed.staff().id()), UUID.fromString(request), to, reason);
          return null;
        });
  }
}
