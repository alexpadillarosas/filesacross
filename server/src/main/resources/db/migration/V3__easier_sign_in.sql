-- Recovery codes, remembered computers, and sign-ins that still miss a step.

-- What a person must do before the session can do anything else. Nothing is missing when it is null.
ALTER TABLE core.session
  ADD COLUMN step text CHECK (step IN ('NEW_APP', 'SAVE_CODES')),
  -- Encrypted. It moves to the person when the new authenticator app is connected.
  ADD COLUMN new_authenticator_secret bytea CHECK (length(new_authenticator_secret) BETWEEN 1 AND 1000),
  ADD CHECK (new_authenticator_secret IS NULL OR step IS NOT DISTINCT FROM 'NEW_APP');

-- Only hashes. A new set works, and replaces the one before it, when the person has saved it.
CREATE TABLE core.recovery_code (
  person_id uuid NOT NULL REFERENCES core.person ON DELETE CASCADE,
  code_hash bytea NOT NULL CHECK (length(code_hash) = 32),
  set_id uuid NOT NULL,
  made_at timestamptz NOT NULL,
  saved_at timestamptz CHECK (saved_at >= made_at),
  used_at timestamptz,
  PRIMARY KEY (person_id, code_hash),
  CHECK (used_at IS NULL OR saved_at IS NOT NULL)
);

-- The token changes with each use. The end never changes.
CREATE TABLE core.remembered_computer (
  id uuid PRIMARY KEY,
  person_id uuid NOT NULL REFERENCES core.person ON DELETE CASCADE,
  token_hash bytea NOT NULL UNIQUE CHECK (length(token_hash) = 32),
  made_at timestamptz NOT NULL,
  ends_at timestamptz NOT NULL CHECK (ends_at > made_at)
);
CREATE INDEX ON core.remembered_computer (person_id);
CREATE INDEX ON core.remembered_computer (ends_at);

GRANT UPDATE (new_authenticator_secret) ON core.session TO filesacross_app;
GRANT SELECT, INSERT, DELETE ON core.recovery_code TO filesacross_app;
GRANT UPDATE (saved_at, used_at) ON core.recovery_code TO filesacross_app;
GRANT SELECT, INSERT, DELETE ON core.remembered_computer TO filesacross_app;
GRANT UPDATE (token_hash) ON core.remembered_computer TO filesacross_app;
