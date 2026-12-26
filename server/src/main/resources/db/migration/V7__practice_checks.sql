-- The checks that a practice is genuine (FR-1), and the details that were checked. Part of the first
-- release, like V1 to V6, so no server from before it ever runs with it.

ALTER TABLE core.practice
  -- The name that the Super Admin gave it. Emails use it until a name was checked (AD-9).
  ADD COLUMN given_name text CHECK (length(given_name) BETWEEN 1 AND 200 AND given_name = btrim(given_name)),
  -- Goes up with each change of the name, ABN, listed phone number or Reply Inbox, also when an
  -- earlier value comes back. So no old check ever counts again. The database counts it itself, below.
  ADD COLUMN identity_version integer NOT NULL DEFAULT 1 CHECK (identity_version > 0);
GRANT UPDATE (identity_version) ON core.practice TO filesacross_app;

-- The first name of each practice that is here already. The owner sees these rows only without FORCE.
ALTER TABLE core.practice NO FORCE ROW LEVEL SECURITY;
ALTER TABLE core.history NO FORCE ROW LEVEL SECURITY;
UPDATE core.practice p SET given_name = coalesce(
  (SELECT h.details #>> '{NAME,OLD}' FROM core.history h
    WHERE h.practice_id = p.id AND h.type = 'PRACTICE_DETAILS_CHANGED'
      AND h.details #>> '{NAME,OLD}' IS NOT NULL
    ORDER BY h.happened_at, h.id LIMIT 1),
  p.name);
ALTER TABLE core.practice ALTER given_name SET NOT NULL;
ALTER TABLE core.practice FORCE ROW LEVEL SECURITY;
ALTER TABLE core.history FORCE ROW LEVEL SECURITY;

-- The exact details that checks belong to. A row never changes, whatever the practice changes later.
CREATE TABLE core.practice_identity (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE,
  version integer NOT NULL CHECK (version > 0),
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  abn text NOT NULL CHECK (abn ~ '^[0-9]{11}$'),
  phone text NOT NULL CHECK (phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  reply_inbox text NOT NULL CHECK (length(reply_inbox) <= 254 AND reply_inbox = lower(reply_inbox) AND reply_inbox ~ '^[^@\s]+@[^@\s]+$'),
  UNIQUE (id, practice_id)
);
CREATE INDEX ON core.practice_identity (practice_id, version);

CREATE TABLE core.practice_check (
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  identity_id uuid NOT NULL,
  kind text NOT NULL CHECK (kind IN ('ABN', 'LISTING', 'CALL')),
  -- The Super Admin, who belongs to no practice.
  checked_by uuid NOT NULL,
  checked_at timestamptz NOT NULL,
  -- Whoever corrects a check says which time they saw, so that two windows don't overwrite each other.
  times_recorded integer NOT NULL DEFAULT 1 CHECK (times_recorded > 0),
  -- ABN: the name that the register shows for it.
  register_name text CHECK (length(register_name) BETWEEN 1 AND 200 AND register_name = btrim(register_name)),
  -- LISTING: the page that shows the practice. Only ever a link for a person.
  listing text CHECK (length(listing) <= 2000 AND listing ~ '^https://[a-z0-9-]+(\.[a-z0-9-]+)+([/?#][!-~]*)?$'),
  -- CALL: who was confirmed, with the name and address of that moment. The name is missing when there
  -- was none.
  practice_admin_id uuid,
  admin_name text CHECK (length(admin_name) BETWEEN 1 AND 200 AND admin_name = btrim(admin_name)),
  admin_email text CHECK (length(admin_email) <= 254),
  PRIMARY KEY (identity_id, kind),
  FOREIGN KEY (identity_id, practice_id) REFERENCES core.practice_identity (id, practice_id) ON DELETE CASCADE,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (practice_admin_id, practice_key) REFERENCES core.person (id, practice_key),
  CHECK ((kind = 'ABN') = (register_name IS NOT NULL)),
  CHECK ((kind = 'LISTING') = (listing IS NOT NULL)),
  CHECK ((kind = 'CALL') = (practice_admin_id IS NOT NULL)),
  CHECK ((kind = 'CALL') = (admin_email IS NOT NULL)),
  CHECK (kind = 'CALL' OR admin_name IS NULL)
);
CREATE INDEX ON core.practice_check (practice_id);
CREATE INDEX ON core.practice_check (practice_admin_id);

-- An email can also tell the Super Admin that checked details changed: once for each time that they
-- were checked. It has no link or code, and its reader is looked up only when it is sent.
ALTER TABLE core.email
  ADD COLUMN practice_identity_id uuid UNIQUE,
  ADD FOREIGN KEY (practice_identity_id, practice_id) REFERENCES core.practice_identity (id, practice_id) ON DELETE CASCADE,
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE', 'PRACTICE_CHANGED')),
  ADD CHECK ((template = 'PRACTICE_CHANGED') = (practice_identity_id IS NOT NULL)),
  DROP CONSTRAINT email_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0 WHEN template = 'PRACTICE_CHANGED' THEN 2 ELSE 4 END),
  ADD CHECK (template <> 'PRACTICE_CHANGED' OR num_nonnulls(recipient, closed_link) = 0);

ALTER TABLE core.practice_identity ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.practice_identity USING (practice_id = core.current_practice());
ALTER TABLE core.practice_check ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.practice_check USING (practice_id = core.current_practice());

GRANT SELECT, INSERT ON core.practice_identity, core.practice_check TO filesacross_app;
GRANT UPDATE (checked_by, checked_at, times_recorded, register_name, listing, practice_admin_id,
  admin_name, admin_email) ON core.practice_check TO filesacross_app;

-- The one place where identity_version goes up, whoever changes something and in whatever way. It
-- never goes down, and nobody can choose it.
CREATE FUNCTION core.count_identity_change() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    NEW.identity_version := OLD.identity_version + 1;
    RETURN NEW;
  END $$;
CREATE TRIGGER count_identity_change BEFORE UPDATE ON core.practice FOR EACH ROW
  WHEN ((OLD.name, OLD.abn, OLD.phone, OLD.identity_version)
    IS DISTINCT FROM (NEW.name, NEW.abn, NEW.phone, NEW.identity_version))
  EXECUTE FUNCTION core.count_identity_change();

-- Any new value makes the trigger above count.
CREATE FUNCTION core.count_reply_inbox_change() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    before text := CASE WHEN TG_OP <> 'INSERT' AND OLD.state = 'CONFIRMED' THEN OLD.address END;
    after text := CASE WHEN TG_OP <> 'DELETE' AND NEW.state = 'CONFIRMED' THEN NEW.address END;
  BEGIN
    IF before IS DISTINCT FROM after THEN
      UPDATE core.practice SET identity_version = identity_version + 1
        WHERE id = CASE WHEN TG_OP = 'DELETE' THEN OLD.practice_id ELSE NEW.practice_id END;
    END IF;
    RETURN NULL;
  END $$;
CREATE TRIGGER count_reply_inbox_change AFTER INSERT OR UPDATE OR DELETE ON core.reply_inbox
  FOR EACH ROW EXECUTE FUNCTION core.count_reply_inbox_change();

-- The two rules that everything asks. Both see only what whoever asks can see.
-- The checks that count now: only those of exactly the details that the practice has now.
CREATE FUNCTION core.current_checks(wanted_practice_id uuid)
  RETURNS TABLE (found_identity_id uuid, found_kind text, found_checked_by uuid, found_checked_at timestamptz)
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT i.id, c.kind, c.checked_by, c.checked_at FROM core.practice p
          JOIN core.reply_inbox r ON r.practice_id = p.id AND r.state = 'CONFIRMED'
          JOIN core.practice_identity i ON i.practice_id = p.id AND i.version = p.identity_version
            AND (i.name, i.abn, i.phone, i.reply_inbox) = (p.name, p.abn, p.phone, r.address)
          JOIN core.practice_check c ON c.identity_id = i.id
        WHERE p.id = wanted_practice_id $$;
-- The newest details for which all three checks were recorded, whether they are still the same or not.
CREATE FUNCTION core.last_checked_identity(wanted_practice_id uuid) RETURNS uuid
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT i.id FROM core.practice_identity i
        WHERE i.practice_id = wanted_practice_id
          AND (SELECT count(*) FROM core.practice_check c WHERE c.identity_id = i.id) = 3
        ORDER BY i.version DESC, i.id DESC LIMIT 1 $$;
GRANT EXECUTE ON FUNCTION core.current_checks, core.last_checked_identity
  TO filesacross_app, filesacross_lookup;

-- What the list of the Super Admin says about the checks: see V4.
GRANT SELECT (phone, software, colour, state, time_zone, identity_version)
  ON core.practice TO filesacross_lookup;
GRANT SELECT (practice_id, state, address) ON core.reply_inbox TO filesacross_lookup;
GRANT SELECT ON core.practice_identity TO filesacross_lookup;
GRANT SELECT (practice_identity_id, try_failed, report) ON core.email TO filesacross_lookup;
GRANT SELECT (practice_id, identity_id, kind, checked_by, checked_at)
  ON core.practice_check TO filesacross_lookup;
CREATE POLICY lookup ON core.reply_inbox FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.practice_identity FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.practice_check FOR SELECT TO filesacross_lookup USING (true);

-- The three last ones are of the email about the details that were checked last.
CREATE FUNCTION core.list_practice_checks()
  RETURNS TABLE (found_practice_id uuid, is_complete boolean, was_checked boolean,
    found_kinds text[], found_checked_by uuid[], found_checked_at timestamptz[],
    found_email_state text, found_email_try_failed boolean, found_email_report text)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT p.id,
          num_nulls(p.phone, p.software, p.colour, p.state, p.time_zone) = 0 AND EXISTS (
            SELECT FROM core.reply_inbox r WHERE r.practice_id = p.id AND r.state = 'CONFIRMED'),
          last_id IS NOT NULL, kinds, people, moments, e.state, e.try_failed, e.report
        FROM core.practice p
          CROSS JOIN LATERAL (SELECT
              coalesce(array_agg(found_kind ORDER BY found_kind), '{}') AS kinds,
              coalesce(array_agg(found_checked_by ORDER BY found_kind), '{}') AS people,
              coalesce(array_agg(found_checked_at ORDER BY found_kind), '{}') AS moments
            FROM core.current_checks(p.id)) c
          CROSS JOIN LATERAL core.last_checked_identity(p.id) AS last_id
          LEFT JOIN core.email e ON e.practice_identity_id = last_id
        WHERE core.is_platform() $$;
GRANT EXECUTE ON FUNCTION core.list_practice_checks TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.list_practice_checks OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
