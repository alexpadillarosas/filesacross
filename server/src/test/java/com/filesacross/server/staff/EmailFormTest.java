package com.filesacross.server.staff;

import static com.filesacross.server.testing.EmailedForm.BORN;
import static com.filesacross.server.testing.EmailedForm.NAME;
import static com.filesacross.server.testing.EmailedForm.PATIENT_EMAIL;
import static com.filesacross.server.testing.EmailedForm.PRACTICE_LOCK;
import static com.filesacross.server.testing.EmailedForm.RIGHT;
import static com.filesacross.server.testing.EmailedForm.SIGNER;
import static com.filesacross.server.testing.EmailedForm.WRONG;
import static com.filesacross.server.testing.EmailedForm.give;
import static com.filesacross.server.testing.EmailedForm.visit;
import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.getIn;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailRefusedException;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.email.ModuleEmails;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.server.testing.EmailedForm;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import io.quarkus.test.junit.QuarkusMock;
import io.restassured.response.Response;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Staff email a form to whoever signs it, and see what became of it (Story 7.1). */
@ServerTest
class EmailFormTest {

  private static final String OTHER_ADDRESS = remember("other.athome@patient.example");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject EmailedForm emailed;
  @Inject Transactions transactions;
  @Inject EmailWorker emails;
  @Inject Outbox outbox;
  @Inject EmailSender recording;
  @Inject SendingAddress from;
  @Inject UploadLinks uploadLinks;
  @Inject @Any Instance<ModuleEmails> modules;
  @Inject Gate gate;
  @Inject CleanUp cleanUp;

  @BeforeEach
  void aFormToSign() {
    emailed.prepare();
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  private static void assertRefused(Response answer, int status, String code) {
    answer.then().statusCode(status).body("code", equalTo(code));
    assertThat(answer.asString()).doesNotContain(SIGNER, NAME);
  }

  private void assertNothingHappened() {
    assertThat(emailed.grants()).isEmpty();
    assertThat(count("transfers.form_email")).isEqualTo("0");
    assertThat(count("core.email WHERE template = 'FORM_TO_SIGN'")).isEqualTo("0");
    assertThat(helper.history()).isEmpty();
  }

  private String count(String from) {
    return emailed.one("SELECT count(*) FROM " + from);
  }

  private void cleanUpNow() {
    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
  }

  // The email

  @Test
  void theEmailSaysNeitherWhomNorWhatItIsAbout() {
    var practice = emailed.both().one().name();
    // Somebody typed all of this since, and nobody has checked it.
    helper.asAdministrator(
        """
        INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox, practice_id)
        SELECT gen_random_uuid(), max(version) + 1, 'Unchecked Invention', max(abn), '0255501777',
          'unchecked@clinic.example', practice_id
        FROM core.practice_identity WHERE practice_id = '%s' GROUP BY practice_id\
        """
            .formatted(emailed.both().one().id()));
    emailed.send("  Signer.Athome@Patient.Example ").then().statusCode(204);
    var email = emailed.leaves();
    var token = SentEmails.tokenIn(email);
    var until = LocalDate.parse(emailed.progress().getString("emailed.until"));

    assertThat(email.to()).isEqualTo(SIGNER);
    assertThat(email.from()).isEqualTo(SentEmails.FROM);
    assertThat(email.sender().name()).startsWith(practice);
    assertThat(email.sender().replyTo()).isEqualTo("checked@clinic.example");
    assertThat(email.subject()).isEqualTo("A form for you to sign, from " + practice);
    assertThat(email.text())
        .contains(
            "Hello,\n\n" + practice + " asks you to read and sign a form.\n\nhttp://secure.",
            "/#sign=" + token + "\n",
            "First, the page asks for the date of birth of the person whom the form is about.",
            "The link works until " + inWords(until) + ".",
            "Please never email a copy of an ID to us.",
            "Phone us on (02) 5550 1199.",
            "If you didn't expect this email, please ignore it.");
    // Without the secret, whose letters are random and can be those of a short name.
    var all = email.toString().replace(token, "");
    assertThat(all)
        .doesNotContainIgnoringCase("unchecked")
        .doesNotContain("5550 1777")
        .doesNotContainIgnoringCase(NAME)
        .doesNotContainIgnoringCase("Zo")
        .doesNotContain(
            BORN,
            "1961",
            PATIENT_EMAIL,
            "0491",
            "QQQ-QQQ",
            "Shared Invention",
            emailed.pack(),
            emailed.staff().email());
    assertThat(all).doesNotContainIgnoringCase("record").doesNotContainIgnoringCase("patient's");
    emailed.requests().forEach(request -> assertThat(all).doesNotContain(request));

    // Whoever reads the database has no link.
    assertThat(helper.placesOf(token)).isEmpty();
    assertThat(count("core.email WHERE template = 'FORM_TO_SIGN' AND closed_link IS NOT NULL"))
        .isEqualTo("0");
    // The address is no part of the Patient.
    assertThat(
            emailed.one(
                "SELECT patient_email FROM transfers.signing_pack WHERE id = '%s'"
                    .formatted(emailed.pack())))
        .isEqualTo(PATIENT_EMAIL);
  }

  private static String inWords(LocalDate day) {
    return DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH).format(day);
  }

  /** It is still encrypted while it waits, and the History says nothing about where it went. */
  @Test
  void theHistoryHasNoAddress() {
    emailed.send(SIGNER).then().statusCode(204);
    assertThat(helper.placesOf("#sign=")).isEmpty();
    assertThat(helper.history()).containsExactly("SIGNING_LINK_EMAILED PERSON");
    assertThat(emailed.one("SELECT details::text FROM core.history")).doesNotContain("@");
    assertThat(helper.placesOf(SIGNER))
        .containsExactlyInAnyOrder("core.email.recipient", "transfers.form_email.address");
    emailed.leaves();
    assertThat(helper.placesOf(SIGNER)).contains("transfers.form_email.address");
  }

  @Test
  void aNewEmailEndsTheLastLinkAndNoCode() {
    var code = emailed.code("TABLET");
    var first = emailed.link();
    var second = emailed.link();
    assertRefused(give(null, first, RIGHT), 403, "link-refused");
    give(null, second, RIGHT).then().statusCode(200);
    visit(null, "open", Map.of("code", code)).then().statusCode(200);
  }

  /** The first one hasn't left yet. It never does. */
  @Test
  void anEmailThatWaitsGoesWhenThereIsANewerOne() {
    emailed.send(OTHER_ADDRESS).then().statusCode(204);
    emailed.send(SIGNER).then().statusCode(204);
    assertThat(emailed.leaves().to()).isEqualTo(SIGNER);
  }

  // Refused

  @Test
  void aPracticeThatNobodyCheckedEmailsNothing() {
    helper.asAdministrator("DELETE FROM core.practice_check");
    assertRefused(emailed.send(SIGNER, null), 403, "practice-not-checked");
    assertNothingHappened();
  }

  @Test
  void aSuspendedPracticeEmailsNothing() {
    practices.suspend(emailed.both().one());
    assertRefused(emailed.send(SIGNER, null), 403, "practice-suspended");
    assertNothingHappened();
  }

  /** Whatever happened to the form in the meantime. */
  @ParameterizedTest
  @ValueSource(strings = {"pack-ended", "entry-rejected"})
  void aFormThatNobodyCanSignGoesNowhere(String code) {
    if (code.equals("entry-rejected")) {
      emailed.rejectEntry();
    } else {
      helper.asAdministrator(
          "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN' WHERE pack_id = '%s'"
              .formatted(emailed.pack()));
    }
    assertRefused(emailed.send(SIGNER, null), 409, code);
    assertNothingHappened();
  }

  @Test
  void aSignedFormGoesNowhere() {
    emailed.openCode(emailed.code("TABLET")).sign().then().statusCode(204);
    assertRefused(emailed.send(SIGNER, null), 409, "pack-signed");
    assertThat(count("transfers.form_email")).isEqualTo("0");
  }

  @Test
  void onlyWhoeverIsSignedInHereEmailsIt() {
    var path = emailed.staffPath("/form/email");
    var body = Map.of("typedBy", emailed.staff().email(), "address", SIGNER);
    assertRefused(postIn("invented", path, body), 401, "not-signed-in");
    assertRefused(
        postIn(
            emailed.session(),
            path,
            Map.of("typedBy", "somebody.else@clinic.example", "address", SIGNER)),
        404,
        "not-found");
    assertRefused(
        postIn(emailed.session(), path.replace(emailed.pack(), UUID.randomUUID().toString()), body),
        404,
        "not-found");
    assertRefused(
        postIn(emailed.session(), path, Map.of("typedBy", emailed.staff().email())),
        400,
        "bad-request");
    assertNothingHappened();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "zoe",
        "zoe@",
        "zoe athome@patient.example",
        "a@patient.example, b@patient.example",
        "a@patient.example\nBcc: b@patient.example"
      })
  void whatIsNoAddressGetsNothing(String address) {
    assertRefused(emailed.send(address, null), 422, "email-wrong");
    assertNothingHappened();
  }

  /** A code is for a screen in the practice, or for a phone that scans it there. */
  @Test
  void noCodeIsForADeviceAtHome() {
    var answer =
        postIn(
            emailed.session(),
            emailed.staffPath("/form/code"),
            Map.of("typedBy", emailed.staff().email(), "device", "EMAIL"));
    assertRefused(answer, 400, "bad-request");
    assertNothingHappened();
  }

  // Twice

  /** The answer was lost, or two tabs did it. The link that whoever signs has goes on. */
  @Test
  void anOldPageSendsNoSecondOne() {
    var token = emailed.link();
    assertRefused(emailed.send(SIGNER, null), 409, "form-email-changed");
    assertRefused(emailed.send(SIGNER, UUID.randomUUID()), 409, "form-email-changed");
    give(null, token, RIGHT).then().statusCode(200);
    assertThat(count("transfers.form_email")).isEqualTo("1");
  }

  @Test
  void ofTwoAtTheSameMomentOneIsSent() throws Exception {
    var statuses = new ArrayList<Integer>();
    for (var answer :
        helper.whileLocked(
            PRACTICE_LOCK,
            () -> emailed.send(SIGNER, null),
            () -> emailed.send(OTHER_ADDRESS, null))) {
      statuses.add(answer.get().statusCode());
    }
    assertThat(statuses).containsExactlyInAnyOrder(204, 409);
    assertThat(emailed.grants()).containsExactly("SIGN_BY_EMAIL 0 f");
    assertThat(count("core.email WHERE template = 'FORM_TO_SIGN'")).isEqualTo("1");
  }

  // LIMITS

  @Test
  void oneFormGoesThreeTimesInADay() {
    clock.stopAt(clock.instant().truncatedTo(ChronoUnit.SECONDS));
    // With these, a single email that counted as a code would leave none for the tablet.
    helper.asAdministrator(
        "INSERT INTO core.setting (key, value) VALUES ('signing-code.per-day', 20)");
    emailed.code("TABLET");
    helper.asAdministrator(
        """
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_at, made_by,
          expires_at, ended_at, end_reason, practice_id)
        SELECT gen_random_uuid(), purpose, subject_id, sha256(number::text::bytea), made_at, made_by,
          expires_at, made_at, 'REPLACED', practice_id
        FROM core.access_grant, generate_series(1, 18) number WHERE purpose = 'SIGN_ON_TABLET'\
        """);
    var start = clock.instant();
    for (var sent = 0; sent < 3; sent++) {
      emailed.send(SIGNER).then().statusCode(204);
      clock.forward(Duration.ofMinutes(1));
    }
    var answer = emailed.send(SIGNER);
    assertRefused(answer, 429, "form-email-limit");
    var next = start.plus(Duration.ofDays(1));
    assertThat(Instant.parse(answer.jsonPath().getString("nextAt"))).isEqualTo(next);
    // Codes have a limit of their own, and the last link goes on.
    emailed.code("TABLET");
    give(null, SentEmails.tokenIn(emailed.leaves()), RIGHT).then().statusCode(200);

    clock.stopAt(next.minusSeconds(1));
    emailed.signInAgain();
    assertRefused(emailed.send(SIGNER), 429, "form-email-limit");
    clock.stopAt(next);
    emailed.send(SIGNER).then().statusCode(204);
  }

  /** For all forms of a practice together, whoever sends them. */
  @Test
  void onePracticeSendsOneHundredInADay() {
    clock.stopAt(clock.instant().truncatedTo(ChronoUnit.SECONDS));
    var start = clock.instant();
    emailed.send(SIGNER).then().statusCode(204);
    emailsToOtherForms(98, "somebody@patient.example");
    clock.forward(Duration.ofMinutes(1));
    emailed.send(SIGNER).then().statusCode(204);
    clock.forward(Duration.ofMinutes(1));
    var answer = emailed.send(SIGNER);
    assertRefused(answer, 429, "form-email-limit");
    var next = start.plus(Duration.ofDays(1));
    assertThat(Instant.parse(answer.jsonPath().getString("nextAt"))).isEqualTo(next);
    clock.stopAt(next.minusSeconds(1));
    emailed.signInAgain();
    assertRefused(emailed.send(SIGNER), 429, "form-email-limit");
    clock.stopAt(next);
    emailed.send(SIGNER).then().statusCode(204);
  }

  /** So that nobody floods somebody through a practice. Other addresses still get theirs. */
  @Test
  void oneAddressGetsTenInADay() {
    clock.stopAt(clock.instant().truncatedTo(ChronoUnit.SECONDS));
    var start = clock.instant();
    emailed.send(SIGNER).then().statusCode(204);
    emailsToOtherForms(8, SIGNER);
    clock.forward(Duration.ofMinutes(1));
    emailed.send(SIGNER).then().statusCode(204);
    clock.forward(Duration.ofMinutes(1));
    var answer = emailed.send(SIGNER.toUpperCase(Locale.ROOT));
    assertRefused(answer, 429, "form-email-limit");
    var next = start.plus(Duration.ofDays(1));
    assertThat(Instant.parse(answer.jsonPath().getString("nextAt"))).isEqualTo(next);
    emailed.send(OTHER_ADDRESS).then().statusCode(204);
    clock.stopAt(next);
    emailed.signInAgain();
    emailed.send(SIGNER).then().statusCode(204);
  }

  /** As if they had been sent just before, each with a link that has ended. */
  private void emailsToOtherForms(int number, String address) {
    helper.asAdministrator(
        """
        WITH other AS (
          INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_at, made_by,
            expires_at, ended_at, end_reason, practice_id)
          SELECT gen_random_uuid(), purpose, gen_random_uuid(),
            sha256(number::text::bytea), made_at, made_by, expires_at,
            made_at, 'REPLACED', practice_id
          FROM core.access_grant, generate_series(1, %d) number
          WHERE purpose = 'SIGN_BY_EMAIL' AND ended_at IS NULL
          RETURNING id, made_at, practice_id, made_by)
        INSERT INTO transfers.form_email (grant_id, pack_id, address, sent_by, made_at, last_day,
          practice_id)
        SELECT id, '%s', '%s', made_by, made_at, made_at::date + 13, practice_id FROM other
        RETURNING grant_id\
        """
            .formatted(number, emailed.pack(), address));
  }

  // RETURNED: what became of the email

  @ParameterizedTest
  @CsvSource({
    "NOT_TRIED, NOT_TRIED",
    "RETURNED, RETURNED",
    "NO_MAILBOX, NO_MAILBOX",
    "COMPLAINT, COMPLAINT",
    "DELAYED,",
    "DELIVERED,"
  })
  void whatIsReportedAboutTheEmailStandsWithIt(EmailReports.Kind kind, String problem) {
    var token = emailed.link();
    helper.asAdministrator("TRUNCATE core.history");
    report(kind);
    report(kind);
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo(problem);
    assertThat(helper.history())
        .isEqualTo(problem == null ? List.of() : List.of("SIGNING_LINK_RETURNED JOB " + problem));
    // Some arrive all the same.
    assertThat(emailed.state()).isEqualTo("SENT");
    give(null, token, RIGHT).then().statusCode(200);
  }

  /** Reports come in any order, also after a newer email. */
  @Test
  void aReportIsNeverLessThanBeforeAndOnlyAboutItsOwnEmail() {
    emailed.link();
    report(EmailReports.Kind.NO_MAILBOX);
    report(EmailReports.Kind.RETURNED);
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo("NO_MAILBOX");
    var message = newestMessage();
    emailed.link();
    helper.asAdministrator("TRUNCATE core.history");
    report(message, EmailReports.Kind.COMPLAINT);
    assertThat(emailed.progress().getString("emailed.problem")).isNull();
    // The sentence in the History says that it was an earlier one.
    assertThat(emailed.one("SELECT details ->> 'CHOICE' FROM core.history")).isEqualTo("EARLIER");
    assertThat(emailed.one("SELECT string_agg(problem, ' ') FROM transfers.form_email"))
        .isEqualTo("COMPLAINT");
  }

  /** RETURNED: the address was wrong, and Staff type another one. */
  @Test
  void whatCameBackIsSentAgainToAnotherAddress() {
    var first = emailed.link();
    report(EmailReports.Kind.NO_MAILBOX);
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo("NO_MAILBOX");
    assertThat(emailed.openRequest().getBoolean("lastEmail.isOffered")).isFalse();
    emailed.send(OTHER_ADDRESS).then().statusCode(204);
    var email = emailed.leaves();
    assertThat(email.to()).isEqualTo(OTHER_ADDRESS);
    assertThat(emailed.progress().getString("emailed.problem")).isNull();
    assertThat(emailed.state()).isEqualTo("SENT");
    assertRefused(give(null, first, RIGHT), 403, "link-refused");
    emailed.open(SentEmails.tokenIn(email)).sign().then().statusCode(204);
    assertThat(emailed.openRequest().getString("signedForm.emailedTo.address"))
        .isEqualTo(OTHER_ADDRESS);
  }

  /** What went wrong with the email is over once somebody has it. That it was spam isn't. */
  @ParameterizedTest
  @CsvSource({"RETURNED,", "NO_MAILBOX,", "COMPLAINT, COMPLAINT"})
  void aProblemEndsWhenTheLinkIsOpened(EmailReports.Kind kind, String then) {
    var token = emailed.link();
    report(kind);
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo(kind.name());
    give(null, token, WRONG).then().statusCode(422);
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo(kind.name());
    var open = emailed.open(token);
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo(then);
    open.sign().then().statusCode(204);
    assertThat(emailed.progress().getString("emailed.problem")).isNull();
  }

  /** Whoever marked it as spam gets no more from this practice, and hears from others. */
  @Test
  void whoeverMarkedItAsSpamGetsNoMore() {
    emailed.link();
    report(EmailReports.Kind.COMPLAINT);
    assertRefused(emailed.send(SIGNER), 409, "form-email-refused");
    assertRefused(emailed.send(SIGNER.toUpperCase(Locale.ROOT)), 409, "form-email-refused");
    emailed.send(OTHER_ADDRESS).then().statusCode(204);
    // It is about every form of this practice, also when the one that was marked is deleted.
    helper.asAdministrator("DELETE FROM transfers.form_email");
    assertRefused(emailed.send(SIGNER, null), 409, "form-email-refused");
    assertThat(count("transfers.form_spam_report")).isEqualTo("3");
    assertThat(helper.placesOf(SIGNER)).isEmpty();
    // The clean-up forgets nothing of that.
    clock.forward(Duration.ofDays(40));
    cleanUpNow();
    assertThat(count("transfers.form_spam_report")).isEqualTo("3");
  }

  /** It was on its way already when the first one was marked. */
  @Test
  void anEmailThatWaitsForWhoeverMarkedOneAsSpamNeverLeaves() {
    emailed.link();
    emailed.send(SIGNER).then().statusCode(204);
    report(EmailReports.Kind.COMPLAINT);
    assertNothingLeaves();
    // Nothing is wrong with the address, and another try would be refused.
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo("MARKED_BEFORE");
    assertThat(emailed.openRequest().getBoolean("lastEmail.isOffered")).isFalse();
  }

  private void assertNothingLeaves() {
    SentEmails.clear();
    emails.sendDue();
    assertThat(SentEmails.all()).isEmpty();
  }

  // NOT_POSSIBLE, while the email waits

  private enum Blocked {
    REJECTED,
    SAME_TWICE
  }

  private void block(Blocked how, boolean isBlocked) {
    if (how == Blocked.SAME_TWICE) {
      // As if the Super Admin had said now that both are one clinic.
      helper.asAdministrator(
          "SET session_replication_role = replica; UPDATE transfers.directory_entry SET"
              + " needs_approval = %s, same_as = %s WHERE id = '%s'"
                  .formatted(
                      isBlocked,
                      isBlocked ? "'%s'".formatted(emailed.both().one().directoryEntry()) : "NULL",
                      emailed.both().other().directoryEntry())
              + "; SET session_replication_role = DEFAULT");
    } else if (isBlocked) {
      emailed.rejectEntry();
    } else {
      emailed.acceptEntry();
    }
  }

  /** Nobody gets a link that opens nothing. When it opens the form again, the email leaves. */
  @ParameterizedTest
  @EnumSource(Blocked.class)
  void anEmailWaitsWhileTheFormMustBeCorrected(Blocked how) {
    emailed.send(SIGNER).then().statusCode(204);
    block(how, true);
    assertNothingLeaves();
    assertThat(emailed.waiting()).isEqualTo("1");
    assertThat(emailed.state()).isEqualTo("BLOCKED");
    assertThat(emailed.progress().getString("emailed.problem")).isNull();
    block(how, false);
    assertThat(emailed.state()).isEqualTo("SENT");
    clock.forward(Duration.ofMinutes(20));
    give(null, SentEmails.tokenIn(emailed.leaves()), RIGHT).then().statusCode(200);
  }

  /** The correction is another form, so the email goes with its link. */
  @Test
  void theCorrectionEndsAnEmailThatWaits() {
    emailed.send(SIGNER).then().statusCode(204);
    emailed.rejectEntry();
    assertNothingLeaves();
    emailed
        .change(null, null, List.of(emailed.both().one().directoryEntry()))
        .then()
        .statusCode(200);
    assertThat(emailed.waiting()).isEqualTo("0");
    assertThat(emailed.state()).isEqualTo("CHANGED");
  }

  /** The link that somebody has already. */
  @ParameterizedTest
  @EnumSource(Blocked.class)
  void aLinkThatOpensNothingIsSaid(Blocked how) {
    var token = emailed.link();
    emailed.open(token);
    assertThat(emailed.state()).isEqualTo("OPENED");
    block(how, true);
    assertThat(emailed.state()).isEqualTo("BLOCKED");
    assertThat(emailed.progress().getBoolean("emailed.endsSoon")).isFalse();
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
  }

  /** When its time is over, it is over, and no email leaves with it. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.access_grant SET ended_at = made_at, end_reason = 'NOT_POSSIBLE'",
        "UPDATE transfers.request SET sign_by = status_since + interval '1 second'"
      })
  void noEmailLeavesForALinkThatIsOver(String change) {
    emailed.send(SIGNER).then().statusCode(204);
    clock.forward(Duration.ofSeconds(2));
    // Behind the back of whatever takes the email away with it.
    helper.asAdministrator(change);
    assertNothingLeaves();
    assertThat(emailed.waiting()).isEqualTo("0");
  }

  /** The suspension gives the time back, but the email names a day that is over. */
  @ParameterizedTest
  @ValueSource(ints = {13 * 24 + 13, 20 * 24})
  void anEmailWhoseDayIsOverDoesNotLeave(int hours) {
    emailed.send(SIGNER).then().statusCode(204);
    emailed.wasSuspendedFor(Duration.ofHours(hours));
    assertNothingLeaves();
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo("TOO_LATE");
    assertThat(emailed.state()).isEqualTo("SENT");
    give(null, emailed.link(), RIGHT).then().statusCode(200);
  }

  @Test
  void anEmailLeavesOnTheDayThatItNames() {
    emailed.send(SIGNER).then().statusCode(204);
    emailed.wasSuspendedFor(Duration.ofDays(13));
    emailed.leaves();
  }

  @Test
  void theComplaintToOnePracticeStopsNoOther() {
    emailed.link();
    report(EmailReports.Kind.COMPLAINT);
    var other = emailed.both().other();
    practices.check(other, "0255501188");
    var staff = practices.person(other, "STAFF");
    postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/signing-packs/%s/form/email"
                .formatted(other.id(), other.signingPack()),
            Map.of("typedBy", staff.email(), "address", SIGNER))
        .then()
        .statusCode(204);
  }

  /** Only when the provider said no does anybody know that it didn't leave. */
  @ParameterizedTest
  @CsvSource({"true, FAILED", "false, UNCLEAR"})
  void anEmailThatNeverLeftIsSaid(boolean isRefused, String problem) {
    emailed.send(SIGNER).then().statusCode(204);
    helper.asAdministrator("TRUNCATE core.history");
    for (var time = 0;
        time < 40 && emailed.progress().getString("emailed.problem") == null;
        time++) {
      sendNothing(isRefused);
      clock.forward(Duration.ofHours(6));
      emailed.signInAgain();
    }
    assertThat(emailed.progress().getString("emailed.problem")).isEqualTo(problem);
    assertThat(helper.history()).containsExactly("SIGNING_LINK_RETURNED JOB " + problem);
  }

  private void sendNothing(boolean isRefused) {
    EmailSender broken =
        email -> {
          throw isRefused
              ? new EmailRefusedException("invented")
              : new IllegalStateException("Invented fault");
        };
    worker(broken, new ArrayList<>()).sendDue();
  }

  private String newestMessage() {
    return emailed.one(
        "SELECT message_id FROM core.email WHERE template = 'FORM_TO_SIGN' AND message_id IS NOT"
            + " NULL ORDER BY id DESC");
  }

  private void report(EmailReports.Kind kind) {
    report(newestMessage(), kind);
  }

  private void report(String message, EmailReports.Kind kind) {
    var reports = new ArrayList<EmailReports.Report>();
    reports.add(new EmailReports.Report(message, kind, "receipt"));
    worker(recording, reports).readReports();
    assertThat(reports).isEmpty();
  }

  private EmailWorker worker(EmailSender sender, List<EmailReports.Report> reports) {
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
    return new EmailWorker(
        transactions, outbox, sender, given, from, uploadLinks, modules, gate, clock);
  }

  // What Staff see

  @Test
  void theProgressSaysHowItStands() {
    var before = emailed.progress();
    assertThat(before.getBoolean("canEmail")).isTrue();
    assertThat(before.getMap("emailed")).isNull();
    helper.asAdministrator(
        "UPDATE core.person SET name = 'Invented Sender' WHERE id = '%s'"
            .formatted(emailed.staff().id()));
    var token = emailed.link();
    var progress = getIn(emailed.session(), emailed.staffPath("/form"));
    // Nobody is recorded for this, so it doesn't say whom it went to.
    assertThat(progress.asString()).doesNotContainIgnoringCase(SIGNER).doesNotContain("address");
    progress
        .then()
        .body("emailed.form", notNullValue())
        .body("emailed.by", equalTo("Invented Sender"))
        .body("emailed.at", notNullValue())
        .body("emailed.endsSoon", equalTo(false))
        .body("emailed.state", equalTo("SENT"))
        // The code on a screen has its own.
        .body("stage", equalTo("NOT_OPEN"));
    give(null, token, WRONG).then().statusCode(422);
    assertThat(emailed.state()).isEqualTo("SENT");
    var open = emailed.open(token);
    assertThat(emailed.state()).isEqualTo("OPENED");
    open.sign().then().statusCode(204);
    assertThat(emailed.state()).isEqualTo("SIGNED");
    // Nobody has looked at the Patient with that.
    assertThat(helper.history()).noneMatch(entry -> entry.startsWith("REQUEST_OPENED"));
  }

  /** Where it went is about the Patient or somebody near, so whoever reads it is recorded. */
  @Test
  void theAddressComesWithARecordedOpening() {
    assertThat(emailed.openRequest().getMap("lastEmail")).isNull();
    emailed.link();
    var openings = Integer.parseInt(count("transfers.request_opening"));
    var opened = emailed.openRequest();
    // "Viewed by" says so.
    assertThat(count("transfers.request_opening")).isEqualTo("" + (openings + 1));
    assertThat(opened.getString("lastEmail.form"))
        .isEqualTo(emailed.progress().getString("emailed.form"));
    assertThat(opened.getString("lastEmail.address")).isEqualTo(SIGNER);
    assertThat(opened.getMap("signedForm")).isNull();
  }

  /** Not when it belongs to somebody who doesn't sign any more, or to an earlier address. */
  @ParameterizedTest
  @CsvSource({
    "phone, 0491570157, true",
    "name, Zoë Invented-Othername, true",
    "email, zoe.other@patient.example, false",
    "someoneElseSigns, true, false"
  })
  void theLastAddressIsOfferedWhileItFits(String field, String value, boolean isOffered) {
    emailed.link();
    assertThat(emailed.openRequest().getBoolean("lastEmail.isOffered")).isTrue();
    emailed
        .change(field, field.equals("someoneElseSigns") ? (Object) true : remember(value))
        .then()
        .statusCode(200);
    assertThat(emailed.openRequest().getBoolean("lastEmail.isOffered")).isEqualTo(isOffered);
  }

  @Test
  void theLastThreeDaysAreSaid() {
    emailed.link();
    clock.forward(Duration.ofDays(10));
    emailed.signInAgain();
    assertThat(emailed.progress().getBoolean("emailed.endsSoon")).isFalse();
    clock.forward(Duration.ofDays(2));
    emailed.signInAgain();
    assertThat(emailed.progress().getBoolean("emailed.endsSoon")).isTrue();
    clock.forward(Duration.ofDays(3));
    emailed.signInAgain();
    assertThat(emailed.progress().getBoolean("emailed.endsSoon")).isFalse();
    assertThat(emailed.state()).isEqualTo("ENDED");
  }

  /** The link never lives longer than the Requests that it is for. */
  @Test
  void theLinkEndsWithTheLastRequest() {
    helper.asAdministrator("UPDATE transfers.request SET sign_by = sign_by - interval '9 days'");
    helper.asAdministrator(
        "UPDATE transfers.request SET sign_by = sign_by - interval '2 days' WHERE id = '%s'"
            .formatted(emailed.requests().getFirst()));
    emailed.send(SIGNER).then().statusCode(204);
    var email = emailed.leaves();
    var token = SentEmails.tokenIn(email);
    // It ends at noon, so the day before is the last whole one.
    var lastDay =
        emailed.one(
            """
            SELECT (max(sign_by) AT TIME ZONE 'Australia/Sydney')::date - 1
            FROM transfers.request WHERE pack_id = '%s'\
            """
                .formatted(emailed.pack()));
    assertThat(emailed.progress().getString("emailed.until")).isEqualTo(lastDay);
    assertThat(email.text())
        .contains("The link works until " + inWords(LocalDate.parse(lastDay)) + ".");
    clock.forward(Duration.ofDays(5));
    assertRefused(give(null, token, RIGHT), 403, "link-refused");
  }

  /** What was sent keeps its time. */
  @Test
  void aNewValueOfTheSettingIsForNewLinks() {
    var first = emailed.link();
    helper.asAdministrator(
        "INSERT INTO core.practice_setting (key, value, practice_id) VALUES ('form.emailed', 2, '%s')"
            .formatted(emailed.both().one().id()));
    clock.forward(Duration.ofDays(3));
    emailed.signInAgain();
    give(null, first, RIGHT).then().statusCode(200);
    var second = emailed.link();
    clock.forward(Duration.ofDays(2).minusSeconds(1));
    give(null, second, RIGHT).then().statusCode(200);
    clock.forward(Duration.ofSeconds(1));
    assertRefused(give(null, second, RIGHT), 403, "link-refused");
  }

  // OFF

  /** Nobody can send another one. What was sent before goes on, also when it still waits. */
  @Test
  void nothingIsEmailedWhileTheSwitchIsOff() {
    var token = emailed.link();
    QuarkusMock.installMockForType(new FormByEmail("", "test"), FormByEmail.class);
    var progress = emailed.progress();
    assertThat(progress.getBoolean("canEmail")).isFalse();
    assertThat(progress.getString("emailed.state")).isEqualTo("SENT");
    assertRefused(emailed.send(SIGNER), 404, "not-found");
    assertThat(count("transfers.form_email")).isEqualTo("1");
    give(null, token, RIGHT).then().statusCode(200);
  }
}
