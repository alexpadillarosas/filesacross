-- Somebody of the practice says that files which it received belong to somebody else, or can't tell. From that moment
-- on nobody gets them, they are moved to a store that nobody can read, and after some days they are deleted. The Old
-- Practice is asked for the right ones (FR-27, AD-7). Going back to the release before is possible until the first
-- file was blocked: see "Going back to a release from before Story 4.10" in infra/README.md.

-- The name of a blocked file stays as long as the file, because its sender must know which one to replace.
ALTER TABLE core.incoming_file
  ADD COLUMN locked_at timestamptz,
  -- When it was in the store that nobody can read, and gone from the two others.
  ADD COLUMN moved_at timestamptz,
  -- When that is tried next.
  ADD COLUMN move_next_try timestamptz,
  -- The list of V45, and LOCKED. So are the next ones.
  DROP CONSTRAINT incoming_file_state_check,
  ADD CONSTRAINT incoming_file_state_check CHECK (state IN ('UPLOADING', 'SCANNING', 'CHECKING',
    'NEEDS_CONFIRMATION', 'CLEARED', 'PASSED', 'LOCKED', 'REMOVING')),
  ADD CONSTRAINT incoming_file_locked_check CHECK (
    CASE state WHEN 'LOCKED' THEN locked_at IS NOT NULL WHEN 'REMOVING' THEN true ELSE locked_at IS NULL END
    AND (locked_at IS NOT NULL OR moved_at IS NULL)
    AND (move_next_try IS NOT NULL) = (state = 'LOCKED' AND moved_at IS NULL)),
  DROP CONSTRAINT incoming_file_passed_check,
  ADD CONSTRAINT incoming_file_passed_check CHECK (CASE
    WHEN state IN ('PASSED', 'LOCKED') THEN passed_at IS NOT NULL
    WHEN state = 'REMOVING' THEN passed_at IS NOT NULL
      OR num_nonnulls(original_gone_at, virus_found_at, locked_at) = 0
    ELSE num_nonnulls(passed_at, original_gone_at, virus_found_at) = 0 END),
  DROP CONSTRAINT incoming_file_compared_state_check,
  ADD CONSTRAINT incoming_file_compared_state_check CHECK (purpose <> 'RECORD' OR CASE state
    WHEN 'CLEARED' THEN compared IS NOT NULL
    WHEN 'PASSED' THEN compared IS NOT NULL
    WHEN 'LOCKED' THEN compared IS NOT NULL
    WHEN 'NEEDS_CONFIRMATION' THEN compared IS NOT NULL AND compared <> 'MATCHED'
    WHEN 'REMOVING' THEN true
    ELSE compared IS NULL END),
  -- The list of V53, and LOCKED.
  DROP CONSTRAINT incoming_file_only_records_check,
  ADD CONSTRAINT incoming_file_only_records_check CHECK (purpose = 'RECORD'
    OR state NOT IN ('NEEDS_CONFIRMATION', 'PASSED', 'LOCKED') AND compared IS NULL);
CREATE INDEX ON core.incoming_file (move_next_try) WHERE move_next_try IS NOT NULL;
CREATE INDEX ON core.incoming_file (delete_at) WHERE state = 'LOCKED';
GRANT UPDATE (locked_at, moved_at, move_next_try) ON core.incoming_file TO filesacross_app;

-- As in V50, and what the practice has can be blocked, with an end of its own. There is no way back.
CREATE OR REPLACE FUNCTION core.check_incoming_file_steps() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'INSERT' THEN
      IF NEW.state <> 'UPLOADING' THEN
        RAISE EXCEPTION 'A file begins with its upload'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_steps';
      END IF;
      RETURN NEW;
    END IF;
    IF OLD.etag IS NOT NULL AND NEW.etag IS DISTINCT FROM OLD.etag THEN
      RAISE EXCEPTION 'A file that arrived stays the one that it is'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_same_object';
    END IF;
    IF NEW.compared IS DISTINCT FROM OLD.compared AND OLD.state <> 'CHECKING' THEN
      RAISE EXCEPTION 'What came of a comparison stays'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_same_result';
    END IF;
    -- In brackets, or the first THEN of the CASE would end the condition.
    IF NEW.state <> OLD.state AND NOT (CASE NEW.state
        WHEN 'SCANNING' THEN OLD.state = 'UPLOADING'
        WHEN 'CHECKING' THEN OLD.state = 'SCANNING'
        WHEN 'NEEDS_CONFIRMATION' THEN OLD.state = 'CHECKING'
          OR OLD.state = 'CLEARED' AND NEW.purpose = 'RECORD' AND NEW.compared IS NOT NULL
            AND NEW.compared <> 'MATCHED'
        WHEN 'CLEARED' THEN OLD.state = 'NEEDS_CONFIRMATION'
          OR OLD.state = 'CHECKING' AND (NEW.purpose <> 'RECORD' OR NEW.compared = 'MATCHED')
        WHEN 'PASSED' THEN OLD.state = 'CLEARED'
        WHEN 'LOCKED' THEN OLD.state = 'PASSED'
        ELSE NEW.state = 'REMOVING' END) THEN
      RAISE EXCEPTION 'A file goes from one check to the next'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_steps';
    END IF;
    IF OLD.number IS NOT NULL AND NEW.number IS DISTINCT FROM OLD.number THEN
      RAISE EXCEPTION 'A file keeps its number'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_same_number';
    END IF;
    IF NEW.first_downloaded_at IS DISTINCT FROM OLD.first_downloaded_at
        AND (OLD.first_downloaded_at IS NOT NULL OR OLD.state <> 'PASSED' OR NEW.state <> 'PASSED'
          OR NEW.virus_found_at IS NOT NULL) THEN
      RAISE EXCEPTION 'The first download is written once, while the practice has the file'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_first_download';
    END IF;
    IF OLD.state = 'CLEARED' AND NEW.state = 'PASSED' AND NEW.delete_at IS NOT DISTINCT FROM OLD.delete_at THEN
      RAISE EXCEPTION 'A released file gets an end of its own'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_new_end';
    END IF;
    IF OLD.passed_at IS NOT NULL AND NEW.passed_at IS DISTINCT FROM OLD.passed_at
        OR OLD.locked_at IS NOT NULL AND NEW.locked_at IS DISTINCT FROM OLD.locked_at
        OR OLD.passed_at IS NOT NULL AND NEW.delete_at IS DISTINCT FROM OLD.delete_at
          AND NOT (OLD.state = 'PASSED' AND NEW.state = 'LOCKED') THEN
      RAISE EXCEPTION 'What the practice has keeps its end'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_same_end';
    END IF;
    IF OLD.moved_at IS NOT NULL AND NEW.moved_at IS DISTINCT FROM OLD.moved_at THEN
      RAISE EXCEPTION 'A blocked file is moved away once'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_moved_once';
    END IF;
    RETURN NEW;
  END $$;

-- As in V45, and what was released can also be blocked.
CREATE OR REPLACE FUNCTION transfers.check_whole_release() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    about uuid;
    is_released boolean;
  BEGIN
    IF TG_TABLE_NAME = 'delivery' THEN
      about := NEW.id;
    ELSE
      about := NEW.subject_id;
    END IF;
    SELECT released_at IS NOT NULL INTO is_released FROM transfers.delivery WHERE id = about;
    IF EXISTS (SELECT FROM core.incoming_file WHERE subject_id = about AND purpose = 'RECORD'
          AND CASE WHEN is_released THEN state NOT IN ('PASSED', 'LOCKED', 'REMOVING')
            ELSE state IN ('PASSED', 'LOCKED') END)
        OR TG_TABLE_NAME = 'delivery' AND is_released
          AND NOT EXISTS (SELECT FROM core.incoming_file WHERE subject_id = about AND state = 'PASSED') THEN
      RAISE EXCEPTION 'All files of a delivery are released together with it'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_released_whole';
    END IF;
    RETURN NULL;
  END $$;

-- What crosses practices: see V4. As in V45, but a blocked file is ended only by what blocks files, and counts as late
-- when it is still there long after its end.
GRANT SELECT (locked_at, moved_at, move_next_try) ON core.incoming_file TO filesacross_lookup;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
SET ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION core.find_due_removals(at_moment timestamptz)
  RETURNS TABLE (found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT practice_id FROM (
          SELECT practice_id, delete_at AS due FROM core.incoming_file
            WHERE state NOT IN ('REMOVING', 'PASSED', 'LOCKED') AND delete_at <= at_moment
          UNION ALL
          SELECT practice_id, next_try FROM core.incoming_file
            WHERE state IN ('REMOVING', 'PASSED') AND next_try <= at_moment
          UNION ALL
          SELECT practice_id, started_at + interval '24 hours' FROM core.upload_start
            WHERE started_at <= at_moment - interval '24 hours') one
        GROUP BY practice_id ORDER BY min(due), practice_id $$;
CREATE OR REPLACE FUNCTION core.count_late_files(scan_before timestamptz, check_before timestamptz,
    removal_before timestamptz)
  RETURNS TABLE (found_kind text, found_count bigint)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT kind, count(*) FROM (
          SELECT 'SCAN_LATE' AS kind FROM core.incoming_file
            WHERE state = 'SCANNING' AND finished_at <= scan_before
          UNION ALL
          SELECT 'CHECK_LATE' FROM core.incoming_file
            WHERE state = 'CHECKING' AND checking_since <= check_before
          UNION ALL
          SELECT 'REMOVAL_LATE' FROM core.incoming_file
            WHERE state = 'REMOVING' AND coalesce(cancelled_at, removing_since) <= removal_before
              OR state = 'PASSED' AND original_gone_at IS NULL AND passed_at <= removal_before
              OR state = 'LOCKED' AND delete_at <= removal_before) one
        GROUP BY kind ORDER BY kind $$;
RESET ROLE;
-- The practices with a blocked file that must be moved, or whose end has come.
CREATE FUNCTION core.find_due_blocked_files(at_moment timestamptz)
  RETURNS TABLE (found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT practice_id FROM core.incoming_file
        WHERE state = 'LOCKED' AND (move_next_try <= at_moment OR delete_at <= at_moment)
        GROUP BY practice_id ORDER BY min(least(move_next_try, delete_at)), practice_id $$;
CREATE FUNCTION core.count_late_moves(blocked_before timestamptz) RETURNS bigint
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT count(*) FROM core.incoming_file
        WHERE state = 'LOCKED' AND moved_at IS NULL AND locked_at <= blocked_before $$;
REVOKE EXECUTE ON FUNCTION core.find_due_blocked_files, core.count_late_moves FROM PUBLIC;
GRANT EXECUTE ON FUNCTION core.find_due_blocked_files, core.count_late_moves TO filesacross_app;
ALTER FUNCTION core.find_due_blocked_files OWNER TO filesacross_lookup;
ALTER FUNCTION core.count_late_moves OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;

-- The list of V50, and LOCK_LATE.
ALTER TABLE core.scan_alert
  DROP CONSTRAINT scan_alert_kind_check,
  ADD CONSTRAINT scan_alert_kind_check CHECK (kind IN ('SCAN_LATE', 'CHECK_LATE', 'REMOVAL_LATE',
    'RELEASE_LATE', 'COPY_REMOVAL_LATE', 'FILE_EXCHANGED', 'VIRUS_AFTER_RELEASE', 'RECORD_MISSING', 'END_LATE',
    'LOCK_LATE'));

-- The list of V50, and FILE_BLOCKED: about the Request, and its mark is the file. And the list of V33 for the mark.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN',
      'REQUEST_EXPIRED', 'REQUEST_REOPENED', 'FILES_CONFIRMED', 'FILES_NOT_COLLECTED', 'FILE_BLOCKED')),
  DROP CONSTRAINT outside_entry_mark_check,
  ADD CONSTRAINT outside_entry_mark_check CHECK (
    (kind IN ('ADDRESS_STOPPED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN', 'FILE_BLOCKED'))
      = (mark IS NOT NULL));

-- Which confirmed address of the Old Practice the files came from: the "sent_mark" of the Request at the release. Only
-- that mailbox reads the name of a blocked file. Empty for what was released before, and then nobody reads it.
ALTER TABLE transfers.delivery
  ADD COLUMN came_mark uuid,
  ADD CONSTRAINT delivery_came_mark_check CHECK (came_mark IS NULL OR released_at IS NOT NULL);
GRANT UPDATE (came_mark) ON transfers.delivery TO filesacross_app;

-- That files were blocked. No name, date of birth, file name or free text, because it stays when the files are gone. It
-- goes with its Request, but never silently: the story that deletes finished Requests (6.16) must know when such an
-- event is finished (D-46, open). Nobody who helps a practice sees it, so no policy opens it for them.
CREATE TABLE transfers.files_blocked (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  -- A later kind can come without a person.
  why text NOT NULL CONSTRAINT files_blocked_why_check CHECK (why IN ('WRONG_PATIENT')),
  -- The last round that the practice had then. By its number, as in transfers.files_asked.
  after_round integer NOT NULL CHECK (after_round > 0),
  blocked_by uuid,
  blocked_at timestamptz NOT NULL,
  -- Made by the browser before its first try, so that the same press counts once, however often it comes.
  press uuid,
  -- For whom an email was written.
  told text[] NOT NULL CONSTRAINT files_blocked_told_check
    CHECK (told <@ ARRAY['OLD_PRACTICE', 'NEW_PRACTICE', 'SUPER_ADMIN']),
  CONSTRAINT files_blocked_person_check
    CHECK (num_nonnulls(blocked_by, press) = CASE why WHEN 'WRONG_PATIENT' THEN 2 ELSE 0 END),
  UNIQUE (request_id, press),
  UNIQUE (id, request_id, practice_id),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE RESTRICT,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (blocked_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.files_blocked (practice_id);
CREATE INDEX ON transfers.files_blocked (blocked_by);
ALTER TABLE transfers.files_blocked ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.files_blocked USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.files_blocked TO filesacross_app;
GRANT UPDATE (told) ON transfers.files_blocked TO filesacross_app;

-- What somebody said about each file that the practice had then, also about those that it kept.
CREATE TABLE transfers.blocked_file (
  event_id uuid NOT NULL,
  -- Its row in core.incoming_file goes with the file, and this one stays.
  file_id uuid NOT NULL,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  request_id uuid NOT NULL,
  delivery_id uuid NOT NULL,
  number integer NOT NULL CHECK (number > 0),
  answer text NOT NULL CONSTRAINT blocked_file_answer_check
    CHECK (answer IN ('THEIRS', 'SOMEONE_ELSE', 'CANT_TELL')),
  -- Only of one that was blocked.
  deleted_at timestamptz,
  CONSTRAINT blocked_file_deleted_check CHECK (answer <> 'THEIRS' OR deleted_at IS NULL),
  PRIMARY KEY (event_id, file_id),
  FOREIGN KEY (event_id, request_id, practice_id)
    REFERENCES transfers.files_blocked (id, request_id, practice_id) ON DELETE RESTRICT,
  FOREIGN KEY (delivery_id, request_id, practice_id)
    REFERENCES transfers.delivery (id, request_id, practice_id) ON DELETE RESTRICT
);
CREATE INDEX ON transfers.blocked_file (practice_id);
CREATE INDEX ON transfers.blocked_file (delivery_id);
CREATE UNIQUE INDEX blocked_file_once ON transfers.blocked_file (file_id) WHERE answer <> 'THEIRS';
ALTER TABLE transfers.blocked_file ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.blocked_file USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.blocked_file TO filesacross_app;
GRANT UPDATE (deleted_at) ON transfers.blocked_file TO filesacross_app;

-- That the right files are wanted for those that were blocked. It has no message, because the page names the files.
ALTER TABLE transfers.files_asked
  ADD COLUMN kind text NOT NULL DEFAULT 'MORE' CONSTRAINT files_asked_kind_check
    CHECK (kind IN ('MORE', 'REPLACEMENT')),
  ALTER COLUMN message DROP NOT NULL,
  ADD CONSTRAINT files_asked_no_message_check CHECK ((kind = 'REPLACEMENT') = (message IS NULL));

-- To the Old Practice, from the practice. To the practice and to the Super Admin, whose addresses are read when they
-- leave. None has a link, and each is about the event.
ALTER TABLE core.email
  -- The lists of V54, and the three.
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
    'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'PAGE_CODE', 'PAGE_FORM_SIGNED',
    'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON',
    'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN',
      'FILES_BLOCKED', 'FILES_BLOCKED_FOR_PRACTICE',
      'FILES_BLOCKED_FOR_SUPER_ADMIN')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
      'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'PAGE_CODE', 'PAGE_FORM_SIGNED',
      'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON',
      'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN',
      'FILES_BLOCKED', 'FILES_BLOCKED_FOR_PRACTICE',
      'FILES_BLOCKED_FOR_SUPER_ADMIN'))
      = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FORM_TO_SIGN', 'FILES_GONE',
      'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT',
      'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN', 'FILES_BLOCKED')
      AND state = 'WAITING' THEN 2 ELSE 0 END),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN',
        'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE', 'LINK_ENDS_SOON', 'RECORD_ARRIVED',
        'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON', 'FILES_BLOCKED_FOR_PRACTICE',
        'FILES_BLOCKED_FOR_SUPER_ADMIN') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
        'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE', 'SENDING_RECEIPT',
        'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT',
        'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN', 'FILES_BLOCKED') THEN 3
      ELSE 4 END),
  DROP CONSTRAINT email_about_files_no_link_check,
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE',
    'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT',
    'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN', 'FILES_BLOCKED')
    OR closed_link IS NULL),
  -- The list of V50, and the two without an address.
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
        'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE',
        'LINK_ENDS_SOON', 'RECORD_ARRIVED', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON',
        'FILES_BLOCKED_FOR_PRACTICE', 'FILES_BLOCKED_FOR_SUPER_ADMIN')
      OR num_nonnulls(recipient, closed_link) = 0);
