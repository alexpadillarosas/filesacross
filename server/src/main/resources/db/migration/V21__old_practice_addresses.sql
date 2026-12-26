-- The Checked Address of an Old Practice, and the calls that confirmed it (AD-14). It only adds, so the
-- release before it works with it too, and calls every address unconfirmed.

-- Every practice sees every row. So nothing here may say who confirmed an address, or when: that is in
-- the table below. The key lets an entry have one address and never two.
CREATE TABLE transfers.directory_address (
  entry_id uuid PRIMARY KEY REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  address text NOT NULL CHECK (length(address) <= 254 AND address = lower(address)
    AND address ~ '^[^@\s]+@[^@\s]+$')
);

-- A call to the listed number of an entry, by a person of a practice, and what became of the address
-- that they were given. Only for that practice and the Super Admin.
CREATE TABLE transfers.directory_call (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  entry_id uuid NOT NULL REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  -- The form that recorded it, so that the same form sent twice records one.
  form_id uuid NOT NULL,
  -- The number that was called, and the web page where the caller found it. Only ever a link for a person.
  phone text NOT NULL CHECK (phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  listing text NOT NULL CHECK (length(listing) <= 2000 AND listing ~ '^https://[a-z0-9-]+(\.[a-z0-9-]+)+([/?#][!-~]*)?$'),
  address text NOT NULL CHECK (length(address) <= 254 AND address = lower(address)
    AND address ~ '^[^@\s]+@[^@\s]+$'),
  called_by uuid NOT NULL,
  called_at timestamptz NOT NULL,
  -- The caller added the number too, so somebody else must open the web page.
  needs_second boolean NOT NULL,
  -- WAITING for that person, CONFIRMED as the address of the entry, NOT_LISTED because that person
  -- didn't find the number on a page that proves it, or OVERTAKEN by another call.
  state text NOT NULL CHECK (state IN ('WAITING', 'CONFIRMED', 'NOT_LISTED', 'OVERTAKEN')),
  ended_at timestamptz,
  -- Who opened the web page: another person of the practice, or the Super Admin, who belongs to none.
  decided_by uuid,
  decided_by_platform uuid,
  UNIQUE (practice_id, form_id),
  CHECK ((state = 'WAITING') = (ended_at IS NULL)),
  CHECK (state <> 'WAITING' OR needs_second),
  CHECK (num_nonnulls(decided_by, decided_by_platform) <= CASE WHEN needs_second AND state <> 'WAITING' THEN 1 ELSE 0 END),
  -- Never the caller, whoever asks.
  CHECK (decided_by <> called_by AND decided_by_platform <> called_by),
  -- Nothing is confirmed, or dropped, without the second person that it needs.
  CHECK (state <> 'NOT_LISTED' OR num_nonnulls(decided_by, decided_by_platform) = 1),
  CHECK (state <> 'CONFIRMED' OR NOT needs_second OR num_nonnulls(decided_by, decided_by_platform) = 1),
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (called_by, practice_key) REFERENCES core.person (id, practice_key),
  FOREIGN KEY (decided_by, practice_key) REFERENCES core.person (id, practice_key)
);
-- A practice has one address at most that waits for an entry.
CREATE UNIQUE INDEX ON transfers.directory_call (practice_id, entry_id) WHERE state = 'WAITING';
-- For everything that one practice confirmed, and its calls of a day.
CREATE INDEX ON transfers.directory_call (practice_id, called_at);
CREATE INDEX ON transfers.directory_call (called_at, id);
CREATE INDEX ON transfers.directory_call (entry_id);
CREATE INDEX ON transfers.directory_call (called_by);
CREATE INDEX ON transfers.directory_call (decided_by);

ALTER TABLE transfers.directory_call ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.directory_call USING (practice_id = core.current_practice());

-- An address can't be changed or removed, and of a call only what became of it.
GRANT SELECT, INSERT ON transfers.directory_address, transfers.directory_call TO filesacross_app;
GRANT UPDATE (state, ended_at, decided_by, decided_by_platform) ON transfers.directory_call
  TO filesacross_app;

-- No address without a call that stays: a transaction that adds one must leave a confirmed call of its
-- own practice with the same address, and the entry can't be a possible duplicate. The application adds
-- the address first, so this is asked at the end. It runs with the rights of whoever writes, so a call
-- of another practice doesn't count. It can't know whether somebody really called.
CREATE FUNCTION transfers.check_address_call() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT EXISTS (
        SELECT FROM transfers.directory_call c JOIN transfers.directory_entry e ON e.id = c.entry_id
        WHERE c.entry_id = NEW.entry_id AND c.address = NEW.address AND c.state = 'CONFIRMED'
          AND NOT e.needs_approval) THEN
      RAISE EXCEPTION 'An address needs a confirmed call of this practice'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_address_call';
    END IF;
    RETURN NULL;
  END $$;
CREATE CONSTRAINT TRIGGER check_address_call AFTER INSERT ON transfers.directory_address
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION transfers.check_address_call();

-- What became of a call never changes afterwards, whoever writes.
CREATE FUNCTION transfers.keep_ended_call() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF OLD.state <> 'WAITING' THEN
      RAISE EXCEPTION 'What became of a call cannot change'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_call_ended';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER keep_ended_call BEFORE UPDATE ON transfers.directory_call
  FOR EACH ROW EXECUTE FUNCTION transfers.keep_ended_call();

-- The Super Admin sees the calls of every practice, and finds them here: see V4. It gives IDs only,
-- either of those that wait, the oldest first, or of all others, the newest first. One whose entry got
-- its address from another practice doesn't wait any more. "before_id" is the last one of the part
-- before.
GRANT SELECT (id, practice_id, entry_id, called_at, state) ON transfers.directory_call
  TO filesacross_lookup;
GRANT SELECT (entry_id) ON transfers.directory_address TO filesacross_lookup;
CREATE POLICY lookup ON transfers.directory_call FOR SELECT TO filesacross_lookup USING (true);
CREATE FUNCTION transfers.list_directory_calls(waiting boolean, before_id uuid, most integer)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT core.is_platform() THEN
      RETURN;
    END IF;
    IF waiting THEN
      RETURN QUERY SELECT c.id, c.practice_id FROM transfers.directory_call c
        WHERE c.state = 'WAITING'
          AND NOT EXISTS (SELECT FROM transfers.directory_address a WHERE a.entry_id = c.entry_id)
          AND (before_id IS NULL OR (c.called_at, c.id) >
            (SELECT b.called_at, b.id FROM transfers.directory_call b WHERE b.id = before_id))
        ORDER BY c.called_at, c.id LIMIT most;
    ELSE
      RETURN QUERY SELECT c.id, c.practice_id FROM transfers.directory_call c
        WHERE (c.state <> 'WAITING'
            OR EXISTS (SELECT FROM transfers.directory_address a WHERE a.entry_id = c.entry_id))
          AND (before_id IS NULL OR (c.called_at, c.id) <
            (SELECT b.called_at, b.id FROM transfers.directory_call b WHERE b.id = before_id))
        ORDER BY c.called_at DESC, c.id DESC LIMIT most;
    END IF;
  END $$;

-- Whoever added an entry can have left that practice and belong to another one now. This says only yes
-- or no, only about a person of the practice of the transaction, and never where it was.
GRANT SELECT (entry_id, added_by) ON transfers.directory_addition TO filesacross_lookup;
CREATE POLICY lookup ON transfers.directory_addition FOR SELECT TO filesacross_lookup USING (true);
CREATE FUNCTION transfers.was_added_by(wanted_entry_id uuid, wanted_person_id uuid) RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (
          SELECT FROM transfers.directory_addition a
            JOIN core.person adder ON adder.id = a.added_by
            JOIN core.person wanted ON wanted.email = adder.email
          WHERE a.entry_id = wanted_entry_id AND wanted.id = wanted_person_id
            AND wanted.practice_id = core.current_practice()) $$;

GRANT EXECUTE ON FUNCTION transfers.list_directory_calls, transfers.was_added_by TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.list_directory_calls OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.was_added_by OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
