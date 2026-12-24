-- Practices, and the separation between them (AD-3). Each transaction says for whom it works in the
-- setting "filesacross.practice": the ID of one practice, or "platform" for what belongs to no
-- practice, such as the Super Admin. Without it, every table with a practice_id is empty and takes
-- no row. This also holds for the owner of the tables, so a later migration that changes such rows
-- must set the practice too.

-- No function is open to everybody, not even while it is being made.
ALTER DEFAULT PRIVILEGES REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
GRANT USAGE ON SCHEMA core TO filesacross_lookup;

CREATE FUNCTION core.current_practice() RETURNS uuid LANGUAGE sql STABLE
  RETURN nullif(nullif(current_setting('filesacross.practice', true), ''), 'platform')::uuid;
CREATE FUNCTION core.is_platform() RETURNS boolean LANGUAGE sql STABLE
  RETURN current_setting('filesacross.practice', true) IS NOT DISTINCT FROM 'platform';
GRANT EXECUTE ON FUNCTION core.current_practice(), core.is_platform()
  TO filesacross_app, filesacross_lookup;

CREATE TABLE core.practice (
  -- Zeros stand for "no practice" in the links below.
  id uuid PRIMARY KEY CHECK (id <> '00000000-0000-0000-0000-000000000000'),
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  abn text NOT NULL CHECK (abn ~ '^[0-9]{11}$'),
  status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
  -- The form that created it, so that the same form sent twice makes one practice.
  form_id uuid NOT NULL UNIQUE,
  created_at timestamptz NOT NULL
);
-- Not unique, because one company can run several practices.
CREATE INDEX ON core.practice (abn);

CREATE TABLE core.practice_product (
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE,
  product text NOT NULL CHECK (product IN ('TRANSFERS')),
  switched_on boolean NOT NULL,
  PRIMARY KEY (practice_id, product)
);

-- Who belongs to a practice. A foreign key ignores a row whose practice_id is null, so the links use
-- practice_key, which is never null: zeros stand for "no practice".
ALTER TABLE core.person
  ADD COLUMN practice_id uuid REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  ADD UNIQUE (id, practice_key),
  DROP CONSTRAINT person_role_check,
  ADD CONSTRAINT person_role_check CHECK (role IN ('SUPER_ADMIN', 'PRACTICE_ADMIN', 'STAFF')),
  ADD CHECK ((role = 'SUPER_ADMIN') = (practice_id IS NULL));
CREATE INDEX ON core.person (practice_id);

ALTER TABLE core.set_up_link
  ADD COLUMN practice_id uuid CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  DROP CONSTRAINT set_up_link_person_id_fkey,
  ADD FOREIGN KEY (person_id, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE;
ALTER TABLE core.session
  ADD COLUMN practice_id uuid CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  DROP CONSTRAINT session_person_id_fkey,
  ADD FOREIGN KEY (person_id, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE;
ALTER TABLE core.recovery_code
  ADD COLUMN practice_id uuid CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  DROP CONSTRAINT recovery_code_person_id_fkey,
  ADD FOREIGN KEY (person_id, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE;
ALTER TABLE core.remembered_computer
  ADD COLUMN practice_id uuid CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  DROP CONSTRAINT remembered_computer_person_id_fkey,
  ADD FOREIGN KEY (person_id, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE;
-- Still without links, because an entry stays when what it is about is deleted.
ALTER TABLE core.history ADD COLUMN practice_id uuid;
CREATE INDEX ON core.history (practice_id, happened_at);

-- The database itself fills in the practice of the transaction.
ALTER TABLE core.person ALTER practice_id SET DEFAULT core.current_practice();
ALTER TABLE core.set_up_link ALTER practice_id SET DEFAULT core.current_practice();
ALTER TABLE core.session ALTER practice_id SET DEFAULT core.current_practice();
ALTER TABLE core.recovery_code ALTER practice_id SET DEFAULT core.current_practice();
ALTER TABLE core.remembered_computer ALTER practice_id SET DEFAULT core.current_practice();
ALTER TABLE core.history ALTER practice_id SET DEFAULT core.current_practice();

ALTER TABLE core.practice ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.practice USING (id = core.current_practice());
ALTER TABLE core.practice_product ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.practice_product USING (practice_id = core.current_practice());

-- These also hold rows of no practice, which only the platform sees.
ALTER TABLE core.person ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.person
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));
ALTER TABLE core.set_up_link ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.set_up_link
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));
ALTER TABLE core.session ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.session
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));
ALTER TABLE core.recovery_code ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.recovery_code
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));
ALTER TABLE core.remembered_computer ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.remembered_computer
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));
ALTER TABLE core.history ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.history
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));

GRANT SELECT, INSERT ON core.practice, core.practice_product TO filesacross_app;

-- What must be found before the practice is known, or across practices. These functions are the only
-- way. They belong to a role that nobody can sign in with and that sees only these columns.
GRANT SELECT (id, practice_id, token_hash) ON core.session TO filesacross_lookup;
GRANT SELECT (id, practice_id, token_hash) ON core.set_up_link TO filesacross_lookup;
GRANT SELECT (id, practice_id) ON core.remembered_computer TO filesacross_lookup;
GRANT SELECT (id, practice_id, email) ON core.person TO filesacross_lookup;
GRANT SELECT (id, name, abn, form_id, created_at) ON core.practice TO filesacross_lookup;
GRANT SELECT ON core.practice_product TO filesacross_lookup;
CREATE POLICY lookup ON core.session FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.set_up_link FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.remembered_computer FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.person FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.practice FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.practice_product FOR SELECT TO filesacross_lookup USING (true);

CREATE FUNCTION core.find_session(wanted_hash bytea)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.session WHERE token_hash = wanted_hash $$;
CREATE FUNCTION core.find_set_up_link(wanted_hash bytea)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.set_up_link WHERE token_hash = wanted_hash $$;
CREATE FUNCTION core.find_remembered_computer(wanted_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.remembered_computer WHERE id = wanted_id $$;
CREATE FUNCTION core.find_person(wanted_email text)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.person WHERE email = wanted_email $$;
-- For a new practice: whether its form was used before, and who has the same ABN.
CREATE FUNCTION core.find_practices(wanted_form_id uuid, wanted_abn text)
  RETURNS TABLE (found_practice_id uuid, same_form boolean)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, form_id = wanted_form_id FROM core.practice
        WHERE form_id = wanted_form_id OR abn = wanted_abn $$;
-- The list of the Super Admin. Within a practice, or without any, it is empty.
CREATE FUNCTION core.list_practices()
  RETURNS TABLE (found_practice_id uuid, found_name text, found_abn text, found_products text[],
    found_created_at timestamptz)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT p.id, p.name, p.abn,
          ARRAY(SELECT o.product FROM core.practice_product o
                WHERE o.practice_id = p.id AND o.switched_on ORDER BY o.product),
          p.created_at
        FROM core.practice p WHERE core.is_platform() $$;

GRANT EXECUTE ON FUNCTION core.find_session, core.find_set_up_link, core.find_remembered_computer,
  core.find_person, core.find_practices, core.list_practices TO filesacross_app;
-- Only for the change of owner, which needs the right to create.
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_session OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_set_up_link OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_remembered_computer OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_person OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_practices OWNER TO filesacross_lookup;
ALTER FUNCTION core.list_practices OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
