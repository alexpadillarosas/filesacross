package com.filesacross.transfers.requests;

/** Whom somebody of the practice must phone about a Request. The names are stored. */
public enum CallAbout {
  OLD_PRACTICE,
  /** Or whoever signed for the Patient: {@link PatientContact} knows which. */
  PATIENT
}
