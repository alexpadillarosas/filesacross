package com.filesacross.transfers.requests;

/** What must be corrected before a Request can be saved, in the order of the page. */
public enum WrongRequest {
  NAME_MISSING,
  NAME_TOO_LONG,
  DATE_OF_BIRTH_MISSING,
  /** No such day, or longer ago than anybody lives. */
  DATE_OF_BIRTH_WRONG,
  DATE_OF_BIRTH_IN_FUTURE,
  PREVIOUS_NAME_TOO_LONG,
  EMAIL_WRONG,
  /** Not a complete Australian number. */
  PHONE_WRONG,
  /** Neither an email address nor a phone number. */
  CONTACT_MISSING,
  OLD_PRACTICE_MISSING,
  OLD_PRACTICE_TWICE,
  TOO_MANY_OLD_PRACTICES,
  /** It can be left out, but what was typed is no date. */
  APPOINTMENT_WRONG,
  /** More than a year ago, or more than 5 years ahead. */
  APPOINTMENT_TOO_FAR
}
