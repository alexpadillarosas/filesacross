-- People of a practice can write notes on a Request, for the practice only (FR-6). It only adds, so the
-- release before it works with it too. That one can't write a deleted note into the log outside the database: it
-- keeps the entry until a later release runs.

-- A row is only ever added or deleted. Nobody who helps a practice sees it, so no policy opens it for them.
CREATE TABLE transfers.request_note (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  -- For the page of the Request only: it is in no History, email, log or list.
  text text NOT NULL CONSTRAINT request_note_text_check
    CHECK (length(text) BETWEEN 1 AND 2000 AND text = btrim(text, E' \n')),
  author uuid NOT NULL,
  -- Made by the browser before its first try, so that the same press counts once, however often it comes.
  press uuid NOT NULL,
  added_at timestamptz NOT NULL,
  UNIQUE (request_id, press),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (author, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.request_note (request_id, added_at, id);
CREATE INDEX ON transfers.request_note (practice_id);
CREATE INDEX ON transfers.request_note (author);

ALTER TABLE transfers.request_note ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.request_note USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, DELETE ON transfers.request_note TO filesacross_app;

-- That there was a note, and nothing of what it said. With it, a repeat of the same press doesn't bring the
-- note back, and a deleted one still counts for the limit of a day.
CREATE TABLE transfers.request_note_deletion (
  -- The ID that the note had.
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  press uuid NOT NULL,
  added_at timestamptz NOT NULL,
  deleted_by uuid NOT NULL,
  deleted_at timestamptz NOT NULL,
  UNIQUE (request_id, press),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE,
  FOREIGN KEY (deleted_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.request_note_deletion (practice_id);
CREATE INDEX ON transfers.request_note_deletion (deleted_by);

ALTER TABLE transfers.request_note_deletion ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.request_note_deletion USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.request_note_deletion TO filesacross_app;

-- Whatever the program does, a note stays as it was written, and only a Practice Admin deletes one. With its
-- Request it goes without that, because then nothing about that Request stays.
CREATE FUNCTION transfers.check_note() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'UPDATE' THEN
      RAISE EXCEPTION 'A note stays as it was written'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'request_note_stays';
    END IF;
    IF EXISTS (SELECT FROM transfers.request WHERE id = OLD.request_id)
      AND NOT EXISTS (SELECT FROM transfers.request_note_deletion WHERE id = OLD.id) THEN
      RAISE EXCEPTION 'A note is deleted only by a Practice Admin'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'request_note_deleted_by_admin';
    END IF;
    RETURN OLD;
  END $$;
CREATE TRIGGER check_note BEFORE UPDATE OR DELETE ON transfers.request_note
  FOR EACH ROW EXECUTE FUNCTION transfers.check_note();

-- This row is the only way to delete a note, and it deletes the note itself. So there is never one without the
-- other.
CREATE FUNCTION transfers.check_note_deletion() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    DELETE FROM transfers.request_note n
      WHERE (n.id, n.practice_id, n.request_id, n.press, n.added_at)
          = (NEW.id, NEW.practice_id, NEW.request_id, NEW.press, NEW.added_at)
        AND EXISTS (SELECT FROM core.person p WHERE p.id = NEW.deleted_by
          AND p.practice_id = NEW.practice_id AND p.role = 'PRACTICE_ADMIN' AND p.removed_at IS NULL);
    IF NOT FOUND THEN
      RAISE EXCEPTION 'A Practice Admin deletes a note that is there'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'request_note_deletion_by_admin';
    END IF;
    RETURN NEW;
  END $$;
-- Afterwards, so that the policy above refuses a row of another practice first, as in every table.
CREATE TRIGGER check_note_deletion AFTER INSERT ON transfers.request_note_deletion
  FOR EACH ROW EXECUTE FUNCTION transfers.check_note_deletion();

-- A restored backup would bring a deleted note back. So its ID goes into the log outside the database too. The
-- list repeats that of V30 and adds one.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED'));

-- A Request that nobody signed can have had a note that was deleted. Without its entry here, nothing of that
-- Request could ever be deleted. The rest is as V25 made it.
DROP POLICY disposal_only_unsigned ON core.history;
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'REQUEST_DEADLINE_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED',
      'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED',
      'PRIVATE_PERSON_NOT_BELIEVED', 'NOTE_DELETED')
    AND transfers.may_be_forgotten(subject_id));
