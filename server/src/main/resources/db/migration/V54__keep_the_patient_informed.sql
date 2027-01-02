-- A Patient, or whoever signed, hears by email that a Request left, arrived, has a problem or was withdrawn (FR-24).
-- No new table: what became of each stands in core.email, and who must be phoned in the table of V51.
-- One new column. Once an email has left, its address is deleted. But a mark as spam must stop exactly that address,
-- and nobody may hear the same twice there or more than ten times a day. So it keeps a keyed hash, from which nobody can
-- find out the address, as form_spam_report does. It goes with the email, which goes with its Request.
-- Going back to the release before is possible until the first such message was added. After that it isn't: that release
-- knows neither these emails nor these entries of the History.

-- The list of V50 each time, and the four.
ALTER TABLE core.email
  ADD COLUMN address_hash bytea CONSTRAINT email_address_hash_check CHECK (length(address_hash) = 32),
  ADD CONSTRAINT email_address_hash_kind_check CHECK ((address_hash IS NOT NULL)
    = (template IN ('PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN'))),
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
    'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
      'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'PAGE_CODE', 'PAGE_FORM_SIGNED',
      'DELIVERY_RECEIPT', 'DELIVERY_RECEIPT_COPY', 'FILES_DELETED_SOON',
      'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN'))
      = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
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
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
        'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE', 'SENDING_RECEIPT',
        'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT',
        'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN') THEN 3
      ELSE 4 END),
  DROP CONSTRAINT email_about_files_no_link_check,
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE',
    'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED', 'DELIVERY_RECEIPT',
    'PERSON_SENT', 'PERSON_ARRIVED', 'PERSON_PROBLEM', 'PERSON_WITHDRAWN')
    OR closed_link IS NULL);

-- How many went to one address in the last 24 hours. Each ID begins with the time.
CREATE INDEX email_to_person ON core.email (practice_id, address_hash, id) WHERE address_hash IS NOT NULL;

-- A Request that nobody signed can have been closed with such a message. Without these two, nothing of it could ever be
-- deleted. The list of V53, and PERSON_EMAILED and PERSON_NOT_EMAILED.
DROP POLICY disposal_only_unsigned ON core.history;
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'REQUEST_DEADLINE_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED',
      'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED',
      'PRIVATE_PERSON_NOT_BELIEVED', 'NOTE_DELETED', 'RECIPIENT_MERGED',
      'SIGNING_LINK_EMAILED', 'SIGNING_LINK_RETURNED',
      'CALL_AGAIN_CHOSEN', 'PERSON_TOLD',
      'FORM_PRINTED', 'PAPER_FORM_ATTACHED', 'PAPER_FORM_OPENED',
      'PERSON_EMAILED', 'PERSON_NOT_EMAILED')
    AND transfers.may_be_forgotten(subject_id));
