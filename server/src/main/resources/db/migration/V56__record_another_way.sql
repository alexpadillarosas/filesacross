-- Staff record that a Record arrived another way. That completes its Request and ends its link, and the Old Practice
-- hears that nothing more is needed. Going back to the release before isn't possible any more after the first one, and
-- the new log-one must be on the server before this release: see "Going back to a release from before Story 5.7" in
-- infra/README.md.

-- How it arrived the last time, and when that was recorded. Both stay when more files are asked for afterwards, so each
-- Request counts once. It was completed this way when it is Complete and "arrived_at" is the moment of that.
ALTER TABLE transfers.request
  ADD COLUMN arrived_by text
    CONSTRAINT request_arrived_by_check CHECK (arrived_by IN ('USB', 'PAPER', 'SECURE_MESSAGING', 'OTHER')),
  ADD COLUMN arrived_at timestamptz,
  ADD CONSTRAINT request_arrived_check CHECK ((arrived_by IS NULL) = (arrived_at IS NULL));
GRANT UPDATE (arrived_by, arrived_at) ON transfers.request TO filesacross_app;

-- The list of V50, and a Request whose Record arrived another way.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN',
      'REQUEST_EXPIRED', 'REQUEST_REOPENED', 'FILES_CONFIRMED', 'FILES_NOT_COLLECTED',
      'REQUEST_ARRIVED'));

-- The email that nothing more is needed. It is about the Request, as the one about its end, and has no link. All five
-- lists are those of V54, with this one added. "email_about_reader_check" of V50 stays, because it has a recipient.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'REQUEST_ARRIVED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
    'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'PAGE_CODE', 'PAGE_FORM_SIGNED',
    'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON',
    'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'REQUEST_ARRIVED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
      'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'PAGE_CODE', 'PAGE_FORM_SIGNED',
      'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON',
      'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN'))
      = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_ARRIVED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FORM_TO_SIGN', 'FILES_GONE',
      'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT',
      'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN')
      AND state = 'WAITING' THEN 2 ELSE 0 END),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN',
        'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE', 'LINK_ENDS_SOON', 'RECORD_ARRIVED',
        'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED', 'REQUEST_ARRIVED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
        'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE', 'SENDING_RECEIPT',
        'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT',
        'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN') THEN 3
      ELSE 4 END),
  DROP CONSTRAINT email_about_files_no_link_check,
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('REQUEST_ARRIVED', 'FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE',
    'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT',
    'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN')
    OR closed_link IS NULL);

-- What crosses practices: see V4. How many Records of one practice arrived another way, for each route. It says no more,
-- so nobody can find out which Requests these were (SM-1).
GRANT SELECT (arrived_by) ON transfers.request TO filesacross_lookup;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
CREATE FUNCTION transfers.count_arrivals(practice uuid) RETURNS TABLE (found_route text, found_count bigint)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT r.arrived_by, count(*) FROM transfers.request r
        WHERE r.practice_id = practice AND r.arrived_by IS NOT NULL GROUP BY r.arrived_by $$;
REVOKE EXECUTE ON FUNCTION transfers.count_arrivals FROM PUBLIC;
GRANT EXECUTE ON FUNCTION transfers.count_arrivals TO filesacross_app;
ALTER FUNCTION transfers.count_arrivals OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
