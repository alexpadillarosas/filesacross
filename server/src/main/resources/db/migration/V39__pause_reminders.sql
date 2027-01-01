-- Staff pause the reminders of a Request until a day, and an Old Practice chooses a day for one (FR-20). It
-- repeats a function of V36. The release before works with this too. But it would count a reminder that an Old
-- Practice asked for as a usual one, and send others during a pause. So nobody goes back to it once somebody
-- paused or chose a day.

-- All of these are days at the Old Practice. Whether a pause lasts, and whether a chosen day is still to do, is
-- worked out from them each time. The clean-up empties those that are over. No rule ties them to a status, because the release before changes that without
-- knowing them.
ALTER TABLE transfers.request
  -- The first day on which reminders go on.
  ADD COLUMN paused_until date,
  -- In the words of Staff, for their practice only. It is in no History, email, log, list or search.
  ADD COLUMN pause_reason text
    CHECK (length(pause_reason) BETWEEN 1 AND 200 AND pause_reason = btrim(pause_reason)),
  -- The Old Practice wants one reminder then.
  ADD COLUMN remind_on date,
  ADD CONSTRAINT request_reason_only_of_pause_check CHECK (pause_reason IS NULL OR paused_until IS NOT NULL);
GRANT UPDATE (paused_until, pause_reason, remind_on) ON transfers.request TO filesacross_app;

ALTER TABLE transfers.request_reminder
  -- The day that the Old Practice chose, when this one was made for it. Such a one isn't one of those that the
  -- practice wants, so it has no number.
  ADD COLUMN asked_on date,
  ALTER COLUMN number DROP NOT NULL,
  ADD CONSTRAINT request_reminder_number_or_day CHECK ((number IS NULL) = (asked_on IS NOT NULL));

-- The end of an Upload Link can move now, and only so: later, counted in the same change, while nothing ended
-- it, and never beyond 180 days after it was made. The count alone never changes. The hour is for the clocks. Holds aren't in this end, so they
-- come on top. Whether its time is over, only the program knows, which has its own clock. Everything else is as
-- V25 made it.
ALTER TABLE core.access_grant
  ADD COLUMN times_extended integer NOT NULL DEFAULT 0 CHECK (times_extended >= 0);
GRANT UPDATE (times_extended) ON core.access_grant TO filesacross_app;
DROP TRIGGER refuse_later_end ON core.access_grant;
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at, times_extended ON core.access_grant
  FOR EACH ROW WHEN (CASE WHEN 'UPLOAD' IN (OLD.purpose, NEW.purpose)
    THEN (NEW.expires_at <> OLD.expires_at OR NEW.times_extended <> OLD.times_extended)
      AND (NEW.expires_at > OLD.expires_at AND NEW.times_extended = OLD.times_extended + 1
        AND OLD.ended_at IS NULL AND NEW.ended_at IS NULL
        AND NEW.expires_at <= OLD.made_at + interval '4321 hours') IS NOT TRUE
    ELSE NEW.expires_at > OLD.expires_at OR NEW.times_extended <> OLD.times_extended END)
  EXECUTE FUNCTION core.refuse_later_end();

-- What crosses practices: see V4. Never the reason.
GRANT SELECT (paused_until, remind_on) ON transfers.request TO filesacross_lookup;
GRANT SELECT (asked_on) ON transfers.request_reminder TO filesacross_lookup;

-- As in V36. One that an Old Practice asked for is due by its day alone, also during a pause and after the usual
-- ones have run out, and comes first, so that others never push it to the next day. The usual ones wait for the end of a pause and for such a day.
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
SET LOCAL ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION transfers.find_requests_to_remind(morning_states text[], their_days date[],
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
          CROSS JOIN LATERAL (SELECT r.status = 'OPENED' AND r.remind_on IS NOT NULL
            AND NOT EXISTS (SELECT FROM transfers.request_reminder m WHERE m.request_id = r.id
              AND m.asked_on = r.remind_on AND m.never_left_at IS NULL) AS is_to_do) asked
        WHERE r.status IN ('SENT', 'OPENED') AND r.sending_next IS NULL
          AND (asked.is_to_do OR r.reminders_ran_out_at IS NULL OR r.reminders_ran_out_at < last.sent_at)
          AND mod(hashtextextended(a.address, 0) & 9223372036854775807, spread_over) <= w.gone
          AND CASE WHEN asked.is_to_do THEN r.remind_on <= w.today
            ELSE counted.at < counted_before AND (r.paused_until IS NULL OR r.paused_until <= w.today) END
          AND NOT EXISTS (SELECT FROM transfers.request_reminder m
            WHERE m.request_id = r.id AND m.made_on = w.today)
          AND NOT EXISTS (SELECT FROM unnest(seen) AS s (id) WHERE s.id = r.id)
        ORDER BY asked.is_to_do DESC, coalesce(r.sent_urgent, r.is_urgent) DESC, counted.at, r.id LIMIT most $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
