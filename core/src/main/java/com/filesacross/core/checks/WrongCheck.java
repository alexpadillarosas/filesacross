package com.filesacross.core.checks;

/** What must be corrected before a check can be recorded. */
public enum WrongCheck {
  REGISTER_NAME_MISSING,
  REGISTER_NAME_TOO_LONG,
  ABN_NOT_CONFIRMED,
  LISTING_WRONG,
  LISTING_NOT_CONFIRMED,
  /** Not a complete Australian number. */
  NUMBER_WRONG,
  /** Another one than the listed phone number of the practice. */
  NUMBER_DIFFERENT,
  /** Nobody, or not a Practice Admin of this practice. */
  PRACTICE_ADMIN_MISSING,
  PRACTICE_ADMIN_NOT_CONFIRMED,
  REPLY_INBOX_NOT_CONFIRMED
}
