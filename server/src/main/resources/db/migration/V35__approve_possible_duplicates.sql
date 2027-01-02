-- The Super Admin decides about an entry of the Directory that looks like an earlier one: it is another Old
-- Practice, the same one, or none that we accept. V34 belongs to a story that was built at the same time. The
-- release before never sends to an entry that was merged or rejected, because it still says "needs_approval".
-- But for a Request that was moved and then sent, it shows the Old Practice no copy of the form, because it
-- looks for the entry of now. So nobody goes back to it after the first "Same clinic".

-- Nothing was ever sent to an entry that waits, because everything refuses it. The rules below rely on that,
-- so this stops where it isn't so. The owner sees these rows only without FORCE.
ALTER TABLE transfers.request NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request_sending NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.directory_address NO FORCE ROW LEVEL SECURITY;
DO $$ BEGIN
  IF EXISTS (SELECT FROM transfers.directory_entry d WHERE d.needs_approval AND (
      EXISTS (SELECT FROM transfers.request r WHERE r.entry_id = d.id
        AND num_nonnulls(r.sent_to, r.sending_at) > 0)
      OR EXISTS (SELECT FROM transfers.request_sending s WHERE s.entry_id = d.id)
      OR EXISTS (SELECT FROM transfers.directory_address a WHERE a.entry_id = d.id))) THEN
    RAISE EXCEPTION 'An entry that waits for a decision has an address, or something was sent to it'
      USING HINT = 'Find out how that happened before you update.';
  END IF;
END $$;
ALTER TABLE transfers.directory_address FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request_sending FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.request FORCE ROW LEVEL SECURITY;

-- An entry waits while it is marked and neither of these says what was decided. Every practice sees this row,
-- so nothing here says when, or whose entry it was.
ALTER TABLE transfers.directory_entry
  -- The entry that stays, when both are the same Old Practice. Always a normal one, so it is one step long.
  ADD COLUMN same_as uuid REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  ADD COLUMN is_rejected boolean NOT NULL DEFAULT false,
  ADD CONSTRAINT directory_entry_decision_check
    CHECK (needs_approval OR same_as IS NULL AND NOT is_rejected),
  ADD CONSTRAINT directory_entry_one_decision_check CHECK (same_as IS NULL OR NOT is_rejected),
  ADD CONSTRAINT directory_entry_not_itself_check CHECK (same_as <> id);
CREATE INDEX directory_entry_same_as ON transfers.directory_entry (same_as) WHERE same_as IS NOT NULL;

-- The Request keeps under which entry the Signed Form names its Old Practice, when that entry was merged
-- afterwards. Empty when the form names the entry of now, or when nobody has signed.
ALTER TABLE transfers.request
  ADD COLUMN named_as uuid REFERENCES transfers.directory_entry ON DELETE RESTRICT;
CREATE INDEX ON transfers.request (named_as);

-- What crosses practices: see V4.
GRANT SELECT (pack_id) ON transfers.request TO filesacross_lookup;
GRANT SELECT (id, needs_approval, same_as, is_rejected) ON transfers.directory_entry TO filesacross_lookup;
GRANT SELECT (practice_id, added_at) ON transfers.directory_addition TO filesacross_lookup;
GRANT SELECT (id, signed_at) ON transfers.signing_pack TO filesacross_lookup;
CREATE POLICY lookup ON transfers.signing_pack FOR SELECT TO filesacross_lookup USING (true);
GRANT SELECT (pack_id, entry_id) ON transfers.signed_recipient TO filesacross_lookup;
CREATE POLICY lookup ON transfers.signed_recipient FOR SELECT TO filesacross_lookup USING (true);

-- Whether anything was ever sent to an entry, or is about to be. Never by whom. Only for the Super Admin, and
-- never a "false" for anybody else, because that would say that it can be merged.
CREATE FUNCTION transfers.was_sent_to(wanted_entry_id uuid) RETURNS boolean
  LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT core.is_platform() THEN
      RAISE EXCEPTION 'Only the Super Admin learns whether something was sent to an entry'
        USING ERRCODE = 'insufficient_privilege';
    END IF;
    RETURN EXISTS (SELECT FROM transfers.request_sending WHERE entry_id = wanted_entry_id)
        OR EXISTS (SELECT FROM transfers.request WHERE entry_id = wanted_entry_id
          AND (sending_next IS NOT NULL OR status IN ('SENT', 'OPENED', 'CANNOT_UPLOAD', 'REFUSED',
            'BEING_CHECKED', 'RECEIVED', 'NOT_COLLECTED', 'COMPLETE')));
  END $$;

-- The practices that have Requests for an entry that was merged. Without those that must stay where they are
-- for now, or each run would find them again: another open Request of the same form is for the entry that
-- stays, or the form was signed and Staff haven't accepted that it names this one. What was sent never moves:
-- it has a mark, and what is about to be sent has a next try. V33 took the address itself away from here.
CREATE FUNCTION transfers.find_practices_to_move(after_practice_id uuid) RETURNS TABLE (found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT DISTINCT r.practice_id
        FROM transfers.directory_entry d JOIN transfers.request r ON r.entry_id = d.id
          JOIN transfers.signing_pack p ON p.id = r.pack_id
        WHERE d.same_as IS NOT NULL AND r.status IN ('WAITING_FOR_SIGNATURE', 'READY_TO_SEND', 'CLOSED')
          AND num_nonnulls(r.sent_mark, r.sending_next) = 0
          AND (r.status = 'CLOSED' OR NOT EXISTS (SELECT FROM transfers.request o
            WHERE (o.pack_id, o.entry_id) = (r.pack_id, d.same_as) AND o.status <> 'CLOSED'))
          AND (p.signed_at IS NULL OR EXISTS (SELECT FROM transfers.signed_recipient n
            WHERE (n.pack_id, n.entry_id) = (r.pack_id, r.entry_id)))
          AND (after_practice_id IS NULL OR r.practice_id > after_practice_id)
        ORDER BY 1 LIMIT 100 $$;

-- The entries that wait for the Super Admin, the oldest first, and the practice that added each.
CREATE FUNCTION transfers.list_waiting_entries(only_id uuid, after_id uuid, most integer)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT core.is_platform() THEN
      RETURN;
    END IF;
    RETURN QUERY
      SELECT a.entry_id, a.practice_id
      FROM transfers.directory_addition a JOIN transfers.directory_entry d ON d.id = a.entry_id
      WHERE d.needs_approval AND d.same_as IS NULL AND NOT d.is_rejected
        AND (only_id IS NULL OR a.entry_id = only_id)
        AND (after_id IS NULL OR (a.added_at, a.entry_id) >
          (SELECT b.added_at, b.entry_id FROM transfers.directory_addition b WHERE b.entry_id = after_id))
      ORDER BY a.added_at, a.entry_id LIMIT most;
  END $$;

-- Who stands behind entries: the practice that added each, and the one that confirmed the address of now, with
-- the call or the change that did. So the Super Admin sees when one practice did both. Nobody else ever learns
-- any of this. The last one with this address counts. A change that was reversed doesn't, because then the
-- address is the one before it.
CREATE FUNCTION transfers.who_is_behind(wanted_ids uuid[])
  RETURNS TABLE (found_id uuid, found_added_by uuid, found_confirmed_by uuid, found_proof_id uuid)
  LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT core.is_platform() THEN
      RETURN;
    END IF;
    RETURN QUERY
      SELECT d.id, a.practice_id, p.practice_id, p.id
      FROM transfers.directory_entry d
        LEFT JOIN transfers.directory_addition a ON a.entry_id = d.id
        LEFT JOIN transfers.directory_address m ON m.entry_id = d.id
        LEFT JOIN LATERAL (
          SELECT c.practice_id, c.id, c.ended_at FROM transfers.directory_call c
            WHERE (c.entry_id, c.address) = (d.id, m.address) AND c.state = 'CONFIRMED'
          UNION ALL SELECT h.practice_id, h.id, h.ended_at FROM transfers.address_change h
            WHERE h.entry_id = d.id AND h.state = 'APPROVED' AND h.reversed_at IS NULL
              AND transfers.is_mark_since(h.new_mark, m.mark)
          ORDER BY 3 DESC, 2 DESC LIMIT 1) p ON true
      WHERE d.id = ANY (wanted_ids);
  END $$;

GRANT EXECUTE ON FUNCTION transfers.was_sent_to, transfers.find_practices_to_move,
  transfers.list_waiting_entries, transfers.who_is_behind TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.was_sent_to OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.find_practices_to_move OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.list_waiting_entries OWNER TO filesacross_lookup;
ALTER FUNCTION transfers.who_is_behind OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;

-- One decision for each entry, and only while it waits. The rule for the entry that stays keeps every way one
-- step long, and never in a circle: only one that waits can be merged, and only into one that never waits
-- again. Two that were both used are never merged, because that would move what was sent.
CREATE FUNCTION transfers.check_entry_decision() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'INSERT' THEN
      IF NEW.same_as IS NOT NULL OR NEW.is_rejected THEN
        RAISE EXCEPTION 'A new entry has no decision yet'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_entry_new';
      END IF;
      RETURN NEW;
    END IF;
    IF NOT OLD.needs_approval OR OLD.same_as IS NOT NULL OR OLD.is_rejected
      OR (NOT NEW.needs_approval)::int + (NEW.same_as IS NOT NULL)::int + NEW.is_rejected::int <> 1
      OR (NEW.id, NEW.name, NEW.suburb, NEW.state, NEW.phone, NEW.listing)
        IS DISTINCT FROM (OLD.id, OLD.name, OLD.suburb, OLD.state, OLD.phone, OLD.listing) THEN
      RAISE EXCEPTION 'An entry changes only by one decision, while it waits'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_entry_decided_once';
    END IF;
    IF NEW.same_as IS NOT NULL AND NOT EXISTS (SELECT FROM transfers.directory_entry
        WHERE id = NEW.same_as AND NOT needs_approval) THEN
      RAISE EXCEPTION 'The entry that stays must not wait itself'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_entry_same_as_normal';
    END IF;
    IF NEW.same_as IS NOT NULL AND (transfers.was_sent_to(OLD.id)
        OR EXISTS (SELECT FROM transfers.directory_address WHERE entry_id = OLD.id)) THEN
      RAISE EXCEPTION 'Two entries that were both used are not merged'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'directory_entry_in_use';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_entry_decision BEFORE INSERT OR UPDATE ON transfers.directory_entry
  FOR EACH ROW EXECUTE FUNCTION transfers.check_entry_decision();

-- Only the Super Admin decides, as himself. RESTRICTIVE, because V26 has a policy that allows the rest. The
-- one for reading stays as it is, or the search would lose its index.
CREATE POLICY only_platform_decides ON transfers.directory_entry AS RESTRICTIVE FOR UPDATE
  USING (core.is_platform()) WITH CHECK (core.is_platform());
GRANT UPDATE (needs_approval, same_as, is_rejected) ON transfers.directory_entry TO filesacross_app;

-- A Request goes to another entry only because the Super Admin said that both are the same Old Practice, and
-- only before it is sent. When its form was signed, it must name the old entry, and the Request says so from
-- then on. Whoever writes it, nothing else can point it at somebody whom the form doesn't name.
CREATE FUNCTION transfers.check_moved_request() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF TG_OP = 'INSERT' THEN
      IF NEW.named_as IS NOT NULL THEN
        RAISE EXCEPTION 'A new Request was never moved'
          USING ERRCODE = 'check_violation', CONSTRAINT = 'request_moved_by_decision';
      END IF;
      RETURN NEW;
    END IF;
    IF (NEW.entry_id, NEW.named_as) IS NOT DISTINCT FROM (OLD.entry_id, OLD.named_as) THEN
      RETURN NEW;
    END IF;
    IF OLD.named_as IS NOT NULL
      OR num_nonnulls(OLD.sent_to, NEW.sent_to, OLD.sending_at, NEW.sending_at) > 0
      OR NOT EXISTS (SELECT FROM transfers.directory_entry
        WHERE id = OLD.entry_id AND same_as = NEW.entry_id)
      OR NEW.named_as IS DISTINCT FROM (SELECT entry_id FROM transfers.signed_recipient
        WHERE (pack_id, entry_id) = (OLD.pack_id, OLD.entry_id))
      OR NEW.named_as IS NULL AND EXISTS (SELECT FROM transfers.signing_pack
        WHERE id = OLD.pack_id AND signed_at IS NOT NULL) THEN
      RAISE EXCEPTION 'Only a decision about its entry moves a Request, before it is sent'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'request_moved_by_decision';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_moved_request BEFORE INSERT OR UPDATE OF entry_id, named_as ON transfers.request
  FOR EACH ROW EXECUTE FUNCTION transfers.check_moved_request();
GRANT UPDATE (entry_id, named_as) ON transfers.request TO filesacross_app;

-- A Request can be moved before anybody signs it. Without its entry here, nothing of that Request could ever
-- be deleted. The rest is as V31 made it.
DROP POLICY disposal_only_unsigned ON core.history;
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'REQUEST_DEADLINE_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED',
      'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED',
      'PRIVATE_PERSON_NOT_BELIEVED', 'NOTE_DELETED', 'RECIPIENT_MERGED')
    AND transfers.may_be_forgotten(subject_id));
