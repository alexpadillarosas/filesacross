package com.filesacross.transfers.requests;

/** Why Staff close a Request, from a short list. The History says it too. */
public enum CloseChoice {
  NOT_NEEDED,
  ENTERED_TWICE,
  WRONG_DETAILS,
  NOT_REACHED,
  /** Staff don't believe that whoever signed, or was to sign, is the Patient. */
  NOT_BELIEVED,
  /** In their own words, which stand only with the Request and go with it. */
  OTHER
}
