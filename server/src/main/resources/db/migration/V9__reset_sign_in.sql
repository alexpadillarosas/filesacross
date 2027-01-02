-- Resetting a sign-in, the call that must come first for a Practice Admin, and emails that say so.

-- Whoever was reset has no password until the new set-up is finished, with a link by email.
ALTER TABLE core.person
  ADD COLUMN reset_at timestamptz,
  -- How many such links were ever sent. It never goes down, so whoever resets says which number they
  -- saw, and a repeat sends nothing more.
  ADD COLUMN reset_links integer NOT NULL DEFAULT 0 CHECK (reset_links >= 0),
  -- The Super Admin gets a link only from the private command.
  ADD CHECK (reset_at IS NULL OR (practice_id IS NOT NULL AND set_up_at IS NULL AND removed_at IS NULL));
GRANT UPDATE (reset_at, reset_links) ON core.person TO filesacross_app;

-- The application may now make a link for a person who exists, but never for the Super Admin.
CREATE FUNCTION core.refuse_link_for_super_admin() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    RAISE insufficient_privilege USING MESSAGE = 'Only the private command makes this link';
  END $$;
CREATE TRIGGER refuse_link_for_super_admin BEFORE INSERT ON core.set_up_link FOR EACH ROW
  WHEN (NEW.practice_id IS NULL AND current_user = 'filesacross_app')
  EXECUTE FUNCTION core.refuse_link_for_super_admin();
GRANT INSERT (person_id) ON core.set_up_link TO filesacross_app;

-- Within a practice nobody sees the Super Admin, who can change it all the same. This asks again, when
-- such a change gets its turn, whether that session is complete and its time isn't over.
GRANT SELECT (person_id, step, expires_at) ON core.session TO filesacross_lookup;
CREATE FUNCTION core.find_super_admin(wanted_hash bytea, wanted_person_id uuid, at_moment timestamptz)
  RETURNS TABLE (found_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT person_id FROM core.session
        WHERE token_hash = wanted_hash AND person_id = wanted_person_id AND practice_id IS NULL
          AND step IS NULL AND expires_at > at_moment $$;
GRANT EXECUTE ON FUNCTION core.find_super_admin TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_super_admin OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;

-- The last call about each person, before the Super Admin resets a Practice Admin. The History has
-- them all.
CREATE TABLE core.reset_call (
  person_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  -- The checked one that was called.
  phone text NOT NULL CHECK (phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  -- The Super Admin, who belongs to no practice.
  called_by uuid NOT NULL,
  called_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL CHECK (expires_at > called_at),
  -- When it served its one reset.
  used_at timestamptz,
  FOREIGN KEY (person_id, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE
);
CREATE INDEX ON core.reset_call (practice_id);
ALTER TABLE core.reset_call ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.reset_call USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON core.reset_call TO filesacross_app;
GRANT UPDATE (phone, called_by, called_at, expires_at, used_at) ON core.reset_call TO filesacross_app;

-- The Super Admin gets emails about the own account too, which belong to no practice. So the links of
-- an email use practice_key: see V4.
ALTER TABLE core.access_code
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  ADD CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  ADD UNIQUE (id, practice_key);
ALTER TABLE core.practice_identity
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  ADD CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  ADD UNIQUE (id, practice_key);
-- The lookups need the new column of neither table.
REVOKE SELECT ON core.practice_identity FROM filesacross_lookup;
GRANT SELECT (id, practice_id, version, name, abn, phone, reply_inbox) ON core.practice_identity
  TO filesacross_lookup;
ALTER TABLE core.email
  ALTER practice_id DROP NOT NULL,
  ADD CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  DROP CONSTRAINT email_invitation_id_practice_id_fkey,
  DROP CONSTRAINT email_access_code_id_practice_id_fkey,
  DROP CONSTRAINT email_practice_identity_id_practice_id_fkey,
  ADD FOREIGN KEY (invitation_id, practice_key) REFERENCES core.invitation (id, practice_key) ON DELETE CASCADE,
  ADD FOREIGN KEY (access_code_id, practice_key) REFERENCES core.access_code (id, practice_key) ON DELETE CASCADE,
  ADD FOREIGN KEY (practice_identity_id, practice_key) REFERENCES core.practice_identity (id, practice_key) ON DELETE CASCADE,
  -- Whose sign-in it is about, and who reads it.
  ADD COLUMN person_id uuid,
  ADD COLUMN reader_id uuid,
  ADD FOREIGN KEY (person_id, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE,
  ADD FOREIGN KEY (reader_id, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE,
  -- Each newer one takes the place of the one before.
  ADD UNIQUE (person_id, reader_id, template),
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED')),
  ADD CHECK ((template IN ('SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED'))
    = (person_id IS NOT NULL)),
  ADD CHECK ((person_id IS NULL) = (reader_id IS NULL)),
  ADD CHECK ((template = 'COLLEAGUE_RESET') = (person_id IS DISTINCT FROM reader_id)),
  ADD CHECK (practice_id IS NOT NULL OR template IN ('SUPER_ADMIN_RESET', 'PASSWORD_CHANGED')),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0 WHEN template = 'PRACTICE_CHANGED' THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED') THEN 3 ELSE 4 END),
  -- Only the one to the account holder has the link.
  ADD CHECK (template NOT IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED')
    OR closed_link IS NULL);
ALTER POLICY own_practice ON core.email
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));
