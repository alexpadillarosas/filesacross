package com.filesacross.transfers.requests;

/** Why a check of a Patient can't be recorded. */
public enum WrongPatientCheck {
  KIND_MISSING,
  /** Nobody said whether the practice knew the Patient before. */
  KNOWN_MISSING,
  /** The practice didn't know the Patient, so its own file proves nothing. */
  NOT_KNOWN
}
