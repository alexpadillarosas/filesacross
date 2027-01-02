-- What passed every check is released to the practice, all of it at once, and its sender gets a receipt (FR-19,
-- AD-7, AD-17). Going back to the release before is possible until something was released, and not after it: that
-- release doesn't know PASSED, would delete such a file when its time is over, and fails on the two new emails. It
-- also needs that no Delivery has copying_since any more: that release knows nothing of copies, so they would stay
-- for good. Uploads are off in production, so nothing is released there (D-94).

-- A released file lies in another store, under the same name, and only then is the first one removed. The name that
-- its sender gave it stays, because the practice downloads it with that.
ALTER TABLE core.incoming_file
  ADD COLUMN passed_at timestamptz,
  -- When the store that it arrived in had nothing left of it.
  ADD COLUMN original_gone_at timestamptz,
  -- When the scanner said that it has a virus although it had passed before. Of a released one, which stays.
  ADD COLUMN virus_found_at timestamptz,
  -- The list of V37, and PASSED.
  DROP CONSTRAINT incoming_file_state_check,
  ADD CONSTRAINT incoming_file_state_check CHECK (state IN ('UPLOADING', 'SCANNING', 'CHECKING',
    'NEEDS_CONFIRMATION', 'CLEARED', 'PASSED', 'REMOVING')),
  -- As in V34, and the store is also asked to remove the original of a released one.
  DROP CONSTRAINT incoming_file_removing_check,
  ADD CONSTRAINT incoming_file_removing_check CHECK (
    (removing_since IS NOT NULL) = (state = 'REMOVING')
    AND (next_try IS NOT NULL) = (state = 'REMOVING' OR state = 'PASSED' AND original_gone_at IS NULL)
    AND (state = 'REMOVING') = (name IS NULL) AND (state = 'REMOVING' OR cancelled_at IS NULL)),
  ADD CONSTRAINT incoming_file_passed_check CHECK (CASE state WHEN 'PASSED' THEN passed_at IS NOT NULL
    WHEN 'REMOVING' THEN passed_at IS NOT NULL OR num_nonnulls(original_gone_at, virus_found_at) = 0
    ELSE num_nonnulls(passed_at, original_gone_at, virus_found_at) = 0 END),
  -- As in V41, and what is released has a result, too.
  DROP CONSTRAINT incoming_file_compared_state_check,
  ADD CONSTRAINT incoming_file_compared_state_check CHECK (purpose <> 'RECORD' OR CASE state
    WHEN 'CLEARED' THEN compared IS NOT NULL
    WHEN 'PASSED' THEN compared IS NOT NULL
    WHEN 'NEEDS_CONFIRMATION' THEN compared IS NOT NULL AND compared <> 'MATCHED'
    WHEN 'REMOVING' THEN true
    ELSE compared IS NULL END);
CREATE INDEX ON core.incoming_file (next_try) WHERE state = 'PASSED' AND next_try IS NOT NULL;
GRANT UPDATE (passed_at, original_gone_at, virus_found_at) ON core.incoming_file TO filesacross_app;

-- As in V42, and only what is cleared can be released. From then on it can only be removed.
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
        WHEN 'PASSED' THEN OLD.state = 'CLEARED'
        ELSE NEW.state = 'REMOVING' END) THEN
      RAISE EXCEPTION 'A file goes from one check to the next'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_steps';
    END IF;
    RETURN NEW;
  END $$;

ALTER TABLE transfers.delivery
  -- Since when copies of its files can exist in the store of the practice. It goes only when they are deleted or
  -- the files are released.
  ADD COLUMN copying_since timestamptz,
  -- Who copies or deletes copies now, and until when nobody else may.
  ADD COLUMN copy_run uuid,
  ADD COLUMN copy_until timestamptz,
  ADD COLUMN copy_tries integer NOT NULL DEFAULT 0 CHECK (copy_tries >= 0),
  ADD COLUMN copy_next_at timestamptz,
  -- What is tried without success, or is under way, and since when: to release it, or to delete copies of what
  -- can't be released. Only for the alert that it takes too long.
  ADD COLUMN trying text CONSTRAINT delivery_trying_check CHECK (trying IN ('RELEASE', 'REMOVAL')),
  ADD COLUMN trying_since timestamptz,
  ADD CONSTRAINT delivery_trying_since_check CHECK ((trying IS NULL) = (trying_since IS NULL)),
  -- When the practice got all of it. With that, why each file is missing that its sender left out, without
  -- anything else about it: what stood in core.refused_file goes with the link. Empty for a complete one.
  ADD COLUMN released_at timestamptz,
  ADD COLUMN left_out text[] CONSTRAINT delivery_left_out_check
    -- The list of refused_whys in V41.
    CHECK (left_out <@ ARRAY['VIRUS', 'PASSWORD', 'NOT_SCANNABLE', 'NOT_ACCEPTED', 'WRONG_KIND', 'DAMAGED',
      'TOO_MUCH', 'OTHER_PERSON', 'SEVERAL_PEOPLE']),
  ADD CONSTRAINT delivery_copy_run_check CHECK ((copy_run IS NULL) = (copy_until IS NULL)
    AND (copy_run IS NULL OR copying_since IS NOT NULL)),
  ADD CONSTRAINT delivery_released_check CHECK ((released_at IS NULL) = (left_out IS NULL)
    AND (released_at IS NULL OR state = 'SENT' AND num_nonnulls(copying_since, copy_run, copy_next_at, trying) = 0)),
  ADD CONSTRAINT delivery_id_request_id_practice_id_key UNIQUE (id, request_id, practice_id);
GRANT UPDATE (copying_since, copy_run, copy_until, copy_tries, copy_next_at, trying, trying_since, released_at,
  left_out) ON transfers.delivery TO filesacross_app;
CREATE INDEX ON transfers.delivery (copying_since) WHERE copying_since IS NOT NULL;
CREATE INDEX ON transfers.delivery (trying_since) WHERE trying_since IS NOT NULL;

-- As in V38, and what the practice has stays as it is, for good: no way back, no other number of missing files. The
-- story that deletes finished Requests (6.16) must give it a way out here, too.
CREATE OR REPLACE FUNCTION transfers.check_delivery() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF OLD.released_at IS NOT NULL THEN
      RAISE EXCEPTION 'What was released stays as it is'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_released_stays';
    END IF;
    IF OLD.state <> 'DRAFT' AND (TG_OP = 'DELETE' OR CASE NEW.state
        WHEN 'DRAFT' THEN NEW.returned_why IS NULL
        ELSE (NEW.kind, NEW.sender_name, NEW.press, NEW.sent_at)
          IS DISTINCT FROM (OLD.kind, OLD.sender_name, OLD.press, OLD.sent_at) END) THEN
      RAISE EXCEPTION 'What was sent stays as it is'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_sent_stays';
    END IF;
    IF OLD.state = 'DRAFT' AND TG_OP = 'UPDATE' AND NEW.released_at IS NOT NULL THEN
      RAISE EXCEPTION 'Only what was sent is released'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_sent_first';
    END IF;
    RETURN CASE TG_OP WHEN 'DELETE' THEN OLD ELSE NEW END;
  END $$;

-- All of it or nothing, also when a later program does only half: a file has passed exactly when its Delivery is
-- released. It looks at the end of the transaction, so the order in it doesn't matter. The story that deletes what
-- nobody confirmed (4.8) makes a file REMOVING, which this allows. The one that deletes finished Requests (6.16)
-- removes the files that way first, then the receipts, the Deliveries and the Request: this looks only at files that
-- are there, so only check_delivery needs a way out.
CREATE FUNCTION transfers.check_whole_release() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    about uuid;
    is_released boolean;
  BEGIN
    IF TG_TABLE_NAME = 'delivery' THEN
      about := NEW.id;
    ELSE
      about := NEW.subject_id;
    END IF;
    SELECT released_at IS NOT NULL INTO is_released FROM transfers.delivery WHERE id = about;
    IF EXISTS (SELECT FROM core.incoming_file WHERE subject_id = about AND purpose = 'RECORD'
          AND CASE WHEN is_released THEN state NOT IN ('PASSED', 'REMOVING') ELSE state = 'PASSED' END)
        OR TG_TABLE_NAME = 'delivery' AND is_released
          AND NOT EXISTS (SELECT FROM core.incoming_file WHERE subject_id = about AND state = 'PASSED') THEN
      RAISE EXCEPTION 'All files of a delivery are released together with it'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_released_whole';
    END IF;
    RETURN NULL;
  END $$;
CREATE CONSTRAINT TRIGGER check_whole_release AFTER INSERT OR UPDATE OF state ON core.incoming_file
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW WHEN (NEW.purpose = 'RECORD' AND NEW.state <> 'REMOVING')
  EXECUTE FUNCTION transfers.check_whole_release();
CREATE CONSTRAINT TRIGGER check_whole_release AFTER UPDATE OF released_at ON transfers.delivery
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW WHEN (NEW.released_at IS NOT NULL) EXECUTE FUNCTION transfers.check_whole_release();

-- The receipt that the sender got, as it was emailed, with the name of whoever sent the files. It is a file with its
-- hash in the store of the Signed Forms. Only ever added, and it goes with its Request (6.16). Nobody who helps a
-- practice sees it, so no policy opens it for them.
CREATE TABLE transfers.receipt (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  request_id uuid NOT NULL,
  delivery_id uuid NOT NULL,
  -- A later story adds the one for what the practice received.
  kind text NOT NULL CONSTRAINT receipt_kind_check CHECK (kind IN ('SENDING')),
  file_id uuid NOT NULL UNIQUE,
  made_at timestamptz NOT NULL,
  UNIQUE (delivery_id, kind),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE RESTRICT,
  -- So it is about a Delivery of the same Request.
  FOREIGN KEY (delivery_id, request_id, practice_id) REFERENCES transfers.delivery (id, request_id, practice_id)
    ON DELETE RESTRICT,
  FOREIGN KEY (file_id, practice_id) REFERENCES core.stored_file (id, practice_id) ON DELETE RESTRICT
);
CREATE INDEX ON transfers.receipt (practice_id);
CREATE INDEX ON transfers.receipt (request_id);
ALTER TABLE transfers.receipt ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.receipt USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.receipt TO filesacross_app;
-- The list of V17, and RECEIPT.
ALTER TABLE core.stored_file
  DROP CONSTRAINT stored_file_purpose_check,
  ADD CONSTRAINT stored_file_purpose_check CHECK (purpose IN ('SIGNED_FORM', 'RECEIPT'));

-- What crosses practices: see V4. As in V34, but a released file isn't given up when its time is over, and the
-- original of one is removed like a file that was given up.
GRANT SELECT (passed_at, original_gone_at) ON core.incoming_file TO filesacross_lookup;
GRANT SELECT (copying_since, copy_until, copy_next_at, trying, trying_since, released_at) ON transfers.delivery
  TO filesacross_lookup;
GRANT CREATE ON SCHEMA core, transfers TO filesacross_lookup;
SET ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION core.find_due_removals(at_moment timestamptz)
  RETURNS TABLE (found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT practice_id FROM (
          SELECT practice_id, delete_at AS due FROM core.incoming_file
            WHERE state NOT IN ('REMOVING', 'PASSED') AND delete_at <= at_moment
          UNION ALL
          SELECT practice_id, next_try FROM core.incoming_file
            WHERE state IN ('REMOVING', 'PASSED') AND next_try <= at_moment
          UNION ALL
          SELECT practice_id, started_at + interval '24 hours' FROM core.upload_start
            WHERE started_at <= at_moment - interval '24 hours') one
        GROUP BY practice_id ORDER BY min(due), practice_id $$;
-- As in V37, and an original that should have gone after its release counts like a file that was given up.
CREATE OR REPLACE FUNCTION core.count_late_files(scan_before timestamptz, check_before timestamptz,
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
            WHERE state = 'REMOVING' AND coalesce(cancelled_at, removing_since) <= removal_before
              OR state = 'PASSED' AND original_gone_at IS NULL AND passed_at <= removal_before) one
        GROUP BY kind ORDER BY kind $$;
RESET ROLE;
-- Whether everything of a Delivery passed and nothing of it waits. Only for the two below: whoever releases it asks
-- again under its locks.
CREATE FUNCTION transfers.looks_ready(wanted uuid) RETURNS boolean
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (SELECT FROM transfers.delivery d JOIN transfers.request r ON r.id = d.request_id
          WHERE d.id = wanted AND d.released_at IS NULL AND d.state = 'SENT' AND r.status = 'BEING_CHECKED'
            AND NOT EXISTS (SELECT FROM transfers.delivery n
              WHERE n.request_id = d.request_id AND n.round > d.round))
        AND EXISTS (SELECT FROM core.incoming_file WHERE subject_id = wanted AND state = 'CLEARED')
        AND NOT EXISTS (SELECT FROM core.incoming_file
          WHERE subject_id = wanted AND state NOT IN ('CLEARED', 'REMOVING'))
        AND NOT EXISTS (SELECT FROM core.refused_file c
          WHERE c.subject_id = wanted AND c.left_out_at IS NULL
            AND NOT EXISTS (SELECT FROM core.incoming_file n
              WHERE n.id = c.replaced_by AND n.state <> 'REMOVING')) $$;
-- The deliveries that can perhaps be released, and those of which copies exist although they can't be, such as one
-- that was taken back. It gives only their IDs, and whoever asks decides again for each one, under its locks. Not
-- those that somebody works on or that must wait.
CREATE FUNCTION transfers.find_releasable_deliveries(at_moment timestamptz, after_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT d.id, d.practice_id FROM transfers.delivery d
        WHERE d.released_at IS NULL
          AND (d.copy_until IS NULL OR d.copy_until <= at_moment)
          AND (d.copy_next_at IS NULL OR d.copy_next_at <= at_moment)
          AND (d.copying_since IS NOT NULL OR d.state = 'SENT' AND transfers.looks_ready(d.id))
          AND (after_id IS NULL OR d.id > after_id)
        ORDER BY d.id LIMIT 100 $$;
-- How many are tried for so long that something must be wrong, for the alert: those that are ready and aren't
-- released, and those whose copies can't be deleted. What was sent again begins anew.
CREATE FUNCTION transfers.count_late_releases(tried_before timestamptz)
  RETURNS TABLE (found_kind text, found_count bigint)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT CASE trying WHEN 'RELEASE' THEN 'RELEASE_LATE' ELSE 'COPY_REMOVAL_LATE' END, count(*)
        FROM transfers.delivery WHERE trying_since <= tried_before
          AND (trying = 'REMOVAL' OR sent_at <= tried_before AND transfers.looks_ready(id))
        GROUP BY trying ORDER BY 1 $$;
GRANT EXECUTE ON FUNCTION transfers.find_releasable_deliveries, transfers.count_late_releases TO filesacross_app;
ALTER FUNCTION transfers.looks_ready OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.find_releasable_deliveries OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.count_late_releases OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core, transfers FROM filesacross_lookup;

-- The list of V37, and five for what can go wrong with a release.
ALTER TABLE core.scan_alert
  DROP CONSTRAINT scan_alert_kind_check,
  ADD CONSTRAINT scan_alert_kind_check CHECK (kind IN ('SCAN_LATE', 'CHECK_LATE', 'REMOVAL_LATE',
    'RELEASE_LATE', 'COPY_REMOVAL_LATE', 'FILE_EXCHANGED', 'VIRUS_AFTER_RELEASE', 'RECORD_MISSING'));

-- What happened to one file and the Super Admin doesn't know yet. It is written in the transaction in which it
-- happens, and goes with the email that tells it, so each is told once, also when there was an email for another
-- one less than a day ago. It holds nothing but the file's ID. As with the table above, the application reaches it
-- only through functions, and nobody who helps a practice sees it.
CREATE TABLE core.file_alert (
  file_id uuid NOT NULL,
  kind text NOT NULL CONSTRAINT file_alert_kind_check
    CHECK (kind IN ('FILE_EXCHANGED', 'VIRUS_AFTER_RELEASE', 'RECORD_MISSING')),
  PRIMARY KEY (file_id, kind)
);
-- Only about a file of the practice in whose transaction it is called.
CREATE FUNCTION core.note_file_alert(about_file uuid, wanted_kind text) RETURNS void
  LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ INSERT INTO core.file_alert (file_id, kind)
          SELECT id, wanted_kind FROM core.incoming_file WHERE id = about_file
            AND practice_id = core.current_practice()
          ON CONFLICT DO NOTHING $$;
-- How many are told now. None while the last alert of the same kind is less than a day old.
CREATE FUNCTION core.tell_file_alerts(wanted_kind text, alert_id uuid, at_moment timestamptz) RETURNS bigint
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    told bigint := 0;
  BEGIN
    IF NOT core.is_platform() THEN
      RAISE EXCEPTION 'Only the platform alerts itself' USING ERRCODE = 'insufficient_privilege';
    END IF;
    IF EXISTS (SELECT FROM core.file_alert WHERE kind = wanted_kind)
        AND core.note_scan_alert(wanted_kind, alert_id, at_moment) THEN
      DELETE FROM core.file_alert WHERE kind = wanted_kind;
      GET DIAGNOSTICS told = ROW_COUNT;
    END IF;
    RETURN told;
  END $$;
GRANT EXECUTE ON FUNCTION core.note_file_alert, core.tell_file_alerts TO filesacross_app;

-- The receipt for the sender, from the practice and without a link: one for a complete Record and one for another.
-- Each is about its Delivery, and there is one at most. "email_about_reader_check" of V43 stays as it is, because
-- it has an address of its own, and so does "email_grant_check" of V40, because it has no link.
ALTER TABLE core.email
  -- The list of V43, and the two.
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
    'SENDING_RECEIPT_INCOMPLETE')),
  -- The list of V43, and the two.
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE', 'SENDING_RECEIPT',
      'SENDING_RECEIPT_INCOMPLETE'))
      = (about_id IS NOT NULL)),
  -- The list of V43, and the two.
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FORM_TO_SIGN', 'FILES_GONE',
      'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE')
      AND state = 'WAITING' THEN 2 ELSE 0 END),
  -- The list of V43, and the two.
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN',
        'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE', 'LINK_ENDS_SOON') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
        'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE', 'SENDING_RECEIPT',
        'SENDING_RECEIPT_INCOMPLETE') THEN 3
      ELSE 4 END),
  -- The list of V43, and the two.
  DROP CONSTRAINT email_about_files_no_link_check,
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE',
    'SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE') OR closed_link IS NULL);
CREATE UNIQUE INDEX email_one_receipt ON core.email (about_id)
  WHERE template IN ('SENDING_RECEIPT', 'SENDING_RECEIPT_INCOMPLETE');

-- Everything from here on belongs to the question whether somebody wants to hear of FilesAcross (D-26, open). Without
-- it, this part goes, and nothing above changes.

-- Who said yes, to which words, and with which address. Only a yes is kept. Nothing is ever sent for it yet: whoever
-- builds the first such email brings the link to unsubscribe with it. Nobody who helps a practice sees it, so no
-- policy opens it for them.
CREATE TABLE core.invitation_answer (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  -- What it was asked after, in another module, so no foreign key can check it.
  subject_id uuid NOT NULL UNIQUE,
  -- The question as it was shown, and its language.
  wording text NOT NULL CHECK (length(wording) BETWEEN 1 AND 500),
  language text NOT NULL CONSTRAINT invitation_answer_language_check CHECK (language IN ('en-AU')),
  address text NOT NULL CONSTRAINT invitation_answer_address_check
    CHECK (length(address) <= 254 AND address = lower(address) AND address ~ '^[^@\s]+@[^@\s]+$'),
  said_at timestamptz NOT NULL
);
CREATE INDEX ON core.invitation_answer (practice_id);
ALTER TABLE core.invitation_answer ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.invitation_answer USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON core.invitation_answer TO filesacross_app;
