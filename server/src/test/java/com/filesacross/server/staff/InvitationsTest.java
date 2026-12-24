package com.filesacross.server.staff;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.COMPUTER;
import static com.filesacross.server.testing.SignInHelper.PASSWORD;
import static com.filesacross.server.testing.SignInHelper.deleteIn;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.post;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static com.filesacross.server.testing.SignInHelper.sessionIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.signin.Sessions;
import com.filesacross.server.testing.AuthenticatorApp;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Inviting a Practice Admin, and joining. How the emails are sent is in EmailWorkerTest. */
@ServerTest
class InvitationsTest {

  private static final String NAME = remember("Kim Invented-Guest");
  private static final String GUEST = remember("kim.guest@clinic.example");
  private static final String CORRECTED = remember("kim.corrected@clinic.example");

  /** While another transaction holds it, every invitation waits. */
  private static final String LOCK =
      "SELECT pg_advisory_xact_lock(hashtext('filesacross invitation'))";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailWorker worker;
  @Inject Sessions sessions;
  @Inject Gate gate;

  private Both both;
  private AuthenticatorApp app;
  private String superAdmin;

  @BeforeEach
  void twoPracticesAndTheSuperAdmin() {
    helper.startEmpty();
    app = helper.account();
    superAdmin = helper.signedIn(app);
    both = practices.add();
    helper.asAdministrator("TRUNCATE core.history");
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private Response invite(UUID form, String name, String email) {
    var body = new HashMap<String, Object>();
    body.put("form", form);
    body.put("name", name);
    body.put("email", email);
    return postIn(
        superAdmin, "/api/staff/practices/%s/invitations".formatted(both.one().id()), body);
  }

  private String invited() {
    var answer = invite(UUID.randomUUID(), NAME, GUEST);
    answer.then().statusCode(200);
    return answer.jsonPath().getString("id");
  }

  /** As from a page that was opened just now. */
  private Response sendAgain(String invitation, String email) {
    var seen =
        helper.asAdministrator(
            "SELECT times_sent FROM core.invitation WHERE id = '%s'".formatted(invitation));
    return sendAgain(invitation, email, seen.isEmpty() ? 1 : Integer.parseInt(seen.getFirst()));
  }

  private Response sendAgain(String invitation, String email, int timesSent) {
    return postIn(
        superAdmin,
        "/api/staff/invitations/%s/send-again".formatted(invitation),
        Map.of("email", email, "timesSent", timesSent));
  }

  private Response cancel(String invitation) {
    return deleteIn(superAdmin, "/api/staff/invitations/" + invitation);
  }

  /** The token in the one email that is sent now. */
  private String sentToken() {
    var before = SentEmails.all();
    worker.sendDue();
    var sent = SentEmails.all().stream().filter(email -> !before.contains(email)).toList();
    assertThat(sent).hasSize(1);
    return SentEmails.tokenIn(sent.getFirst());
  }

  /** What the Super Admin sees beside this address, or null. */
  private String stateOf(String email) {
    return seen(email, "state");
  }

  private String emailStateOf(String email) {
    return seen(email, "emailState");
  }

  private String seen(String email, String what) {
    var answer = getIn(superAdmin, "/api/staff/practices/%s/people".formatted(both.one().id()));
    answer.then().statusCode(200).body("practiceName", equalTo(both.one().name()));
    return answer.jsonPath().getString("people.find { it.email == '" + email + "' }?." + what);
  }

  private List<String> rows(String table) {
    return helper.asAdministrator("SELECT t::text FROM core.%s t ORDER BY 1".formatted(table));
  }

  /** INVITE_OK. */
  @Test
  void anInvitationWaitsWithItsEmail() {
    var answer = invite(UUID.randomUUID(), "  Kim  Invented-Guest ", " Kim.Guest@clinic.example ");

    answer
        .then()
        .statusCode(200)
        .body("name", equalTo(NAME))
        .body("email", equalTo(GUEST))
        .body("role", equalTo("PRACTICE_ADMIN"))
        .body("state", equalTo("WAITING"))
        .body("emailState", equalTo("NOT_SENT"));
    assertThat(SentEmails.all()).isEmpty();
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', i.practice_id, i.state, e.practice_id, e.state, e.template,
                  i.expires_at - i.sent_at)
                FROM core.invitation i JOIN core.email e ON e.invitation_id = i.id
                WHERE i.email = '%s'\
                """
                    .formatted(GUEST)))
        .containsExactly("%1$s OPEN %1$s WAITING INVITATION 7 days".formatted(both.one().id()));
    assertThat(stateOf(GUEST)).isEqualTo("WAITING");
    assertThat(helper.history()).containsExactly("INVITATION_SENT PERSON");

    var waiting = rows("email").toString();
    var token = sentToken();

    assertThat(SentEmails.all().getFirst())
        .satisfies(email -> {
          assertThat(email.from()).isEqualTo("no-reply@filesacross.com");
          assertThat(email.to()).isEqualTo(GUEST);
          assertThat(email.text())
              .contains("as a Practice Admin of " + both.one().name() + ".", "for 7 days")
              .doesNotContain(NAME);
        });
    // Readable nowhere: encrypted while the email waited, and gone since.
    assertThat(waiting).contains(GUEST).doesNotContain(token);
    assertThat(rows("set_up_link").toString()).doesNotContain(token);
    assertThat(rows("email").toString()).doesNotContain(GUEST, NAME);
    assertThat(helper.asAdministrator("SELECT 1 FROM core.email WHERE closed_link IS NOT NULL"))
        .isEmpty();
    assertThat(stateOf(GUEST)).isEqualTo("WAITING");
    assertThat(emailStateOf(GUEST)).isEqualTo("SENT");
  }

  /** In one transaction: without the email there is no invitation, and no link. */
  @Test
  void withoutItsEmailNothingIsKept() {
    var links = rows("set_up_link");
    var invitations = rows("invitation");
    helper.asAdministrator("ALTER TABLE core.email ADD CONSTRAINT none CHECK (false) NOT VALID");
    try {
      invite(UUID.randomUUID(), NAME, GUEST).then().statusCode(500);
    } finally {
      helper.asAdministrator("ALTER TABLE core.email DROP CONSTRAINT none");
    }
    assertThat(rows("set_up_link")).isEqualTo(links);
    assertThat(rows("invitation")).isEqualTo(invitations);
    assertThat(helper.history()).isEmpty();
  }

  /** EMAIL_TAKEN, in any practice. The answer says nothing about who has it. */
  @Test
  void anAddressBelongsToOnePractice() {
    var invited = both.other().invitation() + "@clinic.example";
    for (var taken :
        List.of(
            SignInHelper.EMAIL,
            practices.person(both.one(), "STAFF").email(),
            practices.person(both.other(), "PRACTICE_ADMIN").email(),
            invited,
            invited.toUpperCase(java.util.Locale.ROOT))) {
      var answer = invite(UUID.randomUUID(), NAME, taken);
      answer.then().statusCode(409).body("code", equalTo("email-taken"));
      assertThat(answer.asString()).doesNotContainIgnoringCase(taken).doesNotContain("Invented");
    }
    assertThat(helper.history())
        .hasSize(5)
        .allMatch(entry -> entry.equals("INVITATION_REFUSED PERSON"));

    // Also for the correction of another one.
    var invitation = invited();
    sendAgain(invitation, invited).then().statusCode(409).body("code", equalTo("email-taken"));
    assertThat(stateOf(GUEST)).isEqualTo("WAITING");
  }

  @Test
  void anAddressIsFreeAgainWhenItsInvitationEnds() {
    cancel(both.other().invitation().toString()).then().statusCode(204);
    invite(UUID.randomUUID(), NAME, both.other().invitation() + "@clinic.example")
        .then()
        .statusCode(200);
  }

  /** Also for another practice. Then the old one can't come back with it. */
  @Test
  void anAddressIsFreeAgainWhenItsInvitationIsTooOld() {
    var old = invited();
    clock.forward(Duration.ofDays(7).minusSeconds(1));
    superAdmin = helper.signedIn(app);
    inviteTo(both.other().id(), GUEST).then().statusCode(409).body("code", equalTo("email-taken"));
    clock.forward(Duration.ofSeconds(1));
    inviteTo(both.other().id(), GUEST).then().statusCode(200);

    assertThat(stateOf(GUEST)).isEqualTo("EXPIRED");
    sendAgain(old, GUEST).then().statusCode(409).body("code", equalTo("email-taken"));
    sendAgain(old, CORRECTED).then().statusCode(200);
  }

  private Response inviteTo(UUID practice, String email) {
    return postIn(
        superAdmin,
        "/api/staff/practices/%s/invitations".formatted(practice),
        Map.of("form", UUID.randomUUID(), "name", NAME, "email", email));
  }

  /** SEND_TWICE, one after the other and at the same moment. */
  @Test
  void theSameFormInvitesOnce() throws Exception {
    var form = UUID.randomUUID();
    var answers =
        helper.whileLocked(LOCK, () -> invite(form, NAME, GUEST), () -> invite(form, NAME, GUEST));
    var first = answers.getFirst().get();
    first.then().statusCode(200);
    assertThat(answers.getLast().get().asString()).isEqualTo(first.asString());
    assertThat(invite(form, NAME, GUEST).asString()).isEqualTo(first.asString());
    assertThat(helper.history()).containsExactly("INVITATION_SENT PERSON");
    sentToken();

    invite(form, NAME, CORRECTED).then().statusCode(409).body("code", equalTo("form-used"));
  }

  @Test
  void twoFormsForOneAddressInviteOnce() throws Exception {
    var answers =
        helper.whileLocked(
            LOCK,
            () -> invite(UUID.randomUUID(), NAME, GUEST),
            () -> invite(UUID.randomUUID(), NAME, GUEST));
    assertThat(List.of(answers.getFirst().get().statusCode(), answers.getLast().get().statusCode()))
        .containsExactlyInAnyOrder(200, 409);
  }

  @ParameterizedTest
  @CsvSource({
    "' ', a@clinic.example, NAME_MISSING",
    ", a@clinic.example, NAME_MISSING",
    "A, not-an-address, EMAIL_WRONG",
    "A, , EMAIL_WRONG",
    "A, <kim@clinic.example>, EMAIL_WRONG",
    "A, 'kim@clinic.example,alex@clinic.example', EMAIL_WRONG",
    "A, kim@straße.example, EMAIL_WRONG",
    "' ', wrong, NAME_MISSING EMAIL_WRONG"
  })
  void aWrongFormSaysEverythingThatIsWrong(String name, String email, String wrong) {
    invite(UUID.randomUUID(), name, email)
        .then()
        .statusCode(422)
        .body("code", equalTo("invitation-wrong"))
        .body("wrong", equalTo(List.of(wrong.split(" "))));
    invite(UUID.randomUUID(), "a".repeat(201), GUEST)
        .then()
        .statusCode(422)
        .body("wrong", equalTo(List.of("NAME_TOO_LONG")));
    invite(null, NAME, GUEST).then().statusCode(400);
    sendAgain(both.one().invitation().toString(), "wrong")
        .then()
        .statusCode(422)
        .body("code", equalTo("email-wrong"));
  }

  @Test
  void whatDoesNotExistIsNotFound() {
    var nothing = UUID.randomUUID().toString();
    getIn(superAdmin, "/api/staff/practices/" + nothing + "/people").then().statusCode(404);
    postIn(
            superAdmin,
            "/api/staff/practices/" + nothing + "/invitations",
            Map.of("form", nothing, "name", NAME, "email", GUEST))
        .then()
        .statusCode(404);
    sendAgain(nothing, GUEST).then().statusCode(404);
    cancel(nothing).then().statusCode(404);
    cancel("not-an-id").then().statusCode(404);
  }

  /** JOIN_OK and OTHER_PRACTICE. */
  @Test
  void anInvitedPersonJoinsAndSeesOnlyTheirOwnPractice() {
    invited();
    var token = sentToken();
    var guestsApp = helper.open(token);
    // Until everything is right, nobody has joined.
    assertThat(stateOf(GUEST)).isEqualTo("WAITING");
    helper.finish(token, PASSWORD, "000000").then().statusCode(422);
    var session = sessionIn(helper.finish(token, PASSWORD, guestsApp.codeAt(clock.instant())));

    var own = "/api/staff/practices/" + both.one().id();
    helper
        .session(session)
        .then()
        .body("state", equalTo("SAVE_CODES"))
        .body("practice", nullValue());
    getIn(session, own).then().statusCode(403);
    var made = helper.firstCodes(session);
    SignInHelper.codesIn(made);
    session = sessionIn(helper.confirm(session, made));

    helper
        .session(session)
        .then()
        .body("state", equalTo("SIGNED_IN"))
        .body("role", equalTo("PRACTICE_ADMIN"))
        .body("practice", equalTo(both.one().id().toString()));
    getIn(session, own).then().statusCode(200).body("name", equalTo(both.one().name()));
    var others = getIn(session, "/api/staff/practices/" + both.other().id());
    var invented = getIn(session, "/api/staff/practices/" + UUID.randomUUID());
    others.then().statusCode(404).body("code", equalTo("not-found"));
    assertThat(others.asString()).isEqualTo(invented.asString());
    getIn(session, "/api/staff/practices").then().statusCode(403);
    getIn(session, own + "/people").then().statusCode(403);

    assertThat(stateOf(GUEST)).isEqualTo("JOINED");
    assertThat(helper.history())
        .containsSubsequence(
            "INVITATION_SENT PERSON", "INVITATION_ACCEPTED PERSON", "SET_UP_FINISHED PERSON");
    assertThat(
            helper.asAdministrator(
                "SELECT DISTINCT practice_id FROM core.history WHERE type <> 'SIGNED_IN'"))
        .containsExactly(both.one().id().toString());
    // Nothing is left of the email, not even what the provider called it.
    assertThat(rows("email").toString()).doesNotContain("recorded-");
    assertCannotSendRequests(session);
  }

  /** FR-1, with the practice as the database has it. */
  private void assertCannotSendRequests(String session) {
    var caller = sessions.find(session).orElseThrow().caller();
    assertThat(gate.decide(caller, Action.SEND_REQUEST)).isEqualTo(Decision.PRACTICE_NOT_CHECKED);
    assertThat(gate.decide(caller, Action.SEE_OWN_PRACTICE)).isEqualTo(Decision.ALLOWED);
  }

  /** DEAD_LINK: used, replaced, cancelled, too old and invented, with the same answer to each. */
  @Test
  void aDeadLinkSaysNothing() {
    invited();
    var used = sentToken();
    helper.finishSetUp(used);

    var other = invite(UUID.randomUUID(), NAME, CORRECTED).jsonPath().getString("id");
    var replaced = sentToken();
    sendAgain(other, CORRECTED).then().statusCode(200);
    var cancelled = sentToken();
    cancel(other).then().statusCode(204);

    invite(UUID.randomUUID(), NAME, CORRECTED).then().statusCode(200);
    var old = sentToken();
    clock.forward(Duration.ofDays(7).minusSeconds(1));
    helper.open(old);
    clock.forward(Duration.ofSeconds(1));

    var expected = post("/api/staff/set-up/open", Map.of("token", "invented"));
    expected.then().statusCode(403).body("code", equalTo("link-refused"));
    for (var dead : List.of(used, replaced, cancelled, old)) {
      var opened = post("/api/staff/set-up/open", Map.of("token", dead));
      assertThat(opened.statusCode()).isEqualTo(403);
      assertThat(opened.asString()).isEqualTo(expected.asString());
      assertThat(helper.finish(dead, PASSWORD, "000000").asString()).isEqualTo(expected.asString());
    }
  }

  @Test
  void anOldInvitationIsShownAndCanBeSentAgain() {
    var invitation = invited();
    sentToken();
    clock.forward(Duration.ofDays(7));
    superAdmin = helper.signedIn(app);
    assertThat(stateOf(GUEST)).isEqualTo("EXPIRED");

    sendAgain(invitation, GUEST).then().statusCode(200).body("state", equalTo("WAITING"));
    helper.open(sentToken());
  }

  /** The length is the one of the settings registry. */
  @Test
  void theLengthComesFromTheSettings() {
    helper.asAdministrator("INSERT INTO core.setting VALUES ('invitation.length', 1)");
    invited();
    var token = sentToken();
    assertThat(SentEmails.all().getFirst().text()).contains("for 1 day.");
    clock.forward(Duration.ofDays(1));
    post("/api/staff/set-up/open", Map.of("token", token)).then().statusCode(403);
  }

  /** REPLACED, after the first email was sent. */
  @Test
  void sendingAgainEndsTheLinkBefore() {
    var invitation = invited();
    var before = sentToken();
    helper.open(before);

    sendAgain(invitation, " Kim.Corrected@clinic.example ")
        .then()
        .statusCode(200)
        .body("id", equalTo(invitation))
        .body("email", equalTo(CORRECTED))
        .body("state", equalTo("WAITING"));

    helper.finish(before, PASSWORD, "000000").then().statusCode(403);
    var token = sentToken();
    assertThat(SentEmails.all())
        .extracting(email -> email.to())
        .containsExactlyInAnyOrder(GUEST, CORRECTED);
    assertThat(stateOf(GUEST)).isNull();
    assertThat(helper.history())
        .containsExactlyInAnyOrder(
            "INVITATION_SENT PERSON", "EMAIL_CHANGED PERSON", "INVITATION_SENT_AGAIN PERSON");
    helper.accountWithCodes(token);
    assertThat(stateOf(CORRECTED)).isEqualTo("JOINED");
  }

  /** The answer was lost, so the same page sends the same again. */
  @Test
  void aRepeatedRequestSendsNoSecondEmail() {
    var invitation = invited();
    sentToken();
    var answer = sendAgain(invitation, CORRECTED, 1);
    answer.then().statusCode(200).body("timesSent", equalTo(2));
    var token = sentToken();

    var repeated = sendAgain(invitation, CORRECTED, 1);

    repeated
        .then()
        .statusCode(200)
        .body("timesSent", equalTo(2))
        .body("emailState", equalTo("SENT"));
    worker.sendDue();
    assertThat(SentEmails.all()).hasSize(2);
    helper.open(token);
    assertThat(helper.history())
        .containsExactlyInAnyOrder(
            "INVITATION_SENT PERSON", "EMAIL_CHANGED PERSON", "INVITATION_SENT_AGAIN PERSON");
    postIn(
            superAdmin,
            "/api/staff/invitations/%s/send-again".formatted(invitation),
            Map.of("email", CORRECTED))
        .then()
        .statusCode(400);
  }

  /** Two windows that show the same state, at the same moment. */
  @Test
  void twoWindowsSendAgainOnce() throws Exception {
    var invitation = invited();
    var same =
        helper.whileLocked(
            LOCK, () -> sendAgain(invitation, GUEST, 1), () -> sendAgain(invitation, GUEST, 1));
    same.getFirst().get().then().statusCode(200).body("timesSent", equalTo(2));
    assertThat(same.getLast().get().asString()).isEqualTo(same.getFirst().get().asString());

    var different =
        helper.whileLocked(
            LOCK, () -> sendAgain(invitation, CORRECTED, 2), () -> sendAgain(invitation, GUEST, 2));
    different.getFirst().get().then().statusCode(200);
    different.getLast().get().then().statusCode(409).body("code", equalTo("form-used"));
    sentToken();
    assertThat(stateOf(CORRECTED)).isEqualTo("WAITING");
  }

  /** Joining and sending again at the same moment: whoever is first decides. */
  @Test
  void joiningMeetsSendingAgain() throws Exception {
    var invitation = invited();
    var token = sentToken();
    var answers = atTheSameMoment(invitation, token, () -> sendAgain(invitation, CORRECTED), false);
    answers.getFirst().then().statusCode(200);
    answers.getLast().then().statusCode(403).body("code", equalTo("link-refused"));
    assertThat(stateOf(CORRECTED)).isEqualTo("WAITING");

    var next = sentToken();
    answers = atTheSameMoment(invitation, next, () -> sendAgain(invitation, GUEST), true);
    answers.getFirst().then().statusCode(204);
    answers.getLast().then().statusCode(409).body("code", equalTo("invitation-ended"));
    assertThat(stateOf(CORRECTED)).isEqualTo("JOINED");
    worker.sendDue();
    assertThat(SentEmails.all()).hasSize(2);
  }

  @Test
  void joiningMeetsACancellation() throws Exception {
    var invitation = invited();
    var answers = atTheSameMoment(invitation, sentToken(), () -> cancel(invitation), false);
    answers.getFirst().then().statusCode(204);
    answers.getLast().then().statusCode(403).body("code", equalTo("link-refused"));
    assertThat(stateOf(GUEST)).isNull();

    var another = invited();
    answers = atTheSameMoment(another, sentToken(), () -> cancel(another), true);
    answers.getFirst().then().statusCode(204);
    answers.getLast().then().statusCode(409).body("code", equalTo("invitation-ended"));
    assertThat(stateOf(GUEST)).isEqualTo("JOINED");
  }

  /** Both wait for the link. The answers are in the order in which they came. */
  private List<Response> atTheSameMoment(
      String invitation, String token, Callable<Response> change, boolean joinsFirst)
      throws Exception {
    var code = helper.open(token).codeAt(clock.instant());
    Callable<Response> join = () -> helper.finish(token, PASSWORD, code);
    var lock =
        "SELECT 1 FROM core.set_up_link WHERE invitation_id = '%s' FOR UPDATE"
            .formatted(invitation);
    var answers =
        joinsFirst
            ? helper.whileLocked(lock, join, change)
            : helper.whileLocked(lock, change, join);
    return List.of(answers.getFirst().get(), answers.getLast().get());
  }

  /** Who did it, and about whom. */
  @Test
  void theHistoryNamesThePeople() {
    var invitation = invited();
    sendAgain(invitation, CORRECTED).then().statusCode(200);
    helper.finishSetUp(sentToken());
    var cancelled = invited();
    cancel(cancelled).then().statusCode(204);

    var admin =
        helper.asAdministrator("SELECT id FROM core.person WHERE role = 'SUPER_ADMIN'").getFirst();
    assertThat(
            helper.asAdministrator(
                """
                SELECT concat_ws(' ', type, actor_id, subject_id) FROM core.history
                WHERE type LIKE 'INVITATION%' OR type = 'EMAIL_CHANGED'\
                """))
        .containsExactlyInAnyOrder(
            "INVITATION_SENT %s %s".formatted(admin, invitation),
            "EMAIL_CHANGED %s %s".formatted(admin, invitation),
            "INVITATION_SENT_AGAIN %s %s".formatted(admin, invitation),
            "INVITATION_ACCEPTED %1$s %1$s".formatted(invitation),
            "INVITATION_SENT %s %s".formatted(admin, cancelled),
            "INVITATION_CANCELLED %s %s".formatted(admin, cancelled));
  }

  /** REPLACED, while the first email still waits. */
  @Test
  void anEmailThatWasReplacedIsNeverSent() {
    var invitation = invited();
    sendAgain(invitation, CORRECTED).then().statusCode(200);

    sentToken();

    assertThat(SentEmails.all()).extracting(email -> email.to()).containsExactly(CORRECTED);
  }

  @Test
  void aCancelledInvitationIsGone() {
    var invitation = invited();

    cancel(invitation).then().statusCode(204);
    cancel(invitation).then().statusCode(204);

    worker.sendDue();
    assertThat(SentEmails.all()).isEmpty();
    assertThat(stateOf(GUEST)).isNull();
    sendAgain(invitation, GUEST).then().statusCode(409).body("code", equalTo("invitation-ended"));
    assertThat(helper.history())
        .containsExactly("INVITATION_SENT PERSON", "INVITATION_CANCELLED PERSON");
  }

  @Test
  void whoJoinedCanNeitherBeCancelledNorInvitedAgain() {
    var invitation = invited();
    helper.finishSetUp(sentToken());

    cancel(invitation).then().statusCode(409).body("code", equalTo("invitation-ended"));
    sendAgain(invitation, CORRECTED)
        .then()
        .statusCode(409)
        .body("code", equalTo("invitation-ended"));
    assertThat(stateOf(GUEST)).isEqualTo("JOINED");
  }

  /** The private command can take an address that is invited. Then nothing changes at all. */
  @Test
  void nobodyJoinsWithAnAddressThatSomebodyHasByNow() {
    var invitation = invited();
    var token = sentToken();
    var guestsApp = helper.open(token);
    var before = List.of(rows("set_up_link"), rows("invitation"), rows("email"), helper.history());
    helper.asAdministrator(
        "UPDATE core.person SET email = '%s' WHERE role = 'SUPER_ADMIN'".formatted(GUEST));

    var code = guestsApp.codeAt(clock.instant());
    helper
        .finish(token, PASSWORD, code)
        .then()
        .statusCode(403)
        .body("code", equalTo("link-refused"));

    assertThat(List.of(rows("set_up_link"), rows("invitation"), rows("email"), helper.history()))
        .isEqualTo(before);
    assertThat(stateOf(GUEST)).isEqualTo("WAITING");
    // Also for the Super Admin, who can still correct it, and the link works again when it is free.
    sendAgain(invitation, GUEST).then().statusCode(409).body("code", equalTo("email-taken"));
    helper.asAdministrator(
        "UPDATE core.person SET email = '%s' WHERE role = 'SUPER_ADMIN'"
            .formatted(SignInHelper.EMAIL));
    sessionIn(helper.finish(token, PASSWORD, code));
    assertThat(stateOf(GUEST)).isEqualTo("JOINED");
  }

  /** REMEMBERED_30. */
  @Test
  void aPracticeAdminIsRememberedForThirtyDays() {
    invited();
    var guestsApp = helper.accountWithCodes(sentToken()).app();
    var computer = helper.rememberComputer(GUEST, guestsApp);

    clock.forward(Duration.ofDays(29));
    var answer = helper.signInOn(computer, GUEST, PASSWORD);
    assertThat(helper.stateOf(sessionIn(answer))).isEqualTo("SIGNED_IN");

    clock.forward(Duration.ofDays(2));
    computer = remember(answer.getCookie(COMPUTER));
    helper
        .signInOn(computer, GUEST, PASSWORD)
        .then()
        .statusCode(403)
        .body("code", equalTo("sign-in-refused"));
    sessionIn(helper.signIn(GUEST, PASSWORD, guestsApp.codeAt(clock.instant())));
  }

  /** Left over from Story 1.5: the Security page is theirs too. */
  @Test
  void aPracticeAdminRenewsCodesAndForgetsComputers() {
    invited();
    var guestsApp = helper.accountWithCodes(sentToken()).app();
    var computer = helper.rememberComputer(GUEST, guestsApp);
    clock.forward(Duration.ofSeconds(30));
    var session = sessionIn(helper.signIn(GUEST, PASSWORD, guestsApp.codeAt(clock.instant())));
    clock.forward(Duration.ofSeconds(30));

    var made = helper.newCodes(session, PASSWORD, guestsApp.codeAt(clock.instant()));
    assertThat(SignInHelper.codesIn(made)).hasSize(10);
    helper.confirm(session, made).then().statusCode(204);
    helper.forgetComputers(session).then().statusCode(204);

    assertThat(helper.isRemembered(computer)).isFalse();
  }
}
