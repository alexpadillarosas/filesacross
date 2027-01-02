-- What a visitor may do with a code, and the form on the practice's tablet. It only adds, so the
-- release before it works with it too.

-- What a practice chose for itself. Only the settings that belong to its Practice Admins are read here,
-- and only within their range. Without a row, the value of the platform counts.
CREATE TABLE core.practice_setting (
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE,
  key text NOT NULL CHECK (key ~ '^[a-z][a-z.-]{2,59}$'),
  value integer NOT NULL,
  PRIMARY KEY (practice_id, key)
);

-- One visitor may do one thing with one subject (AD-12). It begins with a secret code, which opens it
-- once. The subject is whatever the module of that purpose says, so no foreign key can check it.
CREATE TABLE core.access_grant (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  purpose text NOT NULL CHECK (purpose IN ('SIGN_ON_TABLET')),
  subject_id uuid NOT NULL,
  token_hash bytea NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  made_by uuid NOT NULL,
  made_at timestamptz NOT NULL,
  -- Until then the code can be used. What it opened has the time of its session.
  expires_at timestamptz NOT NULL CHECK (expires_at > made_at),
  opened_at timestamptz,
  -- Answers to the question that comes first. Counted before they are compared, so that many at once
  -- are not one.
  tries integer NOT NULL DEFAULT 0 CHECK (tries >= 0),
  -- Of all of them, those that weren't right, for the History. The tries begin again when the question
  -- has another right answer, and these never do.
  wrong_answers integer NOT NULL DEFAULT 0 CHECK (wrong_answers >= 0),
  -- When the right answer came. Nothing private is shown before.
  confirmed_at timestamptz,
  ended_at timestamptz,
  end_reason text CHECK (end_reason IN ('UNUSED', 'REPLACED', 'RETURNED', 'TIMED_OUT', 'WRONG_ANSWERS',
    'LEFT', 'OTHER_CODE', 'NOT_POSSIBLE', 'ACCESS_ENDED')),
  CHECK ((ended_at IS NULL) = (end_reason IS NULL)),
  CHECK (confirmed_at IS NULL OR opened_at IS NOT NULL),
  UNIQUE (id, practice_id),
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (made_by, practice_key) REFERENCES core.person (id, practice_key)
);
-- A new one ends the last, whatever the device.
CREATE UNIQUE INDEX access_grant_live ON core.access_grant (subject_id) WHERE ended_at IS NULL;
CREATE INDEX ON core.access_grant (subject_id, made_at);
CREATE INDEX ON core.access_grant (practice_id, made_at);
CREATE INDEX ON core.access_grant (made_by);

-- The browser that opened it. The row goes when the grant ends.
CREATE TABLE core.visitor_session (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE,
  -- One browser, however many scan the code.
  grant_id uuid NOT NULL UNIQUE,
  token_hash bytea NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  started_at timestamptz NOT NULL,
  -- Later with everything that the visitor does, up to the longest time.
  ends_at timestamptz NOT NULL CHECK (ends_at > started_at),
  FOREIGN KEY (grant_id, practice_id) REFERENCES core.access_grant (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON core.visitor_session (practice_id);

ALTER TABLE core.practice_setting ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.practice_setting USING (practice_id = core.current_practice());
ALTER TABLE core.access_grant ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.access_grant USING (practice_id = core.current_practice());
ALTER TABLE core.visitor_session ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.visitor_session USING (practice_id = core.current_practice());

-- No screen changes a setting of a practice yet.
GRANT SELECT ON core.practice_setting TO filesacross_app;
GRANT SELECT, INSERT, DELETE ON core.access_grant, core.visitor_session TO filesacross_app;
GRANT UPDATE (opened_at, tries, wrong_answers, confirmed_at, ended_at, end_reason) ON core.access_grant TO filesacross_app;
GRANT UPDATE (ends_at) ON core.visitor_session TO filesacross_app;

-- What must be found before the practice is known: see V4.
GRANT SELECT (id, practice_id, token_hash) ON core.access_grant, core.visitor_session TO filesacross_lookup;
CREATE POLICY lookup ON core.access_grant FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.visitor_session FOR SELECT TO filesacross_lookup USING (true);

CREATE FUNCTION core.find_access_grant(wanted_hash bytea)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.access_grant WHERE token_hash = wanted_hash $$;
CREATE FUNCTION core.find_visitor_session(wanted_hash bytea)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.visitor_session WHERE token_hash = wanted_hash $$;

GRANT EXECUTE ON FUNCTION core.find_access_grant, core.find_visitor_session TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_access_grant OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_visitor_session OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;

-- What the Patient said is wrong with the form. It stays until Staff correct the details or show the form
-- again. No status, because the Request still waits for its signature.
ALTER TABLE transfers.signing_pack
  ADD COLUMN correction text CHECK (correction IN ('NAME', 'DATE_OF_BIRTH', 'OLD_PRACTICE', 'SOMETHING_ELSE'));
GRANT UPDATE (correction) ON transfers.signing_pack TO filesacross_app;
