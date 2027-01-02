-- A Record arrived and a file was left out of it. Its Upload Link isn't ended then: for some days, whoever has it can
-- add what is missing, and nothing else. The time for that has a start and an end of its own, because the end that is
-- stored with the link was counted from its sending. Going back to the release before isn't possible once that happened:
-- see "Going back to a release from before Story 4.13" in infra/README.md.
ALTER TABLE core.access_grant
  ADD COLUMN adding_from timestamptz,
  -- Without what a suspension or a hold adds, as expires_at.
  ADD COLUMN adding_until timestamptz,
  ADD CONSTRAINT access_grant_adding_check CHECK (num_nonnulls(adding_from, adding_until) = 0
    OR num_nonnulls(adding_from, adding_until) = 2 AND purpose = 'UPLOAD' AND adding_from >= made_at
      AND adding_until > adding_from
      -- The longest that can be chosen, to the end of its last day.
      AND adding_until <= adding_from + interval '16 days');
GRANT UPDATE (adding_from, adding_until) ON core.access_grant TO filesacross_app;

-- Once for a link that hasn't ended, and never again: nobody makes this time longer.
CREATE FUNCTION core.refuse_other_time_to_add() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    RAISE EXCEPTION 'The time to add missing files is set once'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'access_grant_adding_once';
  END $$;
CREATE TRIGGER refuse_other_time_to_add BEFORE UPDATE OF adding_from, adding_until ON core.access_grant
  FOR EACH ROW WHEN ((NEW.adding_from, NEW.adding_until) IS DISTINCT FROM (OLD.adding_from, OLD.adding_until)
    AND (OLD.adding_from IS NOT NULL OR OLD.ended_at IS NOT NULL OR NEW.ended_at IS NOT NULL))
  EXECUTE FUNCTION core.refuse_other_time_to_add();

-- When the time of a link really ends. Whoever asks for that of an Upload Link asks here, so that no place forgets
-- that one can be for missing files only.
CREATE FUNCTION core.end_of_link(made_at timestamptz, expires_at timestamptz, adding_from timestamptz,
    adding_until timestamptz, at_moment timestamptz, basis uuid)
  RETURNS timestamptz
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT core.end_with_stops(coalesce(adding_from, made_at), coalesce(adding_until, expires_at),
          at_moment, basis) $$;
GRANT EXECUTE ON FUNCTION core.end_of_link TO filesacross_app;

-- An added file is checked and released while its Request stays at Received. So the three searches find these too, and
-- only as long as the link for them hasn't ended: with it, everything ends that was added and isn't released.
GRANT SELECT (subject_id, purpose, ended_at, adding_from) ON core.access_grant TO filesacross_lookup;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
SET ROLE filesacross_lookup;
-- Whether the link of a Request is only for missing files now, also while it is locked or its time is over. It runs
-- with the rights of the three that ask it.
CREATE FUNCTION transfers.is_for_missing_files(wanted uuid) RETURNS boolean
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (SELECT FROM core.access_grant g WHERE g.subject_id = wanted AND g.purpose = 'UPLOAD'
          AND g.ended_at IS NULL AND g.adding_from IS NOT NULL) $$;
-- Only those three ask, which belong to the same role.
REVOKE EXECUTE ON FUNCTION transfers.is_for_missing_files FROM PUBLIC;
-- As in V42, and the added ones.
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
        WHERE d.state = 'SENT' AND d.released_at IS NULL AND (r.status = 'BEING_CHECKED'
            OR r.status = 'RECEIVED' AND transfers.is_for_missing_files(r.id))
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
-- As in V45, and the added ones.
CREATE OR REPLACE FUNCTION transfers.looks_ready(wanted uuid) RETURNS boolean
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (SELECT FROM transfers.delivery d JOIN transfers.request r ON r.id = d.request_id
          WHERE d.id = wanted AND d.released_at IS NULL AND d.state = 'SENT'
            AND (r.status = 'BEING_CHECKED'
              OR r.status = 'RECEIVED' AND transfers.is_for_missing_files(r.id))
            AND NOT EXISTS (SELECT FROM transfers.delivery n
              WHERE n.request_id = d.request_id AND n.round > d.round))
        AND EXISTS (SELECT FROM core.incoming_file WHERE subject_id = wanted AND state = 'CLEARED')
        AND NOT EXISTS (SELECT FROM core.incoming_file
          WHERE subject_id = wanted AND state NOT IN ('CLEARED', 'REMOVING'))
        AND NOT EXISTS (SELECT FROM core.refused_file c
          WHERE c.subject_id = wanted AND c.left_out_at IS NULL
            AND NOT EXISTS (SELECT FROM core.incoming_file n
              WHERE n.id = c.replaced_by AND n.state <> 'REMOVING')) $$;
-- As in V33, and those whose link is for missing files.
CREATE OR REPLACE FUNCTION transfers.find_requests_to_tidy(at_moment timestamptz, after_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT r.id, r.practice_id
        FROM (SELECT entry_id, bool_or(is_held) AS is_held FROM (
              SELECT entry_id, state = 'PENDING' AND decide_by > at_moment AS is_held
                FROM transfers.address_change
              UNION ALL SELECT entry_id, false FROM transfers.past_hold) each_one GROUP BY entry_id) c
          JOIN transfers.directory_address a ON a.entry_id = c.entry_id
          JOIN transfers.request r ON r.entry_id = c.entry_id
        WHERE (r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED')
            OR r.status = 'RECEIVED' AND transfers.is_for_missing_files(r.id))
          AND CASE WHEN r.sent_mark IS DISTINCT FROM a.mark
              AND NOT transfers.is_confirmed_again(r.sent_mark, a.mark)
            THEN r.address_noted IS DISTINCT FROM 'REPLACED'
            ELSE (r.address_noted IS NOT NULL) <> c.is_held END
          AND (after_id IS NULL OR r.id > after_id)
        ORDER BY r.id LIMIT 200 $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;

-- Few links are for missing files at a time, and one job looks for them.
CREATE INDEX access_grant_adding ON core.access_grant (practice_id)
  WHERE ended_at IS NULL AND adding_from IS NOT NULL;
