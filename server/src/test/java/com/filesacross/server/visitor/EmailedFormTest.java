package com.filesacross.server.visitor;

import static com.filesacross.server.testing.EmailedForm.BORN;
import static com.filesacross.server.testing.EmailedForm.NAME;
import static com.filesacross.server.testing.EmailedForm.PATIENT_EMAIL;
import static com.filesacross.server.testing.EmailedForm.PRACTICE_LOCK;
import static com.filesacross.server.testing.EmailedForm.PRACTICE_PHONE;
import static com.filesacross.server.testing.EmailedForm.RIGHT;
import static com.filesacross.server.testing.EmailedForm.SIGNER;
import static com.filesacross.server.testing.EmailedForm.WRONG;
import static com.filesacross.server.testing.EmailedForm.give;
import static com.filesacross.server.testing.EmailedForm.visit;
import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.deleteIn;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.access.Grants;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.history.Actor;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.DoubleEntries;
import com.filesacross.server.testing.EmailedForm;
import com.filesacross.server.testing.EmailedForm.Open;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.EntryMoves;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Somebody opens a form at home with the link in an email and a date of birth (Story 7.1). Whoever
 * holds the link can be a stranger until that date is right.
 */
@ServerTest
class EmailedFormTest {

  private static final String LINK_LOCK = "SELECT 1 FROM core.access_grant FOR UPDATE";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailedForm emailed;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject EntryMoves moves;
  @Inject Grants grants;
  @Inject CleanUp cleanUp;
  @Inject EmailWorker emails;
  @Inject DoubleEntries entries;

  private String token;

  @BeforeEach
  void aFormThatWasEmailed() {
    emailed.prepare();
    token = emailed.link();
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString())
        .doesNotContain("Zo", "1961", "Invented", "Shared", PATIENT_EMAIL, SIGNER, PRACTICE_PHONE);
    assertThat(answer.getCookies()).isEmpty();
  }

  private void inPractice(Work work) {
    transactions.run(
        PracticeScope.of(emailed.both().one().id()),
        connection -> {
          work.run(connection);
          return null;
        });
  }

  private interface Work {
    void run(java.sql.Connection connection) throws java.sql.SQLException;
  }

  private void move(String request, Status to, ClosedReason reason) {
    inPractice(connection ->
        lifecycle.change(
            connection, Actor.person(emailed.staff().id()), UUID.fromString(request), to, reason));
  }

  private void cleanUpNow() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  private List<String> history() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', type, actor_kind, details ->> 'DEVICE', details ->> 'REASON')
        FROM core.history ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """);
  }

  // SIGN

  @Test
  void theRightDateOpensTheSameFormAsOnTheTablet() {
    var answer = give(null, token, RIGHT);
    answer
        .then()
        .statusCode(200)
        .body("device", equalTo("EMAIL"))
        .body("now.canStay", equalTo(true))
        .body("now.secondsLeft", equalTo(30 * 60))
        .body("now.secondsUntilWarning", equalTo(29 * 60))
        .body("now.says.name", equalTo(NAME))
        .body("now.says.born", equalTo(BORN))
        .body("now.signsFor", nullValue());
    var atHome = Open.in(answer);
    var onTablet = emailed.openCode(emailed.code("TABLET"));
    var says = answer.jsonPath().getMap("now.says");
    assertThat(atHome.look().jsonPath().getMap("says")).isEqualTo(says);
    // The fingerprint is that of every word.
    assertThat(onTablet.look().jsonPath().getMap("says")).isEqualTo(says);
    // Neither has ended the other.
    assertThat(emailed.grants())
        .containsExactlyInAnyOrder("SIGN_BY_EMAIL 0 t", "SIGN_ON_TABLET 1 t");
  }

  /** In every way that Staff can type it too. */
  @ParameterizedTest
  @ValueSource(strings = {"23/4/1961", "23-4-1961", "1961-04-23", " 23.04.1961 "})
  void theRightDateCanBeTypedInManyWays(String typed) {
    give(null, token, typed).then().statusCode(200);
  }

  /** CSRF, clickjacking and caches are the business of the filters. This is only the cookie. */
  @Test
  void theCookieIsThatOfEveryVisitor() {
    var cookie = give(null, token, RIGHT).getDetailedCookie(SignInHelper.VISITOR);
    assertThat(cookie.isHttpOnly()).isTrue();
    assertThat(cookie.isSecured()).isTrue();
    assertThat(cookie.getSameSite()).isEqualTo("Strict");
  }

  @ParameterizedTest
  @ValueSource(strings = {"DRAWN", "TYPED"})
  void signingUsesUpTheLinkAndTheFormSaysHow(String method) throws IOException {
    var open = emailed.open(token);
    var signature = open.drawn();
    if (method.equals("TYPED")) {
      signature.remove("strokes");
      signature.putAll(Map.of("method", method, "typedName", NAME, "ticked", true));
    }
    open.call("sign", signature).then().statusCode(204);

    assertThat(emailed.one("SELECT concat_ws(' ', device, method) FROM transfers.signed_form"))
        .isEqualTo("EMAIL " + method);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t SIGNED");
    assertThat(history())
        .contains("SIGNING_OPENED VISITOR EMAIL", "SIGNING_FINISHED VISITOR EMAIL")
        .noneMatch(entry -> entry.startsWith("SIGNING_ENDED"));
    assertThat(onlyFile())
        .contains("From a link that was emailed")
        .doesNotContain("of their own", SIGNER);
    assertThat(emailed.state()).isEqualTo("SIGNED");
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
    open.look().then().statusCode(401);
    // When the answer was lost.
    visit(open.cookie(), "signed", Map.of("form", open.form()))
        .then()
        .statusCode(200)
        .body("signed", equalTo(true));
  }

  /**
   * Staff compare it with what they know of the Patient. Of several, it is the one that was used.
   */
  @Test
  void theAddressStandsBesideTheSignedForm() {
    helper.asAdministrator(
        "UPDATE core.person SET name = 'Invented Sender' WHERE id = '%s'"
            .formatted(emailed.staff().id()));
    emailed.send(remember("used.athome@patient.example")).then().statusCode(204);
    var sentAt = clock.instant();
    var used = SentEmails.tokenIn(emailed.leaves());
    clock.forward(Duration.ofMinutes(5));
    emailed.open(used).sign().then().statusCode(204);
    for (var opened : List.of(emailed.openRequest(), openPack())) {
      assertThat(opened.getString("signedForm.emailedTo.address"))
          .isEqualTo("used.athome@patient.example");
      assertThat(opened.getString("signedForm.emailedTo.by")).isEqualTo("Invented Sender");
      assertThat(Instant.parse(opened.getString("signedForm.emailedTo.at"))).isEqualTo(sentAt);
      assertThat(opened.getMap("lastEmail")).isNull();
    }
  }

  private JsonPath openPack() {
    var answer =
        postIn(
            emailed.session(),
            emailed.staffPath("/open"),
            Map.of("page", UUID.randomUUID(), "openedBy", emailed.staff().email()));
    answer.then().statusCode(200);
    return answer.jsonPath();
  }

  /** The link was emailed too, and says nothing about who signed. */
  @Test
  void noAddressStandsBesideAFormThatWasSignedOnTheTablet() {
    emailed.openCode(emailed.code("TABLET")).sign().then().statusCode(204);
    var opened = emailed.openRequest();
    assertThat(opened.getString("signedForm.device")).isEqualTo("TABLET");
    assertThat(opened.getMap("signedForm.emailedTo")).isNull();
  }

  private static String onlyFile() throws IOException {
    try (var files = Files.walk(StoredFiles.FOLDER)) {
      var stored = files.filter(Files::isRegularFile).toList();
      assertThat(stored).hasSize(1);
      return Files.readString(stored.getFirst(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void somebodyWhoHelpsIsNamedInTheForm() throws IOException {
    var helperName = remember("Hal Invented-Helper");
    var open = emailed.open(token);
    var shown = open.call("who", Map.of("helper", helperName));
    shown.then().statusCode(200);
    var signature = Open.drawn(shown.jsonPath().getString("says.fingerprint"));
    signature.put("helper", helperName);
    open.call("sign", signature).then().statusCode(204);
    assertThat(emailed.one("SELECT device || ' ' || helper_name FROM transfers.signed_form"))
        .isEqualTo("EMAIL " + helperName);
    assertThat(onlyFile()).contains(helperName, "From a link that was emailed");
  }

  /** The date is that of the Patient, whoever signs. */
  @Test
  void somebodyElseSignsAtHome() {
    helper.asAdministrator("UPDATE transfers.signing_pack SET someone_else_signs = true");
    var answer = give(null, token, RIGHT);
    answer
        .then()
        .statusCode(200)
        .body("now.says", nullValue())
        .body("now.signsFor.name", equalTo(NAME))
        .body("now.signsFor.born", equalTo(BORN));
    var open = Open.in(answer);
    var signer =
        Map.of(
            "name",
            remember("Sam Invented-Parent"),
            "email",
            remember("sam.parent@signer.example"),
            "authority",
            "PARENT");
    var shown = open.call("who", Map.of("signer", signer));
    shown.then().statusCode(200);
    var signature = Open.drawn(shown.jsonPath().getString("says.fingerprint"));
    signature.put("signer", signer);
    open.call("sign", signature).then().statusCode(204);
    assertThat(emailed.one("SELECT device FROM transfers.signed_form")).isEqualTo("EMAIL");
    assertThat(emailed.one("SELECT name FROM transfers.signer")).isEqualTo("Sam Invented-Parent");
  }

  // WRONG_DATE

  @Test
  void afterFiveWrongDatesItIsLockedForEverybody() {
    for (var time = 0; time < 4; time++) {
      assertRefused(give(null, token, WRONG), 422, "birth-date-wrong");
    }
    assertThat(emailed.state()).isEqualTo("SENT");
    assertRefused(give(null, token, WRONG), 409, "form-locked");
    for (var typed : List.of(RIGHT, WRONG, "soon")) {
      assertRefused(give(null, token, typed), 409, "form-locked");
    }
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 5 f WRONG_ANSWERS");
    assertThat(history()).containsExactly("SIGNING_ENDED VISITOR EMAIL WRONG_ANSWERS");
    assertThat(
            emailed.one(
                "SELECT details ->> 'WRONG_TRIES' FROM core.history WHERE type = 'SIGNING_ENDED'"))
        .isEqualTo("5");
    assertThat(emailed.state()).isEqualTo("LOCKED");
    // It is still known days later, and only a new one helps.
    clock.forward(Duration.ofDays(3));
    cleanUpNow();
    emailed.signInAgain();
    assertThat(emailed.state()).isEqualTo("LOCKED");
    assertRefused(give(null, token, RIGHT), 409, "form-locked");
    var newer = emailed.link();
    give(null, newer, RIGHT).then().statusCode(200);
    assertRefused(give(null, token, RIGHT), 409, "form-locked");
  }

  /** Over the whole life of the link, and never a right one. */
  @Test
  void onlyWrongDatesCount() {
    for (var time = 0; time < 7; time++) {
      emailed.open(token);
    }
    for (var time = 0; time < 4; time++) {
      assertRefused(give(null, token, WRONG), 422, "birth-date-wrong");
      emailed.open(token);
    }
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 4 t");
    assertRefused(give(null, token, WRONG), 409, "form-locked");
    // Whoever had it open is out too.
    assertThat(emailed.sessions()).isEqualTo("0");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "soon", "31/2/1961", "23/4", "23/4/1961x"})
  void whatIsNoDateIsNoTry(String typed) {
    for (var time = 0; time < 6; time++) {
      assertRefused(give(null, token, typed), 422, "not-a-date");
    }
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
  }

  /** Each is counted by itself before it is compared, so five are compared, and never six. */
  @Test
  void manyWrongDatesAtTheSameMomentAreNotOne() throws Exception {
    @SuppressWarnings("unchecked")
    Callable<Response>[] tries =
        Stream.generate(() -> (Callable<Response>) () -> give(null, token, WRONG))
            .limit(20)
            .toArray(Callable[]::new);
    var statuses = new ArrayList<Integer>();
    for (var answer : helper.whileLocked(LINK_LOCK, tries)) {
      statuses.add(answer.get().statusCode());
    }
    assertThat(statuses).allMatch(status -> status == 422 || status == 409);
    // Five were compared: the fifth says at once that nothing works any more.
    assertThat(statuses).filteredOn(status -> status == 422).hasSize(4);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 5 f WRONG_ANSWERS");
    assertThat(history()).containsExactly("SIGNING_ENDED VISITOR EMAIL WRONG_ANSWERS");
  }

  /** A stranger never waits for the practice, and so never makes it wait either. */
  @Test
  void aWrongDateWaitsForNobody() throws Exception {
    helper.whileHeld(
        PRACTICE_LOCK
            + "; SELECT 1 FROM transfers.signing_pack FOR UPDATE; SELECT 1 FROM transfers.request"
            + " FOR UPDATE",
        () -> {
          for (var time = 0; time < 4; time++) {
            assertRefused(give(null, token, WRONG), 422, "birth-date-wrong");
          }
          // The end of the link needs nobody else either.
          assertRefused(give(null, token, WRONG), 409, "form-locked");
          assertRefused(give(null, token, RIGHT), 409, "form-locked");
          assertRefused(give(null, "invented", RIGHT), 403, "link-refused");
        });
  }

  /** Whoever has the right one is no stranger. When it takes too long, it costs no try. */
  @Test
  void theRightDateWaitsForThePractice() throws Exception {
    helper.whileHeld(
        PRACTICE_LOCK,
        () -> assertRefused(give(null, token, RIGHT), 503, "temporarily-unavailable"));
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    give(null, token, RIGHT).then().statusCode(200);
  }

  /** Not even the last one that is left. */
  @Test
  void aRightDateNeverLocksTheLink() throws Exception {
    for (var time = 0; time < 4; time++) {
      give(null, token, WRONG).then().statusCode(422);
    }
    helper.whileHeld(
        PRACTICE_LOCK,
        () -> assertRefused(give(null, token, RIGHT), 503, "temporarily-unavailable"));
    assertRefused(giveWhileSuspended(), 403, "not-possible-now");
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 4 f");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    emailed.open(token).sign().then().statusCode(204);
  }

  /** The gate lets it in, and then the practice is suspended. */
  private Response giveWhileSuspended() throws Exception {
    return helper.whileItChanges(
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'"
            .formatted(emailed.both().one().id()),
        () -> give(null, token, RIGHT));
  }

  /** The last wrong one is quicker than the right one, which waits for the practice. */
  @Test
  void theRightDateIsToldThatAnotherOneLockedIt() throws Exception {
    for (var time = 0; time < 4; time++) {
      give(null, token, WRONG).then().statusCode(422);
    }
    var right =
        helper.whileOneWaits(
            PRACTICE_LOCK,
            () -> give(null, token, RIGHT),
            () -> assertRefused(give(null, token, WRONG), 409, "form-locked"));
    assertRefused(right, 409, "form-locked");
    assertThat(emailed.sessions()).isEqualTo("0");
  }

  /** Between the comparison and the locks, Staff corrected it. Then it is another Patient. */
  @ParameterizedTest
  @CsvSource({"0, 422, birth-date-wrong", "4, 409, form-locked"})
  void theOldDateDoesNotOpenTheCorrectedForm(int before, int status, String code) throws Exception {
    for (var time = 0; time < before; time++) {
      give(null, token, WRONG).then().statusCode(422);
    }
    var answer =
        helper.whileItChanges(
            PRACTICE_LOCK
                + "; UPDATE transfers.signing_pack SET date_of_birth = '1961-04-24' WHERE id = '%s'"
                    .formatted(emailed.pack()),
            () -> give(null, token, RIGHT));
    assertRefused(answer, status, code);
    assertThat(emailed.sessions()).isEqualTo("0");
    assertThat(emailed.grants().getFirst()).startsWith("SIGN_BY_EMAIL " + (before + 1) + " f");
  }

  // OTHER_WAY, ENDS

  private enum Ending {
    UNKNOWN,
    REPLACED,
    SIGNED_WITH_IT,
    SIGNED_ON_THE_TABLET,
    RETURNED,
    WITHDRAWN,
    CLOSED,
    CHANGED,
    TOO_OLD,
    TOO_OLD_AND_CLEANED,
    DELETED,
    A_CODE,
    REJECTED
  }

  private String ended(Ending how) {
    switch (how) {
      case UNKNOWN -> {
        return "invented-token-that-nobody-made";
      }
      case REPLACED -> emailed.link();
      case SIGNED_WITH_IT -> emailed.open(token).sign().then().statusCode(204);
      case SIGNED_ON_THE_TABLET ->
          emailed.openCode(emailed.code("TABLET")).sign().then().statusCode(204);
      case RETURNED ->
          emailed
              .open(token)
              .call("return", Map.of("version", 1, "problem", "NAME"))
              .then()
              .statusCode(204);
      case WITHDRAWN ->
          emailed.requests().forEach(one -> move(one, Status.CLOSED, ClosedReason.WITHDRAWN));
      case CLOSED ->
          emailed.requests().forEach(one -> move(one, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF));
      case CHANGED -> emailed.change("dateOfBirth", "24/4/1961").then().statusCode(200);
      case TOO_OLD, TOO_OLD_AND_CLEANED -> {
        clock.forward(Duration.ofDays(14));
        if (how == Ending.TOO_OLD_AND_CLEANED) {
          cleanUpNow();
        }
      }
      case DELETED -> helper.asAdministrator("DELETE FROM core.access_grant");
      case A_CODE -> {
        return emailed.code("PHONE");
      }
      case REJECTED -> emailed.rejectEntry();
    }
    return token;
  }

  private static String wholeAnswer(Response answer) {
    var headers = new ArrayList<String>();
    answer.getHeaders().forEach(header -> headers.add(header.getName() + ": " + header.getValue()));
    headers.removeIf(header -> header.toLowerCase(Locale.ROOT).startsWith("date:"));
    headers.sort(null);
    return answer.statusCode() + " " + headers + " " + answer.asString();
  }

  /** Nobody learns why, whether the link ever worked, or whether the date would have been right. */
  @ParameterizedTest
  @EnumSource(Ending.class)
  void everyLinkThatOpensNothingSaysTheSame(Ending how) {
    var expected = wholeAnswer(give(null, "invented", "1/1/2000"));
    assertThat(expected).startsWith("403").contains("link-refused");
    var ended = ended(how);
    for (var typed : List.of(RIGHT, WRONG, "24/4/1961", "soon", "")) {
      var answer = give(null, ended, typed);
      assertRefused(answer, 403, "link-refused");
      assertThat(wholeAnswer(answer)).as(how + " " + typed).isEqualTo(expected);
    }
  }

  /** The other way round: nothing that a code is for is done with the link. */
  @Test
  void theLinkIsNoCode() {
    visit(null, "open", Map.of("code", token)).then().statusCode(403);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    var open = emailed.open(token);
    visit(open.cookie(), "open", Map.of("code", token)).then().statusCode(403);
    // Another code in the same browser closes only what is open.
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    emailed.open(token);
  }

  @ParameterizedTest
  @CsvSource({
    "name, Zoë Invented-Othername",
    "previousName, Zoë Invented-Before",
    "dateOfBirth, 25/4/1961",
    "someoneElseSigns, true"
  })
  void whatTheFormSaysEndsTheLinkWhenItChanges(String field, String value) {
    var open = emailed.open(token);
    emailed
        .change(field, field.equals("someoneElseSigns") ? (Object) true : remember(value))
        .then()
        .statusCode(200);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t CHANGED");
    assertThat(history()).contains("SIGNING_ENDED PERSON EMAIL CHANGED");
    assertThat(emailed.state()).isEqualTo("CHANGED");
    open.look().then().statusCode(401);
  }

  @Test
  void anotherOldPracticeIsAnotherFormToo() {
    emailed
        .change(null, null, List.of(emailed.both().one().directoryEntry()))
        .then()
        .statusCode(200);
    assertThat(emailed.state()).isEqualTo("CHANGED");
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
  }

  @ParameterizedTest
  @CsvSource({"email, zoe.other@patient.example", "phone, 0491570157", "appointment, later"})
  void whatTheFormDoesNotSayLeavesTheLink(String field, String value) {
    emailed.open(token);
    emailed
        .change(field, value.equals("later") ? emailed.appointment(60) : remember(value))
        .then()
        .statusCode(200);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t");
    give(null, token, RIGHT).then().statusCode(200);
  }

  /** As with a code: the form that is open must be read again, and names one less. */
  @Test
  void theLinkGoesOnWhenOneOfSeveralRequestsCloses() {
    var open = emailed.open(token);
    var before = open.drawn();
    move(emailed.requests().getFirst(), Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertRefused(open.call("sign", before), 409, "pack-changed");
    open.look().then().statusCode(200);
    give(null, token, RIGHT).then().statusCode(200);
    move(emailed.requests().getLast(), Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t NOT_POSSIBLE");
    assertThat(emailed.sessions()).isEqualTo("0");
  }

  /** The practice waits for whoever says so, and shows it as with a code. */
  @Test
  void whatIsNotRightIsSaidToStaffAndEndsTheLink() {
    var open = emailed.open(token);
    open.call("return", Map.of("version", 1, "problem", "NAME")).then().statusCode(204);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t RETURNED");
    assertThat(history()).contains("SIGNING_RETURNED VISITOR EMAIL NAME");
    assertThat(emailed.state()).isEqualTo("RETURNED");
    assertThat(emailed.progress().getString("correction")).isEqualTo("NAME");
    emailed.link();
    assertThat(emailed.progress().getString("correction")).isNull();
    assertThat(emailed.state()).isEqualTo("SENT");
  }

  /** Nobody signs what somebody reported, whichever way it is open, until Staff send it again. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatIsNotRightEndsTheCodeAndTheLink(boolean isOnTablet) {
    var code = emailed.code("TABLET");
    var tablet = isOnTablet ? emailed.openCode(code) : null;
    var home = emailed.open(token);
    (isOnTablet ? tablet : home)
        .call("return", Map.of("version", 1, "problem", "NAME"))
        .then()
        .statusCode(204);
    assertThat(emailed.grants()).hasSize(2).allMatch(grant -> grant.endsWith(" RETURNED"));
    assertThat(emailed.sessions()).isEqualTo("0");
    home.look().then().statusCode(401);
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
    visit(null, "open", Map.of("code", code)).then().statusCode(403);
    assertThat(emailed.state()).isEqualTo("RETURNED");
    // It was said once, and the other way ended with it.
    assertThat(history())
        .filteredOn(entry -> entry.startsWith("SIGNING_RETURNED"))
        .containsExactly(
            "SIGNING_RETURNED VISITOR %s NAME".formatted(isOnTablet ? "TABLET" : "EMAIL"));
    var newer = emailed.link();
    emailed.open(newer).sign().then().statusCode(204);
  }

  /** NOT_POSSIBLE for now: the form closes, and the link opens it again when it is right again. */
  @Test
  void anOldPracticeThatIsRejectedOnlyClosesTheForm() {
    var open = emailed.open(token);
    emailed.rejectEntry();
    open.look().then().statusCode(401);
    assertThat(emailed.sessions()).isEqualTo("0");
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
    emailed.acceptEntry();
    emailed.open(token).sign().then().statusCode(204);
  }

  /** The Super Admin decides that two entries are one clinic. The form names another one then. */
  @Test
  void theLinkGoesOnWhenAnEntryIsMerged() {
    var by = emailed.both().one();
    var staying = entries.add(by, "Shared Invention Staying", false);
    var waiting =
        entries.add(
            emailed.both().other(), "Shared Invention Going", "Orange", DoubleEntries.PHONE, true);
    helper.asAdministrator(
        "SET session_replication_role = replica; UPDATE transfers.request SET entry_id = '%s' WHERE id = '%s'"
                .formatted(waiting, emailed.requests().getLast())
            + "; SET session_replication_role = DEFAULT");
    var open = emailed.open(token);
    var before = open.drawn();
    DoubleEntries.decide(
            helper.signedIn(helper.account()), waiting, "SAME", staying, staying, waiting)
        .then()
        .statusCode(204);
    moves.runDue();
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t");
    assertRefused(open.call("sign", before), 409, "pack-changed");
    emailed.open(token).sign().then().statusCode(204);
  }

  /** The form doesn't say where the records are asked for. */
  @Test
  void theLinkGoesOnWhenAnAddressIsReplaced() {
    var by = emailed.both().one();
    practices.confirmAddress(by, by.directoryEntry());
    var open = emailed.open(token);
    practices.replaceAddress(by, by.directoryEntry(), "newer@old.example");
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t");
    open.sign().then().statusCode(204);
  }

  private enum Gone {
    REPLACED,
    CHANGED,
    CLOSED,
    SIGNED,
    RETURNED
  }

  /** With the link, and at once: nothing is left that a worker would only refuse later. */
  @ParameterizedTest
  @EnumSource(Gone.class)
  void anEmailThatWaitsGoesWithItsLink(Gone how) {
    emailed.send(SIGNER).then().statusCode(204);
    assertThat(emailed.waiting()).isEqualTo("1");
    var first = emailed.one("SELECT id FROM core.email WHERE state = 'WAITING'");
    switch (how) {
      case REPLACED -> emailed.send(SIGNER).then().statusCode(204);
      case CHANGED -> emailed.change("dateOfBirth", "24/4/1961").then().statusCode(200);
      case CLOSED ->
          emailed.requests().forEach(one -> move(one, Status.CLOSED, ClosedReason.WITHDRAWN));
      case SIGNED -> emailed.openCode(emailed.code("TABLET")).sign().then().statusCode(204);
      case RETURNED ->
          emailed
              .openCode(emailed.code("TABLET"))
              .call("return", Map.of("version", 1, "problem", "NAME"))
              .then()
              .statusCode(204);
    }
    assertThat(helper.asAdministrator("SELECT id FROM core.email WHERE id = '%s'".formatted(first)))
        .isEmpty();
    assertThat(emailed.waiting()).isEqualTo(how == Gone.REPLACED ? "1" : "0");
    // Nobody reads that an email failed beside what ended it.
    assertThat(emailed.progress().getString("emailed.problem")).isNull();
  }

  // The sign-in of whoever sent it

  private Response inTeam(String what, Object body) {
    var admin = practices.person(emailed.both().one(), "PRACTICE_ADMIN");
    var path =
        "/api/staff/practices/%s/team/people/%s%s"
            .formatted(emailed.both().one().id(), emailed.staff().id(), what);
    var session = practices.sessionOf(admin);
    return body == null ? deleteIn(session, path) : postIn(session, path, body);
  }

  private String stateSeenByAnother() {
    var other = practices.person(emailed.both().one(), "STAFF");
    var answer = getIn(practices.sessionOf(other), emailed.staffPath("/form"));
    answer.then().statusCode(200);
    return answer.jsonPath().getString("emailed.state");
  }

  /** Somebody else may have used it, so nothing that they emailed opens anything. */
  @Test
  void aResetOfTheSignInEndsTheLinksOfThatPerson() {
    var open = emailed.open(token);
    inTeam("/reset", Map.of("timesSent", 0, "open", false)).then().statusCode(200);
    open.look().then().statusCode(401);
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t ACCESS_ENDED");
    assertThat(history()).contains("SIGNING_ENDED PERSON EMAIL ACCESS_ENDED");
    assertThat(stateSeenByAnother()).isEqualTo("ACCESS_ENDED");
  }

  @Test
  void aResetOfTheSignInTakesAnEmailThatWaits() {
    // Later than the first one, because the newest one counts.
    clock.forward(Duration.ofMinutes(1));
    emailed.send(SIGNER).then().statusCode(204);
    assertThat(emailed.waiting()).isEqualTo("1");
    inTeam("/reset", Map.of("timesSent", 0, "open", false)).then().statusCode(200);
    assertThat(emailed.waiting()).isEqualTo("0");
    assertThat(stateSeenByAnother()).isEqualTo("ACCESS_ENDED");
  }

  /** What somebody else emailed has nothing to do with it. */
  @Test
  void aResetLeavesTheLinksOfOthers() {
    helper.asAdministrator(
        "UPDATE core.access_grant SET made_by = '%s' WHERE purpose = 'SIGN_BY_EMAIL'"
            .formatted(emailed.both().one().practiceAdmin()));
    inTeam("/reset", Map.of("timesSent", 0, "open", false)).then().statusCode(200);
    give(null, token, RIGHT).then().statusCode(200);
  }

  /** Whoever got the email can't know who sent it (D-118). */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void theLinkGoesOnWhenThatPersonLeavesOrGetsAnotherRole(boolean isLeaving) {
    (isLeaving ? inTeam("", null) : inTeam("/role", Map.of("role", "PRACTICE_ADMIN")))
        .then()
        .statusCode(204);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    emailed.open(token).sign().then().statusCode(204);
  }

  /** Whoever got the email can't know who sent it, and the codes of that person end. */
  @Test
  void theLinkGoesOnWhenWhoeverSentItLeaves() {
    var open = emailed.open(token);
    var code = emailed.code("TABLET");
    inPractice(connection -> grants.endAllBy(connection, emailed.staff().id(), Actor.JOB));
    open.look().then().statusCode(200);
    give(null, token, RIGHT).then().statusCode(200);
    visit(null, "open", Map.of("code", code)).then().statusCode(403);
  }

  // AT_ONCE

  /** The first signature wins, whichever it is. The clean-up takes the file of the other one. */
  @Test
  void ofTwoSignaturesAtTheSameMomentOneCounts() throws Exception {
    var tablet = emailed.openCode(emailed.code("TABLET"));
    var home = emailed.open(token);
    var onTablet = tablet.drawn();
    var atHome = home.drawn();
    var statuses = new ArrayList<Integer>();
    var works =
        List.<Callable<Response>>of(
            () -> tablet.call("sign", onTablet), () -> home.call("sign", atHome));
    for (var answer : helper.whileAllWait(PRACTICE_LOCK, works, () -> {})) {
      statuses.add(answer.get().statusCode());
    }
    assertThat(statuses).containsExactlyInAnyOrder(204, 401);
    // Whichever came first, it is the one that was told so, and nothing of the other one is kept.
    assertThat(helper.asAdministrator("SELECT device FROM transfers.signed_form"))
        .containsExactly(statuses.getFirst() == 204 ? "TABLET" : "EMAIL");
    assertThat(emailed.grants())
        .allMatch(grant -> grant.endsWith(" SIGNED") || grant.endsWith(" NOT_POSSIBLE"))
        .filteredOn(grant -> grant.endsWith(" SIGNED"))
        .hasSize(1);
    assertThat(emailed.sessions()).isEqualTo("1");
    assertThat(
            emailed.one(
                "SELECT string_agg(status, ' ') FROM transfers.request WHERE pack_id = '%s'"
                    .formatted(emailed.pack())))
        .isEqualTo("READY_TO_SEND READY_TO_SEND");
    // What the other one had prepared is a file that nobody kept, as after a crash.
    clock.forward(Duration.ofHours(1).plusMinutes(1));
    cleanUpNow();
    assertThat(StoredFiles.names()).hasSize(1);
    assertThat(
            emailed.one(
                "SELECT string_agg(state, ' ') FROM core.stored_file WHERE id IN"
                    + " (SELECT file_id FROM transfers.signed_form)"))
        .isEqualTo("STORED");
  }

  /** One transaction ends both. Nothing in between was ever stored. */
  @ParameterizedTest
  @ValueSource(strings = {"TABLET", "PHONE"})
  void aSignatureOnAScreenEndsTheLinkAndWhatItOpened(String device) {
    var home = emailed.open(token);
    emailed.openCode(emailed.code(device)).sign().then().statusCode(204);
    assertThat(emailed.grants())
        .containsExactlyInAnyOrder(
            "SIGN_BY_EMAIL 0 t NOT_POSSIBLE", "SIGN_ON_%s 1 t SIGNED".formatted(device));
    assertThat(
            emailed.one(
                "SELECT count(DISTINCT xmin::text) FROM core.access_grant WHERE purpose <> 'UPLOAD'"))
        .isEqualTo("1");
    home.look().then().statusCode(401);
    visit(home.cookie(), "signed", Map.of("form", home.form()))
        .then()
        .statusCode(200)
        .body("signed", equalTo(false));
  }

  @Test
  void aSignatureAtHomeEndsTheCodeOnTheScreen() {
    var code = emailed.code("TABLET");
    emailed.open(token).sign().then().statusCode(204);
    assertRefused(visit(null, "open", Map.of("code", code)), 403, "link-refused");
    assertThat(emailed.grants())
        .containsExactlyInAnyOrder("SIGN_BY_EMAIL 0 t SIGNED", "SIGN_ON_TABLET 0 f NOT_POSSIBLE");
  }

  /** An email that waits brings nothing any more, so it goes. */
  @Test
  void anEmailThatWaitsGoesWithTheSignature() {
    emailed.send(SIGNER).then().statusCode(204);
    emailed.openCode(emailed.code("TABLET")).sign().then().statusCode(204);
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).noneMatch(email -> email.to().equals(SIGNER));
    assertThat(emailed.waiting()).isEqualTo("0");
  }

  /** A new code for a screen replaces a code, and never the link. The other way round too. */
  @Test
  void aCodeAndALinkReplaceOnlyTheirOwnKind() {
    emailed.code("TABLET");
    var phone = emailed.code("PHONE");
    assertThat(emailed.grants())
        .containsExactlyInAnyOrder(
            "SIGN_BY_EMAIL 0 f", "SIGN_ON_TABLET 0 f REPLACED", "SIGN_ON_PHONE 0 f");
    emailed.link();
    assertThat(emailed.grants())
        .containsExactlyInAnyOrder(
            "SIGN_BY_EMAIL 0 f REPLACED",
            "SIGN_ON_TABLET 0 f REPLACED",
            "SIGN_ON_PHONE 0 f",
            "SIGN_BY_EMAIL 0 f");
    emailed.openCode(phone);
    assertThat(emailed.progress().getString("stage")).isEqualTo("READING");
  }

  // OTHER_BROWSER

  @Test
  void theRightDateInAnotherBrowserClosesTheFirstOne() {
    var first = emailed.open(token);
    var second = emailed.open(token);
    // Each opening has a name of its own.
    assertThat(second.form()).isNotEqualTo(first.form());
    first.look().then().statusCode(401);
    second.look().then().statusCode(200);
    assertThat(emailed.sessions()).isEqualTo("1");
    second.sign().then().statusCode(204);
  }

  /** The same browser opened the same link again, and the page before it does something late. */
  @Test
  void anOldPageClosesAndSignsNothingOfANewerOne() {
    var old = emailed.open(token);
    var signature = old.drawn();
    var newer = Open.in(give(old.cookie(), token, RIGHT));
    visit(newer.cookie(), "leave", Map.of("form", old.form())).then().statusCode(204);
    newer.look().then().statusCode(200);
    for (var late :
        List.of(
            new Open(newer.cookie(), old.form(), null).look(),
            visit(newer.cookie(), old.form() + "/sign", signature),
            visit(
                newer.cookie(), old.form() + "/return", Map.of("version", 1, "problem", "NAME")))) {
      assertRefused(late, 404, "not-found");
    }
    newer.sign().then().statusCode(204);
  }

  /** While a browser leaves, another one opens the same link. Its form stays. */
  @Test
  void aBrowserThatLeavesClosesOnlyItsOwn() throws Exception {
    var leaving = emailed.open(token);
    var other = remember("invented-session-of-another-browser");
    var left =
        helper.whileItChanges(
            """
            SELECT 1 FROM core.access_grant WHERE purpose = 'SIGN_BY_EMAIL' FOR UPDATE;
            WITH before AS (DELETE FROM core.visitor_session RETURNING *)
            INSERT INTO core.visitor_session (id, practice_id, grant_id, token_hash, started_at,
              ends_at)
            SELECT gen_random_uuid(), practice_id, grant_id, sha256('%s'), started_at, ends_at
            FROM before\
            """
                .formatted(other),
            () -> visit(leaving.cookie(), "leave", Map.of("form", leaving.form())));
    left.then().statusCode(204);
    var open = new Open(other, emailed.one("SELECT id FROM core.visitor_session"), null);
    open.look().then().statusCode(200);
    open.sign().then().statusCode(204);
  }

  @Test
  void theRightDateInTwoBrowsersAtOnceLeavesOneOpen() throws Exception {
    var answers =
        helper.whileLocked(
            PRACTICE_LOCK, () -> give(null, token, RIGHT), () -> give(null, token, RIGHT));
    var open = new ArrayList<Integer>();
    for (var answer : answers) {
      open.add(Open.in(answer.get()).look().statusCode());
    }
    assertThat(open).containsExactlyInAnyOrder(200, 401);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t");
  }

  /** Whatever else this browser had open is closed, and only after the right date. */
  @Test
  void onlyTheRightDateClosesWhatTheBrowserHadOpen() {
    var tablet = emailed.openCode(emailed.code("TABLET"));
    give(tablet.cookie(), token, WRONG).then().statusCode(422);
    tablet.look().then().statusCode(200);
    give(tablet.cookie(), token, RIGHT).then().statusCode(200);
    tablet.look().then().statusCode(401);
    assertThat(emailed.grants())
        .containsExactlyInAnyOrder("SIGN_BY_EMAIL 1 t", "SIGN_ON_TABLET 1 t OTHER_CODE");
  }

  // RELOAD

  @Test
  void thirtyMinutesWithoutAnythingCloseTheFormAndNotTheLink() {
    var open = emailed.open(token);
    clock.forward(Duration.ofMinutes(29));
    open.look().then().statusCode(200).body("secondsUntilWarning", equalTo(0));
    open.call("active", null).then().statusCode(200).body("secondsLeft", equalTo(30 * 60));
    clock.forward(Duration.ofMinutes(30).minusSeconds(1));
    open.look().then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
    open.look().then().statusCode(401);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    // Nothing in the History says so, and the date is asked again.
    assertThat(history()).containsExactly("SIGNING_OPENED VISITOR EMAIL");
    assertRefused(give(open.cookie(), token, WRONG), 422, "birth-date-wrong");
    give(open.cookie(), token, RIGHT).then().statusCode(200);
  }

  @Test
  void nobodyHasItOpenForLongerThanAnHour() {
    var open = emailed.open(token);
    clock.forward(Duration.ofMinutes(25));
    open.call("active", null).then().statusCode(200);
    clock.forward(Duration.ofMinutes(25));
    open.call("active", null)
        .then()
        .statusCode(200)
        .body("secondsLeft", equalTo(10 * 60))
        .body("canStay", equalTo(false));
    clock.forward(Duration.ofMinutes(10));
    open.look().then().statusCode(401);
    emailed.open(token);
  }

  @Test
  void leavingClosesTheFormAndNotTheLink() {
    var open = emailed.open(token);
    visit(open.cookie(), "leave", Map.of("form", open.form())).then().statusCode(204);
    open.look().then().statusCode(401);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    assertThat(history()).containsExactly("SIGNING_OPENED VISITOR EMAIL");
    emailed.open(token);
  }

  /** What is open when the time of the link is over can still be signed. */
  @Test
  void whatIsOpenAtTheEndOfTheLinkStaysOpen() {
    helper.asAdministrator("UPDATE transfers.request SET sign_by = sign_by + interval '9 days'");
    clock.forward(Duration.ofDays(14).minusMinutes(10));
    var open = emailed.open(token);
    clock.forward(Duration.ofMinutes(15));
    cleanUpNow();
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
    open.look().then().statusCode(200);
    emailed.signInAgain();
    assertThat(emailed.state()).isEqualTo("OPENED");
    clock.forward(Duration.ofMinutes(30));
    assertThat(emailed.state()).isEqualTo("ENDED");
    cleanUpNow();
    open.look().then().statusCode(401);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f UNUSED");
    // At its own end, however late somebody notices.
    assertThat(
            emailed.one(
                "SELECT ended_at = expires_at FROM core.access_grant WHERE purpose ="
                    + " 'SIGN_BY_EMAIL'"))
        .isEqualTo("t");
  }

  /** Nobody has it open, and the clean-up says that its time was over. */
  @Test
  void aLinkThatWasOpenedAndClosedRunsOutToo() {
    var open = emailed.open(token);
    visit(open.cookie(), "leave", Map.of("form", open.form())).then().statusCode(204);
    clock.forward(Duration.ofDays(14));
    cleanUpNow();
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f UNUSED");
    assertThat(history())
        .filteredOn(entry -> entry.startsWith("SIGNING_ENDED"))
        .containsExactly("SIGNING_ENDED VISITOR EMAIL UNUSED");
  }

  /** The browser can ask for a day whether it was signed. The link stays, for Staff. */
  @Test
  void aDayLaterNothingOfTheBrowserIsLeft() {
    emailed.open(token).sign().then().statusCode(204);
    clock.forward(Duration.ofDays(1).minusMinutes(1));
    cleanUpNow();
    assertThat(emailed.sessions()).isEqualTo("1");
    clock.forward(Duration.ofMinutes(1));
    cleanUpNow();
    assertThat(emailed.sessions()).isEqualTo("0");
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 t SIGNED");
    emailed.signInAgain();
    assertThat(emailed.state()).isEqualTo("SIGNED");
    // It has nothing to do with this one any more, and doesn't even hold it.
    var before = heldBy();
    clock.forward(Duration.ofDays(1));
    cleanUpNow();
    assertThat(heldBy()).isEqualTo(before);
  }

  private String heldBy() {
    return emailed.one(
        "SELECT concat_ws(' ', ctid, xmin, xmax) FROM core.access_grant WHERE purpose ="
            + " 'SIGN_BY_EMAIL'");
  }

  // FREEZE

  @Test
  void aSuspendedPracticeShowsNothingAndCountsNothing() {
    practices.suspend(emailed.both().one());
    for (var typed : List.of(RIGHT, WRONG)) {
      assertRefused(give(null, token, typed), 403, "not-possible-now");
    }
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    helper.asAdministrator("UPDATE core.practice SET status = 'ACTIVE'");
    give(null, token, RIGHT).then().statusCode(200);
  }

  @Test
  void aPracticeThatIsSuspendedWhileTheRightDateWaits() throws Exception {
    assertRefused(giveWhileSuspended(), 403, "not-possible-now");
    assertThat(emailed.sessions()).isEqualTo("0");
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
  }

  /** With the buttons of the Super Admin: FREEZE from the beginning to the end. */
  @Test
  void aRealSuspensionClosesTheFormAndTheLinkGoesOn() {
    emailed.prepareLater();
    token = emailed.link();
    var open = emailed.open(token);
    var until = LocalDate.parse(emailed.progress().getString("emailed.until"));
    var practice = "/api/staff/practices/%s".formatted(emailed.both().one().id());
    var app = helper.account();
    postIn(helper.signedIn(app), practice + "/suspend", Map.of("reason", "Invented"))
        .then()
        .statusCode(200);
    open.look().then().statusCode(401);
    assertRefused(give(null, token, RIGHT), 403, "not-possible-now");
    clock.forward(Duration.ofDays(20));
    var stop = emailed.one("SELECT id FROM core.practice_stop WHERE ended_at IS NULL");
    postIn(
            helper.signedIn(app),
            practice + "/suspend/end",
            Map.of("stop", stop, "resetsDone", true))
        .then()
        .statusCode(200);
    assertThat(LocalDate.parse(emailed.untilSeenBySomebodyNew())).isEqualTo(until.plusDays(20));
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    emailed.open(token).sign().then().statusCode(204);
  }

  @Test
  void aSuspensionClosesTheFormAndGivesTheTimeBack() {
    var open = emailed.open(token);
    inPractice(connection -> grants.endAllOfPractice(connection, Actor.JOB));
    open.look().then().statusCode(401);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    clock.forward(Duration.ofDays(4));
    var until = LocalDate.parse(emailed.untilSeenBySomebodyNew());
    emailed.wasSuspendedFor(Duration.ofDays(20));
    // Of 14 days, four are over.
    assertThat(LocalDate.parse(emailed.progress().getString("emailed.until")))
        .isEqualTo(until.plusDays(20));
    clock.forward(Duration.ofDays(10).minusSeconds(1));
    cleanUpNow();
    give(null, token, RIGHT).then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
  }

  /** What was over before stays over. */
  @Test
  void aSuspensionBringsNoLinkBack() {
    clock.forward(Duration.ofDays(14));
    emailed.wasSuspendedFor(Duration.ofDays(20));
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
    assertThat(emailed.state()).isEqualTo("ENDED");
  }

  // What it never says or keeps

  @Test
  void theTokenIsNowhere() {
    give(null, token, WRONG);
    emailed.open(token).sign().then().statusCode(204);
    assertThat(helper.placesOf(token)).isEmpty();
    // The address stands only where it was typed.
    assertThat(helper.placesOf(SIGNER)).containsExactly("transfers.form_email.address");
  }

  @Test
  void aRequestWithoutBothIsNone() {
    for (var body : List.of(Map.of(), Map.of("token", token), Map.of("dateOfBirth", RIGHT))) {
      assertRefused(visit(null, "from-email", body), 400, "bad-request");
    }
    assertRefused(give(null, "x".repeat(5000), RIGHT), 403, "link-refused");
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
  }

  /** The setting of the phone, which its words name too. For what is open: see SettingsTest. */
  @Test
  void aShorterTimeCountsForWhatOpensNext() {
    var open = emailed.open(token);
    helper.asAdministrator(
        "INSERT INTO core.setting (key, value) VALUES ('signing.phone-idle', 10)");
    var again = Open.in(give(open.cookie(), token, RIGHT));
    again.look().then().statusCode(200).body("secondsLeft", equalTo(10 * 60));
  }

  /** Another practice has nothing to do with it. */
  @Test
  void anotherPracticeFindsNoLink() {
    var other = emailed.both().other();
    practices.check(other, PRACTICE_PHONE);
    var staff = practices.person(other, "STAFF");
    var body = new HashMap<String, Object>();
    body.put("typedBy", staff.email());
    body.put("address", SIGNER);
    assertRefused(
        postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/signing-packs/%s/form/email"
                .formatted(other.id(), emailed.pack()),
            body),
        404,
        "not-found");
    give(null, token, RIGHT).then().statusCode(200);
  }
}
