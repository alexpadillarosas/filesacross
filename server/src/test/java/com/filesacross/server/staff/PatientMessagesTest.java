package com.filesacross.server.staff;

import static com.filesacross.server.testing.RemindedRequests.moment;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender.Email;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.files.Compared;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.PersonEmails;
import com.filesacross.server.testing.RemindedRequests;
import com.filesacross.server.testing.RemindedRequests.Sent;
import com.filesacross.server.testing.SeenTasks;
import com.filesacross.server.testing.SentEmails;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TaskWays;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TestSender;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.transfers.requests.ChangeWork;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.FormWords;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.ReleaseWork;
import com.filesacross.transfers.requests.Sendings;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.StatusTable;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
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
  private static final String NEWER = "mia.newer@patient.example";
  private static final String SIGNER = "sig.told@signer.example";

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject TwoPractices practices;
  @Inject RemindedRequests all;
  @Inject TaskWays ways;
  @Inject SeenTasks seen;
  @Inject EmailWorker emails;
  @Inject PersonEmails people;
  @Inject Transactions transactions;
  @Inject LinkKeys keys;
  @Inject Sendings sendings;
  @Inject TestSender sender;
  @Inject ReleaseWork releases;
  @Inject ChangeWork changes;

  @BeforeEach
  void aPatientWithAnEmailAddress() {
    ways.begin();
    helper.asAdministrator("TRUNCATE transfers.form_spam_report");
    changeForm("patient_email = '%s', patient_phone = '0491570156'".formatted(PATIENT));
    people.stay();
  }

  @AfterEach
  void runNormally() {
    people.leaveWithOthers();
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
    changeForm("someone_else_signs = true, signed_at = prepared_at, frozen_at = prepared_at");
    behindTheDatabase(
        """
        INSERT INTO transfers.signer (pack_id, name, phone, email, authority, practice_id)
        VALUES ('%s', 'Signa Tory-Invented', '0491570157', %s, 'PARENT', '%s')\
        """
            .formatted(
                all.one().signingPack(),
                email == null ? "NULL" : "'" + email + "'",
                all.one().id()));
    behindTheDatabase(
        """
        INSERT INTO transfers.signed_form (pack_id, file_id, method, words, signed_at, practice_id)
        SELECT id, gen_random_uuid(), 'TYPED', '%5$s', signed_at, practice_id
          FROM transfers.signing_pack WHERE id = '%1$s';
        INSERT INTO transfers.signer_check (pack_id, seen, checked_by, checked_at, practice_id)
        VALUES ('%1$s', 'An invented licence', '%2$s', '%3$s', '%4$s')\
        """
            .formatted(
                all.one().signingPack(),
                all.one().practiceAdmin(),
                clock.instant(),
                all.one().id(),
                FormWords.VERSION));
  }

  /** Something is missing. What that does to the status, whatever it was before. */
  private void askAgain(Sent which) {
    move(which, Status.SENT, null);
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

  /** What somebody must phone about, or has, also what isn't shown because it isn't true now. */
  private List<String> calls(Sent which) {
    return helper.asAdministrator(
        """
        SELECT about || CASE WHEN told_at IS NULL THEN '' ELSE ' done' END
        FROM transfers.patient_call WHERE request_id = '%s' ORDER BY id\
        """
            .formatted(which.request()));
  }

  /** What somebody must phone about now, as its page says it. */
  private List<String> shown(Sent which) {
    var found = all.page(which).<String>getList("waiting.reasons.message");
    return found == null ? List.of() : found.stream().filter(Objects::nonNull).toList();
  }

  /** The IDs of these calls. */
  private List<String> shownCalls(Sent which) {
    return all.page(which).getList("waiting.calls.find { it.about == 'PATIENT' }.ids");
  }

  private List<String> history(Sent which) {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', replace(type, 'PERSON_', ''), details ->> 'CHOICE',
          details ->> 'REASON', details ->> 'SIGNER') FROM core.history
        WHERE subject_id = '%s' AND type IN ('PERSON_EMAILED', 'PERSON_NOT_EMAILED')
        ORDER BY happened_at, xmin::text::bigint, cmin::text::bigint\
        """
            .formatted(which.request()));
  }

  /** The emails to people that leave now, also those that waited for another one. */
  private List<Email> leave() {
    SentEmails.clear();
    emails.sendDue();
    clock.forward(PersonEmails.LOOK_AGAIN);
    emails.sendDue();
    return people.left();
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
    deleteTheUnsignedOne();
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
    askAgain(which);
    leave();
    assertThat(history(which)).filteredOn(one -> one.startsWith("EMAILED SENT")).hasSize(1);
    assertThat(rows(which)).filteredOn(one -> one.startsWith("SENT")).containsExactly("SENT SENT");
  }

  @Test
  void whatIsUndoneInTimeTellsNobody() {
    var which = all.ready();
    var staff = practices.person(all.one(), "STAFF");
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
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    assertThat(leave()).isEmpty();
    assertThat(rows(which)).isEmpty();
    assertThat(history(which)).isEmpty();
    assertThat(calls(which)).isEmpty();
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

    // Staff ask for more, the Old Practice sends it, and somebody confirms that, too.
    clock.forward(Duration.ofDays(1));
    ways.askForMore(which);
    // Nothing waits for the Patient now. The email to the Old Practice does, for the next step.
    assertThat(rows(which)).containsExactly("SENT SENT", "ARRIVED SENT");
    assertThat(calls(which)).isEmpty();
    var again = ways.openedForMore(which);
    ways.confirmFiles(again, ways.receive(again, "invented two.pdf"));
    assertThat(all.statusOf(which)).isEqualTo("COMPLETE");
    assertThat(leave()).isEmpty();
    assertThat(history(which)).containsExactly("EMAILED SENT PATIENT", "EMAILED ARRIVED PATIENT");
  }

  /** A file was left out, and its Old Practice can add it (Story 4.13). Gives what arrived. */
  private String incomplete(Sent which) {
    var file = sender.upload(which.link(), "invented one.pdf");
    sender.sendWithout(which.link(), file, sender.upload(which.link(), "invented two.pdf"));
    releases.runDue();
    assertThat(all.statusOf(which)).isEqualTo("RECEIVED");
    assertThat(all.page(which).getString("adding.until")).isNotNull();
    assertHearsNothing(which);
    return file;
  }

  /** Nobody is told anything but that it was sent, and the page promises nothing yet. */
  private void assertHearsNothing(Sent which) {
    assertThat(leave()).isEmpty();
    assertThat(rows(which)).containsExactly("SENT SENT");
    assertThat(calls(which)).isEmpty();
  }

  /** Neither what is missing nor what is added later. Somebody has to look at it first. */
  @Test
  void aMissingFileIsNoNews() {
    var which = told();
    var first = incomplete(which);
    var later = sender.upload(which.link(), "invented three.pdf");
    TestSender.sendMissing(which.link(), later).then().statusCode(200);
    assertHearsNothing(which);
    sender.check(later, Compared.MATCHED);
    releases.runDue();
    assertThat(all.page(which).getList("rounds")).hasSize(2);
    assertHearsNothing(which);
    assertThat(says(which, "arrival")).isEqualTo("EMAIL PATIENT");
    ways.confirmFiles(which, List.of(later, first));
    assertThat(leave())
        .singleElement()
        .satisfies(email -> assertThat(email.text()).contains("have arrived"));
    assertThat(history(which)).containsExactly("EMAILED SENT PATIENT", "EMAILED ARRIVED PATIENT");
  }

  /** Whatever ends the time to add it, and what comes afterwards, is told once, and only that. */
  @ParameterizedTest
  @CsvSource({"CONFIRMED, ARRIVED", "ADDRESS, ARRIVED", "MORE, WITHDRAWN", "TIME, PROBLEM"})
  void whileAFileCanBeAddedEachEndIsToldOnce(String end, String message) {
    var which = told();
    var file = incomplete(which);
    switch (end) {
      case "CONFIRMED" -> ways.confirmFiles(which, List.of(file));
      case "ADDRESS" -> {
        practices.replaceAddress(all.two(), which.entry(), "third@middle.example");
        changes.runDue();
        assertThat(all.page(which).getMap("adding")).isNull();
        assertHearsNothing(which);
        ways.confirmFiles(which, List.of(file));
      }
      case "MORE" -> {
        ways.askForMore(which);
        assertHearsNothing(which);
        move(which, Status.CLOSED, ClosedReason.WITHDRAWN);
      }
      case "TIME" -> {
        ways.letFilesEnd(which);
        assertHearsNothing(which);
        closeByStaff(which);
      }
      default -> throw new AssertionError(end);
    }
    which.link().post("/files", null).then().statusCode(401);
    assertThat(leave()).hasSize(1);
    assertThat(leave()).isEmpty();
    assertThat(rows(which)).containsExactly("SENT SENT", message + " SENT");
    assertThat(history(which))
        .containsExactly("EMAILED SENT PATIENT", "EMAILED %s PATIENT".formatted(message));
    assertThat(calls(which)).isEmpty();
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
    askAgain(which);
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
    emails.sendDue();
    assertThat(rows(which)).containsExactly("SENT SENT", "PROBLEM SENT");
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
    clock.forward(Duration.ofSeconds(1));
    refuse(which);
    assertThat(calls(which)).containsExactly("SENT", "PROBLEM");
    if (isDone) {
      ways.told(which, shownCalls(which)).then().statusCode(204);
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
    // One that waits for a signature is there already, and each of these is for the same form.
    for (var number = 1; number < requests; number++) {
      var other = all.sent();
      if (number <= closed) {
        closeByStaff(other);
        // The Old Practice hears of it, before the next one is sent.
        people.sendOthers();
      }
    }
    var last = all.opened();
    if (requests == 1) {
      deleteTheUnsignedOne();
    }
    assertThat(leave())
        .filteredOn(email -> email.text().contains("We have sent"))
        .hasSize(requests - closed)
        .last()
        .satisfies(email -> assertThat(email.text()).contains(says + " for records"));
    refuse(last);
    assertThat(leave())
        .singleElement()
        .satisfies(email ->
            assertThat(email.text())
                .contains("There is a problem with " + says + ".")
                .doesNotContain("3", last.link().asked().reference(), "Middle"));
  }

  private void deleteTheUnsignedOne() {
    helper.asAdministrator(
        "DELETE FROM transfers.request_opening WHERE request_id = '%s'"
            .formatted(all.one().request()));
    helper.asAdministrator(
        "DELETE FROM transfers.request WHERE id = '%s'".formatted(all.one().request()));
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
    var which = told();
    changeForm("someone_else_signs = true, signed_at = prepared_at, frozen_at = prepared_at");
    refuse(which);
    assertThat(all.statusOf(which)).isEqualTo("REFUSED");
    assertThat(rows(which)).containsExactly("SENT SENT");
    assertThat(calls(which)).containsExactly("PROBLEM");
    assertThat(shown(which)).containsExactly("PROBLEM");
    assertThat(all.page(which).getString("waiting.calls.find { it.about == 'PATIENT' }.phone"))
        .isNull();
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
      assertThat(
              seen.of(all.one())
                  .getBoolean(
                      "tasks.find { it.id == 'patient-%s' }.stillToSign"
                          .formatted(which.request())))
          .isTrue();
    } else {
      assertThat(rows(which)).containsExactly(message + " WAITING " + PATIENT);
      assertThat(calls(which)).isEmpty();
    }
  }

  /** The Request of the form that really nobody has signed. */
  private Sent unsigned() {
    return ofForm(all.one().request());
  }

  private Sent ofForm(Object request) {
    return new Sent(all.one(), null, request.toString(), null, null);
  }

  // NO_EMAIL, RETURNED_LATE and SPAM

  @Test
  void withoutAnAddressEachOneIsACall() {
    changeForm("patient_email = NULL");
    var which = all.opened();
    assertThat(shown(which)).containsExactly("SENT");
    assertThat(says(which, "stop.onClosing")).isEqualTo("CALL PATIENT");
    clock.forward(Duration.ofSeconds(1));
    all.move(which, Status.COMPLETE);
    assertThat(shown(which)).containsExactly("ARRIVED");
    askAgain(which);
    assertThat(shown(which)).containsExactly("SENT", "ARRIVED");
    clock.forward(Duration.ofSeconds(1));
    closeByStaff(which);
    assertThat(calls(which)).containsExactly("SENT", "ARRIVED", "PROBLEM");
    assertThat(rows(which)).isEmpty();
    assertThat(history(which)).isEmpty();
    assertThat(shown(which)).containsExactly("ARRIVED", "PROBLEM");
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
      askAgain(which);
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
    assertThat(rows(second)).isEmpty();
    assertThat(calls(second)).containsExactly("SENT");
    assertThat(history(second)).endsWith("NOT_EMAILED SENT NOT_DELIVERED PATIENT");
    // This is where an emailed form looks, too.
    assertThat(spamReports()).containsExactly(hash(PATIENT));
    assertThat(all.ask("SELECT practice_id FROM transfers.form_spam_report"))
        .isEqualTo(all.one().id().toString());
  }

  private List<String> spamReports() {
    return helper.asAdministrator(
        "SELECT encode(address_hash, 'hex') FROM transfers.form_spam_report");
  }

  /** The mark of somebody who signed stops their address, and not the one of the Patient. */
  @Test
  void aMarkOfWhoeverSignedIsForTheirAddress() {
    signedBySomebodyElse(SIGNER);
    var which = told();
    report(which, PatientMessage.SENT, EmailReports.Kind.COMPLAINT);
    assertThat(spamReports()).containsExactly(hash(SIGNER));
    assertThat(history(which)).endsWith("NOT_EMAILED SENT MARKED_AS_SPAM SOMEONE_ELSE");
  }

  /** What was true when it left, and is true no more. There is no newer message. */
  @ParameterizedTest
  @EnumSource(
      value = EmailReports.Kind.class,
      names = {"NOT_TRIED", "RETURNED", "NO_MAILBOX", "COMPLAINT"})
  void aProblemThatIsOverIsNoCall(EmailReports.Kind kind) {
    var which = all.sendAgain(after(PatientMessage.PROBLEM));
    leave();
    assertThat(rows(which)).containsExactly("SENT SENT", "PROBLEM SENT");
    report(which, PatientMessage.PROBLEM, kind);
    assertThat(calls(which)).isEmpty();
  }

  /** The address of the older one is gone at once, and not only when it would have left. */
  @Test
  void somethingNewerRemovesWhatWaits() {
    var which = told();
    refuse(which);
    clock.forward(Duration.ofSeconds(1));
    move(which, Status.CLOSED, ClosedReason.WITHDRAWN);
    assertThat(rows(which)).containsExactly("SENT SENT", "WITHDRAWN WAITING " + PATIENT);
    assertThat(history(which))
        .containsExactly(
            "EMAILED SENT PATIENT",
            "EMAILED PROBLEM PATIENT",
            "NOT_EMAILED PROBLEM OVERTAKEN PATIENT",
            "EMAILED WITHDRAWN PATIENT");
  }

  /**
   * That the records arrived stays true, so only the newer news removes it. At once, and not when
   * the worker comes, because its address mustn't wait in the outbox for nothing.
   */
  @Test
  void somethingNewerRemovesAlsoWhatIsStillTrue() {
    var which = told();
    all.move(which, Status.COMPLETE);
    clock.forward(Duration.ofSeconds(1));
    askAgain(which);
    assertThat(rows(which)).containsExactly("SENT SENT", "ARRIVED WAITING " + PATIENT);
    clock.forward(Duration.ofSeconds(1));
    closeByStaff(which);
    assertThat(rows(which)).containsExactly("SENT SENT", "PROBLEM WAITING " + PATIENT);
    assertThat(history(which))
        .containsExactly(
            "EMAILED SENT PATIENT",
            "EMAILED ARRIVED PATIENT",
            "NOT_EMAILED ARRIVED OVERTAKEN PATIENT",
            "EMAILED PROBLEM PATIENT");
  }

  /** The Patient heard of the sending, and has to hear now that it arrived. */
  @Test
  void anOldOneThatCameBackIsNoCallBesideANewerCall() {
    var which = told();
    changeForm("patient_email = NULL");
    all.move(which, Status.COMPLETE);
    askAgain(which);
    assertThat(calls(which)).containsExactly("ARRIVED");
    report(which, PatientMessage.SENT, EmailReports.Kind.RETURNED);
    assertThat(calls(which)).containsExactly("ARRIVED");
  }

  /** It was read, so the same within 24 hours is nothing new, although it became no call. */
  @Test
  void aProblemThatWasMarkedWasHeard() {
    var which = all.sendAgain(after(PatientMessage.PROBLEM));
    report(which, PatientMessage.PROBLEM, EmailReports.Kind.COMPLAINT);
    assertThat(says(which, "stop.onClosing")).isEqualTo("TOLD_BEFORE PATIENT");
    closeByStaff(which);
    assertThat(calls(which)).isEmpty();
    assertThat(leave()).isEmpty();
  }

  /** The one that came back is the one that doesn't count, and not the newest. */
  @Test
  void onlyTheOneThatCameBackDoesNotCount() {
    all.set(Setting.PROBLEM_MESSAGES_PER_DAY, 2);
    var which = told();
    closeByStaff(which);
    emails.sendDue();
    var first = messageOfProblem(which);
    reopen(which);
    clock.forward(Duration.ofHours(2));
    closeByStaff(which);
    emails.sendDue();
    reopen(which);
    ways.report(first, EmailReports.Kind.RETURNED);
    // The one that is left was 22 hours ago, and two are allowed.
    clock.forward(Duration.ofHours(22));
    assertThat(says(which, "stop.onClosing")).isEqualTo("CALL PATIENT");
    closeByStaff(which);
    assertThat(calls(which)).containsExactly("PROBLEM");
  }

  private String messageOfProblem(Sent which) {
    return all.ask(
        """
        SELECT message_id FROM core.email WHERE about_id = '%s' AND template = 'PERSON_PROBLEM'
        ORDER BY id DESC\
        """
            .formatted(which.request()));
  }

  // A call is there only while it is true

  /** And it is the same call again when it is true again. */
  @Test
  void aCallIsThereOnlyWhileItIsTrue() {
    changeForm("patient_email = NULL");
    var which = all.opened();
    clock.forward(Duration.ofSeconds(1));
    refuse(which);
    var problem = shownCalls(which);
    assertThat(shown(which)).containsExactly("PROBLEM");
    which = all.sendAgain(which);
    assertThat(shown(which)).containsExactly("SENT");
    // A page that is older than this can't end it.
    ways.told(which, problem).then().statusCode(409);
    assertThat(calls(which)).containsExactly("SENT", "PROBLEM");
    all.openAgain(which);
    refuse(which);
    assertThat(shownCalls(which)).isEqualTo(problem);
    ways.told(which, problem).then().statusCode(204);
    assertThat(calls(which)).containsExactly("SENT", "PROBLEM done");
    assertThat(shown(which)).isEmpty();
  }

  /** It can be older than what else they must hear. But it is how it stands now. */
  @Test
  void aProblemIsSaidLast() {
    changeForm("patient_email = NULL");
    var which = all.opened();
    clock.forward(Duration.ofSeconds(1));
    refuse(which);
    which = all.sendAgain(which);
    all.move(which, Status.COMPLETE);
    askAgain(which);
    all.move(which, Status.OPENED);
    clock.forward(Duration.ofDays(2));
    refuse(which);
    assertThat(calls(which)).containsExactly("SENT", "PROBLEM", "ARRIVED");
    assertThat(shown(which)).containsExactly("ARRIVED", "PROBLEM");
  }

  /** The page and the list ask the database, and whoever writes an email asks the same in Java. */
  @Test
  void theDatabaseKnowsTheSameTruth() throws Exception {
    var news = Class.forName("com.filesacross.transfers.requests.PatientNews");
    var field = news.getDeclaredField("SQL");
    field.setAccessible(true);
    var isTrue =
        news.getDeclaredMethod(
            "isTrue", PatientMessage.class, Status.class, ClosedReason.class, EmailState.class);
    isTrue.setAccessible(true);
    var which = sentButNotLeft();
    var states = new ArrayList<EmailState>(List.of(EmailState.values()));
    states.add(null);
    for (var state : states) {
      bringRequestEmailTo(state);
      for (var status : Status.values()) {
        for (var reason :
            status == Status.CLOSED
                ? List.of(ClosedReason.values())
                : Collections.<ClosedReason>singletonList(null)) {
          var found =
              helper.asAdministrator(
                  """
                  SELECT c.about FROM (VALUES ('SENT'), ('ARRIVED'), ('PROBLEM'), ('WITHDRAWN'))
                    AS c (about), (SELECT '%s'::uuid AS id, '%s' AS status, %s::text
                    AS closed_reason) AS r WHERE %s\
                  """
                      .formatted(
                          which.request(),
                          status,
                          reason == null ? "NULL" : "'" + reason + "'",
                          field.get(null)));
          var wanted = new ArrayList<String>();
          for (var message : PatientMessage.values()) {
            if ((boolean) isTrue.invoke(null, message, status, reason, state)) {
              wanted.add(message.name());
            }
          }
          assertThat(found)
              .as("%s %s, and its email is %s", status, reason, state)
              .containsExactlyInAnyOrderElementsOf(wanted);
        }
      }
    }
  }

  /** Only forwards, from one that waits. */
  private void bringRequestEmailTo(EmailState state) {
    if (state == null) {
      helper.asAdministrator("DELETE FROM core.email WHERE template = 'REQUEST'");
      return;
    }
    var over =
        "recipient = NULL, subject = NULL, body = NULL, closed_link = NULL, sender_name = NULL,"
            + " reply_to = NULL, try_failed = false, ";
    var sent = over + "state = 'SENT', message_id = 'recorded-invented'," + " report = ";
    behindTheDatabase(
        "UPDATE core.email SET %s WHERE template = 'REQUEST'"
            .formatted(
                switch (state) {
                  case NOT_SENT -> "try_failed = false";
                  case TRYING_AGAIN -> "try_failed = true";
                  case FAILED -> over + "state = 'FAILED', message_id = NULL, report = NULL";
                  case SENT -> sent + "NULL";
                  default -> sent + "'" + state + "'";
                }));
    assertThat(
            helper.asAdministrator(
                "SELECT %s FROM core.email e WHERE template = 'REQUEST'".formatted(EmailState.SQL)))
        .containsExactly(state.name());
  }

  // The limit for each address

  /** From one practice in 24 hours, whatever they are about. */
  @Test
  void afterTenInADaySomebodyPhones() {
    var which = told();
    for (var more = 0; more < 9; more++) {
      all.sent();
      leave();
    }
    assertThat(says(which, "stop.onClosing")).isEqualTo("CALL PATIENT");
    refuse(which);
    assertThat(calls(which)).containsExactly("PROBLEM");
    clock.forward(Duration.ofDays(1));
    var later = all.opened();
    assertThat(leave()).hasSize(1);
    assertThat(calls(later)).isEmpty();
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
    clock.forward(Duration.ofSeconds(1));
    refuse(which);
    assertThat(rows(which)).isEmpty();
    assertThat(calls(which)).containsExactly("SENT", "PROBLEM");
  }

  // NOT_LEFT, HELD and NOT_CHECKED

  /** Nobody hears that it was sent while it may never be. */
  @Test
  void itWaitsForTheEmailWithTheRequest() {
    var which = sentButNotLeft();
    assertThat(rows(which)).containsExactly("SENT WAITING " + PATIENT);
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

  /** How the email with a Request can fail to tell the Old Practice. */
  enum NotThere {
    FAILED,
    NOT_TRIED,
    RETURNED,
    NO_MAILBOX,
    /** Its address was replaced before it left. */
    REMOVED
  }

  /** Neither by email nor on the phone. The next sending tells them. */
  @ParameterizedTest
  @EnumSource(NotThere.class)
  void whileTheOldPracticeHasNoEmailNobodyHearsThatItWasSent(NotThere why) {
    for (var hasEmail : List.of(true, false)) {
      changeForm("patient_email = " + (hasEmail ? "'%s'".formatted(PATIENT) : "NULL"));
      var which = sentButNotLeft();
      lose(which, why);
      assertThat(leave()).isEmpty();
      clock.forward(Duration.ofDays(1));
      assertThat(leave()).isEmpty();
      assertThat(shown(which)).isEmpty();
      assertThat(rows(which)).isEqualTo(hasEmail ? List.of("SENT WAITING " + PATIENT) : List.of());
      assertThat(calls(which)).isEqualTo(hasEmail ? List.of() : List.of("SENT"));

      // Nobody can send it again to an address that is as it was.
      var isConfirmedAgain = why == NotThere.RETURNED || why == NotThere.NO_MAILBOX;
      var address = isConfirmedAgain ? which.address() : "third@middle.example";
      if (isConfirmedAgain) {
        ways.confirm(all.two(), which.entry(), address);
      } else if (why != NotThere.REMOVED) {
        practices.replaceAddress(all.two(), which.entry(), address);
      }
      which = all.sendAgain(ways.sentTo(which, address));
      assertThat(leave()).hasSize(hasEmail ? 1 : 0);
      assertThat(shown(which)).isEqualTo(hasEmail ? List.of() : List.of("SENT"));
      assertThat(rows(which)).isEqualTo(hasEmail ? List.of("SENT SENT") : List.of());
    }
  }

  private void lose(Sent which, NotThere why) {
    switch (why) {
      case REMOVED -> practices.replaceAddress(all.two(), which.entry(), "third@middle.example");
      case FAILED ->
          behindTheDatabase(
              """
              UPDATE core.email SET state = 'FAILED', recipient = NULL, subject = NULL,
                body = NULL, closed_link = NULL, sender_name = NULL, reply_to = NULL
              WHERE template = 'REQUEST' AND about_id = '%s'\
              """
                  .formatted(which.request()));
      case NOT_TRIED, RETURNED, NO_MAILBOX -> {
        people.sendOthers();
        ways.report(
            all.ask(
                "SELECT message_id FROM core.email WHERE template = 'REQUEST' AND about_id = '%s'"
                    .formatted(which.request())),
            EmailReports.Kind.valueOf(why.name()));
      }
    }
  }

  /** Whoever refused it has it, whatever the outbox says. */
  @Test
  void aProblemDoesNotWaitForTheEmailWithTheRequest() {
    var which = sentButNotLeft();
    move(which, Status.OPENED, null);
    refuse(which);
    assertThat(rows(which)).containsExactly("PROBLEM WAITING " + PATIENT);
    assertThat(history(which))
        .containsExactly(
            "EMAILED SENT PATIENT",
            "NOT_EMAILED SENT OVERTAKEN PATIENT",
            "EMAILED PROBLEM PATIENT");
  }

  /** As at the moment when it left the list of Staff. Nothing has left yet. */
  private Sent sentButNotLeft() {
    var which = all.ready();
    all.press(all.one(), which.request(), "send", which.address()).then().statusCode(204);
    clock.forward(Duration.ofSeconds(10));
    sendings.runDue();
    return which;
  }

  /**
   * A suspension holds it. After seven days a problem is no news that an email can bring. That it
   * was sent is asked again when it leaves, so it can wait.
   */
  @ParameterizedTest
  @CsvSource({"PROBLEM, 6, true", "PROBLEM, 8, false", "SENT, 8, true"})
  void aSuspensionHoldsIt(PatientMessage message, int days, boolean isEmailed) {
    var which = message == PatientMessage.SENT ? all.opened() : told();
    if (message == PatientMessage.PROBLEM) {
      refuse(which);
    }
    behindTheDatabase(
        "UPDATE core.practice SET status = 'SUSPENDED' WHERE id = '%s'".formatted(all.one().id()));
    assertThat(leave()).isEmpty();
    clock.forward(Duration.ofDays(days));
    behindTheDatabase(
        "UPDATE core.practice SET status = 'ACTIVE' WHERE id = '%s'".formatted(all.one().id()));
    assertThat(leave()).hasSize(isEmailed ? 1 : 0);
    assertThat(calls(which)).isEqualTo(isEmailed ? List.of() : List.of(message.name()));
  }

  // The address of the form is changed while another Request of it still waits for the signature

  /** Another Request of the form that nobody has signed. */
  private Sent another() {
    return ofForm(
        all.ask(
            """
            INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, practice_id)
            SELECT gen_random_uuid(), pack_id, '%s', 'QQQ-RRR', status, status_since, created_at,
              practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
            """
                .formatted(all.entry("NSW"), all.one().request())));
  }

  /** As Staff do it on the page of the form. Its Old Practices stay. */
  private void saveForm(String email) {
    var pack =
        "/api/staff/practices/%s/signing-packs/%s"
            .formatted(all.one().id(), all.one().signingPack());
    var staff = practices.person(all.one(), "STAFF");
    var session = practices.sessionOf(staff);
    var page = UUID.randomUUID();
    var opened = postIn(session, pack + "/open", Map.of("page", page, "openedBy", staff.email()));
    opened.then().statusCode(200);
    var form = opened.jsonPath();
    var born = LocalDate.parse(form.getString("dateOfBirth"));
    var details =
        Map.of(
            "name",
            form.getString("name"),
            "dateOfBirth",
            "%d/%d/%d".formatted(born.getDayOfMonth(), born.getMonthValue(), born.getYear()),
            "email",
            email,
            "phone",
            "0491 570 156",
            "someoneElseSigns",
            form.getBoolean("someoneElseSigns"));
    postIn(
            session,
            pack,
            Map.of(
                "version",
                form.getInt("version"),
                "typedBy",
                staff.email(),
                "page",
                page,
                "details",
                details,
                "oldPractices",
                helper.asAdministrator(
                    """
                    SELECT entry_id FROM transfers.request
                    WHERE pack_id = '%s' AND status = 'WAITING_FOR_SIGNATURE'\
                    """
                        .formatted(all.one().signingPack())),
                "shown",
                List.of()))
        .then()
        .statusCode(200);
  }

  /** It would go to an address that the form doesn't have any more. */
  @Test
  void afterTheAddressChangedSomebodyPhones() {
    var which = unsigned();
    another();
    closeByStaff(which);
    saveForm(NEWER);
    assertThat(leave()).isEmpty();
    assertThat(rows(which)).isEmpty();
    assertThat(calls(which)).containsExactly("PROBLEM");
    assertThat(history(which)).endsWith("NOT_EMAILED PROBLEM NOT_DELIVERED PATIENT");
  }

  /** It is the address that marked it, and never the one that the form has by then. */
  @Test
  void aMarkAsSpamIsForTheAddressItWentTo() {
    var which = unsigned();
    var second = another();
    closeByStaff(which);
    leave();
    saveForm(NEWER);
    report(which, PatientMessage.PROBLEM, EmailReports.Kind.COMPLAINT);
    assertThat(spamReports()).containsExactly(hash(PATIENT));
    assertThat(says(second, "stop.onClosing")).isEqualTo("EMAIL PATIENT");
    closeByStaff(second);
    assertThat(leave()).singleElement().satisfies(one -> assertThat(one.to()).isEqualTo(NEWER));
  }

  /** What came back says nothing about the right address. */
  @Test
  void aCorrectedAddressIsEmailedAgain() {
    var which = unsigned();
    var second = another();
    closeByStaff(which);
    leave();
    report(which, PatientMessage.PROBLEM, EmailReports.Kind.NO_MAILBOX);
    assertThat(says(second, "stop.onClosing")).isEqualTo("CALL PATIENT");
    saveForm(NEWER);
    assertThat(says(second, "stop.onClosing")).isEqualTo("EMAIL PATIENT");
    closeByStaff(second);
    assertThat(leave()).singleElement().satisfies(one -> assertThat(one.to()).isEqualTo(NEWER));
  }

  /** Nobody at the new address knows what the old one was told. */
  @Test
  void whatAnotherAddressWasToldDoesNotCount() {
    var which = unsigned();
    another();
    closeByStaff(which);
    leave();
    reopen(which);
    assertThat(says(which, "stop.onClosing")).isEqualTo("TOLD_BEFORE PATIENT");
    saveForm(NEWER);
    assertThat(says(which, "stop.onClosing")).isEqualTo("EMAIL PATIENT");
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
    // It can also be recorded that it arrived another way.
    assertThat(says(which, "arrival")).isEqualTo("EMAIL PATIENT");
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
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void twoEndsAtOnceAreSaidOnce(boolean isRefusedFirst) throws Exception {
    var which = told();
    Callable<Void> refusal =
        () -> {
          refuse(which);
          return null;
        };
    Callable<Void> closing =
        () -> {
          closeByStaff(which);
          return null;
        };
    var both =
        helper.whileLocked(
            "SELECT FROM transfers.request WHERE id = '%s' FOR UPDATE".formatted(which.request()),
            isRefusedFirst ? refusal : closing,
            isRefusedFirst ? closing : refusal);
    both.getFirst().get();
    if (isRefusedFirst) {
      both.getLast().get();
    } else {
      // Nobody can refuse what is closed.
      assertThatThrownBy(() -> both.getLast().get()).isInstanceOf(ExecutionException.class);
    }
    assertThat(all.statusOf(which)).startsWith("CLOSED");
    assertThat(history(which)).filteredOn(one -> one.startsWith("EMAILED PROBLEM")).hasSize(1);
    assertThat(leave()).hasSize(1);
    assertThat(calls(which)).isEmpty();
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

  // Every change of the table

  /** What is due, by the table of the story and not by the code. */
  private static String dueBy(Status to, ClosedReason reason) {
    return switch (to + (to == Status.CLOSED ? " " + reason : "")) {
      case "SENT" -> "SENT";
      case "COMPLETE" -> "ARRIVED";
      case "REFUSED", "CLOSED EXPIRED", "CLOSED NOT_SENT_IN_TIME", "CLOSED CLOSED_BY_STAFF" ->
          "PROBLEM";
      case "CLOSED WITHDRAWN" -> "WITHDRAWN";
      default -> null;
    };
  }

  /** By the only way that changes a status, with an address and without one. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void everyChangeTellsWhatTheTableSays(boolean hasEmail) {
    if (!hasEmail) {
      changeForm("patient_email = NULL");
    }
    var which = all.ready();
    var changes = 0;
    for (var change : StatusTable.ALL) {
      if (change.from() == null || change.from() == Status.CLOSED) {
        // Nobody hears of it. ReopenRequestTest has the real ways to open one again.
        assertThat(dueBy(change.to(), null)).isNull();
        continue;
      }
      for (var reason :
          change.reasons().isEmpty()
              ? Collections.<ClosedReason>singletonList(null)
              : List.copyOf(change.reasons())) {
        helper.asAdministrator("DELETE FROM core.email WHERE template <> 'REQUEST'");
        helper.asAdministrator("TRUNCATE core.history, transfers.patient_call");
        behindTheDatabase(
            """
            UPDATE transfers.request r SET status = '%s', closed_reason = NULL, closed_at = NULL,
              delete_at = NULL, sent_to = a.address, sent_mark = a.mark
            FROM transfers.directory_address a WHERE a.entry_id = r.entry_id AND r.id = '%s'\
            """
                .formatted(change.from(), which.request()));
        move(which, change.to(), reason);
        var due = dueBy(change.to(), reason);
        var as = change.from() + " to " + change.to() + " " + reason;
        assertThat(history(which))
            .as(as)
            .isEqualTo(
                due == null || !hasEmail ? List.of() : List.of("EMAILED " + due + " PATIENT"));
        assertThat(rows(which))
            .as(as)
            .isEqualTo(due == null || !hasEmail ? List.of() : List.of(due + " WAITING " + PATIENT));
        assertThat(calls(which))
            .as(as)
            .isEqualTo(due == null || hasEmail ? List.of() : List.of(due));
        changes++;
      }
    }
    assertThat(changes).isGreaterThan(StatusTable.ALL.size());
  }

  /** The Patient isn't forgotten, and the Request isn't half closed. */
  @Test
  void aFaultWhileItIsWrittenUndoesTheWholeChange() {
    var which = told();
    helper.asAdministrator(
        """
        CREATE FUNCTION core.invented_fault() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER invented_fault BEFORE INSERT ON core.email FOR EACH ROW
          WHEN (NEW.template LIKE 'PERSON\\_%') EXECUTE FUNCTION core.invented_fault()\
        """);
    var before = history(which);
    try {
      assertThatThrownBy(() -> closeByStaff(which)).isInstanceOf(RuntimeException.class);
      assertThat(all.statusOf(which)).isEqualTo("OPENED");
      assertThat(history(which)).isEqualTo(before);
      assertThat(calls(which)).isEmpty();
    } finally {
      helper.asAdministrator("DROP FUNCTION core.invented_fault CASCADE");
    }
    closeByStaff(which);
    assertThat(leave()).hasSize(1);
  }
}
