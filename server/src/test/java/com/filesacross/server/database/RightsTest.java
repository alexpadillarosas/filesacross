package com.filesacross.server.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.database.DatabaseException;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import com.filesacross.server.testing.ServerTest;
import com.filesacross.server.testing.SignInHelper;
import com.filesacross.server.testing.TwoPractices;
import com.filesacross.server.testing.TwoPractices.Practice;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;

/** What the running server may do with each table, and what it can never do. */
@ServerTest
class RightsTest {

  private static final String CODE =
      "INSERT INTO core.access_code (id, practice_id, purpose, reply_inbox_id, grant_id, code_hash,"
          + " key_version, made_at, expires_at)";

  @Inject Transactions transactions;
  @Inject History history;
  @Inject SignInHelper helper;
  @Inject TwoPractices practices;

  @BeforeEach
  void oneEntry() {
    helper.startEmpty();
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          history.record(connection, HistoryEvent.SIGN_IN_REFUSED, Actor.VISITOR, null);
          return null;
        });
  }

  /** HISTORY_CHANGE (Q-17). */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE core.history SET type = 'SIGNED_IN'",
        "UPDATE core.history SET details = '{}' WHERE false",
        "DELETE FROM core.history",
        "TRUNCATE core.history",
        "DROP TABLE core.history",
        "ALTER TABLE core.history DISABLE TRIGGER ALL",
        "INSERT INTO core.history SELECT * FROM core.history ON CONFLICT (id) DO UPDATE SET type = 'X'"
      })
  void theApplicationCannotChangeTheHistory(String statement) {
    assertRefused(statement);
    assertThat(helper.history()).containsExactly("SIGN_IN_REFUSED VISITOR");
  }

  /**
   * The server can make only what joining and a reset need: a person of a practice, never the Super
   * Admin, and a link for an invitation or a person of a practice, never one for the Super Admin.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'SUPER_ADMIN', now())",
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'STAFF', now())",
        "INSERT INTO core.person (id, email, practice_id, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', gen_random_uuid(), now())",
        "UPDATE core.invitation SET id = gen_random_uuid()",
        "UPDATE core.invitation SET name = 'A'",
        "DELETE FROM core.invitation",
        "UPDATE core.email SET invitation_id = gen_random_uuid()",
        "UPDATE core.email SET valid_until = now()",
        "DELETE FROM core.job",
        "UPDATE core.person SET email = 'a@b.example'",
        "DELETE FROM core.person",
        "INSERT INTO core.set_up_link (id, person_id, token_hash, made_at, expires_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), '', now(), now())",
        "INSERT INTO core.set_up_link (id, person_id, token_hash, made_at, expires_at)"
            + " SELECT gen_random_uuid(), id, sha256('a'), now(), now() + interval '1 hour'"
            + " FROM core.person WHERE role = 'SUPER_ADMIN'",
        "UPDATE core.email SET person_id = gen_random_uuid()",
        "UPDATE core.email SET reader_id = gen_random_uuid()",
        "UPDATE core.reset_call SET person_id = gen_random_uuid()",
        "DELETE FROM core.reset_call",
        "UPDATE core.set_up_link SET token_hash = ''",
        "UPDATE core.session SET step = NULL",
        "UPDATE core.recovery_code SET code_hash = ''",
        "UPDATE core.recovery_code SET person_id = gen_random_uuid()",
        "UPDATE core.remembered_computer SET person_id = gen_random_uuid()",
        "UPDATE core.setting SET key = 'session.length'",
        "TRUNCATE core.setting",
        "UPDATE core.practice_setting SET practice_id = gen_random_uuid()",
        "UPDATE core.practice_setting SET key = 'session.length'",
        "UPDATE core.setting_for_open_work SET key = 'session.length'",
        "UPDATE core.setting_for_open_work SET value = 60",
        "UPDATE core.practice_setting_for_open_work SET value = 60",
        "UPDATE core.email_wording SET body = 'A'",
        "DELETE FROM core.email_wording",
        "ALTER TABLE core.session DISABLE TRIGGER refuse_later_end",
        "UPDATE core.session SET started_at = now()",
        "UPDATE core.remembered_computer SET made_at = now()",
        "UPDATE core.set_up_link SET made_at = now()",
        "UPDATE core.access_grant SET made_at = now()",
        "UPDATE core.practice SET abn = '28999999902'",
        "UPDATE core.practice SET given_name = 'A'",
        "UPDATE core.practice_identity SET name = 'A'",
        "DELETE FROM core.practice_identity",
        "UPDATE core.practice_check SET identity_id = gen_random_uuid()",
        "UPDATE core.practice_check SET kind = 'ABN'",
        "DELETE FROM core.practice_check",
        "UPDATE core.email SET practice_identity_id = gen_random_uuid()",
        "UPDATE core.reply_inbox SET address = 'a@b.example'",
        "UPDATE core.access_code SET code_hash = ''",
        "UPDATE core.access_code SET key_version = 2",
        "UPDATE core.access_code SET grant_id = gen_random_uuid()",
        "UPDATE core.link_visit SET token_hash = ''",
        "UPDATE core.link_visit SET grant_id = gen_random_uuid()",
        "UPDATE core.remembered_browser SET grant_id = gen_random_uuid()",
        "UPDATE core.link_try SET made_at = now()",
        "UPDATE core.network_try SET made_at = now()",
        "UPDATE core.reference_try SET made_at = now()",
        "UPDATE core.page_search_count SET key_hash = ''",
        "UPDATE core.page_search_count SET counted = 'NETWORK'",
        "UPDATE core.page_try SET made_at = now()",
        "UPDATE core.page_code SET code_hash = ''",
        "UPDATE core.page_code SET address_hash = ''",
        "UPDATE core.page_code SET visit_id = gen_random_uuid()",
        "UPDATE core.page_code SET form_id = gen_random_uuid()",
        "UPDATE core.page_confirmation SET address_hash = ''",
        "UPDATE core.page_confirmation SET pack_id = gen_random_uuid()",
        "UPDATE core.page_confirmation SET confirmed_at = now()",
        "UPDATE core.page_confirmation SET code_hash = ''",
        "UPDATE transfers.typed_recipient SET name = 'Another'",
        "DELETE FROM transfers.typed_recipient",
        "UPDATE core.reference_try SET reference = 'AAA-AAA'",
        "UPDATE core.link_visit SET started_at = now()",
        "UPDATE core.remembered_browser SET made_at = now()",
        "UPDATE core.access_code SET made_at = now()",
        "UPDATE core.access_code SET reply_inbox_id = gen_random_uuid()",
        "UPDATE core.email SET access_code_id = gen_random_uuid()",
        "UPDATE core.access_grant SET token_hash = ''",
        "UPDATE core.access_grant SET subject_id = gen_random_uuid()",
        "UPDATE core.access_grant SET purpose = 'SIGN_ON_TABLET'",
        "UPDATE core.access_grant SET purpose = 'SIGN_ON_PHONE'",
        "UPDATE core.access_grant SET purpose = 'SIGN_BY_EMAIL'",
        "UPDATE transfers.form_email SET address = 'a@b.example'",
        "UPDATE transfers.form_email SET sent_by = gen_random_uuid()",
        "UPDATE transfers.form_email SET made_at = now()",
        "UPDATE transfers.form_email SET last_day = now()",
        "DELETE FROM transfers.form_email",
        "UPDATE transfers.form_spam_report SET address_hash = sha256('a')",
        "DELETE FROM transfers.form_spam_report",
        "UPDATE transfers.signed_form SET device = 'PHONE'",
        "UPDATE transfers.signed_form SET helper_name = 'A'",
        "UPDATE transfers.signer SET name = 'A'",
        "UPDATE transfers.signer SET authority = 'GUARDIAN'",
        "DELETE FROM transfers.signer",
        "UPDATE transfers.signer_check SET pack_id = gen_random_uuid()",
        "DELETE FROM transfers.signer_check",
        "UPDATE transfers.paper_print SET number = 2",
        "UPDATE transfers.paper_print SET fingerprint = 'A'",
        "DELETE FROM transfers.paper_print",
        "UPDATE transfers.paper_form SET file_id = gen_random_uuid()",
        "UPDATE transfers.paper_form SET signed_on = '2027-01-01'",
        "UPDATE transfers.paper_form SET signer_name = 'A'",
        "DELETE FROM transfers.paper_form",
        "UPDATE transfers.paper_signer_check SET request_id = gen_random_uuid()",
        "DELETE FROM transfers.paper_signer_check",
        "UPDATE transfers.patient_check SET pack_id = gen_random_uuid()",
        "DELETE FROM transfers.patient_check",
        "UPDATE core.visitor_session SET grant_id = gen_random_uuid()",
        "UPDATE core.visitor_session SET token_hash = ''",
        "DELETE FROM core.practice",
        "UPDATE core.practice_product SET product = 'DOCUMENTS'",
        "DELETE FROM core.practice_product",
        "SELECT reason FROM core.practice_stop",
        "UPDATE core.practice_stop SET reason = 'A'",
        "UPDATE core.practice_stop SET kind = 'SUSPENDED'",
        "UPDATE core.practice_stop SET started_at = now()",
        "UPDATE core.practice_stop SET started_by = gen_random_uuid()",
        "DELETE FROM core.practice_stop",
        "ALTER TABLE core.practice DISABLE TRIGGER check_stop",
        "ALTER TABLE core.practice_product DISABLE TRIGGER check_stop",
        "ALTER TABLE core.practice_stop DISABLE TRIGGER check_practice_stop",
        // An address is never given to a second practice.
        "UPDATE core.public_page_address SET address = 'another'",
        "UPDATE core.public_page_address SET practice_id = gen_random_uuid()",
        "UPDATE core.public_page_address SET page_id = gen_random_uuid()",
        "UPDATE core.public_page_address SET added_by = gen_random_uuid()",
        "INSERT INTO core.public_page_address (address, page_id, added_at)"
            + " VALUES ('another', gen_random_uuid(), now())"
            + " ON CONFLICT (address) DO UPDATE SET page_id = excluded.page_id",
        "DELETE FROM core.public_page_address",
        "TRUNCATE core.public_page_address",
        "ALTER TABLE core.public_page_address DISABLE TRIGGER check_public_page_address",
        "UPDATE core.public_page SET id = gen_random_uuid()",
        "UPDATE core.public_page SET practice_id = gen_random_uuid()",
        "DELETE FROM core.public_page",
        "UPDATE core.page_visit SET page_id = gen_random_uuid()",
        "UPDATE core.page_visit SET started_at = now()",
        "UPDATE core.session SET passkey_id = gen_random_uuid()",
        "UPDATE core.passkey SET public_key = 'a'",
        "UPDATE core.passkey SET person_id = gen_random_uuid()",
        "UPDATE core.set_up_link SET passkeys = false",
        "UPDATE core.session SET practice_id = NULL",
        "UPDATE transfers.directory_entry SET name = 'A'",
        "UPDATE transfers.directory_entry SET phone = '0255501234'",
        "DELETE FROM transfers.directory_entry",
        "UPDATE transfers.directory_addition SET added_by = gen_random_uuid()",
        "DELETE FROM transfers.directory_addition",
        "UPDATE transfers.directory_address SET mark = gen_random_uuid()",
        "UPDATE transfers.address_change SET new_address = 'a@b.example'",
        "UPDATE transfers.address_change SET old_mark = gen_random_uuid()",
        "UPDATE transfers.address_change SET proposed_by = gen_random_uuid()",
        "UPDATE transfers.address_change SET decide_by = now()",
        "DELETE FROM transfers.address_change",
        "SELECT * FROM transfers.past_hold",
        "SELECT transfers.practice_of_pending_change(gen_random_uuid())",
        "INSERT INTO transfers.stopped_mailbox VALUES ('a@b.example', 'RETURNED')",
        "DELETE FROM transfers.stopped_mailbox",
        "SELECT * FROM transfers.renewed_mark",
        "UPDATE transfers.request_sending SET mark = gen_random_uuid()",
        "DELETE FROM transfers.request_sending",
        "UPDATE transfers.request_reminder SET made_at = now()",
        "UPDATE transfers.request_reminder SET made_on = '2027-01-04'",
        "UPDATE transfers.request_reminder SET was_opened = true",
        "UPDATE transfers.request_reminder SET number = 2",
        "UPDATE transfers.request_reminder SET asked_on = '2027-01-04'",
        "UPDATE transfers.request_reminder SET grant_id = gen_random_uuid()",
        "DELETE FROM transfers.request_reminder",
        "ALTER TABLE transfers.request_reminder DISABLE TRIGGER keep_never_left",
        "UPDATE transfers.directory_call SET about_mark = gen_random_uuid()",
        "DELETE FROM transfers.directory_address",
        "UPDATE transfers.directory_call SET address = 'a@b.example'",
        "UPDATE transfers.directory_call SET called_by = gen_random_uuid()",
        "UPDATE transfers.directory_call SET needs_second = false",
        "DELETE FROM transfers.directory_call",
        "UPDATE transfers.signing_pack SET form_id = gen_random_uuid()",
        "UPDATE transfers.signing_pack SET prepared_by = gen_random_uuid()",
        "DELETE FROM transfers.signing_pack",
        "UPDATE transfers.request SET reference = '222-222'",
        "UPDATE transfers.request SET pack_id = gen_random_uuid()",
        "ALTER TABLE transfers.directory_entry DISABLE TRIGGER check_entry_decision",
        "ALTER TABLE transfers.request DISABLE TRIGGER check_moved_request",
        "UPDATE transfers.signed_recipient SET entry_id = gen_random_uuid()",
        "UPDATE transfers.request SET created_at = now()",
        // What the deletion trusts.
        "UPDATE transfers.request SET closed_at = now()",
        "UPDATE transfers.request SET only_waited = true",
        "UPDATE core.email SET about_id = gen_random_uuid()",
        "SELECT * FROM transfers.find_due_deletions(now())",
        "ALTER TABLE transfers.directory_address DISABLE TRIGGER check_address_call",
        "ALTER TABLE transfers.directory_address DISABLE TRIGGER check_address_problem",
        "ALTER TABLE transfers.address_change DISABLE TRIGGER check_address_change",
        "ALTER TABLE transfers.directory_call DISABLE TRIGGER keep_ended_call",
        "ALTER TABLE transfers.request DISABLE TRIGGER note_status",
        "SET ROLE filesacross_disposal",
        "DELETE FROM transfers.request",
        "UPDATE transfers.request_opening SET opened_at = now()",
        "UPDATE transfers.request_opening SET opened_by = gen_random_uuid()",
        "DELETE FROM transfers.request_opening",
        "UPDATE transfers.request_answer SET reason = NULL",
        "UPDATE transfers.request_answer SET kind = 'NEEDS_HELP'",
        "DELETE FROM transfers.request_answer",
        "UPDATE core.outside_entry SET kind = 'REQUEST_CLOSED'",
        "UPDATE core.outside_entry SET number = 1",
        "UPDATE core.outside_entry SET line_id = NULL",
        "UPDATE core.outside_counter SET line_id = gen_random_uuid()",
        "UPDATE core.outside_counter SET last_number = 0",
        "SELECT last_number FROM core.outside_counter",
        "ALTER TABLE core.outside_entry DISABLE TRIGGER number_outside_entry",
        "INSERT INTO core.outside_counter VALUES (true, gen_random_uuid(), 1)",
        "DELETE FROM core.outside_counter",
        "UPDATE transfers.request_note SET text = 'A'",
        "UPDATE transfers.request_note SET author = gen_random_uuid()",
        "ALTER TABLE transfers.request_note DISABLE TRIGGER check_note",
        "UPDATE transfers.request_note_deletion SET deleted_by = gen_random_uuid()",
        "DELETE FROM transfers.request_note_deletion",
        "ALTER TABLE transfers.request_note_deletion DISABLE TRIGGER check_note_deletion",
        "UPDATE transfers.call_again SET about = 'PATIENT'",
        "UPDATE transfers.call_again SET request_id = gen_random_uuid()",
        "DELETE FROM transfers.call_again",
        "UPDATE transfers.patient_call SET about = 'SENT'",
        "UPDATE transfers.patient_call SET made_at = now()",
        "UPDATE transfers.patient_call SET request_id = gen_random_uuid()",
        "DELETE FROM transfers.patient_call",
        "ALTER TABLE transfers.patient_call DISABLE TRIGGER check_patient_call",
        "UPDATE transfers.files_asked SET message = 'A'",
        "UPDATE transfers.files_asked SET after_round = 9",
        "DELETE FROM transfers.files_asked",
        "UPDATE transfers.files_asked SET kind = 'MORE'",
        "UPDATE transfers.files_blocked SET blocked_by = gen_random_uuid()",
        "UPDATE transfers.files_blocked SET after_round = 9",
        "DELETE FROM transfers.files_blocked",
        "UPDATE transfers.blocked_file SET answer = 'THEIRS'",
        "UPDATE transfers.blocked_file SET file_id = gen_random_uuid()",
        "DELETE FROM transfers.blocked_file",
        "ALTER TABLE core.incoming_file DISABLE TRIGGER USER",
        "ALTER TABLE transfers.request DISABLE TRIGGER check_status",
        "SET ROLE filesacross_lookup"
      })
  void theApplicationCannotMakeASuperAdminOrTheirLinkOrChangeAPractice(String statement) {
    helper.newLink();
    assertRefused(statement);
  }

  private static final String TABLE_RIGHTS =
      """
      SELECT nspname || '.' || table_name || ' '
        || string_agg(privilege_type, ' ' ORDER BY privilege_type)
      FROM information_schema.role_table_grants JOIN pg_namespace ON nspname = table_schema
      WHERE grantee IN ('filesacross_app', 'PUBLIC') AND \
      """
          + PracticeTables.OUR_SCHEMAS
          + " GROUP BY nspname, table_name ORDER BY 1";

  private static final String CHANGED_COLUMNS =
      """
      SELECT nspname || '.' || table_name || ' ' || string_agg(column_name, ' ' ORDER BY column_name)
      FROM information_schema.column_privileges JOIN pg_namespace ON nspname = table_schema
      WHERE grantee IN ('filesacross_app', 'PUBLIC') AND privilege_type = 'UPDATE' AND \
      """
          + PracticeTables.OUR_SCHEMAS
          + " GROUP BY nspname, table_name ORDER BY 1";

  private static final String ADDED_COLUMNS =
      """
      SELECT nspname || '.' || table_name || ' ' || string_agg(column_name, ' ' ORDER BY column_name)
      FROM information_schema.column_privileges c JOIN pg_namespace ON nspname = table_schema
      WHERE grantee IN ('filesacross_app', 'PUBLIC') AND privilege_type = 'INSERT'
        AND NOT EXISTS (SELECT FROM information_schema.role_table_grants t
          WHERE (t.table_schema, t.table_name, t.grantee, t.privilege_type)
            = (c.table_schema, c.table_name, c.grantee, c.privilege_type)) AND \
      """
          + PracticeTables.OUR_SCHEMAS
          + " GROUP BY nspname, table_name ORDER BY 1";

  /** Without a practice, the only role that it can give is refused by the table. */
  @Test
  void theApplicationMakesNoPersonOutsideAPractice() {
    assertThatThrownBy(() ->
            run(
                transactions,
                "INSERT INTO core.person (id, email, created_at)"
                    + " VALUES (gen_random_uuid(), 'a@b.example', now())"))
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23514"));
  }

  /** A role that somebody forgets to name is never the higher one. */
  @Test
  void aForgottenRoleGivesNoRights() {
    var practice = practices.add().one().id();
    assertThat(
            helper.asAdministrator(
                """
                INSERT INTO core.person (id, email, created_at, practice_id)
                VALUES (gen_random_uuid(), 'a@b.example', now(), '%s') RETURNING role\
                """
                    .formatted(practice)))
        .containsExactly("STAFF");
    assertThatThrownBy(() ->
            helper.asAdministrator(
                """
                INSERT INTO core.invitation (id, practice_id, form_id, name, email, sent_at,
                  expires_at)
                VALUES (gen_random_uuid(), '%s', gen_random_uuid(), 'A', 'c@b.example', now(),
                  now() + interval '1 day')\
                """
                    .formatted(practice)))
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23502"));
  }

  /** The application may change a role since Story 1.9, but never to or from this one. */
  @Test
  void theApplicationMakesNobodyTheSuperAdmin() {
    helper.account();
    var practice = PracticeScope.of(practices.add().one().id());
    assertThatTheTableRefuses(practice, "UPDATE core.person SET role = 'SUPER_ADMIN'");
    assertThatTheTableRefuses(PracticeScope.PLATFORM, "UPDATE core.person SET role = 'STAFF'");
    assertThatTheTableRefuses(PracticeScope.PLATFORM, "UPDATE core.person SET removed_at = now()");
    // Nothing to sign in with may stay.
    helper.asAdministrator(
        "UPDATE core.person SET password_hash = '$argon2id$invented', authenticator_secret = 'a',"
            + " authenticator_last_step = 1, set_up_at = now() WHERE role = 'STAFF'");
    assertThatTheTableRefuses(practice, "UPDATE core.person SET removed_at = now()");
  }

  private void assertThatTheTableRefuses(PracticeScope scope, String statement) {
    assertThatThrownBy(() ->
            transactions.run(
                scope,
                connection -> {
                  try (var command = connection.createStatement()) {
                    return command.execute(statement);
                  }
                }))
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23514"));
  }

  @Test
  void theApplicationHasExactlyTheseRights() {
    assertThat(helper.asAdministrator(TABLE_RIGHTS))
        .containsExactly(
            "core.access_code DELETE INSERT SELECT",
            "core.access_grant DELETE INSERT SELECT",
            "core.email DELETE INSERT SELECT",
            "core.email_wording INSERT SELECT",
            "core.history INSERT SELECT",
            "core.incoming_file DELETE INSERT SELECT",
            "core.incoming_part DELETE INSERT SELECT",
            "core.invitation INSERT SELECT",
            "core.invitation_answer INSERT SELECT",
            "core.job INSERT SELECT",
            "core.link_try DELETE INSERT SELECT",
            "core.link_visit DELETE INSERT SELECT",
            "core.network_try DELETE INSERT SELECT",
            "core.outside_entry DELETE INSERT SELECT",
            "core.page_code DELETE INSERT SELECT",
            "core.page_confirmation DELETE INSERT SELECT",
            "core.page_search_count DELETE INSERT SELECT",
            "core.page_try DELETE INSERT SELECT",
            "core.page_visit DELETE INSERT SELECT",
            "core.passkey DELETE INSERT SELECT",
            "core.passkey_challenge DELETE INSERT SELECT",
            "core.person SELECT",
            "core.practice INSERT SELECT",
            "core.practice_check INSERT SELECT",
            "core.practice_help DELETE INSERT SELECT",
            "core.practice_identity INSERT SELECT",
            "core.practice_product INSERT SELECT",
            "core.practice_setting DELETE INSERT SELECT",
            "core.practice_setting_for_open_work DELETE INSERT SELECT",
            "core.practice_stop INSERT",
            "core.public_page INSERT SELECT",
            "core.public_page_address INSERT SELECT",
            "core.recovery_code DELETE INSERT SELECT",
            "core.reference_try DELETE INSERT SELECT",
            "core.refused_file DELETE INSERT SELECT",
            "core.remembered_browser DELETE INSERT SELECT",
            "core.remembered_computer DELETE INSERT SELECT",
            "core.reply_inbox DELETE INSERT SELECT",
            "core.reset_call INSERT SELECT",
            "core.session DELETE INSERT SELECT",
            "core.set_up_link DELETE SELECT",
            "core.setting DELETE INSERT SELECT",
            "core.setting_for_open_work DELETE INSERT SELECT",
            "core.sign_in_try DELETE INSERT SELECT UPDATE",
            "core.stored_file DELETE INSERT SELECT",
            "core.upload_start DELETE INSERT SELECT",
            "core.visitor_session DELETE INSERT SELECT",
            "transfers.address_change INSERT SELECT",
            "transfers.blocked_file INSERT SELECT",
            "transfers.call_again INSERT SELECT",
            "transfers.delivery DELETE INSERT SELECT",
            "transfers.directory_addition INSERT SELECT",
            "transfers.directory_address INSERT SELECT",
            "transfers.directory_call INSERT SELECT",
            "transfers.directory_entry INSERT SELECT",
            "transfers.file_confirmation INSERT SELECT",
            "transfers.files_asked INSERT SELECT",
            "transfers.files_blocked INSERT SELECT",
            "transfers.form_email INSERT SELECT",
            "transfers.form_spam_report INSERT SELECT",
            "transfers.paper_form INSERT SELECT",
            "transfers.paper_print INSERT SELECT",
            "transfers.paper_signer_check INSERT SELECT",
            "transfers.patient_call INSERT SELECT",
            "transfers.patient_check INSERT SELECT",
            "transfers.receipt INSERT SELECT",
            "transfers.request INSERT SELECT",
            "transfers.request_answer INSERT SELECT",
            "transfers.request_note DELETE INSERT SELECT",
            "transfers.request_note_deletion INSERT SELECT",
            "transfers.request_opening INSERT SELECT",
            "transfers.request_reminder INSERT SELECT",
            "transfers.request_sending INSERT SELECT",
            "transfers.signed_form INSERT SELECT",
            "transfers.signed_recipient INSERT SELECT",
            "transfers.signer INSERT SELECT",
            "transfers.signer_check INSERT SELECT",
            "transfers.signing_pack INSERT SELECT",
            "transfers.stopped_mailbox SELECT",
            "transfers.typed_recipient INSERT SELECT");
    // Where the whole table has no such right.
    assertThat(helper.asAdministrator(ADDED_COLUMNS))
        .containsExactly(
            "core.person created_at email id name",
            "core.set_up_link expires_at id invitation_id made_at person_id token_hash");
    assertThat(helper.asAdministrator(CHANGED_COLUMNS))
        .containsExactly(
            "core.access_code ended_at expires_at tries",
            "core.access_grant adding_from adding_until codes_sent confirmed_at end_reason ended_at expires_at locked_at"
                + " opened_at times_extended tries unlocked_at wrong_answers",
            "core.email body closed_link due_at message_id recipient refused_tries reply_to report"
                + " sender_name state subject tries try_failed",
            // The number is given at the release, and the first download by whoever downloads. A
            // trigger keeps both from being changed afterwards.
            "core.incoming_file asked_at cancelled_at check_tries checking_since compared delete_at etag finished_at"
                + " first_downloaded_at locked_at move_next_try moved_at next_check next_try number original_gone_at passed_at removing_since scan_asked_at"
                + " scan_tries signed_parts state taken_until upload_id virus_found_at",
            "core.invitation email expires_at invited_by sent_at state times_sent",
            "core.job done_at due_at",
            "core.link_visit ends_at",
            "core.page_code ended_at ends_at",
            "core.page_confirmation signed_fingerprint used_at",
            "core.page_search_count searches started_at",
            "core.page_visit ends_at token_hash",
            "core.passkey counter first_used_at last_used_at",
            "core.passkey_challenge address_hash challenge expires_at passkey_id purpose",
            "core.person authenticator_last_step authenticator_secret mode mode_version palette palette_version"
                + " passkeys_only password_hash removed_at reset_at reset_links role set_up_at",
            "core.practice colour details_version identity_version name palette phone software state status time_zone",
            "core.practice_check admin_email admin_name checked_at checked_by listing"
                + " practice_admin_id register_name times_recorded",
            "core.practice_help ends_at looked_at",
            "core.practice_product switched_on",
            "core.practice_setting value",
            "core.practice_stop ended_at ended_by reminded_at",
            "core.public_page is_on switched_at version",
            "core.recovery_code saved_at used_at",
            "core.reference_try done_at due_at",
            "core.refused_file left_out_at name noted refused_at replaced_by",
            "core.remembered_browser ends_at",
            "core.remembered_computer ends_at token_hash",
            "core.reply_inbox codes_sent confirmed_at state",
            "core.reset_call called_at called_by expires_at phone used_at",
            "core.session expires_at new_authenticator_secret",
            "core.set_up_link authenticator_secret browser_hash expires_at used_at",
            "core.setting value",
            "core.sign_in_try key_hash last_at locked_until scope started_at wrong",
            "core.stored_file changed_at delete_at locked_until looked_at state",
            "core.visitor_session ends_at",
            "transfers.address_change ended_at new_mark platform_at platform_by reminded_at"
                + " restored_mark reversed_at reversed_by second_at second_by second_by_platform state",
            "transfers.blocked_file deleted_at",
            "transfers.call_again reasons until",
            "transfers.delivery answered_at came_mark copy_next_at copy_run copy_tries copy_until copying_since"
                + " delay_told_at first_warned_for given_up kind last_warned_at last_warned_for left_out press presses question_told_at refused_whys"
                + " released_at returned_at returned_why sender_name sent_at state trying trying_since",
            "transfers.directory_address address confirmed_on problem",
            "transfers.directory_call decided_by decided_by_platform ended_at state",
            "transfers.directory_entry is_rejected needs_approval same_as",
            "transfers.files_blocked told",
            "transfers.form_email is_outdated problem problem_at",
            "transfers.paper_signer_check checked_at checked_by seen version",
            "transfers.patient_call told_at told_by",
            "transfers.patient_check checked_at checked_by kind known_before state version",
            "transfers.request address_noted closed_choice closed_note closed_reason delete_at entry_id"
                + " is_urgent link_end_set_at link_warned_at link_warned_for named_as not_sent"
                + " pause_reason paused_until remind_from remind_on"
                + " reminders_ran_out_at send_by sending_at sending_by"
                + " sending_next sending_to sending_tries sending_version"
                + " sent_mark sent_to sent_urgent sign_by status status_since warned_at",
            "transfers.request_reminder never_left_at",
            "transfers.signer_check checked_at checked_by seen version",
            "transfers.signing_pack appointment_date correction date_of_birth frozen_at patient_email patient_name"
                + " patient_phone previous_name signed_at someone_else_signs version");
  }

  /** What counts for every practice is written only by a transaction of the platform. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "INSERT INTO core.setting VALUES ('session.length', 2)",
        "INSERT INTO core.setting VALUES ('sign-in.lock', 6)"
            + " ON CONFLICT (key) DO UPDATE SET value = excluded.value",
        "INSERT INTO core.setting_for_open_work VALUES ('request.sign-within', 6, now())",
        "INSERT INTO core.email_wording VALUES ('INVITATION', 2, 'A', 'A', gen_random_uuid(), now())"
      })
  void noPracticeWritesForThePlatform(String statement) {
    var practice = practices.add().one();
    runIn(PracticeScope.PLATFORM, "INSERT INTO core.setting VALUES ('sign-in.lock', 5)");
    runIn(
        PracticeScope.PLATFORM,
        "INSERT INTO core.setting_for_open_work VALUES ('request.send-within', 6, now())");
    var before = platform();
    for (var scope : List.of(PracticeScope.of(practice.id()), PracticeScope.NONE)) {
      assertThatThrownBy(() -> runIn(scope, statement))
          .cause()
          .isInstanceOfSatisfying(
              SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("42501"));
      // These find nothing that they may change.
      runIn(scope, "UPDATE core.setting SET value = 60");
      runIn(scope, "DELETE FROM core.setting");
      runIn(scope, "DELETE FROM core.setting_for_open_work");
    }
    assertThat(platform()).isEqualTo(before);
  }

  private List<String> platform() {
    return helper.asAdministrator(
        """
        SELECT s::text FROM core.setting s UNION ALL SELECT w::text FROM core.setting_for_open_work w
        UNION ALL SELECT e::text FROM core.email_wording e\
        """);
  }

  @Test
  void aPracticeWritesOnlyItsOwnSettings() {
    var both = practices.add();
    runIn(
        PracticeScope.of(both.other().id()),
        "UPDATE core.practice_setting SET value = 20 WHERE key = 'signing-code.length'");
    var own = PracticeScope.of(both.one().id());
    runIn(own, "UPDATE core.practice_setting SET value = 5");
    runIn(own, "DELETE FROM core.practice_setting");
    runIn(own, "INSERT INTO core.practice_setting (key, value) VALUES ('upload-link.length', 14)");
    for (var scope : List.of(own, PracticeScope.PLATFORM, PracticeScope.NONE)) {
      assertThatThrownBy(() ->
              runIn(
                  scope,
                  "INSERT INTO core.practice_setting VALUES ('%s', 'upload-link.length', 14)"
                      .formatted(both.other().id())))
          .cause()
          .isInstanceOfSatisfying(
              SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("42501"));
    }
    assertThat(helper.asAdministrator("SELECT key || value FROM core.practice_setting"))
        .containsExactlyInAnyOrder("signing-code.length20", "upload-link.length14");
  }

  private void runIn(PracticeScope scope, String statement) {
    transactions.run(
        scope,
        connection -> {
          try (var command = connection.createStatement()) {
            return command.execute(statement);
          }
        });
  }

  /** No setting shortens a link that was sent, and it gets longer only when that is counted. */
  @ParameterizedTest
  @ValueSource(strings = {"-", "+"})
  void theEndOfAnUploadLinkNeverMoves(String direction) {
    var scope = PracticeScope.of(practices.add().one().id());
    var change =
        "UPDATE core.access_grant SET expires_at = expires_at %s interval '1 second'"
            + " WHERE purpose = 'UPLOAD'";
    assertThatThrownBy(() -> runIn(scope, change.formatted(direction)))
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error ->
                assertThat(error.getServerErrorMessage().getConstraint())
                    .isEqualTo("end_never_later"));
  }

  /** G-16: what gives access can end sooner, and never later. */
  @ParameterizedTest
  @CsvSource({
    "core.session, expires_at",
    "core.remembered_computer, ends_at",
    "core.remembered_browser, ends_at",
    "core.set_up_link, expires_at",
    "core.access_code, expires_at",
    "core.access_grant, expires_at",
    "core.invitation, expires_at",
    "core.reset_call, expires_at"
  })
  void anEndNeverMovesLater(String table, String end) {
    var scope = PracticeScope.of(practices.add().one().id());
    // The end of an Upload Link never moves at all.
    var which = table.equals("core.access_grant") ? "purpose <> 'UPLOAD'" : "true";
    var change = "UPDATE %s SET %s = %s %s interval '1 second' WHERE " + which;
    runIn(scope, change.formatted(table, end, end, "-"));
    assertThatThrownBy(() -> runIn(scope, change.formatted(table, end, end, "+")))
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error ->
                assertThat(error.getServerErrorMessage().getConstraint())
                    .isEqualTo("end_never_later"));
  }

  /** For another try, the same row holds the next question. Then it has its own time. */
  @Test
  void aQuestionForAPasskeyNeverWorksLonger() {
    helper.asAdministrator(
        """
        INSERT INTO core.passkey_challenge (holder_hash, purpose, challenge, address_hash, expires_at)
        VALUES (sha256('a'), 'SIGN_IN', sha256('b'), sha256('c'), now() + interval '1 minute')\
        """);
    var later = "UPDATE core.passkey_challenge SET expires_at = expires_at + interval '1 minute'";
    assertThatThrownBy(() -> runIn(PracticeScope.PLATFORM, later))
        .cause()
        .hasMessageContaining("never gets longer");
    runIn(PracticeScope.PLATFORM, later + ", challenge = sha256('d')");
  }

  /** An invitation that is sent again, and a call before another reset. */
  @Test
  void whatIsUsedAgainHasItsOwnTime() {
    var scope = PracticeScope.of(practices.add().one().id());
    runIn(
        scope,
        "UPDATE core.invitation SET times_sent = times_sent + 1,"
            + " expires_at = expires_at + interval '1 day'");
    runIn(
        scope,
        "UPDATE core.reset_call SET called_at = called_at + interval '1 minute',"
            + " expires_at = expires_at + interval '1 minute'");
  }

  /** A new link of the practice, which works for 60 days. */
  private void addUploadLink(Practice practice) {
    helper.asAdministrator(
        """
        INSERT INTO core.access_grant (id, purpose, subject_id, token_hash, made_by, made_at, expires_at,
          key_version, practice_id, basis)
        SELECT gen_random_uuid(), 'UPLOAD', gen_random_uuid(), sha256('invented'), made_by, made_at,
          made_at + interval '60 days', 1, practice_id, gen_random_uuid()
        FROM core.access_grant WHERE practice_id = '%s' LIMIT 1\
        """
            .formatted(practice.id()));
  }

  private static final String MOVE_END =
      "UPDATE core.access_grant SET %s WHERE purpose = 'UPLOAD' AND expires_at > made_at + interval '59 days'";

  private void assertEndRefused(Practice practice, String change) {
    assertThatThrownBy(() -> runIn(PracticeScope.of(practice.id()), MOVE_END.formatted(change)))
        .as(change)
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error ->
                assertThat(error.getServerErrorMessage().getConstraint())
                    .isEqualTo("end_never_later"));
  }

  /** Only when it is counted once, and never after 180 days and one hour or before 7 days. */
  @Test
  void theEndOfAnUploadLinkStays() {
    var practice = practices.add().one();
    addUploadLink(practice);
    for (var change :
        List.of(
            "expires_at = expires_at + interval '1 second'",
            "expires_at = expires_at - interval '1 second'",
            // The count is no change by itself.
            "times_extended = times_extended + 1",
            "times_extended = 7",
            "expires_at = expires_at - interval '1 day', times_extended = times_extended + 2",
            "expires_at = expires_at - interval '1 day', times_extended = times_extended + 1,"
                + " ended_at = made_at, end_reason = 'NOT_POSSIBLE'",
            "expires_at = made_at + interval '166 hours 59 minutes 59 seconds',"
                + " times_extended = times_extended + 1",
            "expires_at = made_at, times_extended = times_extended + 1",
            "expires_at = expires_at + interval '1 day', times_extended = times_extended + 2",
            "expires_at = expires_at + interval '1 day', times_extended = times_extended + 1,"
                + " ended_at = made_at, end_reason = 'NOT_POSSIBLE'",
            "expires_at = made_at + interval '4321 hours 1 second',"
                + " times_extended = times_extended + 1")) {
      assertEndRefused(practice, change);
    }
    runIn(
        PracticeScope.of(practice.id()),
        MOVE_END.formatted(
            "expires_at = made_at + interval '4321 hours', times_extended = times_extended + 1"));
    assertThat(
            helper.asAdministrator(
                """
                SELECT times_extended || ' ' || (expires_at - made_at) FROM core.access_grant
                WHERE token_hash = sha256('invented')\
                """))
        .containsExactly("1 180 days 01:00:00");
    runIn(
        PracticeScope.of(practice.id()),
        MOVE_END.formatted(
            "expires_at = made_at + interval '167 hours', times_extended = times_extended + 1"));
    assertThat(
            helper.asAdministrator(
                """
                SELECT times_extended || ' ' || (expires_at - made_at) FROM core.access_grant
                WHERE token_hash = sha256('invented')\
                """))
        .containsExactly("2 6 days 23:00:00");
  }

  /** What a practice was warned about is its own, and so is who gave a link more time. */
  @Test
  void whoeverHelpsAPracticeWritesNothingAboutTheTimeOfALink() {
    var practice = practices.add().one();
    runIn(
        PracticeScope.helping(practice.id()),
        "UPDATE transfers.request SET link_warned_at = now(), link_warned_for = now(),"
            + " link_end_set_at = now()");
    assertThat(
            helper.asAdministrator(
                """
                SELECT count(*)::text FROM transfers.request
                WHERE num_nonnulls(link_warned_at, link_warned_for, link_end_set_at) > 0\
                """))
        .containsExactly("0");
  }

  @Test
  void anUploadLinkThatEndedNeverGetsLonger() {
    var practice = practices.add().one();
    addUploadLink(practice);
    helper.asAdministrator(
        """
        UPDATE core.access_grant SET ended_at = made_at, end_reason = 'NOT_POSSIBLE'
        WHERE token_hash = sha256('invented')\
        """);
    assertEndRefused(
        practice,
        "expires_at = expires_at + interval '1 day', times_extended = times_extended + 1");
    assertEndRefused(
        practice,
        "expires_at = expires_at - interval '1 day', times_extended = times_extended + 1");
  }

  /** The Super Admin who helps a practice finds no link of a Request there. */
  @Test
  void whoeverHelpsAPracticeExtendsNoUploadLink() {
    var practice = practices.add().one();
    addUploadLink(practice);
    runIn(
        PracticeScope.helping(practice.id()),
        MOVE_END.formatted(
            "expires_at = expires_at + interval '1 day', times_extended = times_extended + 1"));
    assertThat(
            helper.asAdministrator(
                "SELECT times_extended FROM core.access_grant WHERE token_hash = sha256('invented')"))
        .containsExactly("0");
  }

  /** Story 4.13: for some days, and only once. */
  @Test
  void theTimeToAddMissingFilesIsSetOnce() {
    var practice = practices.add().one();
    addUploadLink(practice);
    var from = "adding_from = made_at + interval '1 day', adding_until = made_at + interval ";
    for (var refused :
        List.of(
            "adding_from = made_at",
            "adding_until = made_at + interval '1 day'",
            "adding_from = made_at - interval '1 second', adding_until = made_at + interval '1 day'",
            from + "'1 day'",
            from + "'17 days 1 second'")) {
      assertAddingRefused(practice, refused, "access_grant_adding_check");
    }
    runIn(PracticeScope.of(practice.id()), MOVE_END.formatted(from + "'17 days'"));
    // Neither longer nor shorter, and nobody takes it away, so that it can't be set again.
    for (var refused :
        List.of(
            from + "'17 days 1 second'",
            from + "'2 days'",
            "adding_from = NULL, adding_until = NULL")) {
      assertAddingRefused(practice, refused, "access_grant_adding_once");
    }
    // What changes nothing isn't a change.
    runIn(PracticeScope.of(practice.id()), MOVE_END.formatted(from + "'17 days'"));
  }

  @Test
  void nothingIsAddedWithALinkThatEnded() {
    var practice = practices.add().one();
    addUploadLink(practice);
    var adding = "adding_from = made_at, adding_until = made_at + interval '7 days'";
    assertAddingRefused(
        practice,
        adding + ", ended_at = made_at, end_reason = 'NOT_POSSIBLE'",
        "access_grant_adding_once");
    runIn(
        PracticeScope.of(practice.id()),
        MOVE_END.formatted("ended_at = made_at, end_reason = 'NOT_POSSIBLE'"));
    assertAddingRefused(practice, adding, "access_grant_adding_once");
  }

  @Test
  void onlyAnUploadLinkIsForMissingFiles() {
    var scope = PracticeScope.of(practices.add().one().id());
    assertThatThrownBy(() ->
            runIn(
                scope,
                "UPDATE core.access_grant SET adding_from = made_at,"
                    + " adding_until = made_at + interval '1 day' WHERE purpose <> 'UPLOAD'"))
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error ->
                assertThat(error.getServerErrorMessage().getConstraint())
                    .isEqualTo("access_grant_adding_check"));
  }

  /** The Super Admin who helps a practice opens no time to add anything there. */
  @Test
  void whoeverHelpsAPracticeOpensNoTimeToAdd() {
    var practice = practices.add().one();
    addUploadLink(practice);
    runIn(
        PracticeScope.helping(practice.id()),
        MOVE_END.formatted("adding_from = made_at, adding_until = made_at + interval '7 days'"));
    assertThat(
            helper.asAdministrator(
                "SELECT count(adding_from) FROM core.access_grant"
                    + " WHERE token_hash = sha256('invented')"))
        .containsExactly("0");
  }

  /** It isn't for whoever asks: three searches use it, which run with the rights of its owner. */
  @Test
  void theApplicationDoesNotAskWhichLinksAreForMissingFiles() {
    assertThatThrownBy(() ->
            runIn(
                PracticeScope.PLATFORM,
                "UPDATE core.access_grant SET token_hash = token_hash"
                    + " WHERE transfers.is_for_missing_files(subject_id)"))
        .cause()
        .hasMessageContaining("permission denied");
    assertThat(
            helper.asAdministrator(
                "SELECT r.rolname FROM pg_roles r WHERE NOT r.rolsuper AND r.rolname LIKE 'filesacross%'"
                    + " AND has_function_privilege(r.oid,"
                    + " 'transfers.is_for_missing_files(uuid)', 'EXECUTE')"))
        .containsExactly("filesacross_lookup");
  }

  private void assertAddingRefused(Practice practice, String change, String constraint) {
    assertThatThrownBy(() -> runIn(PracticeScope.of(practice.id()), MOVE_END.formatted(change)))
        .as(change)
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error ->
                assertThat(error.getServerErrorMessage().getConstraint())
                    .as(change)
                    .isEqualTo(constraint));
  }

  /** What is counted for an Upload Link opens nothing for the others. */
  @Test
  void noOtherEndMovesBecauseItIsCounted() {
    var scope = PracticeScope.of(practices.add().one().id());
    for (var change : List.of("expires_at = expires_at + interval '1 second', ", "")) {
      assertThatThrownBy(() ->
              runIn(
                  scope,
                  "UPDATE core.access_grant SET "
                      + change
                      + "times_extended = times_extended + 1 WHERE purpose <> 'UPLOAD'"))
          .cause()
          .isInstanceOf(PSQLException.class)
          .hasMessageContaining("never gets longer");
    }
  }

  @Test
  void aRightInAnySchemaIsFound() throws SQLException {
    try (var connection = helper.administratorDatabase().getConnection();
        var statement = connection.createStatement()) {
      connection.setAutoCommit(false);
      statement.execute(
          "CREATE SCHEMA other; CREATE TABLE other.more (id int);"
              + " GRANT SELECT, UPDATE ON other.more TO filesacross_app");
      assertThat(PracticeTables.rows(connection, TABLE_RIGHTS))
          .contains("other.more SELECT UPDATE");
      assertThat(PracticeTables.rows(connection, CHANGED_COLUMNS)).contains("other.more id");
      connection.rollback();
    }
  }

  /** Q-7: also with the strongest role, the tables refuse what makes no sense. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'Capital@b.example', 'SUPER_ADMIN', now())",
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'OWNER', now())",
        "INSERT INTO core.person (id, email, role, created_at, set_up_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'SUPER_ADMIN', now(), now())",
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'SUPER_ADMIN', now()),"
            + " (gen_random_uuid(), 'c@b.example', 'SUPER_ADMIN', now())",
        "INSERT INTO core.history VALUES"
            + " (gen_random_uuid(), 'SIGNED_IN', now(), 'PERSON', NULL, NULL, '{}')",
        "INSERT INTO core.history VALUES"
            + " (gen_random_uuid(), 'robin@b.example', now(), 'VISITOR', NULL, NULL, '{}')",
        "INSERT INTO core.recovery_code (person_id, code_hash, set_id, made_at)"
            + " VALUES (gen_random_uuid(), 'plain', gen_random_uuid(), now())",
        "INSERT INTO core.recovery_code (person_id, code_hash, set_id, made_at, used_at)"
            + " VALUES (gen_random_uuid(), sha256('a'), gen_random_uuid(), now(), now())",
        "INSERT INTO core.remembered_computer"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), sha256('a'), now(), now())",
        "INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at, step)"
            + " VALUES (gen_random_uuid(), sha256('a'), gen_random_uuid(), now(),"
            + " now() + interval '1 hour', 'OTHER')",
        "INSERT INTO core.person (id, email, role, created_at)"
            + " VALUES (gen_random_uuid(), 'a@b.example', 'STAFF', now())",
        "INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)"
            + " VALUES (gen_random_uuid(), 'Invented', 'Invented', '4799999990', gen_random_uuid(), now())",
        "INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)"
            + " VALUES (gen_random_uuid(), ' ', 'A', '47999999901', gen_random_uuid(), now())",
        "INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at, status)"
            + " VALUES (gen_random_uuid(), 'A', 'A', '47999999901', gen_random_uuid(), now(), 'X')",
        "INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at)"
            + " VALUES ('00000000-0000-0000-0000-000000000000', 'A', 'A', '47999999901',"
            + " gen_random_uuid(), now())",
        "INSERT INTO core.practice_product VALUES (gen_random_uuid(), 'TRANSFERS', true)",
        "INSERT INTO core.practice_product VALUES (gen_random_uuid(), 'OTHER', true)",
        "INSERT INTO core.set_up_link (id, token_hash, made_at, expires_at)"
            + " VALUES (gen_random_uuid(), sha256('a'), now(), now() + interval '1 hour')",
        "INSERT INTO core.set_up_link (id, person_id, invitation_id, token_hash, made_at, expires_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), sha256('a'), now(),"
            + " now() + interval '1 hour')",
        "INSERT INTO core.invitation (id, practice_id, form_id, name, email, role, sent_at, expires_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'A', 'Not one', 'STAFF', now(),"
            + " now() + interval '1 day')",
        // Nothing of an email stays when it was sent.
        "INSERT INTO core.email (id, practice_id, template, invitation_id, state, message_id, body,"
            + " valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(), 'INVITATION',"
            + " gen_random_uuid(), 'SENT', 'a', 'b', now(), now())",
        // An email belongs to one thing, and to the right kind.
        "INSERT INTO core.email (id, practice_id, template, access_code_id, state, message_id,"
            + " valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(), 'INVITATION',"
            + " gen_random_uuid(), 'SENT', 'a', now(), now())",
        "INSERT INTO core.email (id, practice_id, template, state, message_id, valid_until, due_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'REPLY_INBOX_CODE', 'SENT', 'a', now(),"
            + " now())",
        // The one to the Super Admin holds no address and no secret.
        "INSERT INTO core.email (id, practice_id, template, practice_identity_id, recipient, subject,"
            + " body, valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'PRACTICE_CHANGED', gen_random_uuid(), 'a@b.example', 'a', 'b', now(), now())",
        // And the others never go without theirs.
        "INSERT INTO core.email (id, practice_id, template, invitation_id, subject, body,"
            + " valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(), 'INVITATION',"
            + " gen_random_uuid(), 'a', 'b', now(), now())",
        // Only the one to the account holder has a link, and it always has one.
        "INSERT INTO core.email (id, practice_id, template, person_id, reader_id, recipient, subject,"
            + " body, closed_link, valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'COLLEAGUE_RESET', gen_random_uuid(), gen_random_uuid(), 'a@b.example', 'a', 'b', 'c',"
            + " now(), now())",
        "INSERT INTO core.email (id, practice_id, template, person_id, reader_id, recipient, subject,"
            + " body, valid_until, due_at) SELECT gen_random_uuid(), gen_random_uuid(),"
            + " 'SIGN_IN_RESET', a, a, 'a@b.example', 'a', 'b', now(), now()"
            + " FROM gen_random_uuid() a",
        // And nobody else reads it.
        "INSERT INTO core.email (id, practice_id, template, person_id, reader_id, recipient, subject,"
            + " body, closed_link, valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'SIGN_IN_RESET', gen_random_uuid(), gen_random_uuid(), 'a@b.example', 'a', 'b', 'c',"
            + " now(), now())",
        // Outside a practice there is only the own account of the Super Admin.
        "INSERT INTO core.email (id, template, person_id, reader_id, recipient, subject, body,"
            + " closed_link, valid_until, due_at) SELECT gen_random_uuid(), 'SIGN_IN_RESET', id, id,"
            + " 'a@b.example', 'a', 'b', 'c', now(), now() FROM core.person",
        "UPDATE core.person SET reset_at = now()",
        // Somebody with a password isn't let in only by passkeys.
        "UPDATE core.person SET passkeys_only = true, set_up_at = now(), password_hash ="
            + " '$argon2id$a', authenticator_secret = 'a'",
        // And a password never comes back.
        "UPDATE core.person SET passkeys_only = true; UPDATE core.person SET passkeys_only = false",
        // Nobody of a practice has a passkey.
        "INSERT INTO core.passkey (id, person_id, practice_id, name, credential_id, public_key, counter,"
            + " can_be_copied, added_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " gen_random_uuid(), 'A', 'a', 'a', 0, false, now())",
        "INSERT INTO core.passkey (id, person_id, name, credential_id, public_key, counter,"
            + " can_be_copied, added_at, first_used_at) SELECT gen_random_uuid(), id, 'A', 'a', 'a', 0,"
            + " false, now(), now() FROM core.person",
        "INSERT INTO core.passkey_challenge (holder_hash, purpose, challenge, expires_at)"
            + " VALUES (sha256('a'), 'SIGN_IN', sha256('a'), now())",
        "UPDATE core.set_up_link SET browser_hash = sha256('a')",
        "UPDATE core.set_up_link SET passkeys = true, authenticator_secret = 'a'",
        "UPDATE core.person SET mode = 'BLUE'",
        "UPDATE core.person SET mode_version = -1",
        "UPDATE core.person SET palette = 'OTHER'",
        "UPDATE core.person SET palette_version = -1",
        "INSERT INTO core.practice (id, name, given_name, abn, form_id, created_at, palette)"
            + " VALUES (gen_random_uuid(), 'A', 'A', '47999999901', gen_random_uuid(), now(), 'OTHER')",
        "INSERT INTO core.reset_call (person_id, practice_id, phone, called_by, called_at,"
            + " expires_at) VALUES (gen_random_uuid(), gen_random_uuid(), 'none', gen_random_uuid(),"
            + " now(), now() + interval '1 hour')",
        // Never checked with something missing.
        "INSERT INTO core.practice_identity (id, practice_id, version, name, abn, phone)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 1, 'A', '47999999901', '0255501234')",
        "INSERT INTO core.practice_check (practice_id, identity_id, kind, checked_by, checked_at,"
            + " listing) VALUES (gen_random_uuid(), gen_random_uuid(), 'LISTING',"
            + " gen_random_uuid(), now(), 'http://listing.example')",
        "INSERT INTO core.practice_check (practice_id, identity_id, kind, checked_by, checked_at,"
            + " listing) VALUES (gen_random_uuid(), gen_random_uuid(), 'LISTING',"
            + " gen_random_uuid(), now(), 'https://a.example@b.example')",
        "INSERT INTO core.practice_check (practice_id, identity_id, kind, checked_by, checked_at,"
            + " register_name) VALUES (gen_random_uuid(), gen_random_uuid(), 'CALL',"
            + " gen_random_uuid(), now(), 'A')",
        "INSERT INTO core.practice_check (practice_id, identity_id, kind, checked_by, checked_at,"
            + " practice_admin_id, admin_name) VALUES (gen_random_uuid(), gen_random_uuid(), 'CALL',"
            + " gen_random_uuid(), now(), gen_random_uuid(), 'A')",
        // A practice always has the name that it was given.
        "INSERT INTO core.practice (id, name, abn, form_id, created_at)"
            + " VALUES (gen_random_uuid(), 'A', '47999999901', gen_random_uuid(), now())",
        "INSERT INTO core.reply_inbox (id, practice_id, address, saved_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'Not one', now())",
        // Never confirmed without the moment when it was.
        "INSERT INTO core.reply_inbox (id, practice_id, address, saved_at, state)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'a@b.example', now(), 'CONFIRMED')",
        // A code is stored as a hash, with the key that made it, and belongs to one thing.
        CODE
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'CONFIRM_REPLY_INBOX',"
            + " gen_random_uuid(), NULL, '012345', 1, now(), now() + interval '1 minute')",
        CODE
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'CONFIRM_REPLY_INBOX',"
            + " gen_random_uuid(), NULL, sha256('a'), NULL, now(), now() + interval '1 minute')",
        CODE
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'CONFIRM_REPLY_INBOX',"
            + " gen_random_uuid(), NULL, NULL, NULL, now(), now() + interval '1 minute')",
        CODE
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'OTHER',"
            + " gen_random_uuid(), NULL, sha256('a'), 1, now(), now() + interval '1 minute')",
        CODE
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'OPEN_LINK',"
            + " gen_random_uuid(), NULL, sha256('a'), 1, now(), now() + interval '1 minute')",
        CODE
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'OPEN_LINK',"
            + " gen_random_uuid(), gen_random_uuid(), sha256('a'), 1, now(),"
            + " now() + interval '1 minute')",
        // Only an Upload Link is locked.
        "INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, made_by,"
            + " made_at, expires_at, locked_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'SIGN_ON_TABLET', gen_random_uuid(), sha256('a'), gen_random_uuid(), now(),"
            + " now() + interval '1 hour', now())",
        // No token of a browser, and no address, is ever stored as it is.
        "INSERT INTO core.link_visit (id, practice_id, grant_id, token_hash, basis, started_at,"
            + " ends_at) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'plain',"
            + " gen_random_uuid(), now(),"
            + " now() + interval '1 hour')",
        "INSERT INTO core.remembered_browser (id, practice_id, grant_id, token_hash, basis,"
            + " made_at, ends_at) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'plain',"
            + " gen_random_uuid(), now(),"
            + " now() + interval '1 hour')",
        "INSERT INTO core.link_try (id, practice_id, grant_id, browser_hash, network_hash, made_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), sha256('a'),"
            + " '192.0.2.1', now())",
        "INSERT INTO core.network_try VALUES (gen_random_uuid(), '192.0.2.1', now())",
        "INSERT INTO core.reference_try VALUES (gen_random_uuid(), 'CODE', 'CCC-CCC',"
            + " sha256('a'), '192.0.2.1', now(), now())",
        "INSERT INTO core.reference_try VALUES (gen_random_uuid(), 'CODE', 'CCC-CCC', 'plain',"
            + " sha256('a'), now(), now())",
        "INSERT INTO core.reference_try VALUES (gen_random_uuid(), 'OTHER', 'CCC-CCC',"
            + " sha256('a'), sha256('a'), now(), now())",
        // Nor of a browser or a network that searches, and nothing else is counted.
        "INSERT INTO core.page_search_count VALUES ('NETWORK', '192.0.2.1', now(), 1)",
        "INSERT INTO core.page_search_count VALUES ('NAME', sha256('a'), now(), 1)",
        "INSERT INTO core.page_search_count VALUES ('BROWSER', sha256('a'), now(), 0)",
        // Nor of whoever confirms an address, and a typed code has none.
        "INSERT INTO core.page_try VALUES (gen_random_uuid(), 'ASK', 'zoe@patient.example',"
            + " sha256('a'), sha256('a'), NULL, sha256('a'), now())",
        "INSERT INTO core.page_try VALUES (gen_random_uuid(), 'ASK', NULL, 'plain', sha256('a'),"
            + " NULL, sha256('a'), now())",
        "INSERT INTO core.page_try VALUES (gen_random_uuid(), 'ASK', NULL, sha256('a'),"
            + " sha256('a'), '2001:db8:1::', sha256('a'), now())",
        "INSERT INTO core.page_try VALUES (gen_random_uuid(), 'CODE', sha256('a'), sha256('a'),"
            + " sha256('a'), NULL, sha256('a'), now())",
        "INSERT INTO core.page_try VALUES (gen_random_uuid(), 'OTHER', NULL, sha256('a'),"
            + " sha256('a'), NULL, sha256('a'), now())",
        // Whatever else somebody typed there, such as a name, is never stored.
        "INSERT INTO core.reference_try VALUES (gen_random_uuid(), 'ASK', 'invented', sha256('a'),"
            + " sha256('a'), now(), now())",
        "INSERT INTO core.job (practice_id, type, due_at) VALUES (gen_random_uuid(), 'OTHER', now())",
        // A visitor may do only what the closed list says, with a secret that isn't readable.
        "INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, made_by,"
            + " made_at, expires_at) VALUES (gen_random_uuid(), gen_random_uuid(), 'OTHER',"
            + " gen_random_uuid(), sha256('a'), gen_random_uuid(), now(), now() + interval '1 hour')",
        "INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, made_by,"
            + " made_at, expires_at) VALUES (gen_random_uuid(), gen_random_uuid(), 'SIGN_ON_TABLET',"
            + " gen_random_uuid(), 'plain', gen_random_uuid(), now(), now() + interval '1 hour')",
        // Nobody gave the right answer without opening it, and nothing ends without a reason.
        "INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, made_by,"
            + " made_at, expires_at, confirmed_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'SIGN_ON_TABLET', gen_random_uuid(), sha256('a'), gen_random_uuid(), now(),"
            + " now() + interval '1 hour', now())",
        "INSERT INTO core.access_grant (id, practice_id, purpose, subject_id, token_hash, made_by,"
            + " made_at, expires_at, ended_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'SIGN_ON_TABLET', gen_random_uuid(), sha256('a'), gen_random_uuid(), now(),"
            + " now() + interval '1 hour', now())",
        "INSERT INTO core.practice_setting VALUES (gen_random_uuid(), 'signing-code.length', 30)",
        // An email about something that ends says what, holds no address, and no other one says it.
        "INSERT INTO core.email (id, practice_id, template, subject, body, valid_until, due_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'REQUEST_ENDS_SOON', 'a', 'b', now(),"
            + " now())",
        "INSERT INTO core.email (id, practice_id, template, about_id, recipient, subject, body,"
            + " valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'REQUEST_ENDS_SOON', gen_random_uuid(), 'a@b.example', 'a', 'b', now(), now())",
        "INSERT INTO core.email (id, practice_id, template, about_id, state, message_id,"
            + " valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(), 'FILE_CHANGED',"
            + " gen_random_uuid(), 'SENT', 'a', now(), now())",
        // The same for an email about an answer.
        "INSERT INTO core.email (id, practice_id, template, subject, body, valid_until, due_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'REQUEST_ANSWERED', 'a', 'b', now(),"
            + " now())",
        "INSERT INTO core.email (id, practice_id, template, about_id, recipient, subject, body,"
            + " valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'REQUEST_ANSWERED', gen_random_uuid(), 'a@b.example', 'a', 'b', now(), now())",
        // One about a Request that ended has an address, and no link.
        "INSERT INTO core.email (id, practice_id, template, recipient, subject, body, sender_name,"
            + " reply_to, valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'REQUEST_ENDED', 'a@b.example', 'a', 'b', 'c', 'd@e.example', now(), now())",
        "INSERT INTO core.email (id, practice_id, template, about_id, recipient, subject, body,"
            + " valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'REQUEST_ENDED', gen_random_uuid(), 'a@b.example', 'a', 'b', now(), now())",
        "INSERT INTO core.email (id, practice_id, template, about_id, subject, body, closed_link,"
            + " sender_name, reply_to, valid_until, due_at) VALUES (gen_random_uuid(),"
            + " gen_random_uuid(), 'REQUEST_ENDED', gen_random_uuid(), 'a', 'b', 'x', 'c',"
            + " 'd@e.example', now(), now())",
        // One about files has none either, and the one for the practice no address.
        "INSERT INTO core.email (id, practice_id, template, about_id, subject, body, closed_link,"
            + " sender_name, reply_to, valid_until, due_at) VALUES (gen_random_uuid(),"
            + " gen_random_uuid(), 'FILES_NEED_ANSWER', gen_random_uuid(), 'a', 'b', 'x', 'c',"
            + " 'd@e.example', now(), now())",
        "INSERT INTO core.email (id, practice_id, template, recipient, subject, body, sender_name,"
            + " reply_to, valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'FILES_DELETED', 'a@b.example', 'a', 'b', 'c', 'd@e.example', now(), now())",
        "INSERT INTO core.email (id, practice_id, template, about_id, recipient, subject, body,"
            + " valid_until, due_at) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'FILES_NOT_ACCEPTED', gen_random_uuid(), 'a@b.example', 'a', 'b', now(), now())",
        // A draft says why it was sent before or nothing, and what was sent was never given back.
        // Without the links, as below.
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, returned_why) VALUES (gen_random_uuid(),"
            + " gen_random_uuid(), 1, now(), gen_random_uuid(), 'NO_ANSWER')",
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, returned_why, returned_at) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(), 'INVENTED',"
            + " now())",
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, question_told_at) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(), now())",
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, given_up) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(), 1)",
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, refused_whys) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(), '{INVENTED}')",
        // A receipt has an address of its own, and never a link.
        "SET LOCAL session_replication_role = replica; INSERT INTO core.email (id, practice_id,"
            + " template, about_id, subject, body, closed_link, sender_name, reply_to, valid_until,"
            + " due_at) VALUES (gen_random_uuid(), gen_random_uuid(), 'SENDING_RECEIPT', gen_random_uuid(), 'a', 'b', 'x', 'c',"
            + " 'd@e.example', now(), now())",
        "SET LOCAL session_replication_role = replica; INSERT INTO core.email (id, practice_id,"
            + " template, recipient, subject, body, sender_name, reply_to, valid_until, due_at)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), 'SENDING_RECEIPT_INCOMPLETE', 'a@b.example', 'a', 'b', 'c', 'd@e.example', now(),"
            + " now())",
        // What is released says what is missing, also when that is nothing, and nobody copies it.
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, released_at, left_out) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(), now(), '{}')",
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, left_out) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(), '{}')",
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, copy_run, copy_until) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(),"
            + " gen_random_uuid(), now())",
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, trying) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(), 'RELEASE')",
        "SET LOCAL session_replication_role = replica; INSERT INTO transfers.delivery (id,"
            + " request_id, round, made_at, practice_id, trying, trying_since) VALUES"
            + " (gen_random_uuid(), gen_random_uuid(), 1, now(), gen_random_uuid(), 'INVENTED',"
            + " now())",
        "INSERT INTO core.file_alert VALUES (gen_random_uuid(), 'SCAN_LATE')",
        // The log outside the database has one counter, and knows its kinds.
        "INSERT INTO core.outside_counter VALUES (false, gen_random_uuid(), 1)",
        "INSERT INTO core.outside_counter VALUES (true, gen_random_uuid(), 1)",
        "INSERT INTO core.outside_entry (id, practice_id, line_id, number, kind, subject_id,"
            + " happened_at) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 1,"
            + " 'INVENTED', gen_random_uuid(), now())",
        // The mark of an address belongs to its kind, and to no other.
        // Without the links, because an invented practice would be refused as well.
        "SET LOCAL session_replication_role = replica; INSERT INTO core.outside_entry (id,"
            + " practice_id, kind, subject_id, happened_at) VALUES (gen_random_uuid(),"
            + " gen_random_uuid(), 'ADDRESS_STOPPED', gen_random_uuid(), now())",
        "SET LOCAL session_replication_role = replica; INSERT INTO core.outside_entry (id,"
            + " practice_id, kind, subject_id, happened_at) VALUES (gen_random_uuid(),"
            + " gen_random_uuid(), 'ADDRESS_REPLACED', gen_random_uuid(), now())",
        "SET LOCAL session_replication_role = replica; INSERT INTO core.outside_entry (id,"
            + " practice_id, kind, subject_id, mark, happened_at) VALUES (gen_random_uuid(),"
            + " gen_random_uuid(), 'REQUEST_CLOSED', gen_random_uuid(), gen_random_uuid(), now())",
        // No more tries are refused than were made.
        "SET LOCAL session_replication_role = replica; INSERT INTO core.email (id, practice_id,"
            + " template, about_id, subject, body, sender_name, reply_to, recipient, valid_until,"
            + " due_at, refused_tries) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " 'REQUEST_ENDED', gen_random_uuid(), 'a', 'b', 'c', 'd@e.example', 'a@b.example',"
            + " now(), now(), 1)",
        // Nobody adds an entry without a practice.
        "INSERT INTO transfers.directory_addition (entry_id, added_by, added_at, form_id)"
            + " VALUES (gen_random_uuid(), gen_random_uuid(), now(), gen_random_uuid())"
      })
  void theDatabaseRefusesInvalidValues(String statement) {
    helper.newLink();
    var strongest = new Transactions(helper.administratorDatabase());
    assertThatThrownBy(() -> run(strongest, statement))
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).startsWith("23"));
  }

  /** Each row is right except for one thing, so it is the named rule that refuses it. */
  @ParameterizedTest
  @CsvSource({
    "name, ' A', directory_entry_name_check",
    "name, '', directory_entry_name_check",
    "suburb, ' ', directory_entry_suburb_check",
    "state, XXX, directory_entry_state_check",
    "phone, 5550 1234, directory_entry_phone_check",
    "phone, 0155501234, directory_entry_phone_check",
    "listing, http://a.example, directory_entry_listing_check",
    "listing, https://a.example@b.example, directory_entry_listing_check",
    // One sign can become many words.
    "name, \uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA,"
        + " directory_entry_name_words_check",
    "suburb, \uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA\uFDFA,"
        + " directory_entry_suburb_words_check"
  })
  void theDirectoryRefusesAnInvalidEntry(String column, String value, String rule) {
    var right =
        Map.of(
            "name",
            "A",
            "suburb",
            "B",
            "state",
            "NSW",
            "phone",
            "0255501234",
            "listing",
            "https://a.example");
    addEntry(right);
    var wrong = new HashMap<>(right);
    wrong.put(column, value);
    assertRefusedBy(rule, () -> addEntry(wrong));
  }

  private void addEntry(Map<String, String> values) {
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing, needs_approval)
        VALUES (gen_random_uuid(), '%s', '%s', '%s', '%s', '%s', false) RETURNING id\
        """
            .formatted(
                values.get("name"),
                values.get("suburb"),
                values.get("state"),
                values.get("phone"),
                values.get("listing")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Not one", "Rooms@harbour.example", "rooms@har bour.example"})
  void theDirectoryRefusesAnInvalidEmail(String email) {
    var added = "transfers.directory_addition";
    practices.add();
    helper.asAdministrator("UPDATE %s SET unconfirmed_email = 'a@b.example'".formatted(added));
    assertRefusedBy(
        "directory_addition_unconfirmed_email_check",
        () ->
            helper.asAdministrator(
                "UPDATE %s SET unconfirmed_email = '%s'".formatted(added, email)));
  }

  /** Each change is right except for one thing. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "signing_pack | patient_name = ' A' | signing_pack_patient_name_check",
        "signing_pack | patient_name = '' | signing_pack_patient_name_check",
        "signing_pack | patient_name = concat(rpad('a', 200), 'b') | signing_pack_patient_name_check",
        "signing_pack | previous_name = '' | signing_pack_previous_name_check",
        "signing_pack | date_of_birth = '1879-12-31' | signing_pack_date_of_birth_check",
        "signing_pack | patient_email = 'Not one' | signing_pack_patient_email_check",
        "signing_pack | patient_phone = '5550 1234' | signing_pack_patient_phone_check",
        "signing_pack | patient_email = NULL | signing_pack_check",
        "signing_pack | patient_name = repeat(U&'\\FDFA', 12) | signing_pack_name_words_check",
        "signing_pack | version = 0 | signing_pack_version_check",
        "signing_pack | correction = 'Not our words' | signing_pack_correction_check",
        "signed_form | helper_name = '' | signed_form_helper_name_check",
        "signed_form | helper_name = ' A' | signed_form_helper_name_check",
        "signer | name = '' | signer_name_check",
        "signer | email = 'Not one' | signer_email_check",
        "signer | phone = '5550 1234' | signer_phone_check",
        "signer | email = NULL | signer_contact_check",
        "signer | authority = 'FRIEND' | signer_authority_check",
        "signer | authority = 'OTHER' | signer_other_check",
        "signer | authority_words = 'Friend' | signer_other_check",
        "signer | authority = 'OTHER', authority_words = ' ' | signer_authority_words_check",
        "signer_check | seen = '' | signer_check_seen_check",
        "signer_check | seen = repeat('a', 501) | signer_check_seen_check",
        "signer_check | version = 0 | signer_check_version_check",
        "patient_check | state = 'INVENTED' | patient_check_state_check",
        "patient_check | kind = 'PASSPORT_NUMBER' | patient_check_kind_check",
        "patient_check | kind = 'MATCHED' | patient_check_matched_check",
        "patient_check | kind = 'MATCHED', known_before = false | patient_check_known_check",
        "patient_check | known_before = true | patient_check_matched_check",
        "patient_check | version = 0 | patient_check_version_check",
        "request | reference = '7KQ4TX' | request_reference_check",
        "request | reference = 'AEI-OU0' | request_reference_check",
        "request | reference = '222-222' | request_reference_key",
        "request | closed_reason = 'WITHDRAWN' | request_status_table",
        "request | status = 'CLOSED' | request_status_table",
        "request | closed_choice = 'NOT_NEEDED' | request_choice_only_of_staff_check",
        "request | delete_at = now() | request_delete_only_closed_check",
        "request | closed_note = ' A' | request_closed_note_check",
        "request | sending_version = -1 | request_sending_version_check",
        "request | sending_at = now() | request_sending_only_ready_check",
        "request | not_sent = 'ADDRESS' | request_sending_only_ready_check",
        "request | sent_to = 'Not one' | request_sent_to_check",
        "request | pause_reason = 'Invented' | request_reason_only_of_pause_check",
        "request | paused_until = '2027-01-04', pause_reason = '' | request_pause_reason_check",
        "request_reminder | never_left_at = now() | request_reminder_never_left",
        "form_email | address = 'Not one' | form_email_address_check",
        "form_email | address = 'A@b.example' | form_email_address_check",
        "form_email | problem = 'LATE', problem_at = now() | form_email_problem_check",
        "form_email | problem = 'RETURNED' | form_email_problem_whole_check",
        "form_email | problem_at = now() | form_email_problem_whole_check",
        "form_spam_report | address_hash = '' | form_spam_report_hash_check",
        "request_answer | kind = 'OTHER' | request_answer_kind_check",
        "request_answer | reason = '' | request_answer_reason_check",
        "request_answer | reason = ' A' | request_answer_reason_check",
        "request_answer | reason = repeat('a', 501) | request_answer_reason_check"
      })
  void theTablesOfRequestsRefuseWhatMakesNoSense(String table, String change, String rule) {
    practices.add();
    assertRefusedBy(
        rule, () -> helper.asAdministrator("UPDATE transfers.%s SET %s".formatted(table, change)));
  }

  /** One that never left can't be changed at all, so this happens without the triggers. */
  @ParameterizedTest
  @ValueSource(strings = {"asked_on = '2027-01-04'", "number = NULL"})
  void aReminderHasEitherANumberOrTheDayThatWasAskedFor(String change) {
    practices.add();
    assertRefusedBy(
        "request_reminder_number_or_day",
        () ->
            helper.asAdministrator(
                "SET LOCAL session_replication_role = replica; UPDATE transfers.request_reminder SET "
                    + change));
  }

  /** Whoever writes, what was signed stays. The appointment stands on no form. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "patient_name = 'Other'",
        "date_of_birth = '1960-01-01'",
        "previous_name = 'Other'",
        "patient_email = 'other@patient.example'",
        "patient_phone = '0491570006'",
        "someone_else_signs = NOT someone_else_signs",
        "signed_at = now() + interval '1 day'",
        "signed_at = NULL"
      })
  void whatWasSignedStays(String change) {
    practices.add();
    var update = "UPDATE transfers.signing_pack SET ";
    helper.asAdministrator(update + "signed_at = now()");
    assertRefusedBy("signing_pack_signed", () -> helper.asAdministrator(update + change));
    helper.asAdministrator(update + "appointment_date = '2027-01-04', version = version + 1");
  }

  /** The same from the first form on paper on. The others can still be signed on a screen, once. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "patient_name = 'Other'",
        "date_of_birth = '1960-01-01'",
        "previous_name = 'Other'",
        "patient_email = 'other@patient.example'",
        "patient_phone = '0491570006'",
        "someone_else_signs = NOT someone_else_signs",
        "frozen_at = now() + interval '1 day'",
        "frozen_at = NULL"
      })
  void whatWasSignedOnPaperStays(String change) {
    practices.add();
    var update = "UPDATE transfers.signing_pack SET ";
    helper.asAdministrator(update + "frozen_at = now()");
    assertRefusedBy("signing_pack_signed", () -> helper.asAdministrator(update + change));
    helper.asAdministrator(update + "appointment_date = '2027-01-04', version = version + 1");
    helper.asAdministrator(update + "signed_at = now()");
    assertRefusedBy(
        "signing_pack_signed", () -> helper.asAdministrator(update + "signed_at = NULL"));
    assertRefusedBy("signing_pack_signed", () -> helper.asAdministrator(update + change));
  }

  /** One form names an Old Practice once. When its Request is closed, it can be chosen again. */
  @Test
  void anOldPracticeIsInAPackOnlyOnce() {
    var one = practices.add().one();
    var again =
        """
        INSERT INTO transfers.request (id, practice_id, pack_id, entry_id, reference, status,
          status_since, created_at)
        SELECT gen_random_uuid(), practice_id, pack_id, entry_id, '222-222', status, now(), now()
        FROM transfers.request WHERE id = '%s'\
        """
            .formatted(one.request());
    assertRefusedBy("request_once_in_pack", () -> helper.asAdministrator(again));
    helper.asAdministrator(
        "UPDATE transfers.request SET status = 'CLOSED', closed_reason = 'CLOSED_BY_STAFF'");
    helper.asAdministrator(
        again.replace(
            "entry_id, '222-222', status", "entry_id, '222-222', 'WAITING_FOR_SIGNATURE'"));
    assertThat(helper.asAdministrator("SELECT id FROM transfers.request")).hasSize(3);
  }

  private static void assertRefusedBy(String rule, ThrowingCallable work) {
    assertThatThrownBy(work)
        .cause()
        .isInstanceOfSatisfying(
            PSQLException.class,
            error -> assertThat(error.getServerErrorMessage().getConstraint()).isEqualTo(rule));
  }

  /** All zeros mean "no practice", so nothing belongs to a practice with that ID. */
  @ParameterizedTest
  @ValueSource(
      strings = {"person", "set_up_link", "session", "recovery_code", "remembered_computer"})
  void theIdOfNoPracticeIsNoPractice(String table) {
    helper.account();
    var strongest = new Transactions(helper.administratorDatabase());
    if (table.equals("remembered_computer")) {
      run(
          strongest,
          "INSERT INTO core.remembered_computer SELECT gen_random_uuid(), id, sha256('a'), now(),"
              + " now() + interval '1 day' FROM core.person");
    } else if (table.equals("session")) {
      run(
          strongest,
          "INSERT INTO core.session (id, token_hash, person_id, started_at, expires_at)"
              + " SELECT gen_random_uuid(), sha256('a'), id, now(), now() + interval '1 day'"
              + " FROM core.person");
    }
    assertThatThrownBy(() ->
            run(
                strongest,
                "UPDATE core."
                    + table
                    + " SET practice_id = '00000000-0000-0000-0000-000000000000'"
                    + (table.equals("person") ? ", role = 'STAFF'" : "")))
        .cause()
        .hasMessageContaining(table + "_practice_id_check");
  }

  @Test
  void aFailureUndoesTheWholeTransaction() {
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.PLATFORM,
                connection -> {
                  history.record(connection, HistoryEvent.SIGNED_OUT, Actor.VISITOR, null);
                  throw new IllegalStateException("invented");
                }))
        .hasMessage("invented");
    assertThat(helper.history()).isEqualTo(List.of("SIGN_IN_REFUSED VISITOR"));
  }

  /** Not only exceptions: an Error, such as too little memory, undoes it too. */
  @Test
  void anErrorUndoesTheWholeTransaction() {
    assertThatThrownBy(() ->
            transactions.run(
                PracticeScope.PLATFORM,
                connection -> {
                  history.record(connection, HistoryEvent.SIGNED_OUT, Actor.VISITOR, null);
                  throw new AssertionError("invented");
                }))
        .isInstanceOf(AssertionError.class)
        .hasMessage("invented");
    assertThat(helper.history()).isEqualTo(List.of("SIGN_IN_REFUSED VISITOR"));
  }

  private void assertRefused(String statement) {
    assertThatThrownBy(() -> run(transactions, statement))
        .isInstanceOf(DatabaseException.class)
        .cause()
        .isInstanceOfSatisfying(
            SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("42501"));
  }

  private static void run(Transactions transactions, String statement) {
    transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          try (var command = connection.createStatement()) {
            return command.execute(statement);
          }
        });
  }
}
