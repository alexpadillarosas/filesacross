-- The practice is warned before the time of an Upload Link is over, a person can give it more, and then its
-- Request closes. The release before doesn't know the emails LINK_ENDS_SOON and FILES_GONE and fails on them. So
-- going back to it needs an outbox without one that waits. It would also close no Request whose link is over,
-- and it would stop at that moment whoever is still uploading.

-- Nothing ties these to a status, because the release before changes that without knowing them.
ALTER TABLE transfers.request
  -- When the practice was last warned, and about which end. It is the one that is stored with the link, without
  -- what a suspension or a hold adds. With any other end, it isn't warned yet.
  ADD COLUMN link_warned_at timestamptz,
  ADD COLUMN link_warned_for timestamptz,
  -- When a person of the practice last gave its link more time. It says something only about a link that was
  -- made before it.
  ADD COLUMN link_end_set_at timestamptz;
GRANT UPDATE (link_warned_at, link_warned_for, link_end_set_at) ON transfers.request TO filesacross_app;

-- A practice can choose that a shorter time counts for the links that it sent already. So the end of one can
-- also move earlier, but never to less than a week after it was made. The hours are for the clocks. Each move,
-- in both directions, is counted in times_extended. Everything else is as V39 made it.
DROP TRIGGER refuse_later_end ON core.access_grant;
CREATE TRIGGER refuse_later_end BEFORE UPDATE OF expires_at, times_extended ON core.access_grant
  FOR EACH ROW WHEN (CASE WHEN 'UPLOAD' IN (OLD.purpose, NEW.purpose)
    THEN (NEW.expires_at <> OLD.expires_at OR NEW.times_extended <> OLD.times_extended)
      AND (NEW.expires_at <> OLD.expires_at AND NEW.times_extended = OLD.times_extended + 1
        AND OLD.ended_at IS NULL AND NEW.ended_at IS NULL
        AND (NEW.expires_at > OLD.expires_at OR NEW.expires_at >= OLD.made_at + interval '167 hours')
        AND NEW.expires_at <= OLD.made_at + interval '4321 hours') IS NOT TRUE
    ELSE NEW.expires_at > OLD.expires_at OR NEW.times_extended <> OLD.times_extended END)
  EXECUTE FUNCTION core.refuse_later_end();

-- The list of V25, and UPLOAD_LINK: a practice did that for its open Requests.
ALTER TABLE core.job
  DROP CONSTRAINT job_type_check,
  ADD CONSTRAINT job_type_check
    CHECK (type IN ('CLEAN_UP', 'REQUEST_TO_SIGN', 'REQUEST_TO_SEND', 'UPLOAD_LINK'));
-- The list of V26, and UPLOAD_LINK. As there, it says nothing about any Request.
DROP POLICY helping ON core.job;
CREATE POLICY helping ON core.job FOR SELECT
  USING (practice_id = core.helped_practice()
    AND type IN ('REQUEST_TO_SIGN', 'REQUEST_TO_SEND', 'UPLOAD_LINK'));

ALTER TABLE core.email
  -- The list of V40, and LINK_ENDS_SOON and FILES_GONE.
  DROP CONSTRAINT email_template_check,
  ADD CONSTRAINT email_template_check CHECK (template IN ('INVITATION', 'REPLY_INBOX_CODE',
    'PRACTICE_CHANGED', 'SIGN_IN_RESET', 'COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED',
    'PASSKEY_ADDED', 'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'FILE_CHANGED',
    'REQUEST_ENDS_SOON', 'REQUEST', 'UPLOAD_CODE', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
    'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
    'REQUEST_REMINDER', 'SCANS_LATE',
    'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
    'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE')),
  -- The list of V40, and LINK_ENDS_SOON and FILES_GONE.
  DROP CONSTRAINT email_about_check,
  ADD CONSTRAINT email_about_check
    CHECK ((template IN ('REQUEST_ENDS_SOON', 'REQUEST', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
      'REQUEST_ENDED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'ADDRESS_REPLACED',
      'REQUEST_REMINDER', 'SCANS_LATE',
      'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED',
      'CHECK_DELAYED_FOR_PRACTICE', 'FORM_TO_SIGN', 'LINK_ENDS_SOON', 'FILES_GONE')) = (about_id IS NOT NULL)),
  -- The list of V38, and LINK_ENDS_SOON.
  DROP CONSTRAINT email_about_reader_check,
  ADD CONSTRAINT email_about_reader_check
    CHECK (template NOT IN ('REQUEST_ENDS_SOON', 'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED',
        'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN', 'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE',
        'LINK_ENDS_SOON')
      OR num_nonnulls(recipient, closed_link) = 0),
  -- The list of V40, and FILES_GONE.
  DROP CONSTRAINT email_sender_check,
  ADD CONSTRAINT email_sender_check CHECK (num_nonnulls(sender_name, reply_to) =
    CASE WHEN template IN ('REQUEST', 'REQUEST_ENDED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER',
      'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FORM_TO_SIGN', 'FILES_GONE')
      AND state = 'WAITING' THEN 2 ELSE 0 END),
  -- The list of V38, and FILES_GONE.
  DROP CONSTRAINT email_about_files_no_link_check,
  ADD CONSTRAINT email_about_files_no_link_check CHECK (template NOT IN ('FILES_NEED_ANSWER',
    'FILES_NOT_ACCEPTED', 'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE') OR closed_link IS NULL),
  -- The list of V38, and LINK_ENDS_SOON and FILES_GONE.
  DROP CONSTRAINT email_waiting_check,
  ADD CONSTRAINT email_waiting_check CHECK (num_nonnulls(recipient, subject, body, closed_link) =
    CASE WHEN state <> 'WAITING' THEN 0
      WHEN template IN ('PRACTICE_CHANGED', 'FILE_CHANGED', 'REQUEST_ENDS_SOON',
        'PRACTICE_STILL_SUSPENDED', 'REQUEST_ANSWERED', 'CHANGE_WAITS', 'CHANGE_WAITS_FOR_SUPER_ADMIN',
        'SCANS_LATE', 'CHECK_DELAYED_FOR_PRACTICE', 'LINK_ENDS_SOON') THEN 2
      WHEN template IN ('COLLEAGUE_RESET', 'SUPER_ADMIN_RESET', 'PASSWORD_CHANGED', 'PASSKEY_ADDED',
        'PASSKEY_REMOVED', 'PASSKEYS_COMPLETE', 'PASSKEY_COPIED', 'REQUEST', 'REQUEST_ENDED',
        'ADDRESS_REPLACED', 'REQUEST_REMINDER', 'FILES_NEED_ANSWER', 'FILES_NOT_ACCEPTED',
        'FILES_DELETED', 'CHECK_DELAYED', 'FILES_GONE') THEN 3
      ELSE 4 END);

-- The list of V33, and REQUEST_EXPIRED: a Request that closed because the time of its link was over.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN',
      'REQUEST_EXPIRED'));
