-- Opening a Request from its link (AD-12, G-8, G-9): codes with a keyed hash, codes for an Upload Link,
-- wrong tries, the lock, visits and remembered browsers. The release before it can't run after this one,
-- because it writes codes with another hash.

-- The hash of a code is made with a secret key that is never in the database. All six digits could be
-- tried against any hash without one, also against a slow one. A hash from before can't be turned into a
-- new one, so those codes end here, and an email that waits for one goes with it. They are deleted, so
-- that they don't count for the limit of an hour, and another code can be asked for at once. The only
-- rows that stay say that an address can't get emails, because that is known only with the email. The
-- owner sees these rows only without FORCE.
ALTER TABLE core.access_code NO FORCE ROW LEVEL SECURITY;
ALTER TABLE core.email NO FORCE ROW LEVEL SECURITY;
DELETE FROM core.access_code c WHERE NOT EXISTS (
  SELECT FROM core.email e
  WHERE e.access_code_id = c.id AND e.report IN ('NO_MAILBOX', 'COMPLAINT'));
UPDATE core.access_code SET ended_at = coalesce(ended_at, now());
ALTER TABLE core.access_code
  DROP COLUMN code_hash,
  -- Without a hash, it is one from before.
  ADD COLUMN code_hash bytea CONSTRAINT access_code_hash_check CHECK (length(code_hash) = 32),
  ADD COLUMN key_version integer CONSTRAINT access_code_key_version_check CHECK (key_version > 0),
  ADD CONSTRAINT access_code_whole_hash_check
    CHECK (num_nonnulls(code_hash, key_version) IN (0, 2)),
  ADD CONSTRAINT access_code_works_only_with_hash_check
    CHECK (code_hash IS NOT NULL OR ended_at IS NOT NULL),
  -- A code belongs to an address of a practice, or to an Upload Link.
  ALTER reply_inbox_id DROP NOT NULL,
  ADD COLUMN grant_id uuid,
  ADD FOREIGN KEY (grant_id, practice_id) REFERENCES core.access_grant (id, practice_id) ON DELETE CASCADE,
  DROP CONSTRAINT access_code_purpose_check,
  ADD CONSTRAINT access_code_purpose_check CHECK (purpose IN ('CONFIRM_REPLY_INBOX', 'OPEN_LINK')),
  ADD CONSTRAINT access_code_subject_check CHECK (num_nonnulls(reply_inbox_id, grant_id) = 1
    AND (purpose = 'OPEN_LINK') = (grant_id IS NOT NULL));
CREATE INDEX ON core.access_code (grant_id, made_at);
ALTER TABLE core.access_code FORCE ROW LEVEL SECURITY;
ALTER TABLE core.email FORCE ROW LEVEL SECURITY;

-- The email with a code for an Upload Link. "email_check4" got its name from PostgreSQL in V6, and says
-- which emails are about a code.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE')),
  DROP CONSTRAINT email_check4,
  ADD CONSTRAINT email_access_code_check
    CHECK ((template IN ('REPLY_INBOX_CODE', 'UPLOAD_CODE')) = (access_code_id IS NOT NULL));

-- What only an Upload Link has.
ALTER TABLE core.access_grant
  -- After too many wrong tries, whoever made them. Nothing opens it until Staff unlock it.
  ADD COLUMN locked_at timestamptz,
  -- When Staff last did. Wrong tries from before don't count any more.
  ADD COLUMN unlocked_at timestamptz,
  -- Whoever asks for a code says which number they saw, so that a repeat sends nothing more.
  ADD COLUMN codes_sent integer NOT NULL DEFAULT 0 CONSTRAINT access_grant_codes_sent_check
    CHECK (codes_sent >= 0),
  ADD CONSTRAINT access_grant_only_upload_is_locked_check
    CHECK (purpose = 'UPLOAD' OR num_nonnulls(locked_at, unlocked_at) = 0 AND codes_sent = 0);
GRANT UPDATE (locked_at, unlocked_at, codes_sent) ON core.access_grant TO filesacross_app;

-- Every practice sees the address of an Old Practice, and nothing here may say who confirmed it or when.
-- So each confirmation has a random mark: when the same address is confirmed again after it was removed or
-- stopped, the mark is another one, and what was opened before counts for nothing.
ALTER TABLE transfers.directory_address ADD COLUMN mark uuid NOT NULL DEFAULT gen_random_uuid();
CREATE FUNCTION transfers.renew_address_mark() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    NEW.mark = gen_random_uuid();
    RETURN NEW;
  END $$;
CREATE TRIGGER renew_address_mark BEFORE UPDATE ON transfers.directory_address
  FOR EACH ROW EXECUTE FUNCTION transfers.renew_address_mark();

-- Browsers that have a link open. One browser can have several links open, and one link can be open in
-- several browsers, so this isn't core.visitor_session. The row goes when the visit ends.
CREATE TABLE core.link_visit (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  grant_id uuid NOT NULL,
  token_hash bytea NOT NULL CHECK (length(token_hash) = 32),
  -- What it stands on, such as one confirmation of an address. It counts only as long as that is the same.
  basis uuid NOT NULL,
  started_at timestamptz NOT NULL,
  -- Later with everything that the visitor does.
  ends_at timestamptz NOT NULL CHECK (ends_at > started_at),
  UNIQUE (grant_id, token_hash),
  FOREIGN KEY (grant_id, practice_id) REFERENCES core.access_grant (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON core.link_visit (practice_id, ends_at);

-- Browsers that open a link without a code, because somebody ticked that.
CREATE TABLE core.remembered_browser (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  grant_id uuid NOT NULL,
  token_hash bytea NOT NULL CHECK (length(token_hash) = 32),
  -- As above.
  basis uuid NOT NULL,
  made_at timestamptz NOT NULL,
  ends_at timestamptz NOT NULL CHECK (ends_at > made_at),
  UNIQUE (grant_id, token_hash),
  FOREIGN KEY (grant_id, practice_id) REFERENCES core.access_grant (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON core.remembered_browser (practice_id, ends_at);

-- Codes that somebody typed for a link. Each is written down as a wrong one before it is compared, and
-- goes when it was right. The browser and the network are only hashes, the second with a secret key.
CREATE TABLE core.link_try (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  grant_id uuid NOT NULL,
  browser_hash bytea NOT NULL CHECK (length(browser_hash) = 32),
  network_hash bytea NOT NULL CHECK (length(network_hash) = 32),
  made_at timestamptz NOT NULL,
  FOREIGN KEY (grant_id, practice_id) REFERENCES core.access_grant (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON core.link_try (grant_id, made_at);
CREATE INDEX ON core.link_try (practice_id, made_at);

-- The same tries once more, for all links of all practices together. It belongs to no practice.
-- The ID and the hash are the ones above, so whoever can read both tables finds the link of a try. The
-- application can't, except for its own practice. A row stays for twice the longest block.
CREATE TABLE core.network_try (
  id uuid PRIMARY KEY,
  network_hash bytea NOT NULL CHECK (length(network_hash) = 32),
  made_at timestamptz NOT NULL
);
CREATE INDEX ON core.network_try (network_hash, made_at);
CREATE INDEX ON core.network_try (made_at);

ALTER TABLE core.link_visit ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.link_visit USING (practice_id = core.current_practice());
ALTER TABLE core.remembered_browser ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.remembered_browser USING (practice_id = core.current_practice());
ALTER TABLE core.link_try ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.link_try USING (practice_id = core.current_practice());

GRANT SELECT, INSERT, DELETE ON core.link_visit, core.remembered_browser, core.link_try, core.network_try
  TO filesacross_app;
GRANT UPDATE (ends_at) ON core.link_visit TO filesacross_app;
GRANT UPDATE (ends_at) ON core.remembered_browser TO filesacross_app;

-- Suspending a practice stops what visitors have open and the codes that were sent, and nothing brings
-- them back afterwards. It runs with the rights of whoever suspends. Without the scope of the practice, the
-- rows would be hidden and stay without any error, so it takes that scope for itself. No server code
-- suspends yet. Story 6.2 does, and must be able to delete and change these rows.
CREATE FUNCTION core.end_link_visits() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    scope text := coalesce(current_setting('filesacross.practice', true), '');
  BEGIN
    PERFORM set_config('filesacross.practice', NEW.id::text, true);
    DELETE FROM core.link_visit WHERE practice_id = NEW.id;
    DELETE FROM core.remembered_browser WHERE practice_id = NEW.id;
    UPDATE core.access_code SET ended_at = now()
      WHERE practice_id = NEW.id AND purpose = 'OPEN_LINK' AND ended_at IS NULL;
    PERFORM set_config('filesacross.practice', scope, true);
    RETURN NULL;
  END $$;
CREATE TRIGGER end_link_visits AFTER UPDATE OF status ON core.practice
  FOR EACH ROW WHEN (NEW.status = 'SUSPENDED') EXECUTE FUNCTION core.end_link_visits();

-- A page that is loaded again knows only which grant it is about, which is no secret. See V4.
CREATE FUNCTION core.find_grant(wanted_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.access_grant WHERE id = wanted_id $$;
GRANT EXECUTE ON FUNCTION core.find_grant TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_grant OWNER TO filesacross_lookup;

-- The new code goes first too, however many other emails are due.
SET LOCAL ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION core.find_due_emails(at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.email
        WHERE state = 'WAITING' AND due_at <= at_moment
        ORDER BY template NOT IN ('REPLY_INBOX_CODE', 'UPLOAD_CODE', 'SIGN_IN_RESET', 'INVITATION'),
          due_at LIMIT 100 $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
