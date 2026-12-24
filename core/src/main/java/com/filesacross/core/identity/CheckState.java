package com.filesacross.core.identity;

import com.filesacross.core.gate.PracticeCheck;

/** What the Super Admin has to do about a practice. */
public enum CheckState {
  /** Nothing yet: something is missing in its details. */
  NOT_CHECKED,
  /** Everything is there. Some of the checks can be recorded already. */
  READY,
  /** All three checks belong to the details as they are now. */
  CHECKED;

  /**
   * @param complete whether everything is filled in and the Reply Inbox is confirmed
   * @param checks how many count now
   */
  public static CheckState of(boolean complete, int checks) {
    if (checks == PracticeCheck.values().length) {
      return CHECKED;
    }
    return complete ? READY : NOT_CHECKED;
  }
}
