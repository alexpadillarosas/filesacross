-- The public page of a practice, where its patients start (AD-12, D-33). It only adds tables, functions and
-- rights, so the release before it works with it too.

-- Whether two addresses look the same to somebody who reads one from a poster: without hyphens, with "0" as
-- "o", "1" and "i" as "l", and "rn" as "m".
CREATE FUNCTION core.address_likeness(address text) RETURNS text
  LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
  RETURN replace(translate(replace(address, '-', ''), '01i', 'oll'), 'rn', 'm');
GRANT EXECUTE ON FUNCTION core.address_likeness TO filesacross_app, filesacross_lookup;

-- A practice has at most one. The row is made when it is switched on for the first time.
CREATE TABLE core.public_page (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() UNIQUE REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  is_on boolean NOT NULL,
  switched_at timestamptz NOT NULL,
  -- One more with each switch. Whoever switches says which one they saw, so an old window changes nothing.
  version integer NOT NULL DEFAULT 1 CHECK (version > 0),
  UNIQUE (id, practice_id)
);

-- Every address that a page was ever opened at. It is never given to a second practice, whatever happens to
-- the first: the application can't change or remove a row, and a practice with one can't be deleted.
CREATE TABLE core.public_page_address (
  address text COLLATE "C" PRIMARY KEY CHECK (length(address) BETWEEN 3 AND 60
    AND address ~ '^[a-z0-9]+(-[a-z0-9]+)*$' AND address ~ '[a-z]'),
  likeness text COLLATE "C" NOT NULL GENERATED ALWAYS AS (core.address_likeness(address)) STORED UNIQUE,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  page_id uuid NOT NULL,
  added_at timestamptz NOT NULL,
  -- The Super Admin, who belongs to no practice. Empty for the one that the practice chose.
  added_by uuid,
  FOREIGN KEY (page_id, practice_id) REFERENCES core.public_page (id, practice_id) ON DELETE RESTRICT
);
-- A practice chooses once.
CREATE UNIQUE INDEX public_page_address_one_choice ON core.public_page_address (practice_id)
  WHERE added_by IS NULL;
CREATE INDEX ON core.public_page_address (practice_id, added_at);

-- As for core.practice_stop (V28): somebody of the practice is visible in its scope, and the Super Admin
-- isn't.
CREATE FUNCTION core.check_public_page_address() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF EXISTS (SELECT FROM core.person WHERE id = NEW.added_by) THEN
      RAISE EXCEPTION 'Only the Super Admin adds another address'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'public_page_address_only_platform';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_public_page_address AFTER INSERT ON core.public_page_address
  FOR EACH ROW EXECUTE FUNCTION core.check_public_page_address();

-- Browsers that have a page open. It says nothing about the person, and goes when the visit ends.
CREATE TABLE core.page_visit (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  page_id uuid NOT NULL,
  token_hash bytea NOT NULL CHECK (length(token_hash) = 32),
  started_at timestamptz NOT NULL,
  -- Later with everything that the visitor does, but never for longer than a visit can last.
  ends_at timestamptz NOT NULL CHECK (ends_at > started_at),
  UNIQUE (page_id, token_hash),
  FOREIGN KEY (page_id, practice_id) REFERENCES core.public_page (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON core.page_visit (practice_id, ends_at);

ALTER TABLE core.public_page ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.public_page USING (practice_id = core.current_practice());
ALTER TABLE core.public_page_address ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.public_page_address USING (practice_id = core.current_practice());
ALTER TABLE core.page_visit ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.page_visit USING (practice_id = core.current_practice());

GRANT SELECT, INSERT, UPDATE (is_on, switched_at, version) ON core.public_page TO filesacross_app;
GRANT SELECT, INSERT ON core.public_page_address TO filesacross_app;
GRANT SELECT, INSERT, DELETE, UPDATE (token_hash, ends_at) ON core.page_visit TO filesacross_app;

-- Whoever helps a practice sees its page and changes nothing. The visits stay closed.
CREATE POLICY helping ON core.public_page FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.public_page_address FOR SELECT
  USING (practice_id = core.helped_practice());
-- The same list as in V26, and the last three.
DROP POLICY helping ON core.history;
CREATE POLICY helping ON core.history FOR SELECT
  USING (practice_id = core.helped_practice() AND type IN ('PRACTICE_DETAILS_CHANGED',
    'REPLY_INBOX_CHANGED', 'REPLY_INBOX_WITHDRAWN', 'REPLY_INBOX_CONFIRMED', 'CODE_SENT_AGAIN',
    'CODE_REFUSED', 'PRACTICE_CHECKS_ENDED', 'INVITATION_SENT', 'INVITATION_SENT_AGAIN',
    'INVITATION_REFUSED', 'INVITATION_CANCELLED', 'INVITATION_ACCEPTED', 'EMAIL_CHANGED', 'ROLE_CHANGED',
    'PERSON_REMOVED', 'SIGN_IN_RESET', 'RESET_LINK_SENT_AGAIN', 'RESET_CALL_RECORDED',
    'SETTING_CHANGED', 'PUBLIC_PAGE_SWITCHED_ON', 'PUBLIC_PAGE_SWITCHED_OFF',
    'PUBLIC_PAGE_ADDRESS_ADDED'));

-- A stranger knows only the address, and later only the page and a secret. See V4.
GRANT SELECT (likeness, practice_id, page_id) ON core.public_page_address TO filesacross_lookup;
GRANT SELECT (practice_id, page_id, token_hash) ON core.page_visit TO filesacross_lookup;
CREATE POLICY lookup ON core.public_page_address FOR SELECT TO filesacross_lookup USING (true);
CREATE POLICY lookup ON core.page_visit FOR SELECT TO filesacross_lookup USING (true);

-- Nobody else can ever get an address that looks the same, so that opens the page too: at most one row has it.
-- Also for a page that is off. Whoever asks decides that, and answers the same for every reason.
CREATE FUNCTION core.find_public_page(wanted_address text)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT page_id, practice_id FROM core.public_page_address WHERE likeness = core.address_likeness(wanted_address) $$;
-- The practice of a page, only for a browser that has opened it.
CREATE FUNCTION core.find_page_visit(wanted_page uuid, wanted_hash bytea)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT page_id, practice_id FROM core.page_visit
        WHERE page_id = wanted_page AND token_hash = wanted_hash $$;
-- Which of these nobody can take any more, without a word about whose they are.
CREATE FUNCTION core.taken_addresses(wanted text[]) RETURNS TABLE (found_address text)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT one FROM unnest(wanted) AS one WHERE EXISTS (
          SELECT FROM core.public_page_address WHERE likeness = core.address_likeness(one)) $$;
GRANT EXECUTE ON FUNCTION core.find_public_page, core.find_page_visit, core.taken_addresses
  TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_public_page OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_page_visit OWNER TO filesacross_lookup;
ALTER FUNCTION core.taken_addresses OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
