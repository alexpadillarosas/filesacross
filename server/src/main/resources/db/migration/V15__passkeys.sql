-- Passkeys, only for the Super Admin. Two of them, each used once, take the place of the password, the
-- authenticator app, the recovery codes and the remembered computers.

-- Set together with the end of the old way, and never taken back: from then on also the private
-- command gives only a link for passkeys.
ALTER TABLE core.person
  ADD COLUMN passkeys_only boolean NOT NULL DEFAULT false,
  ADD CONSTRAINT person_passkeys_only_check
    CHECK (NOT passkeys_only OR (practice_id IS NULL AND set_up_at IS NULL));
GRANT UPDATE (passkeys_only) ON core.person TO filesacross_app;
CREATE FUNCTION core.keep_passkeys_only() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    RAISE EXCEPTION 'A password never comes back'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'person_keeps_passkeys_only';
  END $$;
CREATE TRIGGER keep_passkeys_only BEFORE UPDATE OF passkeys_only ON core.person
  FOR EACH ROW WHEN (OLD.passkeys_only AND NOT NEW.passkeys_only)
  EXECUTE FUNCTION core.keep_passkeys_only();

CREATE TABLE core.passkey (
  id uuid PRIMARY KEY,
  person_id uuid NOT NULL,
  practice_id uuid DEFAULT core.current_practice() CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  -- What the person calls the device.
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 60 AND name = btrim(name)),
  -- Made by the device. Neither is a secret.
  credential_id bytea NOT NULL UNIQUE CHECK (length(credential_id) BETWEEN 1 AND 1023),
  public_key bytea NOT NULL CHECK (length(public_key) BETWEEN 1 AND 4000),
  -- Goes up with each use, unless the device doesn't count. Then it stays 0.
  counter bigint NOT NULL CHECK (counter >= 0),
  -- Whether the device can copy it to another one. That never changes.
  can_be_copied boolean NOT NULL,
  added_at timestamptz NOT NULL,
  -- It counts only from its first use on.
  first_used_at timestamptz CHECK (first_used_at >= added_at),
  last_used_at timestamptz CHECK (last_used_at >= first_used_at),
  CHECK ((first_used_at IS NULL) = (last_used_at IS NULL)),
  -- Nobody else has passkeys.
  CONSTRAINT passkey_only_super_admin CHECK (practice_id IS NULL),
  UNIQUE (id, practice_key),
  FOREIGN KEY (person_id, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE
);
CREATE INDEX ON core.passkey (person_id);

-- Random bytes that a device signs. Each works once, for one purpose, in the browser that asked.
CREATE TABLE core.passkey_challenge (
  -- The hash of what only that browser holds: its session, an opened link, or a cookie to sign in.
  holder_hash bytea PRIMARY KEY CHECK (length(holder_hash) = 32),
  practice_id uuid DEFAULT core.current_practice() CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  purpose text NOT NULL CHECK (purpose IN ('SIGN_IN', 'CONFIRM_ADD', 'CONFIRM_REMOVE', 'ADD', 'USE')),
  challenge bytea NOT NULL CHECK (length(challenge) = 32),
  -- The one to use or to remove.
  passkey_id uuid,
  -- The hash of the address of a visitor, so that nobody can fill this table.
  address_hash bytea CHECK (length(address_hash) = 32),
  expires_at timestamptz NOT NULL,
  CHECK ((purpose IN ('CONFIRM_REMOVE', 'USE')) = (passkey_id IS NOT NULL)),
  CHECK ((purpose = 'SIGN_IN') = (address_hash IS NOT NULL)),
  CONSTRAINT passkey_challenge_only_super_admin CHECK (practice_id IS NULL),
  FOREIGN KEY (passkey_id, practice_key) REFERENCES core.passkey (id, practice_key) ON DELETE CASCADE
);
CREATE INDEX ON core.passkey_challenge (passkey_id);
CREATE INDEX ON core.passkey_challenge (address_hash);
CREATE INDEX ON core.passkey_challenge (expires_at);

ALTER TABLE core.passkey ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.passkey
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));
ALTER TABLE core.passkey_challenge ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.passkey_challenge
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));

GRANT SELECT, INSERT, DELETE ON core.passkey, core.passkey_challenge TO filesacross_app;
GRANT UPDATE (counter, first_used_at, last_used_at) ON core.passkey TO filesacross_app;
GRANT UPDATE (purpose, challenge, passkey_id, address_hash, expires_at) ON core.passkey_challenge
  TO filesacross_app;

-- The passkey that opened a session. The session ends with it.
ALTER TABLE core.session
  ADD COLUMN passkey_id uuid,
  ADD FOREIGN KEY (passkey_id, practice_key) REFERENCES core.passkey (id, practice_key) ON DELETE CASCADE;
CREATE INDEX ON core.session (passkey_id);

-- A link of the private command that sets up two new passkeys, and never a password.
ALTER TABLE core.set_up_link
  ADD COLUMN passkeys boolean NOT NULL DEFAULT false,
  -- The hash of what the browser holds that opened it last. Only that one can go on.
  ADD COLUMN browser_hash bytea UNIQUE CHECK (length(browser_hash) = 32),
  ADD CONSTRAINT set_up_link_passkeys_check
    CHECK (CASE WHEN passkeys THEN practice_id IS NULL AND authenticator_secret IS NULL
      ELSE browser_hash IS NULL END);
GRANT UPDATE (browser_hash) ON core.set_up_link TO filesacross_app;

-- Four more emails that only tell the Super Admin what happened. The numbered constraints got their
-- names from PostgreSQL in V9: email_check6 says which emails are about a sign-in, email_check9 which
-- ones belong to no practice, and email_check10 which ones hold no link.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED')),
  DROP CONSTRAINT email_check6,
  ADD CONSTRAINT email_person_check CHECK ((template IN ('SIGN_IN_RESET', 'COLLEAGUE_RESET',
    'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED', 'PASSKEY_REMOVED',
    'PASSKEYS_COMPLETE', 'PASSKEY_COPIED')) = (person_id IS NOT NULL)),
  DROP CONSTRAINT email_check9,
  ADD CONSTRAINT email_platform_check CHECK (practice_id IS NOT NULL
    OR template IN ('SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED', 'PASSKEY_REMOVED',
    'PASSKEYS_COMPLETE', 'PASSKEY_COPIED')),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0 WHEN template = 'PRACTICE_CHANGED' THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED') THEN 3 ELSE 4 END),
  DROP CONSTRAINT email_check10,
  ADD CONSTRAINT email_link_check CHECK (template NOT IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET',
    'PASSWORD_CHANGED', 'PASSKEY_ADDED', 'PASSKEY_REMOVED',
    'PASSKEYS_COMPLETE', 'PASSKEY_COPIED') OR closed_link IS NULL),
  -- Only the Super Admin has passkeys.
  ADD CONSTRAINT email_passkey_check
    CHECK (template NOT IN ('PASSKEY_ADDED', 'PASSKEY_REMOVED',
    'PASSKEYS_COMPLETE', 'PASSKEY_COPIED') OR practice_id IS NULL);
