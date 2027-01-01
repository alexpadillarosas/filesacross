-- A form can also be signed with a link that Staff email to whoever signs. Going back to the release before
-- is possible only until the first form was emailed: that release doesn't know the purpose, the device or the
-- kind of email, and fails on them. From then on, only this release or a newer one may run.

-- Such a link lives beside a code on a screen, and the first signature ends both. So there is one of each at
-- most for one form, and no longer one for both together.
DROP INDEX core.access_grant_live;
CREATE UNIQUE INDEX access_grant_live ON core.access_grant (subject_id)
  WHERE ended_at IS NULL AND purpose <> 'SIGN_BY_EMAIL';
CREATE UNIQUE INDEX access_grant_live_by_email ON core.access_grant (subject_id)
  WHERE ended_at IS NULL AND purpose = 'SIGN_BY_EMAIL';

-- What was emailed, and to which address. The address stands nowhere else, and it goes with the form. Nobody
-- who helps a practice sees it, so no policy opens the table for them.
CREATE TABLE transfers.form_email (
  -- Of the link in it. A new email has a new one.
  grant_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  pack_id uuid NOT NULL,
  address text NOT NULL CONSTRAINT form_email_address_check
    CHECK (length(address) <= 254 AND address = lower(address) AND address ~ '^[^@\s]+@[^@\s]+$'),
  sent_by uuid NOT NULL,
  made_at timestamptz NOT NULL,
  -- The last day on which the link works, as the email says it.
  last_day date NOT NULL,
  -- Whoever signs or the patient's own address is another one since then, so this one isn't offered again.
  is_outdated boolean NOT NULL DEFAULT false,
  -- What is known to have gone wrong with it. The link works all the same.
  problem text CONSTRAINT form_email_problem_check
    CHECK (problem IN ('FAILED', 'UNCLEAR', 'TOO_LATE', 'MARKED_BEFORE', 'NOT_TRIED', 'RETURNED', 'NO_MAILBOX', 'COMPLAINT')),
  problem_at timestamptz,
  CONSTRAINT form_email_problem_whole_check CHECK ((problem IS NULL) = (problem_at IS NULL)),
  FOREIGN KEY (pack_id, practice_id) REFERENCES transfers.signing_pack (id, practice_id) ON DELETE RESTRICT,
  FOREIGN KEY (grant_id, practice_key) REFERENCES core.access_grant (id, practice_key) ON DELETE CASCADE,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (sent_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.form_email (practice_id, made_at);
CREATE INDEX ON transfers.form_email (practice_id, address, made_at);
CREATE INDEX ON transfers.form_email (pack_id);
CREATE INDEX ON transfers.form_email (sent_by);
ALTER TABLE transfers.form_email ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.form_email USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.form_email TO filesacross_app;
GRANT UPDATE (problem, problem_at, is_outdated) ON transfers.form_email TO filesacross_app;

-- Where somebody marked a form from the practice as spam. No other one goes there, also when the form was
-- deleted long ago. So it says only that there is such an address, by a hash that needs a key, and it goes only
-- with the practice. Nobody who helps a practice sees it, as above.
CREATE TABLE transfers.form_spam_report (
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  address_hash bytea NOT NULL CONSTRAINT form_spam_report_hash_check CHECK (length(address_hash) = 32),
  reported_at timestamptz NOT NULL,
  PRIMARY KEY (practice_id, address_hash)
);
ALTER TABLE transfers.form_spam_report ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.form_spam_report USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.form_spam_report TO filesacross_app;

-- The lists that later stories repeat stand together below. Each says which one it copies.

ALTER TABLE core.access_grant
  -- The list of V23, and SIGN_BY_EMAIL.
  DROP CONSTRAINT access_grant_purpose_check,
  ADD CONSTRAINT access_grant_purpose_check
    CHECK (purpose IN ('SIGN_ON_TABLET', 'SIGN_ON_PHONE', 'UPLOAD', 'SIGN_BY_EMAIL')),
  -- The list of V17, and CHANGED.
  DROP CONSTRAINT access_grant_end_reason_check,
  ADD CONSTRAINT access_grant_end_reason_check CHECK (end_reason IN ('UNUSED', 'REPLACED', 'RETURNED',
    'TIMED_OUT', 'WRONG_ANSWERS', 'LEFT', 'OTHER_CODE', 'NOT_POSSIBLE', 'ACCESS_ENDED', 'SIGNED', 'CHANGED'));

-- The list of V18, and EMAIL.
ALTER TABLE transfers.signed_form
  DROP CONSTRAINT signed_form_device_check,
  ADD CONSTRAINT signed_form_device_check CHECK (device IN ('TABLET', 'PHONE', 'EMAIL'));

-- The email is about what is signed, and has a grant. Unlike that of a Request, it has its link with it,
-- encrypted, because nothing makes the link again.
ALTER TABLE core.email
  -- The list of V38, and FORM_TO_SIGN.
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN')),
  -- The list of V38, and FORM_TO_SIGN.
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN')) = (about_id IS NOT NULL)),
  -- The list of V36, and FORM_TO_SIGN.
  DROP CONSTRAINT email_grant_check,
  ADD CONSTRAINT email_grant_check
    CHECK ((template IN ('REQUEST', 'REQUEST_REMINDER', 'FORM_TO_SIGN')) = (grant_id IS NOT NULL)),
  -- The list of V38, and FORM_TO_SIGN.
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FORM_TO_SIGN')
      AND state = 'WAITING' THEN 2 ELSE 0 END);
-- As "email_one_request_for_a_grant" of V36.
CREATE UNIQUE INDEX email_one_form_for_a_grant ON core.email (grant_id) WHERE template = 'FORM_TO_SIGN';
-- These stay as they are: "email_no_link_waits_check" of V36, which doesn't name FORM_TO_SIGN because its link
-- waits, "email_waiting_check" of V38, where it is one of those with all four parts, and core.find_due_emails of
-- V36, where it stands with REQUEST.

-- The list of V35, and SIGNING_LINK_EMAILED and SIGNING_LINK_RETURNED.
DROP POLICY disposal_only_unsigned ON core.history;
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'REQUEST_DEADLINE_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED',
      'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED',
      'PRIVATE_PERSON_NOT_BELIEVED', 'NOTE_DELETED', 'RECIPIENT_MERGED',
      'SIGNING_LINK_EMAILED', 'SIGNING_LINK_RETURNED')
    AND transfers.may_be_forgotten(subject_id));
