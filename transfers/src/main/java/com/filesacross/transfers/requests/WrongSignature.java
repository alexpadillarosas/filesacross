package com.filesacross.transfers.requests;

/** What is missing before a form can be signed. */
public enum WrongSignature {
  /** Nobody said that the name and the date of birth are right. */
  NOT_CONFIRMED,
  /** Nothing, or less than anybody's signature, such as a dot. */
  NOT_DRAWN,
  NAME_MISSING,
  /** Not the full name of whoever signs, as it is on the form. */
  OTHER_NAME,
  /** Nobody said that the typed name is the signature. */
  NOT_TICKED
}
