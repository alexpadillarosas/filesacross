-- The Super Admin finds out why a request is stuck (FR-31). It only reads. The one thing that is written is an entry of
-- the History that belongs to the platform, for each opening of a request.
-- Going back to the release before is possible without undoing this: it calls none of these functions, and it doesn't
-- show the new kind of entry.

-- This comes first, so that nothing is changed without the role.
DO $$ BEGIN
  IF to_regrole('filesacross_support') IS NULL THEN
    RAISE EXCEPTION 'The database role filesacross_support is missing, so nothing was changed.'
      USING HINT = 'Run infra/database/create-roles.sh of this release as the administrator of the database, and try again.';
  END IF;
END $$;

-- The functions below can give the name and the date of birth of a patient. So they belong to a role of their own, and
-- a mistake in one of the lookups can never give them. It reads only these columns, in every practice. History details
-- must be read whole: which of them come back, transfers.support_history says by name.
GRANT USAGE ON SCHEMA core, transfers TO filesacross_support;
GRANT EXECUTE ON FUNCTION core.is_platform() TO filesacross_support;
GRANT SELECT (id, name) ON core.practice TO filesacross_support;
GRANT SELECT (practice_id, kind, started_at, ended_at) ON core.practice_stop TO filesacross_support;
GRANT SELECT (id, practice_id, role) ON core.person TO filesacross_support;
-- xmin says which transaction wrote a row.
GRANT SELECT (id, practice_id, type, happened_at, actor_kind, actor_id, subject_id, details, xmin) ON core.history
  TO filesacross_support;
GRANT SELECT (id, template, about_id, access_code_id, state, try_failed, report, due_at) ON core.email
  TO filesacross_support;
GRANT SELECT (id, grant_id) ON core.access_code TO filesacross_support;
GRANT SELECT (id, purpose, subject_id) ON core.access_grant TO filesacross_support;
GRANT SELECT (id, practice_id, purpose, subject_id, number, size, state, started_at, finished_at, checking_since,
    asked_at, passed_at, original_gone_at, removing_since, cancelled_at, virus_found_at, delete_at)
  ON core.incoming_file TO filesacross_support;
GRANT SELECT (id, subject_id, size, why, refused_at, left_out_at, replaced_by) ON core.refused_file TO filesacross_support;
GRANT SELECT (id, changed_at) ON core.stored_file TO filesacross_support;
GRANT SELECT (id, practice_id, pack_id, entry_id, reference, status, status_since, created_at, closed_reason, not_sent,
    sign_by, send_by, sending_at, sending_next, delete_at)
  ON transfers.request TO filesacross_support;
GRANT SELECT (id, patient_name, date_of_birth) ON transfers.signing_pack TO filesacross_support;
GRANT SELECT (id, name) ON transfers.directory_entry TO filesacross_support;
GRANT SELECT (id, request_id, round, state, sent_at, trying, trying_since, released_at, last_warned_at)
  ON transfers.delivery TO filesacross_support;
GRANT SELECT (request_id, sent_at) ON transfers.request_sending TO filesacross_support;
GRANT SELECT (id, request_id) ON transfers.request_reminder, transfers.request_answer TO filesacross_support;
GRANT SELECT (pack_id, file_id) ON transfers.signed_form TO filesacross_support;
GRANT SELECT (request_id, file_id) ON transfers.paper_form, transfers.receipt TO filesacross_support;

CREATE POLICY support ON core.practice FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.practice_stop FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.person FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.history FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.email FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.access_code FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.access_grant FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.incoming_file FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.refused_file FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON core.stored_file FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.request FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.signing_pack FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.delivery FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.request_sending FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.request_reminder FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.request_answer FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.signed_form FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.paper_form FOR SELECT TO filesacross_support USING (true);
CREATE POLICY support ON transfers.receipt FOR SELECT TO filesacross_support USING (true);

-- For the list of problems, which looks in every practice.
CREATE INDEX email_lost ON core.email (id)
  WHERE state = 'FAILED' OR report IN ('NOT_TRIED', 'RETURNED', 'NO_MAILBOX', 'COMPLAINT')
    OR state = 'WAITING' AND try_failed;
CREATE INDEX stored_file_changed ON core.stored_file (changed_at) WHERE changed_at IS NOT NULL;

-- These seven are only for the functions below. They run with the rights of whoever calls them, and the application
-- may call none of them.

-- Which request the Super Admin opens. Only an entry counts that this transaction wrote itself: not in a savepoint,
-- which has a number of its own. Nothing for an older one, or one of another transaction.
CREATE FUNCTION transfers.support_entry(entry uuid) RETURNS uuid
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT h.subject_id FROM core.history h
        WHERE core.is_platform() AND h.id = entry AND h.type = 'SUPPORT_REQUEST_OPENED' AND h.practice_id IS NULL
          AND h.xmin = pg_current_xact_id_if_assigned()::xid
          AND EXISTS (SELECT FROM core.person p WHERE p.id = h.actor_id AND p.role = 'SUPER_ADMIN') $$;

-- What of a kind of entry comes back (G-37). Java has the same list in SupportEvent, and a test compares them. Whoever
-- adds a kind replaces this function. WITHOUT_DETAILS: who signed, for whom, who helped and what was doubted isn't
-- needed. HIDDEN: it would say that there was a note. Null for a kind that nobody has decided about.
CREATE FUNCTION transfers.support_decision(kind text) RETURNS text
  LANGUAGE sql IMMUTABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT CASE
    WHEN kind IN ('NOTE_DELETED') THEN 'HIDDEN'
    WHEN kind IN ('SIGNING_PACK_CHANGED', 'SIGNING_RETURNED', 'SIGNING_FINISHED', 'SIGNED_FORM_OPENED',
      'SIGNED_FORM_CHANGED', 'SIGNED_FORM_COPY_SAVED', 'SIGNED_FORM_NOT_READABLE', 'SIGNER_CHECKED',
      'SIGNER_CHECK_CORRECTED', 'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED', 'PRIVATE_PERSON_NOT_BELIEVED',
      'FILES_CONFIRMED', 'FORM_PRINTED', 'PAPER_FORM_ATTACHED', 'PAPER_FORM_OPENED', 'PAPER_FORM_CONFIRMED')
      THEN 'WITHOUT_DETAILS'
    WHEN kind IN ('SIGNING_PACK_PREPARED', 'REQUEST_STATUS_CHANGED', 'REQUEST_DEADLINE_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_ENDED', 'SENDING_STARTED', 'SENDING_UNDONE', 'SENDING_STOPPED',
      'SENT_EMAIL_CAME_BACK', 'SENT_EMAIL_MARKED_AS_SPAM', 'SENT_EMAIL_NEVER_LEFT', 'ENDED_EMAIL_NOT_DELIVERED',
      'ADDRESS_ON_HOLD', 'ADDRESS_HOLD_ENDED', 'ADDRESS_REPLACED', 'RECIPIENT_MERGED', 'LINK_OPENED',
      'BROWSER_REMEMBERED', 'LINK_OPENED_WITHOUT_CODE', 'LINK_WRONG_CODES', 'LINK_LOCKED', 'LINK_UNLOCKED',
      'LINK_CODE_NEVER_LEFT', 'LINK_CODE_CAME_BACK', 'LINK_CODE_MARKED_AS_SPAM', 'RECORDS_SENT',
      'UNSENT_FILES_DELETED', 'REMINDER_MADE', 'REMINDER_NEVER_LEFT', 'REMINDER_UNCLEAR', 'REMINDERS_RAN_OUT',
      'ANSWER_TIME_OVER', 'FILES_REFUSED', 'FILES_LEFT_OUT', 'FILES_TAKEN_BACK', 'FILES_RETURNED', 'CHECK_DELAYED',
      'REMINDERS_PAUSED', 'PAUSE_ENDED', 'REMINDER_CHOSEN', 'LINK_EXTENDED', 'SIGNING_LINK_EMAILED',
      'SIGNING_LINK_RETURNED', 'FILE_NOT_THEIRS', 'SENT_FILE_REMOVED', 'LINK_END_WARNED', 'FILES_RECEIVED',
      'RECEIPT_NOT_DELIVERED', 'FILE_DOWNLOADED', 'ARRIVAL_EMAIL_NOT_DELIVERED', 'RECEIVED_FILES_CONFIRMED',
      'UNCONFIRMED_FILES_DELETED', 'DELETION_WARNING_NOT_DELIVERED', 'CALL_AGAIN_CHOSEN', 'PERSON_TOLD',
      'MORE_FILES_ASKED')
      THEN 'SHOWN' END $$;

-- While which statuses an email that didn't arrive is a problem. Each template stands here by name, and a test asks for
-- every one: whoever adds one that is about a request replaces this function. Null for one that is never about a request.
CREATE FUNCTION transfers.support_statuses(template text) RETURNS text[]
  LANGUAGE sql IMMUTABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT CASE
    WHEN template = 'REQUEST' THEN ARRAY['SENT']
    WHEN template = 'REQUEST_ENDS_SOON' THEN ARRAY['READY_TO_SEND']
    WHEN template = 'FORM_TO_SIGN' THEN ARRAY['WAITING_FOR_SIGNATURE']
    WHEN template = 'PAGE_FORM_SIGNED' THEN ARRAY['NEW_FROM_WEBSITE']
    WHEN template = 'REQUEST_ANSWERED' THEN ARRAY['REFUSED', 'CANNOT_UPLOAD']
    WHEN template IN ('REQUEST_REMINDER', 'UPLOAD_CODE', 'LINK_ENDS_SOON', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
      'FILES_DELETED', 'CHECK_DELAYED', 'CHECK_DELAYED_FOR_PRACTICE')
      THEN ARRAY['SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED']
    -- Its link has ended, and a moment later the request is closed.
    WHEN template = 'FILES_GONE' THEN ARRAY['SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED', 'CLOSED']
    WHEN template = 'REQUEST_ENDED' THEN ARRAY['CLOSED']
    WHEN template IN ('RECORD_ARRIVED', 'FILES_DELETED_SOON') THEN ARRAY['RECEIVED', 'NOT_COLLECTED']
    WHEN template IN ('SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY')
      THEN ARRAY['RECEIVED', 'NOT_COLLECTED', 'COMPLETE', 'CLOSED'] END $$;

-- Why a file wasn't accepted. When it seemed to be about somebody else, or about more people, only one code comes back
-- for all of that. Null for a reason that nobody has decided about.
CREATE FUNCTION transfers.support_refusal(why text) RETURNS text
  LANGUAGE sql IMMUTABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT CASE
    WHEN why IN ('VIRUS', 'PASSWORD', 'NOT_SCANNABLE', 'NOT_ACCEPTED', 'WRONG_KIND', 'DAMAGED', 'TOO_MUCH') THEN why
    WHEN why IN ('OTHER_PERSON', 'SEVERAL_PEOPLE', 'NOT_THEIRS') THEN 'DOES_NOT_FIT' END $$;

-- As core.end_with_stops of V28, for a practice that is named: an end that is later by the time that it was suspended.
CREATE FUNCTION transfers.support_end(practice uuid, starts_at timestamptz, ends_at timestamptz, at_moment timestamptz)
  RETURNS timestamptz
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT ends_at + interval '1 second' * coalesce(
          sum(seconds) FILTER (WHERE began < ends_at + interval '1 second' * seconds_before), 0)
        FROM (
          SELECT began, seconds, coalesce(sum(seconds) OVER (
              ORDER BY began ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS seconds_before
          FROM (
            SELECT lower(span) AS began, extract(epoch FROM upper(span) - lower(span)) AS seconds
            FROM unnest((
              SELECT range_agg(tstzrange(greatest(s.started_at, starts_at), least(s.ended_at, at_moment)))
              FROM core.practice_stop s
              WHERE s.practice_id = practice AND s.kind = 'SUSPENDED'
                AND least(s.ended_at, at_moment) > greatest(s.started_at, starts_at))) AS span) each_one) in_order $$;

-- A number that stands in a detail, or null for anything else.
CREATE FUNCTION transfers.support_number(detail jsonb) RETURNS integer
  LANGUAGE sql IMMUTABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT CASE WHEN jsonb_typeof(detail) = 'number' AND detail::text ~ '^[0-9]{1,9}$' THEN detail::text::integer END $$;

-- Every email about one request, whichever of its parts it names. Its state is as EmailState.SQL in Java says it, and
-- a test compares them. Nothing about whom it went to or what it says. An email that left is never deleted while its
-- request is there. So when a sent request has none, it was given up before the first try, and it is here without an ID.
CREATE FUNCTION transfers.support_emails_about(request uuid)
  RETURNS TABLE (email_id uuid, email_template text, email_state text, email_made_at timestamptz)
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT e.id, e.template,
          CASE WHEN e.state = 'WAITING' AND e.try_failed THEN 'TRYING_AGAIN'
            WHEN e.state = 'WAITING' THEN 'NOT_SENT'
            WHEN e.state = 'FAILED' THEN 'FAILED'
            WHEN e.state = 'SENT' THEN coalesce(e.report, 'SENT') END,
          -- An email has no moment of its own. Its ID begins with the one at which it was made.
          coalesce(uuid_extract_timestamp(e.id), e.due_at)
        FROM core.email e
        WHERE e.about_id = ANY (ARRAY(
              SELECT request
              UNION ALL SELECT r.pack_id FROM transfers.request r WHERE r.id = request
              UNION ALL SELECT d.id FROM transfers.delivery d WHERE d.request_id = request
              UNION ALL SELECT m.id FROM transfers.request_reminder m WHERE m.request_id = request
              UNION ALL SELECT a.id FROM transfers.request_answer a WHERE a.request_id = request))
          OR e.access_code_id = ANY (ARRAY(
              SELECT c.id FROM core.access_code c JOIN core.access_grant g ON g.id = c.grant_id
              WHERE g.subject_id = request AND g.purpose = 'UPLOAD'))
        UNION ALL SELECT NULL, 'REQUEST', 'FAILED', r.status_since FROM transfers.request r
        WHERE r.id = request AND r.status = 'SENT'
          AND NOT EXISTS (SELECT FROM core.email e WHERE e.about_id = r.id AND e.template = 'REQUEST') $$;

GRANT EXECUTE ON FUNCTION transfers.support_entry, transfers.support_decision, transfers.support_statuses,
  transfers.support_refusal, transfers.support_end, transfers.support_number, transfers.support_emails_about TO filesacross_support;
SET ROLE filesacross_lookup;
GRANT EXECUTE ON FUNCTION transfers.looks_ready TO filesacross_support;
RESET ROLE;

-- What crosses practices, each only for the platform. An old practice that only a visitor typed is null: it is in the
-- words of a stranger.

-- To find a request by its Reference, or all of one practice, the newest first. Nothing about the patient.
CREATE FUNCTION transfers.support_search(wanted_reference text, wanted_practice uuid, before_at timestamptz,
    before_id uuid, most integer)
  RETURNS TABLE (found_id uuid, found_reference text, found_new_practice text, found_old_practice text,
    found_status text, found_status_since timestamptz, found_made_at timestamptz, found_first_sent_at timestamptz)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT r.id, r.reference, n.name, o.name, r.status, r.status_since, r.created_at,
          (SELECT min(s.sent_at) FROM transfers.request_sending s WHERE s.request_id = r.id)
        FROM transfers.request r JOIN core.practice n ON n.id = r.practice_id
          LEFT JOIN transfers.directory_entry o ON o.id = r.entry_id
        WHERE core.is_platform() AND num_nonnulls(wanted_reference, wanted_practice) = 1
          AND (r.reference = wanted_reference OR r.practice_id = wanted_practice)
          AND (before_id IS NULL OR (r.created_at, r.id) < (before_at, before_id))
        ORDER BY r.created_at DESC, r.id DESC LIMIT most $$;

-- The entry in the log needs the practice of a request. Nothing else of it is given before there is an entry.
CREATE FUNCTION transfers.support_find(request uuid) RETURNS TABLE (found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT r.practice_id FROM transfers.request r WHERE core.is_platform() AND r.id = request $$;

-- The next four give the one request that the entry names, and nothing without it.
CREATE FUNCTION transfers.support_request(entry uuid, at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_reference text, found_new_practice text, found_old_practice text,
    found_status text, found_status_since timestamptz, found_made_at timestamptz, found_first_sent_at timestamptz,
    found_patient_name text, found_date_of_birth date, found_closed_reason text, found_not_sent text,
    found_sign_by timestamptz, found_send_by timestamptz, found_delete_at timestamptz, found_suspended boolean)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT r.id, r.reference, n.name, o.name, r.status, r.status_since, r.created_at,
          (SELECT min(s.sent_at) FROM transfers.request_sending s WHERE s.request_id = r.id),
          p.patient_name, p.date_of_birth, r.closed_reason, r.not_sent,
          transfers.support_end(r.practice_id, r.status_since, r.sign_by, at_moment), r.send_by, r.delete_at,
          EXISTS (SELECT FROM core.practice_stop s
            WHERE s.practice_id = r.practice_id AND s.kind = 'SUSPENDED' AND s.ended_at IS NULL)
        FROM transfers.request r JOIN core.practice n ON n.id = r.practice_id
          JOIN transfers.signing_pack p ON p.id = r.pack_id
          LEFT JOIN transfers.directory_entry o ON o.id = r.entry_id
        WHERE core.is_platform() AND r.id = transfers.support_entry(entry) $$;

-- Its own entries, and those of its pack from the one that made it, as its practice sees them. Nobody is named, not
-- even by an ID. A detail that isn't in this list never leaves the database. An entry without a type is of a kind that
-- nobody has decided about, so that the page can say how many there are.
CREATE FUNCTION transfers.support_history(entry uuid, most integer)
  RETURNS TABLE (found_id uuid, found_type text, found_at timestamptz, found_by text, found_old_status text,
    found_new_status text, found_reason text, found_old_day date, found_new_day date, found_files integer,
    found_number integer, found_round integer, found_days integer, found_wrong_tries integer)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT h.id, CASE WHEN h.decision IS NOT NULL THEN h.type END, h.happened_at,
          CASE WHEN h.decision IS NULL THEN NULL
            WHEN h.actor_kind = 'VISITOR' THEN 'VISITOR' WHEN h.actor_kind = 'JOB' THEN 'ITSELF'
            WHEN h.actor_kind = 'PERSON' AND EXISTS (SELECT FROM core.person p
              WHERE p.id = h.actor_id AND p.practice_id = h.practice_id) THEN 'STAFF'
            WHEN h.actor_kind = 'SUPPORT' OR h.actor_kind = 'PERSON' AND EXISTS (SELECT FROM core.person p
              WHERE p.id = h.actor_id AND p.role = 'SUPER_ADMIN') THEN 'FILESACROSS' END,
          substring(d.shown #>> '{STATUS,OLD}' FROM '^[A-Z_]{1,60}$'),
          substring(d.shown #>> '{STATUS,NEW}' FROM '^[A-Z_]{1,60}$'),
          CASE WHEN h.type = 'FILES_REFUSED' THEN transfers.support_refusal(d.shown ->> 'REASON')
            -- Whose they were isn't said here either.
            WHEN h.type = 'FILES_RETURNED' AND d.shown ->> 'REASON' = 'NOT_THEIRS' THEN NULL
            ELSE substring(d.shown ->> 'REASON' FROM '^[A-Z_]{1,60}$') END,
          substring(d.shown #>> '{DEADLINE,OLD}' FROM '^[0-9]{4}-[0-9]{2}-[0-9]{2}$')::date,
          substring(d.shown #>> '{DEADLINE,NEW}' FROM '^[0-9]{4}-[0-9]{2}-[0-9]{2}$')::date,
          transfers.support_number(d.shown -> 'FILES'), transfers.support_number(d.shown -> 'NUMBER'),
          transfers.support_number(d.shown -> 'ROUND'), transfers.support_number(d.shown -> 'DAYS'),
          transfers.support_number(d.shown -> 'WRONG_TRIES')
        FROM (SELECT one.*, transfers.support_decision(one.type) AS decision FROM core.history one
            JOIN transfers.request r ON r.practice_id = one.practice_id
            WHERE core.is_platform() AND r.id = transfers.support_entry(entry)
              AND one.subject_id IN (r.id, r.pack_id)
              AND (one.subject_id = r.id OR one.happened_at >= coalesce(
                (SELECT max(b.happened_at) FROM core.history b
                  WHERE b.subject_id = r.pack_id AND b.happened_at <= r.created_at), r.created_at))) h
          CROSS JOIN LATERAL (SELECT CASE WHEN h.decision = 'SHOWN' THEN h.details END AS shown) d
        WHERE h.decision IS DISTINCT FROM 'HIDDEN'
        ORDER BY h.happened_at DESC, h.id DESC LIMIT most $$;

CREATE FUNCTION transfers.support_emails(entry uuid, most integer)
  RETURNS TABLE (found_template text, found_made_at timestamptz, found_state text)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT e.email_template, e.email_made_at, e.email_state
        FROM transfers.support_emails_about(transfers.support_entry(entry)) e
        WHERE core.is_platform() ORDER BY e.email_made_at DESC, e.email_id DESC LIMIT most $$;

-- Each file that the old practice sent or is uploading, and the scan of a form on paper. Never its name, its ID or
-- where it is stored. The round is null for such a scan, and the number until the practice has the file. The newest first.
-- One that wasn't accepted is here once, also while it is still being deleted, and not once another took its place, as
-- the sender sees it (RefusedFiles). No moment when it isn't known.
CREATE FUNCTION transfers.support_files(entry uuid, most integer)
  RETURNS TABLE (found_round integer, found_number integer, found_state text, found_since timestamptz,
    found_size bigint, found_virus boolean, found_why text)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ WITH about AS (
          SELECT r.id AS subject, NULL::integer AS round FROM transfers.request r
            WHERE r.id = transfers.support_entry(entry)
          UNION ALL SELECT d.id, d.round FROM transfers.delivery d WHERE d.request_id = transfers.support_entry(entry))
        SELECT one.round, one.number, one.state, one.since, one.size, one.virus, one.why FROM (
          SELECT a.round, f.number, f.state,
              CASE f.state WHEN 'UPLOADING' THEN f.started_at WHEN 'SCANNING' THEN f.finished_at
                WHEN 'CHECKING' THEN f.checking_since WHEN 'NEEDS_CONFIRMATION' THEN f.asked_at
                WHEN 'PASSED' THEN coalesce(f.virus_found_at, f.passed_at)
                WHEN 'REMOVING' THEN coalesce(f.cancelled_at, f.removing_since)
                END AS since,
              f.size, f.virus_found_at IS NOT NULL AS virus, NULL AS why, f.started_at AS place
            FROM about a JOIN core.incoming_file f ON f.subject_id = a.subject
            WHERE f.state <> 'REMOVING' OR NOT EXISTS (SELECT FROM core.refused_file c WHERE c.id = f.id)
          UNION ALL
          SELECT a.round, NULL, 'REFUSED', c.refused_at, c.size, c.why = 'VIRUS', transfers.support_refusal(c.why),
              c.refused_at
            FROM about a JOIN core.refused_file c ON c.subject_id = a.subject
            WHERE NOT EXISTS (SELECT FROM core.incoming_file f WHERE f.id = c.replaced_by AND f.state <> 'REMOVING')) one
        WHERE core.is_platform()
        ORDER BY one.round DESC NULLS LAST, one.place DESC, one.number DESC NULLS LAST, one.size LIMIT most $$;

-- What is wrong by the same moments and conditions as the alerts to the Super Admin: core.count_late_files,
-- transfers.count_late_releases and transfers.count_late_ends. Emails as the lists of a practice see them. The oldest
-- first, one line for each request and kind, and nothing about the patient. It is worked out each time, so what is
-- solved is gone.
CREATE FUNCTION transfers.support_problems(scan_before timestamptz, check_before timestamptz,
    removal_before timestamptz, release_before timestamptz, end_before timestamptz, deletion_before timestamptz,
    sending_before timestamptz, trying_before timestamptz, ended_after timestamptz, most integer)
  RETURNS TABLE (found_id uuid, found_reference text, found_new_practice text, found_old_practice text,
    found_kind text, found_since timestamptz)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ WITH suspended AS (
          SELECT s.practice_id FROM core.practice_stop s WHERE s.kind = 'SUSPENDED' AND s.ended_at IS NULL),
        file AS (
          -- A scan of a form on paper belongs to the request itself.
          SELECT f.*, coalesce(d.request_id, f.subject_id) AS request_id, d.id AS delivery_id
          FROM (
            SELECT i.subject_id, i.practice_id, i.delete_at, 'SCAN_LATE' AS kind, i.finished_at AS since
              FROM core.incoming_file i WHERE i.state = 'SCANNING' AND i.finished_at <= scan_before
            UNION ALL SELECT i.subject_id, i.practice_id, i.delete_at, 'SCAN_LATE', i.checking_since
              FROM core.incoming_file i WHERE i.state = 'CHECKING' AND i.checking_since <= check_before
            UNION ALL SELECT i.subject_id, i.practice_id, i.delete_at, 'DELETION_LATE',
                coalesce(i.cancelled_at, i.removing_since)
              FROM core.incoming_file i
              WHERE i.state = 'REMOVING' AND coalesce(i.cancelled_at, i.removing_since) <= removal_before
            UNION ALL SELECT i.subject_id, i.practice_id, i.delete_at, 'DELETION_LATE', i.passed_at
              FROM core.incoming_file i
              WHERE i.state = 'PASSED' AND i.original_gone_at IS NULL AND i.passed_at <= removal_before
            UNION ALL SELECT i.subject_id, i.practice_id, i.delete_at, 'END', NULL
              FROM core.incoming_file i WHERE i.state = 'PASSED' AND i.delete_at <= end_before) f
          LEFT JOIN transfers.delivery d ON d.id = f.subject_id),
        finished AS (
          SELECT f.request_id, greatest(t.ends_at, d.last_warned_at + interval '24 hours') AS since
          FROM file f JOIN transfers.delivery d ON d.id = f.delivery_id
            CROSS JOIN LATERAL (SELECT f.delete_at + coalesce((
                SELECT sum(s.ended_at - greatest(s.started_at, d.released_at)) FROM core.practice_stop s
                WHERE s.practice_id = f.practice_id AND s.kind = 'SUSPENDED' AND s.ended_at > d.released_at),
              interval '0') AS ends_at) t
          WHERE f.kind = 'END' AND f.practice_id NOT IN (SELECT u.practice_id FROM suspended u)
            AND greatest(t.ends_at, d.last_warned_at + interval '24 hours') <= end_before
            AND (t.ends_at <= end_before - interval '7 days' OR NOT EXISTS (SELECT FROM core.email e
              WHERE e.about_id = d.id AND e.template = 'FILES_DELETED_SOON' AND e.state = 'WAITING'))),
        lost AS (
          SELECT e.id, e.template, e.state = 'WAITING' AS is_trying, coalesce(d.request_id,
              (SELECT m.request_id FROM transfers.request_reminder m WHERE m.id = e.about_id),
              (SELECT a.request_id FROM transfers.request_answer a WHERE a.id = e.about_id),
              (SELECT g.subject_id FROM core.access_code c JOIN core.access_grant g ON g.id = c.grant_id
                WHERE c.id = e.access_code_id AND g.purpose = 'UPLOAD'),
              e.about_id) AS about
          FROM core.email e LEFT JOIN transfers.delivery d ON d.id = e.about_id
          WHERE (e.state = 'FAILED' OR e.report IN ('NOT_TRIED', 'RETURNED', 'NO_MAILBOX', 'COMPLAINT')
              OR e.state = 'WAITING' AND e.try_failed)
            -- What was about an earlier round is over.
            AND NOT EXISTS (SELECT FROM transfers.delivery n WHERE n.request_id = d.request_id AND n.round > d.round
              AND n.sent_at IS NOT NULL)),
        email AS (
          SELECT r.id AS request_id, e.email_made_at AS since, l.id, l.template, e.email_state AS state, l.is_trying
          FROM (
              SELECT b.*, b.about AS request_id FROM lost b WHERE b.template NOT IN ('FORM_TO_SIGN', 'PAGE_FORM_SIGNED')
              -- These two are about the form, which can be for several requests.
              UNION ALL SELECT b.*, o.id FROM lost b JOIN transfers.request o ON o.pack_id = b.about
                WHERE b.template IN ('FORM_TO_SIGN', 'PAGE_FORM_SIGNED')) l
            JOIN transfers.request r ON r.id = l.request_id
            -- Only the newest of its kind counts.
            CROSS JOIN LATERAL (SELECT o.* FROM transfers.support_emails_about(r.id) o
              WHERE o.email_template = l.template ORDER BY o.email_id DESC LIMIT 1) e
          WHERE e.email_id = l.id AND r.status = ANY (transfers.support_statuses(l.template))
            -- Nothing can be done about the end of a request, so after some days nobody needs to know it any more.
            AND (r.status NOT IN ('COMPLETE', 'CLOSED') OR e.email_made_at >= ended_after)
            AND (NOT l.is_trying OR e.email_made_at <= trying_before)
            -- What came with an earlier link is over.
            AND (l.template NOT IN ('REQUEST_REMINDER', 'UPLOAD_CODE', 'LINK_ENDS_SOON', 'FILES_NEED_ANSWER',
                'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'FILES_GONE', 'CHECK_DELAYED', 'CHECK_DELAYED_FOR_PRACTICE')
              OR NOT EXISTS (SELECT FROM core.email n
                WHERE n.about_id = r.id AND n.template = 'REQUEST' AND n.id > l.id))
          -- The one that was given up before the first try, as in support_emails_about, which would be asked for every
          -- sent request here.
          UNION ALL SELECT r.id, r.status_since, NULL, 'REQUEST', 'FAILED', false FROM transfers.request r
          WHERE r.status = 'SENT'
            AND NOT EXISTS (SELECT FROM core.email e WHERE e.about_id = r.id AND e.template = 'REQUEST')),
        problem AS (
          SELECT f.request_id, f.kind, f.since FROM file f WHERE f.kind <> 'END'
          UNION ALL SELECT f.request_id, 'DELETION_LATE', f.since FROM finished f
          UNION ALL SELECT r.id, 'DELETION_LATE', r.delete_at FROM transfers.request r
            WHERE r.status = 'CLOSED' AND r.delete_at <= deletion_before
          UNION ALL SELECT d.request_id, CASE d.trying WHEN 'RELEASE' THEN 'RELEASE_LATE' ELSE 'DELETION_LATE' END,
              d.trying_since
            FROM transfers.delivery d WHERE d.trying_since <= release_before
              AND (d.trying = 'REMOVAL' OR d.sent_at <= release_before AND transfers.looks_ready(d.id))
          UNION ALL SELECT r.id, 'FORM_CHANGED', s.changed_at
            FROM core.stored_file s JOIN transfers.signed_form g ON g.file_id = s.id
              JOIN transfers.request r ON r.pack_id = g.pack_id WHERE s.changed_at IS NOT NULL
          UNION ALL SELECT g.request_id, 'FORM_CHANGED', s.changed_at
            FROM core.stored_file s JOIN transfers.paper_form g ON g.file_id = s.id WHERE s.changed_at IS NOT NULL
          UNION ALL SELECT g.request_id, 'FORM_CHANGED', s.changed_at
            FROM core.stored_file s JOIN transfers.receipt g ON g.file_id = s.id WHERE s.changed_at IS NOT NULL
          -- Both wait on purpose while the practice is suspended.
          UNION ALL SELECT r.id, 'SENDING_LATE', r.sending_at FROM transfers.request r
            WHERE r.sending_next IS NOT NULL AND r.sending_at <= sending_before
              AND r.practice_id NOT IN (SELECT u.practice_id FROM suspended u)
          UNION ALL SELECT e.request_id, CASE WHEN e.is_trying THEN 'EMAIL_LATE' ELSE 'EMAIL_FAILED' END, e.since
            FROM email e
              JOIN transfers.request r ON r.id = e.request_id
            WHERE r.practice_id NOT IN (SELECT u.practice_id FROM suspended u)
              -- As the lists of the practice: when the first email never went, a reminder can have brought the link.
              AND NOT (e.template = 'REQUEST' AND e.state IN ('FAILED', 'NOT_TRIED') AND coalesce((
                SELECT o.email_state IN ('SENT', 'DELIVERED', 'DELAYED')
                FROM transfers.support_emails_about(e.request_id) o
                WHERE o.email_template = 'REQUEST_REMINDER' AND (e.id IS NULL OR o.email_id > e.id)
                  AND o.email_state IN ('SENT', 'DELIVERED', 'DELAYED', 'RETURNED', 'NO_MAILBOX', 'COMPLAINT')
                ORDER BY o.email_id DESC LIMIT 1), false)))
        SELECT r.id, r.reference, n.name, o.name, p.kind, min(p.since)
        FROM problem p JOIN transfers.request r ON r.id = p.request_id JOIN core.practice n ON n.id = r.practice_id
          LEFT JOIN transfers.directory_entry o ON o.id = r.entry_id
        WHERE core.is_platform()
        GROUP BY r.id, r.reference, n.name, o.name, p.kind
        ORDER BY min(p.since), r.id, p.kind LIMIT most $$;

-- The log of the Super Admin. Who it was is only an ID here. The Reference is null once the request is deleted.
CREATE FUNCTION transfers.support_openings(before_id uuid, most integer)
  RETURNS TABLE (found_id uuid, found_at timestamptz, found_by uuid, found_practice text, found_reference text)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT h.id, h.happened_at, h.actor_id, n.name, r.reference
        FROM core.history h LEFT JOIN core.practice n ON n.id::text = h.details ->> 'PRACTICE'
          LEFT JOIN transfers.request r ON r.id = h.subject_id
        WHERE core.is_platform() AND h.practice_id IS NULL AND h.type = 'SUPPORT_REQUEST_OPENED'
          AND (before_id IS NULL OR (h.happened_at, h.id) <
            (SELECT b.happened_at, b.id FROM core.history b
              WHERE b.id = before_id AND b.practice_id IS NULL AND b.type = 'SUPPORT_REQUEST_OPENED'))
        ORDER BY h.happened_at DESC, h.id DESC LIMIT most $$;

GRANT EXECUTE ON FUNCTION transfers.support_search, transfers.support_find, transfers.support_request,
  transfers.support_history, transfers.support_emails, transfers.support_files, transfers.support_problems,
  transfers.support_openings TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_support;
ALTER FUNCTION transfers.support_search OWNER TO filesacross_support;
ALTER FUNCTION transfers.support_find OWNER TO filesacross_support;
ALTER FUNCTION transfers.support_request OWNER TO filesacross_support;
ALTER FUNCTION transfers.support_history OWNER TO filesacross_support;
ALTER FUNCTION transfers.support_emails OWNER TO filesacross_support;
ALTER FUNCTION transfers.support_files OWNER TO filesacross_support;
ALTER FUNCTION transfers.support_problems OWNER TO filesacross_support;
ALTER FUNCTION transfers.support_openings OWNER TO filesacross_support;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_support;
