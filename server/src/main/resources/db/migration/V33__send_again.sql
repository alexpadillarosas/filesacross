-- A Request that was sent can be sent again after its address changed, and an address from which emails came
-- back can be confirmed again by a call (FR-9). It repeats lists of V32 and adds to them. The release before
-- works with this too: what it sends gets its row in the first table below from a trigger, so a report about
-- such an email counts. It doesn't know the day of a confirmation, so what it confirms or replaces has none.

-- Where each sending of a Request went. The Request itself knows only the last one, but a report can be about
-- any of them. Only the trigger below adds rows. Nobody who helps a practice sees it, so no policy opens it for
-- them.
CREATE TABLE transfers.request_sending (
  -- Of the Upload Link that the email brought. Its email names the same one.
  grant_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  entry_id uuid NOT NULL REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  address text NOT NULL,
  -- Of the address at that moment. While the entry has the same one, the address is still that one.
  mark uuid NOT NULL,
  is_urgent boolean NOT NULL,
  sent_at timestamptz NOT NULL,
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE,
  FOREIGN KEY (grant_id, practice_key) REFERENCES core.access_grant (id, practice_key) ON DELETE CASCADE
);
CREATE INDEX ON transfers.request_sending (request_id, sent_at);
CREATE INDEX ON transfers.request_sending (practice_id, address);
CREATE INDEX ON transfers.request_sending (entry_id);

-- What was sent until now. Of an earlier link of the same Request, it is only known where it went when its
-- mark is the one of the last. The owner sees these rows only without FORCE.
ALTER TABLE transfers.request NO FORCE ROW LEVEL SECURITY;
ALTER TABLE core.access_grant NO FORCE ROW LEVEL SECURITY;
INSERT INTO transfers.request_sending (grant_id, practice_id, request_id, entry_id, address, mark, is_urgent,
    sent_at)
  SELECT g.id, g.practice_id, r.id, r.entry_id, r.sent_to, r.sent_mark, coalesce(r.sent_urgent, r.is_urgent),
    g.made_at
  FROM core.access_grant g JOIN transfers.request r ON r.id = g.subject_id AND r.practice_id = g.practice_id
  WHERE g.purpose = 'UPLOAD' AND r.sent_to IS NOT NULL AND r.sent_mark IS NOT NULL
    AND (g.basis = r.sent_mark OR NOT EXISTS (SELECT FROM core.access_grant n
      WHERE n.subject_id = g.subject_id AND n.purpose = 'UPLOAD' AND (n.made_at, n.id) > (g.made_at, g.id)));
-- "is_urgent" is only what somebody chose the last time, also for a sending that was undone.
UPDATE transfers.request SET sent_urgent = is_urgent WHERE sent_to IS NOT NULL AND sent_urgent IS NULL;
ALTER TABLE core.access_grant FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request_sending ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.request_sending USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.request_sending TO filesacross_app;

-- Every Upload Link goes out with an email, after the Request got the address where it goes.
CREATE FUNCTION transfers.keep_sending() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    INSERT INTO transfers.request_sending (grant_id, practice_id, request_id, entry_id, address, mark,
        is_urgent, sent_at)
      SELECT NEW.id, NEW.practice_id, r.id, r.entry_id, r.sent_to, r.sent_mark, r.is_urgent, NEW.made_at
      FROM transfers.request r WHERE r.id = NEW.subject_id AND r.practice_id = NEW.practice_id
        AND r.sent_to IS NOT NULL AND r.sent_mark IS NOT NULL;
    RETURN NULL;
  END $$;
CREATE TRIGGER keep_sending AFTER INSERT ON core.access_grant
  FOR EACH ROW WHEN (NEW.purpose = 'UPLOAD') EXECUTE FUNCTION transfers.keep_sending();

-- One that is open stays as it is in the seconds in which its new sending can be undone. Never one whose
-- files are being checked, or that has ended.
ALTER TABLE transfers.request
  DROP CONSTRAINT request_sending_only_ready_check,
  ADD CONSTRAINT request_sending_only_ready_check
    CHECK (num_nonnulls(sending_at, not_sent) <=
      CASE WHEN status IN ('READY_TO_SEND', 'REFUSED', 'SENT', 'OPENED', 'CANNOT_UPLOAD') THEN 1 ELSE 0 END);

-- The provider accepted it and never tried to deliver it, for a reason that says nothing about the address:
-- something in our email, or a list of its own.
ALTER TABLE core.email
  DROP CONSTRAINT email_report_check,
  ADD CONSTRAINT email_report_check
    CHECK (report IN ('DELAYED', 'DELIVERED', 'NOT_TRIED', 'RETURNED', 'NO_MAILBOX', 'COMPLAINT'));

-- The day when somebody phoned and the address was right, which every practice may see. It is the day of the
-- call and not of the decision about it, where the practice that phoned is. Without a time, and never who or
-- which practice it was. Empty after a reversal, because the day of the earlier address isn't kept.
ALTER TABLE transfers.directory_address ADD COLUMN confirmed_on date;
GRANT UPDATE (confirmed_on) ON transfers.directory_address TO filesacross_app;
ALTER TABLE core.practice NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.directory_call NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.address_change NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.stopped_mailbox NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.directory_address NO FORCE ROW LEVEL SECURITY, DISABLE TRIGGER USER;
UPDATE transfers.directory_address a SET confirmed_on = (
    SELECT (w.phoned_at AT TIME ZONE coalesce(p.time_zone, 'Australia/Sydney'))::date
    FROM (
      SELECT c.practice_id, c.proposed_at AS phoned_at, c.ended_at, true AS is_change
        FROM transfers.address_change c WHERE c.new_mark = a.mark
      UNION ALL SELECT c.practice_id, c.called_at, c.ended_at, false FROM transfers.directory_call c
        WHERE c.entry_id = a.entry_id AND c.address = a.address AND c.state = 'CONFIRMED') w
      JOIN core.practice p ON p.id = w.practice_id
    ORDER BY w.is_change DESC, w.ended_at DESC LIMIT 1)
  WHERE NOT EXISTS (SELECT FROM transfers.address_change c WHERE c.restored_mark = a.mark);
-- Until now, only the entry whose email came back said so, and every other one with the same mailbox was
-- found by its text. From now on each says it, and they are stopped and confirmed again together.
UPDATE transfers.directory_address a SET problem = w.problem
  FROM (SELECT address, min(problem) AS problem FROM (
      SELECT address, problem FROM transfers.directory_address WHERE problem IS NOT NULL
      UNION ALL SELECT address, problem FROM transfers.stopped_mailbox) each_one GROUP BY address) w
  WHERE w.address = a.address AND a.problem IS DISTINCT FROM w.problem;
ALTER TABLE transfers.directory_address FORCE ROW LEVEL SECURITY, ENABLE TRIGGER USER;
ALTER TABLE transfers.stopped_mailbox FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.address_change FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.directory_call FORCE ROW LEVEL SECURITY;
ALTER TABLE core.practice FORCE ROW LEVEL SECURITY;

-- The confirmation that a call is about, when emails to the address came back and the Old Practice says that
-- it is right all the same. Empty for a call about an entry without an address. It never changes. Each time
-- that an address is confirmed again it gets another mark, so a call is good for one time, and an old one
-- that still waits never counts for a later problem.
ALTER TABLE transfers.directory_call ADD COLUMN about_mark uuid;

-- Which mark took the place of which when the same address was confirmed again. Marks are random, so this
-- says nothing about anybody. The application has no right here.
CREATE TABLE transfers.renewed_mark (
  earlier_mark uuid PRIMARY KEY,
  later_mark uuid NOT NULL
);

-- An address that is right again isn't stopped for anybody any more. That needs an entry that has it. One that
-- no entry has any more stays stopped, unless a reversal brings it back (D-100, open).
CREATE FUNCTION transfers.note_confirmed_again() RETURNS trigger
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    DELETE FROM transfers.stopped_mailbox WHERE address = NEW.address;
    INSERT INTO transfers.renewed_mark (earlier_mark, later_mark) VALUES (OLD.mark, NEW.mark);
    RETURN NULL;
  END $$;
CREATE TRIGGER note_confirmed_again AFTER UPDATE ON transfers.directory_address
  FOR EACH ROW WHEN (NEW.address = OLD.address AND OLD.problem IS NOT NULL AND NEW.problem IS NULL)
  EXECUTE FUNCTION transfers.note_confirmed_again();

-- What crosses practices: see V4.
GRANT SELECT (address, problem) ON transfers.directory_address TO filesacross_lookup;
GRANT SELECT (address, about_mark, ended_at, decided_by_platform) ON transfers.directory_call
  TO filesacross_lookup;
GRANT SELECT (new_address, second_by_platform, platform_by) ON transfers.address_change TO filesacross_lookup;
GRANT SELECT ON transfers.renewed_mark TO filesacross_lookup;
GRANT SELECT (practice_id, request_id, entry_id, mark) ON transfers.request_sending TO filesacross_lookup;
CREATE POLICY lookup ON transfers.request_sending FOR SELECT TO filesacross_lookup USING (true);
-- Only what the functions of V32 asked, which are replaced below.
REVOKE SELECT (sent_to) ON transfers.request FROM filesacross_lookup;
REVOKE SELECT (old_address) ON transfers.address_change FROM filesacross_lookup;

-- Whether a report about an email still says something about its mailbox. It does while the entry has the same
-- confirmation, and also when the entry has another address by now. It doesn't once somebody phoned since then
-- and that mailbox was right, whichever practice and entry it was: with a call, or with a change to it that
-- counts. But a person marks an email as spam, perhaps long after it arrived and after such a call. So that
-- counts until the Super Admin has confirmed the mailbox since the email was sent (D-84).
CREATE FUNCTION transfers.is_report_of_now(sent_mark uuid, sent_address text, sent_at timestamptz,
    is_complaint boolean)
  RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (SELECT FROM transfers.directory_address a
          WHERE a.address = sent_address AND a.mark = sent_mark)
        OR NOT EXISTS (
          SELECT FROM transfers.directory_call c
            WHERE c.address = sent_address AND c.state = 'CONFIRMED' AND c.ended_at >= sent_at
              AND (NOT is_complaint OR c.decided_by_platform IS NOT NULL)
          UNION ALL SELECT FROM transfers.address_change c
            WHERE c.new_address = sent_address AND c.state = 'APPROVED' AND c.reversed_at IS NULL
              AND c.ended_at >= sent_at
              AND (NOT is_complaint OR num_nonnulls(c.second_by_platform, c.platform_by) > 0)) $$;

-- Whether it is the same address, which was only confirmed again since then.
CREATE FUNCTION transfers.is_confirmed_again(earlier_mark uuid, later_mark uuid) RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ WITH RECURSIVE since (mark) AS (
            SELECT r.later_mark FROM transfers.renewed_mark r
              WHERE r.earlier_mark = is_confirmed_again.earlier_mark
          UNION SELECT r.later_mark FROM since s JOIN transfers.renewed_mark r ON r.earlier_mark = s.mark)
        SELECT EXISTS (SELECT FROM since s WHERE s.mark = is_confirmed_again.later_mark) $$;

GRANT EXECUTE ON FUNCTION transfers.is_report_of_now, transfers.is_confirmed_again TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.is_report_of_now OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.is_confirmed_again OWNER TO filesacross_lookup;
SET LOCAL ROLE filesacross_lookup;
-- For the functions below that run with the rights of the owner of the tables.
GRANT EXECUTE ON FUNCTION transfers.is_report_of_now TO filesacross_migrator;

-- Whether another practice still waits for something from this entry, or can send it again: whatever address it
-- went to, because the next sending goes to the one of now. Otherwise two changes in a row could take the
-- Requests of others to an address that only one practice vouched for. A refused one can be sent again too. One
-- that was never sent doesn't count, as before (D-81, open). The mark and the address say nothing any more, and
-- stay because the release before gives them.
CREATE OR REPLACE FUNCTION transfers.other_practice_waits_for(wanted_entry_id uuid, wanted_mark uuid,
    wanted_address text)
  RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (SELECT FROM transfers.request
          WHERE entry_id = wanted_entry_id
            AND status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'REFUSED', 'BEING_CHECKED')
            AND practice_id <> core.current_practice()) $$;

-- As in V32, but for the numbers. While a proposal waits, they are the Requests of the rule above, of every
-- practice. Once it has an effect, they are all that ever went to the new address, also when they were sent to
-- another one since, or when that address was confirmed again or came back after a later change.
CREATE OR REPLACE FUNCTION transfers.list_address_changes(waiting boolean, before_id uuid, most integer)
  RETURNS TABLE (found_id uuid, found_practice_id uuid, found_requests bigint, found_practices bigint)
  LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT core.is_platform() THEN
      RETURN;
    END IF;
    RETURN QUERY
      SELECT c.id, c.practice_id, n.requests, n.practices
      FROM (SELECT h.id, h.practice_id, h.entry_id, h.proposed_at, h.state, h.new_mark
          FROM transfers.address_change h
          WHERE (h.state = 'PENDING') = waiting AND (before_id IS NULL OR CASE WHEN waiting
              THEN (h.proposed_at, h.id) >
                (SELECT b.proposed_at, b.id FROM transfers.address_change b WHERE b.id = before_id)
              ELSE (h.proposed_at, h.id) <
                (SELECT b.proposed_at, b.id FROM transfers.address_change b WHERE b.id = before_id) END)
          ORDER BY CASE WHEN waiting THEN h.proposed_at END, CASE WHEN waiting THEN h.id END,
            h.proposed_at DESC, h.id DESC LIMIT most) c
        CROSS JOIN LATERAL (SELECT count(DISTINCT one.id) AS requests,
            count(DISTINCT one.practice_id) AS practices FROM (
          SELECT s.request_id AS id, s.practice_id FROM transfers.request_sending s
            WHERE c.state = 'APPROVED' AND s.entry_id = c.entry_id
              AND transfers.is_mark_since(c.new_mark, s.mark)
          UNION ALL SELECT r.id, r.practice_id FROM transfers.request r
            WHERE c.state <> 'APPROVED' AND r.entry_id = c.entry_id
              AND r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'REFUSED', 'BEING_CHECKED')) one) n
      ORDER BY CASE WHEN waiting THEN c.proposed_at END, CASE WHEN waiting THEN c.id END,
        c.proposed_at DESC, c.id DESC;
  END $$;

-- As in V32. An address that was confirmed again is still the one of the change that brought it, so a wrong
-- change can still be reversed.
CREATE OR REPLACE FUNCTION transfers.is_mark_since(earlier_mark uuid, later_mark uuid) RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ WITH RECURSIVE since (mark) AS (
            SELECT is_mark_since.earlier_mark
          UNION SELECT n.next_mark FROM since s JOIN (
              SELECT c.old_mark AS mark, c.restored_mark AS next_mark FROM transfers.address_change c
                WHERE c.restored_mark IS NOT NULL
              UNION ALL SELECT r.earlier_mark, r.later_mark FROM transfers.renewed_mark r) n
            ON n.mark = s.mark)
        SELECT EXISTS (SELECT FROM since s WHERE s.mark = is_mark_since.later_mark) $$;

-- As in V32, except that an address which was only confirmed again wasn't replaced.
CREATE OR REPLACE FUNCTION transfers.find_requests_to_tidy(at_moment timestamptz, after_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT r.id, r.practice_id
        FROM (SELECT entry_id, bool_or(is_held) AS is_held FROM (
              SELECT entry_id, state = 'PENDING' AND decide_by > at_moment AS is_held
                FROM transfers.address_change
              UNION ALL SELECT entry_id, false FROM transfers.past_hold) each_one GROUP BY entry_id) c
          JOIN transfers.directory_address a ON a.entry_id = c.entry_id
          JOIN transfers.request r ON r.entry_id = c.entry_id
        WHERE r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED')
          AND CASE WHEN r.sent_mark IS DISTINCT FROM a.mark
              AND NOT transfers.is_confirmed_again(r.sent_mark, a.mark)
            THEN r.address_noted IS DISTINCT FROM 'REPLACED'
            ELSE (r.address_noted IS NOT NULL) <> c.is_held END
          AND (after_id IS NULL OR r.id > after_id)
        ORDER BY r.id LIMIT 200 $$;

-- As in V21. A call about an address that was stopped waits as long as it is stopped with the same mark, and
-- every other one as long as the entry has no address.
CREATE OR REPLACE FUNCTION transfers.list_directory_calls(waiting boolean, before_id uuid, most integer)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT core.is_platform() THEN
      RETURN;
    END IF;
    IF waiting THEN
      RETURN QUERY SELECT c.id, c.practice_id FROM transfers.directory_call c
          LEFT JOIN transfers.directory_address a ON a.entry_id = c.entry_id
        WHERE c.state = 'WAITING' AND CASE WHEN c.about_mark IS NULL THEN a.entry_id IS NULL
            ELSE a.mark = c.about_mark AND a.problem IS NOT NULL END
          AND (before_id IS NULL OR (c.called_at, c.id) >
            (SELECT b.called_at, b.id FROM transfers.directory_call b WHERE b.id = before_id))
        ORDER BY c.called_at, c.id LIMIT most;
    ELSE
      RETURN QUERY SELECT c.id, c.practice_id FROM transfers.directory_call c
          LEFT JOIN transfers.directory_address a ON a.entry_id = c.entry_id
        WHERE (c.state <> 'WAITING' OR CASE WHEN c.about_mark IS NULL THEN a.entry_id IS NOT NULL
            ELSE (a.mark = c.about_mark AND a.problem IS NOT NULL) IS NOT TRUE END)
          AND (before_id IS NULL OR (c.called_at, c.id) <
            (SELECT b.called_at, b.id FROM transfers.directory_call b WHERE b.id = before_id))
        ORDER BY c.called_at DESC, c.id DESC LIMIT most;
    END IF;
  END $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;

-- Whether an email of the practice of this transaction to this address came back like this, and still says
-- something about it. It runs with the rights of whoever asks. Which reports stop an address is a list here
-- and one in the program (D-66), and both must be the same.
CREATE FUNCTION transfers.has_report(wanted_address text, wanted_problem text) RETURNS boolean
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (
          SELECT FROM transfers.request_sending s JOIN core.email e ON e.grant_id = s.grant_id
          WHERE s.practice_id = core.current_practice() AND s.address = wanted_address
            AND e.template = 'REQUEST'
            AND CASE wanted_problem WHEN 'COMPLAINT' THEN e.report = 'COMPLAINT'
                  WHEN 'RETURNED' THEN e.report IN ('RETURNED', 'NO_MAILBOX') END
            AND transfers.is_report_of_now(s.mark, s.address, s.sent_at, wanted_problem = 'COMPLAINT')) $$;
GRANT EXECUTE ON FUNCTION transfers.has_report TO filesacross_app;

-- As in V32, but it also finds an email that isn't the newest one of its Request.
CREATE OR REPLACE FUNCTION transfers.remember_late_report(wanted_address text, wanted_problem text) RETURNS void
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT transfers.has_report(wanted_address, wanted_problem) THEN
      RAISE EXCEPTION 'A mailbox is stopped only for a report about an email of this practice'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'stopped_mailbox_report';
    END IF;
    INSERT INTO transfers.stopped_mailbox AS s (address, problem) VALUES (wanted_address, wanted_problem)
      ON CONFLICT (address) DO UPDATE SET problem = least(s.problem, excluded.problem);
  END $$;

-- The part about another address is the one of V32, except that a reversal also asks the other entries with that
-- mailbox for its problem, and that the day of the confirmation goes with the address. Whoever replaces it says
-- the new one afterwards, once, and the release before says none. Every entry with a mailbox is stopped for the
-- same report. And it is right again only with its proof: a confirmed call of the practice of this transaction,
-- about exactly the confirmation that was stopped, of this entry or of another one with the same mailbox. The
-- called entry can't be one that may be there twice. It comes last, because its mark is the proof for the
-- others. After somebody marked an email as spam, the Super Admin must have been the second person (D-84).
CREATE OR REPLACE FUNCTION transfers.check_address_problem() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NEW.address <> OLD.address THEN
      IF NOT EXISTS (
          SELECT FROM transfers.address_change c WHERE c.entry_id = OLD.entry_id AND c.state = 'APPROVED'
            AND CASE WHEN c.reversed_at IS NULL
              THEN c.new_mark IS NULL AND c.old_mark = OLD.mark
                AND (c.old_address, c.new_address) = (OLD.address, NEW.address)
                AND NEW.problem IS NULL
              ELSE c.restored_mark IS NULL AND transfers.is_mark_since(c.new_mark, OLD.mark)
                AND (c.old_address, c.new_address) = (NEW.address, OLD.address)
                AND NEW.problem IS NOT DISTINCT FROM (SELECT min(s.problem) FROM (
                    SELECT address, problem FROM transfers.stopped_mailbox
                    UNION ALL SELECT address, problem FROM transfers.directory_address) s
                  WHERE s.address = NEW.address) END) THEN
        RAISE EXCEPTION 'An address is replaced only by an approved change of this practice, or its reversal'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_address_change';
      END IF;
      NEW.confirmed_on := NULL;
      RETURN NEW;
    END IF;
    IF OLD.confirmed_on IS NULL AND NEW.confirmed_on IS NOT NULL
        AND NEW.problem IS NOT DISTINCT FROM OLD.problem THEN
      RETURN NEW;
    END IF;
    IF NEW.problem IS NULL THEN
      IF OLD.problem IS NULL OR NOT EXISTS (
          SELECT FROM transfers.directory_call c JOIN transfers.directory_address a ON a.entry_id = c.entry_id
            JOIN transfers.directory_entry e ON e.id = c.entry_id AND NOT e.needs_approval
          WHERE c.state = 'CONFIRMED' AND c.address = OLD.address AND a.address = c.address
            AND a.mark = c.about_mark AND a.problem IS NOT NULL
            AND (c.decided_by_platform IS NOT NULL
              OR OLD.problem <> 'COMPLAINT' AND a.problem <> 'COMPLAINT' AND NOT EXISTS (
                SELECT FROM transfers.stopped_mailbox s
                WHERE s.address = OLD.address AND s.problem = 'COMPLAINT'))) THEN
        RAISE EXCEPTION 'An address is right again only after a call of this practice about it'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_address_again';
      END IF;
      RETURN NEW;
    END IF;
    IF OLD.problem = 'COMPLAINT' AND NEW.problem <> 'COMPLAINT'
        OR NOT transfers.has_report(NEW.address, NEW.problem) THEN
      RAISE EXCEPTION 'An address loses its mark only for a report about an email of this practice'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_address_report';
    END IF;
    RETURN NEW;
  END $$;

-- A backup from before knows the address as one that was stopped.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN')),
  DROP CONSTRAINT outside_entry_mark_check,
  ADD CONSTRAINT outside_entry_mark_check CHECK (
    (kind IN ('ADDRESS_STOPPED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN'))
      = (mark IS NOT NULL));
