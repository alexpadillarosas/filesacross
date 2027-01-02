-- Something was missing, so the practice asks the Old Practice for more files. The Request goes back to Sent, and
-- what is missing stands here. The change only adds, so the release before works with it, until somebody asks for the
-- first time: see "Going back to a release from before Story 4.9" in infra/README.md.

-- A row is only ever added, and goes with its Request. Nobody who helps a practice sees it, so no policy opens it for
-- them. Whether the Old Practice must still send something for it isn't stored: it does until the practice got a
-- later round than "after_round".
CREATE TABLE transfers.files_asked (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  -- The last round that the practice had then, or 0. By its number and not by the time, because two moments can be
  -- the same.
  after_round integer NOT NULL CHECK (after_round >= 0),
  -- It can name the patient. So it is only on the page of the Request, and on that of the Old Practice after a code:
  -- in no History, email, log or list.
  message text NOT NULL CONSTRAINT files_asked_message_check
    CHECK (length(message) BETWEEN 1 AND 1000 AND message = btrim(message, E' \n')),
  asked_by uuid NOT NULL,
  -- Made by the browser before its first try, so that the same press counts once, however often it comes.
  press uuid NOT NULL,
  asked_at timestamptz NOT NULL,
  UNIQUE (request_id, press),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (asked_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.files_asked (practice_id);
CREATE INDEX ON transfers.files_asked (asked_by);

ALTER TABLE transfers.files_asked ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.files_asked USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.files_asked TO filesacross_app;
