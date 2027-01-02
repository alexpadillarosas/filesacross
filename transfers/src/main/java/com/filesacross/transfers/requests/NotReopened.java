package com.filesacross.transfers.requests;

/** Why a closed Request can't be opened again. */
public enum NotReopened {
  /** The Patient changed their mind, so asking again needs a new signature. */
  WITHDRAWN,
  NOT_SIGNED,
  NOT_SENT_IN_TIME,
  NOT_OUR_PATIENT,
  /** For a reason that only a later release knows, or one that doesn't fit with its form. */
  UNKNOWN,
  /** It was closed before the form was signed, so the signature isn't for its Old Practice. */
  NOT_ON_FORM,
  SIGNATURE_TOO_OLD,
  /** The same form has another Request to the same Old Practice, which isn't closed. */
  NEWER_REQUEST
}
