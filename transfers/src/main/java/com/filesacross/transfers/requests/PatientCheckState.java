package com.filesacross.transfers.requests;

/** Whether a check of a Patient counts, or why it doesn't any more. */
public enum PatientCheckState {
  /** The only one that counts. */
  RECORDED,
  /** By Staff, before anything was sent. */
  WITHDRAWN,
  /** The name or the date of birth is another one now, and nobody compared that. */
  DETAILS_CHANGED,
  /** A Request of the pack was closed for {@link CloseChoice#NOT_BELIEVED}. */
  NOT_BELIEVED
}
