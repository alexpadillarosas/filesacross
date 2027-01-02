package com.filesacross.server.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads the structure of the database, and says what is missing for the separation between
 * practices (AD-3, Q-3, Q-4). It finds every table by itself.
 */
final class PracticeTables {

  /**
   * Tables that belong to no practice. Each needs a reason:
   *
   * <ul>
   *   <li>setting: numbers of the platform. Only its own transactions write them
   *   <li>setting_for_open_work: which of them count for open work, too. As above
   *   <li>email_wording: the words of emails, for every practice. As above
   *   <li>sign_in_try: counts by hashes of what was typed, also for people who don't exist
   *   <li>network_try: counts by a keyed hash of an address over all practices, and says nothing
   *       about any of them
   *   <li>reference_try: what visitors typed, also for Requests that don't exist, and nothing in it
   *       says which
   *   <li>outside_counter: one number, for the entries of all practices together
   *   <li>directory_entry: the list of Old Practices that every practice sees (AD-14). Who added
   *       one is in directory_addition, which belongs to a practice
   *   <li>directory_address: their confirmed addresses, as above. Who confirmed one is in
   *       directory_call, which belongs to a practice
   *   <li>past_hold: how long an address was held up, without a word about whose proposal that was.
   *       The application has no right to it
   *   <li>stopped_mailbox: which addresses sent emails back before they were replaced, as in
   *       directory_address. The application only reads it
   *   <li>renewed_mark: which confirmation of the same address came after which, with random IDs
   *       only. The application has no right to it
   *   <li>scan_alert: when the Super Admin was told last that files wait too long, without a word
   *       about whose. The application has no right to it
   *   <li>file_alert: the IDs of files about which the Super Admin must still be told, without a
   *       word about whose. The application has no right to it
   *   <li>page_search_count: how often somebody searched from public pages, by keyed hashes of the
   *       browser and of the network, which is counted over all pages. Nobody reaches it through an
   *       endpoint, also not the helping Super Admin
   *   <li>page_try: how often codes were asked for and typed on public pages, as above, and by
   *       keyed hashes of the address and of the page
   * </ul>
   */
  static final Set<String> SHARED =
      Set.of(
          "core.setting",
          "core.setting_for_open_work",
          "core.email_wording",
          "core.sign_in_try",
          "core.network_try",
          "core.reference_try",
          "core.outside_counter",
          "transfers.directory_entry",
          "transfers.directory_address",
          "transfers.past_hold",
          "transfers.stopped_mailbox",
          "transfers.renewed_mark",
          "core.scan_alert",
          "core.file_alert",
          "core.page_search_count",
          "core.page_try");

  /**
   * Tables with a practice_id where no practice may ever have a row. Each needs a CHECK that says
   * so:
   *
   * <ul>
   *   <li>passkey, passkey_challenge: only the Super Admin has passkeys
   *   <li>practice_help: only the Super Admin helps practices
   * </ul>
   */
  static final Set<String> ONLY_PLATFORM =
      Set.of("core.passkey", "core.passkey_challenge", "core.practice_help");

  /**
   * What the Super Admin reaches while helping a practice: the commands that a policy opens, each
   * with the only kinds of rows, unless it is all of them. Every other table with a practice_id is
   * closed then, also every later one, and the list below says why.
   */
  static final Map<String, List<String>> OPEN_WHILE_HELPING =
      Map.ofEntries(
          Map.entry("core.practice", List.of("SELECT", "UPDATE")),
          Map.entry("core.practice_product", List.of("SELECT")),
          Map.entry("core.practice_identity", List.of("SELECT")),
          Map.entry("core.practice_check", List.of("SELECT")),
          Map.entry("core.reply_inbox", List.of("INSERT", "SELECT", "UPDATE")),
          Map.entry("core.public_page", List.of("SELECT")),
          Map.entry("core.public_page_address", List.of("SELECT")),
          Map.entry("core.practice_setting", List.of("ALL")),
          Map.entry("core.practice_setting_for_open_work", List.of("SELECT")),
          // Only whether a wish about open Requests is done.
          Map.entry("core.job", List.of("SELECT REQUEST_TO_SEND REQUEST_TO_SIGN UPLOAD_LINK")),
          // Nobody can be added but by joining, and no sign-in can be made, only ended.
          Map.entry("core.person", List.of("SELECT", "UPDATE")),
          Map.entry("core.set_up_link", List.of("ALL")),
          Map.entry("core.invitation", List.of("INSERT", "SELECT", "UPDATE")),
          Map.entry("core.reset_call", List.of("INSERT", "SELECT", "UPDATE")),
          Map.entry("core.session", List.of("DELETE", "SELECT")),
          Map.entry("core.recovery_code", List.of("DELETE", "SELECT")),
          Map.entry("core.remembered_computer", List.of("DELETE", "SELECT")),
          Map.entry(
              "core.access_code",
              List.of(
                  "INSERT CONFIRM_REPLY_INBOX",
                  "SELECT CONFIRM_REPLY_INBOX",
                  "UPDATE CONFIRM_REPLY_INBOX")),
          Map.entry(
              "core.email",
              List.of(
                  "DELETE COLLEAGUE_RESET INVITATION REPLY_INBOX_CODE SIGN_IN_RESET",
                  "INSERT COLLEAGUE_RESET INVITATION PRACTICE_CHANGED REPLY_INBOX_CODE SIGN_IN_RESET",
                  "SELECT COLLEAGUE_RESET INVITATION REPLY_INBOX_CODE SIGN_IN_RESET")),
          Map.entry(
              "core.access_grant",
              List.of(
                  "SELECT SIGN_ON_PHONE SIGN_ON_TABLET", "UPDATE SIGN_ON_PHONE SIGN_ON_TABLET")),
          // Of the grants above.
          Map.entry("core.visitor_session", List.of("DELETE", "SELECT")),
          Map.entry(
              "core.history",
              List.of(
                  "INSERT CODE_REFUSED CODE_SENT_AGAIN EMAIL_CHANGED INVITATION_CANCELLED"
                      + " INVITATION_REFUSED INVITATION_SENT INVITATION_SENT_AGAIN PERSON_REMOVED"
                      + " PRACTICE_CHECKS_ENDED PRACTICE_DETAILS_CHANGED REPLY_INBOX_CHANGED"
                      + " REPLY_INBOX_CONFIRMED REPLY_INBOX_WITHDRAWN RESET_CALL_RECORDED"
                      + " RESET_LINK_SENT_AGAIN ROLE_CHANGED SETTING_CHANGED SIGNING_ENDED"
                      + " SIGN_IN_RESET",
                  "SELECT CODE_REFUSED CODE_SENT_AGAIN EMAIL_CHANGED INVITATION_ACCEPTED"
                      + " INVITATION_CANCELLED INVITATION_REFUSED INVITATION_SENT"
                      + " INVITATION_SENT_AGAIN PERSON_REMOVED PRACTICE_CHECKS_ENDED"
                      + " PRACTICE_DETAILS_CHANGED PUBLIC_PAGE_ADDRESS_ADDED"
                      + " PUBLIC_PAGE_SWITCHED_OFF PUBLIC_PAGE_SWITCHED_ON"
                      + " REPLY_INBOX_CHANGED REPLY_INBOX_CONFIRMED"
                      + " REPLY_INBOX_WITHDRAWN RESET_CALL_RECORDED RESET_LINK_SENT_AGAIN"
                      + " ROLE_CHANGED SETTING_CHANGED SIGN_IN_RESET")));

  /**
   * Emails that stay closed then. Each needs a reason:
   *
   * <ul>
   *   <li>FILE_CHANGED: about a file of a Request
   *   <li>REQUEST, REQUEST_ENDED, REQUEST_ENDS_SOON, REQUEST_ANSWERED, UPLOAD_CODE,
   *       REQUEST_REMINDER, FORM_TO_SIGN, LINK_ENDS_SOON: about a Request
   *   <li>PASSWORD_CHANGED: only the person writes and gets it, so nothing here needs it
   *   <li>SUPER_ADMIN_RESET, PASSKEY_ADDED, PASSKEY_REMOVED, PASSKEYS_COMPLETE, PASSKEY_COPIED,
   *       PRACTICE_STILL_SUSPENDED: to the Super Admin, not of the practice
   *   <li>CHANGE_WAITS, CHANGE_WAITS_FOR_SUPER_ADMIN, ADDRESS_REPLACED: about a proposal, which
   *       nobody may see through a second door
   *   <li>SCANS_LATE: to the Super Admin, about no practice
   *   <li>FILES_NEED_ANSWER, FILES_NOT_ACCEPTED, FILES_DELETED, CHECK_DELAYED,
   *       CHECK_DELAYED_FOR_PRACTICE, FILES_GONE, SENDING_RECEIPT, SENDING_RECEIPT_INCOMPLETE,
   *       RECORD_ARRIVED, DELIVERY_RECEIPT, DELIVERY_RECEIPT_COPY, FILES_DELETED_SOON: about the
   *       Records that somebody sent for a Request
   *   <li>PERSON_SENT, PERSON_ARRIVED, PERSON_PROBLEM, PERSON_WITHDRAWN: to a Patient or Signer
   *   <li>FILES_BLOCKED, FILES_BLOCKED_FOR_PRACTICE, FILES_BLOCKED_FOR_SUPER_ADMIN: as those about
   *       the Records
   *   <li>PAGE_CODE, PAGE_FORM_SIGNED: to somebody who fills in the form on the public page
   * </ul>
   */
  static final Set<String> EMAILS_CLOSED_WHILE_HELPING =
      Set.of(
          "FILE_CHANGED",
          "REQUEST",
          "REQUEST_ENDED",
          "REQUEST_ENDS_SOON",
          "REQUEST_ANSWERED",
          "UPLOAD_CODE",
          "PASSWORD_CHANGED",
          "SUPER_ADMIN_RESET",
          "PASSKEY_ADDED",
          "PASSKEY_REMOVED",
          "PASSKEYS_COMPLETE",
          "PASSKEY_COPIED",
          "PRACTICE_STILL_SUSPENDED",
          "CHANGE_WAITS",
          "CHANGE_WAITS_FOR_SUPER_ADMIN",
          "ADDRESS_REPLACED",
          "REQUEST_REMINDER",
          "SCANS_LATE",
          "FILES_NEED_ANSWER",
          "FILES_NOT_ACCEPTED",
          "FILES_DELETED",
          "CHECK_DELAYED",
          "CHECK_DELAYED_FOR_PRACTICE",
          "FORM_TO_SIGN",
          "LINK_ENDS_SOON",
          "FILES_GONE",
          "SENDING_RECEIPT",
          "SENDING_RECEIPT_INCOMPLETE",
          "RECORD_ARRIVED",
          "PAGE_CODE",
          "PAGE_FORM_SIGNED",
          "DELIVERY_RECEIPT",
          "DELIVERY_RECEIPT_COPY",
          "FILES_DELETED_SOON",
          "PERSON_SENT",
          "PERSON_ARRIVED",
          "PERSON_PROBLEM",
          "PERSON_WITHDRAWN",
          "FILES_BLOCKED",
          "FILES_BLOCKED_FOR_PRACTICE",
          "FILES_BLOCKED_FOR_SUPER_ADMIN");

  /**
   * Those that stay closed then. Each needs a reason:
   *
   * <ul>
   *   <li>everything of transfers: Requests, Patients, forms, answers, notes, what was asked for,
   *       and who looked at what. One person could otherwise propose another address and approve it
   *   <li>stored_file: signed forms
   *   <li>incoming_file, incoming_part, upload_start: Records that somebody sends, with the names
   *       of their files
   *   <li>refused_file: as those, with the names and why each wasn't accepted
   *   <li>link_visit, remembered_browser, link_try: what other businesses did with a Request
   *   <li>page_visit: who has the public page open at this moment
   *   <li>page_code, page_confirmation: who confirms an address there
   *   <li>passkey, passkey_challenge, practice_help: of the Super Admin, not of the practice
   *   <li>practice_stop: helping a practice never ends what stopped it
   *   <li>outside_entry: which Requests ended
   *   <li>invitation_answer: the address of another business, and it is about no practice
   * </ul>
   */
  static final Set<String> CLOSED_WHILE_HELPING =
      Set.of(
          "core.stored_file",
          "core.link_visit",
          "core.remembered_browser",
          "core.link_try",
          "core.page_visit",
          "core.page_code",
          "core.page_confirmation",
          "core.passkey",
          "core.passkey_challenge",
          "core.practice_help",
          "core.practice_stop",
          "core.outside_entry",
          "core.incoming_file",
          "core.incoming_part",
          "core.upload_start",
          "core.refused_file",
          "core.invitation_answer",
          "transfers.address_change",
          "transfers.call_again",
          "transfers.directory_addition",
          "transfers.directory_call",
          "transfers.delivery",
          "transfers.file_confirmation",
          "transfers.patient_call",
          "transfers.patient_check",
          "transfers.receipt",
          "transfers.request",
          "transfers.request_answer",
          "transfers.request_opening",
          "transfers.request_note",
          "transfers.request_note_deletion",
          "transfers.request_sending",
          "transfers.request_reminder",
          "transfers.form_email",
          "transfers.form_spam_report",
          "transfers.signed_form",
          "transfers.signed_recipient",
          "transfers.signer",
          "transfers.signer_check",
          "transfers.signing_pack",
          "transfers.typed_recipient",
          "transfers.files_asked",
          "transfers.paper_print",
          "transfers.paper_form",
          "transfers.paper_signer_check",
          "transfers.files_blocked",
          "transfers.blocked_file");

  /** The practices themselves: their ID is the practice. */
  static final String PRACTICE = "core.practice";

  /**
   * Every schema except those of PostgreSQL itself, temporary ones, and Flyway's list. Names that
   * begin with "pg_" are reserved, so nobody can make one.
   */
  static final String OUR_SCHEMAS =
      "(nspname !~ '^pg_' AND nspname NOT IN ('information_schema', 'migrations'))";

  /**
   * IDs that no foreign key checks. Each needs a reason:
   *
   * <ul>
   *   <li>history: an entry stays when what it is about is deleted
   *   <li>practice_check.checked_by, reset_call.called_by, directory_call.decided_by_platform,
   *       email_wording.made_by, practice_stop.started_by, practice_stop.ended_by,
   *       public_page_address.added_by: the Super Admin belongs to no practice
   *   <li>practice_help.helped_practice_id: the row belongs to the platform, and only names the
   *       practice, which a lookup found
   *   <li>practice_help.session_id: the row stays when the session goes, so that its end is written
   *       down. It counts only with a session that is there
   *   <li>access_grant.subject_id: what a visitor may see belongs to another module, which looks
   *       for it only in the practice of the grant
   *   <li>stored_file.subject_id: what a file belongs to is in another module, as above
   *   <li>stored_file.stored_name: made by chance, and only the store of files has it too
   *   <li>incoming_file.subject_id, upload_start.subject_id, refused_file.subject_id: as
   *       stored_file.subject_id
   *   <li>refused_file.replaced_by: the file that was added in its place. That one can go first
   *   <li>invitation_answer.subject_id: as stored_file.subject_id
   *   <li>delivery.copy_run: made by chance for one run of the job that copies its files
   *   <li>incoming_file.stored_name: as stored_file.stored_name
   *   <li>file_alert.file_id: an exchanged file is refused, and its row goes about an hour later,
   *       but the Super Admin must hear of it all the same. The email that tells it deletes the row
   *       here: at once, or a day after the last one of its kind at the latest
   *   <li>upload_start.press, delivery.press, delivery.presses: made by the browser for one file,
   *       and for sending all
   *   <li>file_confirmation.file_id: of another module, and the file can go long before what was
   *       said about it
   *   <li>email.about_id: what the email is about is in another module, as above
   *   <li>outside_entry.subject_id: what ended is in another module, as above
   *   <li>outside_entry.line_id, outside_counter.line_id: made by chance for one line of numbers
   *   <li>recovery_code.set_id: a set has no row of its own
   *   <li>directory_address.mark, link_visit.basis, remembered_browser.basis, outside_entry.mark:
   *       made by chance for one confirmation of an address, whose row can go before what was
   *       opened with it, or before the entry about it is written
   *   <li>request_opening.page_id: made by the browser for one page
   *   <li>request_answer.press: made by the browser for one answer
   *   <li>request_note.press, request_note_deletion.press: made by the browser for one note
   *   <li>files_asked.press: made by the browser each time that somebody asks for more files
   *   <li>files_blocked.press: made by the browser each time that somebody blocks files
   *   <li>blocked_file.file_id: the row stays when the file is deleted
   *   <li>delivery.came_mark: as request.sent_mark
   *   <li>practice.form_id, invitation.form_id, directory_addition.form_id, directory_call.form_id,
   *       signing_pack.form_id, address_change.form_id: made by the browser for one form
   *   <li>access_grant.basis, request.sent_mark, address_change.old_mark, address_change.new_mark,
   *       request_sending.mark, directory_call.about_mark, renewed_mark.earlier_mark,
   *       renewed_mark.later_mark: as directory_address.mark, and they stay when that is another
   *       one
   *   <li>address_change.second_by_platform, address_change.platform_by,
   *       address_change.reversed_by: the Super Admin, as above
   *   <li>page_code, page_confirmation: the visit can go first, a form is only named by the page,
   *       the code goes before what it confirmed, and the SigningPack comes later
   * </ul>
   */
  static final Set<String> WITHOUT_LINK =
      Set.of(
          "core.history.actor_id",
          "core.history.subject_id",
          "core.history.practice_id",
          "core.access_grant.subject_id",
          "core.email.about_id",
          "core.email_wording.made_by",
          "core.stored_file.subject_id",
          "core.stored_file.stored_name",
          "core.invitation_answer.subject_id",
          "transfers.delivery.copy_run",
          "transfers.delivery.presses",
          "core.incoming_file.subject_id",
          "core.incoming_file.stored_name",
          "core.file_alert.file_id",
          "core.upload_start.subject_id",
          "core.upload_start.press",
          "core.refused_file.subject_id",
          "core.refused_file.replaced_by",
          "core.outside_entry.subject_id",
          "core.outside_entry.line_id",
          "core.outside_entry.mark",
          "core.outside_counter.line_id",
          "core.recovery_code.set_id",
          "core.practice.form_id",
          "core.practice_check.checked_by",
          "core.practice_help.helped_practice_id",
          "core.practice_help.session_id",
          "core.practice_stop.started_by",
          "core.practice_stop.ended_by",
          "core.public_page_address.added_by",
          "core.link_visit.basis",
          "core.remembered_browser.basis",
          "core.reset_call.called_by",
          "core.invitation.form_id",
          "core.access_grant.basis",
          "transfers.request.sent_mark",
          "transfers.request_sending.mark",
          "transfers.renewed_mark.earlier_mark",
          "transfers.renewed_mark.later_mark",
          "transfers.directory_call.about_mark",
          "transfers.past_hold.mark",
          "transfers.address_change.form_id",
          "transfers.address_change.old_mark",
          "transfers.address_change.new_mark",
          "transfers.address_change.restored_mark",
          "transfers.address_change.second_by_platform",
          "transfers.address_change.platform_by",
          "transfers.address_change.reversed_by",
          "transfers.directory_addition.form_id",
          "transfers.directory_address.mark",
          "transfers.directory_call.decided_by_platform",
          "transfers.directory_call.form_id",
          "transfers.signing_pack.form_id",
          "transfers.request_opening.page_id",
          "transfers.request_answer.press",
          "transfers.delivery.press",
          "transfers.file_confirmation.file_id",
          "transfers.request_note.press",
          "transfers.request_note_deletion.press",
          "core.page_code.visit_id",
          "core.page_code.form_id",
          "core.page_confirmation.visit_id",
          "core.page_confirmation.form_id",
          "core.page_confirmation.pack_id",
          "core.page_confirmation.code_id",
          "transfers.files_asked.press",
          "transfers.files_blocked.press",
          "transfers.blocked_file.file_id",
          "transfers.delivery.came_mark");

  private static final String NOBODY = "'00000000-0000-0000-0000-000000000000'::uuid";

  private static final String OF_THIS_PRACTICE = "(practice_id = core.current_practice())";
  private static final String OF_THIS_PRACTICE_OR_PLATFORM =
      "((practice_id = core.current_practice())"
          + " OR ((practice_id IS NULL) AND core.is_platform()))";
  private static final String THE_PRACTICE = "(id = core.current_practice())";

  private PracticeTables() {}

  /** Those with a practice_id. */
  static List<String> owned(Connection connection) throws SQLException {
    return rows(
        connection,
        """
        SELECT format('%I.%I', nspname, relname) FROM pg_class c
          JOIN pg_namespace n ON n.oid = relnamespace
          JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'practice_id'
        WHERE c.relkind IN ('r', 'p') AND NOT a.attisdropped AND \
        """
            + OUR_SCHEMAS
            + " ORDER BY 1");
  }

  static List<String> problems(Connection connection) throws SQLException {
    var owned = owned(connection);
    var problems = new ArrayList<String>();
    for (var other :
        rows(
            connection,
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace WHERE relkind NOT IN ('r', 'i', 'S', 't', 'c') AND \
            """
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      problems.add(other + " is no plain table, so this test can't say who sees its rows");
    }
    for (var table :
        rows(
            connection,
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace WHERE relkind = 'r' AND \
            """
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      if (SHARED.contains(table)) {
        if (owned.contains(table)) {
          problems.add(table + " has a practice_id, so take it out of PracticeTables.SHARED");
        }
      } else if (owned.contains(table) || table.equals(PRACTICE)) {
        checkPolicies(connection, table, problems);
      } else {
        problems.add(
            table + " needs a practice_id, or a reason in PracticeTables.SHARED why it has none");
      }
    }
    checkLinks(connection, owned, problems);
    checkIds(connection, problems);
    checkNobody(connection, problems);
    return problems;
  }

  private static void checkPolicies(Connection connection, String table, List<String> problems)
      throws SQLException {
    if (!isTrue(
        connection,
        "SELECT relrowsecurity AND relforcerowsecurity FROM pg_class WHERE oid = '%s'::regclass"
            .formatted(table))) {
      problems.add(table + " needs ENABLE and FORCE ROW LEVEL SECURITY");
    }
    var expected =
        table.equals(PRACTICE)
            ? THE_PRACTICE
            : isTrue(
                    connection,
                    """
                    SELECT attnotnull FROM pg_attribute
                    WHERE attrelid = '%s'::regclass AND attname = 'practice_id'\
                    """
                        .formatted(table))
                ? OF_THIS_PRACTICE
                : OF_THIS_PRACTICE_OR_PLATFORM;
    // The role of the lookup functions reads, and only the columns that it was given. A RESTRICTIVE
    // policy only takes something away, here from the role that deletes.
    var others =
        rows(
            connection,
            """
            SELECT concat_ws(' ', cmd, permissive, roles, qual, 'CHECK', with_check) FROM pg_policies
            WHERE format('%%I.%%I', schemaname, tablename) = '%s' AND policyname !~ '^helping'
              AND (roles, cmd, qual) IS DISTINCT FROM ('{filesacross_lookup}', 'SELECT', 'true')
              AND (roles, permissive) IS DISTINCT FROM ('{filesacross_disposal}', 'RESTRICTIVE')\
            """
                .formatted(table));
    var wanted = "ALL PERMISSIVE {public} " + expected + " CHECK";
    if (!others.equals(List.of(wanted))) {
      problems.add(table + " needs exactly the policy " + wanted + ", and has " + others);
    }
    checkHelping(connection, table, problems);
  }

  /** The policies for whoever helps a practice. They must name the practice, and the rows. */
  private static void checkHelping(Connection connection, String table, List<String> problems)
      throws SQLException {
    var open = OPEN_WHILE_HELPING.get(table);
    if ((open != null) == CLOSED_WHILE_HELPING.contains(table)) {
      problems.add(
          table
              + " needs a reason in PracticeTables why it is closed while the Super Admin helps, or"
              + " open");
      return;
    }
    var policies =
        rows(
            connection,
            """
            SELECT concat_ws(' ', cmd,
              (SELECT string_agg(DISTINCT word[1], ' ' ORDER BY word[1])
                FROM regexp_matches(rule, $$'([A-Z_]+)'$$, 'g') word),
              CASE WHEN permissive <> 'PERMISSIVE' OR roles <> '{public}'
                OR rule !~ '^[(]+(practice_)?id = core[.]helped_practice[(][)][)]' OR rule ~ ' OR '
                THEN 'but not only for the practice' END)
            FROM pg_policies, concat_ws(' and ', qual, with_check) AS rule
            WHERE format('%%I.%%I', schemaname, tablename) = '%s' AND policyname ~ '^helping'
            ORDER BY 1\
            """
                .formatted(table));
    var wanted = open == null ? List.of() : open;
    if (!policies.equals(wanted)) {
      problems.add(
          table + " needs exactly the policies for helping " + wanted + ", and has " + policies);
    }
  }

  /**
   * A link that leaves out the practice, or can be null there, could point at another one's row.
   */
  private static void checkLinks(Connection connection, List<String> owned, List<String> problems)
      throws SQLException {
    for (var link :
        rows(
            connection,
            """
            SELECT concat_ws('|', k.conname, format('%I.%I', n.nspname, c.relname),
              (SELECT format('%I.%I', nspname, relname) FROM pg_class t
                 JOIN pg_namespace ON pg_namespace.oid = t.relnamespace WHERE t.oid = k.confrelid),
              EXISTS (
                SELECT FROM unnest(k.conkey, k.confkey) AS pair (here, there)
                  JOIN pg_attribute h ON h.attrelid = k.conrelid AND h.attnum = here
                  JOIN pg_attribute t ON t.attrelid = k.confrelid AND t.attnum = there
                WHERE (h.attname, t.attname) = ('practice_id', 'practice_id') AND h.attnotnull
                  OR (h.attname, t.attname) = ('practice_key', 'practice_key') AND h.attnotnull
                    AND h.attgenerated = 's' AND t.attgenerated = 's'
                    AND (SELECT count(DISTINCT pg_get_expr(adbin, adrelid)) = 1
                           AND min(pg_get_expr(adbin, adrelid)) LIKE 'COALESCE(practice_id, %'
                         FROM pg_attrdef WHERE (adrelid, adnum) IN
                           ((k.conrelid, here), (k.confrelid, there)))),
              (SELECT string_agg(attname, ',') FROM pg_attribute
                WHERE attrelid = k.conrelid AND attnum = ANY (k.conkey)))
            FROM pg_constraint k JOIN pg_class c ON c.oid = k.conrelid
              JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE k.contype = 'f' AND \
            """
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      var parts = link.split("\\|");
      var from = parts[1];
      var to = parts[2];
      if (!owned.contains(to) && !to.equals(PRACTICE)) {
        continue;
      }
      if (!owned.contains(from)) {
        problems.add(from + " links to " + to + ", so it needs a practice_id too");
      } else if (to.equals(PRACTICE)) {
        if (!parts[4].equals("practice_id")) {
          problems.add(
              from + " links to " + to + " from " + parts[4] + ". Only practice_id may do that");
        }
      } else if (!parts[3].equals("t")) {
        problems.add(
            from
                + " links to "
                + to
                + " without the practice. The foreign key "
                + parts[0]
                + " needs practice_id, or practice_key when practice_id can be null");
      }
    }
  }

  /**
   * An ID without a foreign key could be one of another practice. A practice_id is also checked
   * when the practice_key made from it is.
   */
  private static void checkIds(Connection connection, List<String> problems) throws SQLException {
    for (var column :
        rows(
            connection,
            """
            SELECT format('%I.%I.%I', nspname, relname, attname) FROM pg_attribute a
              JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE relkind IN ('r', 'p') AND attnum > 0 AND NOT attisdropped
              AND atttypid IN ('uuid'::regtype, 'uuid[]'::regtype)
              AND attname NOT IN ('id', 'practice_key')
              AND NOT EXISTS (
                SELECT FROM pg_constraint k JOIN pg_attribute l
                  ON l.attrelid = k.conrelid AND l.attnum = ANY (k.conkey)
                WHERE k.contype = 'f' AND k.conrelid = c.oid
                  AND (l.attnum = a.attnum
                    OR (a.attname, l.attname) = ('practice_id', 'practice_key')))
              AND \
            """
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      if (!WITHOUT_LINK.contains(column)) {
        problems.add(
            column
                + " needs a foreign key, or a reason in PracticeTables.WITHOUT_LINK why it has"
                + " none");
      }
    }
  }

  /** The practice_key of "no practice" is all zeros, so no practice may have that ID. */
  private static void checkNobody(Connection connection, List<String> problems)
      throws SQLException {
    for (var table :
        rows(
            connection,
            """
            SELECT format('%I.%I', nspname, relname) FROM pg_class c
              JOIN pg_namespace n ON n.oid = relnamespace
              JOIN pg_attribute a ON a.attrelid = c.oid AND NOT attisdropped
                AND (attname = 'practice_key'
                  OR attname = 'id' AND (nspname, relname) = ('core', 'practice'))
            WHERE relkind = 'r' AND NOT EXISTS (
              SELECT FROM pg_constraint WHERE conrelid = c.oid AND contype = 'c' AND convalidated
                AND pg_get_constraintdef(oid) = format('CHECK ((%s <> %s))',
                  CASE attname WHEN 'id' THEN 'id' ELSE 'practice_id' END, $$NOBODY$$)) AND \
            """
                    .replace("NOBODY", NOBODY)
                + OUR_SCHEMAS
                + " ORDER BY 1")) {
      problems.add(table + " needs a CHECK that its practice isn't " + NOBODY);
    }
  }

  private static boolean isTrue(Connection connection, String sql) throws SQLException {
    return rows(connection, sql).equals(List.of("t"));
  }

  static List<String> rows(Connection connection, String sql) throws SQLException {
    var rows = new ArrayList<String>();
    try (var statement = connection.createStatement();
        var answer = statement.executeQuery(sql)) {
      while (answer.next()) {
        rows.add(answer.getString(1));
      }
    }
    return rows;
  }
}
