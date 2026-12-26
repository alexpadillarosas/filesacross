-- Who opened a Request, and the order of the lists. It only adds, so the release before it works with
-- it too.

-- "Viewed by", for the Practice Admins of the practice. Not in the History, which everybody of the
-- practice sees. It goes with its Request, and it is never changed.
CREATE TABLE transfers.request_opening (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  opened_by uuid NOT NULL,
  opened_at timestamptz NOT NULL,
  -- Made by the browser when somebody opens the page, so that a reload is no other opening. After the
  -- longest session it counts as another one, so it can be there again.
  page_id uuid NOT NULL,
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (opened_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.request_opening (request_id, opened_at, id);
-- For the limit of one person, and to find a page again.
CREATE INDEX ON transfers.request_opening (opened_by, opened_at);

ALTER TABLE transfers.request_opening ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.request_opening USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.request_opening TO filesacross_app;

-- The finished ones become more and more. The list of open ones finds its own with the first index, and
-- then reads and sorts all of them, because an appointment that is coming changes with the day. The
-- list of finished ones reads the second index in its order, and only as far as one part goes.
CREATE INDEX request_open ON transfers.request (practice_id, created_at, id)
  WHERE status NOT IN ('COMPLETE', 'CLOSED');
CREATE INDEX request_finished ON transfers.request (practice_id, status_since, id)
  WHERE status IN ('COMPLETE', 'CLOSED');
