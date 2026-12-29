-- An Old Practice can type the Reference instead of using the link in its email (AD-12). It only adds, so
-- the release before it works with it too.

-- What visitors do with a typed Reference: pressing for a code, and entering one. It has the same row
-- whether a Request has that Reference or not, and nothing here says which. So it belongs to no practice.
-- A Reference is no secret, and only a job looks it up afterwards, so it stands here as it is. Whatever
-- isn't shaped like one never gets here. The browser and the network are only hashes, as in V24.
CREATE TABLE core.reference_try (
  -- For a press, the page chose it, so that a repeat adds nothing.
  id uuid PRIMARY KEY,
  kind text NOT NULL CHECK (kind IN ('ASK', 'CODE')),
  reference text NOT NULL CHECK (reference ~ '^[2-9CDFGHJKMNPQRTVWXY]{3}-[2-9CDFGHJKMNPQRTVWXY]{3}$'),
  browser_hash bytea NOT NULL CHECK (length(browser_hash) = 32),
  network_hash bytea NOT NULL CHECK (length(network_hash) = 32),
  made_at timestamptz NOT NULL,
  -- When the job looks at it, unless the visitor needs that no more. It stands here from the beginning, so
  -- that nothing is forgotten when the server stops at any moment.
  due_at timestamptz NOT NULL,
  -- When the job had looked at it, whatever it found.
  done_at timestamptz
);
CREATE INDEX ON core.reference_try (reference, made_at);
CREATE INDEX ON core.reference_try (made_at);
CREATE INDEX ON core.reference_try (kind, due_at) WHERE done_at IS NULL;
GRANT SELECT, INSERT, DELETE ON core.reference_try TO filesacross_app;
GRANT UPDATE (due_at, done_at) ON core.reference_try TO filesacross_app;

-- Which Request a Reference names must be found across practices: see V4.
GRANT SELECT (reference) ON transfers.request TO filesacross_lookup;
CREATE FUNCTION transfers.find_request(wanted_reference text)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM transfers.request WHERE reference = wanted_reference $$;
GRANT EXECUTE ON FUNCTION transfers.find_request TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.find_request OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
