package com.filesacross.transfers.requests;

/** Why a description of what Staff saw can't be recorded. */
public enum WrongSignerCheck {
  MISSING,
  TOO_LONG,
  /** It seems to hold the number of a document. */
  LOOKS_LIKE_NUMBER
}
