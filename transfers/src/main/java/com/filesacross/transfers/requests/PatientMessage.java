package com.filesacross.transfers.requests;

/**
 * What somebody must tell a Patient, or whoever signed for them, on the phone, because no email can
 * (FR-24). The names are stored.
 */
public enum PatientMessage {
  /** The Request went to the Old Practice. */
  SENT,
  /** The Record is here. */
  ARRIVED,
  /** The Old Practice doesn't send it. */
  PROBLEM,
  /** The practice ended the Request because the Patient doesn't want it any more. */
  WITHDRAWN
}
