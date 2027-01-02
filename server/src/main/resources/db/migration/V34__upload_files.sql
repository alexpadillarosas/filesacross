-- An Old Practice can upload files for a Request (FR-16, AD-7, AD-17). It only adds, so the release before
-- it works with it too. That one doesn't know the files of a Request that it ends: they go when their own
-- time is over. V33 belongs to another story.

-- What one Old Practice sends together. A draft until somebody presses "Send records". From then on it stays
-- as it is, until the story that lets a refused file be replaced adds a way back.
CREATE TABLE transfers.delivery (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  request_id uuid NOT NULL,
  -- Of the Request, from 1 on.
  round integer NOT NULL CHECK (round > 0),
  state text NOT NULL DEFAULT 'DRAFT' CONSTRAINT delivery_state_check CHECK (state IN ('DRAFT', 'SENT')),
  made_at timestamptz NOT NULL,
  -- What was chosen when it was sent.
  kind text CONSTRAINT delivery_kind_check CHECK (kind IN ('FULL', 'SUMMARY')),
  -- As whoever sent it wrote it. It is in no email, History or log.
  sender_name text CONSTRAINT delivery_sender_name_check
    CHECK (length(sender_name) BETWEEN 1 AND 200 AND sender_name = btrim(sender_name)),
  -- Made by the browser before its first try, so that the same press counts once, however often it comes.
  press uuid,
  sent_at timestamptz,
  CONSTRAINT delivery_sent_whole_check
    CHECK (num_nonnulls(kind, sender_name, press, sent_at) = CASE state WHEN 'DRAFT' THEN 0 ELSE 4 END),
  UNIQUE (request_id, round),
  UNIQUE (request_id, press),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE RESTRICT
);
CREATE UNIQUE INDEX delivery_one_draft ON transfers.delivery (request_id) WHERE state = 'DRAFT';
CREATE INDEX ON transfers.delivery (practice_id);

ALTER TABLE transfers.delivery ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.delivery USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, DELETE ON transfers.delivery TO filesacross_app;
GRANT UPDATE (state, kind, sender_name, press, sent_at) ON transfers.delivery TO filesacross_app;

-- Not even together with its Request can a sent one go yet. The story that deletes finished Requests (6.16) must
-- give it a way out here, or the Request and the name of the sender stay for good.
CREATE FUNCTION transfers.check_delivery() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF OLD.state <> 'DRAFT' THEN
      RAISE EXCEPTION 'What was sent stays as it is'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_sent_stays';
    END IF;
    RETURN CASE TG_OP WHEN 'DELETE' THEN OLD ELSE NEW END;
  END $$;
CREATE TRIGGER check_delivery BEFORE UPDATE OR DELETE ON transfers.delivery
  FOR EACH ROW EXECUTE FUNCTION transfers.check_delivery();

-- One file that a browser sends straight to the store, from the moment before the store hears of it. Unlike
-- core.stored_file, nobody knows its content or its hash. The row comes before the file and goes after it.
-- Later stories add states for its checks.
CREATE TABLE core.incoming_file (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  purpose text NOT NULL CONSTRAINT incoming_file_purpose_check CHECK (purpose IN ('RECORD')),
  -- Whatever the module of that purpose says, so no foreign key can check it.
  subject_id uuid NOT NULL,
  -- By chance, and only the store has it too.
  stored_name uuid NOT NULL UNIQUE,
  -- As the browser says it, cleaned. It can name a private person, so it is in no email, History or log,
  -- and goes as soon as the file is given up.
  name text CONSTRAINT incoming_file_name_check CHECK (length(name) BETWEEN 1 AND 200 AND name = btrim(name)),
  size bigint NOT NULL CHECK (size > 0),
  -- When the file was last changed, as the browser says it: milliseconds since 1970. Only to see whether
  -- somebody chose the same file again.
  modified bigint NOT NULL,
  -- Of each part but the last. It stays for this file when that of new ones changes.
  part_size integer NOT NULL CHECK (part_size > 0),
  -- Of the store. None until it was started there. A secret: it is in no answer and no log.
  upload_id text CHECK (length(upload_id) BETWEEN 1 AND 1024),
  -- How often a part was signed, all parts together.
  signed_parts integer NOT NULL DEFAULT 0 CHECK (signed_parts >= 0),
  state text NOT NULL DEFAULT 'UPLOADING' CONSTRAINT incoming_file_state_check
    CHECK (state IN ('UPLOADING', 'SCANNING', 'REMOVING')),
  started_at timestamptz NOT NULL,
  -- When everything had arrived, and which object that is.
  finished_at timestamptz,
  etag text CHECK (length(etag) BETWEEN 1 AND 100),
  -- From then on it is removed. Every file has it from its first moment.
  delete_at timestamptz NOT NULL,
  removing_since timestamptz,
  -- When the store is asked to remove it.
  next_try timestamptz,
  -- When it first said that nothing was left. It is asked once more, some time later, because a part that
  -- was on its way can still have arrived.
  cancelled_at timestamptz,
  CONSTRAINT incoming_file_finished_check CHECK (num_nonnulls(finished_at, etag) IN (0, 2)
    AND (state <> 'UPLOADING' OR finished_at IS NULL) AND (state <> 'SCANNING' OR finished_at IS NOT NULL)),
  CONSTRAINT incoming_file_removing_check CHECK (
    num_nonnulls(removing_since, next_try) = CASE state WHEN 'REMOVING' THEN 2 ELSE 0 END
    AND (state = 'REMOVING') = (name IS NULL) AND (state = 'REMOVING' OR cancelled_at IS NULL)),
  UNIQUE (id, practice_id)
);
CREATE INDEX ON core.incoming_file (practice_id);
CREATE INDEX ON core.incoming_file (subject_id, started_at);
CREATE INDEX ON core.incoming_file (delete_at) WHERE state <> 'REMOVING';
CREATE INDEX ON core.incoming_file (next_try) WHERE state = 'REMOVING';

-- What the browser said about a part when it was signed. Only the list of the store says whether it arrived.
-- They go when the file is complete or given up (D-95, open: keep them as long as the file).
CREATE TABLE core.incoming_part (
  file_id uuid NOT NULL,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  number integer NOT NULL CHECK (number BETWEEN 1 AND 10000),
  size integer NOT NULL CHECK (size > 0),
  -- SHA-256.
  checksum bytea NOT NULL CHECK (length(checksum) = 32),
  PRIMARY KEY (file_id, number),
  FOREIGN KEY (file_id, practice_id) REFERENCES core.incoming_file (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON core.incoming_part (practice_id);

-- Each file that was begun within a day, also one that was removed since. It counts for the limits, and the
-- same press never begins two. It says nothing about the file but its size.
CREATE TABLE core.upload_start (
  -- The ID that the file has, or had.
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  -- What the limits are for, which can be more than the file belongs to.
  subject_id uuid NOT NULL,
  -- Made by the browser before its first try.
  press uuid NOT NULL,
  size bigint NOT NULL CHECK (size > 0),
  started_at timestamptz NOT NULL,
  UNIQUE (subject_id, press)
);
CREATE INDEX ON core.upload_start (practice_id);
CREATE INDEX ON core.upload_start (started_at);

ALTER TABLE core.incoming_file ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.incoming_file USING (practice_id = core.current_practice());
ALTER TABLE core.incoming_part ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.incoming_part USING (practice_id = core.current_practice());
ALTER TABLE core.upload_start ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.upload_start USING (practice_id = core.current_practice());

GRANT SELECT, INSERT, DELETE ON core.incoming_file, core.incoming_part, core.upload_start
  TO filesacross_app;
-- Never what it is, how large it is, to whom it belongs or where it lies. The name goes by itself, below.
GRANT UPDATE (upload_id, signed_parts, state, finished_at, etag, delete_at, removing_since, next_try,
  cancelled_at) ON core.incoming_file TO filesacross_app;

-- Whatever is given up never comes back, and only the store's word that nothing is left lets its row go. So
-- no file is ever forgotten there.
CREATE FUNCTION core.check_incoming_file() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'DELETE' THEN
      IF OLD.cancelled_at IS NULL THEN
        RAISE EXCEPTION 'A file goes from the store before its row'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_removed_first';
      END IF;
      RETURN OLD;
    END IF;
    IF OLD.state = 'REMOVING' AND NEW.state <> 'REMOVING' THEN
      RAISE EXCEPTION 'A file that was given up never comes back'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'incoming_file_stays_given_up';
    END IF;
    IF NEW.state = 'REMOVING' AND OLD.state <> 'REMOVING' THEN
      NEW.name := NULL;
      NEW.modified := 0;
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_incoming_file BEFORE UPDATE OR DELETE ON core.incoming_file
  FOR EACH ROW EXECUTE FUNCTION core.check_incoming_file();

-- Which practices have something to remove must be found across practices: see V4. It gives only their IDs.
GRANT SELECT (practice_id, state, delete_at, next_try) ON core.incoming_file TO filesacross_lookup;
CREATE POLICY lookup ON core.incoming_file FOR SELECT TO filesacross_lookup USING (true);
GRANT SELECT (practice_id, started_at) ON core.upload_start TO filesacross_lookup;
CREATE POLICY lookup ON core.upload_start FOR SELECT TO filesacross_lookup USING (true);
CREATE FUNCTION core.find_due_removals(at_moment timestamptz)
  RETURNS TABLE (found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT practice_id FROM (
          SELECT practice_id, delete_at AS due FROM core.incoming_file
            WHERE state <> 'REMOVING' AND delete_at <= at_moment
          UNION ALL
          SELECT practice_id, next_try FROM core.incoming_file
            WHERE state = 'REMOVING' AND next_try <= at_moment
          UNION ALL
          SELECT practice_id, started_at + interval '24 hours' FROM core.upload_start
            WHERE started_at <= at_moment - interval '24 hours') one
        GROUP BY practice_id ORDER BY min(due), practice_id $$;
GRANT EXECUTE ON FUNCTION core.find_due_removals TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_due_removals OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
