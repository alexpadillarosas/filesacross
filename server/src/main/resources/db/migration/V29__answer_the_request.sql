-- An Old Practice can answer that it can't send the Record (FR-18), and Staff can send a refused Request
-- again. It only adds and allows more, so the release before it works with it too.

-- What an Old Practice answered instead of sending the Record. A row is only ever added: after Staff let
-- it go on, there can be another one. It goes with its Request. Nobody who helps a practice sees it, so no
-- policy opens it for them.
CREATE TABLE transfers.request_answer (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  request_id uuid NOT NULL,
  kind text NOT NULL CONSTRAINT request_answer_kind_check
    CHECK (kind IN ('NEEDS_HELP', 'PHONE_FIRST', 'NOT_A_PATIENT', 'CANNOT_SEND')),
  -- In the words of whoever answered, on one line. Only for the people of the practice, and on the page of
  -- the Request only: it is in no History, email, log or list.
  reason text CONSTRAINT request_answer_reason_check
    CHECK (length(reason) BETWEEN 1 AND 500 AND reason = btrim(reason)),
  -- Made by the browser before its first try, so that the same press counts once, however often it comes.
  press uuid NOT NULL,
  answered_at timestamptz NOT NULL,
  UNIQUE (request_id, press),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON transfers.request_answer (request_id, answered_at, id);
CREATE INDEX ON transfers.request_answer (practice_id);

ALTER TABLE transfers.request_answer ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.request_answer USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.request_answer TO filesacross_app;

-- One that was refused stays so in the seconds in which its new sending can be undone.
ALTER TABLE transfers.request
  DROP CONSTRAINT request_sending_only_ready_check,
  ADD CONSTRAINT request_sending_only_ready_check
    CHECK (num_nonnulls(sending_at, not_sent) <=
      CASE WHEN status IN ('READY_TO_SEND', 'REFUSED') THEN 1 ELSE 0 END);

-- Whether the last one that left was urgent. "is_urgent" is what somebody chose for the sending that waits,
-- which can be undone. Empty for one that left before, where both are the same.
ALTER TABLE transfers.request ADD COLUMN sent_urgent boolean;
GRANT UPDATE (sent_urgent) ON transfers.request TO filesacross_app;

-- The email that tells a practice that there is an answer. It is about the answer and not about the
-- Request, so two answers are two emails. As REQUEST_ENDS_SOON, it waits without an address. The lists
-- repeat those of V28 and add one.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED'))
      = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED')
      OR num_nonnulls(recipient, closed_link) = 0),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST') THEN 3 ELSE 4 END);
