package com.filesacross.core.gate;

/** What a person confirms before a practice may send anything (FR-1). All of them are needed. */
public enum PracticeCheck {
  /** The register of business numbers shows it as active, for this practice. */
  ABN,
  /** A public listing shows the same name and phone number. */
  LISTING,
  /** A call to that number confirmed the Practice Admin and the Reply Inbox. */
  CALL
}
