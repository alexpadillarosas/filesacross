package com.filesacross.server.staff;

import static com.filesacross.server.testing.RemindedRequests.moment;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SeenTasks;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TaskWays;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The Patient, or whoever signed, hears what became of a Request by email, or somebody must phone
 * them (Story 5.9, FR-24). PersonEmailTest has the words, and for which change each one is.
 */
@ServerTest
class PatientMessagesTest {

  private static final String PATIENT = "mia.told@patient.example";
  private static final String SIGNER = "sig.told@signer.example";

  /** Until an email that had to wait is looked at again. */
  private static final Duration LOOK_AGAIN = Duration.ofMinutes(16);

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject TaskWays ways;
  @Inject SeenTasks seen;
  @Inject EmailWorker emails;
  @Inject Transactions transactions;
  @Inject LinkKeys keys;
  @Inject Sendings sendings;

  @BeforeEach
  void aPatientWithAnEmailAddress() {
    ways.begin();
    changeForm("patient_email = '%s', patient_phone = '0491570156'".formatted(PATIENT));
    // Otherwise each one is one of several.
    helper.asAdministrator(
        "DELETE FROM transfers.request_opening WHERE request_id = '%1$s'; DELETE FROM transfers.request WHERE id = '%1$s'"
            .formatted(all.one().request()));
  }

  @AfterEach
  void runNormally() {
    clock.runNormally();
  }

  // What is there

  private void behindTheDatabase(String sql) {
    helper.asAdministrator("SET LOCAL session_replication_role = replica; " + sql);
  }

  private void changeForm(String what) {
    behindTheDatabase(
        "UPDATE transfers.signing_pack SET %s WHERE id = '%s'"
            .formatted(what, all.one().signingPack()));
  }

  /** Somebody else signed the form of the first practice. */
  private void signedBySomebodyElse(String email) {
    changeForm("someone_else_signs = true, signed_at = prepared_at");
    behindTheDatabase(
        """
        INSERT INTO transfers.signer (pack_id, name, phone, email, authority, practice_id)
        VALUES ('%s', 'Signa Tory-Invented', '0491570157', %s, 'PARENT', '%s')\
        """
            .formatted(
                all.one().signingPack(),
                email == null ? "NULL" : "'" + email + "'",
                all.one().id()));
  }

  private void move(Sent which, Status to, ClosedReason why) {
    all.move(which.practice(), which.request(), to, why);
  }

  private void refuse(Sent which) {
    move(which, Status.REFUSED, null);
  }

  private void closeByStaff(Sent which) {
    move(which, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
  }

  private void reopen(Sent which) {
    assertThat(all.reopen(which).statusCode()).isEqualTo(204);
  }

  /** The emails to people about this Request, in the order in which they were made. */
  private List<String> rows(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', replace(template, 'PERSON_', ''), state, recipient) FROM core.email
        WHERE template LIKE 'PERSON_%%' AND about_id = '%s' ORDER BY id\
        """
            .formatted(which.request()));
  }

  /** What somebody must phone about, or has. */
  private List<String> calls(Sent which) {
    return helper.asAdministrator(
        """
        SELECT about || CASE WHEN told_at IS NULL THEN '' ELSE ' done' END
        FROM transfers.patient_call WHERE request_id = '%s' ORDER BY id\
        """
            .formatted(which.request()));
  }

  private List<String> history(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', replace(type, 'PERSON_', ''), details #>> '{CHOICE,NEW}',
          details #>> '{REASON,NEW}', details #>> '{SIGNER,NEW}') FROM core.history
        WHERE subject_id = '%s' AND type IN ('PERSON_EMAILED', 'PERSON_NOT_EMAILED')
        ORDER BY happened_at, ctid\
        """
            .formatted(which.request()));
  }

  /** The emails to people that leave now, also those that waited for another one. */
  private List<Email> leave() {
    SentEmails.clear();
    emails.sendDue();
    clock.forward(LOOK_AGAIN);
    emails.sendDue();
    return SentEmails.all().stream().filter(SentEmails::isNewsToPerson).toList();
  }

  /** Sent, and the Patient knows it. */
  private Sent told() {
    var which = all.opened();
    leave();
    assertThat(rows(which)).containsExactly("SENT SENT");
    return which;
  }

  private void report(Sent which, PatientMessage message, EmailReports.Kind kind) {
    ways.report(
        all.ask(
            "SELECT message_id FROM core.email WHERE about_id = '%s' AND template = 'PERSON_%s' ORDER BY id DESC"
                .formatted(which.request(), message)),
        kind);
  }

  /** Both of what the page says before the press. */
  private String says(Sent which, String where) {
    var page = all.page(which);
    var telling = page.getString(where + ".telling");
    return telling == null ? null : telling + " " + page.getString(where + ".reader");
  }

  // SENT and AGAIN

  /** To the Patient, from this practice, and answers go to its inbox. */
  @Test
  void whoeverAskedHearsThatItWasSent() {
    var which = all.sent();
    assertThat(leave())
        .singleElement()
        .satisfies(email -> {
          assertThat(email.to()).isEqualTo(PATIENT);
          assertThat(email.sender().replyTo()).isEqualTo("checked@clinic.example");
          assertThat(email.text()).contains("We have sent your request for records");
        });
    assertThat(rows(which)).containsExactly("SENT SENT");
    assertThat(history(which)).containsExactly("EMAILED SENT PATIENT");
    assertThat(calls(which)).isEmpty();
  }

  /** However often it is sent, for whatever reason. */
  @Test
  void itIsSaidOnlyOnceThatItWasSent() {
    var which = told();
    refuse(which);
    which = all.sendAgain(which);
    practices.replaceAddress(all.two(), which.entry(), "third@middle.example");
    which = all.sendAgain(ways.sentTo(which, "third@middle.example"));
    clock.forward(Duration.ofDays(2));
    closeByStaff(which);
    reopen(which);
    which = all.sendReopened(which);
    all.move(which, Status.COMPLETE);
    all.sendAgain(which);
    leave();
    assertThat(history(which)).filteredOn(one -> one.startsWith("EMAILED SENT")).hasSize(1);
    assertThat(rows(which)).filteredOn(one -> one.startsWith("SENT")).containsExactly("SENT SENT");
  }

  @Test
  void whatIsUndoneInTimeTellsNobody() {
    var which = all.sent();
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    closeByStaff(which);
    reopen(which);
    var staff = practices.person(all.one(), "STAFF");
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    all.press(all.one(), which.request(), "send", which.address()).then().statusCode(204);
    var version =
        all.ask(
            "SELECT sending_version FROM transfers.request WHERE id = '%s'"
                .formatted(which.request()));
    postIn(
            practices.sessionOf(staff),
            RemindedRequests.path(which, "undo"),
            Map.of("pressedBy", staff.email(), "version", Integer.parseInt(version)))
        .then()
        .statusCode(204);
    assertThat(leave()).isEmpty();
    assertThat(rows(which)).isEmpty();
    assertThat(history(which)).isEmpty();
  }

  // ARRIVED and SILENT

  /** Not when it is received, and not for more files later. */
  @Test
  void itHasArrivedWhenSomebodyConfirmedIt() {
    var which = told();
    var files = ways.receive(which, "invented one.pdf");
    leave();
    assertThat(rows(which)).containsExactly("SENT SENT");
    assertThat(says(which, "arrival")).isEqualTo("EMAIL PATIENT");
    ways.confirmFiles(which, files);
    assertThat(rows(which)).containsExactly("SENT SENT", "ARRIVED WAITING " + PATIENT);
    assertThat(leave())
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains("have arrived"));

    clock.forward(Duration.ofDays(1));
    var again = all.sendAgain(which);
    all.move(again, Status.COMPLETE);
    assertThat(leave()).isEmpty();
    assertThat(history(which)).containsExactly("EMAILED SENT PATIENT", "EMAILED ARRIVED PATIENT");
  }

  /** It came another way, and nobody has heard yet that it was asked for. */
  @Test
  void whoeverHearsThatItArrivedNeedNotHearThatItWasSent() {
    var which = all.opened();
    assertThat(rows(which)).containsExactly("SENT WAITING " + PATIENT);
    all.move(which, Status.COMPLETE);
    assertThat(rows(which)).containsExactly("ARRIVED WAITING " + PATIENT);
    assertThat(history(which))
        .containsExactly(
            "EMAILED SENT PATIENT",
            "NOT_EMAILED SENT OVERTAKEN PATIENT",
            "EMAILED ARRIVED PATIENT");
    all.sendAgain(which);
    leave();
    assertThat(rows(which)).filteredOn(one -> one.startsWith("SENT")).isEmpty();
  }

  @Test
  void nothingElseIsSaid() {
    var which = told();
    ways.answer(which, "NEEDS_HELP");
    all.move(which, Status.BEING_CHECKED);
    all.move(which, Status.RECEIVED);
    all.move(which, Status.NOT_COLLECTED);
    assertThat(leave()).isEmpty();
    assertThat(history(which)).containsExactly("EMAILED SENT PATIENT");
    assertThat(calls(which)).isEmpty();
  }

  // PROBLEM, WITHDRAWN and REFUSED_TWICE

  @ParameterizedTest
  @EnumSource(
      value = ClosedReason.class,
      names = {"EXPIRED", "CLOSED_BY_STAFF", "WITHDRAWN"})
  void anEndIsSaid(ClosedReason reason) {
    var which = told();
    var message = reason == ClosedReason.WITHDRAWN ? "WITHDRAWN" : "PROBLEM";
    move(which, Status.CLOSED, reason);
    assertThat(rows(which)).containsExactly("SENT SENT", message + " WAITING " + PATIENT);
    assertThat(leave()).hasSize(1);
    assertThat(history(which)).contains("EMAILED %s PATIENT".formatted(message));
  }

  /** 24 hours are 24 hours, also when the clocks change in between. */
  @ParameterizedTest
  @CsvSource({
    "2026-12-28T12:00, -1, 1",
    "2026-12-28T12:00, 0, 2",
    "2027-04-03T12:00, -1, 1",
    "2027-04-03T12:00, 0, 2",
    "2027-10-02T12:00, -1, 1",
    "2027-10-02T12:00, 0, 2"
  })
  void twoProblemsWithinADayAreSaidOnce(String refused, int seconds, int messages) {
    var which = told();
    clock.stopAt(moment(refused));
    refuse(which);
    clock.stopAt(moment(refused).plus(Duration.ofDays(1)).plusSeconds(seconds));
    closeByStaff(which);
    assertThat(history(which))
        .filteredOn(one -> one.startsWith("EMAILED PROBLEM"))
        .hasSize(messages);
  }

  @Test
  void howOftenADayIsASetting() {
    all.set(Setting.PROBLEM_MESSAGES_PER_DAY, 3);
    var which = told();
    for (var ends = 1; ends <= 4; ends++) {
      clock.forward(Duration.ofMinutes(1));
      closeByStaff(which);
      emails.sendDue();
      assertThat(history(which))
          .filteredOn(one -> one.startsWith("EMAILED PROBLEM"))
          .hasSize(Math.min(ends, 3));
      reopen(which);
    }
  }

  /** It told nobody, so the next one does. */
  @Test
  void aProblemThatNeverLeftDoesNotCount() {
    var which = told();
    refuse(which);
    which = all.sendAgain(which);
    // It isn't true any more, so its address is gone at once.
    assertThat(rows(which)).containsExactly("SENT SENT");
    closeByStaff(which);
    assertThat(rows(which)).containsExactly("SENT SENT", "PROBLEM WAITING " + PATIENT);
    assertThat(history(which))
        .containsExactly(
            "EMAILED SENT PATIENT",
            "EMAILED PROBLEM PATIENT",
            "NOT_EMAILED PROBLEM OVERTAKEN PATIENT",
            "EMAILED PROBLEM PATIENT");
  }

  /** Whether the call is done or not, nobody phones twice about the same. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aCallCountsLikeAnEmail(boolean isDone) {
    changeForm("patient_email = NULL");
    var which = all.opened();
    refuse(which);
    assertThat(calls(which)).containsExactly("SENT", "PROBLEM");
    if (isDone) {
      ways.told(which, ways.openCalls(which)).then().statusCode(204);
    }
    assertThat(says(which, "stop.onClosing"))
        .isEqualTo((isDone ? "TOLD_BEFORE" : "CALL") + " PATIENT");
    clock.forward(Duration.ofHours(1));
    closeByStaff(which);
    assertThat(calls(which)).hasSize(2);
  }

  // SEVERAL

  /** Also when the others are over. */
  @ParameterizedTest
  @CsvSource({"1, 0, your request", "3, 0, one of your requests", "3, 2, one of your requests"})
  void itNeverSaysWhichOrHowMany(int requests, int closed, String says) {
    var last = all.sent();
    for (var number = 1; number < requests; number++) {
      if (number <= closed) {
        closeByStaff(last);
      }
      last = all.sent();
    }
    leave();
    var reference = last.link().asked().reference();
    refuse(all.sendAgain(last));
    closeByStaff(last);
    assertThat(leave())
        .singleElement()
        .satisfies(email ->
            assertThat(email.text())
                .contains("There is a problem with " + says + ".")
                .doesNotContain("3", reference, "Middle"));
  }

  // SIGNER, NO_SIGNER and UNSIGNED

  /** Whatever happens, the address of the Patient is never in the outbox. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whoeverSignedIsTold(boolean hasEmail) {
    signedBySomebodyElse(hasEmail ? SIGNER : null);
    helper.asAdministrator(
        """
        CREATE FUNCTION core.invented_refusal() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'An email to the Patient'; END $$;
        CREATE TRIGGER invented_refusal BEFORE INSERT OR UPDATE ON core.email FOR EACH ROW
          WHEN (NEW.recipient = '%s') EXECUTE FUNCTION core.invented_refusal()\
        """
            .formatted(PATIENT));
    try {
      var which = all.opened();
      leave();
      refuse(which);
      which = all.sendAgain(which);
      leave();
      assertThat(says(which, "stop.onClosing"))
          .isEqualTo((hasEmail ? "EMAIL" : "CALL") + " SIGNER");
      closeByStaff(which);
      reopen(which);
      move(which, Status.CLOSED, ClosedReason.WITHDRAWN);
      var news = leave();
      if (hasEmail) {
        assertThat(news).singleElement().satisfies(one -> assertThat(one.to()).isEqualTo(SIGNER));
        assertThat(history(which)).contains("EMAILED WITHDRAWN SOMEONE_ELSE");
        assertThat(calls(which)).isEmpty();
      } else {
        assertThat(news).isEmpty();
        assertThat(calls(which)).containsExactly("SENT", "PROBLEM", "WITHDRAWN");
        assertThat(all.page(which).getString("waiting.calls[0].name"))
            .isEqualTo("Signa Tory-Invented");
      }
    } finally {
      helper.asAdministrator("DROP FUNCTION core.invented_refusal CASCADE");
    }
  }

  /** The status changes all the same, and the row has no number. */
  @Test
  void whenNobodyKnowsWhoSignedSomebodyPhones() {
    changeForm("someone_else_signs = true, signed_at = prepared_at");
    var which = all.opened();
    refuse(which);
    assertThat(all.statusOf(which)).isEqualTo("REFUSED");
    assertThat(rows(which)).isEmpty();
    assertThat(calls(which)).containsExactly("SENT", "PROBLEM");
    assertThat(all.page(which).getString("waiting.calls[0].phone")).isNull();
  }

  /** Nobody has signed. Whoever was going to isn't known, and it may not be for the Patient. */
  @ParameterizedTest
  @CsvSource({
    "false, CLOSED_BY_STAFF, PROBLEM",
    "false, WITHDRAWN, WITHDRAWN",
    "false, NOT_SIGNED,",
    "true, CLOSED_BY_STAFF, PROBLEM",
    "true, WITHDRAWN, WITHDRAWN",
    "true, NOT_SIGNED,"
  })
  void oneThatNobodySigned(boolean isForAnother, ClosedReason reason, String message) {
    var which = unsigned();
    changeForm("someone_else_signs = " + isForAnother);
    var reader = isForAnother ? "CALL EXPECTED_SIGNER" : "EMAIL PATIENT";
    assertThat(says(which, "stop.onClosing")).isEqualTo(reader);
    assertThat(says(which, "stop.onWithdrawal")).isEqualTo(reader);
    move(which, Status.CLOSED, reason);
    if (message == null) {
      assertThat(rows(which)).isEmpty();
      assertThat(calls(which)).isEmpty();
    } else if (isForAnother) {
      assertThat(rows(which)).isEmpty();
      assertThat(calls(which)).containsExactly(message);
      var page = all.page(which);
      assertThat(page.getBoolean("waiting.calls[0].stillToSign")).isTrue();
      assertThat(seen.of(all.one()).getBoolean("tasks[0].stillToSign")).isTrue();
    } else {
      assertThat(rows(which)).containsExactly(message + " WAITING " + PATIENT);
      assertThat(calls(which)).isEmpty();
    }
  }

  private Sent unsigned() {
    var which = all.sent();
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    behindTheDatabase(
        """
        UPDATE transfers.request SET status = 'WAITING_FOR_SIGNATURE', sent_to = NULL
        WHERE id = '%s'\
        """
            .formatted(which.request()));
    return which;
  }

  /** What belongs to it goes with it, or nothing of it could ever be deleted. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void whatNobodySignedIsDeletedWithItsMessages(boolean isForAnother) {
    var which = unsigned();
    changeForm("someone_else_signs = " + isForAnother);
    closeByStaff(which);
    leave();
    clock.forward(Duration.ofDays(29));
    all.cleanUp();
    assertThat(all.ask("SELECT count(*) FROM transfers.request")).isEqualTo("1");
    clock.forward(Duration.ofDays(2));
    all.cleanUp();
    assertThat(all.ask("SELECT count(*) FROM transfers.request")).isEqualTo("0");
    assertThat(history(which)).isEmpty();
    assertThat(calls(which)).isEmpty();
    assertThat(rows(which)).isEmpty();
  }

  // NO_EMAIL, RETURNED_LATE and SPAM

  @Test
  void withoutAnAddressEachOneIsACall() {
    changeForm("patient_email = NULL");
    var which = all.opened();
    assertThat(says(which, "stop.onClosing")).isEqualTo("CALL PATIENT");
    all.move(which, Status.COMPLETE);
    which = all.sendAgain(which);
    clock.forward(Duration.ofSeconds(1));
    closeByStaff(which);
    assertThat(calls(which)).containsExactly("SENT", "ARRIVED", "PROBLEM");
    assertThat(rows(which)).isEmpty();
    assertThat(history(which)).isEmpty();
    // The end is the newest news, and it is the one to begin with.
    assertThat(all.page(which).getList("waiting.reasons.message"))
        .containsExactly("SENT", "ARRIVED", "PROBLEM");
    seen.areTheSameEverywhere(all.one(), practices.person(all.one(), "STAFF"));
  }

  private Sent after(PatientMessage message) {
    var which = told();
    switch (message) {
      case SENT -> {}
      case ARRIVED -> all.move(which, Status.COMPLETE);
      case PROBLEM -> refuse(which);
      case WITHDRAWN -> move(which, Status.CLOSED, ClosedReason.WITHDRAWN);
    }
    leave();
    return which;
  }

  /** The newest about this Request, and still true. */
  @ParameterizedTest
  @CsvSource({
    "SENT, NOT_TRIED",
    "SENT, RETURNED",
    "SENT, NO_MAILBOX",
    "SENT, COMPLAINT",
    "ARRIVED, NOT_TRIED",
    "ARRIVED, RETURNED",
    "ARRIVED, NO_MAILBOX",
    "ARRIVED, COMPLAINT",
    "PROBLEM, NOT_TRIED",
    "PROBLEM, RETURNED",
    "PROBLEM, NO_MAILBOX",
    "PROBLEM, COMPLAINT",
    "WITHDRAWN, NOT_TRIED",
    "WITHDRAWN, RETURNED",
    "WITHDRAWN, NO_MAILBOX",
    "WITHDRAWN, COMPLAINT"
  })
  void oneThatCameBackIsACall(PatientMessage message, EmailReports.Kind kind) {
    var which = after(message);
    report(which, message, kind);
    assertThat(calls(which)).containsExactly(message.name());
    assertThat(history(which))
        .endsWith(
            "NOT_EMAILED %s %s PATIENT"
                .formatted(
                    message,
                    switch (kind) {
                      case NOT_TRIED -> "NOT_DELIVERED";
                      case COMPLAINT -> "MARKED_AS_SPAM";
                      default -> "CAME_BACK";
                    }));
    // The same said twice is one call.
    report(which, message, kind);
    assertThat(calls(which)).hasSize(1);
  }

  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"DELAYED", "DELIVERED"})
  void aDelayIsNoCall(EmailReports.Kind kind) {
    var which = after(PatientMessage.PROBLEM);
    report(which, PatientMessage.PROBLEM, kind);
    assertThat(calls(which)).isEmpty();
    assertThat(history(which)).noneMatch(one -> one.startsWith("NOT_EMAILED"));
  }

  /** Nobody phones about what isn't so any more. */
  @ParameterizedTest
  @CsvSource({
    "SENT, RETURNED",
    "SENT, NO_MAILBOX",
    "SENT, COMPLAINT",
    "SENT, NOT_TRIED",
    "PROBLEM, RETURNED",
    "PROBLEM, NO_MAILBOX",
    "PROBLEM, COMPLAINT",
    "PROBLEM, NOT_TRIED",
    "ARRIVED, RETURNED",
    "ARRIVED, NO_MAILBOX",
    "ARRIVED, COMPLAINT",
    "ARRIVED, NOT_TRIED"
  })
  void anOldOneThatCameBackIsNoCall(PatientMessage message, EmailReports.Kind kind) {
    var which = after(message);
    if (message == PatientMessage.ARRIVED) {
      which = all.sendAgain(which);
    }
    move(which, Status.CLOSED, ClosedReason.WITHDRAWN);
    leave();
    report(which, message, kind);
    assertThat(calls(which)).isEmpty();
    assertThat(history(which))
        .filteredOn(one -> one.startsWith("NOT_EMAILED " + message))
        .hasSize(1);
  }

  /** It went to the same person, so the next one would come back too. */
  @Test
  void afterOneCameBackEveryOneOfTheFormIsACall() {
    var which = told();
    var second = all.opened();
    leave();
    report(which, PatientMessage.SENT, EmailReports.Kind.NO_MAILBOX);
    assertThat(says(second, "stop.onClosing")).isEqualTo("CALL PATIENT");
    refuse(second);
    assertThat(calls(second)).containsExactly("PROBLEM");
    assertThat(leave()).isEmpty();
  }

  /**
   * On every form of this practice, and also for one that waits. Other practices can still write.
   */
  @Test
  void afterAMarkAsSpamNothingIsEmailedAnyMore() {
    var which = told();
    var second = all.sent();
    assertThat(rows(second)).containsExactly("SENT WAITING " + PATIENT);
    report(which, PatientMessage.SENT, EmailReports.Kind.COMPLAINT);
    assertThat(leave()).isEmpty();
    assertThat(rows(second)).containsExactly("SENT FAILED");
    assertThat(calls(second)).containsExactly("SENT");
    assertThat(history(second)).endsWith("NOT_EMAILED SENT NOT_DELIVERED PATIENT");
    // This is where an emailed form looks, too.
    assertThat(
            helper.asAdministrator(
                "SELECT practice_id || ' ' || encode(address_hash, 'hex') FROM transfers.form_spam_report"))
        .containsExactly(all.one().id() + " " + hash(PATIENT));
  }

  private String hash(String address) {
    return HexFormat.of().formatHex(keys.hashesOfAddress(address).getFirst());
  }

  /** The other way round: it was an emailed form that they marked. */
  @Test
  void afterAFormWasMarkedAsSpamEachOneIsACall() {
    helper.asAdministrator(
        "INSERT INTO transfers.form_spam_report VALUES ('%s', '\\x%s', '%s')"
            .formatted(all.one().id(), hash(PATIENT), clock.instant()));
    var which = all.opened();
    refuse(which);
    assertThat(rows(which)).isEmpty();
    assertThat(calls(which)).containsExactly("SENT", "PROBLEM");
  }

  // NOT_LEFT, HELD and NOT_CHECKED

  /** Nobody hears that it was sent while it may never be. */
  @Test
  void itWaitsForTheEmailWithTheRequest() {
    var which = sentButNotLeft();
    helper.asAdministrator(
        "UPDATE core.email SET due_at = due_at + interval '20 days' WHERE template = 'REQUEST'");
    for (var day = 0; day < 19; day++) {
      assertThat(leave()).isEmpty();
      clock.forward(Duration.ofDays(1));
    }
    assertThat(rows(which)).containsExactly("SENT WAITING " + PATIENT);
    clock.forward(Duration.ofDays(2));
    assertThat(leave()).hasSize(1);
    assertThat(calls(which)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void withoutTheEmailWithTheRequestNobodyIsTold(boolean isRefused) {
    var which = sentButNotLeft();
    if (isRefused) {
      move(which, Status.OPENED, null);
      refuse(which);
      assertThat(rows(which)).containsExactly("PROBLEM WAITING " + PATIENT);
      return;
    }
    behindTheDatabase(
        """
        UPDATE core.email SET state = 'FAILED', recipient = NULL, subject = NULL, body = NULL,
          closed_link = NULL, sender_name = NULL, reply_to = NULL WHERE template = 'REQUEST'\
        """);
    assertThat(leave()).isEmpty();
    assertThat(rows(which)).containsExactly("SENT FAILED");
    assertThat(calls(which)).isEmpty();
    assertThat(history(which)).endsWith("NOT_EMAILED SENT OVERTAKEN PATIENT");
  }

  /** As at the moment when it left the list of Staff. */
  private Sent sentButNotLeft() {
    var which = all.sent();
    helper.asAdministrator(
        "DELETE FROM core.email WHERE template LIKE 'PERSON_%' OR template = 'REQUEST'");
    helper.asAdministrator("TRUNCATE core.history");
    closeByStaff(which);
    reopen(which);
    helper.asAdministrator("DELETE FROM core.email");
    helper.asAdministrator("TRUNCATE core.history");
    all.press(all.one(), which.request(), "send", which.address()).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(rows(which)).containsExactly("SENT WAITING " + PATIENT);
    return which;
  }

  /** A suspension holds it. After seven days it is no news that an email can bring. */
  @ParameterizedTest
  @CsvSource({"6, true", "8, false"})
  void aSuspensionHoldsIt(int days, boolean isEmailed) {
    var which = told();
    refuse(which);
    behindTheDatabase(
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'".formatted(all.one().id()));
    assertThat(leave()).isEmpty();
    clock.forward(Duration.ofDays(days));
    behindTheDatabase(
        "UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%s'".formatted(all.one().id()));
    assertThat(leave()).hasSize(isEmailed ? 1 : 0);
    assertThat(calls(which)).isEqualTo(isEmailed ? List.of() : List.of("PROBLEM"));
  }

  /** It went to an address that the form doesn't have any more. */
  @Test
  void afterTheAddressChangedSomebodyPhones() {
    var which = told();
    refuse(which);
    changeForm("patient_email = 'mia.newer@patient.example'");
    assertThat(leave()).isEmpty();
    assertThat(rows(which)).containsExactly("SENT SENT", "PROBLEM FAILED");
    assertThat(calls(which)).containsExactly("PROBLEM");
    assertThat(history(which)).endsWith("NOT_EMAILED PROBLEM NOT_DELIVERED PATIENT");
  }

  /** Then no email has a name or a number of it. */
  @Test
  void aPracticeThatWasNeverCheckedPhones() {
    var which = unsigned();
    behindTheDatabase("DELETE FROM core.practice_check");
    assertThat(says(which, "stop.onClosing")).isEqualTo("CALL PATIENT");
    closeByStaff(which);
    assertThat(all.statusOf(which)).startsWith("CLOSED");
    assertThat(rows(which)).isEmpty();
    assertThat(calls(which)).containsExactly("PROBLEM");
  }

  // BEFORE

  /** What the question says is what then happens, by the button itself. */
  @Test
  void whatTheQuestionSaysIsWhatHappens() {
    var which = told();
    assertThat(says(which, "stop.onClosing")).isEqualTo("EMAIL PATIENT");
    assertThat(says(which, "stop.onWithdrawal")).isEqualTo("EMAIL PATIENT");
    assertThat(says(which, "arrival")).isNull();
    all.close(which);
    assertThat(leave()).hasSize(1);
    reopen(which);
    assertThat(says(which, "stop.onClosing")).isEqualTo("TOLD_BEFORE PATIENT");
    assertThat(says(which, "stop.onWithdrawal")).isEqualTo("EMAIL PATIENT");
    all.close(which);
    assertThat(leave()).isEmpty();
    assertThat(history(which)).containsExactly("EMAILED SENT PATIENT", "EMAILED PROBLEM PATIENT");
  }

  /** The newest first, each with the message that it was about. */
  @Test
  void theHistorySaysWhoWasToldWhat() {
    var which = after(PatientMessage.PROBLEM);
    report(which, PatientMessage.PROBLEM, EmailReports.Kind.RETURNED);
    var page = all.page(which);
    assertThat(page.getList("history").toString()).doesNotContain(PATIENT);
    assertThat(page.getList("history.findAll { it.event?.startsWith('PERSON_') }.event"))
        .containsExactly("PERSON_NOT_EMAILED", "PERSON_EMAILED", "PERSON_EMAILED");
    assertThat(page.getList("history.findAll { it.event?.startsWith('PERSON_') }.told"))
        .containsExactly("PROBLEM", "PROBLEM", "SENT");
    assertThat(page.getString("history.find { it.event == 'PERSON_NOT_EMAILED' }.notTold"))
        .isEqualTo("CAME_BACK");
  }

  // At the same moment, and other practices

  /** The one that waits for the other finds its message and adds none. */
  @Test
  void twoEndsAtOnceAreSaidOnce() throws Exception {
    var which = told();
    var refused = CompletableFuture.runAsync(() -> refuse(which));
    var closed = CompletableFuture.runAsync(() -> closeByStaff(which));
    for (var end : List.of(refused, closed)) {
      // Once it is closed, nobody can refuse it any more.
      end.handle((_, _) -> null).get(30, TimeUnit.SECONDS);
    }
    assertThat(all.statusOf(which)).startsWith("CLOSED");
    assertThat(history(which)).filteredOn(one -> one.startsWith("EMAILED PROBLEM")).hasSize(1);
    assertThat(leave()).hasSize(1);
  }

  @Test
  void anotherPracticeSeesNothingOfIt() {
    var which = after(PatientMessage.PROBLEM);
    report(which, PatientMessage.PROBLEM, EmailReports.Kind.RETURNED);
    var found =
        transactions.run(
            PracticeScope.of(all.two().id()),
            connection -> {
              try (var question =
                      connection.prepareStatement(
                          """
                          SELECT (SELECT count(*) FROM core.history WHERE type LIKE 'PERSON_%')
                            + (SELECT count(*) FROM transfers.patient_call)
                            + (SELECT count(*) FROM core.email WHERE template LIKE 'PERSON_%')\
                          """);
                  var answer = question.executeQuery()) {
                answer.next();
                return answer.getLong(1);
              }
            });
    assertThat(found).isZero();
    assertThat(seen.ids(all.two())).isEmpty();
  }
}
