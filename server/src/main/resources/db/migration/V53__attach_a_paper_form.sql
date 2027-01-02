-- A form that somebody signed on paper (FR-8, FR-9, AD-15): printed for one Old Practice, scanned, and confirmed by
-- Staff. Going back to the release before is possible until the first paper form was confirmed, and not after it: that
-- release sees a SigningPack that nobody signed with a Request that is ready to be sent, would name that one on the
-- next form on a screen, and lets somebody change what the paper says. It also fails on a scan that still waits. Files
-- can't be sent in production yet, so no paper form is confirmed there (D-94).

-- "signed_at" stays what it is: the signature on a screen, which is for every Request that waited for it. A form on
-- paper is for one Request alone. This is the first signature of either kind. From then on, nothing that somebody
-- signed can change.
ALTER TABLE transfers.signing_pack ADD COLUMN frozen_at timestamptz;
-- The trigger of V12 compares nothing that this changes. The owner sees these rows only without FORCE.
ALTER TABLE transfers.signing_pack NO FORCE ROW LEVEL SECURITY;
UPDATE transfers.signing_pack SET frozen_at = signed_at WHERE signed_at IS NOT NULL;
ALTER TABLE transfers.signing_pack FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.signing_pack
  ADD CONSTRAINT signing_pack_signed_is_frozen_check CHECK (signed_at IS NULL OR frozen_at IS NOT NULL);
GRANT UPDATE (frozen_at) ON transfers.signing_pack TO filesacross_app;

-- As in V12, and from the first signature of either kind on. The other Requests of a pack with a form on paper can
-- still be signed on a screen, so "signed_at" can follow later, once. Whoever writes it alone freezes the pack, too.
CREATE OR REPLACE FUNCTION transfers.keep_signed() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NEW.frozen_at IS NULL THEN
      NEW.frozen_at := NEW.signed_at;
    END IF;
    IF TG_OP = 'INSERT' THEN
      RETURN NEW;
    END IF;
    IF OLD.signed_at IS NOT NULL AND NEW.signed_at IS DISTINCT FROM OLD.signed_at
      OR OLD.frozen_at IS NOT NULL
        AND (NEW.frozen_at, NEW.patient_name, NEW.date_of_birth, NEW.previous_name, NEW.patient_email,
             NEW.patient_phone, NEW.someone_else_signs)
          IS DISTINCT FROM (OLD.frozen_at, OLD.patient_name, OLD.date_of_birth, OLD.previous_name,
             OLD.patient_email, OLD.patient_phone, OLD.someone_else_signs) THEN
      RAISE EXCEPTION 'What was signed cannot change'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'signing_pack_signed';
    END IF;
    RETURN NEW;
  END $$;
DROP TRIGGER keep_signed ON transfers.signing_pack;
CREATE TRIGGER keep_signed BEFORE INSERT OR UPDATE ON transfers.signing_pack
  FOR EACH ROW EXECUTE FUNCTION transfers.keep_signed();

-- What was printed for a Request. One row for each different content, and the last one counts: whoever prints the same
-- again gets the same version. It says nothing about the Patient, and goes with its Request.
CREATE TABLE transfers.paper_print (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  request_id uuid NOT NULL,
  -- The version that stands at the foot of each page, from 1 on.
  number integer NOT NULL CHECK (number > 0),
  -- The entry that the paper names. It stays the same when that is merged with another one afterwards.
  entry_id uuid NOT NULL REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  -- SHA-256 of everything that the paper says, but the lines that somebody fills in.
  fingerprint text NOT NULL CHECK (length(fingerprint) BETWEEN 1 AND 200),
  -- The version of its words.
  words integer NOT NULL CHECK (words > 0),
  first_printed_at timestamptz NOT NULL,
  printed_by uuid NOT NULL,
  UNIQUE (request_id, number),
  UNIQUE (id, request_id, practice_id),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE CASCADE,
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  FOREIGN KEY (printed_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.paper_print (practice_id);
CREATE INDEX ON transfers.paper_print (entry_id);
CREATE INDEX ON transfers.paper_print (printed_by);

-- The Signed Form of one Request, when it was signed on paper (G-25). Somebody of the practice typed what stands on
-- it, and nobody checked who signed. None ever changes. The story that deletes finished Requests (6.16) deletes it,
-- with its check and its file, before the Request.
CREATE TABLE transfers.paper_form (
  request_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  print_id uuid NOT NULL,
  file_id uuid NOT NULL UNIQUE,
  kind text NOT NULL CONSTRAINT paper_form_kind_check CHECK (kind IN ('PDF', 'PNG', 'JPG')),
  -- The day beside the signature.
  signed_on date NOT NULL,
  -- Who helped the Patient, who signed all the same.
  helper_name text CHECK (length(helper_name) BETWEEN 1 AND 200 AND helper_name = btrim(helper_name)),
  -- Who signed for the Patient. The rules are those of transfers.signer in V19.
  signer_name text CHECK (length(signer_name) BETWEEN 1 AND 200 AND signer_name = btrim(signer_name)),
  signer_email text CHECK (length(signer_email) <= 254 AND signer_email = lower(signer_email)
    AND signer_email ~ '^[^@\s]+@[^@\s]+$'),
  signer_phone text CHECK (signer_phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  authority text CONSTRAINT paper_form_authority_check
    CHECK (authority IN ('PARENT', 'GUARDIAN', 'ATTORNEY', 'OTHER')),
  authority_words text CHECK (length(authority_words) BETWEEN 1 AND 200 AND authority_words = btrim(authority_words)),
  confirmed_by uuid NOT NULL,
  confirmed_at timestamptz NOT NULL,
  CONSTRAINT paper_form_signer_check CHECK (CASE WHEN signer_name IS NULL
    THEN num_nonnulls(signer_email, signer_phone, authority, authority_words) = 0
    ELSE num_nonnulls(signer_email, signer_phone) > 0 AND authority IS NOT NULL AND helper_name IS NULL END),
  CONSTRAINT paper_form_other_check
    CHECK ((authority IS NOT DISTINCT FROM 'OTHER') = (authority_words IS NOT NULL)),
  UNIQUE (request_id, practice_id),
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.request (id, practice_id) ON DELETE RESTRICT,
  -- So it was printed for the same Request.
  FOREIGN KEY (print_id, request_id, practice_id) REFERENCES transfers.paper_print (id, request_id, practice_id)
    ON DELETE RESTRICT,
  FOREIGN KEY (file_id, practice_id) REFERENCES core.stored_file (id, practice_id) ON DELETE RESTRICT,
  FOREIGN KEY (confirmed_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.paper_form (practice_id);
CREATE INDEX ON transfers.paper_form (print_id);
CREATE INDEX ON transfers.paper_form (confirmed_by);

-- As transfers.signer_check of V19, for whoever signed this one paper.
CREATE TABLE transfers.paper_signer_check (
  request_id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  version integer NOT NULL DEFAULT 1 CHECK (version > 0),
  -- A description, and never the number of a document.
  seen text NOT NULL CHECK (length(seen) BETWEEN 1 AND 500 AND seen = btrim(seen)),
  checked_by uuid NOT NULL,
  checked_at timestamptz NOT NULL,
  FOREIGN KEY (request_id, practice_id) REFERENCES transfers.paper_form (request_id, practice_id) ON DELETE RESTRICT,
  FOREIGN KEY (checked_by, practice_key) REFERENCES core.person (id, practice_key)
);
CREATE INDEX ON transfers.paper_signer_check (practice_id);
CREATE INDEX ON transfers.paper_signer_check (checked_by);

-- Nobody who helps a practice sees any of the three, so no policy opens them for that.
ALTER TABLE transfers.paper_print ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.paper_print USING (practice_id = core.current_practice());
ALTER TABLE transfers.paper_form ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.paper_form USING (practice_id = core.current_practice());
ALTER TABLE transfers.paper_signer_check ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.paper_signer_check USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.paper_print, transfers.paper_form, transfers.paper_signer_check TO filesacross_app;
GRANT UPDATE (version, seen, checked_by, checked_at) ON transfers.paper_signer_check TO filesacross_app;

-- Only one form for each Request, whoever writes it: nobody signed for it on a screen, it still waits for a signature,
-- and its details can't change any more. The paper is the last version that was printed, names the Old Practice of now,
-- and says the same about who signs. Its file is kept, and was made for it. As in V23, this stops a mistake in the
-- program, and not somebody who can run SQL as the application.
CREATE FUNCTION transfers.check_paper_form() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT EXISTS (
        SELECT FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
          JOIN transfers.paper_print n ON n.request_id = r.id AND n.entry_id = r.entry_id
        WHERE r.id = NEW.request_id AND r.status = 'WAITING_FOR_SIGNATURE' AND n.id = NEW.print_id
          AND p.signed_at IS NULL AND p.frozen_at IS NOT NULL
          AND p.someone_else_signs = (NEW.signer_name IS NOT NULL)
          AND NOT EXISTS (SELECT FROM transfers.paper_print later
            WHERE later.request_id = n.request_id AND later.number > n.number))
      OR NOT EXISTS (SELECT FROM core.stored_file WHERE id = NEW.file_id AND purpose = 'PAPER_FORM'
        AND state = 'STORED' AND subject_id = NEW.request_id) THEN
      RAISE EXCEPTION 'Only a Request that waits for a signature gets a form on paper'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'paper_form_at_signature';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_paper_form AFTER INSERT ON transfers.paper_form
  FOR EACH ROW EXECUTE FUNCTION transfers.check_paper_form();

-- As in V23, and never for a Request that has a form on paper.
CREATE OR REPLACE FUNCTION transfers.check_signed_recipient() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT EXISTS (
        SELECT FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
        WHERE (r.pack_id, r.entry_id) = (NEW.pack_id, NEW.entry_id)
          AND r.status IN ('WAITING_FOR_SIGNATURE', 'NEW_FROM_WEBSITE') AND p.signed_at IS NOT NULL
          AND NOT EXISTS (SELECT FROM transfers.paper_form f WHERE f.request_id = r.id)) THEN
      RAISE EXCEPTION 'Only a signature names an Old Practice'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'signed_recipient_at_signature';
    END IF;
    RETURN NEW;
  END $$;

-- Nothing is ready to be sent, and nothing is sent, without a signature that names its Old Practice: one on a screen,
-- or a form on paper that somebody confirmed. A scan that waits is none.
CREATE FUNCTION transfers.check_signed_request() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT EXISTS (SELECT FROM transfers.signed_recipient n
          WHERE (n.pack_id, n.entry_id) = (NEW.pack_id, coalesce(NEW.named_as, NEW.entry_id)))
        AND NOT EXISTS (SELECT FROM transfers.paper_form WHERE request_id = NEW.id) THEN
      RAISE EXCEPTION 'Only a Request with a signature can be sent'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'request_signed_first';
    END IF;
    RETURN NEW;
  END $$;
CREATE TRIGGER check_signed_request AFTER INSERT OR UPDATE OF status ON transfers.request
  FOR EACH ROW WHEN (NEW.status IN ('READY_TO_SEND', 'SENT')) EXECUTE FUNCTION transfers.check_signed_request();

-- As in V35. A form on paper names the entry for which it was printed.
CREATE OR REPLACE FUNCTION transfers.check_moved_request() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ DECLARE
    named uuid;
  BEGIN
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
    SELECT coalesce(
        (SELECT n.entry_id FROM transfers.paper_form f JOIN transfers.paper_print n ON n.id = f.print_id
          WHERE f.request_id = OLD.id),
        (SELECT entry_id FROM transfers.signed_recipient WHERE (pack_id, entry_id) = (OLD.pack_id, OLD.entry_id)))
      INTO named;
    IF OLD.named_as IS NOT NULL
      OR num_nonnulls(OLD.sent_to, NEW.sent_to, OLD.sending_at, NEW.sending_at) > 0
      OR NOT EXISTS (SELECT FROM transfers.directory_entry
        WHERE id = OLD.entry_id AND same_as = NEW.entry_id)
      OR NEW.named_as IS DISTINCT FROM named
      OR NEW.named_as IS NULL AND EXISTS (SELECT FROM transfers.signing_pack
        WHERE id = OLD.pack_id AND signed_at IS NOT NULL) THEN
      RAISE EXCEPTION 'Only a decision about its entry moves a Request, before it is sent'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'request_moved_by_decision';
    END IF;
    RETURN NEW;
  END $$;

-- A link or a code ends when somebody confirms a form on paper, because the form that it opens names too much then.
ALTER TABLE core.access_grant
  -- The list of V40, and SIGNED_ON_PAPER.
  DROP CONSTRAINT access_grant_end_reason_check,
  ADD CONSTRAINT access_grant_end_reason_check CHECK (end_reason IN ('UNUSED', 'REPLACED', 'RETURNED',
    'TIMED_OUT', 'WRONG_ANSWERS', 'LEFT', 'OTHER_CODE', 'NOT_POSSIBLE', 'ACCESS_ENDED', 'SIGNED', 'CHANGED',
    'SIGNED_ON_PAPER'));

-- A scan arrives like a Record, and nobody compares what it says. Its subject is the Request. It is never released:
-- what Staff confirmed is a file of its own in the store of the Signed Forms.
ALTER TABLE core.incoming_file
  -- The list of V34, and PAPER_FORM.
  DROP CONSTRAINT incoming_file_purpose_check,
  ADD CONSTRAINT incoming_file_purpose_check CHECK (purpose IN ('RECORD', 'PAPER_FORM')),
  ADD CONSTRAINT incoming_file_only_records_check
    CHECK (purpose = 'RECORD' OR state NOT IN ('NEEDS_CONFIRMATION', 'PASSED') AND compared IS NULL);
CREATE UNIQUE INDEX incoming_file_one_paper_form ON core.incoming_file (subject_id)
  WHERE purpose = 'PAPER_FORM' AND state <> 'REMOVING';
-- Scans and Records of one Request don't count for each other.
ALTER TABLE core.upload_start
  ADD COLUMN purpose text NOT NULL DEFAULT 'RECORD' CONSTRAINT upload_start_purpose_check
    CHECK (purpose IN ('RECORD', 'PAPER_FORM'));
ALTER TABLE core.stored_file
  -- The list of V45, and PAPER_FORM.
  DROP CONSTRAINT stored_file_purpose_check,
  ADD CONSTRAINT stored_file_purpose_check CHECK (purpose IN ('SIGNED_FORM', 'RECEIPT', 'PAPER_FORM'));

-- The deletion asks for a signature of either kind now. Otherwise as in V20.
GRANT SELECT (frozen_at) ON transfers.signing_pack TO filesacross_disposal;
CREATE OR REPLACE FUNCTION transfers.may_be_forgotten(about uuid) RETURNS boolean
  LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
  AS $$
    WITH part AS (
      SELECT status = 'CLOSED' AND only_waited AND closed_at <= now() - interval '144 hours' AS is_over
      FROM transfers.request WHERE about IN (id, pack_id))
    SELECT coalesce(bool_and(is_over), false)
      AND NOT EXISTS (SELECT FROM transfers.signing_pack WHERE id = about AND signed_at IS NOT NULL)
      AND NOT EXISTS (SELECT FROM core.person WHERE id = about)
    FROM part
  $$;
DROP POLICY disposal_only_unsigned ON transfers.signing_pack;
CREATE POLICY disposal_only_unsigned ON transfers.signing_pack AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal USING (signed_at IS NULL);
-- The list of V51, and the three that a Request can have before anybody signs it.
DROP POLICY disposal_only_unsigned ON core.history;
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'REQUEST_DEADLINE_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED',
      'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED',
      'PRIVATE_PERSON_NOT_BELIEVED', 'NOTE_DELETED', 'RECIPIENT_MERGED',
      'SIGNING_LINK_EMAILED', 'SIGNING_LINK_RETURNED',
      'CALL_AGAIN_CHOSEN', 'PERSON_TOLD',
      'FORM_PRINTED', 'PAPER_FORM_ATTACHED', 'PAPER_FORM_OPENED')
    AND transfers.may_be_forgotten(subject_id));

-- What crosses practices: see V4. As in V35, and a form on paper says for its one Request that it names this entry.
GRANT SELECT (request_id) ON transfers.paper_form TO filesacross_lookup;
CREATE POLICY lookup ON transfers.paper_form FOR SELECT TO filesacross_lookup USING (true);
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
SET ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION transfers.find_practices_to_move(after_practice_id uuid)
  RETURNS TABLE (found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT DISTINCT r.practice_id
        FROM transfers.directory_entry d JOIN transfers.request r ON r.entry_id = d.id
          JOIN transfers.signing_pack p ON p.id = r.pack_id
        WHERE d.same_as IS NOT NULL AND r.status IN ('WAITING_FOR_SIGNATURE', 'READY_TO_SEND', 'CLOSED')
          AND num_nonnulls(r.sent_mark, r.sending_next) = 0
          AND (r.status = 'CLOSED' OR NOT EXISTS (SELECT FROM transfers.request o
            WHERE (o.pack_id, o.entry_id) = (r.pack_id, d.same_as) AND o.status <> 'CLOSED'))
          AND (p.signed_at IS NULL OR EXISTS (SELECT FROM transfers.signed_recipient n
              WHERE (n.pack_id, n.entry_id) = (r.pack_id, r.entry_id))
            OR EXISTS (SELECT FROM transfers.paper_form f WHERE f.request_id = r.id))
          AND (after_practice_id IS NULL OR r.practice_id > after_practice_id)
        ORDER BY 1 LIMIT 100 $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;
