-- Somebody of the practice confirms that all files belong to the right patient, and then every copy is deleted. What
-- nobody confirms is deleted when its time is over, after two warnings (FR-26, AD-4, AD-7). Going back to the release
-- before isn't possible any more after the first confirmation or warning: see "Going back to a release from before
-- Story 4.8" in infra/README.md.

-- The end that a warning named, with everything that was added for suspensions by then. After another suspension the
-- end is another one, so another warning is due. And when the last one was written: nothing is deleted less than a day
-- after it. Whether that one left is asked in core.email.
ALTER TABLE transfers.delivery
  ADD COLUMN first_warned_for timestamptz,
  ADD COLUMN last_warned_for timestamptz,
  ADD COLUMN last_warned_at timestamptz,
  ADD CONSTRAINT delivery_warned_check CHECK ((last_warned_for IS NULL) = (last_warned_at IS NULL)
    AND (released_at IS NOT NULL OR num_nonnulls(first_warned_for, last_warned_for) = 0));
GRANT UPDATE (first_warned_for, last_warned_for, last_warned_at) ON transfers.delivery TO filesacross_app;

-- As in V45, and of what was released only the three columns above can change. Whatever a later story adds stays too,
-- unless it says otherwise here. The last warning never gets older, because that would bring a deletion forward.
CREATE OR REPLACE FUNCTION transfers.check_delivery() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    warnings text[] := ARRAY['first_warned_for', 'last_warned_for', 'last_warned_at'];
  BEGIN
    IF OLD.released_at IS NOT NULL AND (TG_OP = 'DELETE'
        OR to_jsonb(NEW) - warnings IS DISTINCT FROM to_jsonb(OLD) - warnings) THEN
      RAISE EXCEPTION 'What was released stays as it is'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_released_stays';
    END IF;
    IF TG_OP = 'UPDATE' AND OLD.last_warned_at IS NOT NULL
        AND (NEW.last_warned_at IS NULL OR NEW.last_warned_at < OLD.last_warned_at) THEN
      RAISE EXCEPTION 'A warning never gets older'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_last_warning_stays';
    END IF;
    IF OLD.state <> 'DRAFT' AND (TG_OP = 'DELETE' OR CASE NEW.state
        WHEN 'DRAFT' THEN NEW.returned_why IS NULL
        ELSE (NEW.kind, NEW.sender_name, NEW.press, NEW.sent_at)
          IS DISTINCT FROM (OLD.kind, OLD.sender_name, OLD.press, OLD.sent_at) END) THEN
      RAISE EXCEPTION 'What was sent stays as it is'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_sent_stays';
    END IF;
    IF OLD.state = 'DRAFT' AND TG_OP = 'UPDATE' AND NEW.released_at IS NOT NULL THEN
      RAISE EXCEPTION 'Only what was sent is released'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_sent_first';
    END IF;
    RETURN CASE TG_OP WHEN 'DELETE' THEN OLD ELSE NEW END;
  END $$;

-- Until now, "delete_at" of a released file was the end of its time to be sent and checked. From now on it is when the
-- practice has had it for long enough, so what was released before gets the whole standard time from today on. Every
-- suspension since its release is added to that again, also one that is over, so some stay even longer. The owner of
-- the table sees no practice, so for this one change its rows aren't hidden from it.
ALTER TABLE core.incoming_file NO FORCE ROW LEVEL SECURITY;
UPDATE core.incoming_file SET delete_at = greatest(now(), passed_at) + interval '30 days' WHERE state = 'PASSED';
ALTER TABLE core.incoming_file FORCE ROW LEVEL SECURITY;

-- As in V48, and the end of a released file is another one than that of the upload, and then it stays. An earlier
-- release would leave the old one, and the files would be deleted far too early. So it can't release any.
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
    IF OLD.state = 'CLEARED' AND NEW.state = 'PASSED' AND NEW.delete_at IS NOT DISTINCT FROM OLD.delete_at THEN
      RAISE EXCEPTION 'A released file gets an end of its own'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_new_end';
    END IF;
    IF OLD.state = 'PASSED'
        AND (NEW.delete_at, NEW.passed_at) IS DISTINCT FROM (OLD.delete_at, OLD.passed_at) THEN
      RAISE EXCEPTION 'What the practice has keeps its end'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_same_end';
    END IF;
    RETURN NEW;
  END $$;

-- The list of V45, and DELIVERY: that the files were the right ones, for both practices.
ALTER TABLE transfers.receipt
  DROP CONSTRAINT receipt_kind_check,
  ADD CONSTRAINT receipt_kind_check CHECK (kind IN ('SENDING', 'DELIVERY'));

-- The list of V47, and two for the files of one Delivery that were deleted: because somebody confirmed them, or because
-- nobody did.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN',
      'REQUEST_EXPIRED', 'REQUEST_REOPENED', 'FILES_CONFIRMED', 'FILES_NOT_COLLECTED'));

-- The receipt for whoever sent the files, from the practice, and its copy for the practice itself. And the warning that
-- files are about to be deleted. The last two go to the Reply Inbox, whose address is read when they leave. All three
-- are about the Delivery and have no link. "email_grant_check" of V40 stays as it is.
ALTER TABLE core.email
  -- The list of V49, and the three.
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
    'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON')),
  -- The list of V49, and the three.
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
      'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'PAGE_CODE', 'PAGE_FORM_SIGNED',
      'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON'))
      = (about_id IS NOT NULL)),
  -- The list of V48, and the two for the Reply Inbox.
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
        'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE',
        'LINK_ENDS_SOON', 'RECORD_ARRIVED', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON')
      OR num_nonnulls(recipient, closed_link) = 0),
  -- The list of V49, and the one from the practice.
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FORM_TO_SIGN', 'FILES_GONE',
      'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT')
      AND state = 'WAITING' THEN 2 ELSE 0 END),
  -- The list of V49, and the three.
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN',
        'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE', 'LINK_ENDS_SOON', 'RECORD_ARRIVED',
        'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
        'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE', 'SENDING_RECEIPT',
        'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT') THEN 3
      ELSE 4 END),
  -- The list of V49, and the one from the practice.
  DROP CONSTRAINT email_about_files_no_link_check,
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE',
    'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT') OR closed_link IS NULL);
-- There can be several warnings about one Delivery, because those that left stay until the Request goes.
CREATE UNIQUE INDEX email_one_about_end ON core.email (about_id, template)
  WHERE template IN ('DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY');

-- The list of V45, and END_LATE: files that the practice still has although their time is over.
ALTER TABLE core.scan_alert
  DROP CONSTRAINT scan_alert_kind_check,
  ADD CONSTRAINT scan_alert_kind_check CHECK (kind IN ('SCAN_LATE', 'CHECK_LATE', 'REMOVAL_LATE',
    'RELEASE_LATE', 'COPY_REMOVAL_LATE', 'FILE_EXCHANGED', 'VIRUS_AFTER_RELEASE', 'RECORD_MISSING', 'END_LATE'));
-- What crosses practices: see V4. How many of them there are, of practices that aren't suspended. Every suspension
-- since the release counts in full, so this never says it too early. Files that only wait until a last warning has
-- left aren't late: for that, the program keeps them for up to 7 days.
GRANT SELECT (last_warned_at) ON transfers.delivery TO filesacross_lookup;
GRANT SELECT (about_id) ON core.email TO filesacross_lookup;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
CREATE FUNCTION transfers.count_late_ends(ended_before timestamptz) RETURNS bigint
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT count(*) FROM (
          SELECT d.id, d.last_warned_at, f.delete_at + coalesce((
              SELECT sum(s.ended_at - greatest(s.started_at, d.released_at)) FROM core.practice_stop s
              WHERE s.practice_id = f.practice_id AND s.kind = 'SUSPENDED' AND s.ended_at > d.released_at),
            interval '0') AS ends_at
          FROM core.incoming_file f JOIN transfers.delivery d ON d.id = f.subject_id
          WHERE f.state = 'PASSED' AND f.delete_at <= ended_before AND NOT EXISTS (
            SELECT FROM core.practice_stop s
            WHERE s.practice_id = f.practice_id AND s.kind = 'SUSPENDED' AND s.ended_at IS NULL)) one
        WHERE greatest(ends_at, last_warned_at + interval '24 hours') <= ended_before
          AND (ends_at <= ended_before - interval '7 days' OR NOT EXISTS (SELECT FROM core.email e
            WHERE e.about_id = one.id AND e.template = 'FILES_DELETED_SOON' AND e.state = 'WAITING')) $$;
REVOKE EXECUTE ON FUNCTION transfers.count_late_ends FROM PUBLIC;
GRANT EXECUTE ON FUNCTION transfers.count_late_ends TO filesacross_app;
ALTER FUNCTION transfers.count_late_ends OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
