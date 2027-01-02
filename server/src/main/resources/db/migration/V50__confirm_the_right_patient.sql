-- Somebody of the practice confirms that all files belong to the right patient, and then every copy is deleted. What
-- nobody confirms is deleted when its time is over, after two warnings (FR-26, AD-4, AD-7). Going back to the release
-- before isn't possible any more after the first confirmation or warning: see "Going back to a release from before
-- Story 4.8" in infra/README.md.

-- The end that a warning named, with everything that was added for suspensions by then. After another suspension the
-- end is another one, so another warning is due. And when the last one was written: nothing is deleted less than a day
-- after it.
ALTER TABLE transfers.delivery
  ADD COLUMN first_warned_for timestamptz,
  ADD COLUMN last_warned_for timestamptz,
  ADD COLUMN last_warned_at timestamptz,
  ADD CONSTRAINT delivery_warned_check CHECK ((last_warned_for IS NULL) = (last_warned_at IS NULL)
    AND (released_at IS NOT NULL OR num_nonnulls(first_warned_for, last_warned_for) = 0));
GRANT UPDATE (first_warned_for, last_warned_for, last_warned_at) ON transfers.delivery TO filesacross_app;

-- As in V45, and of what was released only the three columns above can change. Whatever a later story adds stays too,
-- unless it says otherwise here.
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
-- practice has had it for long enough, so what was released before gets the whole standard time from today on. The
-- owner of the table sees no practice, so for this one change its rows aren't hidden from it.
ALTER TABLE core.incoming_file NO FORCE ROW LEVEL SECURITY;
UPDATE core.incoming_file SET delete_at = greatest(now(), passed_at) + interval '30 days' WHERE state = 'PASSED';
ALTER TABLE core.incoming_file FORCE ROW LEVEL SECURITY;
-- A release that doesn't know this would leave the old end, and the files would be overdue at once. Nobody can choose
-- less than 7 days, and with summer time those can be an hour shorter.
ALTER TABLE core.incoming_file
  ADD CONSTRAINT incoming_file_kept_check CHECK (state <> 'PASSED' OR delete_at >= passed_at + interval '150 hours');

-- The list of V45, and DELIVERY: that the files were the right ones, for both practices.
ALTER TABLE transfers.receipt
  DROP CONSTRAINT receipt_kind_check,
  ADD CONSTRAINT receipt_kind_check CHECK (kind IN ('SENDING', 'DELIVERY'));

-- The list of V43, and two for the files of one Delivery that were deleted: because somebody confirmed them, or because
-- nobody did.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN',
      'REQUEST_EXPIRED', 'FILES_CONFIRMED', 'FILES_NOT_COLLECTED'));

-- The receipt for whoever sent the files, from the practice, and its copy for the practice itself. And the warning that
-- files are about to be deleted. The last two go to the Reply Inbox, whose address is read when they leave. All three
-- are about the Delivery and have no link. "email_grant_check" of V40 stays as it is.
ALTER TABLE core.email
  -- The list of V48, and the three.
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
    'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY',
    'FILES_DELETED_SOON')),
  -- The list of V48, and the three.
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
      'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY',
      'FILES_DELETED_SOON'))
      = (about_id IS NOT NULL)),
  -- The list of V48, and the two for the Reply Inbox.
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
        'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE',
        'LINK_ENDS_SOON', 'RECORD_ARRIVED', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON')
      OR num_nonnulls(recipient, closed_link) = 0),
  -- The list of V45, and the one from the practice.
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FORM_TO_SIGN', 'FILES_GONE',
      'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'DELIVERY_RECEIPT')
      AND state = 'WAITING' THEN 2 ELSE 0 END),
  -- The list of V48, and the three.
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
        'SENDING_RECEIPT_INCOMPLETE', 'DELIVERY_RECEIPT') THEN 3
      ELSE 4 END),
  -- The list of V45, and the one from the practice.
  DROP CONSTRAINT email_about_files_no_link_check,
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE',
    'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'DELIVERY_RECEIPT') OR closed_link IS NULL);
CREATE UNIQUE INDEX email_one_about_end ON core.email (about_id, template)
  WHERE template IN ('DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON');
