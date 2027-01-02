-- A practice can open a closed Request again. The log outside the database says so, because a restored backup
-- would otherwise close it once more, or delete it. The release before refuses REQUEST_REOPENED and keeps it.
-- So going back to it needs a log without one that waits. What is open again goes on there as usual, but when
-- it ends before it was sent, its Old Practice is told of that a second time.

-- The list of V43, and REQUEST_REOPENED.
ALTER TABLE core.outside_entry
  DROP CONSTRAINT outside_entry_kind_check,
  ADD CONSTRAINT outside_entry_kind_check
    CHECK (kind IN ('REQUEST_WITHDRAWN', 'REQUEST_CLOSED', 'PERSON_NOT_BELIEVED', 'ADDRESS_STOPPED',
      'NOTE_DELETED', 'ADDRESS_REPLACED', 'ADDRESS_REVERSED', 'ADDRESS_CONFIRMED_AGAIN',
      'REQUEST_EXPIRED', 'REQUEST_REOPENED'));
