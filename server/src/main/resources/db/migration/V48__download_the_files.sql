-- People of a practice download what it received, one file at a time (FR-25, AD-7). Going back to the release before
-- is possible, and loses nothing: see "Going back to a release from before Story 4.7" in infra/README.md. But that
-- release gives a file no number, so the constraint below stops everything that it wants to release, and it fails on
-- an email of the new kind that still waits.

ALTER TABLE core.incoming_file
  -- Its place among those that were released together, from 1 on. It is part of the name under which it is saved and
  -- of what the History says, so it stays the same when another one of them is deleted.
  ADD COLUMN number integer CONSTRAINT incoming_file_number_check CHECK (number > 0),
  -- When somebody of the practice got a link to it for the first time. Nobody knows whether all of it arrived. Who it
  -- was, and how often, stands in the History.
  ADD COLUMN first_downloaded_at timestamptz;
-- The owner of the table sees no practice, so for this one change its rows aren't hidden from it.
ALTER TABLE core.incoming_file NO FORCE ROW LEVEL SECURITY;
UPDATE core.incoming_file f SET number = n.place
  FROM (SELECT id, row_number() OVER (PARTITION BY subject_id ORDER BY started_at, id) AS place
    FROM core.incoming_file WHERE passed_at IS NOT NULL) n
  WHERE n.id = f.id;
ALTER TABLE core.incoming_file FORCE ROW LEVEL SECURITY;
ALTER TABLE core.incoming_file
  ADD CONSTRAINT incoming_file_numbered_check CHECK ((number IS NOT NULL) = (passed_at IS NOT NULL)),
  ADD CONSTRAINT incoming_file_downloaded_check CHECK (first_downloaded_at IS NULL OR passed_at IS NOT NULL),
  ADD CONSTRAINT incoming_file_subject_id_number_key UNIQUE (subject_id, number);
GRANT UPDATE (number, first_downloaded_at) ON core.incoming_file TO filesacross_app;

-- As in V45, and what the practice was told about a file stays: its number, and when it was downloaded first. That
-- is written only while the practice has the file and no virus was found in it.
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
    RETURN NEW;
  END $$;

-- The email that tells the practice that new files are here. It goes to the Reply Inbox, whose address is read when it
-- leaves, and has no link. It is about the Delivery, so there is one for each. "email_sender_check" and
-- "email_about_files_no_link_check" of V45 and "email_grant_check" of V40 stay as they are.
ALTER TABLE core.email
  -- The list of V45, and RECORD_ARRIVED.
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
    'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED')),
  -- The list of V45, and RECORD_ARRIVED.
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
      'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED'))
      = (about_id IS NOT NULL)),
  -- The list of V43, and RECORD_ARRIVED.
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
        'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE',
        'LINK_ENDS_SOON', 'RECORD_ARRIVED')
      OR num_nonnulls(recipient, closed_link) = 0),
  -- The list of V45, and RECORD_ARRIVED.
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN',
        'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE', 'LINK_ENDS_SOON', 'RECORD_ARRIVED') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
        'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE', 'SENDING_RECEIPT',
        'SENDING_RECEIPT_INCOMPLETE') THEN 3
      ELSE 4 END);
CREATE UNIQUE INDEX email_one_arrival ON core.email (about_id) WHERE template = 'RECORD_ARRIVED';
