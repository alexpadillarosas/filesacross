package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;

import com.filesacross.core.ids.Ids;
import com.filesacross.core.signin.SecretToken;
import com.filesacross.transfers.requests.FormWords;
import com.filesacross.transfers.requests.References;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Two invented practices with something in every table that belongs to practices. A story that adds
 * such a table adds its rows here: a test fails until then.
 */
@ApplicationScoped
public class TwoPractices {

  /** Invented, with the right check digits. */
  public static final String ABN = remember("47999999901");

  public static final String OTHER_ABN = remember("28999999902");

  /**
   * Every entry of the Directory may be there twice, also one that was used already. Only a new
   * entry is ever marked, and a trigger refuses the rest, so it happens behind its back.
   */
  public static final String MARKED =
      "SET session_replication_role = replica; UPDATE transfers.directory_entry"
          + " SET needs_approval = true; SET session_replication_role = DEFAULT";

  /** None of them may, any more. */
  public static final String UNMARKED =
      "SET session_replication_role = replica; UPDATE transfers.directory_entry"
          + " SET needs_approval = false; SET session_replication_role = DEFAULT";

  /**
   * @param invitation an open one, whose email was sent
   * @param replyInbox one that waits for its code, whose email was sent
   * @param practiceAdmin whom an old call confirmed. It counts for nothing now, and neither does an
   *     old call before a reset
   * @param directoryEntry one that the practice added, which every other practice sees too
   * @param entryForm the form that added it
   * @param directoryCall to that entry, by the Practice Admin, who added it too. So it waits for a
   *     second person
   * @param callForm the form that recorded it
   * @param addressChange a proposal to replace the address of that entry, by the Practice Admin. It
   *     ended long ago, so it holds nothing up
   * @param changeForm the form that proposed it
   * @param signingPack one that waits for its signature, with one Request to the directoryEntry.
   *     There is a signed form for it all the same: see {@link #nothingIsSigned}
   * @param packForm the form that prepared it
   * @param openForm the grant with which it is open on a tablet
   * @param opening of that Request, by the Practice Admin
   * @param openingPage the page that was opened
   * @param historyEntry about the practice itself
   * @param link an Upload Link for that Request, which ended: see {@link #openLink}
   * @param stop a moment in which it could start no new Requests. It is over
   * @param answer what an Old Practice answered to that Request, as if it had been sent
   * @param press the one that gave this answer
   * @param note on that Request, by the Practice Admin. There was another one, which was deleted
   * @param notePress the one that saved it
   * @param delivery what an Old Practice began to send for that Request, as if it had been sent
   * @param upload a file of it, whose first part was signed. Its press has the same ID
   * @param publicPage which is off. It is at the address {@link #pageAddressOf}: see {@link
   *     #openPage}
   */
  public record Practice(
      UUID id,
      String name,
      UUID formId,
      UUID recoveryCodes,
      UUID invitation,
      UUID inviteForm,
      UUID replyInbox,
      UUID practiceAdmin,
      UUID directoryEntry,
      UUID entryForm,
      UUID directoryCall,
      UUID callForm,
      UUID addressChange,
      UUID changeForm,
      UUID signingPack,
      UUID packForm,
      UUID openForm,
      UUID request,
      UUID opening,
      UUID openingPage,
      UUID historyEntry,
      UUID link,
      UUID stop,
      UUID answer,
      UUID press,
      UUID note,
      UUID notePress,
      UUID delivery,
      UUID upload,
      UUID publicPage,
      UUID patientCall) {

    /** The same practice with another pack, for which no form was open yet. */
    public Practice withPack(UUID pack) {
      return new Practice(
          id,
          name,
          formId,
          recoveryCodes,
          invitation,
          inviteForm,
          replyInbox,
          practiceAdmin,
          directoryEntry,
          entryForm,
          directoryCall,
          callForm,
          addressChange,
          changeForm,
          pack,
          packForm,
          UUID.randomUUID(),
          request,
          opening,
          openingPage,
          historyEntry,
          link,
          stop,
          answer,
          press,
          note,
          notePress,
          delivery,
          upload,
          publicPage,
          patientCall);
    }
  }

  /**
   * @param link the token of an open set-up link
   */
  public record Person(UUID id, String email, String link) {}

  public record Both(Practice one, Practice other) {}

  private final SignInHelper helper;
  private final Clock clock;

  TwoPractices(SignInHelper helper, Clock clock) {
    this.helper = helper;
    this.clock = clock;
  }

  public Both add() {
    return new Both(
        add(remember("Invented Practice One"), ABN),
        add(remember("Invented Practice Two"), OTHER_ABN));
  }

  /** Active, with record transfers switched on and one person of each role. */
  public Practice add(String name, String abn) {
    var practice =
        new Practice(
            UUID.randomUUID(),
            name,
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            // Older than whatever a test makes, because these IDs say what the newest news is.
            Ids.next(Instant.EPOCH));
    var id = practice.id();
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    var later = now.plusDays(1);
    run(
        "INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?)",
        id,
        name,
        name,
        abn,
        practice.formId(),
        now);
    run("INSERT INTO core.practice_product VALUES (?, 'TRANSFERS', true)", id);
    run(
        """
        INSERT INTO core.practice_stop (id, kind, reason, started_at, started_by, ended_at, ended_by,
          practice_id)
        VALUES (?, 'NO_NEW_REQUESTS', 'An invented reason', ?, ?, ?, ?, ?)\
        """,
        practice.stop(),
        // Long ago, so that it is never the newest.
        now.minusYears(1),
        UUID.randomUUID(),
        now.minusYears(1),
        UUID.randomUUID(),
        id);
    run(
        """
        INSERT INTO core.history (id, type, happened_at, actor_kind, subject_id, details, practice_id)
        VALUES (?, 'PRACTICE_CREATED', ?, 'VISITOR', ?, '{}', ?)\
        """,
        practice.historyEntry(),
        now,
        id,
        id);
    run(
        """
        INSERT INTO core.invitation (id, form_id, name, email, role, sent_at, expires_at, practice_id)
        VALUES (?, ?, ?, ?, 'PRACTICE_ADMIN', ?, ?, ?)\
        """,
        practice.invitation(),
        practice.inviteForm(),
        remember("Invented Guest " + practice.invitation()),
        remember(practice.invitation() + "@clinic.example"),
        now,
        later,
        id);
    run(
        """
        INSERT INTO core.email (id, template, invitation_id, state, valid_until, due_at, message_id,
          practice_id)
        VALUES (?, 'INVITATION', ?, 'SENT', ?, ?, ?, ?)\
        """,
        UUID.randomUUID(),
        practice.invitation(),
        later,
        now,
        "invented-" + practice.invitation(),
        id);
    run(
        "INSERT INTO core.reply_inbox (id, address, saved_at, practice_id) VALUES (?, ?, ?, ?)",
        practice.replyInbox(),
        remember("inbox." + practice.replyInbox() + "@clinic.example"),
        now,
        id);
    var code = UUID.randomUUID();
    run(
        """
        INSERT INTO core.access_code (id, purpose, reply_inbox_id, code_hash, key_version, made_at,
          expires_at, practice_id)
        VALUES (?, 'CONFIRM_REPLY_INBOX', ?, sha256('invented'), 1, ?, ?, ?)\
        """,
        code,
        practice.replyInbox(),
        now,
        now.plusMinutes(20),
        id);
    run("INSERT INTO core.job (type, due_at, practice_id) VALUES ('CLEAN_UP', ?, ?)", later, id);
    for (var role : List.of("PRACTICE_ADMIN", "STAFF")) {
      var person = role.equals("STAFF") ? UUID.randomUUID() : practice.practiceAdmin();
      run(
          """
          INSERT INTO core.person (id, name, email, role, created_at, practice_id)
          VALUES (?, ?, ?, ?, ?, ?)\
          """,
          person,
          remember("Invented Person " + person),
          remember(person + "@clinic.example"),
          role,
          now,
          id);
      run(
          """
          INSERT INTO core.set_up_link (id, person_id, token_hash, made_at, expires_at, practice_id)
          VALUES (?, ?, sha256(?::text::bytea), ?, ?, ?)\
          """,
          UUID.randomUUID(),
          person,
          linkOf(person),
          now,
          later,
          id);
      run(
          """
          INSERT INTO core.remembered_computer (id, person_id, token_hash, made_at, ends_at, practice_id)
          VALUES (?, ?, sha256(?::text::bytea), ?, ?, ?)\
          """,
          UUID.randomUUID(),
          person,
          "computer " + person,
          now,
          later,
          id);
      run(
          """
          INSERT INTO core.recovery_code (person_id, code_hash, set_id, made_at, practice_id)
          VALUES (?, sha256(?::text::bytea), ?, ?, ?)\
          """,
          person,
          "code " + person,
          role.equals("STAFF") ? practice.recoveryCodes() : UUID.randomUUID(),
          now,
          id);
      sessionOf(practice, role, null);
    }
    var checked = UUID.randomUUID();
    run(
        """
        INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox, practice_id)
        VALUES (?, 1, ?, ?, '0255509999', 'checked@clinic.example', ?)\
        """,
        checked,
        name,
        abn,
        id);
    run(
        """
        INSERT INTO core.practice_check (identity_id, kind, checked_by, checked_at,
          practice_admin_id, admin_name, admin_email, practice_id)
        VALUES (?, 'CALL', ?, ?, ?, 'Invented Person', 'checked@clinic.example', ?)\
        """,
        checked,
        UUID.randomUUID(),
        now,
        practice.practiceAdmin(),
        id);
    run(
        """
        INSERT INTO core.reset_call (person_id, phone, called_by, called_at, expires_at, practice_id)
        VALUES (?, '0255509999', ?, ?, ?, ?)\
        """,
        practice.practiceAdmin(),
        UUID.randomUUID(),
        now.minusHours(2),
        now.minusHours(1),
        id);
    run(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)
        VALUES (?, ?, 'Invented Town', 'NSW', ?, 'https://listing.example/shared', false)\
        """,
        practice.directoryEntry(),
        "Shared Invention " + practice.directoryEntry(),
        abn.equals(ABN) ? "0255501001" : "0255501002");
    run(
        """
        INSERT INTO transfers.directory_addition (entry_id, added_by, added_at, form_id, practice_id)
        VALUES (?, ?, ?, ?, ?)\
        """,
        practice.directoryEntry(),
        practice.practiceAdmin(),
        now,
        practice.entryForm(),
        id);
    run(
        """
        INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
          called_by, called_at, needs_second, state, practice_id)
        VALUES (?, ?, ?, '0255501001', 'https://listing.example/called', ?, ?, ?, true, 'WAITING', ?)\
        """,
        practice.directoryCall(),
        practice.directoryEntry(),
        practice.callForm(),
        remember("call." + practice.directoryCall() + "@clinic.example"),
        practice.practiceAdmin(),
        now,
        id);
    run(
        """
        INSERT INTO transfers.signing_pack (id, patient_name, date_of_birth, patient_email,
          someone_else_signs, form_id, prepared_by, prepared_at, practice_id)
        VALUES (?, ?, '1961-04-23', ?, true, ?, ?, ?, ?)\
        """,
        practice.signingPack(),
        remember("Invented Patient " + practice.signingPack()),
        remember(practice.signingPack() + "@patient.example"),
        practice.packForm(),
        practice.practiceAdmin(),
        now,
        id);
    run(
        """
        INSERT INTO transfers.request (id, pack_id, entry_id, reference, status, status_since,
          created_at, practice_id)
        VALUES (?, ?, ?, ?, 'WAITING_FOR_SIGNATURE', ?, ?, ?)\
        """,
        practice.request(),
        practice.signingPack(),
        practice.directoryEntry(),
        new References().next(),
        now,
        now,
        id);
    run(
        """
        INSERT INTO transfers.request_opening (id, request_id, opened_by, page_id, opened_at,
          practice_id)
        VALUES (?, ?, ?, ?, ?, ?)\
        """,
        practice.opening(),
        practice.request(),
        practice.practiceAdmin(),
        practice.openingPage(),
        now,
        id);
    run(
        """
        INSERT INTO transfers.request_answer (id, request_id, kind, reason, press, answered_at,
          practice_id)
        VALUES (?, ?, 'NEEDS_HELP', ?, ?, ?, ?)\
        """,
        practice.answer(),
        practice.request(),
        remember("Invented reason " + practice.answer()),
        practice.press(),
        now,
        id);
    addNotes(practice);
    addCalls(practice);
    addFilesAsked(practice);
    addUpload(practice);
    run(
        """
        INSERT INTO core.outside_entry (id, practice_id, kind, subject_id, happened_at)
        SELECT ?, ?, 'REQUEST_CLOSED', ?, ?
        WHERE set_config('filesacross.practice', ?, true) IS NOT NULL\
        """,
        UUID.randomUUID(),
        id,
        UUID.randomUUID(),
        now,
        id.toString());
    run(
        "INSERT INTO core.practice_setting (practice_id, key, value)"
            + " VALUES (?, 'signing-code.length', 10)",
        id);
    // This setting never counts for what is open, so nothing reads it.
    run(
        "INSERT INTO core.practice_setting_for_open_work (practice_id, key, value, asked_by)"
            + " VALUES (?, 'signing-code.length', 10, ?)",
        id,
        practice.practiceAdmin());
    var content = WrittenForm.of(practice);
    var file = UUID.randomUUID();
    var stored = UUID.randomUUID();
    StoredFiles.put(stored.toString(), content);
    run(
        """
        INSERT INTO core.stored_file (id, purpose, subject_id, stored_name, hash, size, made_at,
          state, practice_id)
        VALUES (?, 'SIGNED_FORM', ?, ?, sha256(?), ?, ?, 'STORED', ?)\
        """,
        file,
        practice.signingPack(),
        stored,
        content,
        content.length,
        now,
        id);
    run(
        """
        INSERT INTO transfers.signed_form (pack_id, file_id, method, words, signed_at, practice_id)
        VALUES (?, ?, 'TYPED', ?, ?, ?)\
        """,
        practice.signingPack(),
        file,
        FormWords.VERSION,
        now,
        id);
    run(
        """
        INSERT INTO transfers.signer (pack_id, name, email, authority, practice_id)
        VALUES (?, ?, ?, 'PARENT', ?)\
        """,
        practice.signingPack(),
        remember("Invented Signer " + practice.signingPack()),
        remember(practice.signingPack() + "@signer.example"),
        id);
    run(
        """
        INSERT INTO transfers.signer_check (pack_id, seen, checked_by, checked_at, practice_id)
        VALUES (?, ?, ?, ?, ?)\
        """,
        practice.signingPack(),
        remember("Invented licence seen for " + practice.signingPack()),
        practice.practiceAdmin(),
        now,
        id);
    // Only a signature names an Old Practice, and there is none.
    helper.asAdministrator(
        """
        ALTER TABLE transfers.signed_recipient DISABLE TRIGGER check_signed_recipient;
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
          VALUES ('%s', '%s', '%s');
        ALTER TABLE transfers.signed_recipient ENABLE TRIGGER check_signed_recipient\
        """
            .formatted(practice.signingPack(), practice.directoryEntry(), id));
    checkPatient(practice, practice.signingPack());
    openForm(practice);
    addChange(practice);
    addLink(practice);
    // Of yesterday, so that whatever a test sends comes after it.
    addSending(
        practice,
        "records." + practice.directoryEntry() + "@old.example",
        clock.instant().minus(Duration.ofDays(1)));
    addReminder(practice);
    addEmailedForm(practice);
    addPublicPage(practice);
    return practice;
  }

  /** Nothing of it is in a store. */
  private void addUpload(Practice practice) {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    run(
        """
        INSERT INTO transfers.delivery (id, request_id, round, made_at, practice_id)
        VALUES (?, ?, 1, ?, ?)\
        """,
        practice.delivery(),
        practice.request(),
        now,
        practice.id());
    run(
        """
        INSERT INTO core.incoming_file (id, purpose, subject_id, stored_name, name, size, modified,
          part_size, upload_id, signed_parts, started_at, delete_at, practice_id)
        VALUES (?, 'RECORD', ?, gen_random_uuid(), ?, 3, 0, 5, ?, 1, ?, ?, ?)\
        """,
        practice.upload(),
        practice.delivery(),
        remember("Invented file " + practice.upload() + ".pdf"),
        remember("invented-upload-of-" + practice.upload()),
        now,
        now.plusDays(1),
        practice.id());
    run(
        """
        INSERT INTO core.incoming_part (file_id, number, size, checksum, practice_id)
        VALUES (?, 1, 3, sha256('invented'), ?)\
        """,
        practice.upload(),
        practice.id());
    run(
        """
        INSERT INTO core.upload_start (id, subject_id, press, size, started_at, practice_id)
        VALUES (?, ?, ?, 3, ?, ?)\
        """,
        practice.upload(),
        practice.request(),
        practice.upload(),
        now,
        practice.id());
    run(
        """
        INSERT INTO core.refused_file (id, subject_id, name, size, why, refused_at, practice_id)
        VALUES (gen_random_uuid(), ?, ?, 3, 'DAMAGED', ?, ?)\
        """,
        practice.delivery(),
        remember("Refused invented file of " + practice.id() + ".pdf"),
        now,
        practice.id());
    run(
        """
        INSERT INTO core.invitation_answer (id, subject_id, wording, language, address, said_at,
          practice_id)
        VALUES (gen_random_uuid(), ?, 'Invented question?', 'en-AU', ?, ?, ?)\
        """,
        practice.delivery(),
        remember("invited-" + practice.id() + "@old.example"),
        now,
        practice.id());
    run(
        """
        INSERT INTO transfers.file_confirmation (id, request_id, file_id, compared, name, said_at,
          practice_id)
        VALUES (gen_random_uuid(), ?, ?, 'NOT_READABLE', ?, ?, ?)\
        """,
        practice.request(),
        practice.upload(),
        remember("Invented sender of " + practice.id()),
        now,
        practice.id());
  }

  /** One that never left, so that no test counts it. */
  private void addReminder(Practice practice) {
    var then = clock.instant().minus(Duration.ofDays(1)).atOffset(ZoneOffset.UTC);
    run(
        """
        INSERT INTO transfers.request_reminder (id, request_id, grant_id, number, was_opened, made_at,
          made_on, never_left_at, practice_id)
        VALUES (?, ?, ?, 1, false, ?, ?, ?, ?)\
        """,
        UUID.randomUUID(),
        practice.request(),
        practice.link(),
        then,
        then.toLocalDate(),
        then,
        practice.id());
  }

  /** Off, as if it had been on, and a browser had it open then. */
  private void addPublicPage(Practice practice) {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    run(
        "INSERT INTO core.public_page (id, is_on, switched_at, practice_id) VALUES (?, false, ?, ?)",
        practice.publicPage(),
        now,
        practice.id());
    run(
        """
        INSERT INTO core.public_page_address (address, page_id, added_at, practice_id)
        VALUES (?, ?, ?, ?)\
        """,
        pageAddressOf(practice),
        practice.publicPage(),
        now,
        practice.id());
    addPageVisit(practice, "invented page of " + practice.id());
    addConfirming(practice);
  }

  /**
   * A code and a confirmed address of somebody who has gone, and an Old Practice that was typed.
   */
  private void addConfirming(Practice practice) {
    helper.asAdministrator(
        """
        INSERT INTO core.page_code (id, visit_id, form_id, address_hash, code_hash, key_version,
          made_at, ends_at, practice_id)
        VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), sha256('a'), sha256('b'), 1,
          '%2$s', '%2$s'::timestamptz + interval '10 min', '%1$s');
        INSERT INTO core.page_confirmation (id, visit_id, form_id, address_hash, pack_id,
          confirmed_at, code_id, code_hash, key_version, practice_id)
        VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), sha256('a'),
          gen_random_uuid(), '%2$s', gen_random_uuid(), sha256('c'), 1, '%1$s');
        INSERT INTO transfers.typed_recipient (pack_id, id, name, suburb, practice_id)
        VALUES ('%3$s', gen_random_uuid(), 'Typed Rooms', 'Parkes', '%1$s')\
        """
            .formatted(practice.id(), clock.instant(), practice.signingPack()));
  }

  private void addPageVisit(Practice practice, String token) {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    run(
        """
        INSERT INTO core.page_visit (id, page_id, token_hash, started_at, ends_at, practice_id)
        VALUES (?, ?, sha256(?::text::bytea), ?, ?, ?)\
        """,
        UUID.randomUUID(),
        practice.publicPage(),
        token,
        now,
        now.plusDays(1),
        practice.id());
  }

  /** What the practice chose for its public page. */
  public static String pageAddressOf(Practice practice) {
    return remember("invented-" + practice.publicPage());
  }

  /**
   * The public page is on, and open in a browser.
   *
   * @return the cookie of that browser, with its name
   */
  public String openPage(Practice practice) {
    run("UPDATE core.public_page SET is_on = true WHERE id = ?", practice.publicPage());
    var token = remember(SecretToken.next());
    addPageVisit(practice, token);
    return SignInHelper.PAGE_VISIT + practice.publicPage() + "=1." + token;
  }

  /** As if it had never been switched on, so it has no address either. */
  public void forgetPublicPages() {
    helper.asAdministrator(
        "TRUNCATE core.public_page, core.public_page_address, core.page_visit, core.page_code,"
            + " core.page_confirmation");
  }

  /** One whose link has ended, so that no test finds a way to sign with it. */
  private void addEmailedForm(Practice practice) {
    var then = clock.instant().minus(Duration.ofDays(2)).atOffset(ZoneOffset.UTC);
    var grant = UUID.randomUUID();
    run(
        """
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at,
          expires_at, ended_at, end_reason, practice_id)
        VALUES (?, 'SIGN_BY_EMAIL', ?, sha256(?::text::bytea), ?, ?, ?, ?, 'REPLACED', ?)\
        """,
        grant,
        practice.signingPack(),
        "form of " + grant,
        practice.practiceAdmin(),
        then,
        then.plusDays(14),
        then,
        practice.id());
    run(
        """
        INSERT INTO transfers.form_email (grant_id, pack_id, address, sent_by, made_at, last_day,
          practice_id)
        VALUES (?, ?, ?, ?, ?, ?, ?)\
        """,
        grant,
        practice.signingPack(),
        remember("signer." + grant + "@patient.example"),
        practice.practiceAdmin(),
        then,
        then.plusDays(13).toLocalDate(),
        practice.id());
    run(
        """
        INSERT INTO transfers.form_spam_report (address_hash, reported_at, practice_id)
        VALUES (sha256(?::text::bytea), ?, ?)\
        """,
        "somebody else of " + practice.id(),
        then,
        practice.id());
  }

  /** One that is there, and one that was deleted. */
  private void addNotes(Practice practice) {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    var deleted = UUID.randomUUID();
    for (var note : List.of(practice.note(), deleted)) {
      run(
          """
          INSERT INTO transfers.request_note (id, request_id, text, author, press, added_at,
            practice_id)
          VALUES (?, ?, ?, ?, ?, ?, ?)\
          """,
          note,
          practice.request(),
          remember("Invented note " + note),
          practice.practiceAdmin(),
          note.equals(deleted) ? UUID.randomUUID() : practice.notePress(),
          now,
          practice.id());
    }
    run(
        """
        INSERT INTO transfers.request_note_deletion (id, request_id, press, added_at, deleted_by,
          deleted_at, practice_id)
        SELECT id, request_id, press, added_at, author, added_at, practice_id
        FROM transfers.request_note WHERE id = ?\
        """,
        deleted);
  }

  /** A call that was put off until tomorrow, and one to the Patient that nobody has made. */
  private void addCalls(Practice practice) {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    run(
        """
        INSERT INTO transfers.call_again (request_id, about, until, reasons, practice_id)
        VALUES (?, 'OLD_PRACTICE', ?, ARRAY[?], ?)\
        """,
        practice.request(),
        now.plusDays(1).toLocalDate(),
        remember("INVENTED_REASON " + practice.request()),
        practice.id());
    run(
        """
        INSERT INTO transfers.patient_call (id, request_id, about, made_at, practice_id)
        VALUES (?, ?, 'WITHDRAWN', ?, ?)\
        """,
        practice.patientCall(),
        practice.request(),
        now,
        practice.id());
  }

  private void addFilesAsked(Practice practice) {
    run(
        """
        INSERT INTO transfers.files_asked (id, request_id, after_round, message, asked_by, press,
          asked_at, practice_id)
        VALUES (?, ?, 0, ?, ?, ?, ?, ?)\
        """,
        UUID.randomUUID(),
        practice.request(),
        remember("Invented message " + practice.request()),
        practice.practiceAdmin(),
        UUID.randomUUID(),
        clock.instant().atOffset(ZoneOffset.UTC),
        practice.id());
  }

  /** The database takes only one that nobody has decided, for an address that is there. */
  private void addChange(Practice practice) {
    var then = clock.instant().minus(Duration.ofDays(400)).toString();
    helper.asAdministrator(
        """
        SET LOCAL session_replication_role = replica;
        INSERT INTO transfers.address_change (id, entry_id, form_id, phone, listing, old_address,
          new_address, old_mark, proposed_by, proposed_at, remind_at, decide_by, state, ended_at,
          practice_id)
        VALUES ('%1$s', '%2$s', '%3$s', '0255501001', 'https://listing.example/called', '%4$s',
          '%5$s', gen_random_uuid(), '%6$s', '%7$s', '%7$s'::timestamptz + interval '1 day',
          '%7$s'::timestamptz + interval '3 days', 'TIMED_OUT',
          '%7$s'::timestamptz + interval '3 days', '%8$s')\
        """
            .formatted(
                practice.addressChange(),
                practice.directoryEntry(),
                practice.changeForm(),
                remember("before." + practice.addressChange() + "@old.example"),
                remember("after." + practice.addressChange() + "@old.example"),
                practice.practiceAdmin(),
                then,
                practice.id()));
  }

  /** Somebody of this practice wants to replace the address, so it is on hold from now on. */
  public void proposeAddress(Practice practice, UUID entry, String address) {
    helper.asAdministrator(proposalOf(practice, entry, address));
  }

  private String proposalOf(Practice practice, UUID entry, String address) {
    return """
    INSERT INTO transfers.address_change (id, entry_id, form_id, phone, listing, old_address,
        new_address, old_mark, proposed_by, proposed_at, remind_at, decide_by, state, practice_id)
      SELECT gen_random_uuid(), entry_id, gen_random_uuid(), '0255501001',
        'https://listing.example/called', address, '%s', mark, '%s', '%4$s',
        '%4$s'::timestamptz + interval '1 day', '%4$s'::timestamptz + interval '3 days', 'PENDING',
        '%5$s' FROM transfers.directory_address WHERE entry_id = '%3$s'\
    """
        .formatted(
            remember(address), practice.practiceAdmin(), entry, clock.instant(), practice.id());
  }

  /** What was proposed ends without an effect. */
  public void takeBackAddress(UUID entry) {
    helper.asAdministrator(
        """
        UPDATE transfers.address_change SET state = 'TAKEN_BACK', ended_at = '%s'
        WHERE entry_id = '%s' AND state = 'PENDING'\
        """
            .formatted(clock.instant(), entry));
  }

  /**
   * The entry gets another address, with the proof that the database wants, and without the emails
   * of the real way. Nothing that went to the one before works any more.
   */
  public void replaceAddress(Practice practice, UUID entry, String address) {
    helper.asAdministrator(replacementOf(practice, entry, address));
  }

  /** The same, for a transaction that somebody else begins. */
  public String replacementOf(Practice practice, UUID entry, String address) {
    return proposalOf(practice, entry, address)
        + """
        ;
        UPDATE transfers.address_change SET state = 'APPROVED', second_by_platform = gen_random_uuid(),
            second_at = '%3$s', ended_at = '%3$s'
          WHERE entry_id = '%1$s' AND state = 'PENDING';
        UPDATE transfers.directory_address SET address = '%2$s', problem = NULL
          WHERE entry_id = '%1$s';
        UPDATE transfers.address_change SET new_mark = (
              SELECT mark FROM transfers.directory_address WHERE entry_id = '%1$s')
          WHERE entry_id = '%1$s' AND state = 'APPROVED' AND new_mark IS NULL\
        """
            .formatted(entry, address, clock.instant());
  }

  /** Staff pause the reminders of a Request for two weeks. */
  public void pauseReminders(Practice practice, String request) {
    var staff = person(practice, "STAFF");
    postIn(
            sessionOf(staff),
            "/api/staff/practices/%s/requests/%s/pause".formatted(practice.id(), request),
            Map.of(
                "pressedBy",
                staff.email(),
                "until",
                LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).plusDays(14).toString()))
        .then()
        .statusCode(204);
  }

  /** The last change of {@link #replaceAddress} was wrong. The mark is a third one. */
  public void reverseAddress(UUID entry) {
    helper.asAdministrator(
        """
        UPDATE transfers.address_change c SET reversed_by = gen_random_uuid(), reversed_at = '%2$s'
          FROM transfers.directory_address a
          WHERE a.entry_id = '%1$s' AND c.new_mark = a.mark;
        UPDATE transfers.directory_address a SET address = c.old_address, problem = (
              SELECT min(s.problem) FROM (
                SELECT address, problem FROM transfers.stopped_mailbox
                UNION ALL SELECT address, problem FROM transfers.directory_address) s
              WHERE s.address = c.old_address)
          FROM transfers.address_change c WHERE a.entry_id = '%1$s' AND c.new_mark = a.mark;
        UPDATE transfers.address_change c SET restored_mark = a.mark
          FROM transfers.directory_address a WHERE a.entry_id = '%1$s' AND c.entry_id = a.entry_id
            AND c.reversed_at IS NOT NULL AND c.restored_mark IS NULL\
        """
            .formatted(entry, clock.instant()));
  }

  /** With a code, a visit, a browser that is remembered, and a wrong try. */
  private void addLink(Practice practice) {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    var later = now.plusDays(1);
    run(
        """
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, key_version, made_by,
          made_at, expires_at, ended_at, end_reason, practice_id)
        VALUES (?, 'UPLOAD', ?, sha256(?::text::bytea), 1, ?, ?, ?, ?, 'REPLACED', ?)\
        """,
        practice.link(),
        practice.request(),
        linkTokenOf(practice),
        practice.practiceAdmin(),
        now,
        later,
        now,
        practice.id());
    run(
        """
        INSERT INTO core.access_code (id, purpose, grant_id, code_hash, key_version, made_at,
          expires_at, practice_id)
        VALUES (?, 'OPEN_LINK', ?, sha256('invented'), 1, ?, ?, ?)\
        """,
        UUID.randomUUID(),
        practice.link(),
        now,
        now.plusMinutes(20),
        practice.id());
    run(
        """
        INSERT INTO core.link_visit (id, grant_id, token_hash, basis, started_at, ends_at,
          practice_id)
        VALUES (?, ?, sha256('invented'), gen_random_uuid(), ?, ?, ?)\
        """,
        UUID.randomUUID(),
        practice.link(),
        now,
        later,
        practice.id());
    run(
        """
        INSERT INTO core.remembered_browser (id, grant_id, token_hash, basis, made_at, ends_at,
          practice_id)
        VALUES (?, ?, sha256('invented'), gen_random_uuid(), ?, ?, ?)\
        """,
        UUID.randomUUID(),
        practice.link(),
        now,
        later,
        practice.id());
    run(
        """
        INSERT INTO core.link_try (id, grant_id, browser_hash, network_hash, made_at, practice_id)
        VALUES (?, ?, sha256('invented'), sha256('network'), ?, ?)\
        """,
        UUID.randomUUID(),
        practice.link(),
        now,
        practice.id());
  }

  /** Where the link went. The database knows it already when the Request had an address before. */
  private void addSending(Practice practice, String address, Instant at) {
    run(
        """
        INSERT INTO transfers.request_sending (grant_id, request_id, entry_id, address, mark,
          is_urgent, sent_at, practice_id)
        SELECT ?, ?, ?, ?, coalesce((SELECT mark FROM transfers.directory_address
          WHERE entry_id = ?), gen_random_uuid()), false, ?, ?
        ON CONFLICT (grant_id) DO UPDATE SET sent_at = excluded.sent_at\
        """,
        practice.link(),
        practice.request(),
        practice.directoryEntry(),
        remember(address),
        practice.directoryEntry(),
        at.atOffset(ZoneOffset.UTC),
        practice.id());
  }

  /** What stands in the address of the link. */
  public String linkTokenOf(Practice practice) {
    return remember("invented-upload-" + practice.link());
  }

  /**
   * The Request is sent, to an address that is confirmed, and its link is open in a browser after
   * the right code.
   *
   * @return the cookie of that browser, with its name
   */
  public String openLink(Practice practice) {
    var token = remember("invented" + UUID.randomUUID().toString().substring(1));
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    // One that is there stays, because a new one would end the links that went to it.
    var address =
        helper
            .asAdministrator(
                "SELECT address FROM transfers.directory_address WHERE entry_id = '%s'"
                    .formatted(practice.directoryEntry()))
            .stream()
            .findFirst()
            .orElseGet(() -> confirmAddress(practice, practice.directoryEntry()));
    // Nothing is sent without a signature, also when the test took the one away that was there.
    helper.asAdministrator(
        """
        UPDATE transfers.signing_pack SET signed_at = '%2$s' WHERE signed_at IS NULL
          AND id = (SELECT pack_id FROM transfers.request
            WHERE id = '%1$s' AND status = 'WAITING_FOR_SIGNATURE');
        INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
          SELECT pack_id, entry_id, practice_id FROM transfers.request r
          WHERE id = '%1$s' AND status = 'WAITING_FOR_SIGNATURE' AND NOT EXISTS (
            SELECT FROM transfers.signed_recipient n
            WHERE (n.pack_id, n.entry_id) = (r.pack_id, r.entry_id))\
        """
            .formatted(practice.request(), now));
    // It can be open already, and the database allows no other steps.
    for (var change :
        List.of(
            "SET status = 'READY_TO_SEND' WHERE status = 'WAITING_FOR_SIGNATURE' AND",
            ("SET sent_to = '%s', sent_mark = (SELECT mark FROM transfers.directory_address a"
                    + " WHERE a.entry_id = request.entry_id) WHERE")
                .formatted(address),
            "SET status = 'SENT' WHERE status = 'READY_TO_SEND' AND")) {
      helper.asAdministrator(
          "UPDATE transfers.request %s id = '%s'".formatted(change, practice.request()));
    }
    helper.asAdministrator(
        "DELETE FROM core.access_grant WHERE id = '%s'".formatted(practice.link()));
    addLink(practice);
    addSending(practice, address, clock.instant());
    run(
        "UPDATE core.access_grant SET ended_at = NULL, end_reason = NULL, basis = ("
            + "SELECT mark FROM transfers.directory_address WHERE entry_id = ?) WHERE id = ?",
        practice.directoryEntry(),
        practice.link());
    run(
        """
        INSERT INTO core.link_visit (id, grant_id, token_hash, basis, started_at, ends_at,
          practice_id)
        SELECT ?, ?, sha256(?::text::bytea), mark, ?, ?, ? FROM transfers.directory_address
        WHERE entry_id = ?\
        """,
        UUID.randomUUID(),
        practice.link(),
        token,
        now,
        now.plusDays(1),
        practice.id(),
        practice.directoryEntry());
    return SignInHelper.LINK_VISIT + practice.link() + "=1." + token;
  }

  /** The Practice Admin saw the photo ID of the Patient, without which nothing can be sent. */
  public void checkPatient(Practice practice, UUID pack) {
    run(
        """
        INSERT INTO transfers.patient_check (pack_id, state, kind, checked_by, checked_at,
          practice_id)
        VALUES (?, 'RECORDED', 'PHOTO_ID_IN_PERSON', ?, ?, ?)\
        """,
        pack,
        practice.practiceAdmin(),
        clock.instant().atOffset(ZoneOffset.UTC),
        practice.id());
  }

  /**
   * Somebody of the practice called this Old Practice, without which nothing can be sent there.
   *
   * @return its confirmed address
   */
  public String confirmAddress(Practice practice, UUID entry) {
    var address = remember("records." + entry + "@old.example");
    confirmAddress(practice, entry, address);
    return address;
  }

  public void confirmAddress(Practice practice, UUID entry, String address) {
    // In one transaction, because the database looks for the call at its end.
    helper.asAdministrator(
        """
        UPDATE transfers.directory_call SET state = 'OVERTAKEN', ended_at = '%5$s'
          WHERE entry_id = '%2$s' AND state = 'WAITING';
        INSERT INTO transfers.directory_call (id, entry_id, form_id, phone, listing, address,
            called_by, called_at, ended_at, needs_second, state, practice_id)
          VALUES (gen_random_uuid(), '%2$s', gen_random_uuid(), '0255501001',
            'https://listing.example/called', '%3$s', '%4$s', '%5$s', '%5$s', false, 'CONFIRMED',
            '%1$s');
        INSERT INTO transfers.directory_address (entry_id, address) VALUES ('%2$s', '%3$s')\
        """
            .formatted(
                practice.id(),
                entry,
                remember(address),
                practice.practiceAdmin(),
                clock.instant()));
  }

  /** Nobody has signed anything yet, so somebody can. The Patient was checked before that. */
  public void nothingIsSigned() {
    helper.asAdministrator("DELETE FROM transfers.signer_check");
    helper.asAdministrator("DELETE FROM transfers.signer");
    helper.asAdministrator("DELETE FROM transfers.signed_form");
    helper.asAdministrator("DELETE FROM transfers.signed_recipient");
    // The Patient will sign alone. A test that needs somebody else says so.
    helper.asAdministrator("UPDATE transfers.signing_pack SET someone_else_signs = false");
    helper.asAdministrator("TRUNCATE transfers.receipt, core.invitation_answer");
    helper.asAdministrator("DELETE FROM core.stored_file");
    // So nothing was sent either, and nobody sent anything back.
    helper.asAdministrator(
        "TRUNCATE core.incoming_file, core.incoming_part, core.upload_start, core.refused_file");
    helper.asAdministrator("TRUNCATE transfers.files_blocked, transfers.blocked_file");
    helper.asAdministrator("DELETE FROM transfers.delivery");
    helper.asAdministrator("DELETE FROM transfers.files_asked");
    helper.asAdministrator("DELETE FROM core.access_grant WHERE purpose = 'UPLOAD'");
    StoredFiles.clear();
  }

  /**
   * The signingPack is open on a tablet, and its Patient gave the right date of birth.
   *
   * @return the token of the visitor's session, which lasts a day, so that no test ends it by the
   *     way
   */
  public String openForm(Practice practice) {
    var token = remember("invented-visitor-" + UUID.randomUUID());
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    helper.asAdministrator(
        "DELETE FROM core.access_grant WHERE subject_id = '%s'".formatted(practice.signingPack()));
    run(
        """
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at,
          expires_at, opened_at, confirmed_at, practice_id)
        VALUES (?, 'SIGN_ON_TABLET', ?, sha256(?::text::bytea), ?, ?, ?, ?, ?, ?)\
        """,
        practice.openForm(),
        practice.signingPack(),
        "code of " + token,
        practice.practiceAdmin(),
        now,
        now.plusMinutes(10),
        now,
        now,
        practice.id());
    run(
        """
        INSERT INTO core.visitor_session (id, grant_id, token_hash, started_at, ends_at, practice_id)
        VALUES (?, ?, sha256(?::text::bytea), ?, ?, ?)\
        """,
        UUID.randomUUID(),
        practice.openForm(),
        token,
        now,
        now.plusDays(1),
        practice.id());
    return token;
  }

  /**
   * All three checks of the details as they are now, with this phone number. The practice has
   * neither that number nor a Reply Inbox yet, so it was checked, but nothing counts any more.
   */
  public void check(Practice practice, String phone) {
    var checked = UUID.randomUUID();
    run(
        """
        INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox, practice_id)
        SELECT ?, max(i.version) + 1, max(i.name), max(i.abn), ?, 'checked@clinic.example', p.id
        FROM core.practice p JOIN core.practice_identity i ON i.practice_id = p.id
        WHERE p.id = ? GROUP BY p.id\
        """,
        checked,
        remember(phone),
        practice.id());
    addChecks(practice, checked);
  }

  /** The practice has this phone number and a Reply Inbox, and all three checks of them count. */
  public void checkCompletely(Practice practice, String phone) {
    checkCompletely(practice, phone, "checked@clinic.example");
  }

  /** As above. This Reply Inbox gets the emails about open work from then on. */
  public void checkInbox(Practice practice, String address) {
    checkCompletely(practice, "0255501199", remember(address));
  }

  private void checkCompletely(Practice practice, String phone, String inbox) {
    var checked = UUID.randomUUID();
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    run("UPDATE core.practice SET phone = ? WHERE id = ?", remember(phone), practice.id());
    run(
        """
        INSERT INTO core.reply_inbox (id, address, state, saved_at, confirmed_at, practice_id)
        VALUES (?, ?, 'CONFIRMED', ?, ?, ?)\
        """,
        UUID.randomUUID(),
        inbox,
        now,
        now,
        practice.id());
    run(
        """
        INSERT INTO core.practice_identity (id, version, name, abn, phone, reply_inbox, practice_id)
        SELECT ?, identity_version, name, abn, phone, ?, id
        FROM core.practice WHERE id = ?\
        """,
        checked,
        inbox,
        practice.id());
    addChecks(practice, checked);
  }

  private void addChecks(Practice practice, UUID checked) {
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    run(
        """
        INSERT INTO core.practice_check (identity_id, kind, checked_by, checked_at, register_name,
          practice_id)
        VALUES (?, 'ABN', ?, ?, 'Invented Register Name', ?)\
        """,
        checked,
        UUID.randomUUID(),
        now,
        practice.id());
    run(
        """
        INSERT INTO core.practice_check (identity_id, kind, checked_by, checked_at, listing,
          practice_id)
        VALUES (?, 'LISTING', ?, ?, 'https://listing.example/invented', ?)\
        """,
        checked,
        UUID.randomUUID(),
        now,
        practice.id());
    run(
        """
        INSERT INTO core.practice_check (identity_id, kind, checked_by, checked_at,
          practice_admin_id, admin_name, admin_email, practice_id)
        VALUES (?, 'CALL', ?, ?, ?, 'Invented Person', 'checked@clinic.example', ?)\
        """,
        checked,
        UUID.randomUUID(),
        now,
        practice.practiceAdmin(),
        practice.id());
  }

  private static String linkOf(UUID person) {
    return remember("invented-link-" + person);
  }

  /** The one with this role, who has a set-up link and no password yet. */
  public Person person(Practice practice, String role) {
    var row =
        helper
            .asAdministrator(
                "SELECT id || ' ' || email FROM core.person WHERE practice_id = '%s' AND role = '%s'"
                    .formatted(practice.id(), role))
            .getFirst()
            .split(" ");
    var id = UUID.fromString(row[0]);
    return new Person(id, row[1], linkOf(id));
  }

  /** One more, who has no set-up link. {@link #person} can give either of them from then on. */
  public Person addStaff(Practice practice) {
    var id = UUID.randomUUID();
    var email = remember(id + "@clinic.example");
    run(
        """
        INSERT INTO core.person (id, name, email, role, created_at, practice_id)
        VALUES (?, ?, ?, 'STAFF', ?, ?)\
        """,
        id,
        remember("Invented Person " + id),
        email,
        clock.instant().atOffset(ZoneOffset.UTC),
        practice.id());
    return new Person(id, email, null);
  }

  /**
   * The token of a new session.
   *
   * @param step that the sign-in still misses, or null
   */
  public String sessionOf(Practice practice, String role, String step) {
    var token = remember("invented-session-" + UUID.randomUUID());
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    run(
        """
        INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at, step, practice_id)
        SELECT ?, sha256(?::text::bytea), id, ?, ?, ?, practice_id FROM core.person
        WHERE practice_id = ? AND role = ?\
        """,
        UUID.randomUUID(),
        token,
        now,
        now.plus(Duration.ofHours(8)),
        step,
        practice.id(),
        role);
    return token;
  }

  /** The token of a new session of somebody who is signed in completely. */
  public String sessionOf(Person person) {
    var token = remember("invented-session-" + UUID.randomUUID());
    var now = clock.instant().atOffset(ZoneOffset.UTC);
    run(
        """
        INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at, practice_id)
        SELECT ?, sha256(?::text::bytea), id, ?, ?, practice_id FROM core.person WHERE id = ?\
        """,
        UUID.randomUUID(),
        token,
        now,
        now.plus(Duration.ofHours(8)),
        person.id());
    return token;
  }

  /**
   * For tests that need a row in every table. What was added is still a draft, and the end of a
   * Request deletes that, which nobody can once it has a receipt.
   */
  public void addReceipt(Practice practice) {
    run(
        """
        INSERT INTO transfers.receipt (id, request_id, delivery_id, kind, file_id, made_at,
          practice_id)
        SELECT gen_random_uuid(), ?, ?, 'SENDING', file_id, signed_at, practice_id
        FROM transfers.signed_form WHERE pack_id = ?\
        """,
        practice.request(),
        practice.delivery(),
        practice.signingPack());
  }

  /**
   * As above: a form on paper that nobody printed or scanned, beside the one that was signed on a
   * screen. Only a test can have both.
   */
  public void addPaperForm(Practice practice) {
    helper.asAdministrator(
        """
        ALTER TABLE transfers.paper_form DISABLE TRIGGER check_paper_form;
        INSERT INTO core.stored_file (id, practice_id, purpose, subject_id, stored_name, hash, size,
            state, made_at)
          SELECT gen_random_uuid(), practice_id, 'PAPER_FORM', '%2$s', gen_random_uuid(), hash, size,
            state, made_at FROM core.stored_file
          WHERE practice_id = '%1$s' AND purpose = 'SIGNED_FORM' LIMIT 1;
        INSERT INTO transfers.paper_print (id, practice_id, request_id, number, entry_id, fingerprint,
            words, first_printed_at, printed_by)
          VALUES (gen_random_uuid(), '%1$s', '%2$s', 1, '%3$s', 'invented', 1, now(), '%4$s');
        INSERT INTO transfers.paper_form (request_id, practice_id, print_id, file_id, kind, signed_on,
            signer_name, signer_email, authority, confirmed_by, confirmed_at)
          SELECT n.request_id, n.practice_id, n.id, f.id, 'PDF', '2026-12-01', 'Invented Paper %2$s',
            '%2$s@paper.example', 'PARENT', '%4$s', now()
          FROM transfers.paper_print n JOIN core.stored_file f ON f.subject_id = n.request_id
          WHERE n.request_id = '%2$s' AND f.purpose = 'PAPER_FORM';
        INSERT INTO transfers.paper_signer_check (request_id, practice_id, seen, checked_by, checked_at)
          VALUES ('%2$s', '%1$s', 'Invented licence on paper', '%4$s', now());
        ALTER TABLE transfers.paper_form ENABLE TRIGGER check_paper_form\
        """
            .formatted(
                practice.id(),
                practice.request(),
                practice.directoryEntry(),
                practice.practiceAdmin()));
  }

  /** Only what the gate reads, so no time gets longer. The button does more: see SuspensionTest. */
  public void suspend(Practice practice) {
    run("UPDATE core.practice SET status = 'SUSPENDED' WHERE id = ?", practice.id());
  }

  public void switchOff(Practice practice) {
    run(
        "UPDATE core.practice_product SET switched_on = false WHERE practice_id = ?",
        practice.id());
  }

  private void run(String sql, Object... values) {
    helper.changeOne(sql, values);
  }
}
