-- The Super Admin helps one practice with its settings and accounts. It only adds a table, policies and
-- rules, so the release before it works with it too.

-- Such a transaction isn't one of the practice: core.current_practice() stays null. So every policy
-- there is, and every later one, shows it nothing and takes nothing from it. What it may reach is opened
-- below, table by table. Never add a table that says something about a Patient or a Request.
CREATE FUNCTION core.helped_practice() RETURNS uuid LANGUAGE sql STABLE
  RETURN nullif(current_setting('filesacross.helped_practice', true), '')::uuid;
GRANT EXECUTE ON FUNCTION core.helped_practice() TO filesacross_app, filesacross_lookup, filesacross_disposal;

-- Each policy opens only what this mode does with the table. A later change that needs more adds it here
-- in sight, and until then the database refuses it.

-- The practice itself, and whether it is genuine. That, and which products it has, is only read here.
CREATE POLICY helping ON core.practice FOR SELECT USING (id = core.helped_practice());
CREATE POLICY helping_changes ON core.practice FOR UPDATE USING (id = core.helped_practice());
CREATE POLICY helping ON core.practice_product FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.practice_identity FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.practice_check FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.reply_inbox FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping_adds ON core.reply_inbox FOR INSERT
  WITH CHECK (practice_id = core.helped_practice());
CREATE POLICY helping_changes ON core.reply_inbox FOR UPDATE
  USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.practice_setting USING (practice_id = core.helped_practice());
-- What the practice or the platform wanted for its open Requests, and whether that is done. It is only
-- read, to say truly whether a new value counts for everything. It says nothing about any Request.
CREATE POLICY helping ON core.practice_setting_for_open_work FOR SELECT
  USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.job FOR SELECT
  USING (practice_id = core.helped_practice() AND type IN ('REQUEST_TO_SIGN', 'REQUEST_TO_SEND'));

-- Its people. Whoever is removed, is reset or has another role loses what they could sign in with, and
-- nothing here can give anybody a way to sign in but a link in an email.
CREATE POLICY helping ON core.person FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping_changes ON core.person FOR UPDATE USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.set_up_link USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.invitation FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping_adds ON core.invitation FOR INSERT
  WITH CHECK (practice_id = core.helped_practice());
CREATE POLICY helping_changes ON core.invitation FOR UPDATE
  USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.reset_call FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping_adds ON core.reset_call FOR INSERT
  WITH CHECK (practice_id = core.helped_practice());
CREATE POLICY helping_changes ON core.reset_call FOR UPDATE
  USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.session FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping_removes ON core.session FOR DELETE USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.recovery_code FOR SELECT USING (practice_id = core.helped_practice());
CREATE POLICY helping_removes ON core.recovery_code FOR DELETE
  USING (practice_id = core.helped_practice());
CREATE POLICY helping ON core.remembered_computer FOR SELECT
  USING (practice_id = core.helped_practice());
CREATE POLICY helping_removes ON core.remembered_computer FOR DELETE
  USING (practice_id = core.helped_practice());

-- These also hold rows about Requests, which would show that there is one, and when. So only the kinds of
-- rows that are named here can be reached, and a later kind can't.
CREATE POLICY helping ON core.access_code FOR SELECT
  USING (practice_id = core.helped_practice() AND purpose = 'CONFIRM_REPLY_INBOX');
CREATE POLICY helping_adds ON core.access_code FOR INSERT
  WITH CHECK (practice_id = core.helped_practice() AND purpose = 'CONFIRM_REPLY_INBOX');
CREATE POLICY helping_changes ON core.access_code FOR UPDATE
  USING (practice_id = core.helped_practice() AND purpose = 'CONFIRM_REPLY_INBOX');
CREATE POLICY helping ON core.email FOR SELECT
  USING (practice_id = core.helped_practice() AND template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'SIGN_IN_RESET', 'COLLEAGUE_RESET'));
CREATE POLICY helping_adds ON core.email FOR INSERT
  WITH CHECK (practice_id = core.helped_practice() AND template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'PRACTICE_CHANGED'));
CREATE POLICY helping_removes ON core.email FOR DELETE
  USING (practice_id = core.helped_practice() AND template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'SIGN_IN_RESET', 'COLLEAGUE_RESET'));
-- Codes to sign, and what they opened. Whoever is removed can have kept one, and a shorter time counts at
-- once. They hold IDs, hashes and times. None can be made here.
CREATE POLICY helping ON core.access_grant FOR SELECT
  USING (practice_id = core.helped_practice() AND purpose IN ('SIGN_ON_TABLET', 'SIGN_ON_PHONE'));
CREATE POLICY helping_changes ON core.access_grant FOR UPDATE
  USING (practice_id = core.helped_practice() AND purpose IN ('SIGN_ON_TABLET', 'SIGN_ON_PHONE'));
CREATE POLICY helping ON core.visitor_session FOR SELECT USING (practice_id = core.helped_practice()
  AND EXISTS (SELECT FROM core.access_grant g WHERE g.id = grant_id));
CREATE POLICY helping_removes ON core.visitor_session FOR DELETE
  USING (practice_id = core.helped_practice()
    AND EXISTS (SELECT FROM core.access_grant g WHERE g.id = grant_id));
-- The end of such a code is written, and can't be read. How many Requests a new time was used for can
-- neither be read nor written.
CREATE POLICY helping ON core.history FOR SELECT
  USING (practice_id = core.helped_practice() AND type IN ('PRACTICE_DETAILS_CHANGED',
    'REPLY_INBOX_CHANGED', 'REPLY_INBOX_WITHDRAWN', 'REPLY_INBOX_CONFIRMED', 'CODE_SENT_AGAIN',
    'CODE_REFUSED', 'PRACTICE_CHECKS_ENDED', 'INVITATION_SENT', 'INVITATION_SENT_AGAIN',
    'INVITATION_REFUSED', 'INVITATION_CANCELLED', 'INVITATION_ACCEPTED', 'EMAIL_CHANGED', 'ROLE_CHANGED',
    'PERSON_REMOVED', 'SIGN_IN_RESET', 'RESET_LINK_SENT_AGAIN', 'RESET_CALL_RECORDED',
    'SETTING_CHANGED'));
CREATE POLICY helping_adds ON core.history FOR INSERT
  WITH CHECK (practice_id = core.helped_practice() AND type IN ('PRACTICE_DETAILS_CHANGED',
    'REPLY_INBOX_CHANGED', 'REPLY_INBOX_WITHDRAWN', 'REPLY_INBOX_CONFIRMED', 'CODE_SENT_AGAIN',
    'CODE_REFUSED', 'PRACTICE_CHECKS_ENDED', 'INVITATION_SENT', 'INVITATION_SENT_AGAIN',
    'INVITATION_REFUSED', 'INVITATION_CANCELLED', 'EMAIL_CHANGED', 'ROLE_CHANGED', 'PERSON_REMOVED',
    'SIGN_IN_RESET', 'RESET_LINK_SENT_AGAIN', 'RESET_CALL_RECORDED', 'SETTING_CHANGED', 'SIGNING_ENDED'));

-- A new row belongs to the practice that is helped. Where no policy opens the table, it is refused.
ALTER TABLE core.reply_inbox ALTER practice_id
  SET DEFAULT coalesce(core.current_practice(), core.helped_practice());
ALTER TABLE core.practice_setting ALTER practice_id
  SET DEFAULT coalesce(core.current_practice(), core.helped_practice());
ALTER TABLE core.set_up_link ALTER practice_id
  SET DEFAULT coalesce(core.current_practice(), core.helped_practice());
ALTER TABLE core.invitation ALTER practice_id
  SET DEFAULT coalesce(core.current_practice(), core.helped_practice());
ALTER TABLE core.reset_call ALTER practice_id
  SET DEFAULT coalesce(core.current_practice(), core.helped_practice());
ALTER TABLE core.access_code ALTER practice_id
  SET DEFAULT coalesce(core.current_practice(), core.helped_practice());
ALTER TABLE core.email ALTER practice_id
  SET DEFAULT coalesce(core.current_practice(), core.helped_practice());
ALTER TABLE core.history ALTER practice_id
  SET DEFAULT coalesce(core.current_practice(), core.helped_practice());

-- Two lists that all practices share have no practice, so nothing hid them. Nobody who helps a practice
-- needs them. The entries themselves stay readable: with a rule of this kind, PostgreSQL doesn't use the
-- index of the search any more, which then takes a hundred times as long. They say nothing about any
-- Patient or practice of ours.
ALTER TABLE transfers.directory_address ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY not_while_helping ON transfers.directory_address USING (core.helped_practice() IS NULL);
ALTER TABLE transfers.directory_entry ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY everybody_reads ON transfers.directory_entry FOR SELECT USING (true);
CREATE POLICY not_while_helping_adds ON transfers.directory_entry FOR INSERT
  WITH CHECK (core.helped_practice() IS NULL);
CREATE POLICY not_while_helping_changes ON transfers.directory_entry FOR UPDATE
  USING (core.helped_practice() IS NULL);
CREATE POLICY not_while_helping_removes ON transfers.directory_entry FOR DELETE
  USING (core.helped_practice() IS NULL);

-- One tab of the Super Admin that acts in one practice. It is a row of the platform, so no practice sees
-- it. Its end moves on with everything that the person does, so core.refuse_later_end (V25) can't guard
-- it. The program never lets it pass the end of the session.
CREATE TABLE core.practice_help (
  id uuid PRIMARY KEY,
  practice_id uuid DEFAULT core.current_practice() REFERENCES core.practice,
  -- Without a foreign key, because the row stays when the session goes, however that ends. It counts for
  -- nothing then, and the clean-up writes down its end.
  session_id uuid NOT NULL,
  -- Which one. It isn't practice_id, because the row doesn't belong to it.
  helped_practice_id uuid NOT NULL,
  started_at timestamptz NOT NULL,
  ends_at timestamptz NOT NULL CHECK (ends_at >= started_at),
  -- The pages that are in the History already.
  looked_at text[] NOT NULL DEFAULT '{}' CHECK (cardinality(looked_at) <= 100),
  CONSTRAINT practice_help_only_super_admin CHECK (practice_id IS NULL)
);
CREATE INDEX ON core.practice_help (session_id);
CREATE INDEX ON core.practice_help (ends_at);
ALTER TABLE core.practice_help ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.practice_help
  USING (practice_id = core.current_practice() OR (practice_id IS NULL AND core.is_platform()));
GRANT SELECT, INSERT, DELETE, UPDATE (ends_at, looked_at) ON core.practice_help TO filesacross_app;

-- Which practice an entry is for. Only for the session that made it, and only while both last.
GRANT SELECT (id, session_id, helped_practice_id, ends_at) ON core.practice_help TO filesacross_lookup;
CREATE POLICY lookup ON core.practice_help FOR SELECT TO filesacross_lookup USING (true);
CREATE FUNCTION core.find_practice_help(wanted_hash bytea, wanted_id uuid, at_moment timestamptz)
  RETURNS TABLE (found_id uuid, found_practice_id uuid, found_ends_at timestamptz)
  LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, pg_temp
  AS $$ SELECT h.id, h.helped_practice_id, h.ends_at
        FROM core.practice_help h JOIN core.session s ON s.id = h.session_id
        WHERE h.id = wanted_id AND h.ends_at > at_moment AND s.token_hash = wanted_hash
          AND s.practice_id IS NULL AND s.step IS NULL AND s.expires_at > at_moment $$;
GRANT EXECUTE ON FUNCTION core.find_practice_help TO filesacross_app;
GRANT CREATE ON SCHEMA core TO filesacross_lookup;
ALTER FUNCTION core.find_practice_help OWNER TO filesacross_lookup;
REVOKE CREATE ON SCHEMA core FROM filesacross_lookup;

-- What was done in this mode has a kind of its own, with the ID of the person. What a practice reads
-- never says who that was.
ALTER TABLE core.history
  DROP CONSTRAINT history_actor_kind_check,
  ADD CONSTRAINT history_actor_kind_check
    CHECK (actor_kind IN ('PERSON', 'VISITOR', 'SERVER_COMMAND', 'JOB', 'SUPPORT')),
  DROP CONSTRAINT history_check,
  ADD CONSTRAINT history_actor_id_check
    CHECK ((actor_kind IN ('PERSON', 'SUPPORT')) = (actor_id IS NOT NULL));

-- For the lists of what changed in the details and in the accounts, and for the Super Admin's own list.
CREATE INDEX history_newest_of_type ON core.history (practice_id, type, happened_at);
