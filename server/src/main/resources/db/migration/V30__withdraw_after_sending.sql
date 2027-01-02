-- A Request can be withdrawn or closed after it was sent (FR-10). It only adds and allows more, so the
-- release before it works with it too.

-- The email that tells an Old Practice that a Request has ended. As REQUEST, it comes from the practice and
-- waits with the address that the Request went to, but it has no link, so it belongs to no grant. The lists
-- repeat those of V29, and that of the sender the one of V23, and add one.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED')) = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED') AND state = 'WAITING' THEN 2 ELSE 0 END),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED') THEN 3
      ELSE 4 END),
  -- Tries that the provider surely refused. Any other one that didn't end well can have reached somebody all
  -- the same. One that the release before counted seems unclear, which is the safe side.
  ADD COLUMN refused_tries integer NOT NULL DEFAULT 0,
  ADD CONSTRAINT email_refused_tries_check CHECK (refused_tries BETWEEN 0 AND tries),
  ADD CONSTRAINT email_ended_no_link_check CHECK (template <> 'REQUEST_ENDED' OR closed_link IS NULL);
GRANT UPDATE (refused_tries) ON core.email TO filesacross_app;

-- The number of the last entry for the log outside the database. There is one row for all practices, and
-- the trigger below holds it until the end of the transaction. So the numbers have no gap, and no higher one
-- is there before a lower one. A restored database starts a new line, because its numbers would begin again
-- where the backup ended: infra/server/bin/filesacross-restore does that. The application has no right here.
CREATE TABLE core.outside_counter (
  is_only boolean PRIMARY KEY DEFAULT true CHECK (is_only),
  line_id uuid NOT NULL,
  last_number bigint NOT NULL CHECK (last_number >= 0)
);
INSERT INTO core.outside_counter (line_id, last_number) VALUES (gen_random_uuid(), 0);

-- What must still be written there, so that a restored backup doesn't bring back what was ended after it
-- was made. A row is added in the transaction of the change, and goes when its entry is written. It holds
-- IDs and nothing about anybody. Nobody who helps a practice sees it, so no policy opens it for them.
CREATE TABLE core.outside_entry (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  -- Both are empty only until the end of the transaction that adds the row.
  line_id uuid,
  number bigint CHECK (number > 0),
  kind text NOT NULL CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED')),
  subject_id uuid NOT NULL,
  -- Of the confirmation of the address, so that a later one isn't meant.
  mark uuid,
  happened_at timestamptz NOT NULL,
  CONSTRAINT outside_entry_mark_check CHECK ((kind = 'ADDRESS_STOPPED') = (mark IS NOT NULL)),
  UNIQUE (line_id, number)
);
CREATE INDEX ON core.outside_entry (practice_id);
CREATE INDEX ON core.outside_entry (happened_at);

ALTER TABLE core.outside_entry ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.outside_entry USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, DELETE ON core.outside_entry TO filesacross_app;

-- Gives each entry its number when everything else of the transaction is done. The counter is the last lock
-- of all, because every practice waits for it. It runs with the rights of the owner, who sees only the rows
-- of the practice of this transaction, as everybody else.
CREATE FUNCTION core.number_outside_entry() RETURNS trigger
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE counted record; BEGIN
    UPDATE core.outside_counter SET last_number = last_number + 1
      RETURNING line_id, last_number INTO STRICT counted;
    UPDATE core.outside_entry SET line_id = counted.line_id, number = counted.last_number WHERE id = NEW.id;
    -- Without its number, nothing would find its place in the log.
    IF NOT FOUND THEN RAISE 'an entry can only be added for the practice of this transaction'; END IF;
    RETURN NULL;
  END $$;
CREATE CONSTRAINT TRIGGER number_outside_entry AFTER INSERT ON core.outside_entry
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW EXECUTE FUNCTION core.number_outside_entry();

-- What waits must be found across practices: see V4. First what is left of older lines, the oldest line
-- first, and then the current one. In each of them the order is that of the numbers.
GRANT SELECT (id, practice_id, line_id, number, happened_at) ON core.outside_entry TO filesacross_lookup;
CREATE POLICY lookup ON core.outside_entry FOR SELECT TO filesacross_lookup USING (true);
GRANT SELECT (line_id) ON core.outside_counter TO filesacross_lookup;
CREATE FUNCTION core.find_outside_entries(skipped uuid[])
  RETURNS TABLE (found_id uuid, found_practice_id uuid, found_count bigint, found_oldest timestamptz)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT e.id, e.practice_id, count(*) OVER (), min(e.happened_at) OVER ()
        FROM core.outside_entry e CROSS JOIN core.outside_counter c
        WHERE e.id <> ALL (skipped)
        ORDER BY e.line_id = c.line_id, min(e.happened_at) OVER (PARTITION BY e.line_id), e.line_id, e.number
        LIMIT 100 $$;
GRANT EXECUTE ON FUNCTION core.find_outside_entries TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_outside_entries OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
