-- Whoever sent a file says whose it is when the comparison of V41 can't (FR-17, AD-8). It only adds. The release
-- before this one never asks and would fail at a file that waits, but uploads are off in production (D-94).

-- Since when somebody is asked about it. It goes with the question.
ALTER TABLE core.incoming_file ADD COLUMN asked_at timestamptz;
GRANT UPDATE (asked_at) ON core.incoming_file TO filesacross_app;
-- The owner of the table sees no practice, so for this one change its rows aren't hidden from it.
ALTER TABLE core.incoming_file NO FORCE ROW LEVEL SECURITY;
UPDATE core.incoming_file SET asked_at = now() WHERE state = 'NEEDS_CONFIRMATION';
ALTER TABLE core.incoming_file FORCE ROW LEVEL SECURITY;
ALTER TABLE core.incoming_file ADD CONSTRAINT incoming_file_asked_check
  CHECK ((asked_at IS NOT NULL) = (state = 'NEEDS_CONFIRMATION'));

-- As in V41, and a yes can be taken back: then the question is open again. Never one that nobody was asked about.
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
          OR OLD.state = 'CLEARED' AND NEW.purpose = 'RECORD' AND NEW.compared IS NOT NULL
            AND NEW.compared <> 'MATCHED'
        WHEN 'CLEARED' THEN OLD.state = 'NEEDS_CONFIRMATION'
          OR OLD.state = 'CHECKING' AND (NEW.purpose <> 'RECORD' OR NEW.compared = 'MATCHED')
        ELSE NEW.state = 'REMOVING' END) THEN
      RAISE EXCEPTION 'A file goes from one check to the next'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_steps';
    END IF;
    RETURN NEW;
  END $$;

-- "No, it's someone else's". The lists repeat those of V41 and add it. It isn't one of transfers.delivery: nobody
-- refused the file, and Staff read it in the History only.
ALTER TABLE core.refused_file
  DROP CONSTRAINT refused_file_why_check,
  ADD CONSTRAINT refused_file_why_check CHECK (why IN ('VIRUS', 'PASSWORD', 'NOT_SCANNABLE',
    'NOT_ACCEPTED', 'WRONG_KIND', 'DAMAGED', 'TOO_MUCH', 'OTHER_PERSON', 'SEVERAL_PEOPLE', 'NOT_THEIRS')),
  DROP CONSTRAINT refused_file_person_check,
  ADD CONSTRAINT refused_file_person_check
    CHECK (why NOT IN ('OTHER_PERSON', 'SEVERAL_PEOPLE', 'NOT_THEIRS') OR inner_name IS NULL);

-- A file that came in the place of a refused one isn't the right one before it is cleared or somebody says so. Until
-- then the refused one waits, and when the other one goes, it counts again from that moment on.
GRANT UPDATE (refused_at) ON core.refused_file TO filesacross_app;

ALTER TABLE transfers.delivery
  -- What sent it before, and was stopped or taken back since. A page that hears nothing tries its press again, and
  -- then nothing is sent.
  ADD COLUMN presses uuid[] NOT NULL DEFAULT '{}',
  -- When somebody answered last since it was sent. Only after that is a later question asked by email, too.
  ADD COLUMN answered_at timestamptz,
  DROP CONSTRAINT delivery_told_check,
  ADD CONSTRAINT delivery_told_check CHECK (state = 'SENT'
    OR num_nonnulls(question_told_at, delay_told_at, answered_at) = 0 AND given_up = 0),
  -- The list repeats the one of V38 and adds two.
  DROP CONSTRAINT delivery_returned_why_check,
  ADD CONSTRAINT delivery_returned_why_check CHECK (returned_why IN ('REPLACING', 'ALL_REFUSED',
    'NO_ANSWER', 'NOT_CHECKED', 'NOT_THEIRS', 'CANCELLED'));
GRANT UPDATE (presses, answered_at) ON transfers.delivery TO filesacross_app;

-- Who said of which file that it is about the right person, in the name that they typed. One row for each time that
-- it was said, only ever added. It goes with its Request. The file can go long before, so nothing links to it.
-- Nobody who helps a practice sees it, so no policy opens it for them.
CREATE TABLE transfers.file_confirmation (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  request_id uuid NOT NULL,
  file_id uuid NOT NULL,
  -- Why a person had to say it.
  compared text NOT NULL CONSTRAINT file_confirmation_compared_check
    CHECK (compared IN ('DIFFERENT', 'NOT_FOUND', 'NOT_READABLE')),
  -- Of the person who said it. Only for the people of the practice, on the page of the Request: it is in no
  -- History, email, log or list.
  name text NOT NULL CONSTRAINT file_confirmation_name_check
    CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  -- The same moment as its entry in the History, which finds it by that.
  said_at timestamptz NOT NULL,
  UNIQUE (file_id, said_at),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON transfers.file_confirmation (request_id, said_at);
CREATE INDEX ON transfers.file_confirmation (practice_id);

ALTER TABLE transfers.file_confirmation ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.file_confirmation USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.file_confirmation TO filesacross_app;

-- As in V38, and an open question counts like a refused file that nobody has answered about. A file with one
-- isn't being checked any more. The time for an answer begins again with each answer, and a refused file whose
-- replacement is there asks nothing.
GRANT SELECT (replaced_by) ON core.refused_file TO filesacross_lookup;
GRANT SELECT (asked_at) ON core.incoming_file TO filesacross_lookup;
GRANT SELECT (answered_at) ON transfers.delivery TO filesacross_lookup;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
SET ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION transfers.find_due_deliveries(at_moment timestamptz, sent_before timestamptz,
    delayed_before timestamptz, asked_before timestamptz, unanswered_before timestamptz, after_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT d.id, d.practice_id
        FROM transfers.delivery d JOIN transfers.request r ON r.id = d.request_id
          CROSS JOIN LATERAL (SELECT count(*) AS there,
              count(*) FILTER (WHERE f.state NOT IN ('CLEARED', 'NEEDS_CONFIRMATION')) AS checking,
              min(f.delete_at) AS delete_at
            FROM core.incoming_file f WHERE f.subject_id = d.id AND f.state <> 'REMOVING') f
          CROSS JOIN LATERAL (SELECT min(o.at) FILTER (WHERE d.question_told_at IS NULL
                OR o.at > d.question_told_at) AS unasked, max(o.at) AS newest
            FROM (SELECT greatest(a.asked_at, d.sent_at) AS at FROM core.incoming_file a
                WHERE a.subject_id = d.id AND a.state = 'NEEDS_CONFIRMATION'
              UNION ALL SELECT c.refused_at FROM core.refused_file c
                WHERE c.subject_id = d.id AND c.left_out_at IS NULL
                  AND NOT EXISTS (SELECT FROM core.incoming_file n
                    WHERE n.id = c.replaced_by AND n.state <> 'REMOVING')) o) q
        WHERE d.state = 'SENT' AND r.status = 'BEING_CHECKED'
          AND NOT EXISTS (SELECT FROM transfers.delivery n WHERE n.request_id = d.request_id AND n.round > d.round)
          AND (f.there = 0
            OR d.sent_at <= sent_before AND f.checking > 0
            OR f.delete_at <= at_moment + interval '1 day'
            OR d.delay_told_at IS NULL AND d.sent_at <= delayed_before AND f.checking > 0
            OR EXISTS (SELECT FROM core.refused_file c WHERE c.subject_id = d.id AND c.noted IS NULL
              AND NOT EXISTS (SELECT FROM core.incoming_file n
                WHERE n.id = c.replaced_by AND n.state <> 'REMOVING'))
            OR q.newest <= unanswered_before
              AND (d.answered_at IS NULL OR d.answered_at <= unanswered_before)
            OR q.unasked <= asked_before
              AND (d.question_told_at IS NULL OR d.answered_at >= d.question_told_at))
          AND (after_id IS NULL OR d.id > after_id)
        ORDER BY d.id LIMIT 100 $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
