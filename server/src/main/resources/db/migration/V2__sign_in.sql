-- People, sessions, settings and the History. The application gets only the rights that signing in
-- needs. It can neither add a person nor make a set-up link: only the private command can, with the
-- role that owns the tables.

CREATE TABLE core.setting (
  key text PRIMARY KEY CHECK (key ~ '^[a-z][a-z.-]{2,59}$'),
  value integer NOT NULL
);

CREATE TABLE core.person (
  id uuid PRIMARY KEY,
  email text NOT NULL UNIQUE CHECK (length(email) <= 254 AND email = lower(email) AND email ~ '^[^@\s]+@[^@\s]+$'),
  role text NOT NULL CHECK (role IN ('SUPER_ADMIN')),
  password_hash text CHECK (password_hash LIKE '$argon2id$%'),
  -- Encrypted, with a key that is not in the database.
  authenticator_secret bytea CHECK (length(authenticator_secret) BETWEEN 1 AND 1000),
  -- The time step of the last code that was used. That code and all before it no longer work.
  authenticator_last_step bigint,
  created_at timestamptz NOT NULL,
  set_up_at timestamptz,
  -- Usable only with both, and with nothing left over from before a reset.
  CHECK (num_nulls(password_hash, authenticator_secret, authenticator_last_step, set_up_at) IN (0, 4))
);
CREATE UNIQUE INDEX one_super_admin ON core.person (role) WHERE role = 'SUPER_ADMIN';

CREATE TABLE core.set_up_link (
  id uuid PRIMARY KEY,
  person_id uuid NOT NULL REFERENCES core.person ON DELETE CASCADE,
  token_hash bytea NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  made_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL CHECK (expires_at > made_at),
  used_at timestamptz,
  -- Encrypted. It moves to the person when the set-up is finished.
  authenticator_secret bytea CHECK (length(authenticator_secret) BETWEEN 1 AND 1000),
  CHECK (used_at IS NULL OR authenticator_secret IS NULL)
);
CREATE INDEX ON core.set_up_link (person_id);

CREATE TABLE core.session (
  id uuid PRIMARY KEY,
  token_hash bytea NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  person_id uuid NOT NULL REFERENCES core.person ON DELETE CASCADE,
  started_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL CHECK (expires_at > started_at)
);
CREATE INDEX ON core.session (person_id);
CREATE INDEX ON core.session (expires_at);

-- Wrong tries, also for email addresses without an account. Only hashes of what was typed.
CREATE TABLE core.sign_in_try (
  scope text NOT NULL CHECK (scope IN ('ACCOUNT', 'ADDRESS')),
  key_hash bytea NOT NULL CHECK (length(key_hash) = 32),
  wrong integer NOT NULL CHECK (wrong >= 0),
  started_at timestamptz NOT NULL,
  last_at timestamptz NOT NULL,
  locked_until timestamptz,
  PRIMARY KEY (scope, key_hash)
);
CREATE INDEX ON core.sign_in_try (scope, last_at);

-- No links to other tables on purpose: an entry stays when what it is about is deleted.
CREATE TABLE core.history (
  id uuid PRIMARY KEY,
  type text NOT NULL CHECK (type ~ '^[A-Z][A-Z_]{2,59}$'),
  happened_at timestamptz NOT NULL,
  actor_kind text NOT NULL CHECK (actor_kind IN ('PERSON', 'VISITOR', 'SERVER_COMMAND')),
  actor_id uuid,
  subject_id uuid,
  details jsonb NOT NULL CHECK (jsonb_typeof(details) = 'object'),
  CHECK ((actor_kind = 'PERSON') = (actor_id IS NOT NULL))
);
CREATE INDEX ON core.history (subject_id, happened_at);

GRANT SELECT ON core.setting TO filesacross_app;
GRANT SELECT ON core.person TO filesacross_app;
GRANT UPDATE (password_hash, authenticator_secret, authenticator_last_step, set_up_at)
  ON core.person TO filesacross_app;
GRANT SELECT ON core.set_up_link TO filesacross_app;
GRANT UPDATE (used_at, authenticator_secret) ON core.set_up_link TO filesacross_app;
GRANT SELECT, INSERT, DELETE ON core.session TO filesacross_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON core.sign_in_try TO filesacross_app;
GRANT SELECT, INSERT ON core.history TO filesacross_app;
