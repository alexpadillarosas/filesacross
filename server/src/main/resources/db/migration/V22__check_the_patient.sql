-- That Staff checked who the Patient is. It adds a table, and widens two rules: for which reasons Staff can
-- close a Request, and which entries of the History go with what was never signed. The release before it
-- works with it too, but only until somebody has recorded such a check, or closed a Request because they
-- don't believe that the person is the Patient: that release would leave a check as it is when the name or
-- the date of birth changes, and doesn't know that reason. From then on, only this release or a newer one
-- may run.

-- One for each signature, before it or after it, so it counts for every Request of the pack. One that was
-- withdrawn, or that ended because of other details or because somebody doesn't believe it, stays as a
-- row that says so: its version goes on, so that an older page is always noticed. There is no place for the
-- number or a copy of a document, or for words of anybody.
CREATE TABLE transfers.patient_check (
  pack_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  version integer NOT NULL DEFAULT 1 CHECK (version > 0),
  state text NOT NULL CONSTRAINT patient_check_state_check
    CHECK (state IN ('RECORDED', 'WITHDRAWN', 'DETAILS_CHANGED', 'NOT_BELIEVED')),
  -- Either a photo ID was seen, or the details are the same as in the practice's own file.
  kind text NOT NULL CONSTRAINT patient_check_kind_check
    CHECK (kind IN ('PHOTO_ID_IN_PERSON', 'PHOTO_ID_ON_VIDEO_CALL', 'MATCHED')),
  -- The answer to "Was this patient known to you before this request?". The own file is only enough with
  -- a yes, and the question is only asked for it.
  known_before boolean CONSTRAINT patient_check_known_check CHECK (known_before),
  checked_by uuid NOT NULL,
  checked_at timestamptz NOT NULL,
  CONSTRAINT patient_check_matched_check CHECK ((kind = 'MATCHED') = (known_before IS NOT NULL)),
  -- It goes with its pack, which only the deletion of what was never signed can remove.
  FOREIGN KEY (pack_id, practice_id) REFERENCES transfers.signing_pack (id, practice_id) ON DELETE CASCADE,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (checked_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.patient_check (practice_id);
CREATE INDEX ON transfers.patient_check (checked_by);

ALTER TABLE transfers.patient_check ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.patient_check USING (practice_id = core.current_practice());

GRANT SELECT, INSERT ON transfers.patient_check TO filesacross_app;
GRANT UPDATE (version, state, kind, known_before, checked_by, checked_at)
  ON transfers.patient_check TO filesacross_app;

-- One more reason for closing a Request.
ALTER TABLE transfers.request
  DROP CONSTRAINT request_closed_choice_check,
  ADD CONSTRAINT request_closed_choice_check CHECK (closed_choice IN ('NOT_NEEDED', 'ENTERED_TWICE',
    'WRONG_DETAILS', 'NOT_REACHED', 'NOT_BELIEVED', 'OTHER'));

-- What a pack that nobody signed can have in its History now. The rest is as before.
DROP POLICY disposal_only_unsigned ON core.history;
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED',
      'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED',
      'PRIVATE_PERSON_NOT_BELIEVED')
    AND transfers.may_be_forgotten(subject_id));
