package com.filesacross.transfers.requests;

/** The one next step of a task. The staff app has a button for each. None does anything itself. */
public enum TaskStep {
  PHONE_OLD_PRACTICE,
  PHONE_PATIENT,
  CORRECT_FORM,
  /** Or have it signed here. */
  SEND_FORM_AGAIN,
  CHECK_AND_SEND,
  COMPARE_DETAILS,
  ASK_FOR_RIGHT_FILES,
  OPEN_RECORD,
  EXTEND_LINK,
  CHECK_ADDRESS,
  DECIDE_CHANGE
}
