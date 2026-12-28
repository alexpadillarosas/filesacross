-- Settings and the words of emails are changed on screen. It only adds rights, tables and rules, so the
-- release before it works with it too.

-- What counts for all practices. Everybody reads it, and only a transaction of the platform writes it. So
-- a mistake in the transaction of one practice can't change the others.
ALTER TABLE core.setting ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY everybody_reads ON core.setting FOR SELECT USING (true);
CREATE POLICY platform_adds ON core.setting FOR INSERT WITH CHECK (core.is_platform());
CREATE POLICY platform_changes ON core.setting FOR UPDATE USING (core.is_platform());
CREATE POLICY platform_removes ON core.setting FOR DELETE USING (core.is_platform());
GRANT INSERT, DELETE, UPDATE (value) ON core.setting TO filesacross_app;
-- The policy of V16 lets a practice reach only its own rows.
GRANT INSERT, DELETE, UPDATE (value) ON core.practice_setting TO filesacross_app;

-- The Super Admin wants a new value to count for what is open too. Each practice does that in a
-- transaction of its own, so this must outlive a server that stops in between. A practice notes in
-- core.job what it has done. The next change of the same setting removes this.
CREATE TABLE core.setting_for_open_work (
  key text PRIMARY KEY CHECK (key ~ '^[a-z][a-z.-]{2,59}$'),
  value integer NOT NULL,
  asked_at timestamptz NOT NULL
);
ALTER TABLE core.setting_for_open_work ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY everybody_reads ON core.setting_for_open_work FOR SELECT USING (true);
CREATE POLICY platform_adds ON core.setting_for_open_work FOR INSERT WITH CHECK (core.is_platform());
CREATE POLICY platform_removes ON core.setting_for_open_work FOR DELETE USING (core.is_platform());
GRANT SELECT, INSERT, DELETE ON core.setting_for_open_work TO filesacross_app;

-- The same by a practice for its own value, until all of its open work has the new deadline.
CREATE TABLE core.practice_setting_for_open_work (
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE CHECK (practice_id <> '00000000-0000-0000-0000-000000000000'),
  practice_key uuid NOT NULL GENERATED ALWAYS AS
    (coalesce(practice_id, '00000000-0000-0000-0000-000000000000')) STORED,
  key text NOT NULL CHECK (key ~ '^[a-z][a-z.-]{2,59}$'),
  value integer NOT NULL,
  -- Only for the History.
  asked_by uuid NOT NULL,
  PRIMARY KEY (practice_id, key),
  FOREIGN KEY (asked_by, practice_key) REFERENCES core.person (id, practice_key) ON DELETE CASCADE
);
CREATE INDEX ON core.practice_setting_for_open_work (asked_by);
ALTER TABLE core.practice_setting_for_open_work ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.practice_setting_for_open_work
  USING (practice_id = core.current_practice());
GRANT SELECT, INSERT, DELETE ON core.practice_setting_for_open_work TO filesacross_app;
ALTER TABLE core.job
  DROP CONSTRAINT job_type_check,
  ADD CONSTRAINT job_type_check CHECK (type IN ('CLEAN_UP', 'REQUEST_TO_SIGN', 'REQUEST_TO_SEND'));

-- The words of the emails, only ever added to. The newest version counts. One without words means the
-- standard words of the program.
CREATE TABLE core.email_wording (
  template text NOT NULL CHECK (template ~ '^[A-Z][A-Z_]{2,59}$'),
  version integer NOT NULL CHECK (version > 0),
  subject text CHECK (length(subject) BETWEEN 1 AND 150 AND subject !~ '[\r\n]'),
  body text CHECK (length(body) BETWEEN 1 AND 5000),
  -- The Super Admin, who belongs to no practice.
  made_by uuid NOT NULL,
  made_at timestamptz NOT NULL,
  PRIMARY KEY (template, version),
  CHECK ((subject IS NULL) = (body IS NULL))
);
ALTER TABLE core.email_wording ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY everybody_reads ON core.email_wording FOR SELECT USING (true);
CREATE POLICY platform_adds ON core.email_wording FOR INSERT WITH CHECK (core.is_platform());
GRANT SELECT, INSERT ON core.email_wording TO filesacross_app;

-- A shorter time counts at once for what gives access already. The application may move these ends, and
-- the database refuses every later one. So nothing gets longer or comes back to life. A row that is
-- used again for something new says so: an invitation that is sent again, a call before another reset,
-- and the next question for a passkey. There are two exceptions, whose ends move on with everything that
-- the visitor does: core.visitor_session, which the program never lets pass the longest time, and
-- core.link_visit, which has no longest time.
CREATE FUNCTION core.refuse_later_end() RETURNS trigger
  LANGUAGE plpgsql SET search_path = pg_catalog, pg_temp
  AS $$ BEGIN
    RAISE EXCEPTION 'What gives access never gets longer'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'end_never_later';
  END $$;
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at ON core.session
  FOR EACH ROW WHEN (NEW.expires_at > OLD.expires_at) EXECUTE FUNCTION core.refuse_later_end();
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF ends_at ON core.remembered_computer
  FOR EACH ROW WHEN (NEW.ends_at > OLD.ends_at) EXECUTE FUNCTION core.refuse_later_end();
-- A browser that is remembered again has a new row.
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF ends_at ON core.remembered_browser
  FOR EACH ROW WHEN (NEW.ends_at > OLD.ends_at) EXECUTE FUNCTION core.refuse_later_end();
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at ON core.set_up_link
  FOR EACH ROW WHEN (NEW.expires_at > OLD.expires_at) EXECUTE FUNCTION core.refuse_later_end();
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at ON core.access_code
  FOR EACH ROW WHEN (NEW.expires_at > OLD.expires_at) EXECUTE FUNCTION core.refuse_later_end();
-- Nothing changes the end of an Upload Link yet. The story that does must say so here.
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at ON core.access_grant
  FOR EACH ROW WHEN (NEW.expires_at > OLD.expires_at
    OR (OLD.purpose = 'UPLOAD' AND NEW.expires_at <> OLD.expires_at))
  EXECUTE FUNCTION core.refuse_later_end();
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at ON core.invitation
  FOR EACH ROW WHEN (NEW.expires_at > OLD.expires_at AND NEW.times_sent = OLD.times_sent)
  EXECUTE FUNCTION core.refuse_later_end();
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at ON core.reset_call
  FOR EACH ROW WHEN (NEW.expires_at > OLD.expires_at AND NEW.called_at = OLD.called_at)
  EXECUTE FUNCTION core.refuse_later_end();
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at ON core.passkey_challenge
  FOR EACH ROW WHEN (NEW.expires_at > OLD.expires_at AND NEW.challenge = OLD.challenge)
  EXECUTE FUNCTION core.refuse_later_end();
GRANT UPDATE (expires_at) ON core.session, core.set_up_link, core.access_code, core.access_grant
  TO filesacross_app;
GRANT UPDATE (ends_at) ON core.remembered_computer TO filesacross_app;

-- A Request that nobody signed can have another deadline now. Without its entry here, nothing of that
-- Request could ever be deleted. The rest is as V22 made it.
DROP POLICY disposal_only_unsigned ON core.history;
CREATE POLICY disposal_only_unsigned ON core.history AS RESTRICTIVE FOR DELETE
  TO filesacross_disposal
  USING (type IN ('SIGNING_PACK_PREPARED', 'SIGNING_PACK_CHANGED', 'REQUEST_STATUS_CHANGED',
      'REQUEST_DEADLINE_CHANGED',
      'SIGNING_CODE_SHOWN', 'SIGNING_OPENED', 'SIGNING_RETURNED', 'SIGNING_ENDED',
      'PRIVATE_PERSON_CHECKED', 'PRIVATE_PERSON_CHECK_CHANGED',
      'PRIVATE_PERSON_CHECK_WITHDRAWN', 'PRIVATE_PERSON_CHECK_ENDED',
      'PRIVATE_PERSON_NOT_BELIEVED')
    AND transfers.may_be_forgotten(subject_id));

-- For the list of earlier values of one setting.
CREATE INDEX history_setting_changed ON core.history (practice_id, happened_at)
  WHERE type = 'SETTING_CHANGED';
