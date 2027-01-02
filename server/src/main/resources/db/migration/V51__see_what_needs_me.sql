-- Staff see which Old Practices and Patients to phone (FR-21, FR-24). Why something waits is worked out each time and
-- stored nowhere. Stored are only the day until which somebody put a call off, and the calls to Patients, which nothing
-- but Staff can end. Going back to the release before is possible without undoing this: it reads neither table. Until
-- this one runs again, chosen days count for nothing and calls to Patients aren't shown. Then both are there again.
-- V49 and V50 belong to stories that were built at the same time.

-- Nobody who helps a practice sees either of them, so no policy opens them for the Super Admin.
CREATE TABLE transfers.call_again (
  request_id uuid NOT NULL,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  about text NOT NULL CHECK (about IN ('OLD_PRACTICE', 'PATIENT')),
  -- The day at the practice on which the call is back.
  until date NOT NULL,
  -- Which calls there were then: our own words, each with moments and IDs. Any other one brings the row back.
  reasons text[] NOT NULL CONSTRAINT call_again_reasons_check
    CHECK (cardinality(reasons) BETWEEN 1 AND 20 AND array_position(reasons, NULL) IS NULL
      AND length(array_to_string(reasons, '')) <= 2400),
  PRIMARY KEY (request_id, about),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON transfers.call_again (practice_id);

ALTER TABLE transfers.call_again ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.call_again USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, UPDATE (until, reasons) ON transfers.call_again TO filesacross_app;

-- Somebody must phone a Patient, or whoever signed, because no email can tell them. Neither a name nor a number is here.
CREATE TABLE transfers.patient_call (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  about text NOT NULL CHECK (about IN ('SENT', 'ARRIVED', 'PROBLEM', 'WITHDRAWN')),
  made_at timestamptz NOT NULL,
  told_at timestamptz,
  told_by uuid,
  CONSTRAINT patient_call_told_check CHECK ((told_at IS NULL) = (told_by IS NULL)),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (told_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE UNIQUE INDEX patient_call_one_open ON transfers.patient_call (request_id, about) WHERE told_at IS NULL;
CREATE INDEX patient_call_open ON transfers.patient_call (practice_id) WHERE told_at IS NULL;
CREATE INDEX ON transfers.patient_call (request_id);
CREATE INDEX ON transfers.patient_call (practice_id);
CREATE INDEX ON transfers.patient_call (told_by);

ALTER TABLE transfers.patient_call ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.patient_call USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, UPDATE (told_at, told_by) ON transfers.patient_call TO filesacross_app;

-- Who told them, and when, is said once and stays.
CREATE FUNCTION transfers.check_patient_call() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'INSERT' AND NEW.told_at IS NOT NULL OR TG_OP = 'UPDATE' AND OLD.told_at IS NOT NULL THEN
      RAISE EXCEPTION 'A call is made once, after it was needed'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'patient_call_told_once';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_patient_call BEFORE INSERT OR UPDATE ON transfers.patient_call
  FOR EACH ROW EXECUTE FUNCTION transfers.check_patient_call();

-- A Request that nobody signed can have had a call to its Patient. Without these two, nothing of it could ever be
-- deleted. The list of V40, and CALL_AGAIN_CHOSEN and PATIENT_TOLD.
DROP POLICY disposal_only_unsigned ON core.history;
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'REQUEST_DEADLINE_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED',
      'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED',
      'PRIVATE_PERSON_NOT_BELIEVED', 'NOTE_DELETED', 'RECIPIENT_MERGED',
      'SIGNING_LINK_EMAILED', 'SIGNING_LINK_RETURNED',
      'CALL_AGAIN_CHOSEN', 'PATIENT_TOLD')
    AND transfers.may_be_forgotten(subject_id));
