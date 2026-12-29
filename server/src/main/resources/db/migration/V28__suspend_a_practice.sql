-- The Super Admin suspends a practice, or stops only its new Requests. It adds a table, rules and rights,
-- so the release before it works with it too. V27, with which an Old Practice types a Reference, adds no
-- email. So the lists of emails below repeat those of V20, V23 and V24, and add one.

-- Until now nobody could suspend a practice or switch it off. Where somebody did it by hand, nothing says
-- since when or why, and no page could end it. So this stops, and whoever did it must decide first. The
-- owner sees these rows only without FORCE.
ALTER TABLE core.practice NO FORCE ROW LEVEL SECURITY;
ALTER TABLE core.practice_product NO FORCE ROW LEVEL SECURITY;
DO $$ BEGIN
  IF EXISTS (SELECT FROM core.practice WHERE status <> 'ACTIVE')
    OR EXISTS (SELECT FROM core.practice_product WHERE NOT switched_on) THEN
    RAISE EXCEPTION 'A practice is suspended or switched off already, and nothing says since when or why'
      USING HINT = 'Make it active and switch it on, update, and then suspend or stop it on its page.';
  END IF;
END $$;
ALTER TABLE core.practice FORCE ROW LEVEL SECURITY;
ALTER TABLE core.practice_product FORCE ROW LEVEL SECURITY;

-- Each time that a practice was stopped, with its start and its end. A practice can have one open row of
-- each kind. A closed one stays as it is for ever, because deadlines are worked out from it.
CREATE TABLE core.practice_stop (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  kind text NOT NULL CHECK (kind IN ('SUSPENDED', 'NO_NEW_REQUESTS')),
  -- The Super Admin's own words. No practice reads them, and they are never in the History.
  reason text NOT NULL CHECK (length(reason) BETWEEN 1 AND 500 AND reason = btrim(reason)),
  started_at timestamptz NOT NULL,
  -- The Super Admin, who belongs to no practice.
  started_by uuid NOT NULL,
  ended_at timestamptz,
  ended_by uuid,
  -- When the Super Admin was last reminded that it is still suspended.
  reminded_at timestamptz,
  CONSTRAINT practice_stop_end_check
    CHECK (num_nonnulls(ended_at, ended_by) IN (0, 2) AND ended_at >= started_at),
  CONSTRAINT practice_stop_reminded_check CHECK (kind = 'SUSPENDED' OR reminded_at IS NULL)
);
CREATE UNIQUE INDEX practice_stop_one_open ON core.practice_stop (practice_id, kind) WHERE ended_at IS NULL;
CREATE INDEX ON core.practice_stop (practice_id, started_at);
ALTER TABLE core.practice_stop ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.practice_stop USING (practice_id = core.current_practice());
-- Everything but the reason.
GRANT SELECT (id, practice_id, kind, started_at, started_by, ended_at, ended_by, reminded_at), INSERT,
  UPDATE (ended_at, ended_by, reminded_at) ON core.practice_stop TO filesacross_app;

-- Neither the start nor what is closed ever changes. The application can't add one that is over already or
-- began long ago, which would make deadlines longer. The 5 minutes are for clocks that differ. Nor can it
-- name somebody of the practice as whoever did it. Such a person is visible in the scope of the practice,
-- and the Super Admin isn't.
CREATE FUNCTION core.check_practice_stop() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'UPDATE' AND (OLD.ended_at IS NOT NULL
      OR (NEW.id, NEW.practice_id, NEW.kind, NEW.reason, NEW.started_at, NEW.started_by)
        IS DISTINCT FROM (OLD.id, OLD.practice_id, OLD.kind, OLD.reason, OLD.started_at, OLD.started_by)) THEN
      RAISE EXCEPTION 'What was stopped stays as it was'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'practice_stop_stays';
    END IF;
    IF current_user = 'filesacross_app' AND (TG_OP = 'INSERT'
        AND (NEW.ended_at IS NOT NULL OR NEW.started_at < now() - interval '5 minutes')
      OR EXISTS (SELECT FROM core.person WHERE id IN (NEW.started_by, NEW.ended_by))) THEN
      RAISE EXCEPTION 'Only the Super Admin stops a practice, and only from now on'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'practice_stop_only_platform';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_practice_stop BEFORE UPDATE ON core.practice_stop
  FOR EACH ROW EXECUTE FUNCTION core.check_practice_stop();
-- Afterwards, so that the policy above refuses a row of another practice first, as in every table.
CREATE TRIGGER check_new_practice_stop AFTER INSERT ON core.practice_stop
  FOR EACH ROW EXECUTE FUNCTION core.check_practice_stop();

-- The two values that the gate reads. The application can change them now, but only so that they say what
-- the rows above say. The first half is needed because whoever helps a practice doesn't see those rows, and
-- "none seen" would look like "ended". It proves nothing about who pressed: the gate does.
CREATE FUNCTION core.check_stop() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    practice uuid;
    wanted text;
    is_stopped boolean;
  BEGIN
    IF current_user <> 'filesacross_app' THEN
      RETURN NEW;
    END IF;
    IF TG_TABLE_NAME = 'practice' THEN
      practice := NEW.id;
      wanted := 'SUSPENDED';
      is_stopped := NEW.status = 'SUSPENDED';
    ELSE
      practice := NEW.practice_id;
      wanted := 'NO_NEW_REQUESTS';
      is_stopped := NOT NEW.switched_on;
    END IF;
    IF core.current_practice() IS DISTINCT FROM practice
      OR is_stopped <> EXISTS (SELECT FROM core.practice_stop s
        WHERE s.practice_id = practice AND s.kind = wanted AND s.ended_at IS NULL) THEN
      RAISE EXCEPTION 'A practice is stopped exactly as long as core.practice_stop says so'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'practice_stopped_as_written';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_stop BEFORE UPDATE OF status ON core.practice
  FOR EACH ROW EXECUTE FUNCTION core.check_stop();
CREATE TRIGGER check_stop BEFORE UPDATE OF switched_on ON core.practice_product
  FOR EACH ROW EXECUTE FUNCTION core.check_stop();
GRANT UPDATE (status) ON core.practice TO filesacross_app;
GRANT UPDATE (switched_on) ON core.practice_product TO filesacross_app;

-- Also when it ends: a code that was asked for at the moment of the suspension isn't seen by it.
DROP TRIGGER end_link_visits ON core.practice;
CREATE TRIGGER end_link_visits AFTER UPDATE OF status ON core.practice
  FOR EACH ROW WHEN (NEW.status = 'SUSPENDED' OR OLD.status = 'SUSPENDED')
  EXECUTE FUNCTION core.end_link_visits();

-- When a deadline of the practice of the transaction really ends: later by the time that it was suspended
-- between the start and the end. The stored end never changes, so nothing is left to do after a suspension,
-- and nothing can count twice. Time that lies in two suspensions counts once. One that began when the time
-- was over already doesn't count, so nothing comes back. Nor does time that hasn't passed yet, also when
-- an end lies ahead because a clock was wrong ("least" ignores NULL, which is one that is still open).
-- Whoever holds a deadline for another reason (AD-14) adds that time to the ranges here, and never adds two
-- results.
CREATE FUNCTION core.end_with_stops(starts_at timestamptz, ends_at timestamptz, at_moment timestamptz)
  RETURNS timestamptz
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$
    -- In seconds, because a day isn't always 24 hours.
    SELECT ends_at + interval '1 second' * coalesce(
      sum(seconds) FILTER (WHERE began < ends_at + interval '1 second' * seconds_before), 0)
    FROM (
      SELECT began, seconds, coalesce(sum(seconds) OVER (
          ORDER BY began ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS seconds_before
      FROM (
        SELECT lower(span) AS began, extract(epoch FROM upper(span) - lower(span)) AS seconds
        FROM unnest((
          SELECT range_agg(tstzrange(greatest(s.started_at, starts_at), least(s.ended_at, at_moment)))
          FROM core.practice_stop s
          WHERE s.practice_id = core.current_practice() AND s.kind = 'SUSPENDED'
            AND least(s.ended_at, at_moment) > greatest(s.started_at, starts_at))) AS span) each_one) in_order
  $$;
GRANT EXECUTE ON FUNCTION core.end_with_stops TO filesacross_app;

-- For the Super Admin, with the reason, the newest first. Within a practice, or without any, it is empty.
GRANT SELECT (id, practice_id, kind, reason, started_at, started_by, ended_at, ended_by)
  ON core.practice_stop TO filesacross_lookup;
CREATE POLICY lookup ON core.practice_stop FOR SELECT TO filesacross_lookup USING (true);
CREATE FUNCTION core.list_practice_stops()
  RETURNS TABLE (found_practice_id uuid, found_id uuid, found_kind text, found_reason text,
    found_started_at timestamptz, found_started_by uuid, found_ended_at timestamptz, found_ended_by uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT practice_id, id, kind, reason, started_at, started_by, ended_at, ended_by
        FROM core.practice_stop WHERE core.is_platform() ORDER BY started_at DESC, id DESC $$;
GRANT EXECUTE ON FUNCTION core.list_practice_stops TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.list_practice_stops OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;

-- The reminder that a practice is still suspended. It goes to the Super Admin, whose address is looked up
-- when it is sent, and "about_id" is the row above.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check CHECK (
    (template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED')) = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED')
      OR num_nonnulls(recipient, closed_link) = 0),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST') THEN 3 ELSE 4 END);
