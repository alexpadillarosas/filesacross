-- Somebody can help the Patient with the form, or sign it for the Patient. It only adds, so the release
-- before it works with it too, but only until somebody has signed for a Patient: that release would show
-- such a form as signed by the Patient, and would ask for no check. From then on, only this release or a
-- newer one may run.

-- Who helped the Patient, who signed all the same. As the file says it.
ALTER TABLE transfers.signed_form
  ADD COLUMN helper_name text CHECK (length(helper_name) BETWEEN 1 AND 200 AND helper_name = btrim(helper_name)),
  ADD UNIQUE (pack_id, practice_id);

-- Who signed for the Patient, in the words of that person, as the file says it. None ever changes, and
-- there is none when the Patient signed.
CREATE TABLE transfers.signer (
  pack_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  name text NOT NULL CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  email text CHECK (length(email) <= 254 AND email = lower(email) AND email ~ '^[^@\s]+@[^@\s]+$'),
  phone text CHECK (phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  authority text NOT NULL CONSTRAINT signer_authority_check
    CHECK (authority IN ('PARENT', 'GUARDIAN', 'ATTORNEY', 'OTHER')),
  authority_words text CHECK (length(authority_words) BETWEEN 1 AND 200 AND authority_words = btrim(authority_words)),
  CONSTRAINT signer_contact_check CHECK (num_nonnulls(email, phone) > 0),
  CONSTRAINT signer_other_check CHECK ((authority = 'OTHER') = (authority_words IS NOT NULL)),
  UNIQUE (pack_id, practice_id),
  FOREIGN KEY (pack_id, practice_id) REFERENCES transfers.signed_form (pack_id, practice_id) ON DELETE RESTRICT
);
CREATE INDEX ON transfers.signer (practice_id);

-- That Staff saw who that person is, and why they may sign. A correction replaces the words, so that a
-- mistake in them doesn't stay. The History keeps who recorded and corrected it, and when.
CREATE TABLE transfers.signer_check (
  pack_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  version integer NOT NULL DEFAULT 1 CHECK (version > 0),
  -- A description, and never the number of a document.
  seen text NOT NULL CHECK (length(seen) BETWEEN 1 AND 500 AND seen = btrim(seen)),
  checked_by uuid NOT NULL,
  checked_at timestamptz NOT NULL,
  FOREIGN KEY (pack_id, practice_id) REFERENCES transfers.signer (pack_id, practice_id) ON DELETE RESTRICT,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (checked_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.signer_check (practice_id);
CREATE INDEX ON transfers.signer_check (checked_by);

ALTER TABLE transfers.signer ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.signer USING (practice_id = core.current_practice());
ALTER TABLE transfers.signer_check ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.signer_check USING (practice_id = core.current_practice());

GRANT SELECT, INSERT ON transfers.signer TO filesacross_app;
GRANT SELECT, INSERT ON transfers.signer_check TO filesacross_app;
GRANT UPDATE (version, seen, checked_by, checked_at) ON transfers.signer_check TO filesacross_app;
