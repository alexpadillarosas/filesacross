package com.filesacross.transfers.requests;

/** What must be corrected in what a visitor typed about a helper or about whoever signs. */
public enum WrongSigner {
  HELPER_MISSING,
  HELPER_TOO_LONG,
  /** It seems to hold the number of a document. */
  HELPER_LIKE_NUMBER,
  /** Signs that no name has. */
  HELPER_OTHER_SIGNS,
  NAME_MISSING,
  NAME_TOO_LONG,
  NAME_LIKE_NUMBER,
  NAME_OTHER_SIGNS,
  EMAIL_WRONG,
  PHONE_WRONG,
  /** Neither an email address nor a phone number. */
  CONTACT_MISSING,
  AUTHORITY_MISSING,
  /** Something else, but nobody said what. */
  AUTHORITY_WORDS_MISSING,
  AUTHORITY_WORDS_TOO_LONG,
  AUTHORITY_WORDS_LIKE_NUMBER
}
