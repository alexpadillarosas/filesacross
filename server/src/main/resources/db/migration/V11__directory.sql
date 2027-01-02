-- The Directory: the Old Practices that every practice can choose from (AD-14). It is the only data
-- that practices share, and holds nothing about patients. It only adds, so the release before it works
-- with it too.

-- For a search that forgives spelling mistakes. It comes with PostgreSQL, and is trusted, so whoever
-- may create something in the database can install it.
CREATE EXTENSION pg_trgm WITH SCHEMA transfers;

-- What is compared in the search: small letters without accents and signs, and one space between words.
-- The rules for letters are the database's own, so that they are the same on every computer.
CREATE FUNCTION transfers.words_of(typed text) RETURNS text LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE
  RETURN btrim(regexp_replace(
    regexp_replace(translate(lower(normalize(typed, NFKD) COLLATE pg_catalog.pg_c_utf8), 'øđħıłŧ', 'odhilt'), '[\u0300-\u036f''’`]+', '', 'g'),
    '[^[:alnum:]]+', ' ', 'g'));
GRANT EXECUTE ON FUNCTION transfers.words_of TO filesacross_app;

-- Every practice sees every row. So nothing here may say who added it, or when: that is in the table
-- below.
CREATE TABLE transfers.directory_entry (
  -- By chance, unlike other IDs, because those hold the moment when they were made.
  id uuid PRIMARY KEY,
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  suburb text NOT NULL CHECK (length(suburb) BETWEEN 1 AND 200 AND suburb = btrim(suburb)),
  state text NOT NULL CHECK (state IN ('NSW', 'VIC', 'QLD', 'SA', 'WA', 'TAS', 'ACT', 'NT')),
  phone text NOT NULL CHECK (phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  -- The web page that shows the phone number. Only ever a link for a person.
  listing text NOT NULL CHECK (length(listing) <= 2000 AND listing ~ '^https://[a-z0-9-]+(\.[a-z0-9-]+)+([/?#][!-~]*)?$'),
  -- It looks like an earlier one or has unusual letters or words, and was added all the same. The Super Admin decides about it.
  needs_approval boolean NOT NULL,
  -- As long as the name and suburb themselves may be. One sign can become several words.
  name_words text NOT NULL GENERATED ALWAYS AS (transfers.words_of(name)) STORED CHECK (length(name_words) <= 200),
  suburb_words text NOT NULL GENERATED ALWAYS AS (transfers.words_of(suburb)) STORED CHECK (length(suburb_words) <= 200),
  search_words text NOT NULL GENERATED ALWAYS AS (transfers.words_of(name || ' ' || suburb || ' ' || state)) STORED
);
CREATE INDEX directory_entry_search ON transfers.directory_entry
  USING gin (search_words transfers.gin_trgm_ops, phone transfers.gin_trgm_ops);
-- For the entries that look like a new one.
CREATE INDEX directory_entry_similar ON transfers.directory_entry
  USING gin (name_words transfers.gin_trgm_ops, suburb_words transfers.gin_trgm_ops);

-- Who added an entry, when, and the email address that they typed. Only for that practice and the Super Admin.
CREATE TABLE transfers.directory_addition (
  entry_id uuid PRIMARY KEY REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  added_by uuid NOT NULL,
  added_at timestamptz NOT NULL,
  -- The form that added it, so that the same form sent twice adds one.
  form_id uuid NOT NULL,
  -- Only what somebody typed. Nothing is ever sent there before somebody has confirmed it.
  unconfirmed_email text CHECK (length(unconfirmed_email) <= 254 AND unconfirmed_email = lower(unconfirmed_email)
    AND unconfirmed_email ~ '^[^@\s]+@[^@\s]+$'),
  UNIQUE (practice_id, form_id),
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (added_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.directory_addition (practice_id, added_at);
CREATE INDEX ON transfers.directory_addition (added_by);

ALTER TABLE transfers.directory_addition ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.directory_addition USING (practice_id = core.current_practice());

-- Nothing can be changed or removed.
GRANT SELECT, INSERT ON transfers.directory_entry, transfers.directory_addition TO filesacross_app;
