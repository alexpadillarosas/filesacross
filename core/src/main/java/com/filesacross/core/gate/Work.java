package com.filesacross.core.gate;

/**
 * What each kind of work does in each condition of a practice: the one table of AD-4, with the
 * conditions that exist so far. Later stories add the product that an action belongs to.
 */
public enum Work {
  /** A person's own account, and what the platform does. No condition stops it. */
  NOT_OF_A_PRACTICE(Decision.ALLOWED, Decision.ALLOWED),
  /** Starting something new. */
  NEW(Decision.PRACTICE_SUSPENDED, Decision.PRODUCT_OFF),
  /** Letting it leave the practice, which needs a practice that somebody has checked. */
  SENDING(Decision.PRACTICE_SUSPENDED, Decision.PRODUCT_OFF),
  /** Going on with what was started, or changing the practice itself. */
  OPEN(Decision.PRACTICE_SUSPENDED, Decision.ALLOWED),
  CLEAN_UP(Decision.ALLOWED, Decision.ALLOWED);

  private final Decision whenSuspended;
  private final Decision whenSwitchedOff;

  Work(Decision whenSuspended, Decision whenSwitchedOff) {
    this.whenSuspended = whenSuspended;
    this.whenSwitchedOff = whenSwitchedOff;
  }

  /**
   * @param practice or null for whoever belongs to none
   */
  Decision decide(PracticeState practice) {
    if (practice == null) {
      return this == NOT_OF_A_PRACTICE ? Decision.ALLOWED : Decision.NOT_ALLOWED;
    }
    if (practice.suspended()) {
      return whenSuspended;
    }
    // TRANSFERS is the only product so far.
    if (!practice.switchedOn().contains(Product.TRANSFERS)) {
      return whenSwitchedOff;
    }
    return this == SENDING && !practice.missingChecks().isEmpty()
        ? Decision.PRACTICE_NOT_CHECKED
        : Decision.ALLOWED;
  }
}
