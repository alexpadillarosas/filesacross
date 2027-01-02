-- Practice Admins invite, change and remove the people of their practice.

-- A person who was removed keeps the row, so that the History still has the name. Nothing is left to
-- sign in with, and the email address is free again.
ALTER TABLE core.person
  ADD COLUMN removed_at timestamptz,
  ADD CHECK (removed_at IS NULL OR (role <> 'SUPER_ADMIN' AND set_up_at IS NULL)),
  DROP CONSTRAINT person_email_key;
CREATE UNIQUE INDEX person_email_key ON core.person (email) WHERE removed_at IS NULL;

-- Whoever was removed isn't found any more. Only the owner of a function can replace it, and needs
-- the right to create for that.
GRANT SELECT (removed_at) ON core.person TO filesacross_lookup;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
SET LOCAL ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION core.find_person(wanted_email text)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.person WHERE email = wanted_email AND removed_at IS NULL $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;

ALTER TABLE core.invitation
  -- Every one until now was for a Practice Admin.
  ADD COLUMN role text NOT NULL DEFAULT 'PRACTICE_ADMIN' CHECK (role IN ('PRACTICE_ADMIN', 'STAFF')),
  -- The Practice Admin who sent it last. Null for the Super Admin, who belongs to no practice.
  ADD COLUMN invited_by uuid,
  ADD FOREIGN KEY (invited_by, practice_key) REFERENCES core.person (id, practice_key);
CREATE INDEX ON core.invitation (invited_by);

-- A role that somebody forgets to name is never the higher one: an invitation without one is refused,
-- and a person gets the lower one until joining gives the one of the invitation.
ALTER TABLE core.invitation ALTER role DROP DEFAULT;
ALTER TABLE core.person ALTER role SET DEFAULT 'STAFF';

-- Nobody can become the Super Admin with this: the table allows that role only without a practice, and
-- the application can't change the practice of a person.
GRANT UPDATE (role, removed_at) ON core.person TO filesacross_app;
GRANT UPDATE (invited_by) ON core.invitation TO filesacross_app;
