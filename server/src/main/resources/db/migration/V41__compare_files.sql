-- Each file is compared with the person that it was sent for, and only one result lets it go on without a question
-- (FR-17, AD-8). It only adds. The release before this one clears a file without a result and would fail at that,
-- but uploads are off in production, so no file is there (D-94). V39 and V40 belong to other stories.

-- The four words of AD-17. What was found, or which of name and date was another one, is never stored.
ALTER TABLE core.incoming_file
  ADD COLUMN compared text CONSTRAINT incoming_file_compared_check
    CHECK (compared IN ('MATCHED', 'DIFFERENT', 'NOT_FOUND', 'NOT_READABLE'));
GRANT UPDATE (compared) ON core.incoming_file TO filesacross_app;

-- What was cleared before was never compared, so it is looked into once more. It goes back a step, which nobody
-- else can do. The owner of the table sees no practice, so for this one change its rows aren't hidden from it.
ALTER TABLE core.incoming_file NO FORCE ROW LEVEL SECURITY;
ALTER TABLE core.incoming_file DISABLE TRIGGER check_incoming_file_steps;
UPDATE core.incoming_file
  SET state = 'CHECKING', checking_since = now(), next_check = now(), check_tries = 0
  WHERE state IN ('CLEARED', 'NEEDS_CONFIRMATION');
ALTER TABLE core.incoming_file ENABLE TRIGGER check_incoming_file_steps;
ALTER TABLE core.incoming_file FORCE ROW LEVEL SECURITY;

-- What is no record has nobody that it must be about.
ALTER TABLE core.incoming_file
  ADD CONSTRAINT incoming_file_compared_state_check CHECK (purpose <> 'RECORD' OR CASE state
    WHEN 'CLEARED' THEN compared IS NOT NULL
    WHEN 'NEEDS_CONFIRMATION' THEN compared IS NOT NULL AND compared <> 'MATCHED'
    WHEN 'REMOVING' THEN true
    ELSE compared IS NULL END);

-- As in V37, and our own check clears only what it found to be right.
CREATE OR REPLACE FUNCTION core.check_incoming_file_steps() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'INSERT' THEN
      IF NEW.state <> 'UPLOADING' THEN
        RAISE EXCEPTION 'A file begins with its upload'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_steps';
      END IF;
      RETURN NEW;
    END IF;
    IF OLD.etag IS NOT NULL AND NEW.etag IS DISTINCT FROM OLD.etag THEN
      RAISE EXCEPTION 'A file that arrived stays the one that it is'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_same_object';
    END IF;
    IF NEW.compared IS DISTINCT FROM OLD.compared AND OLD.state <> 'CHECKING' THEN
      RAISE EXCEPTION 'What came of a comparison stays'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_same_result';
    END IF;
    -- In brackets, or the first THEN of the CASE would end the condition.
    IF NEW.state <> OLD.state AND NOT (CASE NEW.state
        WHEN 'SCANNING' THEN OLD.state = 'UPLOADING'
        WHEN 'CHECKING' THEN OLD.state = 'SCANNING'
        WHEN 'NEEDS_CONFIRMATION' THEN OLD.state = 'CHECKING'
        WHEN 'CLEARED' THEN OLD.state = 'NEEDS_CONFIRMATION'
          OR OLD.state = 'CHECKING' AND (NEW.purpose <> 'RECORD' OR NEW.compared = 'MATCHED')
        ELSE NEW.state = 'REMOVING' END) THEN
      RAISE EXCEPTION 'A file goes from one check to the next'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_steps';
    END IF;
    RETURN NEW;
  END $$;

-- The list repeats the one of V37 and adds two.
ALTER TABLE core.refused_file
  DROP CONSTRAINT refused_file_why_check,
  ADD CONSTRAINT refused_file_why_check CHECK (why IN ('VIRUS', 'PASSWORD', 'NOT_SCANNABLE',
    'NOT_ACCEPTED', 'WRONG_KIND', 'DAMAGED', 'TOO_MUCH', 'OTHER_PERSON', 'SEVERAL_PEOPLE')),
  -- The name of a file can be the one of the other person.
  ADD CONSTRAINT refused_file_person_check
    CHECK (why NOT IN ('OTHER_PERSON', 'SEVERAL_PEOPLE') OR inner_name IS NULL),
  -- Once it was sent without such a file, the name of that one goes, too, and only that it is missing stays.
  ALTER COLUMN name DROP NOT NULL,
  ADD CONSTRAINT refused_file_named_check
    CHECK (name IS NOT NULL OR why IN ('OTHER_PERSON', 'SEVERAL_PEOPLE'));
GRANT UPDATE (name) ON core.refused_file TO filesacross_app;

-- The list repeats the one of V38 and adds the same two.
ALTER TABLE transfers.delivery
  DROP CONSTRAINT delivery_refused_whys_check,
  ADD CONSTRAINT delivery_refused_whys_check
    CHECK (refused_whys <@ ARRAY['VIRUS', 'PASSWORD', 'NOT_SCANNABLE', 'NOT_ACCEPTED', 'WRONG_KIND', 'DAMAGED',
      'TOO_MUCH', 'OTHER_PERSON', 'SEVERAL_PEOPLE']);
