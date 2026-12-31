-- An Old Practice that doesn't answer is reminded (FR-10). It repeats lists of V32 and earlier ones and adds to
-- them. The release before works with this too: it knows neither the columns nor the table, so nothing demands
-- them, and it leaves old values in them. So a value from before the last sending never counts. For what it sent
-- or opened, the time is counted from that sending. It is counted too short in one case: when that release let a
-- Request go on after a stop, the next reminder can come too early, once. One whose reminders had run out before
-- that gets none until it is sent again.

ALTER TABLE transfers.request
  -- From when the next reminder is counted, unless the last sending was later. Empty while none can come, and in
  -- what the release before wrote.
  ADD COLUMN remind_from timestamptz,
  -- When the time after the last one was over and nobody had answered. Only what is later than the last sending
  -- counts.
  ADD COLUMN reminders_ran_out_at timestamptz;
GRANT UPDATE (remind_from, reminders_ran_out_at) ON transfers.request TO filesacross_app;
CREATE INDEX ON transfers.request (entry_id) WHERE status IN ('SENT', 'OPENED');

-- Each reminder that was made. How many were sent, and when the next one is due, is worked out from these.
-- Nobody who helps a practice sees them, so no policy opens the table for them.
ALTER TABLE transfers.request_sending ADD UNIQUE (grant_id, request_id, practice_id);
CREATE INDEX ON transfers.request_sending (address);
CREATE TABLE transfers.request_reminder (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  -- Of the link in it, which is the one that was sent. Another sending begins another round.
  grant_id uuid NOT NULL,
  -- Which one it is with that link, for the History. When one never left, the next one has the same number.
  number integer NOT NULL CHECK (number > 0),
  -- Whether that link had been opened, because the words depend on it.
  was_opened boolean NOT NULL,
  made_at timestamptz NOT NULL,
  -- The day at the Old Practice. It leaves on that day or never.
  made_on date NOT NULL,
  -- Then it doesn't count.
  never_left_at timestamptz,
  -- Whatever goes wrong or runs twice, nobody gets two for one Request on one day.
  CONSTRAINT request_reminder_once_a_day UNIQUE (request_id, made_on),
  -- With that sending its Request goes too.
  FOREIGN KEY (grant_id, request_id, practice_id)
    REFERENCES transfers.request_sending (grant_id, request_id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON transfers.request_reminder (grant_id, made_at);
CREATE INDEX ON transfers.request_reminder (practice_id);
ALTER TABLE transfers.request_reminder ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.request_reminder USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.request_reminder TO filesacross_app;
GRANT UPDATE (never_left_at) ON transfers.request_reminder TO filesacross_app;

CREATE FUNCTION transfers.keep_never_left() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    RAISE EXCEPTION 'That a reminder never left is said once'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'request_reminder_never_left';
  END $$;
CREATE TRIGGER keep_never_left BEFORE UPDATE ON transfers.request_reminder
  FOR EACH ROW WHEN (OLD.never_left_at IS NOT NULL) EXECUTE FUNCTION transfers.keep_never_left();

-- The email with a reminder is about the reminder, and has the link of the sending. So one grant can have
-- several emails, but still only one that brings the Request.
ALTER TABLE core.email
  DROP CONSTRAINT email_grant_id_key,
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER')) = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_grant_check,
  ADD CONSTRAINT email_grant_check
    CHECK ((template IN ('REQUEST', 'REQUEST_REMINDER')) = (grant_id IS NOT NULL)),
  DROP CONSTRAINT email_no_link_waits_check,
  ADD CONSTRAINT email_no_link_waits_check
    CHECK (template NOT IN ('REQUEST', 'REQUEST_REMINDER') OR closed_link IS NULL),
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER') AND state = 'WAITING'
      THEN 2 ELSE 0 END),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER') THEN 3
      ELSE 4 END);
CREATE UNIQUE INDEX email_one_request_for_a_grant ON core.email (grant_id) WHERE template = 'REQUEST';
CREATE UNIQUE INDEX email_one_for_a_reminder ON core.email (about_id) WHERE template = 'REQUEST_REMINDER';
CREATE INDEX ON core.email (grant_id);

-- As in V33, and now an email with a reminder is a proof too. It can be the only one that arrived there. What
-- somebody confirmed between the Request and the reminder came before the reminder, so its own moment counts.
CREATE OR REPLACE FUNCTION transfers.has_report(wanted_address text, wanted_problem text) RETURNS boolean
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (
          SELECT FROM transfers.request_sending s JOIN core.email e ON e.grant_id = s.grant_id
            LEFT JOIN transfers.request_reminder m ON e.template = 'REQUEST_REMINDER' AND m.id = e.about_id
          WHERE s.practice_id = core.current_practice() AND s.address = wanted_address
            AND e.template IN ('REQUEST', 'REQUEST_REMINDER')
            AND CASE wanted_problem WHEN 'COMPLAINT' THEN e.report = 'COMPLAINT'
                  WHEN 'RETURNED' THEN e.report IN ('RETURNED', 'NO_MAILBOX') END
            AND transfers.is_report_of_now(s.mark, s.address, coalesce(m.made_at, s.sent_at),
              wanted_problem = 'COMPLAINT')) $$;

-- What crosses practices: see V4.
GRANT SELECT (status_since, remind_from, reminders_ran_out_at, is_urgent, sent_urgent) ON transfers.request
  TO filesacross_lookup;
GRANT SELECT (id, state) ON transfers.directory_entry TO filesacross_lookup;
GRANT SELECT (grant_id, address, request_id, sent_at) ON transfers.request_sending TO filesacross_lookup;
GRANT SELECT (request_id, grant_id, made_at, made_on, never_left_at) ON transfers.request_reminder
  TO filesacross_lookup;
CREATE POLICY lookup ON transfers.request_reminder FOR SELECT TO filesacross_lookup USING (true);

-- Requests that can be due for a reminder at Old Practices where it is morning. Whoever asks looks at each one
-- again. The urgent ones come first, then those that have waited longest. For each state it gets the day there
-- and how many minutes of its morning are over. Each mailbox has its own minute, so that not everything leaves at
-- once, and all that is for one mailbox comes together.
CREATE FUNCTION transfers.find_requests_to_remind(morning_states text[], their_days date[],
    minutes_over integer[], spread_over integer, counted_before timestamptz, seen uuid[], most integer)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT r.id, r.practice_id
        FROM unnest(morning_states, their_days, minutes_over) AS w (state, today, gone)
          JOIN transfers.directory_entry e ON e.state = w.state
          JOIN transfers.directory_address a ON a.entry_id = e.id AND a.problem IS NULL
          JOIN transfers.request r ON r.entry_id = e.id AND r.sent_mark = a.mark
          CROSS JOIN LATERAL (SELECT max(s.sent_at) AS sent_at FROM transfers.request_sending s
            WHERE s.request_id = r.id) last
          CROSS JOIN LATERAL (SELECT greatest(
              coalesce(greatest(r.remind_from, last.sent_at), r.status_since), max(m.made_at)) AS at
            FROM transfers.request_reminder m WHERE m.request_id = r.id AND m.never_left_at IS NULL) counted
        WHERE r.status IN ('SENT', 'OPENED') AND r.sending_next IS NULL
          AND (r.reminders_ran_out_at IS NULL OR r.reminders_ran_out_at < last.sent_at)
          AND mod(hashtextextended(a.address, 0) & 9223372036854775807, spread_over) <= w.gone
          AND counted.at < counted_before
          AND NOT EXISTS (SELECT FROM transfers.request_reminder m
            WHERE m.request_id = r.id AND m.made_on = w.today)
          AND NOT EXISTS (SELECT FROM unnest(seen) AS s (id) WHERE s.id = r.id)
        ORDER BY coalesce(r.sent_urgent, r.is_urgent) DESC, counted.at, r.id LIMIT most $$;

-- How many reminders a mailbox gets from a moment on, from all practices together. Only a number, and the program
-- tells nobody. One that never left doesn't count.
CREATE FUNCTION transfers.count_reminders(wanted_address text, since timestamptz) RETURNS bigint
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT count(*) FROM transfers.request_sending s
          JOIN transfers.request_reminder m ON m.grant_id = s.grant_id
        WHERE s.address = wanted_address AND m.made_at >= since AND m.never_left_at IS NULL $$;
GRANT EXECUTE ON FUNCTION transfers.find_requests_to_remind, transfers.count_reminders TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.find_requests_to_remind OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.count_reminders OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;

-- As in V24, but reminders come last. Nobody waits for one.
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
SET LOCAL ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION core.find_due_emails(at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.email
        WHERE state = 'WAITING' AND due_at <= at_moment
        ORDER BY template NOT IN ('REPLY_INBOX_CODE', 'UPLOAD_CODE', 'SIGN_IN_RESET', 'INVITATION'),
          template = 'REQUEST_REMINDER', due_at LIMIT 100 $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
