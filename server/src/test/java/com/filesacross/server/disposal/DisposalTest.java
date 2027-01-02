package com.filesacross.server.disposal;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.RandomParts.withoutIds;
import static com.filesacross.server.testing.SignInHelper.postIn;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailWorker;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.jobs.CleanUp;
import com.filesacross.core.outside.OutsideWork;
import com.filesacross.core.settings.Setting;
import com.filesacross.server.testing.OutsideFiles;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.SignedPapers;
import com.filesacross.server.testing.StoredFiles;
import com.filesacross.server.testing.TaskWays;
import com.filesacross.server.testing.TestClock;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Both;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.Disposal;
import com.filesacross.transfers.requests.EntryMoves;
import com.filesacross.transfers.requests.OpenRequests;
import com.filesacross.transfers.requests.RequestEvent;
import com.filesacross.transfers.requests.RequestLifecycle;
import com.filesacross.transfers.requests.Status;
import jakarta.inject.Inject;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What was never signed is deleted for good, and nothing else (Story 2.8, AD-6). It runs only
 * against the database that the tests start themselves.
 */
@ServerTest
class DisposalTest {

  private static final String NAME = remember("Zoë Neversigned");
  private static final String EARLIER_NAME = remember("Zoé Neverso");
  private static final String PREVIOUS_NAME = remember("Zoë Formerly-Neversigned");
  private static final String BORN = remember("1961-05-24");
  private static final String PHONE = remember("0491570158");
  private static final String EMAIL = remember("zoe.neversigned@patient.example");
  private static final String REFERENCE = "QQQ-QQQ";
  private static final String NOTE = remember("Neversigned moved to an invented island");

  @Inject SignInHelper helper;
  @Inject TestClock clock;
  @Inject OutsideWork outside;
  @Inject TwoPractices practices;
  @Inject Transactions transactions;
  @Inject RequestLifecycle lifecycle;
  @Inject OpenRequests openRequests;
  @Inject CleanUp cleanUp;
  @Inject SignedPapers papers;
  @Inject EntryMoves moves;
  @Inject EmailWorker emails;
  @Inject TaskWays ways;

  private Both both;
  private String pack;
  private String request;

  /** What the last run said. */
  private String said;

  @BeforeEach
  void aPackThatNobodySigned() {
    helper.startEmpty();
    both = practices.add();
    practices.addReceipt(both.one());
    practices.addReceipt(both.other());
    // The other practice keeps what was signed there, and who signed it.
    for (var table :
        List.of(
            "transfers.receipt",
            "transfers.signer_check",
            "transfers.signer",
            "transfers.signed_form",
            "transfers.signed_recipient",
            "core.stored_file")) {
      helper.asAdministrator(
          "DELETE FROM %s WHERE practice_id = '%s'".formatted(table, both.one().id()));
    }
    // Nor does anybody get a link to it, or send anything.
    helper.asAdministrator(
        "DELETE FROM core.upload_start WHERE practice_id = '%s'".formatted(both.one().id()));
    helper.asAdministrator(
        "DELETE FROM transfers.delivery WHERE practice_id = '%s'".formatted(both.one().id()));
    helper.asAdministrator(
        "DELETE FROM core.access_grant WHERE purpose = 'UPLOAD' AND practice_id = '%s'"
            .formatted(both.one().id()));
    StoredFiles.clear();
    pack = both.one().signingPack().toString();
    request = both.one().request().toString();
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET patient_name = '%s', previous_name = '%s',
          date_of_birth = '%s', patient_phone = '%s', patient_email = '%s' WHERE id = '%s'\
        """
            .formatted(NAME, PREVIOUS_NAME, BORN, PHONE, EMAIL, pack));
    helper.asAdministrator(
        "UPDATE transfers.request SET reference = '%s' WHERE id = '%s'"
            .formatted(REFERENCE, request));
  }

  @AfterEach
  void asBefore() {
    clock.runNormally();
  }

  private void move(String request, Status to, ClosedReason reason) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          lifecycle.change(
              connection,
              Actor.person(both.one().practiceAdmin()),
              UUID.fromString(request),
              to,
              reason);
          return null;
        });
    closedLongAgo();
  }

  /**
   * The database notes the moment with its own clock, which no test can stop. This is the earliest
   * one that lets a Request go.
   */
  private void closedLongAgo() {
    closedAgo("144 hours");
  }

  private void closedAgo(String time) {
    helper.asAdministrator(
        "UPDATE transfers.request SET closed_at = now() - interval '%s' WHERE status = 'CLOSED'"
            .formatted(time));
  }

  /** Staff close it, as they do on the page. */
  private void closeWithWords() {
    closeFor(Map.of("choice", "OTHER", "note", NOTE));
  }

  private void closeFor(Map<String, String> why) {
    var staff = practices.person(both.one(), "STAFF");
    var body = new HashMap<String, String>(why);
    body.put("status", "WAITING_FOR_SIGNATURE");
    body.put("since", helper.sinceOf(request));
    body.put("telling", "NOBODY");
    body.put("pressedBy", staff.email());
    postIn(
            practices.sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/close".formatted(both.one().id(), request),
            body)
        .then()
        .statusCode(204);
    closedLongAgo();
  }

  /** What the timer does. */
  private boolean dispose() {
    var output = new ByteArrayOutputStream();
    var isFine =
        new DisposeCommand(helper.disposalDatabase(), clock, new PrintStream(output, true, UTF_8))
            .run();
    said = output.toString(UTF_8);
    // Never whom it is about.
    assertThat(withoutIds(said)).doesNotContain("Zo", "Neversigned", "1961", PHONE, REFERENCE);
    return isFine;
  }

  /** By then, what waited for the log outside the database is written, and has no row any more. */
  private void after(int days) {
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(days)));
    outside.runDue();
  }

  private List<String> left() {
    return helper.asAdministrator(
        """
        SELECT 'request' FROM transfers.request WHERE id = '%s'
        UNION ALL SELECT 'pack' FROM transfers.signing_pack WHERE id = '%s' ORDER BY 1\
        """
            .formatted(request, pack));
  }

  private List<String> placesOf(String text) {
    return helper.placesOf(text);
  }

  /** The rows of all tables of a practice, except what the clean-up and signing in leave. */
  private List<String> rowsOf(UUID practice) {
    var rows = new ArrayList<String>();
    for (var table :
        helper.asAdministrator(
            """
            SELECT format('%I.%I', table_schema, table_name) FROM information_schema.columns
            WHERE column_name = 'practice_id' AND table_schema IN ('core', 'transfers') ORDER BY 1\
            """)) {
      helper
          .asAdministrator(
              "SELECT t::text FROM %s t WHERE practice_id = '%s' ORDER BY 1"
                  .formatted(table, practice))
          .forEach(row -> rows.add(table + " " + row));
    }
    return rows;
  }

  private List<String> facts() {
    return helper.asAdministrator(
        """
        SELECT concat_ws(' ', actor_kind, coalesce(actor_id::text, '-'), coalesce(subject_id::text, '-'),
          details, practice_id = '%s') FROM core.history WHERE type = 'REQUEST_DELETED'\
        """
            .formatted(both.one().id()));
  }

  /** DELETE: with everything that can belong to a pack that nobody signed. */
  @Test
  void nothingIsLeftButOneFact() {
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        VALUES (gen_random_uuid(), 'SIGNING_PACK_CHANGED', now(), 'PERSON', '%1$s', '%2$s',
          '{"PATIENT_NAME": {"OLD": "%3$s", "NEW": "%4$s"}}', '%5$s');
        INSERT INTO core.email (id, template, about_id, state, message_id, valid_until, due_at,
          practice_id)
        VALUES (gen_random_uuid(), 'REQUEST_ENDS_SOON', '%6$s', 'SENT', 'invented', now(), now(),
          '%5$s');
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        VALUES (gen_random_uuid(), 'SIGNING_LINK_EMAILED', now(), 'PERSON', '%1$s', '%2$s', '{}',
          '%5$s');
        INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details,
          practice_id)
        VALUES (gen_random_uuid(), 'SIGNING_LINK_RETURNED', now(), 'JOB', '%2$s',
          '{"REASON": "RETURNED"}', '%5$s');
        INSERT INTO core.email (id, template, about_id, grant_id, state, message_id, valid_until,
          due_at, practice_id)
        SELECT gen_random_uuid(), 'FORM_TO_SIGN', '%2$s', grant_id, 'SENT', 'invented-form', now(),
          now(), '%5$s' FROM transfers.form_email WHERE pack_id = '%2$s'\
        """
            .formatted(
                both.one().practiceAdmin(), pack, EARLIER_NAME, NAME, both.one().id(), request));
    // Where it was emailed to, which can be somebody else than the Patient.
    var emailedTo =
        helper
            .asAdministrator(
                "SELECT address FROM transfers.form_email WHERE pack_id = '%s'".formatted(pack))
            .getFirst();
    var deletedNote =
        helper
            .asAdministrator(
                "SELECT id FROM transfers.request_note_deletion WHERE request_id = '%s'"
                    .formatted(request))
            .getFirst();
    closeWithWords();
    var secrets =
        List.of(
            NAME,
            EARLIER_NAME,
            PREVIOUS_NAME,
            BORN,
            PHONE,
            EMAIL,
            REFERENCE,
            NOTE,
            request,
            pack,
            both.one().openForm().toString(),
            both.one().opening().toString(),
            "Invented note " + both.one().note(),
            deletedNote,
            emailedTo);
    for (var secret : secrets) {
      assertThat(placesOf(secret)).as("before: " + secret).isNotEmpty();
    }
    assertThat(placesOf(request))
        .contains(
            "core.email.about_id",
            "core.history.subject_id",
            "transfers.request.id",
            "transfers.request_opening.request_id");
    after(30);
    var others = rowsOf(both.other().id());
    var spamReports = spamReports();
    assertThat(spamReports).isNotEmpty();
    for (var table :
        List.of(
            "transfers.signed_form",
            "transfers.signer",
            "transfers.signer_check",
            "transfers.patient_check")) {
      assertThat(others).as(table).anyMatch(row -> row.startsWith(table + " "));
    }

    assertThat(dispose()).isTrue();

    for (var secret : secrets) {
      assertThat(placesOf(secret)).as("after: " + secret).isEmpty();
    }
    assertThat(facts()).containsExactly("JOB - - {} t");
    assertThat(said).startsWith("Deleted unsigned requests: 1.");
    assertThat(rowsOf(both.other().id())).isEqualTo(others);
    // Whoever marked a form as spam still gets no other one.
    assertThat(spamReports()).isEqualTo(spamReports);
    // What isn't about the Request stays: the practice itself, and who works there.
    assertThat(placesOf(both.one().practiceAdmin().toString())).contains("core.person.id");
    assertThat(
            helper.asAdministrator(
                "SELECT id FROM core.history WHERE id = '%s'".formatted(both.one().historyEntry())))
        .hasSize(1);
  }

  private List<String> spamReports() {
    return helper.asAdministrator(
        "SELECT encode(address_hash, 'hex') FROM transfers.form_spam_report WHERE practice_id = '%s'"
            .formatted(both.one().id()));
  }

  /** DELETE: with a check of the Patient that counts, was withdrawn, or ended. */
  @ParameterizedTest
  @ValueSource(strings = {"RECORDED", "WITHDRAWN", "DETAILS_CHANGED", "NOT_BELIEVED"})
  void theCheckOfThePatientGoesWithThePack(String state) {
    helper.asAdministrator(
        "DELETE FROM transfers.patient_check WHERE practice_id = '%s'".formatted(both.one().id()));
    var staff = practices.person(both.one(), "STAFF");
    var session = practices.sessionOf(staff);
    var path = "/api/staff/practices/%s/signing-packs/%s".formatted(both.one().id(), pack);
    for (var version : List.of(0, 1)) {
      var body =
          Map.of(
              "recordedBy",
              staff.email(),
              "packVersion",
              1,
              "version",
              version,
              "kind",
              version == 0 ? "PHOTO_ID_IN_PERSON" : "MATCHED",
              "knownBefore",
              true);
      postIn(session, path + "/patient-check", body).then().statusCode(200);
    }
    if (state.equals("WITHDRAWN")) {
      postIn(
              session,
              path + "/patient-check/withdraw",
              Map.of("version", 2, "withdrawnBy", staff.email()))
          .then()
          .statusCode(200);
    } else if (state.equals("DETAILS_CHANGED")) {
      postIn(
              session,
              path,
              Map.of(
                  "version",
                  1,
                  "typedBy",
                  staff.email(),
                  "page",
                  UUID.randomUUID(),
                  "details",
                  Map.of(
                      "name",
                      EARLIER_NAME,
                      "dateOfBirth",
                      BORN,
                      "email",
                      EMAIL,
                      "someoneElseSigns",
                      false),
                  "oldPractices",
                  List.of(both.one().directoryEntry()),
                  "shown",
                  List.of()))
          .then()
          .statusCode(200);
    }
    if (state.equals("NOT_BELIEVED")) {
      closeFor(Map.of("choice", state));
    } else {
      closeWithWords();
    }
    assertThat(
            helper.asAdministrator(
                "SELECT state FROM transfers.patient_check WHERE pack_id = '%s'".formatted(pack)))
        .containsExactly(state);
    assertThat(placesOf(pack)).contains("transfers.patient_check.pack_id");
    after(30);
    var others = rowsOf(both.other().id());
    assertThat(dispose()).isTrue();

    assertThat(placesOf(pack)).isEmpty();
    assertThat(left()).isEmpty();
    assertThat(facts()).containsExactly("JOB - - {} t");
    assertThat(rowsOf(both.other().id())).isEqualTo(others);
  }

  /**
   * The policy names each event that a pack can have before the signature. Without one of them,
   * nothing of such a pack could be deleted.
   */
  @Test
  void thePolicyNamesEveryEventBeforeTheSignature() {
    var onlySigned =
        EnumSet.of(
            RequestEvent.SIGNING_FINISHED,
            RequestEvent.SIGNED_FORM_OPENED,
            RequestEvent.SIGNED_FORM_CHANGED,
            RequestEvent.SIGNER_CHECKED,
            RequestEvent.SIGNER_CHECK_CORRECTED,
            RequestEvent.PAPER_FORM_CONFIRMED,
            RequestEvent.SENDING_STARTED,
            RequestEvent.SENDING_UNDONE,
            RequestEvent.SENDING_STOPPED,
            RequestEvent.SENT_EMAIL_CAME_BACK,
            RequestEvent.SENT_EMAIL_MARKED_AS_SPAM,
            RequestEvent.SENT_EMAIL_NEVER_LEFT,
            RequestEvent.REMINDER_MADE,
            RequestEvent.REMINDER_NEVER_LEFT,
            RequestEvent.REMINDERS_RAN_OUT,
            RequestEvent.REMINDER_UNCLEAR,
            RequestEvent.ANSWER_TIME_OVER,
            RequestEvent.REMINDERS_PAUSED,
            RequestEvent.PAUSE_ENDED,
            RequestEvent.REMINDER_CHOSEN,
            RequestEvent.LINK_EXTENDED,
            RequestEvent.LINK_END_WARNED,
            RequestEvent.ENDED_EMAIL_NOT_DELIVERED,
            RequestEvent.LINK_OPENED,
            RequestEvent.BROWSER_REMEMBERED,
            RequestEvent.LINK_OPENED_WITHOUT_CODE,
            RequestEvent.LINK_WRONG_CODES,
            RequestEvent.LINK_LOCKED,
            RequestEvent.LINK_UNLOCKED,
            RequestEvent.LINK_CODE_NEVER_LEFT,
            RequestEvent.LINK_CODE_CAME_BACK,
            RequestEvent.LINK_CODE_MARKED_AS_SPAM,
            RequestEvent.SIGNED_FORM_COPY_SAVED,
            RequestEvent.SIGNED_FORM_NOT_READABLE,
            RequestEvent.ADDRESS_ON_HOLD,
            RequestEvent.ADDRESS_HOLD_ENDED,
            RequestEvent.ADDRESS_REPLACED,
            RequestEvent.RECORDS_SENT,
            RequestEvent.UNSENT_FILES_DELETED,
            RequestEvent.FILES_REFUSED,
            RequestEvent.FILES_LEFT_OUT,
            RequestEvent.FILES_TAKEN_BACK,
            RequestEvent.FILES_RETURNED,
            RequestEvent.CHECK_DELAYED,
            RequestEvent.FILES_CONFIRMED,
            RequestEvent.FILE_NOT_THEIRS,
            RequestEvent.FILES_RECEIVED,
            RequestEvent.RECEIPT_NOT_DELIVERED,
            RequestEvent.FILE_DOWNLOADED,
            RequestEvent.ARRIVAL_EMAIL_NOT_DELIVERED,
            RequestEvent.SENT_FILE_REMOVED,
            RequestEvent.RECEIVED_FILES_CONFIRMED,
            RequestEvent.UNCONFIRMED_FILES_DELETED,
            RequestEvent.DELETION_WARNING_NOT_DELIVERED,
            RequestEvent.MORE_FILES_ASKED,
            RequestEvent.FILE_ANSWERED,
            RequestEvent.BLOCKED_FILES_DELETED,
            RequestEvent.BLOCKED_EMAIL_NOT_DELIVERED);
    assertThat(
            helper.asAdministrator(
                """
                SELECT (regexp_matches(qual, '''([A-Z_]+)''::text', 'g'))[1] FROM pg_policies
                WHERE policyname = 'disposal_only_unsigned' AND schemaname = 'core'
                  AND tablename = 'history'\
                """))
        .containsExactlyInAnyOrderElementsOf(
            EnumSet.complementOf(onlySigned).stream().map(Enum::name).toList());
  }

  /** DELETE: the History of the Request then has an entry that no other unsigned one has. */
  @Test
  void aRequestThatGotAnotherDeadlineGoesToo() {
    helper.asAdministrator(
        "UPDATE transfers.request SET sign_by = status_since + interval '20 days' WHERE id = '%s'"
            .formatted(request));
    var part =
        transactions.run(
            PracticeScope.of(both.one().id()),
            connection ->
                openRequests.apply(
                    connection,
                    Actor.person(both.one().practiceAdmin()),
                    Setting.REQUEST_TO_SIGN,
                    Setting.REQUEST_TO_SIGN.highest()));
    assertThat(part.changed()).isEqualTo(1);
    var entries = "SELECT type FROM core.history WHERE subject_id = '%s'".formatted(request);
    assertThat(helper.asAdministrator(entries)).contains("REQUEST_DEADLINE_CHANGED");
    closeWithWords();
    after(30);
    assertThat(dispose()).isTrue();

    assertThat(left()).isEmpty();
    assertThat(helper.asAdministrator(entries)).isEmpty();
  }

  /** DELETE: it was moved to another entry of the Directory before anybody signed (Story 3.11). */
  @Test
  void aRequestThatWasMovedGoesToo() {
    helper.asAdministrator(
        """
        SET session_replication_role = replica;
        UPDATE transfers.directory_entry SET needs_approval = true, same_as = '%s' WHERE id = '%s';
        SET session_replication_role = DEFAULT\
        """
            .formatted(both.other().directoryEntry(), both.one().directoryEntry()));
    moves.runDue();
    var entries = "SELECT type FROM core.history WHERE subject_id = '%s'".formatted(request);
    assertThat(helper.asAdministrator(entries)).contains("RECIPIENT_MERGED");
    closeWithWords();
    after(30);
    assertThat(dispose()).isTrue();

    assertThat(left()).isEmpty();
    assertThat(helper.asAdministrator(entries)).isEmpty();
  }

  /**
   * DELETE: somebody put the call to its Patient off, and somebody made it. Neither event nor row
   * may keep the Request.
   */
  @Test
  void aRequestWhosePatientWasPhonedGoesToo() {
    var staff = practices.person(both.one(), "STAFF");
    var session = practices.sessionOf(staff);
    var path = "/api/staff/practices/%s/requests/%s".formatted(both.one().id(), request);
    var page = Map.of("page", UUID.randomUUID(), "openedBy", staff.email());
    var opened = postIn(session, path + "/open", page);
    opened.then().statusCode(200);
    postIn(
            session,
            path + "/call-again",
            Map.of(
                "pressedBy",
                staff.email(),
                "about",
                "PATIENT",
                "day",
                "7/1/2027",
                "version",
                opened
                    .jsonPath()
                    .getString("waiting.calls.find { it.about == 'PATIENT' }.version")))
        .then()
        .statusCode(204);
    postIn(
            session,
            path + "/told",
            Map.of("pressedBy", staff.email(), "calls", List.of(both.one().patientCall())))
        .then()
        .statusCode(204);
    var entries = "SELECT type FROM core.history WHERE subject_id = '%s'".formatted(request);
    assertThat(helper.asAdministrator(entries)).contains("CALL_AGAIN_CHOSEN", "PERSON_TOLD");
    closeWithWords();
    after(30);
    assertThat(dispose()).isTrue();

    assertThat(left()).isEmpty();
    assertThat(helper.asAdministrator(entries)).isEmpty();
    for (var table : List.of("call_again", "patient_call")) {
      assertThat(
              helper.asAdministrator(
                  "SELECT practice_id FROM transfers.%s WHERE practice_id = '%s'"
                      .formatted(table, both.one().id())))
          .isEmpty();
    }
  }

  /**
   * DELETE: an email told the Patient of its end, came back, and became a call. When somebody else
   * was going to sign, there is only the call (Story 5.9).
   */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aRequestWithMessagesToThePatientGoesToo(boolean isForAnother) {
    // Only a practice that was checked emails.
    practices.checkCompletely(both.one(), "0255501199");
    helper.asAdministrator(
        "UPDATE transfers.signing_pack SET someone_else_signs = %s WHERE id = '%s'"
            .formatted(isForAnother, pack));
    var entries =
        "SELECT type FROM core.history WHERE subject_id = '%s' AND type LIKE 'PERSON%%' ORDER BY 1"
            .formatted(request);
    var messages =
        """
        SELECT about FROM transfers.patient_call WHERE request_id = '%1$s' AND about = 'PROBLEM'
        UNION ALL SELECT template FROM core.email
          WHERE about_id = '%1$s' AND template LIKE 'PERSON%%' ORDER BY 1\
        """
            .formatted(request);
    closeWithWords();
    if (isForAnother) {
      assertThat(helper.asAdministrator(messages)).containsExactly("PROBLEM");
      assertThat(helper.asAdministrator(entries)).isEmpty();
    } else {
      emails.sendDue();
      ways.report(
          helper
              .asAdministrator(
                  "SELECT message_id FROM core.email WHERE template = 'PERSON_PROBLEM' AND about_id = '%s'"
                      .formatted(request))
              .getFirst(),
          EmailReports.Kind.RETURNED);
      assertThat(helper.asAdministrator(messages)).containsExactly("PERSON_PROBLEM", "PROBLEM");
      assertThat(helper.asAdministrator(entries))
          .containsExactly("PERSON_EMAILED", "PERSON_NOT_EMAILED");
    }
    after(30);
    assertThat(dispose()).isTrue();

    assertThat(left()).isEmpty();
    assertThat(
            helper.asAdministrator(
                "SELECT type FROM core.history WHERE subject_id = '%s'".formatted(request)))
        .isEmpty();
    assertThat(helper.asAdministrator(messages)).isEmpty();
  }

  /** DELETE: a Practice Admin deleted a note of it before, which the History says. */
  @Test
  void aRequestWithADeletedNoteGoesToo() {
    deleteTheNote();
    var entries = "SELECT type FROM core.history WHERE subject_id = '%s'".formatted(request);
    assertThat(helper.asAdministrator(entries)).contains("NOTE_DELETED");
    closeWithWords();
    after(30);
    assertThat(dispose()).isTrue();

    assertThat(left()).isEmpty();
    assertThat(helper.asAdministrator(entries)).isEmpty();
    assertThat(placesOf(both.one().note().toString())).isEmpty();
  }

  private void deleteTheNote() {
    var admin = practices.person(both.one(), "PRACTICE_ADMIN");
    postIn(
            practices.sessionOf(admin),
            "/api/staff/practices/%s/requests/%s/notes/%s/delete"
                .formatted(both.one().id(), request, both.one().note()),
            Map.of("pressedBy", admin.email()))
        .then()
        .statusCode(204);
  }

  /**
   * The log outside the database can't be reached for a month. Nothing is lost, and nothing waits.
   */
  @Test
  void aRequestWhoseEntriesStillWaitGoesToo() {
    deleteTheNote();
    closeWithWords();
    var waiting = "SELECT subject_id FROM core.outside_entry WHERE kind = 'NOTE_DELETED'";
    assertThat(helper.asAdministrator(waiting)).containsExactly(both.one().note().toString());
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(30)));
    assertThat(dispose()).isTrue();

    assertThat(left()).isEmpty();
    assertThat(placesOf(both.one().note().toString()))
        .containsExactly("core.outside_entry.subject_id");
    outside.runDue();
    assertThat(placesOf(both.one().note().toString())).isEmpty();
    assertThat(OutsideFiles.all())
        .filteredOn(entry -> entry.contains(" NOTE_DELETED "))
        .singleElement()
        .asString()
        .contains(both.one().note().toString());
  }

  /** DELETE: also what was withdrawn, and what nobody signed in time. */
  @ParameterizedTest
  @ValueSource(strings = {"WITHDRAWN", "CLOSED_BY_STAFF", "NOT_SIGNED"})
  void whateverEndedItUnsigned(String reason) {
    move(request, Status.CLOSED, ClosedReason.valueOf(reason));
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(30)).minusMillis(1));
    assertThat(dispose()).isTrue();
    assertThat(left()).containsExactly("pack", "request");
    after(30);
    assertThat(dispose()).isTrue();
    assertThat(left()).isEmpty();
  }

  /** DELETE_AGAIN: a run that was stopped changed nothing, and the next one does it all. */
  @ParameterizedTest
  @ValueSource(strings = {"transfers.signing_pack", "core.history", "core.access_grant"})
  void aRunThatStopsHalfWayIsRepeated(String table) {
    closeWithWords();
    after(30);
    var before = rowsOf(both.one().id());
    helper.asAdministrator(
        """
        CREATE FUNCTION public.fail() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RAISE EXCEPTION 'invented'; END $$;
        CREATE TRIGGER fail BEFORE DELETE ON %s FOR EACH ROW EXECUTE FUNCTION public.fail()\
        """
            .formatted(table));
    try {
      assertThat(dispose()).isFalse();
    } finally {
      helper.asAdministrator("DROP FUNCTION public.fail CASCADE");
    }
    assertThat(said)
        .contains(
            "Request %s could not be deleted, and the next run tries again".formatted(request))
        .doesNotContain("invented");
    assertThat(rowsOf(both.one().id())).isEqualTo(before);

    assertThat(dispose()).isTrue();
    assertThat(left()).isEmpty();
    assertThat(dispose()).isTrue();
    assertThat(said).startsWith("Deleted unsigned requests: 0.");
    assertThat(facts()).hasSize(1);
  }

  /** A rule of the database can also hide a row, without an error. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "transfers.request",
        "transfers.signing_pack",
        "core.history",
        "core.access_grant",
        "core.email"
      })
  void whatTheDatabaseHidesStopsItToo(String table) {
    helper.asAdministrator(
        """
        INSERT INTO core.email (id, template, about_id, state, message_id, valid_until, due_at,
          practice_id)
        VALUES (gen_random_uuid(), 'REQUEST_ENDS_SOON', '%s', 'SENT', 'invented', now(), now(), '%s')\
        """
            .formatted(request, both.one().id()));
    closeWithWords();
    after(30);
    var before = rowsOf(both.one().id());
    helper.asAdministrator(
        """
        CREATE FUNCTION public.hide() RETURNS trigger LANGUAGE plpgsql AS
          $$ BEGIN RETURN NULL; END $$;
        CREATE TRIGGER hide BEFORE DELETE ON %s FOR EACH ROW EXECUTE FUNCTION public.hide()\
        """
            .formatted(table));
    try {
      assertThat(dispose()).isFalse();
    } finally {
      helper.asAdministrator("DROP FUNCTION public.hide CASCADE");
    }
    assertThat(said).contains("Request " + request + " could not be deleted");
    assertThat(rowsOf(both.one().id())).isEqualTo(before);
    assertThat(facts()).isEmpty();
    assertThat(dispose()).isTrue();
    assertThat(left()).isEmpty();
  }

  private String another(String reference) {
    return helper
        .asAdministrator(
            """
            INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
              created_at, practice_id)
            SELECT gen_random_uuid(), pack_id, '%s', '%s', 'WAITING_FOR_SIGNATURE', status_since,
              created_at, practice_id FROM transfers.request WHERE id = '%s' RETURNING id\
            """
                .formatted(both.other().directoryEntry(), reference, request))
        .getFirst();
  }

  /** The other Request needs the details of the Patient, until it goes too. */
  @Test
  void aPackThatAnotherRequestNeedsStays() {
    var other = another("QQQ-RRR");
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(10);
    move(other, Status.CLOSED, ClosedReason.WITHDRAWN);

    after(30);
    assertThat(dispose()).isTrue();
    assertThat(left()).containsExactly("pack");
    assertThat(placesOf(request)).isEmpty();
    assertThat(placesOf(REFERENCE)).isEmpty();
    assertThat(placesOf(NAME)).isNotEmpty();
    assertThat(placesOf(other)).isNotEmpty();

    after(40);
    assertThat(dispose()).isTrue();
    assertThat(left()).isEmpty();
    assertThat(placesOf(NAME)).isEmpty();
    assertThat(facts()).hasSize(2);
  }

  /** Both on the same day. */
  @Test
  void twoOfOnePackGoTogether() {
    var other = another("QQQ-RRR");
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    move(other, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(30);
    assertThat(dispose()).isTrue();
    assertThat(said).startsWith("Deleted unsigned requests: 2.");
    assertThat(placesOf(pack)).isEmpty();
  }

  /** It was closed before the others were signed, so it was never signed itself. */
  @Test
  void whatWasSignedStaysWhenAnotherOfItsPackGoes() {
    var signed = another("QQQ-RRR");
    helper.asAdministrator(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
          practice_id)
        VALUES (gen_random_uuid(), 'SIGNING_PACK_PREPARED', now(), 'PERSON', '%s', '%s', '{}', '%s')\
        """
            .formatted(both.one().practiceAdmin(), pack, both.one().id()));
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    move(signed, Status.READY_TO_SEND, null);
    after(31);
    assertThat(dispose()).isTrue();
    assertThat(left()).containsExactly("pack");
    assertThat(placesOf(signed)).contains("transfers.request.id", "core.history.subject_id");
    assertThat(placesOf(pack)).contains("core.history.subject_id");
  }

  /** Nothing that was ever signed goes, whatever the application wrote. */
  @Test
  void whatWasSignedIsNeverDeleted() {
    move(request, Status.READY_TO_SEND, null);
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(3000);
    assertThat(dispose()).isTrue();
    assertThat(left()).containsExactly("pack", "request");

    asTheApplication("UPDATE transfers.request SET delete_at = '2020-01-01'");
    var before = rowsOf(both.one().id());
    assertThat(dispose()).isFalse();
    assertThat(said).contains("Request " + request + " was not deleted");
    assertThat(left()).containsExactly("pack", "request");
    assertThat(facts()).isEmpty();
    assertThat(rowsOf(both.one().id())).isEqualTo(before);
  }

  private void asTheApplication(String sql) {
    transactions.run(
        PracticeScope.of(both.one().id()),
        connection -> {
          try (var change = connection.createStatement()) {
            change.execute(sql);
            return null;
          }
        });
  }

  /**
   * The application chooses the IDs. So it can give a pack that nobody signed the ID of a signed
   * Request, and a Request the ID of a signed pack or of a person. Nothing about those goes with
   * it.
   */
  @Test
  void nothingAboutSomethingElseWithTheSameIdGoes() {
    move(request, Status.READY_TO_SEND, null);
    var person = both.one().practiceAdmin().toString();
    for (var about : List.of(pack, person)) {
      helper.asAdministrator(
          """
          INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details,
            practice_id)
          VALUES (gen_random_uuid(), 'SIGNING_PACK_PREPARED', now(), 'PERSON', '%s', '%s', '{}', '%s')\
          """
              .formatted(person, about, both.one().id()));
    }
    var before = historyAbout(request, pack, person);
    var grants = grantsAbout(pack);
    assertThat(before).hasSizeGreaterThanOrEqualTo(3);
    assertThat(grants).isNotEmpty();

    var free = UUID.randomUUID().toString();
    unsigned(request, free, "RRR-QQQ");
    unsigned(UUID.randomUUID().toString(), pack, "RRR-RRR");
    unsigned(person, person, "QRR-QQQ");
    asTheApplication(
        """
        UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'WITHDRAWN',
          delete_at = '2020-01-01' WHERE status = 'WAITING_FOR_SIGNATURE'\
        """);
    closedLongAgo();

    assertThat(dispose()).isFalse();
    assertThat(said)
        .contains("Deleted unsigned requests: 0.")
        .contains("Request " + free + " was not deleted")
        .contains("Request " + pack + " was not deleted")
        .contains("Request " + person + " was not deleted");
    // The role can't do it either, whoever uses it.
    var scope = PracticeScope.of(both.one().id());
    asTheDeletion(scope, "DELETE FROM core.history");
    asTheDeletion(scope, "DELETE FROM core.access_grant");
    assertThat(historyAbout(request, pack, person)).isEqualTo(before);
    assertThat(grantsAbout(pack)).isEqualTo(grants);
    assertThat(left()).containsExactly("pack", "request");
    assertThat(facts()).isEmpty();
  }

  private List<String> historyAbout(String... ids) {
    return helper.asAdministrator(
        "SELECT h::text FROM core.history h WHERE subject_id IN ('%s') ORDER BY 1"
            .formatted(String.join("', '", ids)));
  }

  private List<String> grantsAbout(String id) {
    return helper.asAdministrator(
        "SELECT g::text FROM core.access_grant g WHERE subject_id = '%s' ORDER BY 1".formatted(id));
  }

  /** A pack with one Request, which the application adds with these IDs. */
  private void unsigned(String packId, String requestId, String reference) {
    asTheApplication(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_phone,
          someone_else_signs, form_id, prepared_by, prepared_at)
        VALUES ('%1$s', 'Invented', '1970-01-01', '0491570006', false, gen_random_uuid(), '%2$s', now());
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since, created_at)
        VALUES ('%3$s', '%1$s', '%4$s', '%5$s', 'WAITING_FOR_SIGNATURE', now(), now())\
        """
            .formatted(
                packId,
                both.one().practiceAdmin(),
                requestId,
                both.one().directoryEntry(),
                reference));
  }

  /** What the database noted about the Request, and the signature of its pack: each is enough. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE transfers.request SET only_waited = false WHERE id = '%s'",
        "UPDATE transfers.signing_pack SET signed_at = now()"
            + " WHERE id = (SELECT pack_id FROM transfers.request WHERE id = '%s')",
        // On paper, for another Request of the same pack.
        "UPDATE transfers.signing_pack SET frozen_at = now()"
            + " WHERE id = (SELECT pack_id FROM transfers.request WHERE id = '%s')"
      })
  void eachSignOfASignatureIsEnough(String sign) {
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    helper.asAdministrator(sign.formatted(request));
    after(30);
    var before = rowsOf(both.one().id());
    assertThat(dispose()).isFalse();
    assertThat(said).contains("Request " + request + " was not deleted");
    assertThat(rowsOf(both.one().id())).isEqualTo(before);
  }

  /** Whatever the application says about the time, the database notes its own. */
  @Test
  void theMomentOfClosingIsThatOfTheDatabase() {
    var close =
        """
        UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF',
          status_since = '2020-01-01', delete_at = '2020-01-01'\
        """;
    asTheApplication(close);
    after(30);
    assertThat(dispose()).isFalse();
    assertThat(said).contains("Request " + request + " was not deleted");
    assertThat(left()).containsExactly("pack", "request");

    asTheApplication(
        """
        UPDATE transfers.request SET status = 'WAITING_FOR_SIGNATURE', closed_reason = NULL,
          delete_at = NULL\
        """);
    assertThat(notedAbout(request)).isEqualTo("t none");
    // Not the beginning of the transaction, which can be long ago.
    assertThat(
            transactions.<Boolean>run(
                PracticeScope.of(both.one().id()),
                connection -> {
                  try (var change = connection.createStatement()) {
                    change.execute("SELECT now()");
                    change.execute(close + " RETURNING closed_at > now()");
                    var answer = change.getResultSet();
                    return answer.next() && answer.getBoolean(1);
                  }
                }))
        .isTrue();
    assertThat(notedAbout(request)).isEqualTo("t new");
    assertThat(dispose()).isFalse();
    assertThat(left()).containsExactly("pack", "request");
  }

  private String notedAbout(String id) {
    return helper
        .asAdministrator(
            """
            SELECT concat_ws(' ', only_waited, CASE WHEN closed_at IS NULL THEN 'none'
              WHEN closed_at > now() - interval '10 minutes' THEN 'new' ELSE 'old' END)
            FROM transfers.request WHERE id = '%s'\
            """
                .formatted(id))
        .getFirst();
  }

  /** A new Request can't say that it was never signed, or when it was closed. */
  @Test
  void aNewRequestCannotSayWhatOnlyTheDatabaseNotes() {
    var id = UUID.randomUUID().toString();
    asTheApplication(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, only_waited, closed_at)
        VALUES ('%s', '%s', '%s', 'QQQ-RRR', 'NEW_FROM_WEBSITE', now(), now(), true, '2020-01-01')\
        """
            .formatted(id, pack, both.other().directoryEntry()));
    assertThat(notedAbout(id)).isEqualTo("f none");
  }

  /** The application wrote a wrong day, and the database knows better. */
  @Test
  void whatClosedLessThanSixDaysAgoIsKept() {
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    asTheApplication(
        "UPDATE transfers.request SET delete_at = '2020-01-01' WHERE status = 'CLOSED'");
    closedAgo("143 hours 50 minutes");
    after(7);
    assertThat(dispose()).isFalse();
    assertThat(said)
        .contains("Request " + request + " was not deleted: the database says that it must stay");
    var one = PracticeScope.of(both.one().id());
    assertThat(asTheDeletion(one, "DELETE FROM transfers.request")).isZero();
    assertThat(asTheDeletion(one, "DELETE FROM core.access_grant")).isZero();
    assertThat(left()).containsExactly("pack", "request");
    closedAgo("144 hours");
    assertThat(dispose()).isTrue();
    assertThat(left()).isEmpty();
  }

  /** It was opened again and closed again, so its 30 days begin again. */
  @Test
  void whatWasOpenedAgainIsNotDue() {
    move(request, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    after(20);
    move(request, Status.WAITING_FOR_SIGNATURE, null);
    after(30);
    assertThat(dispose()).isTrue();
    assertThat(left()).containsExactly("pack", "request");
    move(request, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    after(59);
    assertThat(dispose()).isTrue();
    assertThat(left()).containsExactly("pack", "request");
    after(60);
    assertThat(dispose()).isTrue();
    assertThat(left()).isEmpty();
  }

  /** Somebody opens it again at the same moment, and was first. */
  @Test
  void whatIsOpenedAgainMeanwhileStays() throws Exception {
    move(request, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    after(30);
    var isFine =
        helper.whileItChanges(
            """
            SELECT 1 FROM transfers.signing_pack WHERE id = '%s' FOR UPDATE;
            UPDATE transfers.request SET status = 'WAITING_FOR_SIGNATURE', closed_reason = NULL,
              delete_at = NULL WHERE id = '%s'\
            """
                .formatted(pack, request),
            this::dispose);
    assertThat(isFine).isTrue();
    assertThat(said).startsWith("Deleted unsigned requests: 0.");
    assertThat(left()).containsExactly("pack", "request");
  }

  /** Two runs at once: one deletes it, and the other finds nothing. */
  @Test
  void twoRunsAtOnceDeleteItOnce() throws Exception {
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(30);
    var runs =
        helper.whileLocked(
            "SELECT 1 FROM transfers.signing_pack WHERE id = '%s' FOR UPDATE".formatted(pack),
            this::dispose,
            this::dispose);
    for (var run : runs) {
      assertThat(run.get()).isTrue();
    }
    assertThat(left()).isEmpty();
    assertThat(facts()).hasSize(1);
  }

  /** The commands of two servers, each with another Request of the same pack. */
  @Test
  void twoOfOnePackAtTheSameMomentLeaveNoPack() throws Exception {
    var other = another("QQQ-RRR");
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    move(other, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(30);
    var disposal =
        new Disposal(
            new Transactions(helper.disposalDatabase()), new Gate(), new History(clock), clock);
    var scope = PracticeScope.of(both.one().id());
    var results =
        helper.whileLocked(
            "SELECT 1 FROM transfers.signing_pack WHERE id = '%s' FOR UPDATE".formatted(pack),
            () -> disposal.delete(new Disposal.Due(UUID.fromString(request), scope)),
            () -> disposal.delete(new Disposal.Due(UUID.fromString(other), scope)));
    for (var result : results) {
      assertThat(result.get()).isEqualTo(Disposal.Result.DELETED);
    }
    assertThat(left()).isEmpty();
    assertThat(placesOf(other)).isEmpty();
    assertThat(placesOf(pack)).isEmpty();
    assertThat(facts()).hasSize(2);
  }

  /** Whoever ends a form holds it first, and then adds an entry to the History. */
  @Test
  void aFormThatEndsMeanwhileLeavesNoEntry() throws Exception {
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(30);
    assertThat(grantsAbout(pack)).isNotEmpty();
    var isFine =
        helper.whileItChanges(
            """
            SELECT 1 FROM core.access_grant WHERE subject_id = '%1$s' FOR UPDATE;
            INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details,
              practice_id)
            VALUES (gen_random_uuid(), 'SIGNING_ENDED', now(), 'JOB', '%1$s', '{}', '%2$s')\
            """
                .formatted(pack, both.one().id()),
            this::dispose);
    assertThat(isFine).isTrue();
    assertThat(left()).isEmpty();
    assertThat(placesOf(pack)).isEmpty();
  }

  /** The clean-up of the server must remove the file first. The command can't reach the store. */
  @Test
  void anUnfinishedFileGoesFirst() {
    file("STORING");
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(30);
    assertThat(dispose()).isTrue();
    assertThat(said)
        .contains("Waiting until their unfinished files are gone: 1")
        .doesNotContain(request);
    assertThat(left()).containsExactly("pack", "request");

    // Nobody removes it, so somebody must look.
    clock.stopAt(SignInHelper.START.plus(Duration.ofDays(33)).minusMillis(1));
    assertThat(dispose()).isTrue();
    after(33);
    assertThat(dispose()).isFalse();
    assertThat(said)
        .contains("Request " + request + " still waits, more than 3 days after it was due")
        .contains("Waiting until their unfinished files are gone: 1");
    assertThat(left()).containsExactly("pack", "request");

    helper.asAdministrator("DELETE FROM core.job");
    cleanUp.runDue();
    assertThat(StoredFiles.names()).isEmpty();
    assertThat(dispose()).isTrue();
    assertThat(left()).isEmpty();
  }

  /** A file that is kept means that somebody signed, whatever else is said. */
  @Test
  void aFileThatIsKeptStopsTheDeletion() {
    file("STORED");
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(30);
    assertThat(dispose()).isFalse();
    assertThat(said).contains("Request " + request + " was not deleted");
    assertThat(left()).containsExactly("pack", "request");
  }

  /** The copy of a scan belongs to its Request, and its pack can stay. */
  @ParameterizedTest
  @CsvSource({"STORING, true", "STORED, false"})
  void theCopyOfAScanStopsTheDeletionOfItsRequest(String state, boolean isFine) {
    another("QQQ-RRR");
    file("PAPER_FORM", request, state);
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(30);
    assertThat(dispose()).isEqualTo(isFine);
    assertThat(said)
        .contains(
            isFine
                ? "Waiting until their unfinished files are gone: 1"
                : "Request " + request + " was not deleted");
    assertThat(left()).containsExactly("pack", "request");
    if (isFine) {
      helper.asAdministrator("DELETE FROM core.job");
      cleanUp.runDue();
      assertThat(StoredFiles.names()).isEmpty();
      assertThat(dispose()).isTrue();
      assertThat(left()).containsExactly("pack");
    }
  }

  /**
   * One Request was signed on paper, and the other one never. Only that one goes, with its print.
   */
  @Test
  void aPaperStaysWhenTheOtherRequestOfItsFormGoes() {
    var signed = another("QQQ-RRR");
    practices.check(both.one(), "0255501199");
    var staff = practices.person(both.one(), "STAFF");
    papers.clear();
    SignedPapers.print(papers.desk(both.one(), request, staff));
    papers.sign(papers.desk(both.one(), signed, staff));
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    after(31);
    assertThat(dispose()).isTrue();
    assertThat(said).startsWith("Deleted unsigned requests: 1.");
    assertThat(left()).containsExactly("pack");
    assertThat(placesOf(request)).isEmpty();
    assertThat(placesOf(signed))
        .contains(
            "transfers.request.id",
            "transfers.paper_form.request_id",
            "transfers.paper_print.request_id",
            "core.stored_file.subject_id",
            "core.history.subject_id");
    assertThat(StoredFiles.names()).hasSize(1);
  }

  private void file(String state) {
    file("SIGNED_FORM", pack, state);
  }

  private void file(String purpose, String subject, String state) {
    var name = UUID.randomUUID().toString();
    StoredFiles.put(name, new byte[] {1});
    helper.asAdministrator(
        """
        INSERT INTO core.stored_file (id, purpose, subject_id, stored_name, hash, size, made_at,
          state, delete_at, practice_id)
        VALUES (gen_random_uuid(), '%s', '%s', '%s', sha256('a'), 1, now(), '%s', %s, '%s')\
        """
            .formatted(
                purpose,
                subject,
                name,
                state,
                state.equals("STORED") ? "NULL" : "'2026-12-24T02:00:00Z'",
                both.one().id()));
  }

  /** AD-4: a practice that is suspended doesn't keep the details of Patients for longer. */
  @ParameterizedTest
  @CsvSource({
    // As long as it goes on, and over after ten days: those days don't come on top.
    "SUSPENDED, NULL",
    "ACTIVE, '2027-01-03T01:00:00Z'"
  })
  void alsoWhileThePracticeIsSuspended(String status, String end) {
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    var isOver = !end.equals("NULL");
    helper.asAdministrator(
        """
        INSERT INTO core.practice_stop (id, practice_id, kind, reason, started_at, started_by,
          ended_at, ended_by)
        VALUES (gen_random_uuid(), '%1$s', 'SUSPENDED', 'Invented', '%2$s', gen_random_uuid(), %3$s,
          %4$s);
        UPDATE core.practice SET status = '%5$s' WHERE id = '%1$s'\
        """
            .formatted(
                both.one().id(),
                clock.instant(),
                isOver ? "'" + end + "'" : "NULL",
                isOver ? "gen_random_uuid()" : "NULL",
                status));
    after(30);
    assertThat(dispose()).isTrue();
    assertThat(left()).isEmpty();
  }

  /** One that somebody must look at stops no other. */
  @Test
  void oneInDoubtStopsNoOther() {
    practices.nothingIsSigned();
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    file("STORED");
    var theirs = both.other().request();
    transactions.run(
        PracticeScope.of(both.other().id()),
        connection -> {
          lifecycle.change(connection, Actor.JOB, theirs, Status.CLOSED, ClosedReason.NOT_SIGNED);
          return null;
        });
    closedLongAgo();
    after(30);
    assertThat(dispose()).isFalse();
    assertThat(placesOf(theirs.toString())).isEmpty();
    assertThat(left()).containsExactly("pack", "request");
  }

  // What its role can do at all, whatever the command asks for.

  private int asTheDeletion(PracticeScope scope, String sql) {
    return new Transactions(helper.disposalDatabase())
        .run(
            scope,
            connection -> {
              try (var statement = connection.createStatement()) {
                return statement.execute(sql) ? 0 : statement.getUpdateCount();
              }
            });
  }

  private void assertRefused(String sql) {
    assertThatThrownBy(() -> asTheDeletion(PracticeScope.of(both.one().id()), sql))
        .as(sql)
        .isInstanceOf(DatabaseException.class)
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("42501"));
  }

  @Test
  void theRoleHasExactlyTheseRights() {
    var tables =
        """
        SELECT concat_ws(' ', table_schema || '.' || table_name, privilege_type)
        FROM information_schema.role_table_grants WHERE grantee = 'filesacross_disposal' ORDER BY 1\
        """;
    assertThat(helper.asAdministrator(tables))
        .containsExactly(
            "core.access_grant DELETE",
            "core.email DELETE",
            "core.history DELETE",
            "transfers.request DELETE",
            "transfers.signing_pack DELETE");
    var columns =
        """
        SELECT concat_ws(' ', table_schema || '.' || table_name, privilege_type,
          string_agg(column_name, ' ' ORDER BY column_name))
        FROM information_schema.column_privileges WHERE grantee = 'filesacross_disposal'
        GROUP BY table_schema, table_name, privilege_type ORDER BY 1\
        """;
    assertThat(helper.asAdministrator(columns))
        .containsExactly(
            "core.access_grant SELECT practice_id subject_id",
            "core.email SELECT about_id practice_id",
            "core.history INSERT actor_id actor_kind details happened_at id subject_id type",
            "core.history SELECT practice_id subject_id type",
            "core.person SELECT id practice_id",
            "core.stored_file SELECT practice_id state subject_id",
            "transfers.request SELECT closed_at delete_at id only_waited pack_id practice_id status",
            "transfers.request UPDATE id",
            "transfers.signing_pack SELECT frozen_at id practice_id signed_at",
            "transfers.signing_pack UPDATE id");
    assertThat(
            helper.asAdministrator(
                """
                SELECT p.oid::regprocedure::text FROM pg_proc p
                  JOIN pg_namespace n ON n.oid = pronamespace
                WHERE nspname IN ('core', 'transfers') AND NOT EXISTS (
                    SELECT FROM pg_depend WHERE objid = p.oid AND deptype = 'e')
                  AND has_function_privilege('filesacross_disposal', p.oid, 'EXECUTE') ORDER BY 1\
                """))
        .containsExactly(
            "core.current_practice()",
            // The policies of its tables ask for it (V26), and the deletion never names one.
            "core.helped_practice()",
            "core.is_platform()",
            "transfers.find_due_deletions(timestamp with time zone)",
            "transfers.may_be_forgotten(uuid)");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT patient_name FROM transfers.signing_pack",
        "SELECT * FROM transfers.request",
        "SELECT closed_note FROM transfers.request",
        "SELECT details FROM core.history",
        "SELECT name FROM core.person",
        "SELECT address FROM core.reply_inbox",
        "UPDATE transfers.request SET id = id",
        "UPDATE transfers.signing_pack SET id = id",
        "UPDATE transfers.request SET status = 'CLOSED'",
        "UPDATE core.history SET type = 'A'",
        "TRUNCATE core.history",
        "DELETE FROM core.practice",
        "DELETE FROM core.stored_file",
        "DELETE FROM transfers.signed_form",
        "DELETE FROM transfers.request_opening",
        "SELECT text FROM transfers.request_note",
        "DELETE FROM transfers.request_note",
        "DELETE FROM transfers.request_note_deletion",
        "SELECT reasons FROM transfers.call_again",
        "DELETE FROM transfers.call_again",
        "SELECT about FROM transfers.patient_call",
        "DELETE FROM transfers.patient_call",
        "SET ROLE filesacross_lookup",
        "SET ROLE filesacross_migrator",
        "CREATE TEMPORARY TABLE a (id int)",
        // Only the one fact, about nobody.
        "INSERT INTO core.history (id, type, happened_at, actor_kind, details)"
            + " VALUES (gen_random_uuid(), 'SIGNED_IN', now(), 'JOB', '{}')",
        "INSERT INTO core.history (id, type, happened_at, actor_kind, details)"
            + " VALUES (gen_random_uuid(), 'REQUEST_DELETED', now(), 'VISITOR', '{}')",
        "INSERT INTO core.history (id, type, happened_at, actor_kind, details)"
            + " VALUES (gen_random_uuid(), 'REQUEST_DELETED', now(), 'JOB', '{\"A\": 1}')",
        "INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details)"
            + " VALUES (gen_random_uuid(), 'REQUEST_DELETED', now(), 'JOB', gen_random_uuid(), '{}')"
      })
  void theRoleCanDoNothingElse(String sql) {
    assertRefused(sql);
  }

  /** The policies of the database hide everything else from it. */
  @Test
  void theRoleDeletesNothingSignedNothingOpenAndNoFact() {
    var one = PracticeScope.of(both.one().id());
    var other = PracticeScope.of(both.other().id());
    var requests = "DELETE FROM transfers.request";
    assertThat(asTheDeletion(one, requests)).isZero();

    var signed = another("QQQ-RRR");
    move(request, Status.CLOSED, ClosedReason.WITHDRAWN);
    move(signed, Status.READY_TO_SEND, null);
    move(signed, Status.CLOSED, ClosedReason.CLOSED_BY_STAFF);
    assertThat(asTheDeletion(PracticeScope.NONE, requests)).isZero();
    assertThat(asTheDeletion(PracticeScope.PLATFORM, requests)).isZero();
    assertThat(asTheDeletion(other, requests)).isZero();
    // An invitation, for example, and the form of what was signed.
    assertThat(asTheDeletion(one, "DELETE FROM core.email")).isZero();
    assertThat(asTheDeletion(one, "DELETE FROM core.access_grant")).isZero();
    // The other entries are about what was signed, about people, or about nothing that has an ID.
    var unsigned = historyAbout(request).size();
    assertThat(unsigned).isPositive();
    var others = historyOfTheOthers();
    assertThat(others).anyMatch(entry -> entry.contains(signed));
    assertThat(asTheDeletion(one, "DELETE FROM core.history")).isEqualTo(unsigned);
    assertThat(historyOfTheOthers()).isEqualTo(others);
    // The other one was signed.
    assertThat(asTheDeletion(one, requests)).isEqualTo(1);
    assertThat(asTheDeletion(one, "DELETE FROM transfers.signing_pack")).isZero();
    assertThat(placesOf(signed)).contains("transfers.request.id", "core.history.subject_id");

    assertThat(
            asTheDeletion(
                one,
                """
                INSERT INTO core.history (id, type, happened_at, actor_kind, details)
                VALUES (gen_random_uuid(), 'REQUEST_DELETED', now(), 'JOB', '{}')\
                """))
        .isEqualTo(1);
    assertThat(asTheDeletion(one, "DELETE FROM core.history")).isZero();
    assertThat(facts()).hasSize(1);
    assertThatThrownBy(() ->
            asTheDeletion(
                PracticeScope.PLATFORM,
                """
                INSERT INTO core.history (id, type, happened_at, actor_kind, details)
                VALUES (gen_random_uuid(), 'REQUEST_DELETED', now(), 'JOB', '{}')\
                """))
        .isInstanceOf(DatabaseException.class);
  }

  private List<String> historyOfTheOthers() {
    return helper.asAdministrator(
        """
        SELECT h::text FROM core.history h
        WHERE practice_id = '%s' AND subject_id IS DISTINCT FROM '%s' ORDER BY 1\
        """
            .formatted(both.one().id(), request));
  }
}
