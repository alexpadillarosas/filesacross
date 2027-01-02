-- Withdrawing and closing a Request, its deadlines, and the deletion of what was never signed (AD-6,
-- AD-10). It only adds, so the release before it works with it too, but only until a
-- REQUEST_ENDS_SOON email waits: that release doesn't know it. And that release stores no deadlines, so
-- a Request that it starts or closes never ends or goes by itself.

ALTER TABLE transfers.request
  -- When each clock ends, stored when it starts (AD-11). This one while the Request waits for the
  -- signature.
  ADD COLUMN sign_by timestamptz,
  -- From the signature on. It stays when the Request is closed, because it counts again when the
  -- Request is opened again.
  ADD COLUMN send_by timestamptz,
  -- When the practice was told that the one above comes soon.
  ADD COLUMN warned_at timestamptz,
  -- Only of one that was closed without having been signed.
  ADD COLUMN delete_at timestamptz,
  -- What Staff chose from a short list when they closed it, and their own words for "other". The words
  -- stand only here, and go with the Request.
  ADD COLUMN closed_choice text CONSTRAINT request_closed_choice_check
    CHECK (closed_choice IN ('NOT_NEEDED', 'ENTERED_TWICE', 'WRONG_DETAILS', 'NOT_REACHED', 'OTHER')),
  ADD COLUMN closed_note text CONSTRAINT request_closed_note_check
    CHECK (length(closed_note) BETWEEN 1 AND 200 AND closed_note = btrim(closed_note)),
  -- The next two are written only by the trigger below, so that the deletion trusts nothing that the
  -- application says. This is the clock of the database at the moment of the change itself, however long
  -- its transaction is open. None unless it is closed.
  ADD COLUMN closed_at timestamptz,
  -- Whether it never was anything but waiting for the signature, or closed.
  ADD COLUMN only_waited boolean NOT NULL DEFAULT false,
  ADD CONSTRAINT request_choice_only_of_staff_check
    CHECK (closed_choice IS NULL OR closed_reason IS NOT DISTINCT FROM 'CLOSED_BY_STAFF'),
  ADD CONSTRAINT request_note_only_for_other_check
    CHECK ((closed_choice IS NOT DISTINCT FROM 'OTHER') = (closed_note IS NOT NULL)),
  ADD CONSTRAINT request_delete_only_closed_check CHECK (delete_at IS NULL OR status = 'CLOSED');

-- Requests from before get theirs, with the starting values of the settings, by the calendar of their
-- practice. Nothing of them is deleted or ends by itself within the next 7 days. The owner sees these
-- rows only without FORCE.
ALTER TABLE core.practice NO FORCE ROW LEVEL SECURITY;
ALTER TABLE core.history NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.signing_pack NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request NO FORCE ROW LEVEL SECURITY;
-- One in a signed pack can have been closed before the signature. Only the History knows.
UPDATE transfers.request r SET
  closed_at = CASE WHEN status = 'CLOSED' THEN now() END,
  only_waited = status IN ('WAITING_FOR_SIGNATURE', 'CLOSED') AND NOT EXISTS (
    SELECT FROM core.history h WHERE h.subject_id = r.id
      AND h.details #>> '{STATUS,NEW}' NOT IN ('WAITING_FOR_SIGNATURE', 'CLOSED'));
UPDATE transfers.request r SET
  sign_by = CASE WHEN r.status = 'WAITING_FOR_SIGNATURE'
    THEN greatest((r.status_since AT TIME ZONE zone + interval '14 days') AT TIME ZONE zone,
      now() + interval '7 days') END,
  send_by = CASE WHEN NOT r.only_waited
    -- Only what is still to be sent gets these days, not what has ended or was sent.
    THEN greatest((k.signed_at AT TIME ZONE zone + interval '6 months') AT TIME ZONE zone,
      CASE WHEN r.status = 'READY_TO_SEND' THEN now() + interval '7 days' END) END,
  delete_at = CASE WHEN r.status = 'CLOSED' AND r.only_waited
    THEN greatest((r.status_since AT TIME ZONE zone + interval '30 days') AT TIME ZONE zone,
      now() + interval '7 days') END
FROM transfers.signing_pack k JOIN core.practice p ON p.id = k.practice_id
  CROSS JOIN LATERAL (SELECT coalesce(p.time_zone, 'Australia/Sydney') AS zone) z
WHERE k.id = r.pack_id;
ALTER TABLE core.practice FORCE ROW LEVEL SECURITY;
ALTER TABLE core.history FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.signing_pack FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request FORCE ROW LEVEL SECURITY;

CREATE FUNCTION transfers.note_status() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'INSERT' THEN
      NEW.closed_at := NULL;
      NEW.only_waited := NEW.status = 'WAITING_FOR_SIGNATURE';
    ELSIF NEW.status <> OLD.status THEN
      NEW.closed_at := CASE WHEN NEW.status = 'CLOSED' THEN clock_timestamp() END;
      NEW.only_waited := OLD.only_waited AND NEW.status IN ('WAITING_FOR_SIGNATURE', 'CLOSED');
    END IF;
    RETURN NEW;
  END $$;
-- After "check_status", because triggers run in the order of their names.
CREATE TRIGGER note_status BEFORE INSERT OR UPDATE OF status ON transfers.request
  FOR EACH ROW EXECUTE FUNCTION transfers.note_status();

CREATE INDEX ON transfers.request (practice_id, sign_by) WHERE status = 'WAITING_FOR_SIGNATURE';
CREATE INDEX ON transfers.request (practice_id, send_by) WHERE status = 'READY_TO_SEND';
CREATE INDEX ON transfers.request (delete_at);
GRANT UPDATE (sign_by, send_by, warned_at, delete_at, closed_choice, closed_note)
  ON transfers.request TO filesacross_app;

-- What the server does by itself is in the History too.
ALTER TABLE core.history
  DROP CONSTRAINT history_actor_kind_check,
  ADD CONSTRAINT history_actor_kind_check
    CHECK (actor_kind IN ('PERSON', 'VISITOR', 'SERVER_COMMAND', 'JOB'));

-- An email can also tell a practice that something of it ends soon. It goes to the Reply Inbox that is
-- in use when it is sent, so no address stands here.
ALTER TABLE core.email
  -- Whatever the module says that it is about, so no foreign key can check it.
  ADD COLUMN about_id uuid,
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON')),
  ADD CONSTRAINT email_about_check CHECK ((template = 'REQUEST_ENDS_SOON') = (about_id IS NOT NULL)),
  ADD CONSTRAINT email_about_reader_check
    CHECK (template <> 'REQUEST_ENDS_SOON' OR num_nonnulls(recipient, closed_link) = 0),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED') THEN 3 ELSE 4 END);
CREATE INDEX ON core.email (about_id);

-- The deletion. A role of its own does it (AD-3), which can read no detail of a Patient, and whose
-- password the running server never has. The policy "own_practice" of each table holds for it too, and
-- the policies here only take more away.
GRANT USAGE ON SCHEMA core, transfers TO filesacross_disposal;
GRANT EXECUTE ON FUNCTION core.current_practice, core.is_platform TO filesacross_disposal;
GRANT SELECT (id, practice_id, pack_id, status, closed_at, only_waited, delete_at), DELETE
  ON transfers.request TO filesacross_disposal;
GRANT SELECT (id, practice_id, signed_at), DELETE ON transfers.signing_pack TO filesacross_disposal;
GRANT SELECT (practice_id, subject_id), DELETE ON core.access_grant TO filesacross_disposal;
GRANT SELECT (practice_id, subject_id, type), DELETE ON core.history TO filesacross_disposal;
GRANT SELECT (practice_id, about_id), DELETE ON core.email TO filesacross_disposal;
GRANT SELECT (practice_id, subject_id, state) ON core.stored_file TO filesacross_disposal;
GRANT SELECT (id, practice_id) ON core.person TO filesacross_disposal;

-- Whoever holds a row needs the right to change some column of it. With this policy no change is ever
-- accepted, so the right is good only for holding.
GRANT UPDATE (id) ON transfers.request, transfers.signing_pack TO filesacross_disposal;
CREATE POLICY disposal_only_holds ON transfers.request AS RESTRICTIVE FOR UPDATE
  TO filesacross_disposal USING (true) WITH CHECK (false);
CREATE POLICY disposal_only_holds ON transfers.signing_pack AS RESTRICTIVE FOR UPDATE
  TO filesacross_disposal USING (true) WITH CHECK (false);

-- Whether everything that has this ID was closed at least 6 days ago without ever having been signed.
-- It asks about the Request or the pack itself, so what is about them can go only before they do. An ID
-- that belongs to anything else too is never enough, because the application chooses the IDs. 144 hours,
-- because 6 days by the calendar can be shorter. "now()" is the beginning of the transaction, which is
-- never later than this moment.
CREATE FUNCTION transfers.may_be_forgotten(about uuid) RETURNS boolean
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$
    WITH part AS (
      SELECT status = 'CLOSED' AND only_waited AND closed_at <= now() - interval '144 hours' AS is_over
      FROM transfers.request WHERE about IN (id, pack_id))
    SELECT coalesce(bool_and(is_over), false)
      AND NOT EXISTS (SELECT FROM transfers.signing_pack WHERE id = about AND signed_at IS NOT NULL)
      AND NOT EXISTS (SELECT FROM core.person WHERE id = about)
    FROM part
  $$;
GRANT EXECUTE ON FUNCTION transfers.may_be_forgotten TO filesacross_disposal;

-- Whatever the command asks for: nothing that was signed, sent or closed lately, and nothing about
-- anything else.
CREATE POLICY disposal_only_unsigned ON transfers.request AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (status = 'CLOSED' AND only_waited AND closed_at <= now() - interval '144 hours');
-- Its Requests are gone by then: they are linked to it.
CREATE POLICY disposal_only_unsigned ON transfers.signing_pack AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal USING (signed_at IS NULL);
CREATE POLICY disposal_only_unsigned ON core.access_grant AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal USING (transfers.may_be_forgotten(subject_id));
CREATE POLICY disposal_only_unsigned ON core.email AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal USING (transfers.may_be_forgotten(about_id));
-- Of the History only what such a Request or pack can have. The fact below is none of it, so it can't be
-- deleted again.
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED')
    AND transfers.may_be_forgotten(subject_id));

-- One fact stays for each Request, and says nothing about it.
GRANT INSERT (id, type, happened_at, actor_kind, actor_id, subject_id, details)
  ON core.history TO filesacross_disposal;
CREATE POLICY disposal_adds_only_facts ON core.history AS RESTRICTIVE FOR INSERT
  TO filesacross_disposal WITH CHECK (type = 'REQUEST_DELETED' AND actor_kind = 'JOB'
    AND practice_id IS NOT NULL AND subject_id IS NULL AND details = '{}');

-- What is due must be found across practices: see V4.
GRANT USAGE ON SCHEMA transfers TO filesacross_lookup;
GRANT SELECT (id, practice_id, status, delete_at) ON transfers.request TO filesacross_lookup;
CREATE POLICY lookup ON transfers.request FOR SELECT TO filesacross_lookup USING (true);
CREATE FUNCTION transfers.find_due_deletions(at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM transfers.request
        WHERE status = 'CLOSED' AND delete_at <= at_moment ORDER BY delete_at, id $$;
GRANT EXECUTE ON FUNCTION transfers.find_due_deletions TO filesacross_disposal;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.find_due_deletions OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
