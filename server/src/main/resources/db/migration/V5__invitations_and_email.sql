-- Invitations, the outbox for every email (AD-9), and jobs (AD-10). It only adds, so the release
-- before it works with it too.

-- The application may only ever make a person who can join a practice. It can't name the role, so the
-- one below is used, and without a practice the table refuses that. The private command names its own.
ALTER TABLE core.person
  ADD COLUMN name text CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  ALTER role SET DEFAULT 'PRACTICE_ADMIN';

CREATE TABLE core.invitation (
  -- Also the ID of the person, from the moment of joining.
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  -- The form that made it, so that the same form sent twice invites once.
  form_id uuid NOT NULL,
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  email text NOT NULL CHECK (length(email) <= 254 AND email = lower(email) AND email ~ '^[^@\s]+@[^@\s]+$'),
  state text NOT NULL DEFAULT 'OPEN' CHECK (state IN ('OPEN', 'JOINED', 'CANCELLED')),
  sent_at timestamptz NOT NULL,
  -- Whoever sends it again says which time they saw, so that a repeat sends nothing more.
  times_sent integer NOT NULL DEFAULT 1 CHECK (times_sent > 0),
  expires_at timestamptz NOT NULL CHECK (expires_at > sent_at),
  UNIQUE (practice_id, form_id),
  UNIQUE (id, practice_id),
  UNIQUE (id, practice_key)
);
CREATE INDEX ON core.invitation (email);

-- A link is for a person who exists, or for an invitation.
ALTER TABLE core.set_up_link
  ALTER person_id DROP NOT NULL,
  ADD COLUMN invitation_id uuid,
  ADD FOREIGN KEY (invitation_id, practice_key) REFERENCES core.invitation (id, practice_key) ON DELETE CASCADE,
  ADD CHECK (num_nonnulls(person_id, invitation_id) = 1);
CREATE INDEX ON core.set_up_link (invitation_id);

-- One row for each invitation: sending again replaces it, and the end of the invitation removes it.
CREATE TABLE core.email (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE,
  template text NOT NULL CHECK (template IN ('INVITATION')),
  invitation_id uuid NOT NULL UNIQUE,
  state text NOT NULL DEFAULT 'WAITING' CHECK (state IN ('WAITING', 'SENT', 'FAILED')),
  -- Only while it waits. The link is encrypted, with a key that is not in the database.
  recipient text,
  subject text,
  body text,
  closed_link bytea CHECK (length(closed_link) BETWEEN 1 AND 1000),
  -- After this moment it isn't sent any more.
  valid_until timestamptz NOT NULL,
  -- When it is tried next. A worker that takes it moves this on, so that no other one does.
  due_at timestamptz NOT NULL,
  tries integer NOT NULL DEFAULT 0 CHECK (tries >= 0),
  -- Whether the provider or the key could not be used in a try.
  try_failed boolean NOT NULL DEFAULT false,
  -- The one of the provider, whose reports name it.
  message_id text UNIQUE CHECK (length(message_id) BETWEEN 1 AND 200),
  report text CHECK (report IN ('DELAYED', 'DELIVERED', 'RETURNED', 'NO_MAILBOX', 'COMPLAINT')),
  FOREIGN KEY (invitation_id, practice_id) REFERENCES core.invitation (id, practice_id) ON DELETE CASCADE,
  CHECK (num_nonnulls(recipient, subject, body, closed_link) = CASE state WHEN 'WAITING' THEN 4 ELSE 0 END),
  CHECK ((state = 'SENT') = (message_id IS NOT NULL)),
  CHECK (report IS NULL OR state = 'SENT')
);
CREATE INDEX ON core.email (practice_id);
CREATE INDEX ON core.email (due_at) WHERE state = 'WAITING';

-- Timed work, at most one row of each kind for each practice.
CREATE TABLE core.job (
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE,
  type text NOT NULL CHECK (type IN ('CLEAN_UP')),
  -- As for an email: a worker that takes it moves this on.
  due_at timestamptz NOT NULL,
  done_at timestamptz,
  PRIMARY KEY (practice_id, type)
);

ALTER TABLE core.invitation ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.invitation USING (practice_id = core.current_practice());
ALTER TABLE core.email ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.email USING (practice_id = core.current_practice());
ALTER TABLE core.job ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.job USING (practice_id = core.current_practice());

-- Not the role of a person, and not a link for a person who exists.
GRANT INSERT (id, email, name, created_at) ON core.person TO filesacross_app;
GRANT INSERT (id, invitation_id, token_hash, made_at, expires_at), DELETE ON core.set_up_link TO filesacross_app;
GRANT SELECT, INSERT ON core.invitation TO filesacross_app;
GRANT UPDATE (email, state, sent_at, expires_at, times_sent) ON core.invitation TO filesacross_app;
GRANT SELECT, INSERT, DELETE ON core.email TO filesacross_app;
GRANT UPDATE (state, recipient, subject, body, closed_link, due_at, tries, try_failed, message_id,
  report)
  ON core.email TO filesacross_app;
GRANT SELECT, INSERT ON core.job TO filesacross_app;
GRANT UPDATE (due_at, done_at) ON core.job TO filesacross_app;

-- What must be found across practices: see V4.
GRANT SELECT (id, practice_id, email, state, expires_at) ON core.invitation TO filesacross_lookup;
GRANT SELECT (id, practice_id, state, due_at, message_id) ON core.email TO filesacross_lookup;
GRANT SELECT (practice_id, type, due_at) ON core.job TO filesacross_lookup;
CREATE POLICY lookup ON core.invitation FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.email FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.job FOR SELECT TO filesacross_lookup USING (true);

CREATE FUNCTION core.find_practice(wanted_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, id FROM core.practice WHERE id = wanted_id $$;
CREATE FUNCTION core.find_invitation(wanted_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.invitation WHERE id = wanted_id $$;
-- Those that somebody can still join with.
CREATE FUNCTION core.find_open_invitations(wanted_email text, at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.invitation
        WHERE email = wanted_email AND state = 'OPEN' AND expires_at > at_moment $$;
CREATE FUNCTION core.find_due_emails(at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.email
        WHERE state = 'WAITING' AND due_at <= at_moment ORDER BY due_at LIMIT 100 $$;
CREATE FUNCTION core.find_sent_email(wanted_message_id text)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.email WHERE message_id = wanted_message_id $$;
-- Also the practices that never had one.
CREATE FUNCTION core.find_due_clean_ups(at_moment timestamptz)
  RETURNS TABLE (found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT p.id FROM core.practice p
          LEFT JOIN core.job j ON j.practice_id = p.id AND j.type = 'CLEAN_UP'
        WHERE j.due_at IS NULL OR j.due_at <= at_moment $$;

GRANT EXECUTE ON FUNCTION core.find_practice, core.find_invitation, core.find_open_invitations,
  core.find_due_emails, core.find_sent_email, core.find_due_clean_ups TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_practice OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_invitation OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_open_invitations OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_due_emails OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_sent_email OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_due_clean_ups OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
