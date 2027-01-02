-- Requests, and the pack that one signature is for: one Patient and one Request for each chosen Old
-- Practice (AD-15). It only adds, so the release before it works with it too.

-- The Patient's details stand only here.
CREATE TABLE transfers.signing_pack (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  -- Goes up with each change, so that an older form or page is noticed.
  version integer NOT NULL DEFAULT 1 CHECK (version > 0),
  patient_name text NOT NULL CHECK (length(patient_name) BETWEEN 1 AND 200 AND patient_name = btrim(patient_name)),
  date_of_birth date NOT NULL CHECK (date_of_birth >= '1880-01-01'),
  -- For a Patient whom an Old Practice knows by another name.
  previous_name text CHECK (length(previous_name) BETWEEN 1 AND 200 AND previous_name = btrim(previous_name)),
  -- What is compared, as in the Directory. One sign can become several words.
  name_words text NOT NULL GENERATED ALWAYS AS (transfers.words_of(patient_name)) STORED CHECK (length(name_words) <= 200),
  previous_name_words text GENERATED ALWAYS AS (transfers.words_of(previous_name)) STORED CHECK (length(previous_name_words) <= 200),
  patient_email text CHECK (length(patient_email) <= 254 AND patient_email = lower(patient_email)
    AND patient_email ~ '^[^@\s]+@[^@\s]+$'),
  patient_phone text CHECK (patient_phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  someone_else_signs boolean NOT NULL,
  -- Only for the practice itself: never on a form, in an email or for an Old Practice.
  appointment_date date,
  -- When the first Request of it was signed. From then on, nothing that was signed can change. One from
  -- the website is signed before it gets here, so it can have this from its beginning.
  signed_at timestamptz,
  -- The form on the screen that made it, so that the same form sent twice makes one.
  form_id uuid NOT NULL,
  -- Epic 7 loosens this and entry_id below, for what nobody of the practice prepared.
  prepared_by uuid NOT NULL,
  prepared_at timestamptz NOT NULL,
  CHECK (num_nonnulls(patient_email, patient_phone) > 0),
  UNIQUE (id, practice_id),
  UNIQUE (practice_id, form_id),
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (prepared_by, practice_key) REFERENCES core.person (id, practice_key)
);
-- For the Patient who has an open Request already.
CREATE INDEX ON transfers.signing_pack (practice_id, date_of_birth);
CREATE INDEX ON transfers.signing_pack (prepared_by);

-- Whoever writes, what was signed stays as it was. The appointment isn't on the form.
CREATE FUNCTION transfers.keep_signed() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF OLD.signed_at IS NOT NULL
        AND (NEW.signed_at, NEW.patient_name, NEW.date_of_birth, NEW.previous_name, NEW.patient_email,
             NEW.patient_phone, NEW.someone_else_signs)
          IS DISTINCT FROM (OLD.signed_at, OLD.patient_name, OLD.date_of_birth, OLD.previous_name,
             OLD.patient_email, OLD.patient_phone, OLD.someone_else_signs) THEN
      RAISE EXCEPTION 'What was signed cannot change'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'signing_pack_signed';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER keep_signed BEFORE UPDATE ON transfers.signing_pack
  FOR EACH ROW EXECUTE FUNCTION transfers.keep_signed();

-- The status table of the product requirements: every change that is possible, and no other one. The
-- reasons are those of a Request that is being closed, or that was closed. StatusTable has the same
-- rows, and a test compares the two.
CREATE FUNCTION transfers.allows_status(old_status text, new_status text, reason text) RETURNS boolean
  LANGUAGE sql IMMUTABLE PARALLEL SAFE
  RETURN EXISTS (SELECT FROM (VALUES
    (NULL, 'WAITING_FOR_SIGNATURE', NULL::text[]),
    (NULL, 'NEW_FROM_WEBSITE', NULL),
    ('WAITING_FOR_SIGNATURE', 'READY_TO_SEND', NULL),
    ('WAITING_FOR_SIGNATURE', 'COMPLETE', NULL),
    ('WAITING_FOR_SIGNATURE', 'CLOSED', '{WITHDRAWN,CLOSED_BY_STAFF,NOT_SIGNED}'),
    ('NEW_FROM_WEBSITE', 'READY_TO_SEND', NULL),
    ('NEW_FROM_WEBSITE', 'COMPLETE', NULL),
    ('NEW_FROM_WEBSITE', 'CLOSED', '{WITHDRAWN,CLOSED_BY_STAFF,NOT_OUR_PATIENT}'),
    ('READY_TO_SEND', 'SENT', NULL),
    ('READY_TO_SEND', 'COMPLETE', NULL),
    ('READY_TO_SEND', 'CLOSED', '{WITHDRAWN,CLOSED_BY_STAFF,NOT_SENT_IN_TIME}'),
    ('SENT', 'SENT', NULL),
    ('SENT', 'OPENED', NULL),
    ('SENT', 'COMPLETE', NULL),
    ('SENT', 'CLOSED', '{WITHDRAWN,CLOSED_BY_STAFF,EXPIRED}'),
    ('OPENED', 'SENT', NULL),
    ('OPENED', 'CANNOT_UPLOAD', NULL),
    ('OPENED', 'REFUSED', NULL),
    ('OPENED', 'BEING_CHECKED', NULL),
    ('OPENED', 'COMPLETE', NULL),
    ('OPENED', 'CLOSED', '{WITHDRAWN,CLOSED_BY_STAFF,EXPIRED}'),
    ('CANNOT_UPLOAD', 'SENT', NULL),
    ('CANNOT_UPLOAD', 'OPENED', NULL),
    ('CANNOT_UPLOAD', 'BEING_CHECKED', NULL),
    ('CANNOT_UPLOAD', 'COMPLETE', NULL),
    ('CANNOT_UPLOAD', 'CLOSED', '{WITHDRAWN,CLOSED_BY_STAFF,EXPIRED}'),
    ('REFUSED', 'SENT', NULL),
    ('REFUSED', 'COMPLETE', NULL),
    ('REFUSED', 'CLOSED', '{WITHDRAWN,CLOSED_BY_STAFF}'),
    ('BEING_CHECKED', 'SENT', NULL),
    ('BEING_CHECKED', 'OPENED', NULL),
    ('BEING_CHECKED', 'RECEIVED', NULL),
    ('BEING_CHECKED', 'COMPLETE', NULL),
    ('BEING_CHECKED', 'CLOSED', '{WITHDRAWN,CLOSED_BY_STAFF}'),
    ('RECEIVED', 'RECEIVED', NULL),
    ('RECEIVED', 'SENT', NULL),
    ('RECEIVED', 'NOT_COLLECTED', NULL),
    ('RECEIVED', 'COMPLETE', NULL),
    ('NOT_COLLECTED', 'SENT', NULL),
    ('NOT_COLLECTED', 'CLOSED', '{CLOSED_BY_STAFF}'),
    ('COMPLETE', 'SENT', NULL),
    ('CLOSED', 'WAITING_FOR_SIGNATURE', '{CLOSED_BY_STAFF}'),
    ('CLOSED', 'NEW_FROM_WEBSITE', '{CLOSED_BY_STAFF}'),
    ('CLOSED', 'READY_TO_SEND', '{CLOSED_BY_STAFF,EXPIRED}')
  ) AS allowed (old_one, new_one, reasons)
  WHERE old_one IS NOT DISTINCT FROM old_status AND new_one = new_status
    AND CASE WHEN reasons IS NULL THEN reason IS NULL ELSE reason = ANY (reasons) END);
GRANT EXECUTE ON FUNCTION transfers.allows_status TO filesacross_app;

CREATE TABLE transfers.request (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  pack_id uuid NOT NULL,
  -- The Old Practice.
  entry_id uuid NOT NULL REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  -- For people, in every practice. By chance, without characters that look alike and without vowels.
  reference text NOT NULL UNIQUE CHECK (reference ~ '^[2-9CDFGHJKMNPQRTVWXY]{3}-[2-9CDFGHJKMNPQRTVWXY]{3}$'),
  status text NOT NULL CHECK (status IN ('WAITING_FOR_SIGNATURE', 'NEW_FROM_WEBSITE', 'READY_TO_SEND',
    'SENT', 'OPENED', 'CANNOT_UPLOAD', 'REFUSED', 'BEING_CHECKED', 'RECEIVED', 'NOT_COLLECTED',
    'COMPLETE', 'CLOSED')),
  status_since timestamptz NOT NULL,
  closed_reason text CHECK (closed_reason IN ('WITHDRAWN', 'EXPIRED', 'NOT_OUR_PATIENT', 'NOT_SIGNED',
    'NOT_SENT_IN_TIME', 'CLOSED_BY_STAFF')),
  created_at timestamptz NOT NULL,
  CHECK ((status = 'CLOSED') = (closed_reason IS NOT NULL)),
  UNIQUE (id, practice_id),
  FOREIGN KEY (pack_id, practice_id) REFERENCES transfers.signing_pack (id, practice_id) ON DELETE RESTRICT
);
CREATE INDEX ON transfers.request (practice_id, created_at);
CREATE INDEX ON transfers.request (entry_id);
-- One form never names the same Old Practice twice.
CREATE UNIQUE INDEX request_once_in_pack ON transfers.request (pack_id, entry_id) WHERE status <> 'CLOSED';

-- Whoever writes a status, only a change of the table above is possible.
CREATE FUNCTION transfers.check_status() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT transfers.allows_status(OLD.status, NEW.status, coalesce(NEW.closed_reason, OLD.closed_reason)) THEN
      RAISE EXCEPTION 'This change of a status is not in the table'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'request_status_table';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_status BEFORE INSERT OR UPDATE OF status, closed_reason ON transfers.request
  FOR EACH ROW EXECUTE FUNCTION transfers.check_status();

ALTER TABLE transfers.signing_pack ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.signing_pack USING (practice_id = core.current_practice());
ALTER TABLE transfers.request ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.request USING (practice_id = core.current_practice());

GRANT SELECT, INSERT ON transfers.signing_pack, transfers.request TO filesacross_app;
GRANT UPDATE (version, patient_name, date_of_birth, previous_name, patient_email, patient_phone,
  someone_else_signs, appointment_date, signed_at) ON transfers.signing_pack TO filesacross_app;
GRANT UPDATE (status, status_since, closed_reason) ON transfers.request TO filesacross_app;
