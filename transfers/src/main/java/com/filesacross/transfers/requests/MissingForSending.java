package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.SendingAddress;

/**
 * What must still happen before a Request can be sent, apart from what the gate asks of the
 * practice. {@link SendingConditions} finds it.
 */
public enum MissingForSending {
  /** Its time is over. Only a new signature helps. */
  SIGNATURE_TOO_OLD,
  /** The Signed Form doesn't name this Old Practice (FR-9), so only another signature helps. */
  NEW_SIGNATURE,
  /** Nobody recorded that the Patient is the person whom the details name. */
  PATIENT_CHECK,
  /** Somebody signed for the Patient, and nobody recorded who that is and why they may. */
  SIGNER_CHECK,
  /** Nobody has called the Old Practice for its address. */
  ADDRESS,
  /** Somebody called, and a second person must still look at the web page. */
  SECOND_PERSON,
  /** The Super Admin must first say whether the Old Practice is in the Directory twice. */
  POSSIBLE_DUPLICATE,
  /**
   * Emails to the address come back, or somebody there marked one as spam. It can have been an
   * email of another practice, so nothing says more than this.
   */
  ADDRESS_STOPPED,
  /**
   * Somebody wants to replace the address, and nobody has decided yet. Not whose proposal it is.
   */
  CHANGE_PROPOSED,
  /**
   * The Old Practice is in the Directory under two entries, and a job moves the Request to the one
   * that stays. That takes seconds.
   */
  MERGED,
  /**
   * The same, but another open Request of this form goes to the one that stays. The clinic would
   * get two for one signature, so it doesn't move until Staff close one of the two.
   */
  TWICE_IN_FORM,
  /** The Super Admin found that nobody may use this entry, so only another one helps. */
  REJECTED;

  static MissingForSending of(SendingAddress.None address) {
    return switch (address) {
      case NOT_CONFIRMED -> ADDRESS;
      case WAITS_FOR_SECOND_PERSON -> SECOND_PERSON;
      case POSSIBLE_DUPLICATE -> POSSIBLE_DUPLICATE;
      case RETURNED, COMPLAINT -> ADDRESS_STOPPED;
      case CHANGE_PROPOSED -> CHANGE_PROPOSED;
      case MERGED -> MERGED;
      case REJECTED -> REJECTED;
    };
  }
}
