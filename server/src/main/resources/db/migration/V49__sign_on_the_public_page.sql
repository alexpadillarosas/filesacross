-- Somebody confirms an email address with a code and signs the form on the public page of a practice (AD-12,
-- AD-15). Going back to the release before is possible until the first form was signed on a public page, and not
-- after it: that release fails on a SigningPack that nobody of the practice prepared, and on a Request without an
-- entry of the Directory. Public pages are off in production, so nothing is signed there.

-- Codes that strangers asked for or typed, only to count them. It belongs to no practice, because an address and a
-- network are counted over all pages. All are only hashes with a key of the server, also the page, and they go after
-- 24 hours: one address gets so many codes a day.
CREATE TABLE core.page_try (
  id uuid PRIMARY KEY,
  what text NOT NULL CONSTRAINT page_try_what_check CHECK (what IN ('ASK', 'CODE')),
  -- Of the address without what stands between a "+" and the @, because that is the same mailbox. Only of a code that
  -- was really sent. Whoever asks for more than an address can get uses up none of its own.
  address_hash bytea CHECK (length(address_hash) = 32),
  browser_hash bytea NOT NULL CHECK (length(browser_hash) = 32),
  network_hash bytea NOT NULL CHECK (length(network_hash) = 32),
  -- Only IPv6 has one: one customer of an internet company can have thousands of networks in it.
  wide_network_hash bytea CHECK (length(wide_network_hash) = 32),
  page_hash bytea NOT NULL CHECK (length(page_hash) = 32),
  made_at timestamptz NOT NULL,
  CONSTRAINT page_try_address_check CHECK (what = 'ASK' OR address_hash IS NULL)
);
CREATE INDEX ON core.page_try (address_hash, made_at) WHERE address_hash IS NOT NULL;
CREATE INDEX ON core.page_try (browser_hash, made_at);
CREATE INDEX ON core.page_try (network_hash, made_at);
CREATE INDEX ON core.page_try (wide_network_hash, made_at) WHERE wide_network_hash IS NOT NULL;
CREATE INDEX ON core.page_try (page_hash, made_at);
CREATE INDEX ON core.page_try (made_at);
GRANT SELECT, INSERT, DELETE ON core.page_try TO filesacross_app;

-- A code for one address, one form and one visit of the page. The visit can go first, so no foreign key checks it,
-- and its ID is never given again. The address stands only in the email that brings the code.
CREATE TABLE core.page_code (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  visit_id uuid NOT NULL,
  -- The page makes it up for each form that somebody begins.
  form_id uuid NOT NULL,
  address_hash bytea NOT NULL CHECK (length(address_hash) = 32),
  code_hash bytea NOT NULL CHECK (length(code_hash) = 32),
  key_version integer NOT NULL CHECK (key_version > 0),
  made_at timestamptz NOT NULL,
  ends_at timestamptz NOT NULL CHECK (ends_at > made_at),
  -- From then on it is worth nothing: it was used, another one of this form was, or nobody ever got it.
  ended_at timestamptz
);
CREATE INDEX ON core.page_code (visit_id, form_id);
CREATE INDEX ON core.page_code (practice_id, ends_at);

-- Whoever typed the right code can sign this one form with this one address, once, in the same visit.
CREATE TABLE core.page_confirmation (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  visit_id uuid NOT NULL,
  form_id uuid NOT NULL,
  address_hash bytea NOT NULL CHECK (length(address_hash) = 32),
  -- The code that confirmed it, so that whoever lost the answer can type it again. The code itself goes before.
  code_id uuid NOT NULL,
  code_hash bytea NOT NULL CHECK (length(code_hash) = 32),
  key_version integer NOT NULL CHECK (key_version > 0),
  -- The ID that the SigningPack will have. So whoever tries again after a crash signs the same one.
  pack_id uuid NOT NULL UNIQUE,
  confirmed_at timestamptz NOT NULL,
  used_at timestamptz CHECK (used_at >= confirmed_at),
  -- Of the form that was signed with it. So whoever sends another one later hears that the first one counts.
  signed_fingerprint text CHECK (length(signed_fingerprint) BETWEEN 1 AND 200),
  CONSTRAINT page_confirmation_signed_check CHECK ((used_at IS NULL) = (signed_fingerprint IS NULL))
);
CREATE INDEX ON core.page_confirmation (visit_id, form_id);
CREATE INDEX ON core.page_confirmation (practice_id, confirmed_at);

-- Nobody who helps a practice sees either, so no policy opens them for that.
ALTER TABLE core.page_code ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.page_code USING (practice_id = core.current_practice());
ALTER TABLE core.page_confirmation ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.page_confirmation USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, DELETE, UPDATE (ends_at, ended_at) ON core.page_code TO filesacross_app;
GRANT SELECT, INSERT, DELETE, UPDATE (used_at, signed_fingerprint) ON core.page_confirmation TO filesacross_app;

-- What is over or used up stays so, whoever writes it.
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF ends_at ON core.page_code
  FOR EACH ROW WHEN (NEW.ends_at > OLD.ends_at) EXECUTE FUNCTION core.refuse_later_end();
CREATE FUNCTION core.refuse_use_undone() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    RAISE EXCEPTION 'What was used or is over stays so'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'use_never_undone';
  END $$;
CREATE TRIGGER refuse_use_undone BEFORE UPDATE OF ended_at ON core.page_code
  FOR EACH ROW WHEN (OLD.ended_at IS NOT NULL AND NEW.ended_at IS DISTINCT FROM OLD.ended_at)
  EXECUTE FUNCTION core.refuse_use_undone();
CREATE TRIGGER refuse_use_undone BEFORE UPDATE OF used_at, signed_fingerprint ON core.page_confirmation
  FOR EACH ROW WHEN (OLD.used_at IS NOT NULL
    AND (NEW.used_at, NEW.signed_fingerprint) IS DISTINCT FROM (OLD.used_at, OLD.signed_fingerprint))
  EXECUTE FUNCTION core.refuse_use_undone();

-- Nobody of the practice prepared what was signed on its public page, so it has its signature from the beginning.
ALTER TABLE transfers.signing_pack
  ALTER COLUMN prepared_by DROP NOT NULL,
  ADD CONSTRAINT signing_pack_prepared_or_signed_check CHECK (prepared_by IS NOT NULL OR signed_at IS NOT NULL);

-- An Old Practice as a Patient wrote it on the public page. It is no entry of the Directory, because that belongs to
-- all practices, and a stranger's words would be shown to all of them. A stranger chooses what its ID comes from, so
-- it counts only together with its SigningPack. Nobody who helps a practice sees it, so no policy opens it for them.
CREATE TABLE transfers.typed_recipient (
  pack_id uuid NOT NULL,
  -- The Signed Form names it with this.
  id uuid NOT NULL,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  suburb text NOT NULL CHECK (length(suburb) BETWEEN 1 AND 200 AND suburb = btrim(suburb)),
  -- What is searched, as in the Directory.
  name_words text NOT NULL GENERATED ALWAYS AS (transfers.words_of(name)) STORED CHECK (length(name_words) <= 200),
  PRIMARY KEY (pack_id, id),
  UNIQUE (pack_id, id, practice_id),
  FOREIGN KEY (pack_id, practice_id) REFERENCES transfers.signing_pack (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON transfers.typed_recipient (practice_id);
ALTER TABLE transfers.typed_recipient ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.typed_recipient USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.typed_recipient TO filesacross_app;

-- Without an entry, a Request can only wait for Staff or be over. So whoever writes it, it is never ready to be sent.
-- "check_moved_request" of V35 never lets it get an entry. The story in which Staff find the entry (7.5) adds that.
ALTER TABLE transfers.request
  ALTER COLUMN entry_id DROP NOT NULL,
  ADD COLUMN typed_id uuid,
  ADD FOREIGN KEY (pack_id, typed_id, practice_id) REFERENCES transfers.typed_recipient (pack_id, id, practice_id)
    ON DELETE RESTRICT,
  ADD CONSTRAINT request_recipient_check CHECK (entry_id IS NOT NULL
    OR typed_id IS NOT NULL AND status IN ('NEW_FROM_WEBSITE', 'COMPLETE', 'CLOSED'));
-- As "request_once_in_pack" of V12.
CREATE UNIQUE INDEX request_typed_once_in_pack ON transfers.request (pack_id, typed_id) WHERE status <> 'CLOSED';

-- The list of V40, and PUBLIC_PAGE.
ALTER TABLE transfers.signed_form
  DROP CONSTRAINT signed_form_device_check,
  ADD CONSTRAINT signed_form_device_check CHECK (device IN ('TABLET', 'PHONE', 'EMAIL', 'PUBLIC_PAGE'));

-- The code comes from us, and the other one from the practice. Neither has a link, so "email_grant_check" of V40 stays
-- as it is. So does "email_about_reader_check" of V48, because both have an address of their own.
ALTER TABLE core.email
  -- The list of V48, and the two.
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
    'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'PAGE_CODE', 'PAGE_FORM_SIGNED')),
  -- The list of V48, and the two.
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
      'SENDING_RECEIPT_INCOMPLETE', 'RECORD_ARRIVED', 'PAGE_CODE', 'PAGE_FORM_SIGNED'))
      = (about_id IS NOT NULL)),
  -- The list of V45, and PAGE_FORM_SIGNED.
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FORM_TO_SIGN', 'FILES_GONE',
      'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED')
      AND state = 'WAITING' THEN 2 ELSE 0 END),
  -- The list of V48, and PAGE_FORM_SIGNED. PAGE_CODE is one of those with all four parts.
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
        'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED') THEN 3
      ELSE 4 END),
  -- The list of V45, and PAGE_FORM_SIGNED.
  DROP CONSTRAINT email_about_files_no_link_check,
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE',
    'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE', 'PAGE_FORM_SIGNED') OR closed_link IS NULL);
-- However often somebody presses "Sign".
CREATE UNIQUE INDEX email_one_page_form_signed ON core.email (about_id) WHERE template = 'PAGE_FORM_SIGNED';

-- As in V36, and the codes of strangers come after those four and before everything else.
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
SET ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION core.find_due_emails(at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.email
        WHERE state = 'WAITING' AND due_at <= at_moment
        ORDER BY template NOT IN ('REPLY_INBOX_CODE', 'UPLOAD_CODE', 'SIGN_IN_RESET', 'INVITATION'),
          template <> 'PAGE_CODE', template = 'REQUEST_REMINDER', due_at LIMIT 100 $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
