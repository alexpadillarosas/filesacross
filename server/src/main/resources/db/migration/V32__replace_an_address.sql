-- The address of an Old Practice can be replaced, with a second person, and that can be reversed (AD-14).
-- Of V31, only the kinds of the log outside are used here, and they stay. The release before works with this
-- too, except that it can send no Request, also not one that was sent before: it doesn't say which
-- confirmation of the address it used, so the tables refuse the Request or its new link. Such a sending
-- stays due for some minutes and leaves with this release, or its page says that it wasn't sent.

-- Everybody who takes several of these rows takes them in one order: visits, remembered browsers, codes,
-- each by its ID. A suspension holds the practice and not the links, so it could wait for a visitor whose
-- link is locked at that moment, while the visitor waits for it.
CREATE OR REPLACE FUNCTION core.end_link_visits() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    scope text := coalesce(current_setting('filesacross.practice', true), '');
  BEGIN
    PERFORM set_config('filesacross.practice', NEW.id::text, true);
    WITH held AS (SELECT id FROM core.link_visit WHERE practice_id = NEW.id ORDER BY id FOR UPDATE)
      DELETE FROM core.link_visit v USING held WHERE v.id = held.id;
    WITH held AS (SELECT id FROM core.remembered_browser WHERE practice_id = NEW.id ORDER BY id FOR UPDATE)
      DELETE FROM core.remembered_browser b USING held WHERE b.id = held.id;
    WITH held AS (SELECT id FROM core.access_code
        WHERE practice_id = NEW.id AND purpose = 'OPEN_LINK' AND ended_at IS NULL ORDER BY id FOR UPDATE)
      UPDATE core.access_code c SET ended_at = now() FROM held WHERE c.id = held.id;
    PERFORM set_config('filesacross.practice', scope, true);
    RETURN NULL;
  END $$;

-- An address gets another mark only when it becomes another one, or when it is right again after emails to
-- it came back. So a report that arrives while a change is proposed doesn't spoil the proof below.
CREATE OR REPLACE FUNCTION transfers.renew_address_mark() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    NEW.mark = CASE WHEN NEW.address <> OLD.address OR OLD.problem IS NOT NULL AND NEW.problem IS NULL
      THEN gen_random_uuid() ELSE OLD.mark END;
    RETURN NEW;
  END $$;

ALTER TABLE transfers.request
  -- The mark of the address when it was sent. While the entry has the same one, the address is still that
  -- one. The text alone would say so again after a change and its reversal.
  ADD COLUMN sent_mark uuid,
  -- What the History said last about its address, so that it says each thing once. NOT_HELD says that its
  -- link had ended or was locked when a hold began, so the History says nothing of that hold. It decides
  -- nothing: whether a Request is on hold is worked out from the proposal, each time.
  ADD COLUMN address_noted text CONSTRAINT request_address_noted_check
    CHECK (address_noted IN ('ON_HOLD', 'NOT_HELD', 'REPLACED'));
-- Until now an address could only be added. So whatever was sent to it was sent with the mark of now, or
-- with one that a problem ended, and then nothing works anyway. The owner sees these rows only without
-- FORCE.
ALTER TABLE transfers.request NO FORCE ROW LEVEL SECURITY;
UPDATE transfers.request r SET sent_mark = coalesce(
    (SELECT a.mark FROM transfers.directory_address a WHERE a.entry_id = r.entry_id AND a.address = r.sent_to),
    gen_random_uuid())
  WHERE r.sent_to IS NOT NULL;
ALTER TABLE transfers.request FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request
  ADD CONSTRAINT request_sent_mark_check CHECK (status <> 'SENT' OR sent_mark IS NOT NULL);
CREATE INDEX ON transfers.request (entry_id, sent_mark)
  WHERE status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED');
GRANT UPDATE (sent_mark, address_noted) ON transfers.request TO filesacross_app;

-- What an Upload Link stands on: the same mark. core knows only that time for which this was held back
-- doesn't count.
ALTER TABLE core.access_grant
  ADD COLUMN basis uuid,
  ADD CONSTRAINT access_grant_basis_check CHECK (purpose = 'UPLOAD' OR basis IS NULL);
ALTER TABLE core.access_grant NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request NO FORCE ROW LEVEL SECURITY;
UPDATE core.access_grant g SET basis = coalesce(
    (SELECT r.sent_mark FROM transfers.request r WHERE r.id = g.subject_id), gen_random_uuid())
  WHERE g.purpose = 'UPLOAD' AND g.ended_at IS NULL;
ALTER TABLE transfers.request FORCE ROW LEVEL SECURITY;
ALTER TABLE core.access_grant FORCE ROW LEVEL SECURITY;
ALTER TABLE core.access_grant ADD CONSTRAINT access_grant_live_basis_check
  CHECK (purpose <> 'UPLOAD' OR basis IS NOT NULL OR ended_at IS NOT NULL);

-- A proposal to replace the address of an entry, by a person of a practice, and what became of it. Only
-- for that practice and the Super Admin. Every other practice learns that there is one, from the functions
-- below, and nothing else. Nobody who helps a practice sees it, so no policy opens it for them: one person
-- could otherwise propose and approve through two doors.
CREATE TABLE transfers.address_change (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  entry_id uuid NOT NULL REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  -- The form that proposed it, so that the same form sent twice proposes one.
  form_id uuid NOT NULL,
  -- As in a call: the number that was called, and the web page where it was found.
  phone text NOT NULL CHECK (phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  listing text NOT NULL CHECK (length(listing) <= 2000 AND listing ~ '^https://[a-z0-9-]+(\.[a-z0-9-]+)+([/?#][!-~]*)?$'),
  old_address text NOT NULL CHECK (length(old_address) <= 254 AND old_address = lower(old_address)
    AND old_address ~ '^[^@\s]+@[^@\s]+$'),
  new_address text NOT NULL CHECK (length(new_address) <= 254 AND new_address = lower(new_address)
    AND new_address ~ '^[^@\s]+@[^@\s]+$'),
  -- Of the address that it replaces, and of the new one. Each is the proof for one change only.
  old_mark uuid NOT NULL,
  new_mark uuid,
  proposed_by uuid NOT NULL,
  proposed_at timestamptz NOT NULL,
  -- Both are fixed when it is proposed. From decide_by on, nothing is on hold because of it, also when no
  -- job has written that down yet.
  remind_at timestamptz NOT NULL,
  reminded_at timestamptz,
  decide_by timestamptz NOT NULL,
  -- The second person: somebody else of the practice, or the Super Admin, who belongs to none.
  second_by uuid,
  second_by_platform uuid,
  second_at timestamptz,
  -- The Super Admin, after a second person of the practice.
  platform_by uuid,
  platform_at timestamptz,
  -- CANCELLED because the practice was suspended.
  state text NOT NULL CONSTRAINT address_change_state_check
    CHECK (state IN ('PENDING', 'APPROVED', 'REJECTED', 'TAKEN_BACK', 'TIMED_OUT', 'CANCELLED')),
  ended_at timestamptz,
  reversed_by uuid,
  reversed_at timestamptz,
  -- That the old address got when it came back. With it, the change before this one can be reversed too.
  restored_mark uuid,
  UNIQUE (practice_id, form_id),
  CONSTRAINT address_change_other_check CHECK (new_address <> old_address),
  CONSTRAINT address_change_times_check CHECK (remind_at > proposed_at AND decide_by > remind_at),
  CONSTRAINT address_change_ended_check CHECK ((state = 'PENDING') = (ended_at IS NULL)),
  -- A hold never lasts longer than it was said.
  CONSTRAINT address_change_end_check CHECK (ended_at BETWEEN proposed_at AND decide_by),
  CONSTRAINT address_change_second_check CHECK (num_nonnulls(second_by, second_by_platform) =
    CASE WHEN second_at IS NULL THEN 0 ELSE 1 END),
  CONSTRAINT address_change_platform_check CHECK (num_nonnulls(platform_by, platform_at) IN (0, 2)
    AND (platform_by IS NULL OR second_by IS NOT NULL)),
  -- Never whoever proposed it, in whatever role.
  CONSTRAINT address_change_not_proposer_check CHECK (second_by <> proposed_by
    AND second_by_platform <> proposed_by AND platform_by <> proposed_by),
  CONSTRAINT address_change_approved_check CHECK (state <> 'APPROVED' OR second_at IS NOT NULL),
  CONSTRAINT address_change_effect_check CHECK (state = 'APPROVED' OR new_mark IS NULL),
  CONSTRAINT address_change_reversed_check CHECK (num_nonnulls(reversed_by, reversed_at) IN (0, 2)
    AND (reversed_at IS NULL OR new_mark IS NOT NULL) AND (restored_mark IS NULL OR reversed_at IS NOT NULL)),
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (proposed_by, practice_key) REFERENCES core.person (id, practice_key),
  FOREIGN KEY (second_by, practice_key) REFERENCES core.person (id, practice_key)
);
-- One at a time for an entry, whichever practice proposes it.
CREATE UNIQUE INDEX address_change_one_pending ON transfers.address_change (entry_id) WHERE state = 'PENDING';
CREATE INDEX ON transfers.address_change (practice_id, proposed_at);
CREATE INDEX ON transfers.address_change (proposed_at, id);
CREATE INDEX ON transfers.address_change (entry_id);
CREATE INDEX ON transfers.address_change (old_mark);
CREATE INDEX ON transfers.address_change (new_mark);
CREATE INDEX ON transfers.address_change (proposed_by);
CREATE INDEX ON transfers.address_change (second_by);
ALTER TABLE transfers.address_change ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.address_change USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, UPDATE (reminded_at, second_by, second_by_platform, second_at, platform_by, platform_at,
  state, ended_at, new_mark, reversed_by, reversed_at, restored_mark) ON transfers.address_change
  TO filesacross_app;

-- When a practice is deleted, so are its proposals. The time that they held up the links of others must
-- still count, and each Request to an address that was replaced must still be noted as such. So this much
-- stays here, without a word about whose they were. The application has no right here. No practice is deleted
-- yet. Whoever builds that must first decide about its approved changes, because without them nobody can
-- reverse them, or an earlier one of the same entry, and an entry with a reversed one no longer demands the
-- Super Admin.
CREATE TABLE transfers.past_hold (
  entry_id uuid NOT NULL REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  mark uuid NOT NULL,
  began timestamptz NOT NULL,
  ended timestamptz NOT NULL CHECK (ended >= began)
);
CREATE INDEX ON transfers.past_hold (mark);
CREATE INDEX ON transfers.past_hold (entry_id);
CREATE FUNCTION transfers.keep_hold() RETURNS trigger
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    INSERT INTO transfers.past_hold (entry_id, mark, began, ended) VALUES (OLD.entry_id, OLD.old_mark,
      OLD.proposed_at, greatest(OLD.proposed_at, least(coalesce(OLD.ended_at, now()), OLD.decide_by)));
    RETURN OLD;
  END $$;
CREATE TRIGGER keep_hold BEFORE DELETE ON transfers.address_change
  FOR EACH ROW EXECUTE FUNCTION transfers.keep_hold();

-- A mailbox from which emails came back, or where somebody marked one as spam, stays one when the entry gets
-- another address, also when the report comes only afterwards. Otherwise it could be confirmed again for
-- another entry, or a reversal would bring it back as a good one. It isn't meant for good: a call that
-- confirms this mailbox again (Story 3.10) will clear it here and for every entry that has it, in one
-- transaction. Until then nothing does. Only the two functions below write here.
CREATE TABLE transfers.stopped_mailbox (
  address text PRIMARY KEY,
  problem text NOT NULL CHECK (problem IN ('RETURNED', 'COMPLAINT'))
);
ALTER TABLE transfers.stopped_mailbox ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY not_while_helping ON transfers.stopped_mailbox USING (core.helped_practice() IS NULL);
GRANT SELECT ON transfers.stopped_mailbox TO filesacross_app;
CREATE FUNCTION transfers.remember_stopped_mailbox() RETURNS trigger
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    -- Spam is the worse of the two, and also the first in the alphabet.
    INSERT INTO transfers.stopped_mailbox AS s (address, problem) VALUES (OLD.address, OLD.problem)
      ON CONFLICT (address) DO UPDATE SET problem = least(s.problem, excluded.problem);
    RETURN NULL;
  END $$;
CREATE TRIGGER remember_stopped_mailbox AFTER UPDATE ON transfers.directory_address
  FOR EACH ROW WHEN (NEW.address <> OLD.address AND OLD.problem IS NOT NULL)
  EXECUTE FUNCTION transfers.remember_stopped_mailbox();
-- For a report about an address that the entry has no more. As below, it demands the report about an email of
-- this practice, and here also that no newer email went out, because the Request keeps only the last address.
CREATE FUNCTION transfers.remember_late_report(wanted_address text, wanted_problem text) RETURNS void
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT EXISTS (
        SELECT FROM transfers.request r JOIN core.email e ON e.about_id = r.id
        WHERE r.practice_id = core.current_practice() AND r.sent_to = wanted_address AND e.template = 'REQUEST'
          AND CASE wanted_problem WHEN 'COMPLAINT' THEN e.report = 'COMPLAINT'
                WHEN 'RETURNED' THEN e.report IN ('RETURNED', 'NO_MAILBOX') END
          AND NOT EXISTS (SELECT FROM core.email n
            WHERE n.about_id = e.about_id AND n.template = e.template AND n.id > e.id)) THEN
      RAISE EXCEPTION 'A mailbox is stopped only for a report about an email of this practice'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'stopped_mailbox_report';
    END IF;
    INSERT INTO transfers.stopped_mailbox AS s (address, problem) VALUES (wanted_address, wanted_problem)
      ON CONFLICT (address) DO UPDATE SET problem = least(s.problem, excluded.problem);
  END $$;
GRANT EXECUTE ON FUNCTION transfers.remember_late_report TO filesacross_app;

-- An address changes only with its proof: an approved proposal of the practice of this transaction, which
-- replaces exactly this confirmation, or the reversal of the last one that still counts. The marks make each
-- proof good for one change. A mailbox that was stopped comes back as that. Everything else is as before.
GRANT UPDATE (address) ON transfers.directory_address TO filesacross_app;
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
                AND NEW.problem IS NOT DISTINCT FROM
                  (SELECT s.problem FROM transfers.stopped_mailbox s WHERE s.address = NEW.address) END) THEN
        RAISE EXCEPTION 'An address is replaced only by an approved change of this practice, or its reversal'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_address_change';
      END IF;
      RETURN NEW;
    END IF;
    IF NEW.problem IS NULL OR OLD.problem = 'COMPLAINT' AND NEW.problem <> 'COMPLAINT' OR NOT EXISTS (
        SELECT FROM transfers.request r JOIN core.email e ON e.about_id = r.id
        WHERE r.entry_id = NEW.entry_id AND r.sent_to = NEW.address AND e.template = 'REQUEST'
          AND CASE NEW.problem WHEN 'COMPLAINT' THEN e.report = 'COMPLAINT'
                ELSE e.report IN ('RETURNED', 'NO_MAILBOX') END) THEN
      RAISE EXCEPTION 'An address loses its mark only for a report about an email of this practice'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_address_report';
    END IF;
    RETURN NEW;
  END $$;

-- What crosses practices, each with the smallest answer: see V4. Whose proposal it is, no answer says but
-- the one for the Super Admin.
GRANT SELECT (id, practice_id, entry_id, old_mark, new_mark, proposed_at, remind_at, reminded_at, decide_by,
  state, ended_at, reversed_at, restored_mark, old_address) ON transfers.address_change TO filesacross_lookup;
CREATE POLICY lookup ON transfers.address_change FOR SELECT TO filesacross_lookup USING (true);
GRANT SELECT ON transfers.past_hold TO filesacross_lookup;
GRANT SELECT (entry_id, sent_mark, sent_to, address_noted) ON transfers.request TO filesacross_lookup;
GRANT SELECT (mark) ON transfers.directory_address TO filesacross_lookup;

-- The entries whose address somebody wants to replace, at a moment. There are never many.
CREATE FUNCTION transfers.entries_on_hold(at_moment timestamptz) RETURNS TABLE (found_entry_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT entry_id FROM transfers.address_change
        WHERE state = 'PENDING' AND decide_by > at_moment AND core.helped_practice() IS NULL $$;

-- How long the address with this mark was held up until a moment. Moments only. It is in core, because the
-- end of an Upload Link and what counts for its lock are worked out there.
CREATE FUNCTION core.held_spans(wanted_mark uuid, at_moment timestamptz)
  RETURNS TABLE (found_began timestamptz, found_ended timestamptz)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT proposed_at, least(ended_at, decide_by, at_moment) FROM transfers.address_change
          WHERE old_mark = wanted_mark
        UNION ALL SELECT began, least(ended, at_moment) FROM transfers.past_hold WHERE mark = wanted_mark $$;

-- Whether another practice still waits for something from this address, also with an earlier confirmation of
-- it. After a change and its reversal, those links are dead, but the practices still wait.
CREATE FUNCTION transfers.other_practice_waits_for(wanted_entry_id uuid, wanted_mark uuid, wanted_address text)
  RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (SELECT FROM transfers.request
          WHERE entry_id = wanted_entry_id AND (sent_mark = wanted_mark OR sent_to = wanted_address)
            AND status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED')
            AND practice_id <> core.current_practice()) $$;

-- Whether a change of this entry was ever reversed, in whatever practice. Then a second person of a practice
-- was wrong about it once.
CREATE FUNCTION transfers.has_reversed_change(wanted_entry_id uuid) RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT EXISTS (SELECT FROM transfers.address_change
          WHERE entry_id = wanted_entry_id AND reversed_at IS NOT NULL) $$;

-- Whether an address that got one mark is there again, or still, with the other one: every change since then
-- was reversed. Other practices can have made them.
CREATE FUNCTION transfers.is_mark_since(earlier_mark uuid, later_mark uuid) RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ WITH RECURSIVE since (mark) AS (
            SELECT earlier_mark
          UNION SELECT c.restored_mark FROM since s JOIN transfers.address_change c ON c.old_mark = s.mark
            WHERE c.restored_mark IS NOT NULL)
        SELECT EXISTS (SELECT FROM since WHERE mark = later_mark) $$;

-- The practice of the proposal that waits for an entry. Only for the trigger below, because it says whose it
-- is.
CREATE FUNCTION transfers.practice_of_pending_change(wanted_entry_id uuid) RETURNS uuid
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT practice_id FROM transfers.address_change
        WHERE entry_id = wanted_entry_id AND state = 'PENDING' $$;

-- Whether two accounts belong to one person. Somebody who left can come back with another ID, or be the
-- Super Admin now, whom no practice sees.
CREATE FUNCTION transfers.is_same_person(one_id uuid, other_id uuid) RETURNS boolean
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT one_id = other_id OR EXISTS (SELECT FROM core.person a JOIN core.person b ON b.email = a.email
          WHERE a.id = one_id AND b.id = other_id) $$;

-- What a job must remind of or end, in the order of their IDs, after one of them. Or only what is due for one
-- entry.
CREATE FUNCTION transfers.find_due_changes(at_moment timestamptz, after_id uuid, wanted_entry_id uuid)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM transfers.address_change
        WHERE state = 'PENDING' AND (decide_by <= at_moment OR remind_at <= at_moment AND reminded_at IS NULL)
          AND (after_id IS NULL OR id > after_id)
          AND (wanted_entry_id IS NULL OR entry_id = wanted_entry_id)
        ORDER BY id LIMIT 100 $$;

-- The Requests whose History doesn't say yet what became of their address, in the order of their IDs, after
-- one of them. It starts from the entries with a change, because all others have none.
CREATE FUNCTION transfers.find_requests_to_tidy(at_moment timestamptz, after_id uuid)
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
          AND CASE WHEN r.sent_mark IS DISTINCT FROM a.mark THEN r.address_noted IS DISTINCT FROM 'REPLACED'
            ELSE (r.address_noted IS NOT NULL) <> c.is_held END
          AND (after_id IS NULL OR r.id > after_id)
        ORDER BY r.id LIMIT 200 $$;

-- For the Super Admin: the proposals of every practice, either those that wait, the oldest first, or all
-- others, the newest first, as list_directory_calls. With how many Requests went to the address that is
-- replaced or, once it is, to the new one, and of how many practices. That says who must hear of a wrong
-- approval, and names nobody.
CREATE FUNCTION transfers.list_address_changes(waiting boolean, before_id uuid, most integer)
  RETURNS TABLE (found_id uuid, found_practice_id uuid, found_requests bigint, found_practices bigint)
  LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT core.is_platform() THEN
      RETURN;
    END IF;
    RETURN QUERY
      SELECT c.id, c.practice_id, n.requests, n.practices
      FROM (SELECT h.id, h.practice_id, h.entry_id, h.proposed_at, h.state, h.old_mark, h.new_mark,
            h.old_address
          FROM transfers.address_change h
          WHERE (h.state = 'PENDING') = waiting AND (before_id IS NULL OR CASE WHEN waiting
              THEN (h.proposed_at, h.id) >
                (SELECT b.proposed_at, b.id FROM transfers.address_change b WHERE b.id = before_id)
              ELSE (h.proposed_at, h.id) <
                (SELECT b.proposed_at, b.id FROM transfers.address_change b WHERE b.id = before_id) END)
          ORDER BY CASE WHEN waiting THEN h.proposed_at END, CASE WHEN waiting THEN h.id END,
            h.proposed_at DESC, h.id DESC LIMIT most) c
        CROSS JOIN LATERAL (SELECT count(*) AS requests, count(DISTINCT r.practice_id) AS practices
          FROM transfers.request r WHERE r.entry_id = c.entry_id
            AND CASE WHEN c.state = 'APPROVED' THEN r.sent_mark = c.new_mark
              ELSE (r.sent_mark = c.old_mark OR r.sent_to = c.old_address)
                AND r.status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'BEING_CHECKED') END) n
      ORDER BY CASE WHEN waiting THEN c.proposed_at END, CASE WHEN waiting THEN c.id END,
        c.proposed_at DESC, c.id DESC;
  END $$;
GRANT EXECUTE ON FUNCTION transfers.entries_on_hold, core.held_spans, transfers.other_practice_waits_for,
  transfers.has_reversed_change, transfers.is_mark_since, transfers.is_same_person,
  transfers.find_due_changes, transfers.find_requests_to_tidy, transfers.list_address_changes TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.entries_on_hold OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.other_practice_waits_for OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.has_reversed_change OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.is_mark_since OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.practice_of_pending_change OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.is_same_person OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.find_due_changes OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.find_requests_to_tidy OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.list_address_changes OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.held_spans OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
-- Only its owner can say who may call it, and that is no longer the role of the migrations.
SET ROLE filesacross_lookup;
GRANT EXECUTE ON FUNCTION transfers.practice_of_pending_change TO filesacross_migrator;
RESET ROLE;

-- A proposal begins undecided and for the address of now, and never changes once it has ended, but for the
-- mark of the new address and its reversal, once each. Nobody approves what they proposed, also not with
-- another account, and the Super Admin must approve too when another practice waits for something from the
-- old address, or when a change of this entry was wrong before. The program says all of that first. This
-- stops a mistake in it.
CREATE FUNCTION transfers.check_address_change() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'INSERT' THEN
      IF NEW.state <> 'PENDING' OR num_nonnulls(NEW.second_at, NEW.reminded_at) > 0 OR NOT EXISTS (
          SELECT FROM transfers.directory_address a WHERE (a.entry_id, a.address, a.mark)
            = (NEW.entry_id, NEW.old_address, NEW.old_mark)) THEN
        RAISE EXCEPTION 'A proposal begins undecided, for the address of now'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'address_change_begins';
      END IF;
      RETURN NULL;
    END IF;
    IF OLD.second_at IS NOT NULL AND (NEW.second_by, NEW.second_by_platform, NEW.second_at)
          IS DISTINCT FROM (OLD.second_by, OLD.second_by_platform, OLD.second_at)
        OR OLD.state <> 'PENDING' AND (
          (NEW.state, NEW.ended_at, NEW.second_at, NEW.platform_by, NEW.platform_at, NEW.reminded_at)
            IS DISTINCT FROM (OLD.state, OLD.ended_at, OLD.second_at, OLD.platform_by, OLD.platform_at,
              OLD.reminded_at)
          OR OLD.new_mark IS NOT NULL AND NEW.new_mark IS DISTINCT FROM OLD.new_mark
          OR OLD.restored_mark IS NOT NULL AND NEW.restored_mark IS DISTINCT FROM OLD.restored_mark
          OR OLD.reversed_at IS NOT NULL AND (NEW.reversed_by, NEW.reversed_at)
            IS DISTINCT FROM (OLD.reversed_by, OLD.reversed_at)) THEN
      RAISE EXCEPTION 'What became of a proposal cannot change'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'address_change_ended_stays';
    END IF;
    IF OLD.state = 'PENDING' AND NEW.state IN ('PENDING', 'APPROVED') AND (
        NEW.second_at IS NOT NULL
          AND transfers.is_same_person(NEW.proposed_by, coalesce(NEW.second_by, NEW.second_by_platform))
        OR NEW.platform_by IS NOT NULL AND transfers.is_same_person(NEW.proposed_by, NEW.platform_by)) THEN
      RAISE EXCEPTION 'Nobody approves what they proposed'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'address_change_not_proposer';
    END IF;
    IF OLD.state = 'PENDING' AND NEW.state = 'APPROVED'
        AND num_nonnulls(NEW.second_by_platform, NEW.platform_by) = 0
        AND (transfers.has_reversed_change(NEW.entry_id)
          OR transfers.other_practice_waits_for(NEW.entry_id, NEW.old_mark, NEW.old_address)) THEN
      RAISE EXCEPTION 'The Super Admin must approve this too'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'address_change_needs_platform';
    END IF;
    RETURN NEW;
  END $$;
-- Afterwards, so that a row of another practice is refused as such.
CREATE TRIGGER check_new_address_change AFTER INSERT ON transfers.address_change
  FOR EACH ROW EXECUTE FUNCTION transfers.check_address_change();
CREATE TRIGGER check_address_change BEFORE UPDATE ON transfers.address_change
  FOR EACH ROW EXECUTE FUNCTION transfers.check_address_change();

-- Nobody can keep a wrong address by proposing another one. So whoever reverses a change rejects what waits
-- for this entry with it, in whichever practice, and the History of that one says so. The entry is held, so
-- nobody decides about it at the same moment. One whose time is over ended by itself.
CREATE FUNCTION transfers.reject_what_waits() RETURNS trigger
  LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    scope text := coalesce(current_setting('filesacross.practice', true), '');
    found_practice_id uuid := transfers.practice_of_pending_change(NEW.entry_id);
  BEGIN
    IF found_practice_id IS NULL THEN
      RETURN NULL;
    END IF;
    PERFORM set_config('filesacross.practice', found_practice_id::text, true);
    WITH ended AS (
      UPDATE transfers.address_change c
      SET state = CASE WHEN is_over THEN 'TIMED_OUT' ELSE 'REJECTED' END,
        ended_at = CASE WHEN is_over THEN c.decide_by ELSE NEW.reversed_at END,
        second_by_platform = CASE WHEN NOT is_over AND c.second_at IS NULL THEN NEW.reversed_by END,
        second_at = CASE WHEN NOT is_over AND c.second_at IS NULL THEN NEW.reversed_at ELSE c.second_at END,
        platform_by = CASE WHEN NOT is_over AND c.second_at IS NOT NULL THEN NEW.reversed_by END,
        platform_at = CASE WHEN NOT is_over AND c.second_at IS NOT NULL THEN NEW.reversed_at END
      FROM (SELECT p.id, p.decide_by <= NEW.reversed_at AS is_over FROM transfers.address_change p
        WHERE p.entry_id = NEW.entry_id AND p.state = 'PENDING') pending
      WHERE c.id = pending.id RETURNING is_over)
    INSERT INTO core.history (id, type, happened_at, actor_kind, actor_id, subject_id, details)
      SELECT uuidv7(),
        'SHARED_ENTRY_CHANGE_' || CASE WHEN is_over THEN 'TIMED_OUT' ELSE 'REJECTED' END,
        NEW.reversed_at, CASE WHEN is_over THEN 'JOB' ELSE 'PERSON' END,
        CASE WHEN NOT is_over THEN NEW.reversed_by END, NEW.entry_id, '{}' FROM ended;
    PERFORM set_config('filesacross.practice', scope, true);
    RETURN NULL;
  END $$;
CREATE TRIGGER reject_what_waits AFTER UPDATE ON transfers.address_change
  FOR EACH ROW WHEN (OLD.reversed_at IS NULL AND NEW.reversed_at IS NOT NULL)
  EXECUTE FUNCTION transfers.reject_what_waits();

-- When a deadline really ends, as V28 says, and now also later by the time that its basis was held up. A
-- moment in a suspension and in a hold counts once. Without a basis, only suspensions count.
CREATE FUNCTION core.end_with_stops(starts_at timestamptz, ends_at timestamptz, at_moment timestamptz,
    basis uuid)
  RETURNS timestamptz
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$
    -- In seconds, because a day isn't always 24 hours.
    SELECT ends_at + interval '1 second' * coalesce(
      sum(seconds) FILTER (WHERE began < ends_at + interval '1 second' * seconds_before), 0)
    FROM (
      SELECT began, seconds, coalesce(sum(seconds) OVER (
          ORDER BY began ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS seconds_before
      FROM (
        SELECT lower(span) AS began, extract(epoch FROM upper(span) - lower(span)) AS seconds
        FROM unnest((
          SELECT range_agg(tstzrange(greatest(s.started, starts_at), s.ended))
          FROM (
            SELECT started_at AS started, least(ended_at, at_moment) AS ended FROM core.practice_stop
              WHERE practice_id = core.current_practice() AND kind = 'SUSPENDED'
            UNION ALL SELECT found_began, found_ended FROM core.held_spans(basis, at_moment)) s
          WHERE s.ended > greatest(s.started, starts_at))) AS span) each_one) in_order
  $$;
CREATE OR REPLACE FUNCTION core.end_with_stops(starts_at timestamptz, ends_at timestamptz,
    at_moment timestamptz)
  RETURNS timestamptz
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$ SELECT core.end_with_stops(starts_at, ends_at, at_moment, NULL) $$;
GRANT EXECUTE ON FUNCTION core.end_with_stops(timestamptz, timestamptz, timestamptz, uuid) TO filesacross_app;

-- The reminders that a proposal waits, for the Reply Inbox and for the Super Admin, whose addresses are
-- looked up when they are sent, and the email that tells an address that it was replaced. That one comes
-- from us and not from a practice. All of them are about the proposal. The lists repeat those of V30, and
-- that of the reader the one of V29, and add these.
ALTER TABLE core.email
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED'))
      = (about_id IS NOT NULL)),
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
        'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN')
      OR num_nonnulls(recipient, closed_link) = 0),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED') THEN 3
      ELSE 4 END),
  ADD CONSTRAINT email_replaced_no_link_check CHECK (template <> 'ADDRESS_REPLACED' OR closed_link IS NULL);

-- A backup from before a change knows only the address from before. Whoever restores it must stop that
-- address until somebody phones again. The mark is that of the confirmation which ended.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED')),
  DROP CONSTRAINT outside_entry_mark_check,
  ADD CONSTRAINT outside_entry_mark_check CHECK (
    (kind IN ('ADDRESS_STOPPED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED')) = (mark IS NOT NULL));
