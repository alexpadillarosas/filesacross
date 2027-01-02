-- Files outside the database, and the form that a Patient signed (AD-7, AD-15). It only adds, so the
-- release before it works with it too, but only until somebody has signed or a FILE_CHANGED email waits:
-- that release knows neither of them. From then on, only this release or a newer one may run.

-- One file, which lies in a store of its own. Here stands what it must be, so that nobody can change it
-- there unnoticed. The row comes before the file and goes after it, so that no file is forgotten while
-- this database goes on. After a restore to an earlier moment, files that were made later are in the
-- store without a row (see "Restore the database" in infra/README.md).
CREATE TABLE core.stored_file (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  purpose text NOT NULL CONSTRAINT stored_file_purpose_check CHECK (purpose IN ('SIGNED_FORM')),
  -- Whatever the module of that purpose says, so no foreign key can check it.
  subject_id uuid NOT NULL,
  -- By chance, and only the store has it too.
  stored_name uuid NOT NULL UNIQUE,
  hash bytea NOT NULL CHECK (length(hash) = 32),
  size integer NOT NULL CHECK (size > 0),
  made_at timestamptz NOT NULL,
  -- STORING until the work that it belongs to has succeeded. REMOVING once it can't any more.
  state text NOT NULL DEFAULT 'STORING' CONSTRAINT stored_file_state_check
    CHECK (state IN ('STORING', 'STORED', 'REMOVING')),
  -- From then on it is removed. None for one that something belongs to.
  delete_at timestamptz,
  -- When somebody noticed that the store holds something else. None while it fits.
  changed_at timestamptz,
  -- When the store was last asked for it, only while it doesn't fit. It is asked rarely then.
  looked_at timestamptz,
  CHECK ((state = 'STORED') = (delete_at IS NULL)),
  CHECK (changed_at IS NULL OR state = 'STORED'),
  CHECK ((changed_at IS NULL) = (looked_at IS NULL)),
  UNIQUE (id, practice_id),
  UNIQUE (id, practice_key)
);
CREATE INDEX ON core.stored_file (practice_id, delete_at);
CREATE INDEX ON core.stored_file (subject_id, made_at);

-- At most one for each pack, however often somebody pressed. None ever changes.
CREATE TABLE transfers.signed_form (
  pack_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  file_id uuid NOT NULL UNIQUE,
  method text NOT NULL CONSTRAINT signed_form_method_check CHECK (method IN ('DRAWN', 'TYPED')),
  -- The version of the words that were signed. The file has them all.
  words integer NOT NULL CHECK (words > 0),
  -- As the file says it.
  signed_at timestamptz NOT NULL,
  FOREIGN KEY (pack_id, practice_id) REFERENCES transfers.signing_pack (id, practice_id) ON DELETE RESTRICT,
  FOREIGN KEY (file_id, practice_id) REFERENCES core.stored_file (id, practice_id) ON DELETE RESTRICT
);
CREATE INDEX ON transfers.signed_form (practice_id);

ALTER TABLE core.stored_file ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.stored_file USING (practice_id = core.current_practice());
ALTER TABLE transfers.signed_form ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.signed_form USING (practice_id = core.current_practice());

GRANT SELECT, INSERT, DELETE ON core.stored_file TO filesacross_app;
GRANT UPDATE (state, delete_at, changed_at, looked_at) ON core.stored_file TO filesacross_app;
GRANT SELECT, INSERT ON transfers.signed_form TO filesacross_app;

-- A visitor can also finish what the code was for. Then the session row stays as long as the grant, so
-- that a browser whose answer was lost can still hear that it worked. It opens nothing any more.
ALTER TABLE core.access_grant
  DROP CONSTRAINT access_grant_end_reason_check,
  ADD CONSTRAINT access_grant_end_reason_check CHECK (end_reason IN ('UNUSED', 'REPLACED', 'RETURNED',
    'TIMED_OUT', 'WRONG_ANSWERS', 'LEFT', 'OTHER_CODE', 'NOT_POSSIBLE', 'ACCESS_ENDED', 'SIGNED'));

-- An email can also tell the Super Admin that a stored file isn't what it was. As for changed details,
-- it has no link or code, and its reader is looked up only when it is sent.
ALTER TABLE core.email
  ADD COLUMN file_id uuid UNIQUE,
  ADD FOREIGN KEY (file_id, practice_key) REFERENCES core.stored_file (id, practice_key) ON DELETE CASCADE,
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED')),
  ADD CONSTRAINT email_file_check CHECK ((template = 'FILE_CHANGED') = (file_id IS NOT NULL)),
  ADD CONSTRAINT email_file_reader_check
    CHECK (template <> 'FILE_CHANGED' OR num_nonnulls(recipient, closed_link) = 0),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0 WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED') THEN 3 ELSE 4 END);
