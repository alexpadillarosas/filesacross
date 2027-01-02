package com.filesacross.transfers.requests;

/** A photo ID, or the own file of the practice. There is never a third way (D-14). */
public enum PatientCheckKind {
  PHOTO_ID_IN_PERSON,
  PHOTO_ID_ON_VIDEO_CALL,
  /** Only for a Patient whom the practice knew before. */
  MATCHED
}
