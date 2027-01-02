package com.filesacross.transfers.directory;

/** What must be corrected before an entry can be added. */
public enum WrongEntry {
  NAME_MISSING,
  NAME_TOO_LONG,
  SUBURB_MISSING,
  SUBURB_TOO_LONG,
  STATE_MISSING,
  /** Missing, or not a complete Australian number. */
  PHONE_WRONG,
  /** Missing, or not a public page with https. */
  LISTING_WRONG,
  /** It can be left out, but what was typed is none. */
  EMAIL_WRONG
}
