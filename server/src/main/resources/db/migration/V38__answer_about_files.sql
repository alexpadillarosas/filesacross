-- What becomes of a sent Delivery whose files aren't all accepted, or whose checks don't end (FR-17, AD-8). It
-- only adds. The release before this one never makes a sent one a draft again and wouldn't know why it is one,
-- but uploads are off in production, so none was ever sent (D-94). V35 and V36 belong to other stories.

ALTER TABLE transfers.delivery
  -- When the sender was asked last by email about files that weren't accepted. A later one is asked about, too,
  -- but only once somebody has answered since.
  ADD COLUMN question_told_at timestamptz,
  -- When it was said that the checks take long. Once for each time that it was sent.
  ADD COLUMN delay_told_at timestamptz,
  -- Why files weren't accepted since it was sent, once for each file. It stays until it is sent again, because
  -- the rows of the files go with the draft, and Staff still read what became of what they were told of.
  ADD COLUMN refused_whys text[] NOT NULL DEFAULT '{}' CONSTRAINT delivery_refused_whys_check
    CHECK (refused_whys <@ ARRAY['VIRUS', 'PASSWORD', 'NOT_SCANNABLE', 'NOT_ACCEPTED', 'WRONG_KIND', 'DAMAGED',
      'TOO_MUCH']),
  -- How many of its files the net removed since then, because nothing had looked after it in time.
  ADD COLUMN given_up integer NOT NULL DEFAULT 0 CHECK (given_up >= 0),
  -- When it became a draft again, and why. Both go when it is sent again.
  ADD COLUMN returned_at timestamptz,
  ADD COLUMN returned_why text CONSTRAINT delivery_returned_why_check
    CHECK (returned_why IN ('REPLACING', 'ALL_REFUSED', 'NO_ANSWER', 'NOT_CHECKED')),
  ADD CONSTRAINT delivery_returned_check CHECK ((returned_at IS NULL) = (returned_why IS NULL)
    AND (state = 'DRAFT' OR returned_why IS NULL)),
  ADD CONSTRAINT delivery_told_check
    CHECK (state = 'SENT' OR num_nonnulls(question_told_at, delay_told_at) = 0 AND given_up = 0);
GRANT UPDATE (question_told_at, delay_told_at, refused_whys, given_up, returned_at, returned_why)
  ON transfers.delivery TO filesacross_app;

-- There is one way back, and it says why. Then nothing is left of who sent it and when, so nobody takes it for
-- a sent one. Until then, only what its senders were told is written down. As in V34, a sent one can't go yet,
-- and the story that deletes finished Requests (6.16) must give it a way out here.
CREATE OR REPLACE FUNCTION transfers.check_delivery() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF OLD.state <> 'DRAFT' AND (TG_OP = 'DELETE' OR CASE NEW.state
        WHEN 'DRAFT' THEN NEW.returned_why IS NULL
        ELSE (NEW.kind, NEW.sender_name, NEW.press, NEW.sent_at)
          IS DISTINCT FROM (OLD.kind, OLD.sender_name, OLD.press, OLD.sent_at) END) THEN
      RAISE EXCEPTION 'What was sent stays as it is'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'delivery_sent_stays';
    END IF;
    RETURN CASE TG_OP WHEN 'DELETE' THEN OLD ELSE NEW END;
  END $$;

-- What the History of what it was sent for says about it. Nothing about one in a draft.
ALTER TABLE core.refused_file
  ADD COLUMN noted text CONSTRAINT refused_file_noted_check CHECK (noted IN ('REFUSED', 'LEFT_OUT'));
GRANT UPDATE (noted) ON core.refused_file TO filesacross_app;

-- The deliveries that something may have to be done about: see V4. It gives only their IDs, and whoever asks
-- decides again for each one, under its locks. The moments are those of the settings now. A file is due a day
-- before the net removes it, because that day is what the end of its delivery is behind.
GRANT SELECT (id, practice_id, request_id, round, state, sent_at, question_told_at, delay_told_at)
  ON transfers.delivery TO filesacross_lookup;
CREATE POLICY lookup ON transfers.delivery FOR SELECT TO filesacross_lookup USING (true);
GRANT SELECT (subject_id, refused_at, left_out_at, noted) ON core.refused_file TO filesacross_lookup;
CREATE POLICY lookup ON core.refused_file FOR SELECT TO filesacross_lookup USING (true);
CREATE INDEX ON transfers.delivery (sent_at) WHERE state = 'SENT';
CREATE FUNCTION transfers.find_due_deliveries(at_moment timestamptz, sent_before timestamptz,
    delayed_before timestamptz, asked_before timestamptz, unanswered_before timestamptz, after_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT d.id, d.practice_id
        FROM transfers.delivery d JOIN transfers.request r ON r.id = d.request_id
          CROSS JOIN LATERAL (SELECT count(*) AS there, count(*) FILTER (WHERE f.state <> 'CLEARED') AS checking,
              min(f.delete_at) AS delete_at
            FROM core.incoming_file f WHERE f.subject_id = d.id AND f.state <> 'REMOVING') f
          CROSS JOIN LATERAL (SELECT count(*) FILTER (WHERE c.noted IS NULL) AS new,
              count(*) FILTER (WHERE c.left_out_at IS NULL) AS open,
              min(c.refused_at) FILTER (WHERE c.left_out_at IS NULL
                AND (d.question_told_at IS NULL OR c.refused_at > d.question_told_at)) AS unasked,
              max(c.left_out_at) AS answered,
              max(c.refused_at) FILTER (WHERE c.left_out_at IS NULL) AS newest
            FROM core.refused_file c WHERE c.subject_id = d.id) c
        WHERE d.state = 'SENT' AND r.status = 'BEING_CHECKED'
          AND NOT EXISTS (SELECT FROM transfers.delivery n WHERE n.request_id = d.request_id AND n.round > d.round)
          AND (f.there = 0
            OR d.sent_at <= sent_before AND f.checking > 0
            OR f.delete_at <= at_moment + interval '1 day'
            OR d.delay_told_at IS NULL AND d.sent_at <= delayed_before AND f.checking > 0
            OR c.new > 0
            OR c.open > 0 AND (c.newest <= unanswered_before
              OR c.unasked <= asked_before
                AND (d.question_told_at IS NULL OR c.answered >= d.question_told_at)))
          AND (after_id IS NULL OR d.id > after_id)
        ORDER BY d.id LIMIT 100 $$;
GRANT EXECUTE ON FUNCTION transfers.find_due_deliveries TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.find_due_deliveries OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;

-- The emails about it: to the sender, from the practice and without a link, and one to the Reply Inbox, whose
-- address is looked up when it is sent. All of them are about the Request. The lists repeat those of V37, and
-- that of the sender the one of V36, and add these.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE')) = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
        'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE')
      OR num_nonnulls(recipient, closed_link) = 0),
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED') AND state = 'WAITING' THEN 2 ELSE 0 END),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN',
        'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
        'FILES_DELETED', 'CHECK_DELAYED') THEN 3
      ELSE 4 END),
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED') OR closed_link IS NULL);
