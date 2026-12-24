-- The details of a practice, its Reply Inbox, and codes by email (AD-12). It only adds, and allows
-- more, so the release before it works with it too.

-- Everything can be missing, because the details are filled in bit by bit.
ALTER TABLE core.practice
  -- As it is dialled within Australia, without spaces.
  ADD COLUMN phone text CHECK (phone ~ '^(0[2378][2-9][0-9]{7}|0[45][0-9]{8}|1[38]00[0-9]{6}|13[1-9][0-9]{3})$'),
  ADD COLUMN software text CHECK (length(software) BETWEEN 1 AND 200 AND software = btrim(software)),
  ADD COLUMN colour text CHECK (colour ~ '^#[0-9a-f]{6}$'),
  ADD COLUMN state text CHECK (state IN ('NSW', 'VIC', 'QLD', 'SA', 'WA', 'TAS', 'ACT', 'NT')),
  ADD COLUMN time_zone text CHECK (time_zone IN ('Australia/Sydney', 'Australia/Melbourne',
    'Australia/Brisbane', 'Australia/Lindeman', 'Australia/Adelaide', 'Australia/Broken_Hill',
    'Australia/Darwin', 'Australia/Perth', 'Australia/Eucla', 'Australia/Hobart',
    'Australia/Lord_Howe', 'Pacific/Norfolk', 'Indian/Christmas', 'Indian/Cocos')),
  -- Whoever saves says which version they saw, so that two people don't overwrite each other.
  ADD COLUMN details_version integer NOT NULL DEFAULT 1 CHECK (details_version > 0),
  ADD CHECK (state IS NULL OR time_zone IS NOT NULL);
GRANT UPDATE (name, phone, software, colour, state, time_zone, details_version)
  ON core.practice TO filesacross_app;

-- One row for each time that an address is saved. The address of a row never changes, so a code that
-- belongs to the row belongs to exactly that address and that time.
CREATE TABLE core.reply_inbox (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE,
  address text NOT NULL CHECK (length(address) <= 254 AND address = lower(address) AND address ~ '^[^@\s]+@[^@\s]+$'),
  -- WAITING for its code, CONFIRMED and in use, or ENDED because another one took its place.
  state text NOT NULL DEFAULT 'WAITING' CHECK (state IN ('WAITING', 'CONFIRMED', 'ENDED')),
  saved_at timestamptz NOT NULL,
  confirmed_at timestamptz,
  -- Whoever asks for another code says which number they saw, so that a repeat sends nothing more.
  codes_sent integer NOT NULL DEFAULT 1 CHECK (codes_sent > 0),
  UNIQUE (id, practice_id),
  CHECK (state = 'ENDED' OR (state = 'CONFIRMED') = (confirmed_at IS NOT NULL))
);
-- At most one in use, and one that waits.
CREATE UNIQUE INDEX ON core.reply_inbox (practice_id, state) WHERE state <> 'ENDED';

-- Codes by email. Each has one purpose, and one subject that belongs to that purpose.
CREATE TABLE core.access_code (
  id uuid PRIMARY KEY,
  practice_id uuid NOT NULL DEFAULT core.current_practice() REFERENCES core.practice ON DELETE CASCADE,
  purpose text NOT NULL CHECK (purpose IN ('CONFIRM_REPLY_INBOX')),
  reply_inbox_id uuid NOT NULL,
  -- A slow hash, because all six digits could be tried against a fast one in no time.
  code_hash text NOT NULL CHECK (code_hash LIKE '$argon2id$%'),
  made_at timestamptz NOT NULL,
  expires_at timestamptz NOT NULL CHECK (expires_at > made_at),
  -- Counted before the code is compared, so that many tries at once are not one.
  tries integer NOT NULL DEFAULT 0 CHECK (tries >= 0),
  -- Used, or its subject ended.
  ended_at timestamptz,
  UNIQUE (id, practice_id),
  FOREIGN KEY (reply_inbox_id, practice_id) REFERENCES core.reply_inbox (id, practice_id) ON DELETE CASCADE
);
CREATE INDEX ON core.access_code (reply_inbox_id);
CREATE INDEX ON core.access_code (practice_id, purpose, made_at);

-- An email belongs to an invitation or to a code. In "closed_link" is the link, or that code.
ALTER TABLE core.email
  ALTER invitation_id DROP NOT NULL,
  ADD COLUMN access_code_id uuid UNIQUE,
  ADD FOREIGN KEY (access_code_id, practice_id) REFERENCES core.access_code (id, practice_id) ON DELETE CASCADE,
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE')),
  ADD CHECK ((template = 'INVITATION') = (invitation_id IS NOT NULL)),
  ADD CHECK ((template = 'REPLY_INBOX_CODE') = (access_code_id IS NOT NULL));

ALTER TABLE core.reply_inbox ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.reply_inbox USING (practice_id = core.current_practice());
ALTER TABLE core.access_code ENABLE ROW LEVEL SECURITY, FORCE ROW LEVEL SECURITY;
CREATE POLICY own_practice ON core.access_code USING (practice_id = core.current_practice());

GRANT SELECT, INSERT, DELETE ON core.reply_inbox, core.access_code TO filesacross_app;
GRANT UPDATE (state, confirmed_at, codes_sent) ON core.reply_inbox TO filesacross_app;
GRANT UPDATE (tries, ended_at) ON core.access_code TO filesacross_app;
