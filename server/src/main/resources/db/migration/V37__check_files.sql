-- Every file that arrived is scanned for viruses and then looked into, before anybody can get it (FR-17,
-- AD-8). It only adds. The release before this one knows no CHECKING and would fail at such a row, but uploads
-- are off in production, so no file is there (D-94). V35 and V36 belong to other stories.

-- After SCANNING, only the one passing result leads to CHECKING, and only a passed check to CLEARED.
-- NEEDS_CONFIRMATION is for a later check that has a question. A refused file is REMOVING at once, and what the
-- sender must know of it stands in core.refused_file.
ALTER TABLE core.incoming_file
  -- When a new scan was asked for last, and how often. The first one begins by itself when the file is
  -- complete, so until then both say nothing.
  ADD COLUMN scan_asked_at timestamptz,
  ADD COLUMN scan_tries integer NOT NULL DEFAULT 0 CHECK (scan_tries >= 0),
  -- Since the scan passed it, and when it can be looked into.
  ADD COLUMN checking_since timestamptz,
  ADD COLUMN next_check timestamptz,
  -- How often a look into it began that could say something about this file.
  ADD COLUMN check_tries integer NOT NULL DEFAULT 0 CHECK (check_tries >= 0),
  -- Until then its content can lie on the disk of the server, whatever became of it meanwhile. No other file is
  -- looked into before, so one check never meets what another one left.
  ADD COLUMN taken_until timestamptz,
  ADD CONSTRAINT incoming_file_scan_asked_check CHECK ((scan_asked_at IS NULL) = (scan_tries = 0)),
  ADD CONSTRAINT incoming_file_checking_check
    CHECK (state <> 'CHECKING' OR num_nonnulls(checking_since, next_check) = 2),
  DROP CONSTRAINT incoming_file_state_check,
  ADD CONSTRAINT incoming_file_state_check CHECK (state IN ('UPLOADING', 'SCANNING', 'CHECKING',
    'NEEDS_CONFIRMATION', 'CLEARED', 'REMOVING')),
  DROP CONSTRAINT incoming_file_finished_check,
  ADD CONSTRAINT incoming_file_finished_check CHECK (num_nonnulls(finished_at, etag) IN (0, 2)
    AND (state <> 'UPLOADING' OR finished_at IS NULL)
    AND (state IN ('UPLOADING', 'REMOVING') OR finished_at IS NOT NULL));
CREATE INDEX ON core.incoming_file (finished_at) WHERE state = 'SCANNING';
CREATE INDEX ON core.incoming_file (next_check) WHERE state = 'CHECKING';
CREATE INDEX ON core.incoming_file (taken_until) WHERE taken_until IS NOT NULL;
GRANT UPDATE (scan_asked_at, scan_tries, checking_since, next_check, check_tries, taken_until)
  ON core.incoming_file TO filesacross_app;

-- No step can be left out, not even the first, and what was scanned stays the same object.
CREATE FUNCTION core.check_incoming_file_steps() RETURNS trigger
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
    -- In brackets, or the first THEN of the CASE would end the condition.
    IF NEW.state <> OLD.state AND NOT (CASE NEW.state
        WHEN 'SCANNING' THEN OLD.state = 'UPLOADING'
        WHEN 'CHECKING' THEN OLD.state = 'SCANNING'
        WHEN 'NEEDS_CONFIRMATION' THEN OLD.state = 'CHECKING'
        WHEN 'CLEARED' THEN OLD.state IN ('CHECKING', 'NEEDS_CONFIRMATION')
        ELSE NEW.state = 'REMOVING' END) THEN
      RAISE EXCEPTION 'A file goes from one check to the next'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_steps';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_incoming_file_steps BEFORE INSERT OR UPDATE ON core.incoming_file
  FOR EACH ROW EXECUTE FUNCTION core.check_incoming_file_steps();

-- What is left of a file that wasn't accepted, for whoever sent it. The file itself goes as every other one.
-- Closed to whoever helps a practice, as the files.
CREATE TABLE core.refused_file (
  -- The one that the file had.
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  subject_id uuid NOT NULL,
  -- Can name a private person, as in core.incoming_file. Only the sender sees it.
  name text NOT NULL CONSTRAINT refused_file_name_check CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  size bigint NOT NULL CHECK (size > 0),
  why text NOT NULL CONSTRAINT refused_file_why_check CHECK (why IN ('VIRUS', 'PASSWORD', 'NOT_SCANNABLE',
    'NOT_ACCEPTED', 'WRONG_KIND', 'DAMAGED', 'TOO_MUCH')),
  -- Of the file in it that was the reason, if it was one. As the name.
  inner_name text CONSTRAINT refused_file_inner_name_check
    CHECK (length(inner_name) BETWEEN 1 AND 200 AND inner_name = btrim(inner_name)),
  refused_at timestamptz NOT NULL,
  -- When the sender chose to go on without it.
  left_out_at timestamptz,
  -- The file that was added in its place. While that one is uploaded, nobody sees this. When it arrives, this
  -- goes, and when it never does, this is there again. No reference, because that one can go first.
  replaced_by uuid
);
CREATE INDEX ON core.refused_file (practice_id);
CREATE INDEX ON core.refused_file (subject_id);
ALTER TABLE core.refused_file ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.refused_file USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, DELETE ON core.refused_file TO filesacross_app;
GRANT UPDATE (left_out_at, replaced_by) ON core.refused_file TO filesacross_app;

-- When the Super Admin was told last that files wait too long. It says nothing about any file or practice, and
-- the application reaches it only through the function: one alert a day for each kind, however many files wait.
CREATE TABLE core.scan_alert (
  kind text PRIMARY KEY CONSTRAINT scan_alert_kind_check
    CHECK (kind IN ('SCAN_LATE', 'CHECK_LATE', 'REMOVAL_LATE')),
  -- What the email is about.
  id uuid NOT NULL,
  alerted_at timestamptz NOT NULL
);
CREATE FUNCTION core.note_scan_alert(wanted_kind text, alert_id uuid, at_moment timestamptz) RETURNS boolean
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT core.is_platform() THEN
      RAISE EXCEPTION 'Only the platform alerts itself' USING ERRCODE = 'insufficient_privilege';
    END IF;
    INSERT INTO core.scan_alert AS a (kind, id, alerted_at) VALUES (wanted_kind, alert_id, at_moment)
      ON CONFLICT (kind) DO UPDATE SET id = excluded.id, alerted_at = excluded.alerted_at
        WHERE a.alerted_at <= excluded.alerted_at - interval '24 hours';
    RETURN FOUND;
  END $$;
GRANT EXECUTE ON FUNCTION core.note_scan_alert TO filesacross_app;

-- What crosses practices: see V4. A result names only the stored file.
GRANT SELECT (id, subject_id, stored_name, finished_at, scan_asked_at, scan_tries, checking_since, next_check,
  check_tries, taken_until, removing_since, cancelled_at) ON core.incoming_file TO filesacross_lookup;
CREATE FUNCTION core.find_incoming_file(wanted_name uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.incoming_file WHERE stored_name = wanted_name $$;
-- Those that need a new scan, the oldest first.
CREATE FUNCTION core.find_due_scans(asked_before timestamptz, most_tries integer)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.incoming_file
        WHERE state = 'SCANNING' AND coalesce(scan_asked_at, finished_at) <= asked_before
          AND scan_tries < most_tries
        ORDER BY finished_at, id LIMIT 50 $$;
-- The one that is looked into next, or none while one is. Nobody holds up the others: those with fewer tries come
-- first, then those that were sent for something else than the last one, and then those that are due for longest: so
-- each has its turn also while the check doesn't begin at all, which costs no try.
CREATE FUNCTION core.find_due_check(at_moment timestamptz, last_subject uuid, left_alone uuid[])
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.incoming_file
        WHERE state = 'CHECKING' AND next_check <= at_moment AND id <> ALL (left_alone)
          AND NOT EXISTS (SELECT FROM core.incoming_file WHERE taken_until > at_moment)
        ORDER BY check_tries, subject_id IS NOT DISTINCT FROM last_subject, next_check, finished_at, id
        LIMIT 1 $$;
-- Those whose content can still lie on the disk, for a server that begins anew.
CREATE FUNCTION core.find_taken_files(at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.incoming_file WHERE taken_until > at_moment ORDER BY id $$;
-- How many wait too long, for the alert.
CREATE FUNCTION core.count_late_files(scan_before timestamptz, check_before timestamptz,
    removal_before timestamptz)
  RETURNS TABLE (found_kind text, found_count bigint)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT kind, count(*) FROM (
          SELECT 'SCAN_LATE' AS kind FROM core.incoming_file
            WHERE state = 'SCANNING' AND finished_at <= scan_before
          UNION ALL
          SELECT 'CHECK_LATE' FROM core.incoming_file
            WHERE state = 'CHECKING' AND checking_since <= check_before
          UNION ALL
          SELECT 'REMOVAL_LATE' FROM core.incoming_file
            WHERE state = 'REMOVING' AND coalesce(cancelled_at, removing_since) <= removal_before) one
        GROUP BY kind ORDER BY kind $$;
GRANT EXECUTE ON FUNCTION core.find_incoming_file, core.find_due_scans, core.find_due_check,
  core.find_taken_files, core.count_late_files TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_incoming_file OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_due_scans OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_due_check OWNER TO filesacross_lookup;
ALTER FUNCTION core.find_taken_files OWNER TO filesacross_lookup;
ALTER FUNCTION core.count_late_files OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;

-- The alert for the Super Admin that files wait too long. It is about no practice, and says only how many. The
-- lists repeat those of V36, that of the platform the one of V15 and that of the reader the one of V32, and add
-- this one.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE')),
  DROP CONSTRAINT email_platform_check,
  ADD CONSTRAINT email_platform_check CHECK (practice_id IS NOT NULL
    OR template IN ('SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED', 'PASSKEY_REMOVED',
    'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'SCANS_LATE')),
  ADD CONSTRAINT email_scans_check CHECK (template <> 'SCANS_LATE' OR practice_id IS NULL),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE')) = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
        'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'SCANS_LATE')
      OR num_nonnulls(recipient, closed_link) = 0),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN',
        'SCANS_LATE') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER') THEN 3
      ELSE 4 END);
