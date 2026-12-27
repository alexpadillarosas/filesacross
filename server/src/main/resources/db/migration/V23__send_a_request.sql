-- Sending a Request (AD-5, AD-9, AD-12): the seconds in which it can be undone, the Upload Link, the
-- email to the Old Practice, what comes back, and the lock on what was signed. The release before it
-- works with it too, but only until somebody has pressed "Send": that release doesn't know a grant for
-- an upload or a REQUEST email, and would call an address confirmed from which emails came back. From
-- then on, only this release or a newer one may run.

ALTER TABLE transfers.request
  ADD COLUMN practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  -- What Staff chose before they sent it. It says nothing about why.
  ADD COLUMN is_urgent boolean NOT NULL DEFAULT false,
  -- Goes up with every press, every "undo" and every end of one, so that an older page is noticed.
  ADD COLUMN sending_version integer NOT NULL DEFAULT 0 CONSTRAINT request_sending_version_check
    CHECK (sending_version >= 0),
  -- When it leaves, who pressed, and the address that they saw. The status stays READY_TO_SEND until a
  -- job has checked everything again. Undoing it clears these.
  ADD COLUMN sending_at timestamptz,
  ADD COLUMN sending_by uuid,
  ADD COLUMN sending_to text CONSTRAINT request_sending_to_check
    CHECK (length(sending_to) <= 254 AND sending_to = lower(sending_to) AND sending_to ~ '^[^@\s]+@[^@\s]+$'),
  -- When it is tried. The same moment at first, and later after a try that failed by our own fault. What
  -- the page counts down to stays.
  ADD COLUMN sending_next timestamptz,
  ADD COLUMN sending_tries integer NOT NULL DEFAULT 0 CONSTRAINT request_sending_tries_check
    CHECK (sending_tries >= 0),
  -- Why the last one wasn't sent after all, as one of our own fixed words.
  ADD COLUMN not_sent text CONSTRAINT request_not_sent_check CHECK (not_sent ~ '^[A-Z_]{1,60}$'),
  -- The exact address that it went to. It stays, whatever becomes of the Request or the address.
  ADD COLUMN sent_to text CONSTRAINT request_sent_to_check
    CHECK (length(sent_to) <= 254 AND sent_to = lower(sent_to) AND sent_to ~ '^[^@\s]+@[^@\s]+$'),
  ADD CONSTRAINT request_sending_whole_check
    CHECK (num_nonnulls(sending_at, sending_by, sending_to, sending_next) IN (0, 4)),
  ADD CONSTRAINT request_sending_only_ready_check
    CHECK (num_nonnulls(sending_at, not_sent) <= CASE status WHEN 'READY_TO_SEND' THEN 1 ELSE 0 END),
  -- Nothing is sent without saying where to.
  ADD CONSTRAINT request_sent_somewhere_check CHECK (status <> 'SENT' OR sent_to IS NOT NULL),
  -- Without ON DELETE, because people are only ever removed from their practice, never deleted.
  ADD FOREIGN KEY (sending_by, practice_key) REFERENCES core.person (id, practice_key);
CREATE INDEX ON transfers.request (sending_next) WHERE sending_next IS NOT NULL;
CREATE INDEX ON transfers.request (sending_by);
GRANT UPDATE (is_urgent, sending_version, sending_at, sending_by, sending_to, sending_next,
  sending_tries, not_sent, sent_to)
  ON transfers.request TO filesacross_app;

-- The Old Practices that a Signed Form names (FR-9). Nothing is ever sent to another one without a new
-- signature. A row is written with the signature, and never changes. When two entries of the Directory
-- are merged (Story 3.11), the one that stays will need a row here for every form that names the other.
-- The trigger below refuses that today, so that story must add a rule to it.
CREATE TABLE transfers.signed_recipient (
  pack_id uuid NOT NULL,
  entry_id uuid NOT NULL REFERENCES transfers.directory_entry ON DELETE RESTRICT,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE RESTRICT CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  PRIMARY KEY (pack_id, entry_id),
  FOREIGN KEY (pack_id, practice_id) REFERENCES transfers.signing_pack (id, practice_id) ON DELETE RESTRICT
);
CREATE INDEX ON transfers.signed_recipient (practice_id);
CREATE INDEX ON transfers.signed_recipient (entry_id);
ALTER TABLE transfers.signed_recipient ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON transfers.signed_recipient USING (practice_id = core.current_practice());
GRANT SELECT, INSERT ON transfers.signed_recipient TO filesacross_app;

-- What was signed before this. Exactly the Requests that became ready to send with a signature got a
-- "send_by", and it stays when they are closed. The owner sees these rows only without FORCE.
ALTER TABLE transfers.request NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.signing_pack NO FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.signed_recipient NO FORCE ROW LEVEL SECURITY;
INSERT INTO transfers.signed_recipient (pack_id, entry_id, practice_id)
  SELECT DISTINCT r.pack_id, r.entry_id, r.practice_id
  FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
  WHERE r.send_by IS NOT NULL AND p.signed_at IS NOT NULL;
ALTER TABLE transfers.request FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.signing_pack FORCE ROW LEVEL SECURITY;
ALTER TABLE transfers.signed_recipient FORCE ROW LEVEL SECURITY;

-- Only at the moment of the signature: the pack says that it was signed, and the Request to this Old
-- Practice still waits for that, or for Staff to look at it when it was signed on the website. It runs
-- with the rights of whoever writes. It stops a mistake in the program, and not somebody who can run SQL
-- as the application, because they could change the status first.
CREATE FUNCTION transfers.check_signed_recipient() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    IF NOT EXISTS (
        SELECT FROM transfers.request r JOIN transfers.signing_pack p ON p.id = r.pack_id
        WHERE (r.pack_id, r.entry_id) = (NEW.pack_id, NEW.entry_id)
          AND r.status IN ('WAITING_FOR_SIGNATURE', 'NEW_FROM_WEBSITE') AND p.signed_at IS NOT NULL) THEN
      RAISE EXCEPTION 'Only a signature names an Old Practice'
        USING ERRCODE = 'check_violation', CONSTRAINT = 'signed_recipient_at_signature';
    END IF;
    RETURN NEW;
  END $$;
-- AFTER, so that a row of another practice is refused as such.
CREATE TRIGGER check_signed_recipient AFTER INSERT ON transfers.signed_recipient
  FOR EACH ROW EXECUTE FUNCTION transfers.check_signed_recipient();

-- An Upload Link is a grant for one Request (AD-12). It is no code on a screen: it can be opened again
-- and again until its end. The database has only the hash of its token, and which key makes the token
-- again.
ALTER TABLE core.access_grant
  ADD COLUMN key_version integer CONSTRAINT access_grant_key_version_check CHECK (key_version > 0),
  DROP CONSTRAINT access_grant_purpose_check,
  ADD CONSTRAINT access_grant_purpose_check
    CHECK (purpose IN ('SIGN_ON_TABLET', 'SIGN_ON_PHONE', 'UPLOAD')),
  ADD CONSTRAINT access_grant_only_upload_has_key_check
    CHECK ((purpose = 'UPLOAD') = (key_version IS NOT NULL)),
  ADD UNIQUE (id, practice_key);

-- The email that asks an Old Practice for a Record. It waits without its link, and says which grant the
-- link is for. One grant has one email at most, whatever is repeated. The two texts are for the sender
-- and for replies: they come from what was checked last, and go when the email has left.
ALTER TABLE core.email
  ADD COLUMN sender_name text CONSTRAINT email_sender_name_check CHECK (length(sender_name) BETWEEN 1 AND 200),
  ADD COLUMN reply_to text CONSTRAINT email_reply_to_check CHECK (length(reply_to) BETWEEN 3 AND 254),
  ADD COLUMN grant_id uuid UNIQUE,
  ADD FOREIGN KEY (grant_id, practice_key) REFERENCES core.access_grant (id, practice_key) ON DELETE CASCADE,
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST')),
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST')) = (about_id IS NOT NULL)),
  ADD CONSTRAINT email_grant_check CHECK ((template = 'REQUEST') = (grant_id IS NOT NULL)),
  ADD CONSTRAINT email_no_link_waits_check CHECK (template <> 'REQUEST' OR closed_link IS NULL),
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template = 'REQUEST' AND state = 'WAITING' THEN 2 ELSE 0 END),
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST') THEN 3 ELSE 4 END);
GRANT UPDATE (sender_name, reply_to) ON core.email TO filesacross_app;

-- What became of the confirmed address of an Old Practice: emails to it come back, or somebody there
-- marked one as spam. Nothing is sent to it from then on, by any practice. Every practice sees this row,
-- so it doesn't say whose email it was. The row stays, because every later address takes its place.
ALTER TABLE transfers.directory_address
  ADD COLUMN problem text CONSTRAINT directory_address_problem_check
    CHECK (problem IN ('RETURNED', 'COMPLAINT'));
-- Two Old Practices can share one mailbox, and what came back from it counts for both.
CREATE INDEX ON transfers.directory_address (address);
GRANT UPDATE (problem) ON transfers.directory_address TO filesacross_app;

-- Whoever writes that must have the proof: a Request of the practice of this transaction, which went to
-- exactly this address, with such a report about its email. It runs with the rights of whoever writes,
-- so a report to another practice doesn't count. And nobody can take it back here. As above, it stops
-- mistakes, and not somebody who can run SQL as the application: they could write the report too.
CREATE FUNCTION transfers.check_address_problem() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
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
CREATE TRIGGER check_address_problem BEFORE UPDATE ON transfers.directory_address
  FOR EACH ROW EXECUTE FUNCTION transfers.check_address_problem();

-- Until when the store refuses to remove a file for good, whoever asks (AD-7). None while nothing was
-- sent with it. A job moves it on.
ALTER TABLE core.stored_file
  ADD COLUMN locked_until timestamptz,
  ADD CONSTRAINT stored_file_locked_check CHECK (locked_until IS NULL OR state = 'STORED');
GRANT UPDATE (locked_until) ON core.stored_file TO filesacross_app;

-- What is due must be found across practices: see V4.
GRANT SELECT (sending_next) ON transfers.request TO filesacross_lookup;
CREATE FUNCTION transfers.find_due_sendings(at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM transfers.request
        WHERE sending_next <= at_moment ORDER BY sending_next, id LIMIT 100 $$;
GRANT EXECUTE ON FUNCTION transfers.find_due_sendings TO filesacross_app;
GRANT CREATE ON SCHEMA transfers TO filesacross_lookup;
ALTER FUNCTION transfers.find_due_sendings OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA transfers FROM filesacross_lookup;

-- Codes and links that a person waits for leave first, however many other emails are due.
GRANT SELECT (template) ON core.email TO filesacross_lookup;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
SET LOCAL ROLE filesacross_lookup;
CREATE OR REPLACE FUNCTION core.find_due_emails(at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT id, practice_id FROM core.email
        WHERE state = 'WAITING' AND due_at <= at_moment
        ORDER BY template NOT IN ('REPLY_INBOX_CODE', 'SIGN_IN_RESET', 'INVITATION'), due_at LIMIT 100 $$;
RESET ROLE;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;
